package com.jamie.proxy;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLongArray;

import io.nekohasekai.libbox.Connection;
import io.nekohasekai.libbox.ProcessInfo;
import io.nekohasekai.libbox.StringIterator;

/**
 * 内核进程（:kernel）桥：VpnSvc 与 libbox 只在此进程加载，
 * 主进程 UI 经 Messenger IPC 指挥与订阅。
 * 事件直推：注册先 snapshot，之后增量 delta（连接
 * upsert/remove + 状态），seq 连续，跳号 resync；
 * 背压=合并待推只留最新（50ms 窗），队列不堆积。
 */
public class KernelBridgeService extends Service {
    static final int MSG_REGISTER = 1;
    static final int MSG_UNREGISTER = 2;
    static final int MSG_COMMAND = 3;
    static final int MSG_RESYNC = 4;
    static final int MSG_EVENT = 10;
    static final int MSG_REPLY = 11;

    private final Handler handler =
            new Handler(Looper.getMainLooper());
    private final Messenger messenger =
            new Messenger(new Incoming());
    private Messenger client;
    private long seq = 0;
    private boolean pushScheduled = false;
    private Map<String, String> lastConnJson =
            new LinkedHashMap<>();
    private String lastStateJson = "";

    private final Box.Listener boxListener = this::schedulePush;

    @Override public void onCreate() {
        super.onCreate();
        Box.addListener(boxListener);
    }

    @Override public void onDestroy() {
        Box.removeListener(boxListener);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    private final class Incoming extends Handler {
        Incoming() { super(Looper.getMainLooper()); }

        @Override public void handleMessage(Message msg) {
            switch (msg.what) {
                case MSG_REGISTER:
                    client = msg.replyTo;
                    CoreLog.log(KernelBridgeService.this,
                            Kernels.baseEngineId(
                                    KernelBridgeService.this),
                            "bridge-register", "ok", -1,
                            "selected=" + Kernels.currentId(
                                    KernelBridgeService.this)
                                    + " actual=" + Kernels
                                    .baseEngineId(
                                            KernelBridgeService
                                                    .this));
                    lastConnJson = new LinkedHashMap<>();
                    lastStateJson = "";
                    push(true);
                    break;
                case MSG_UNREGISTER:
                    if (client != null && msg.replyTo != null
                            && client.getBinder()
                            == msg.replyTo.getBinder()) {
                        client = null;
                    }
                    break;
                case MSG_RESYNC:
                    lastConnJson = new LinkedHashMap<>();
                    lastStateJson = "";
                    push(true);
                    break;
                case MSG_COMMAND: {
                    Bundle b = msg.getData();
                    String json = b == null ? null
                            : b.getString("json");
                    Messenger replyTo = msg.replyTo;
                    new Thread(() -> runCommand(json, replyTo),
                            "kernel-command").start();
                    break;
                }
                default:
                    super.handleMessage(msg);
            }
        }
    }

    private void runCommand(String json, Messenger replyTo) {
        long reqId = 0;
        boolean ok = false;
        String result = "";
        String error = "";
        try {
            JSONObject o = new JSONObject(
                    json == null ? "{}" : json);
            reqId = o.optLong("reqId");
            String cmd = o.optString("cmd");
            JSONObject args = o.optJSONObject("args");
            if (args == null) args = new JSONObject();
            Kernel kernel = Kernels.current(this);
            switch (cmd) {
                case "select":
                    ok = kernel.selectOutbound(
                            args.optString("group"),
                            args.optString("tag"));
                    if (!ok) error = "select failed";
                    break;
                case "urlTest": {
                    Store.ConfigMeta meta = Store.selected(this);
                    String content = meta == null ? null
                            : Store.read(this, meta.id);
                    ok = content != null && kernel.urlTest(
                            Store.testItems(this, content));
                    result = ok ? "proxy" : "";
                    if (!ok) error = "urlTest unavailable";
                    break;
                }
                case "tcpTest":
                    ok = kernel.tcpTest(this);
                    result = ok ? "tcp" : "";
                    if (!ok) error = "no nodes";
                    break;
                case "connectClient":
                    kernel.connectClient(this);
                    ok = true;
                    break;
                case "clearRemoteLogs":
                    kernel.clearRemoteLogs();
                    ok = true;
                    break;
                case "checkConfig": {
                    String path = args.optString("path");
                    String content = readFile(path);
                    String err = kernel.checkConfig(
                            this, content);
                    ok = err == null;
                    error = err == null ? "" : err;
                    break;
                }
                case "setDesired":
                    Box.desiredOn = args.optInt("desired", -1);
                    if (args.optBoolean("manual")) {
                        Box.manualControl = true;
                    }
                    Box.notifyChanged();
                    ok = true;
                    break;
                case "ping":
                    ok = true;
                    result = kernel.id() + " "
                            + kernel.version(this);
                    break;
                default:
                    error = "unknown command " + cmd;
            }
        } catch (Throwable e) {
            error = String.valueOf(e);
        }
        if (replyTo == null) return;
        try {
            JSONObject r = new JSONObject();
            r.put("reqId", reqId);
            r.put("ok", ok);
            r.put("result", result);
            r.put("error", error);
            Message m = Message.obtain(null, MSG_REPLY);
            Bundle b = new Bundle();
            b.putString("json", r.toString());
            m.setData(b);
            replyTo.send(m);
        } catch (Exception ignored) { }
    }

    private static String readFile(String path) throws Exception {
        File f = new File(path);
        byte[] buf = new byte[(int) f.length()];
        try (java.io.FileInputStream in =
                     new java.io.FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return new String(buf, 0, off,
                    StandardCharsets.UTF_8);
        }
    }

    private void schedulePush() {
        KernelStateFile.maybeWrite(this);
        handler.post(() -> {
            if (pushScheduled) return;
            pushScheduled = true;
            handler.postDelayed(() -> {
                pushScheduled = false;
                push(false);
            }, 50);
        });
    }

    private synchronized void push(boolean snapshot) {
        Messenger target = client;
        if (target == null) return;
        try {
            JSONObject state = stateJson();
            String stateStr = state.toString();
            Map<String, JSONObject> conns = connRecords();
            JSONObject event = new JSONObject();
            event.put("seq", ++seq);
            event.put("state", state);
            if (snapshot) {
                event.put("kind", "snapshot");
                JSONArray arr = new JSONArray();
                Map<String, String> next =
                        new LinkedHashMap<>();
                for (Map.Entry<String, JSONObject> e
                        : conns.entrySet()) {
                    arr.put(e.getValue());
                    next.put(e.getKey(),
                            e.getValue().toString());
                }
                event.put("connections", arr);
                lastConnJson = next;
            } else {
                event.put("kind", "delta");
                JSONArray upserts = new JSONArray();
                JSONArray removes = new JSONArray();
                Map<String, String> next =
                        new LinkedHashMap<>();
                for (Map.Entry<String, JSONObject> e
                        : conns.entrySet()) {
                    String s = e.getValue().toString();
                    next.put(e.getKey(), s);
                    if (!s.equals(lastConnJson.get(e.getKey()))) {
                        upserts.put(e.getValue());
                    }
                }
                for (String id : lastConnJson.keySet()) {
                    if (!next.containsKey(id)) removes.put(id);
                }
                event.put("upserts", upserts);
                event.put("removes", removes);
                lastConnJson = next;
                if (upserts.length() == 0
                        && removes.length() == 0
                        && stateStr.equals(lastStateJson)) {
                    seq--; // 无变化不推、不占 seq
                    return;
                }
            }
            lastStateJson = stateStr;
            Message m = Message.obtain(null, MSG_EVENT);
            Bundle b = new Bundle();
            b.putString("json", event.toString());
            m.setData(b);
            target.send(m);
        } catch (RemoteException e) {
            client = null;
        } catch (Throwable e) {
            Box.appendLog("kernel bridge push failed: " + e);
        }
    }

    private JSONObject stateJson() throws Exception {
        JSONObject s = new JSONObject();
        s.put("state", Box.state);
        s.put("pid", android.os.Process.myPid());
        s.put("engine", Kernels.baseEngineId(this));
        s.put("desiredOn", Box.desiredOn);
        s.put("manualControl", Box.manualControl);
        s.put("lastError", Box.lastError == null
                ? JSONObject.NULL : Box.lastError);
        s.put("lastErrorDetail", Box.lastErrorDetail == null
                ? JSONObject.NULL : Box.lastErrorDetail);
        s.put("lastErrorKind", Box.lastErrorKind);
        s.put("startedAt", Box.startedAt);
        s.put("uplink", Box.uplink);
        s.put("downlink", Box.downlink);
        s.put("uplinkTotal", Box.uplinkTotal);
        s.put("downlinkTotal", Box.downlinkTotal);
        s.put("connectionsIn", Box.connectionsIn);
        s.put("connectionsOut", Box.connectionsOut);
        s.put("memory", Box.memory);
        s.put("goroutines", Box.goroutines);
        s.put("delayKind", Box.delayKind);
        s.put("tcpTesting", Box.tcpTesting);
        s.put("proxyTesting", Box.proxyTesting);
        s.put("testDone", Box.testProgressDone);
        s.put("testTotal", Box.testProgressTotal);
        s.put("delayAnomaly", Box.delayAnomaly);
        s.put("clientReady", MihomoEngine.running
                || ConcordEngine.running || Box.clientReady());
        JSONObject groups = new JSONObject();
        for (Map.Entry<String, String> e
                : Box.groupSelected.entrySet()) {
            groups.put(e.getKey(), e.getValue());
        }
        s.put("groupSelected", groups);
        JSONObject delays = new JSONObject();
        for (Map.Entry<String, Integer> e
                : Box.delays.entrySet()) {
            delays.put(e.getKey(), e.getValue().intValue());
        }
        s.put("delays", delays);
        return s;
    }

    private Map<String, JSONObject> connRecords() {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        for (JSONObject rec : DnsLedger.snapshot()) {
            out.put(rec.optString("id"), rec);
        }
        if (ConcordEngine.running) {
            for (JSONObject rec : ConcordEngine.records) {
                out.put(rec.optString("id"), rec);
            }
            return out;
        }
        if (MihomoEngine.running) {
            for (JSONObject rec : MihomoEngine.records) {
                out.put(rec.optString("id"), rec);
            }
            return out;
        }
        List<Connection> snapshot = Box.connections;
        for (Connection c : snapshot) {
            try {
                JSONObject cm = new JSONObject();
                String id = c.getID();
                cm.put("id", id == null ? "" : id);
                String dest = c.getDomain();
                if (dest == null || dest.isEmpty()) {
                    dest = c.getDestination();
                }
                cm.put("destination",
                        dest == null ? "" : dest);
                cm.put("outbound", nz(c.getOutbound()));
                cm.put("rule", nz(c.getRule()));
                cm.put("network", nz(c.getNetwork()));
                cm.put("protocol", nz(c.getProtocol()));
                cm.put("outboundType", nz(c.getOutboundType()));
                cm.put("createdAt", c.getCreatedAt());
                Long closedAt = Box.connClosedAt.get(id);
                cm.put("closedAt",
                        closedAt == null ? 0L : closedAt);
                Long lastActive = Box.connLastActive.get(id);
                cm.put("lastActiveAt",
                        lastActive == null ? 0L : lastActive);
                AtomicLongArray traffic =
                        Box.connTraffic.get(id);
                cm.put("uplinkTotal", traffic != null
                        ? traffic.get(0) : c.getUplinkTotal());
                cm.put("downlinkTotal", traffic != null
                        ? traffic.get(1)
                        : c.getDownlinkTotal());
                cm.put("source", nz(c.getSource()));
                cm.put("destAddr", nz(c.getDestination()));
                cm.put("domain", nz(c.getDomain()));
                cm.put("inbound", nz(c.getInbound()));
                cm.put("ipVersion", (long) c.getIPVersion());
                JSONArray chain = new JSONArray();
                try {
                    StringIterator cit = c.chain();
                    while (cit != null && cit.hasNext()) {
                        chain.put(cit.next());
                    }
                } catch (Throwable ignored) { }
                cm.put("chain", chain);
                long uid = 0, pid = 0;
                String pkg = "";
                try {
                    ProcessInfo pi = c.getProcessInfo();
                    if (pi != null) {
                        uid = pi.getUserID();
                        pid = pi.getProcessID();
                        StringIterator it = pi.packageNames();
                        if (it != null && it.hasNext()) {
                            pkg = it.next();
                        }
                        if ((pkg == null || pkg.isEmpty())
                                && pi.getUserName() != null
                                && pi.getUserName()
                                        .contains(".")) {
                            pkg = pi.getUserName();
                        }
                        if ((pkg == null || pkg.isEmpty())
                                && pi.getProcessPath() != null
                                && pi.getProcessPath().contains(".")) {
                            String path = pi.getProcessPath();
                            pkg = path.substring(
                                    path.lastIndexOf('/') + 1);
                        }
                    }
                } catch (Throwable ignored) { }
                cm.put("uid", uid);
                cm.put("pid", pid);
                cm.put("appPackage", pkg == null ? "" : pkg);
                Integer nodeDelay = Box.delays.get(
                        c.getOutbound());
                cm.put("delay", nodeDelay == null
                        || nodeDelay <= 0 ? 0 : nodeDelay);
                out.put(cm.optString("id"), cm);
            } catch (Throwable ignored) { }
        }
        return out;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}

/**
 * 内核状态落盘：磁贴/小部件/开机在主进程读此文件判状态，
 * 不再读同进程静态 Box.state（跨进程必陈旧）。
 */
final class KernelStateFile {
    private KernelStateFile() {}

    private static long lastWriteAt = 0;
    private static String lastJson = "";

    static synchronized void maybeWrite(Context c) {
        long now = System.currentTimeMillis();
        if (now - lastWriteAt < 250) return;
        write(c);
    }

    static synchronized void write(Context c) {
        try {
            JSONObject o = new JSONObject();
            o.put("state", Box.state);
            o.put("desiredOn", Box.desiredOn);
            o.put("startedAt", Box.startedAt);
            o.put("at", System.currentTimeMillis());
            String json = o.toString();
            // at 每次都变，只比状态三字段防无谓写盘
            String key = Box.state + "|" + Box.desiredOn
                    + "|" + Box.startedAt;
            if (key.equals(lastJson)) return;
            lastJson = key;
            lastWriteAt = System.currentTimeMillis();
            File f = new File(c.getFilesDir(),
                    "kernel_state.json");
            File tmp = new File(c.getFilesDir(),
                    "kernel_state.json.tmp");
            try (FileOutputStream out =
                         new FileOutputStream(tmp)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) {
                try (FileOutputStream out =
                             new FileOutputStream(f)) {
                    out.write(json.getBytes(
                            StandardCharsets.UTF_8));
                }
            }
        } catch (Throwable ignored) { }
    }

    /** 主进程读状态；文件不存在/损坏返回 STOPPED。 */
    static int readState(Context c) {
        try {
            File f = new File(c.getFilesDir(),
                    "kernel_state.json");
            if (!f.exists()) return Box.STOPPED;
            byte[] buf = new byte[(int) f.length()];
            try (java.io.FileInputStream in =
                         new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off,
                            buf.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            JSONObject o = new JSONObject(new String(buf,
                    StandardCharsets.UTF_8));
            return o.optInt("state", Box.STOPPED);
        } catch (Throwable e) {
            return Box.STOPPED;
        }
    }

    static boolean isOn(Context c) {
        int s = readState(c);
        return s == Box.STARTED || s == Box.STARTING;
    }
}
