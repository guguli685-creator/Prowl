package com.jamie.proxy;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Concord 运行引擎（:kernel 进程）：C ABI 会话 + JSON-RPC 2.0，
 * traffic/connection 事件直推映射统一账本（吸收
 * concord-net/FlClash 的 watch+credit 结构，代码自写）。
 * 字段真实：chains/rule/uid/process/timing/ended 原样透传；
 * 内核不提供的标未知，不编造。
 */
final class ConcordEngine {
    private ConcordEngine() {}

    static volatile boolean running = false;
    static volatile List<JSONObject> records = new ArrayList<>();
    private static volatile long session = 0;
    private static final AtomicLong nextId = new AtomicLong(1);
    private static final Map<Long, JSONObject[]> pending =
            new ConcurrentHashMap<>();
    private static final Map<Long, String> subs =
            new ConcurrentHashMap<>();
    private static final Map<String, JSONObject> live =
            new LinkedHashMap<>();
    private static final Map<String, Long> lastActive =
            new LinkedHashMap<>();
    private static boolean trafficLogged, trafficNonzeroLogged;

    static File homeDir(Context c) {
        File dir = new File(c.getFilesDir(), "concord");
        if (!dir.exists()) dir.mkdirs();
        // 内置 geodata 拷入（与 mihomo 同资产，离线可用）
        String[][] geo = {{"geoip.metadb", "geoip.metadb"},
                {"geosite.dat", "geosite.dat"},
                {"geosite.dat", "GeoSite.dat"}};
        for (String[] pair : geo) {
            File out = new File(dir, pair[1]);
            if (out.exists() && out.length() > 0) continue;
            try (InputStream in = c.getAssets()
                    .open("mihomo/" + pair[0]);
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            } catch (Throwable e) {
                Box.appendLog("concord geodata copy failed "
                        + pair[1] + ": " + e);
            }
        }
        return dir;
    }

    /** 剥 mihomo 专有段：external-controller/secret/geodata/
     *  profile/tun 块（TUN 由 tun.start 交 fd，不走 YAML）。 */
    static String adaptYaml(String yaml) {
        StringBuilder out = new StringBuilder();
        boolean inTun = false;
        for (String line : yaml.split("\n", -1)) {
            if (line.startsWith("tun:")) { inTun = true; continue; }
            if (inTun) {
                if (line.startsWith("  ") || line.isEmpty()) continue;
                inTun = false;
            }
            if (line.startsWith("external-controller:")
                    || line.startsWith("secret:")
                    || line.startsWith("geodata-mode:")
                    || line.startsWith("geo-auto-update:")
                    || line.startsWith("profile:")
                    || line.startsWith("  store-selected:")
                    || line.startsWith("  store-fake-ip:")) {
                continue;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    static synchronized String start(Context c, String yaml,
            String entry, int tunFd, int mtu, boolean ipv6,
            String configId,
            Map<String, String> defaultSelections) {
        if (!ConcordNative.ensureLoaded()) {
            return "concord load: " + ConcordNative.loadError();
        }
        try {
            File home = homeDir(c);
            File cfg = new File(home, "config.yaml");
            try (OutputStream os = new FileOutputStream(cfg)) {
                os.write(adaptYaml(yaml)
                        .getBytes(StandardCharsets.UTF_8));
            }
            Box.step("concord-native-start");
            if (ConcordNative.nativeStart() != 0) {
                return "concord core start failed";
            }
            session = ConcordNative.nativeOpen();
            if (session == 0) return "concord session open failed";
            JSONObject hello = call("core.hello", new JSONObject()
                    .put("protocol", new JSONObject()
                            .put("min", 1).put("max", 1))
                    .put("client", new JSONObject()
                            .put("name", "Prowl")
                            .put("version", "0.67")), 6000);
            Box.appendLog("concord hello: " + hello
                    .optJSONObject("server"));
            call("core.init", new JSONObject()
                    .put("home", home.getAbsolutePath())
                    .put("sdkInt", Build.VERSION.SDK_INT), 6000);
            // 选择一处来源：托管 default 打底，壳当前选择
            // 覆盖。旧版只传 Box.groupSelected，断开切换
            // 重启进程后为空，组落首成员（可能是 DIRECT）。
            JSONObject selection = new JSONObject();
            if (defaultSelections != null) {
                for (Map.Entry<String, String> e
                        : defaultSelections.entrySet()) {
                    selection.put(e.getKey(), e.getValue());
                    Box.groupSelected.put(e.getKey(),
                            e.getValue());
                }
            }
            // 不再把 Box.groupSelected 全量覆盖：旧组/
            // 已删节点残留会污染 config.apply。选择已由
            // MihomoYaml 按成员校验后进 defaultSelections。
            CoreLog.log(c, "concord", "selection", "info", -1,
                    "groups=" + selection.length());
            Box.step("concord-config-apply");
            JSONObject applied = call("config.apply",
                    new JSONObject().put("source", new JSONObject()
                            .put("whole", new JSONObject()
                                    .put("path",
                                            cfg.getAbsolutePath())
                                    .put("selection", selection)
                                    .put("label", configId))),
                    30000);
            CoreLog.log(c, "concord", "config-apply", "ok",
                    -1, "warnings=" + (applied
                            .optJSONArray("warnings") == null
                            ? 0 : applied.optJSONArray(
                                    "warnings").length()));
            JSONArray warnings = applied.optJSONArray("warnings");
            if (warnings != null && warnings.length() > 0) {
                Box.appendLog("concord apply warnings: "
                        + warnings.length() + " "
                        + warnings.optJSONObject(0));
            }
            call("engine.start", new JSONObject(), 15000);
            CoreLog.log(c, "concord", "engine-start", "ok",
                    -1, "");
            long handle = ConcordNative.nativeAdoptFd(tunFd);
            if (handle == 0) return "concord adopt fd failed";
            JSONArray address = new JSONArray()
                    .put("172.19.0.1/30");
            if (ipv6) address.put("fdfe:dcba:9876::1/126");
            Box.step("concord-tun-start");
            call("tun.start", new JSONObject()
                    .put("source", new JSONObject()
                            .put("kind", "inherited")
                            .put("handle", handle))
                    .put("mtu", mtu)
                    .put("address", address)
                    .put("dns", new JSONArray()
                            .put("172.19.0.2")), 15000);
            CoreLog.log(c, "concord", "tun-start", "ok",
                    -1, "mtu=" + mtu + " ipv6=" + ipv6);
            // engine.start 不报错不等于 TUN 起来：查 faults
            JSONObject state = call("engine.state",
                    new JSONObject().put("credit", 1), 6000);
            JSONObject snap = state.optJSONObject("snapshot");
            JSONArray faults = snap == null ? null
                    : snap.optJSONArray("faults");
            if (faults != null && faults.length() > 0) {
                return "concord service fault: "
                        + faults.optJSONObject(0);
            }
            synchronized (live) {
                live.clear();
                lastActive.clear();
            }
            records = new ArrayList<>();
            DnsLedger.clear();
            running = true;
            trafficLogged = false;
            trafficNonzeroLogged = false;
            JSONObject traffic = call("traffic.watch",
                    new JSONObject().put("intervalMs", 250)
                            .put("credit", 64)
                            .put("maxBatchMs", 16), 6000);
            subs.put(traffic.optLong("sub"), "traffic");
            // 订阅快照先上屏，不等首个事件
            JSONObject tsnap = traffic.optJSONObject("snapshot");
            if (tsnap != null) applyTraffic(tsnap);
            CoreLog.log(c, "concord", "traffic-watch", "ok",
                    -1, "sub=" + traffic.optLong("sub"));
            JSONObject conn = call("connection.watch",
                    new JSONObject().put("credit", 64)
                            .put("maxBatchMs", 16), 6000);
            subs.put(conn.optLong("sub"), "connection");
            // DNS 记录采集：容错订阅 log.watch，不支持只
            // 落 CoreLog，不影响启动
            try {
                JSONObject log = call("log.watch",
                        new JSONObject().put("level", "info")
                                .put("credit", 64)
                                .put("maxBatchMs", 16), 6000);
                subs.put(log.optLong("sub"), "log");
                CoreLog.log(c, "concord", "dns-log", "ok", -1,
                        "sub=" + log.optLong("sub"));
            } catch (Throwable e) {
                CoreLog.log(c, "concord", "dns-log", "fail", -1,
                        String.valueOf(e));
            }
            JSONObject csnap = conn.optJSONObject("snapshot");
            if (csnap != null) applyOpened(
                    csnap.optJSONArray("connections"));
            CoreLog.log(c, "concord", "tun-verify", "ok",
                    -1, "fd=" + tunFd + " addr=172.19.0.1/30"
                            + " dns=172.19.0.2 mtu=" + mtu);
            Box.step("concord-started");
            return null;
        } catch (Throwable e) {
            Box.appendLog("concord start error: " + e);
            stop();
            return String.valueOf(e.getMessage() == null
                    ? e : e.getMessage());
        }
    }

    static synchronized void stop() {
        running = false;
        if (session != 0) {
            try {
                callQuiet("tun.stop", new JSONObject());
                callQuiet("engine.stop", new JSONObject());
            } catch (Throwable ignored) { }
            try { ConcordNative.nativeClose(session); }
            catch (Throwable ignored) { }
            session = 0;
        }
        subs.clear();
        synchronized (live) {
            live.clear();
            lastActive.clear();
        }
        records = new ArrayList<>();
        DnsLedger.clear();
    }

    // ---- JSON-RPC ----

    private static JSONObject call(String method, JSONObject params,
                                   long timeoutMs) throws Exception {
        long id = nextId.getAndIncrement();
        JSONObject[] box = new JSONObject[1];
        pending.put(id, box);
        JSONObject req = new JSONObject()
                .put("jsonrpc", "2.0").put("id", id)
                .put("method", method).put("params", params);
        int sent = ConcordNative.nativeSend(session,
                req.toString().getBytes(StandardCharsets.UTF_8));
        if (sent == 0) {
            pending.remove(id);
            throw new Exception(method + ": send refused");
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (box) {
            while (box[0] == null) {
                long wait = deadline - System.currentTimeMillis();
                if (wait <= 0) {
                    pending.remove(id);
                    throw new Exception(method + ": timeout");
                }
                box.wait(wait);
            }
        }
        JSONObject resp = box[0];
        JSONObject err = resp.optJSONObject("error");
        if (err != null) {
            throw new Exception(method + ": "
                    + err.optString("message", err.toString()));
        }
        JSONObject result = resp.optJSONObject("result");
        return result == null ? new JSONObject() : result;
    }

    private static void callQuiet(String method, JSONObject params) {
        try { call(method, params, 3000); }
        catch (Throwable ignored) { }
    }

    private static void sendNotification(String method,
                                         JSONObject params) {
        try {
            JSONObject req = new JSONObject()
                    .put("jsonrpc", "2.0").put("method", method)
                    .put("params", params);
            ConcordNative.nativeSend(session, req.toString()
                    .getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
    }

    /** core 线程回调：响应唤醒等待者，事件进账本并补 credit。 */
    static void onMessage(byte[] data) {
        try {
            JSONObject msg = new JSONObject(new String(data,
                    StandardCharsets.UTF_8));
            if ("$/event".equals(msg.optString("method"))) {
                JSONObject p = msg.optJSONObject("params");
                if (p == null) return;
                long sub = p.optLong("sub");
                String kind = subs.get(sub);
                if (p.optBoolean("resync")) {
                    Box.appendLog("concord stream resync sub="
                            + sub);
                    CoreLog.log(null, "concord", "stream",
                            "resync", -1, "sub=" + sub
                                    + " kind=" + kind);
                } else if ("traffic".equals(kind)) {
                    JSONArray events = p.optJSONArray("data");
                    if (events != null && events.length() > 0) {
                        applyTraffic(events.optJSONObject(
                                events.length() - 1));
                    }
                } else if ("connection".equals(kind)) {
                    JSONArray events = p.optJSONArray("data");
                    if (events != null) {
                        for (int i = 0; i < events.length(); i++) {
                            applyDelta(events.optJSONObject(i));
                        }
                    }
                } else if ("log".equals(kind)) {
                    JSONArray events = p.optJSONArray("data");
                    if (events != null) {
                        for (int i = 0; i < events.length(); i++) {
                            Object ev = events.opt(i);
                            String line = null;
                            if (ev instanceof String) {
                                line = (String) ev;
                            } else if (ev instanceof JSONObject) {
                                JSONObject o = (JSONObject) ev;
                                line = o.optString("message",
                                        o.optString("payload",
                                                o.optString("text",
                                                        "")));
                            }
                            if (line != null && !line.isEmpty()) {
                                DnsLedger.ingest("concord", line);
                            }
                        }
                    }
                }
                // 背压：每批补 1 credit，队列有界不爆
                sendNotification("$/credit", new JSONObject()
                        .put("sub", sub).put("n", 1));
                return;
            }
            long id = msg.optLong("id", -1);
            JSONObject[] box = pending.remove(id);
            if (box != null) {
                synchronized (box) {
                    box[0] = msg;
                    box.notifyAll();
                }
            }
        } catch (Throwable e) {
            Box.appendLog("concord message error: " + e);
        }
    }

    private static void applyTraffic(JSONObject t) {
        if (t == null) return;
        // 上游 proto Traffic: up/down/totalUp/totalDown
        // （camelCase，crates/proto types/live.rs 实证）
        Box.uplink = Math.max(0, t.optLong("up"));
        Box.downlink = Math.max(0, t.optLong("down"));
        Box.uplinkTotal = t.optLong("totalUp")
                + Box.uplinkTotalOffset;
        Box.downlinkTotal = t.optLong("totalDown")
                + Box.downlinkTotalOffset;
        if (!trafficLogged) {
            trafficLogged = true;
            CoreLog.log(null, "concord", "traffic",
                    "first-event", -1, t.toString());
        }
        if (!trafficNonzeroLogged
                && (Box.uplink > 0 || Box.downlink > 0)) {
            trafficNonzeroLogged = true;
            CoreLog.log(null, "concord", "traffic",
                    "nonzero", -1, "up=" + Box.uplink
                            + " down=" + Box.downlink);
        }
        Box.notifyChanged();
    }

    private static void applyDelta(JSONObject d) throws Exception {
        if (d == null) return;
        applyOpened(d.optJSONArray("opened"));
        long now = System.currentTimeMillis();
        synchronized (live) {
            JSONArray counters = d.optJSONArray("counters");
            if (counters != null) {
                for (int i = 0; i < counters.length(); i++) {
                    JSONObject cn = counters.optJSONObject(i);
                    if (cn == null) continue;
                    String id = String.valueOf(cn.optLong("id"));
                    JSONObject rec = live.get(id);
                    if (rec == null) continue;
                    long up = cn.optLong("upload");
                    long down = cn.optLong("download");
                    if (up != rec.optLong("uplinkTotal")
                            || down != rec.optLong(
                                    "downlinkTotal")) {
                        lastActive.put(id, now);
                        rec.put("lastActiveAt", now);
                    }
                    rec.put("uplinkTotal", up);
                    rec.put("downlinkTotal", down);
                }
            }
            JSONArray ended = d.optJSONArray("ended");
            if (ended != null) {
                for (int i = 0; i < ended.length(); i++) {
                    JSONObject en = ended.optJSONObject(i);
                    if (en == null) continue;
                    JSONObject rec = live.get(
                            String.valueOf(en.optLong("id")));
                    if (rec != null) {
                        rec.put("closedAt",
                                en.optLong("endedAt", now));
                        rec.put("closeReason",
                                en.optString("reason"));
                    }
                }
            }
            JSONArray closed = d.optJSONArray("closed");
            if (closed != null) {
                for (int i = 0; i < closed.length(); i++) {
                    String id = String.valueOf(closed.optLong(i));
                    JSONObject rec = live.get(id);
                    if (rec != null
                            && rec.optLong("closedAt") == 0) {
                        rec.put("closedAt", now);
                    }
                }
            }
            // 已断开保留 60 秒（与 sing-box/mihomo 同口径）
            live.entrySet().removeIf(e -> {
                long closedAt = e.getValue().optLong("closedAt");
                if (closedAt > 0 && now - closedAt > 60_000) {
                    lastActive.remove(e.getKey());
                    return true;
                }
                return false;
            });
            records = new ArrayList<>(live.values());
            int in = 0;
            for (JSONObject rec : records) {
                if (rec.optLong("closedAt") == 0) in++;
            }
            Box.connectionsIn = in;
            Box.connectionsOut = in;
        }
        Box.notifyChanged();
    }

    private static void applyOpened(JSONArray opened)
            throws Exception {
        if (opened == null) return;
        long now = System.currentTimeMillis();
        synchronized (live) {
            for (int i = 0; i < opened.length(); i++) {
                JSONObject cn = opened.optJSONObject(i);
                if (cn == null) continue;
                JSONObject rec = toRecord(cn, now);
                live.put(rec.optString("id"), rec);
            }
            records = new ArrayList<>(live.values());
        }
    }

    private static JSONObject toRecord(JSONObject cn, long now)
            throws Exception {
        String id = String.valueOf(cn.optLong("id"));
        JSONArray chains = cn.optJSONArray("chains");
        String outbound = chains != null && chains.length() > 0
                ? chains.optString(0) : "";
        JSONArray chain = new JSONArray();
        if (chains != null) {
            for (int i = chains.length() - 1; i >= 0; i--) {
                chain.put(chains.optString(i));
            }
        }
        String host = cn.optString("host");
        if (host.isEmpty() || "null".equals(host)) {
            host = cn.optString("sniffHost");
        }
        String destIp = cn.optString("destinationIp");
        long destPort = cn.optLong("destinationPort");
        JSONObject rec = new JSONObject();
        rec.put("id", id);
        rec.put("destination", host.isEmpty()
                ? destIp + ":" + destPort : host);
        rec.put("outbound", outbound);
        String rule = cn.optString("rule");
        String payload = cn.optString("rulePayload");
        rec.put("rule", payload.isEmpty() ? rule
                : rule + "," + payload);
        rec.put("network", cn.optString("network"));
        rec.put("protocol", "");
        rec.put("outboundType", "");
        rec.put("createdAt", cn.optLong("start", now));
        rec.put("closedAt", 0L);
        rec.put("lastActiveAt", now);
        rec.put("uplinkTotal", cn.optLong("upload"));
        rec.put("downlinkTotal", cn.optLong("download"));
        rec.put("source", cn.optString("sourceIp") + ":"
                + cn.optLong("sourcePort"));
        rec.put("destAddr", destIp + ":" + destPort);
        rec.put("domain", host);
        rec.put("inbound", cn.optString("inboundType"));
        rec.put("ipVersion", destIp.contains(":") ? 6 : 4);
        rec.put("chain", chain);
        rec.put("uid", cn.optLong("uid"));
        rec.put("pid", 0);
        String proc = cn.optString("process");
        if (proc.isEmpty()) {
            String pp = cn.optString("processPath");
            if (!pp.isEmpty()) proc = pp.substring(
                    pp.lastIndexOf('/') + 1);
        }
        rec.put("appPackage", proc);
        rec.put("internalDns", host.isEmpty()
                && ("1.1.1.1".equals(destIp)
                        || "8.8.8.8".equals(destIp))
                && destPort == 443
                && cn.optLong("uid") == 0
                && cn.optString("process").isEmpty());
        rec.put("dnsMode", cn.optString("dnsMode"));
        rec.put("remoteDestination",
                cn.optString("remoteDestination"));
        JSONObject timing = cn.optJSONObject("timing");
        if (timing != null) rec.put("timing", timing);
        Integer delay = Box.delays.get(outbound);
        rec.put("delay", delay == null || delay <= 0 ? 0 : delay);
        return rec;
    }

    static boolean selectOutbound(String group, String tag) {
        if (!running) return false;
        Box.groupSelected.put(group, tag);
        Box.notifyChanged();
        new Thread(() -> {
            try {
                call("proxy.select", new JSONObject()
                        .put("group", group).put("proxy", tag),
                        6000);
                // 自动关闭旧连接（与 sing-box 路同隐藏逻辑）
                callQuiet("connection.close",
                        new JSONObject().put("all", true));
                Box.appendLog("concord select " + group
                        + " -> " + tag);
            } catch (Throwable e) {
                Box.appendLog("concord select failed: " + e);
                Box.lastError = String.valueOf(e);
            }
            Box.notifyChanged();
        }, "concord-select").start();
        return true;
    }

    /** 代理延迟整轮：delay.test 并发 16，gstatic 口径单次。 */
    static boolean urlTest(List<String[]> items) {
        if (!running) return false;
        java.util.Set<String> nodes =
                new java.util.LinkedHashSet<>();
        for (String[] item : items) {
            if (item == null || item.length < 2) continue;
            if ("auto".equals(item[1]) || "fallback".equals(item[1])
                    || "urltest".equals(item[1])
                    || "direct".equals(item[1])
                    || "block".equals(item[1])
                    || "dns".equals(item[1])) continue;
            nodes.add(item[0]);
        }
        if (nodes.isEmpty()) return false;
        Box.proxyTesting = true;
        Box.delayKind = "proxy";
        int token = Box.beginTestProgress(
                Box.TEST_PROGRESS_PROXY, nodes.size());
        ExecutorService pool = Executors.newFixedThreadPool(16);
        AtomicInteger done = new AtomicInteger();
        for (String tag : nodes) {
            pool.execute(() -> {
                int delay = -1;
                try {
                    JSONObject r = call("delay.test",
                            new JSONObject().put("proxy", tag)
                                    .put("url", "https://www"
                                            + ".gstatic.com"
                                            + "/generate_204")
                                    .put("timeout", 8000), 12000);
                    delay = r.optInt("value", -1);
                } catch (Throwable ignored) { }
                Box.delays.put(tag, delay > 0 ? delay : -1);
                Box.advanceTestProgress(token);
                if (done.incrementAndGet() == nodes.size()) {
                    Box.proxyTesting = false;
                    Box.freezeProxyTestProgress();
                    pool.shutdown();
                    Box.notifyChanged();
                }
            });
        }
        Box.notifyChanged();
        return true;
    }
}
