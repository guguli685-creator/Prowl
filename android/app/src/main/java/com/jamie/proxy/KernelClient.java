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

    /** 重启 :kernel 进程（换引擎必走：双 Go runtime
     *  同进程加载必崩）。杀进程后自动重绑，wasOn 时
     *  显式调度断联重连并同步状态为启动中。 */
    static void restartKernelProcess(Context c, boolean wasOn) {
        appContext = c.getApplicationContext();
        if (wasOn) {
            Prefs.sp(c).edit().putBoolean(
                    "kernelRestartReconnect", true).commit();
            Box.desiredOn = 1;
            Box.desiredLocalAt = System.currentTimeMillis();
            // 状态先如实切启动中，不留旧内核假连接
            Box.setState(Box.STARTING, null);
            ConnectionLedger.clear();
            Box.notifyChanged();
        }
        Box.appendLog("restart kernel process reconnect=" + wasOn);
        CoreLog.log(c, Kernels.baseEngineId(c),
                "restart-process", "info", -1,
                "reconnect=" + wasOn);
        bindGen++;
        connectedGen = -1;
        restartAt = System.currentTimeMillis();
        unbind(c);
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) c
                            .getSystemService(
                                    Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (android.app.ActivityManager
                        .RunningAppProcessInfo p
                        : am.getRunningAppProcesses()) {
                    if (p.processName != null && p.processName
                            .endsWith(":kernel")) {
                        android.os.Process.killProcess(p.pid);
                    }
                }
            }
        } catch (Throwable e) {
            Box.appendLog("kill kernel process failed: " + e);
        }
        final int gen = bindGen;
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> bindRetry(12), 600);
        if (wasOn) {
            // 显式重连：等旧进程死透再拉新进程 VpnSvc；
            // 代次守卫，连续切核只认最后一次。
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> {
                        if (gen != bindGen) return;
                        Prefs.sp(appContext).edit().remove(
                                "kernelRestartReconnect")
                                .commit();
                        startVpnForReconnect(
                                "kernel-switch gen=" + gen);
                    }, 900);
        }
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
        Box.state = s.optInt("state", Box.STOPPED);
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
            } else {
                Box.desiredOn = desired;
            }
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
            Box.groupSelected.clear();
            Box.groupSelected.putAll(next);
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
