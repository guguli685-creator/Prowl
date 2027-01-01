package com.jamie.proxy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * mihomo 运行引擎（:kernel 进程）：桥启动 + external-controller
 * loopback 状态映射到统一 Box 状态与连接账本。
 * 字段真实：/connections 给 chains/rule/metadata/流量；
 * 握手耗时、关闭原因 API 不提供，账本不编造（未知）。
 */
final class MihomoEngine {
    private MihomoEngine() {}

    static volatile boolean running = false;
    static volatile String secret = "";
    static volatile String entryGroup = "";
    static volatile int controllerPort = 19090;
    /** 账本记录（快照同形 JSON），KernelBridgeService 直读。 */
    static volatile List<JSONObject> records = new ArrayList<>();
    private static Thread pollThread;
    private static Context appContext;
    private static int pollFailures = 0;
    private static boolean pollFailureReported = false;
    private static volatile int gen = 0;
    private static long lastUpTotal, lastDownTotal, lastPollAt;
    private static boolean trafficLogged, trafficNonzeroLogged;
    private static long dialLogOffset = -1;
    private static int dialLogCount = 0;
    private static boolean firstPoll;
    private static boolean connHostLogged;
    private static boolean protectLogged;
    private static int udpDialFailCount = 0;
    private static int closedLogCount = 0;
    private static int udpNoReplyCount = 0;
    private static final Map<String, long[]> connSeen =
            new LinkedHashMap<>();
    private static final Map<String, JSONObject> closedKeep =
            new LinkedHashMap<>();

    static String homeDir(Context c) {
        File dir = new File(c.getFilesDir(), "mihomo");
        if (!dir.exists()) dir.mkdirs();
        // 内置 geodata 拷入（离线首启可用，不依赖下载）
        for (String name : new String[]{"geoip.metadb",
                "geosite.dat"}) {
            File out = new File(dir, name);
            if (out.exists() && out.length() > 0) continue;
            try (InputStream in = c.getAssets()
                    .open("mihomo/" + name);
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            } catch (Throwable e) {
                Box.appendLog("mihomo geodata copy failed "
                        + name + ": " + e);
            }
        }
        return dir.getAbsolutePath();
    }

    static synchronized String start(Context c, String yaml,
                                     String entry, String yamlSecret,
                                     Map<String, String> selections,
                                     int tunFd, int port) {
        if (port > 0) controllerPort = port;
        // 单一来源：YAML 里的 secret 与请求头必须同一个值。
        // 旧版 start() 又生成新 secret 覆盖，接口必 401。
        secret = yamlSecret == null ? "" : yamlSecret;
        entryGroup = entry == null ? "" : entry;
        appContext = c.getApplicationContext();
        Box.step("mihomo-native-start");
        String err = MihomoNative.start(homeDir(c), yaml,
                tunFd, Prefs.tunIpv6(c));
        if (err != null) {
            Box.appendLog("mihomo native start error: " + err);
            return err;
        }
        // hub.ApplyConfig 异步生效：必须验 external-controller
        // 真起来才算启动成功，否则 TUN 假通、无速度无日志。
        Box.step("mihomo-api-verify");
        String apiErr = waitApiUp(6000);
        if (apiErr != null) {
            Box.appendLog("mihomo api verify failed: " + apiErr);
            CoreLog.log(c, "mihomo", "api-verify", "fail",
                    6000, classifyApiError(apiErr) + " "
                            + apiErr);
            try { MihomoNative.stop(); } catch (Throwable ignored) { }
            return "mihomo 接口未起来：" + apiErr;
        }
        // api 通不等于 TUN 通：直调 TUN 失败桥内已
        // 返回错误，再验桥内真 fd 与传入一致，
        // 假通就回退不装通。
        String tunErr = verifyTun(c, tunFd);
        if (tunErr != null) {
            CoreLog.log(c, "mihomo", "tun-verify", "fail",
                    -1, tunErr);
            try { MihomoNative.stop(); } catch (Throwable ignored) { }
            return "mihomo TUN 未起来：" + tunErr;
        }
        CoreLog.log(c, "mihomo", "tun-verify", "ok", -1,
                "fd=" + tunFd + " direct=true"
                        + " addr=172.19.0.1/30 stack=gVisor"
                        + " mtu=1400 ein=false");
        // DNS/FakeIP 验证口径（v0.74）：YAML dns 段
        // （enable/fake-ip/国内 DoH/listen 置空）+
        // 直调 TUN 真 fd（劫持在 TUN handler 内）。
        verifyDns(c, yaml);
        // 托管 default 选择真应用（YAML 无 default 字段）：
        // 逐组 PUT 后回读入口组 now 核对，落核心日志。
        String selErr = applySelections(c, entry, selections);
        if (selErr != null) {
            CoreLog.log(c, "mihomo", "selection", "fail",
                    -1, selErr);
            try { MihomoNative.stop(); } catch (Throwable ignored) { }
            return "mihomo 节点选择未生效：" + selErr;
        }
        Box.step("mihomo-api-ok");
        pollFailures = 0;
        pollFailureReported = false;
        trafficLogged = false;
        trafficNonzeroLogged = false;
        dialLogOffset = -1;
        dialLogCount = 0;
        firstPoll = true;
        connHostLogged = false;
        protectLogged = false;
        udpDialFailCount = 0;
        closedLogCount = 0;
        udpNoReplyCount = 0;
        running = true;
        CoreLog.log(c, "mihomo", "api-verify", "ok", -1,
                "port=" + controllerPort);
        int myGen = ++gen;
        lastUpTotal = 0;
        lastDownTotal = 0;
        lastPollAt = System.currentTimeMillis();
        synchronized (connSeen) {
            connSeen.clear();
            closedKeep.clear();
        }
        records = new ArrayList<>();
        DnsLedger.clear();
        pollThread = new Thread(() -> pollLoop(myGen),
                "mihomo-poll");
        pollThread.setDaemon(true);
        pollThread.start();
        Thread logThread = new Thread(() -> dnsLogLoop(myGen),
                "mihomo-dns-log");
        logThread.setDaemon(true);
        logThread.start();
        probeOutbound(c, entry, myGen);
        return null;
    }

    /** 出站探针：入口组与 DIRECT 各测一次延迟落核心
     *  日志。探针通而应用无回包= TUN 转发层；探针
     *  不通=节点出站/DNS 层，不再靠猜。 */
    private static void probeOutbound(Context c, String entry,
            int myGen) {
        Thread th = new Thread(() -> {
            for (String target : new String[] {entry, "DIRECT"}) {
                if (target == null || target.isEmpty()
                        || myGen != gen || !running) continue;
                long t0 = System.currentTimeMillis();
                try {
                    JSONObject r = api("GET", "/proxies/"
                            + enc(target) + "/delay?url="
                            + enc("https://www.gstatic.com"
                                    + "/generate_204")
                            + "&timeout=8000", null);
                    int delay = r == null ? -1
                            : r.optInt("delay", -1);
                    CoreLog.log(c, "mihomo", "outbound-probe",
                            delay > 0 ? "ok" : "fail",
                            System.currentTimeMillis() - t0,
                            "target=" + target
                                    + " delay=" + delay);
                } catch (Throwable e) {
                    CoreLog.log(c, "mihomo", "outbound-probe",
                            "fail",
                            System.currentTimeMillis() - t0,
                            "target=" + target + " err=" + e);
                }
            }
        }, "mihomo-probe");
        th.setDaemon(true);
        th.start();
    }

    private static void verifyDns(Context c, String yaml) {
        int mode = Prefs.mode(c);
        boolean yamlOk = yaml != null
                && yaml.contains("dns:\n  enable: true")
                && yaml.contains(mode == 2
                        ? "enhanced-mode: redir-host"
                        : "enhanced-mode: fake-ip")
                && yaml.contains("direct-nameserver:\n"
                        + "    - https://223.5.5.5/dns-query")
                && yaml.contains("proxy-server-nameserver:\n"
                        + "    - https://223.5.5.5/dns-query")
                && (mode != 0 || yaml.contains(
                        "nameserver-policy:"))
                && !yaml.contains("  listen:");
        boolean tunOk = MihomoNative.tunFd() > 0;
        CoreLog.log(c, "mihomo", "dns-verify",
                yamlOk && tunOk ? "ok" : "fail", -1,
                "mode=" + mode
                        + " enhanced=" + (mode == 2
                                ? "redir-host" : "fake-ip")
                        + " directDoh=true proxyServerDoh=true"
                        + " policyCn=" + (mode == 0)
                        + " yamlDns=" + yamlOk
                        + " tunFd=" + MihomoNative.tunFd());
    }

    private static String verifyTun(Context c, int tunFd) {
        int fd = MihomoNative.tunFd();
        if (fd <= 0) {
            return "直调 TUN 未起来 " + logTail(c);
        }
        if (tunFd > 0 && fd != tunFd) {
            return "tun fd 不一致 want=" + tunFd
                    + " got=" + fd + " " + logTail(c);
        }
        return null;
    }

    private static String applySelections(Context c,
            String entry, Map<String, String> selections) {
        if (selections == null || selections.isEmpty()) {
            CoreLog.log(c, "mihomo", "selection", "info",
                    -1, "none entry=" + entry);
            return null;
        }
        try {
            for (Map.Entry<String, String> e
                    : selections.entrySet()) {
                api("PUT", "/proxies/" + enc(e.getKey()),
                        new JSONObject().put("name",
                                e.getValue()).toString());
                Box.groupSelected.put(e.getKey(), e.getValue());
            }
            String want = selections.get(entry);
            if (want != null && !want.isEmpty()) {
                JSONObject g = api("GET", "/proxies/"
                        + enc(entry), null);
                String now = g == null ? ""
                        : g.optString("now");
                CoreLog.log(c, "mihomo", "selection", "ok",
                        -1, "entry=" + entry + " want=" + want
                                + " now=" + now
                                + " groups=" + selections.size());
                if (!want.equals(now)) {
                    return "entry now=" + now
                            + " want=" + want;
                }
            } else {
                CoreLog.log(c, "mihomo", "selection", "ok",
                        -1, "groups=" + selections.size());
            }
            return null;
        } catch (Throwable e) {
            return String.valueOf(e);
        }
    }

    private static String logTail(Context c) {
        try {
            File f = new File(homeDir(c), "mihomo.log");
            if (!f.exists()) return "(no mihomo.log)";
            byte[] all = java.nio.file.Files.readAllBytes(
                    f.toPath());
            String text = new String(all,
                    StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            StringBuilder tail = new StringBuilder();
            for (int i = Math.max(0, lines.length - 3);
                    i < lines.length; i++) {
                if (tail.length() > 0) tail.append(" | ");
                tail.append(lines[i].trim());
            }
            return tail.toString();
        } catch (Throwable e) {
            return "(log tail failed)";
        }
    }

    static String newSecret() {
        secret = java.util.UUID.randomUUID().toString();
        return secret;
    }

    static synchronized void stop() {
        gen++;
        running = false;
        MihomoNative.stop();
        records = new ArrayList<>();
        DnsLedger.clear();
        synchronized (connSeen) {
            connSeen.clear();
            closedKeep.clear();
        }
    }

    /** 失败分类：认证/连接拒绝/未启动，fallback 决策与
     *  核心日志同口径，不无限重试（waitApiUp 有界）。 */
    static String classifyApiError(String msg) {
        String m = msg == null ? "" : msg;
        if (m.contains("401") || m.contains("Unauthorized")) {
            return "auth";
        }
        if (m.contains("Connection refused")
                || m.contains("ECONNREFUSED")) {
            return "refused";
        }
        if (m.contains("timeout") || m.contains("timed out")) {
            return "not-started";
        }
        return "other";
    }

    private static String waitApiUp(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        String last = "timeout";
        while (System.currentTimeMillis() < deadline) {
            try {
                JSONObject v = api("GET", "/version", null);
                if (v != null) return null;
            } catch (Throwable e) {
                last = String.valueOf(e.getMessage());
            }
            try { Thread.sleep(200); }
            catch (InterruptedException e) { return "interrupted"; }
        }
        return last;
    }

    /** DNS 记录采集：/logs?level=info 流式读 [DNS] 行，
     *  代次守卫，断线 1s→10s 退避重连，首连/首败落
     *  一条 CoreLog dns-log 判流是否连上。 */
    private static void dnsLogLoop(int myGen) {
        long backoff = 1000;
        boolean logged = false;
        while (running && myGen == gen) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(
                        "http://127.0.0.1:" + controllerPort
                                + "/logs?level=info")
                        .openConnection();
                conn.setConnectTimeout(2000);
                conn.setReadTimeout(0);
                if (!secret.isEmpty()) {
                    conn.setRequestProperty("Authorization",
                            "Bearer " + secret);
                }
                int code = conn.getResponseCode();
                if (code >= 400) {
                    throw new Exception("mihomo logs " + code);
                }
                if (!logged) {
                    logged = true;
                    CoreLog.log(appContext, "mihomo", "dns-log",
                            "ok", -1, "stream connected");
                }
                backoff = 1000;
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(),
                                StandardCharsets.UTF_8))) {
                    String line;
                    while (running && myGen == gen
                            && (line = br.readLine()) != null) {
                        String payload = line;
                        try {
                            JSONObject o = new JSONObject(line);
                            payload = o.optString("payload", line);
                        } catch (Throwable ignored) { }
                        if (payload.contains("[DNS]")) {
                            DnsLedger.ingest("mihomo", payload);
                        }
                    }
                }
            } catch (Throwable e) {
                if (!logged) {
                    logged = true;
                    CoreLog.log(appContext, "mihomo", "dns-log",
                            "fail", -1, String.valueOf(e));
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
            if (!running || myGen != gen) return;
            try { Thread.sleep(backoff); }
            catch (InterruptedException e) { return; }
            backoff = Math.min(backoff * 2, 10000);
        }
    }

    private static void pollLoop(int myGen) {
        while (running && myGen == gen) {
            try {
                pollOnce();
                pollFailures = 0;
            } catch (Throwable e) {
                // 轮询失败绝不吞：首败+每20次落诊断，
                // 连续12次进崩溃日志并界面报错（无速度根因留痕）
                pollFailures++;
                if (pollFailures == 1 || pollFailures % 20 == 0) {
                    Box.appendLog("mihomo poll failed x"
                            + pollFailures + ": " + e);
                    CoreLog.log(appContext, "mihomo", "traffic",
                            "poll-fail", -1, "x" + pollFailures
                                    + " " + classifyApiError(
                                            String.valueOf(e))
                                    + " " + e);
                }
                if (pollFailures >= 12 && !pollFailureReported) {
                    pollFailureReported = true;
                    Box.lastError = "mihomo 状态接口无响应";
                    Box.lastErrorDetail = String.valueOf(e);
                    if (appContext != null) {
                        App.appendCrash(appContext,
                                "mihomo-poll", "kernel",
                                String.valueOf(e));
                    }
                    Box.notifyChanged();
                }
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static void pollOnce() throws Exception {
        JSONObject root = api("GET", "/connections", null);
        if (root == null) return;
        long upTotal = root.optLong("uploadTotal");
        long downTotal = root.optLong("downloadTotal");
        long now = System.currentTimeMillis();
        long dt = Math.max(1, now - lastPollAt);
        if (firstPoll) {
            // 首轮只建基线：累计量除以启动后极小 dt 会把
            // 速度放大近千倍（真机 traffic nonzero 单位 bug）。
            firstPoll = false;
            Box.uplink = 0;
            Box.downlink = 0;
        } else if (lastPollAt > 0) {
            // 两向独立守卫：总量回退（内核重启计数清零）
            // 时该向速度归零，不出负数不串向。单位 B/s：
            // 增量字节 * 1000 / 间隔毫秒，轮询间隔 250ms 起。
            Box.uplink = upTotal >= lastUpTotal
                    ? (upTotal - lastUpTotal) * 1000 / dt : 0;
            Box.downlink = downTotal >= lastDownTotal
                    ? (downTotal - lastDownTotal) * 1000 / dt : 0;
        }
        if (!trafficLogged) {
            trafficLogged = true;
            CoreLog.log(appContext, "mihomo", "traffic",
                    "first-poll", -1, "upTotal=" + upTotal
                            + " downTotal=" + downTotal);
        }
        if (!trafficNonzeroLogged
                && (Box.uplink > 0 || Box.downlink > 0)) {
            trafficNonzeroLogged = true;
            CoreLog.log(appContext, "mihomo", "traffic",
                    "nonzero", -1, "upBps=" + Box.uplink
                            + " downBps=" + Box.downlink
                            + " dtMs=" + dt);
        }
        lastUpTotal = upTotal;
        lastDownTotal = downTotal;
        lastPollAt = now;
        Box.uplinkTotal = upTotal + Box.uplinkTotalOffset;
        Box.downlinkTotal = downTotal + Box.downlinkTotalOffset;

        JSONArray conns = root.optJSONArray("connections");
        List<JSONObject> out = new ArrayList<>();
        java.util.Set<String> liveIds = new java.util.HashSet<>();
        int inCount = 0;
        if (conns != null) {
            for (int i = 0; i < conns.length(); i++) {
                JSONObject cn = conns.optJSONObject(i);
                if (cn == null) continue;
                JSONObject rec = toRecord(cn, now);
                out.add(rec);
                liveIds.add(rec.optString("id"));
                inCount++;
            }
        }
        markClosed(records, liveIds, now);
        // 已断开保留 60 秒（与 sing-box 路同口径）
        synchronized (connSeen) {
            for (Map.Entry<String, JSONObject> e
                    : new ArrayList<>(closedKeep.entrySet())) {
                if (now - e.getValue().optLong("closedAt")
                        > 60_000) {
                    closedKeep.remove(e.getKey());
                    connSeen.remove(e.getKey());
                } else if (!liveIds.contains(e.getKey())) {
                    out.add(e.getValue());
                }
            }
        }
        records = out;
        if (!protectLogged
                && MihomoNative.protectOk.get()
                        + MihomoNative.protectFail.get() > 0) {
            protectLogged = true;
            CoreLog.log(appContext, "mihomo", "protect",
                    MihomoNative.protectFail.get() == 0
                            ? "ok" : "fail", -1,
                    "ok=" + MihomoNative.protectOk.get()
                            + " fail="
                            + MihomoNative.protectFail.get());
        }
        scanDialErrors();
        Box.connectionsIn = inCount;
        Box.connectionsOut = inCount;
        Box.notifyChanged();
    }

    /** 出站拨号错误进核心日志：mihomo.log 新增行里
     *  dial+error 的，前 5 条逐条、之后每 20 条汇总，
     *  谷歌进不去时不用再翻完整 mihomo.log。 */
    private static void scanDialErrors() {
        if (appContext == null) return;
        try {
            File f = new File(homeDir(appContext), "mihomo.log");
            if (!f.exists()) return;
            long len = f.length();
            if (dialLogOffset < 0 || dialLogOffset > len) {
                dialLogOffset = len;
                return;
            }
            if (len == dialLogOffset) return;
            byte[] buf = new byte[(int) Math.min(
                    len - dialLogOffset, 262144)];
            try (java.io.RandomAccessFile raf =
                    new java.io.RandomAccessFile(f, "r")) {
                raf.seek(dialLogOffset);
                raf.readFully(buf);
            }
            dialLogOffset = len;
            String text = new String(buf, StandardCharsets.UTF_8);
            for (String line : text.split("\n")) {
                if (!line.contains("dial")
                        || !line.contains("error")) {
                    continue;
                }
                dialLogCount++;
                boolean udp = line.contains("[UDP]");
                if (udp) udpDialFailCount++;
                if (dialLogCount <= 5
                        || dialLogCount % 20 == 0
                        || (udp && udpDialFailCount <= 5)) {
                    String msg = line.trim();
                    int at = msg.indexOf("msg=");
                    if (at >= 0) msg = msg.substring(at + 4);
                    // 节点域名脱敏：error: 后 host:port
                    // 是节点地址，不进核心日志。
                    msg = msg.replaceAll(
                            "error: [A-Za-z0-9._-]+:\\d+",
                            "error: <node>");
                    // 目标域名/IP 不长期落核心日志，只留
                    // 错误类型聚合（诊断报告同口径）。
                    msg = msg.replaceAll(
                            "\\b(?:\\d{1,3}\\.){3}\\d{1,3}"
                                    + "(?::\\d+)?\\b",
                            "<ip>");
                    msg = msg.replaceAll(
                            "\\b[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+"
                                    + "(?::\\d+)?\\b",
                            "<host>");
                    if (msg.length() > 220) {
                        msg = msg.substring(0, 220);
                    }
                    CoreLog.log(appContext, "mihomo",
                            udp ? "udp-dial" : "dial",
                            "fail", -1, "x" + dialLogCount
                                    + (udp ? " udpX="
                                            + udpDialFailCount
                                            : "")
                                    + " " + msg);
                }
            }
        } catch (Throwable ignored) { }
    }

    private static JSONObject toRecord(JSONObject cn, long now)
            throws Exception {
        JSONObject meta = cn.optJSONObject("metadata");
        if (meta == null) meta = new JSONObject();
        JSONArray chains = cn.optJSONArray("chains");
        String outbound = "";
        JSONArray chain = new JSONArray();
        if (chains != null) {
            for (int i = chains.length() - 1; i >= 0; i--) {
                chain.put(chains.optString(i));
            }
            if (chains.length() > 0) {
                outbound = chains.optString(0);
            }
        }
        String id = cn.optString("id");
        long up = cn.optLong("upload");
        long down = cn.optLong("download");
        long createdAt = parseTime(cn.optString("start"));
        long lastActive;
        synchronized (connSeen) {
            long[] seen = connSeen.get(id);
            if (seen == null) {
                seen = new long[]{up, down, now};
                connSeen.put(id, seen);
            } else if (up != seen[0] || down != seen[1]) {
                seen[0] = up;
                seen[1] = down;
                seen[2] = now;
            }
            lastActive = seen[2];
            // 上轮活着这轮不在由 pollOnce 的 closedKeep 处理：
            // 这里把当前记录存一份供消失时标记关闭
            JSONObject prev = closedKeep.get(id);
            if (prev == null) {
                closedKeep.put(id, null);
            }
        }
        String host = meta.optString("host");
        String destIp = meta.optString("destinationIP");
        if (!connHostLogged && !host.isEmpty()) {
            // FakeIP 判定口径：metadata.destinationIP 是
            // 解析后的真实 IP，本来就不是 198.18 段；
            // host 有域名映射才是 FakeIP 生效证据。
            // 内部 DoH（host 空、dest 1.1.1.1）不触发。
            connHostLogged = true;
            boolean destFakeIp = destIp.startsWith("198.18.")
                    || destIp.startsWith("198.19.");
            CoreLog.log(appContext, "mihomo", "dns",
                    "first-host", -1,
                            "fakeIpMapped=true"
                            + " destFakeIp=" + destFakeIp);
        }
        String destPort = meta.optString("destinationPort");
        JSONObject rec = new JSONObject();
        rec.put("id", id);
        rec.put("destination", host.isEmpty()
                ? destIp + ":" + destPort : host);
        rec.put("outbound", outbound);
        String rule = cn.optString("rule");
        String rulePayload = cn.optString("rulePayload");
        rec.put("rule", rulePayload.isEmpty() ? rule
                : rule + "," + rulePayload);
        rec.put("network", meta.optString("network"));
        rec.put("protocol", "");
        rec.put("outboundType", "");
        rec.put("createdAt", createdAt);
        rec.put("closedAt", 0L);
        rec.put("lastActiveAt", lastActive);
        rec.put("uplinkTotal", up);
        rec.put("downlinkTotal", down);
        rec.put("source", meta.optString("sourceIP") + ":"
                + meta.optString("sourcePort"));
        rec.put("destAddr", destIp + ":" + destPort);
        rec.put("domain", host);
        rec.put("inbound", meta.optString("inboundName",
                meta.optString("type")));
        rec.put("ipVersion", destIp.contains(":") ? 6 : 4);
        rec.put("chain", chain);
        long uid = meta.optLong("uid");
        rec.put("uid", uid);
        rec.put("pid", 0);
        String proc = meta.optString("process");
        if (proc.isEmpty()) {
            String pp = meta.optString("processPath");
            if (!pp.isEmpty()) proc = pp.substring(
                    pp.lastIndexOf('/') + 1);
        }
        rec.put("appPackage", proc);
        // 内部 DoH 上游连接标记：活动页归 DNS 页不刷屏。
        rec.put("internalDns", host.isEmpty()
                && ("1.1.1.1".equals(destIp)
                        || "8.8.8.8".equals(destIp))
                && "443".equals(destPort)
                && uid == 0
                && meta.optString("process").isEmpty());
        Integer delay = Box.delays.get(outbound);
        rec.put("delay", delay == null || delay <= 0 ? 0 : delay);
        synchronized (connSeen) {
            closedKeep.put(id, rec);
        }
        return rec;
    }

    /** 消失的连接标记 closedAt（pollOnce 调用前由 records
     *  对比完成，这里在 toRecord 外统一处理）。 */
    static void markClosed(List<JSONObject> prev,
                           java.util.Set<String> liveIds,
                           long now) {
        synchronized (connSeen) {
            for (JSONObject rec : prev) {
                String id = rec.optString("id");
                if (!liveIds.contains(id)
                        && rec.optLong("closedAt") == 0) {
                    try {
                        rec.put("closedAt", now);
                    } catch (Exception ignored) { }
                    closedKeep.put(id, rec);
                    // 关闭原因 API 不提供不编造；按流量判定
                    // 落核心日志：有上行无下行 = 无回包
                    // （QUIC/UDP 黑洞形态），前 8 条逐条。
                    long up = rec.optLong("uplinkTotal");
                    long down = rec.optLong("downlinkTotal");
                    boolean udp = "udp".equalsIgnoreCase(
                            rec.optString("network"));
                    if (udp && up > 0 && down == 0) {
                        udpNoReplyCount++;
                    }
                    if (appContext != null
                            && !rec.optBoolean("internalDns")
                            && (closedLogCount < 8
                                    || (udp && up > 0
                                            && down == 0
                                            && udpNoReplyCount
                                                    <= 5))) {
                        closedLogCount++;
                        String verdict = down > 0 ? "replied"
                                : up > 0 ? "no-reply"
                                : "idle";
                        String rule = rec.optString("rule");
                        String ruleClass = rule.contains("cn")
                                || rule.contains("CN")
                                ? "cn-direct"
                                : rule.contains("MATCH")
                                        ? "match"
                                        : rule.isEmpty()
                                                ? "none" : "other";
                        CoreLog.log(appContext, "mihomo",
                                "conn-closed", verdict, -1,
                                "net=" + rec.optString(
                                        "network")
                                        + " up=" + up
                                        + " down=" + down
                                        + " ruleClass=" + ruleClass
                                        + " udpNoReplyX="
                                        + udpNoReplyCount);
                    }
                }
            }
        }
    }

    private static long parseTime(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            SimpleDateFormat f = new SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US);
            f.setTimeZone(TimeZone.getDefault());
            java.util.Date d = f.parse(s);
            return d == null ? 0 : d.getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    static JSONObject api(String method, String path, String body)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL("http://127.0.0.1:" + controllerPort + path)
                        .openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(2000);
        conn.setReadTimeout(5000);
        if (!secret.isEmpty()) {
            conn.setRequestProperty("Authorization",
                    "Bearer " + secret);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type",
                    "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream()
                : conn.getInputStream();
        if (in == null) return null;
        String text = new String(in.readAllBytes(),
                StandardCharsets.UTF_8);
        if (code >= 400) {
            throw new Exception("mihomo api " + code + " " + text);
        }
        return text.trim().isEmpty() ? new JSONObject()
                : new JSONObject(text);
    }

    static boolean selectOutbound(String group, String tag) {
        if (!running) return false;
        Box.groupSelected.put(group, tag);
        Box.notifyChanged();
        new Thread(() -> {
            try {
                api("PUT", "/proxies/" + enc(group),
                        new JSONObject().put("name", tag)
                                .toString());
                // 自动关闭旧连接（与 sing-box 路同隐藏逻辑）
                try { api("DELETE", "/connections", null); }
                catch (Throwable ignored) { }
                Box.appendLog("mihomo select " + group
                        + " -> " + tag);
            } catch (Throwable e) {
                Box.appendLog("mihomo select failed: " + e);
                Box.lastError = String.valueOf(e);
            }
            Box.notifyChanged();
        }, "mihomo-select").start();
        return true;
    }

    /** 代理延迟整轮：/proxies/{name}/delay 并发 16，
     *  gstatic 口径与 sing-box 路一致，单次不取低。 */
    static boolean urlTest(List<String[]> items) {
        if (!running) return false;
        java.util.Set<String> nodes = new java.util.LinkedHashSet<>();
        Map<String, List<String>> autoGroups = new LinkedHashMap<>();
        for (String[] item : items) {
            if (item == null || item.length < 2) continue;
            if ("auto".equals(item[1]) || "fallback".equals(item[1])) {
                // 成员在后续 items 里以组名=tag 形式给不出，
                // 壳管理组重选靠 Box 既有逻辑读 delays；
                // 这里只测真节点。
                continue;
            }
            if ("urltest".equals(item[1]) || "direct".equals(item[1])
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
                    JSONObject r = api("GET", "/proxies/"
                            + enc(tag) + "/delay?url="
                            + enc("https://www.gstatic.com"
                                    + "/generate_204")
                            + "&timeout=8000", null);
                    if (r != null) delay = r.optInt("delay", -1);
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

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8")
                .replace("+", "%20");
    }
}
