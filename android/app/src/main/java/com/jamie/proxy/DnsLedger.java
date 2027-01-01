package com.jamie.proxy;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DNS 查询账本：三核日志流解析真实 DNS 查询记录，
 * 汇入活动页 DNS 页签。内部 DNS 不进连接列表，只能
 * 从日志抓。上限 200 条，同域名+类型 800ms 内合并
 * 防 exchange/exchanged 双计，后到行补结果 IP。
 * 出口只在行里明说 DIRECT 时填 direct，其余留空不猜。
 */
final class DnsLedger {
    private DnsLedger() {}

    private static final int MAX = 200;
    private static final List<JSONObject> book = new ArrayList<>();
    private static long seq = 0;

    // sing-box: dns: exchange/exchanged <domain> IN <type> ... <ip>
    private static final Pattern SING = Pattern.compile(
            "dns: exchange(?:d)?\\s+(\\S+)\\s+IN\\s+(\\w+)(.*)");
    // mihomo/Concord: [DNS] resolve|query <domain> <type>
    private static final Pattern CLASH_RESOLVE = Pattern.compile(
            "\\[DNS\\]\\s+(?:resolve|query)\\s+(\\S+)\\s*(\\w*)");
    // mihomo/Concord: [DNS] <domain> --> <ip>
    private static final Pattern CLASH_ARROW = Pattern.compile(
            "\\[DNS\\]\\s+(\\S+)\\s*-->\\s*(\\S+)");
    private static final Pattern IP = Pattern.compile(
            "(\\d{1,3}(?:\\.\\d{1,3}){3}|[0-9a-fA-F:]*:[0-9a-fA-F:]+)");

    static synchronized void clear() {
        book.clear();
    }

    static synchronized List<JSONObject> snapshot() {
        return new ArrayList<>(book);
    }

    static void ingest(String engine, String line) {
        if (line == null) return;
        String domain = null, type = "", result = "";
        Matcher m = SING.matcher(line);
        if (m.find()) {
            domain = m.group(1);
            type = m.group(2);
            Matcher ip = IP.matcher(m.group(3));
            if (ip.find()) result = ip.group(1);
        } else if ((m = CLASH_ARROW.matcher(line)).find()) {
            domain = m.group(1);
            result = m.group(2);
        } else if ((m = CLASH_RESOLVE.matcher(line)).find()) {
            domain = m.group(1);
            type = m.group(2) == null ? "" : m.group(2);
        } else {
            return;
        }
        if (domain == null || domain.isEmpty()) return;
        if (domain.endsWith(".")) {
            domain = domain.substring(0, domain.length() - 1);
        }
        String outbound = line.contains("DIRECT") ? "direct" : "";
        add(engine, domain, type, result, outbound);
    }

    private static synchronized void add(String engine, String domain,
            String type, String result, String outbound) {
        long now = System.currentTimeMillis();
        for (int i = book.size() - 1; i >= 0; i--) {
            JSONObject r = book.get(i);
            if (now - r.optLong("createdAt") > 800) break;
            if (domain.equals(r.optString("domain"))
                    && type.equals(r.optString("dnsType"))) {
                try {
                    if (!result.isEmpty()
                            && r.optString("dnsResult").isEmpty()) {
                        r.put("dnsResult", result);
                    }
                    if (!outbound.isEmpty()
                            && r.optString("outbound").isEmpty()) {
                        r.put("outbound", outbound);
                    }
                } catch (Throwable ignored) { }
                return;
            }
        }
        try {
            JSONObject r = new JSONObject();
            r.put("id", "dns-" + (++seq));
            r.put("destination", domain);
            r.put("domain", domain);
            r.put("internalDns", true);
            r.put("protocol", "dns");
            r.put("outboundType", "dns");
            r.put("inbound", "dns");
            r.put("network", "udp");
            r.put("outbound", outbound);
            r.put("rule", type.isEmpty() ? "DNS" : "DNS " + type);
            r.put("dnsType", type);
            r.put("dnsResult", result);
            r.put("dnsEngine", engine);
            r.put("createdAt", now);
            r.put("closedAt", now);
            r.put("lastActiveAt", now);
            r.put("uplinkTotal", 0L);
            r.put("downlinkTotal", 0L);
            r.put("source", "");
            r.put("destAddr", result);
            r.put("uid", 0L);
            r.put("pid", 0L);
            r.put("appPackage", "");
            book.add(r);
            while (book.size() > MAX) book.remove(0);
        } catch (Throwable ignored) { }
    }
}
