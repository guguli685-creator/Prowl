package com.jamie.proxy;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 主进程内核客户端：绑定 :kernel 桥，事件直推更新 Box
 * 镜像 + 连接账本，命令经 IPC 下发。内核进程死亡即时
 * 反映（状态回落已断开+可重连），不假装还在连。
 */
final class KernelClient {
    private KernelClient() {}

    interface Callback {
        void onResult(boolean ok, String result, String error);
    }

    private static Messenger bridge;
    private static boolean bound = false;
    /** 绑定代次：杀进程重绑后，旧连接迟到断开回调不许
     *  清掉新连接（断开切换后无速度/状态不推竞态）。 */
    private static volatile int bindGen = 0;
    private static volatile int connectedGen = -1;
    private static volatile long restartAt = 0;
    // 切核状态机：旧 pid 死透才拉新进程，桥回推新 pid
    // + STARTED 才算成功；固定延时在慢机上会把
    // ACTION_START 发给垂死旧进程，切完必须重启 APP。
    private static volatile int switchGen = 0;
    private static volatile boolean switching = false;
    private static volatile boolean switchWasOn = false;
    private static volatile String switchTarget = "";
    private static volatile long switchStartAt = 0;
    private static volatile int switchAttempts = 0;
    private static volatile long switchStartSentAt = 0;
    private static final java.util.Set<Integer> switchOldPids =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile int lastBridgePid = -1;
    private static volatile long lastBridgeAt = 0;
    private static int unexpectedDeathRecoveries = 0;
    private static long unexpectedDeathWindowAt = 0;

    static boolean isSwitching() { return switching; }
    private static Context appContext;
    private static final AtomicLong reqSeq = new AtomicLong();
    private static final Map<Long, Callback> pending =
            new ConcurrentHashMap<>();

    private static final Messenger inbox = new Messenger(
            new Handler(Looper.getMainLooper()) {
                @Override public void handleMessage(Message msg) {
                    Bundle b = msg.getData();
                    String json = b == null ? null
                            : b.getString("json");
                    if (json == null) return;
                    try {
                        if (msg.what
                                == KernelBridgeService.MSG_EVENT) {
                            applyEvent(new JSONObject(json));
                        } else if (msg.what
                                == KernelBridgeService.MSG_REPLY) {
                            JSONObject r = new JSONObject(json);
                            KernelClient.Callback cb = pending.remove(
                                    r.optLong("reqId"));
                            if (cb != null) {
                                cb.onResult(r.optBoolean("ok"),
                                        r.optString("result"),
                                        r.optString("error"));
                            }
                        }
                    } catch (Throwable e) {
                        Box.appendLog(
                                "kernel event failed: " + e);
                    }
                }
            });

    private static final ServiceConnection connection =
            new ServiceConnection() {
                @Override public void onServiceConnected(
                        ComponentName name, IBinder service) {
                    bridge = new Messenger(service);
                    connectedGen = bindGen;
                    CoreLog.log(appContext, "-", "bridge",
                            "connected", -1, "gen=" + bindGen);
                    sendRaw(KernelBridgeService.MSG_REGISTER,
                            null);
                }

                @Override public void onServiceDisconnected(
                        ComponentName name) {
                    if (connectedGen == bindGen
                            && bridge != null
                            && System.currentTimeMillis()
                                    - restartAt < 3000) {
                        CoreLog.log(appContext, "-", "bridge",
                                "stale-disconnect-ignored", -1,
                                "gen=" + bindGen);
                        return;
                    }
                    bridge = null;
                    bound = false;
                    CoreLog.log(appContext, "-", "bridge",
                            "disconnected", -1, "");
                    // 内核进程死亡：状态如实回落，不留假连接。
                    // 回退重启进程时不覆盖真因提示（真机只见
                    // 「内核已退出」看不到 mihomo 失败原因）。
                    boolean restarting = appContext != null
                            && Prefs.sp(appContext).getBoolean(
                                    "kernelRestartReconnect", false);
                    if (Box.state == Box.STARTED
                            || Box.state == Box.STARTING) {
                        String fb = restarting && appContext != null
                                ? Prefs.sp(appContext).getString(
                                        "kernelFallbackError", "")
                                : "";
                        if (restarting && appContext != null) {
                            Box.lastErrorDetail = Prefs.sp(
                                    appContext).getString(
                                            "kernelFallbackDetail",
                                            "");
                        }
                        // 切核/回退重连中：状态保持启动中，
                        // 不闪断开；真因提示仍落 lastError。
                        if (restarting && Box.desiredOn == 1) {
                            Box.setState(Box.STARTING,
                                    fb != null && !fb.isEmpty()
                                            ? fb : null);
                        } else {
                            Box.setState(Box.STOPPED,
                                    fb != null && !fb.isEmpty()
                                            ? fb
                                            : restarting
                                                    ? Box.lastError
                                                    : "内核进程已退出，可重新连接");
                        }
                    }
                    ConnectionLedger.clear();
                    Box.notifyChanged();
                    // 换内核/回退重启进程后自动重连（标志一处）
                    if (appContext != null && Prefs.sp(appContext)
                            .getBoolean("kernelRestartReconnect",
                                    false)) {
                        Prefs.sp(appContext).edit().remove(
                                "kernelRestartReconnect").commit();
                        new Handler(Looper.getMainLooper())
                                .postDelayed(() -> {
                            try {
                                Intent i = new Intent(appContext,
                                        VpnSvc.class).setAction(
                                                VpnSvc.ACTION_START);
                                if (android.os.Build.VERSION.SDK_INT
                                        >= android.os.Build
                                                .VERSION_CODES.O) {
                                    appContext
                                            .startForegroundService(i);
                                } else {
                                    appContext.startService(i);
                                }
                            } catch (Throwable e) {
                                Box.appendLog(
                                        "kernel restart reconnect"
                                                + " failed: " + e);
                            }
                        }, 800);
                    }
                    // 内核进程意外死亡且用户期望开：自动恢复，
                    // 5 分钟最多 3 次防崩溃循环；手动关不复活。
                    if (appContext != null && !restarting
                            && !switching
                            && Prefs.desiredOn(appContext) == 1) {
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - unexpectedDeathWindowAt > 300_000) {
                            unexpectedDeathWindowAt = nowMs;
                            unexpectedDeathRecoveries = 0;
                        }
                        if (unexpectedDeathRecoveries < 3) {
                            unexpectedDeathRecoveries++;
                            CoreLog.log(appContext, "-", "kernel-death",
                                    "auto-recover", -1,
                                    "attempt="
                                            + unexpectedDeathRecoveries);
                            Box.setState(Box.STARTING,
                                    "内核进程已退出，正在自动恢复");
                            new Handler(Looper.getMainLooper())
                                    .postDelayed(() -> {
                                try {
                                    Intent i = new Intent(appContext,
                                            VpnSvc.class).setAction(
                                                    VpnSvc.ACTION_START);
                                    if (android.os.Build.VERSION.SDK_INT
                                            >= android.os.Build
                                                    .VERSION_CODES.O) {
                                        appContext
                                                .startForegroundService(i);
                                    } else {
                                        appContext.startService(i);
                                    }
                                } catch (Throwable e) {
                                    Box.appendLog("kernel death recover"
                                            + " failed: " + e);
                                }
                            }, 800);
                        } else {
                            CoreLog.log(appContext, "-", "kernel-death",
                                    "recover-exhausted", -1, "");
                        }
                    }
                    // 自动重绑拿 snapshot（进程会被拉起）
                    if (appContext != null) {
                        new Handler(Looper.getMainLooper())
                                .postDelayed(
                                        () -> bindRetry(12),
                                        500);
                    }
                }
            };

    static synchronized void bind(Context c) {
        appContext = c.getApplicationContext();
        CoreLog.init(appContext);
        if (bound) return;
        try {
            Intent intent = new Intent(appContext,
                    KernelBridgeService.class);
            bound = appContext.bindService(intent, connection,
                    Context.BIND_AUTO_CREATE);
            CoreLog.log(appContext, "-", "bridge", "bind",
                    -1, "ok=" + bound + " gen=" + bindGen);
        } catch (Throwable e) {
            Box.appendLog("kernel bind failed: " + e);
            CoreLog.log(appContext, "-", "bridge", "bind-fail",
                    -1, String.valueOf(e));
        }
    }

    /** 杀进程后重绑重试：500ms 一试、最多约 6 秒。 */
    private static void bindRetry(int tries) {
        if (appContext == null || bridge != null) return;
        bind(appContext);
        if (tries > 0) {
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> bindRetry(tries - 1), 500);
        }
    }

    /** 显式拉起 VpnSvc 重连（新进程状态 STOPPED 起步，
     *  ACTION_START 幂等）。不依赖断开回调：主动 unbind
     *  后 onServiceDisconnected 不保证触发，旧逻辑把重连
     *  挂在该回调上，切核后标志无人消费、断了不重连。 */
    private static void startVpnForReconnect(String why) {
        if (appContext == null) return;
        if (Box.desiredOn == 0) {
            CoreLog.log(appContext, "-", "reconnect",
                    "skipped-desired-off", -1, why);
            return;
        }
        try {
            Intent i = new Intent(appContext, VpnSvc.class)
                    .setAction(VpnSvc.ACTION_START);
            if (android.os.Build.VERSION.SDK_INT
                    >= android.os.Build.VERSION_CODES.O) {
                appContext.startForegroundService(i);
            } else {
                appContext.startService(i);
            }
            CoreLog.log(appContext, "-", "reconnect",
                    "start-sent", -1, why);
        } catch (Throwable e) {
            Box.appendLog("kernel reconnect start failed: " + e);
            CoreLog.log(appContext, "-", "reconnect",
                    "start-fail", -1, String.valueOf(e));
            Box.setState(Box.STOPPED, "切换内核后重连失败");
            Box.notifyChanged();
        }
    }

    private static java.util.Set<Integer> kernelPids(
            Context c) {
        java.util.Set<Integer> out =
                new java.util.HashSet<>();
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) c
                            .getSystemService(
                                    Context.ACTIVITY_SERVICE);
            if (am != null
                    && am.getRunningAppProcesses() != null) {
                for (android.app.ActivityManager
                        .RunningAppProcessInfo p
                        : am.getRunningAppProcesses()) {
                    if (p.processName != null && p.processName
                            .endsWith(":kernel")) {
                        out.add(p.pid);
                    }
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** 重启 :kernel 进程（换引擎必走：双 Go runtime
     *  同进程加载必崩）。状态机轮询旧 pid 死亡、重绑、
     *  重连、新 pid 回推确认；快速连切只认最后一代。 */
    static void restartKernelProcess(Context c, boolean wasOn) {
        appContext = c.getApplicationContext();
        final int gen = ++switchGen;
        switching = true;
        switchWasOn = wasOn;
        switchTarget = Kernels.baseEngineId(c);
        switchStartAt = System.currentTimeMillis();
        switchAttempts = 0;
        switchStartSentAt = 0;
        switchOldPids.clear();
        switchOldPids.addAll(kernelPids(c));
        Prefs.saveGroupSelected(c, Box.groupSelected);
        // 旧代际命令回调全部作废，不串代际假成功
        for (Callback cb : pending.values()) {
            try {
                cb.onResult(false, "", "kernel switching");
            } catch (Throwable ignored) { }
        }
        pending.clear();
        ConnectionLedger.clear();
        Box.uplink = 0;
        Box.downlink = 0;
        Box.connectionsIn = 0;
        Box.connectionsOut = 0;
        if (wasOn) {
            Prefs.sp(c).edit().putBoolean(
                    "kernelRestartReconnect", true).commit();
            Box.desiredOn = 1;
            Box.desiredLocalAt = System.currentTimeMillis();
            Box.setState(Box.STARTING, null);
        }
        Box.notifyChanged();
        CoreLog.log(c, switchTarget, "switch", "begin", -1,
                "gen=" + gen + " wasOn=" + wasOn
                        + " oldPids=" + switchOldPids
                        + " mode=" + Prefs.mode(c)
                        + " groups=" + Box.groupSelected.size());
        bindGen++;
        connectedGen = -1;
        restartAt = System.currentTimeMillis();
        unbind(c);
        for (int pid : switchOldPids) {
            try {
                android.os.Process.killProcess(pid);
            } catch (Throwable ignored) { }
        }
        Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(() -> switchTick(gen), 250);
    }

    private static void switchTick(int gen) {
        if (gen != switchGen || !switching
                || appContext == null) return;
        long elapsed = System.currentTimeMillis()
                - switchStartAt;
        java.util.Set<Integer> alive = kernelPids(appContext);
        boolean oldAlive = false;
        for (int pid : switchOldPids) {
            if (alive.contains(pid)) oldAlive = true;
        }
        // 回退改了目标引擎：本代际让位给回退重启
        String nowTarget = Kernels.baseEngineId(appContext);
        if (!nowTarget.equals(switchTarget)
                && elapsed > 3000) {
            CoreLog.log(appContext, switchTarget, "switch",
                    "superseded-fallback", elapsed,
                    "gen=" + gen + " now=" + nowTarget);
            switching = false;
            return;
        }
        boolean wantOn = switchWasOn || Box.desiredOn == 1;
        if (oldAlive && elapsed < 6000) {
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> switchTick(gen), 250);
            return;
        }
        if (oldAlive) {
            CoreLog.log(appContext, switchTarget, "switch",
                    "old-pid-timeout", elapsed,
                    "gen=" + gen + " alive=" + alive);
            for (int pid : switchOldPids) {
                if (alive.contains(pid)) {
                    try {
                        android.os.Process.killProcess(pid);
                    } catch (Throwable ignored) { }
                }
            }
        }
        if (bridge == null) bind(appContext);
        if (!wantOn) {
            if (bridge != null
                    && !switchOldPids.contains(lastBridgePid)
                    && lastBridgeAt >= switchStartAt) {
                switching = false;
                CoreLog.log(appContext, switchTarget,
                        "switch", "ok-disconnected", elapsed,
                        "gen=" + gen + " newPid="
                                + lastBridgePid);
                Box.notifyChanged();
                return;
            }
            if (elapsed > 12000) {
                switching = false;
                CoreLog.log(appContext, switchTarget,
                        "switch", "bridge-timeout", elapsed,
                        "gen=" + gen);
                return;
            }
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> switchTick(gen), 300);
            return;
        }
        // 已连接切换/断开中排队连接：发启动并等新 pid
        // 回推 STARTED；4 秒无确认重试，最多 3 次。
        boolean acked = lastBridgeAt >= switchStartAt
                && !switchOldPids.contains(lastBridgePid)
                && lastBridgePid > 0;
        if (acked && Box.state == Box.STARTED) {
            switching = false;
            Prefs.sp(appContext).edit().remove(
                    "kernelRestartReconnect").commit();
            CoreLog.log(appContext, switchTarget, "switch",
                    "ok", elapsed, "gen=" + gen
                            + " newPid=" + lastBridgePid
                            + " attempts=" + switchAttempts);
            Box.notifyChanged();
            return;
        }
        if (acked && Box.state == Box.STOPPED
                && switchAttempts > 0
                && System.currentTimeMillis()
                        - switchStartSentAt > 3000
                && Box.lastError != null
                && !Box.lastError.isEmpty()) {
            switching = false;
            Box.desiredOn = 0;
            CoreLog.log(appContext, switchTarget, "switch",
                    "fail", elapsed, "gen=" + gen
                            + " err=" + Box.lastError);
            Box.notifyChanged();
            return;
        }
        if (switchAttempts == 0
                || System.currentTimeMillis()
                        - switchStartSentAt > 4000) {
            if (switchAttempts >= 3 || elapsed > 25000) {
                switching = false;
                Box.desiredOn = 0;
                Box.setState(Box.STOPPED,
                        "切换内核超时，请重新连接");
                Prefs.sp(appContext).edit().remove(
                        "kernelRestartReconnect").commit();
                CoreLog.log(appContext, switchTarget,
                        "switch", "timeout", elapsed,
                        "gen=" + gen + " attempts="
                                + switchAttempts
                                + " state=" + Box.state
                                + " bridgePid=" + lastBridgePid);
                Box.notifyChanged();
                return;
            }
            switchAttempts++;
            switchStartSentAt = System.currentTimeMillis();
            Prefs.sp(appContext).edit().remove(
                    "kernelRestartReconnect").commit();
            CoreLog.log(appContext, switchTarget, "switch",
                    "start-attempt", elapsed,
                    "gen=" + gen + " attempt="
                            + switchAttempts);
            startVpnForReconnect("kernel-switch gen=" + gen
                    + " attempt=" + switchAttempts);
        }
        new Handler(Looper.getMainLooper())
                .postDelayed(() -> switchTick(gen), 300);
    }

    static synchronized void unbind(Context c) {
        if (!bound) return;
        try {
            sendRaw(KernelBridgeService.MSG_UNREGISTER, null);
            c.getApplicationContext()
                    .unbindService(connection);
        } catch (Throwable ignored) { }
        bound = false;
        bridge = null;
    }

    private static void sendRaw(int what, String json) {
        Messenger target = bridge;
        if (target == null) return;
        try {
            Message m = Message.obtain(null, what);
            m.replyTo = inbox;
            if (json != null) {
                Bundle b = new Bundle();
                b.putString("json", json);
                m.setData(b);
            }
            target.send(m);
        } catch (Throwable e) {
            Box.appendLog("kernel send failed: " + e);
        }
    }

    static void command(String cmd, JSONObject args,
            Callback cb) {
        long reqId = reqSeq.incrementAndGet();
        if (cb != null) pending.put(reqId, cb);
        try {
            JSONObject o = new JSONObject();
            o.put("reqId", reqId);
            o.put("cmd", cmd);
            o.put("args", args == null
                    ? new JSONObject() : args);
            if (bridge == null && appContext != null) {
                bind(appContext);
            }
            sendRaw(KernelBridgeService.MSG_COMMAND,
                    o.toString());
            if (bridge == null && cb != null) {
                pending.remove(reqId);
                cb.onResult(false, "", "内核进程未就绪");
            }
        } catch (Throwable e) {
            pending.remove(reqId);
            if (cb != null) {
                cb.onResult(false, "", String.valueOf(e));
            }
        }
    }

    /** 同步校验（订阅更新/导入在后台线程调用）。 */
    static String checkConfigSync(Context c, String content) {
        try {
            File f = new File(c.getCacheDir(),
                    "kernel_check_" + System.nanoTime()
                            + ".json");
            try (FileOutputStream out =
                         new FileOutputStream(f)) {
                out.write(content.getBytes(
                        StandardCharsets.UTF_8));
            }
            CountDownLatch latch = new CountDownLatch(1);
            String[] error = {"内核进程未就绪"};
            JSONObject args = new JSONObject();
            args.put("path", f.getAbsolutePath());
            // 确保已绑定（绑定异步，等连接回调后再发）
            bind(c);
            long deadline = System.currentTimeMillis() + 10000;
            while (bridge == null
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            command("checkConfig", args, (ok, result, err) -> {
                error[0] = ok ? null : err;
                latch.countDown();
            });
            latch.await(30, TimeUnit.SECONDS);
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return error[0];
        } catch (Throwable e) {
            return String.valueOf(e);
        }
    }

    private static void applyEvent(JSONObject event)
            throws Exception {
        long seq = event.optLong("seq");
        String kind = event.optString("kind");
        JSONObject s = event.optJSONObject("state");
        if (s != null) applyState(s);
        if ("snapshot".equals(kind)) {
            ConnectionLedger.applySnapshot(seq,
                    event.optJSONArray("connections"));
        } else {
            boolean ok = ConnectionLedger.applyDelta(seq,
                    event.optJSONArray("upserts"),
                    event.optJSONArray("removes"));
            if (!ok) {
                sendRaw(KernelBridgeService.MSG_RESYNC, null);
                return;
            }
        }
        Box.notifyChanged();
    }

    private static void applyState(JSONObject s) {
        lastBridgePid = s.optInt("pid", -1);
        lastBridgeAt = System.currentTimeMillis();
        Box.state = s.optInt("state", Box.STOPPED);
        if (Box.state == Box.STARTED) unexpectedDeathRecoveries = 0;
        int desired = s.optInt("desiredOn", -1);
        // 本地刚点期望优先：3 秒内迟到镜像不许抢回开关
        if (desired != -1) {
            long age = System.currentTimeMillis()
                    - Box.desiredLocalAt;
            if (age < 3000 && desired != Box.desiredOn
                    && Box.desiredOn >= 0) {
                CoreLog.log(appContext, "-", "desired-mirror",
                        "ignored-stale", age,
                        "mirror=" + desired
                                + " local=" + Box.desiredOn);
            } else if (appContext != null
                    && Prefs.desiredOn(appContext) >= 0
                    && desired != Prefs.desiredOn(appContext)) {
                CoreLog.log(appContext, "-", "desired-mirror",
                        "drift-ignored", -1,
                        "mirror=" + desired + " persisted="
                                + Prefs.desiredOn(appContext));
                Box.desiredOn = Prefs.desiredOn(appContext);
            } else {
                Box.desiredOn = desired;
            }
        }
        // VPN 真死 + 自动连接关：清 desired，不留假连接
        if (appContext != null && Box.state == Box.STOPPED
                && !Prefs.autoConnect(appContext)
                && System.currentTimeMillis()
                        - Box.desiredLocalAt > 3000
                && Prefs.desiredOn(appContext) == 1) {
            Box.desiredOn = 0;
            Prefs.setDesiredOn(appContext, 0);
            CoreLog.log(appContext, "-", "fake-state",
                    "cleared", -1, "bridge-stopped");
        }
        Box.manualControl = s.optBoolean("manualControl");
        Box.lastError = s.isNull("lastError") ? null
                : s.optString("lastError");
        Box.lastErrorDetail = s.isNull("lastErrorDetail")
                ? null : s.optString("lastErrorDetail");
        Box.lastErrorKind = s.optString("lastErrorKind");
        Box.startedAt = s.optLong("startedAt");
        Box.uplink = s.optLong("uplink");
        Box.downlink = s.optLong("downlink");
        Box.uplinkTotal = s.optLong("uplinkTotal");
        Box.downlinkTotal = s.optLong("downlinkTotal");
        Box.connectionsIn = s.optInt("connectionsIn");
        Box.connectionsOut = s.optInt("connectionsOut");
        Box.memory = s.optLong("memory");
        Box.goroutines = s.optInt("goroutines");
        Box.delayKind = s.optString("delayKind");
        Box.tcpTesting = s.optBoolean("tcpTesting");
        Box.proxyTesting = s.optBoolean("proxyTesting");
        Box.testProgressDone = s.optInt("testDone");
        Box.testProgressTotal = s.optInt("testTotal");
        Box.delayAnomaly = s.optBoolean("delayAnomaly");
        Box.mirrorClientReady = s.optBoolean("clientReady");
        JSONObject groups = s.optJSONObject("groupSelected");
        if (groups != null) {
            Map<String, String> next = new HashMap<>();
            java.util.Iterator<String> keys = groups.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                next.put(k, groups.optString(k));
            }
            // 新进程空选择不许清掉主进程保留的选中节点
            if (!next.isEmpty()) {
                Box.groupSelected.clear();
                Box.groupSelected.putAll(next);
                if (appContext != null) {
                    Prefs.saveGroupSelected(appContext, next);
                }
            }
        }
        JSONObject delays = s.optJSONObject("delays");
        if (delays != null && delays.length() > 0) {
            java.util.Iterator<String> keys = delays.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Box.delays.put(k, delays.optInt(k));
            }
        }
    }
}
