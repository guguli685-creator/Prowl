package com.jamie.proxy;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 订阅内容转换：sing-box JSON 直用；Base64 节点串与 Clash YAML 解析
 * 常见 vless/vmess/trojan/ss/hysteria2 节点生成配置，Clash
 * proxy-providers/rule-providers 一并拉取转换（ClashProviders）。
 * 不支持的协议/传输（如 XHTTP）计数提示跳过，不静默丢弃，
 * 更不假装解析成功。
 */
final class SubParser {
    private SubParser() {}

    static String convert(String raw) throws Exception {
        return convert(null, raw, new ArrayList<>());
    }

    /**
     * ctx 非空时 Clash providers 真拉取（壳缓存）；warnings
     * 收集如实提示（不支持节点计数、provider 拉取失败等），
     * 调用方拼进导入结果给用户看，不静默。
     */
    static String convert(Context ctx, String raw,
                          List<String> warnings) throws Exception {
        String content = raw == null ? "" : raw.trim();
        // BOM/前导杂质不能让 sing-box JSON 被误当节点串重解析
        // （已存订阅显示 N 节点、重导入报未解析到节点根因之一）。
        if (content.startsWith("\uFEFF")) content = content.substring(1).trim();
        if (content.isEmpty()) throw new Exception("订阅内容为空");
        int brace = content.indexOf('{');
        if (brace >= 0 && content.contains("\"outbounds\"")) {
            try {
                JSONObject root = new JSONObject(content.substring(brace));
                if (root.has("outbounds")) {
                    // XHTTP 传输 sing-box 不支持：剥掉计数提示，
                    // 不让整份配置被内核校验一票否决，也不静默装成功
                    JSONArray outs0 = root.optJSONArray("outbounds");
                    if (outs0 != null) {
                        JSONArray keepOuts = new JSONArray();
                        java.util.Set<String> removedTags =
                                new java.util.HashSet<>();
                        int xhttp = 0;
                        for (int i = 0; i < outs0.length(); i++) {
                            JSONObject o = outs0.optJSONObject(i);
                            JSONObject tr = o == null ? null
                                    : o.optJSONObject("transport");
                            String tt = tr == null ? ""
                                    : tr.optString("type")
                                            .toLowerCase();
                            if ("xhttp".equals(tt)
                                    || "splithttp".equals(tt)) {
                                xhttp++;
                                removedTags.add(o.optString("tag"));
                                continue;
                            }
                            keepOuts.put(outs0.opt(i));
                        }
                        if (xhttp > 0) {
                            for (int i = 0; i < keepOuts.length(); i++) {
                                JSONObject o =
                                        keepOuts.optJSONObject(i);
                                JSONArray members = o == null ? null
                                        : o.optJSONArray("outbounds");
                                if (members == null) continue;
                                JSONArray keepMembers = new JSONArray();
                                for (int j = 0; j < members.length(); j++) {
                                    String m = members.optString(j);
                                    if (!removedTags.contains(m)) {
                                        keepMembers.put(m);
                                    }
                                }
                                o.put("outbounds", keepMembers);
                            }
                            root.put("outbounds", keepOuts);
                            warnings.add(xhttp
                                    + " 个 XHTTP 节点不支持已跳过");
                            content = root.toString();
                            brace = 0;
                        }
                    }
                    int leaves = 0;
                    JSONArray outs = root.optJSONArray("outbounds");
                    if (outs != null) {
                        for (int i = 0; i < outs.length(); i++) {
                            JSONObject o = outs.optJSONObject(i);
                            if (o == null) continue;
                            String type = o.optString("type");
                            if (!"selector".equals(type)
                                    && !"urltest".equals(type)
                                    && !"direct".equals(type)
                                    && !"block".equals(type)
                                    && !"dns".equals(type)
                                    && !o.optString("server").isEmpty()) {
                                leaves++;
                            }
                        }
                    }
                    if (leaves == 0) {
                        throw new Exception("JSON 配置里没有节点出口"
                                + "（outbounds 共 "
                                + (outs == null ? 0 : outs.length())
                                + " 个），请确认订阅格式");
                    }
                    return Store.migrateLegacyDnsContent(
                            content.substring(brace));
                }
            } catch (org.json.JSONException ignored) {
                // 不是 JSON，继续按节点串/Clash 解析
            }
        }
        if (content.startsWith("{")) {
            throw new Exception("JSON 不是 sing-box 配置（缺 outbounds）");
        }
        String lower = content.toLowerCase();
        if (lower.startsWith("<!doctype") || lower.startsWith("<html")
                || lower.contains("<head")) {
            throw new Exception("订阅返回的是网页，不是节点数据"
                    + "（链接可能过期、需登录或被拦截）");
        }
        List<JSONObject> nodes = new ArrayList<>();
        List<JSONObject> clashGroups = new ArrayList<>();
        List<String> unsupported = new ArrayList<>();
        Map<String, List<String>> providerTags = new LinkedHashMap<>();
        JSONObject clashMeta = null;
        boolean isClash = content.contains("proxies:")
                || content.contains("proxy-providers:")
                || content.contains("proxy-groups:");
        if (isClash) {
            parseClash(content, nodes, unsupported, clashGroups);
            clashMeta = applyProviders(ctx, content, nodes,
                    unsupported, providerTags, warnings);
        } else {
            String text = content;
            // Base64 变体：整体编码的链接列表/JSON/YAML 都解一层
            String decoded = tryBase64(text.replaceAll("\\s", ""));
            if (decoded != null && !decoded.equals(text)) {
                String d = decoded.trim();
                if (d.startsWith("{") || d.contains("proxies:")
                        || d.contains("proxy-providers:")) {
                    return convert(ctx, d, warnings);
                }
                if (d.contains("://")) text = d;
            }
            // 链接列表：逐行 + 文本中散布的链接都收
            java.util.Set<String> seenLinks = new java.util.HashSet<>();
            for (String line : text.split("\\r?\\n")) {
                String link = line.trim();
                if (link.isEmpty() || !seenLinks.add(link)) continue;
                JSONObject node = parseLink(link, unsupported);
                if (node != null) nodes.add(node);
            }
            if (nodes.isEmpty()) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("(vless|vmess|trojan|ss|hysteria2|hy2)"
                                + "://[^\\s\"']+")
                        .matcher(text);
                while (m.find()) {
                    String link = m.group();
                    if (!seenLinks.add(link)) continue;
                    JSONObject node = parseLink(link, unsupported);
                    if (node != null) nodes.add(node);
                }
            }
        }
        // 订阅常把流量/到期信息做成假节点（127.0.0.1 等），
        // 留着会让 urltest/规则集下载先撞死节点、启动失败，解析时剔除。
        // 只剔假节点：坏凭证节点保留，由 libbox check 报真实原因，
        // 绝不整份删光报「未解析到节点」。
        int parsed = nodes.size();
        nodes.removeIf(n -> !validNode(n));
        if (nodes.isEmpty()) {
            StringBuilder msg = new StringBuilder("未解析到支持的节点");
            if (parsed > 0) {
                msg.append("（解析到 ").append(parsed)
                        .append(" 个，均为流量信息假节点/无效地址）");
            } else if (!unsupported.isEmpty()) {
                msg.append("（不支持的协议：")
                        .append(join(unsupported)).append("）");
            } else {
                msg.append("（内容不是节点链接、Clash 或 sing-box JSON，"
                        + "请确认订阅链接）");
            }
            if (!warnings.isEmpty()) {
                msg.append("（").append(join(warnings)).append("）");
            }
            throw new Exception(msg.toString());
        }
        if (!unsupported.isEmpty()) {
            warnings.add(unsupportedSummary(unsupported));
        }
        return buildConfig(nodes, clashGroups, providerTags,
                clashMeta, warnings);
    }

    /** 内容类型嗅探（诊断日志用，不含内容本身）。 */
    static String sniffType(String raw) {
        if (raw == null) return "empty";
        String c = raw.trim();
        if (c.startsWith("\uFEFF")) c = c.substring(1).trim();
        if (c.isEmpty()) return "empty";
        String lower = c.toLowerCase();
        if (lower.startsWith("<!doctype") || lower.startsWith("<html")
                || lower.contains("<head")) return "html";
        if (c.startsWith("{") && c.contains("\"outbounds\"")) {
            return "sing-box-json";
        }
        if (c.contains("proxies:") || c.contains("proxy-providers:")
                || c.contains("proxy-groups:")) return "clash-yaml";
        if (c.contains("://")) return "node-links";
        String decoded = tryBase64(c.replaceAll("\\s", ""));
        if (decoded != null && (decoded.contains("://")
                || decoded.trim().startsWith("{")
                || decoded.contains("proxies:")
                || decoded.contains("proxy-providers:"))) {
            return "base64";
        }
        return "unknown";
    }

    /**
     * 假节点判定（流量信息节点）：只看地址。UUID/Reality 公钥
     * 不在这里判死——整份订阅都这样时删光只会报「未解析到节点」
     * 与列表节点数对不上；坏凭证由 credentialOk 分档处理。
     */
    static boolean validNode(JSONObject n) {
        String server = n.optString("server").trim().toLowerCase();
        int port = n.optInt("server_port", 0);
        if (server.isEmpty() || port <= 0 || port > 65535) return false;
        return !(server.equals("127.0.0.1") || server.equals("0.0.0.0")
                || server.equals("localhost") || server.equals("::1")
                || server.startsWith("127.") || server.equals("example.com"));
    }

    /** 凭证粗检：UUID 格式/Reality 公钥长度，仅用于优先选节点。 */
    static boolean credentialOk(JSONObject n) {
        String type = n.optString("type");
        if ("vless".equals(type) || "vmess".equals(type)) {
            try {
                java.util.UUID.fromString(n.optString("uuid").trim());
            } catch (Exception e) {
                return false;
            }
        }
        JSONObject tls = n.optJSONObject("tls");
        if (tls != null) {
            JSONObject reality = tls.optJSONObject("reality");
            if (reality != null && reality.optBoolean("enabled")) {
                String pk = reality.optString("public_key").trim();
                if (pk.length() < 40) return false;
            }
        }
        return true;
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String s : list) {
            if (!seen.add(s)) continue;
            if (sb.length() > 0) sb.append("、");
            sb.append(s);
        }
        return sb.toString();
    }

    /** 不支持节点计数提示：XHTTP 单独点名（sing-box 上游
     *  不支持该传输），其余按协议计数。 */
    private static String unsupportedSummary(List<String> unsupported) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String u : unsupported) {
            counts.merge(u, 1, Integer::sum);
        }
        StringBuilder sb = new StringBuilder();
        int xhttp = counts.getOrDefault("xhttp", 0);
        if (xhttp > 0) {
            sb.append(xhttp).append(" 个 XHTTP 节点不支持已跳过");
            counts.remove("xhttp");
        }
        if (!counts.isEmpty()) {
            if (sb.length() > 0) sb.append("；");
            int total = 0;
            StringBuilder kinds = new StringBuilder();
            for (Map.Entry<String, Integer> e : counts.entrySet()) {
                total += e.getValue();
                if (kinds.length() > 0) kinds.append("、");
                kinds.append(e.getKey()).append("×").append(e.getValue());
            }
            sb.append(total).append(" 个不支持的节点已跳过（")
                    .append(kinds).append("）");
        }
        return sb.toString();
    }

    private static String tryBase64(String s) {
        try {
            String padded = s.replace('-', '+').replace('_', '/');
            while (padded.length() % 4 != 0) padded += "=";
            return new String(Base64.decode(padded, Base64.DEFAULT),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static String dec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static Map<String, String> query(String q) {
        Map<String, String> map = new LinkedHashMap<>();
        if (q == null) return map;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) map.put(pair.substring(0, eq),
                    dec(pair.substring(eq + 1)));
        }
        return map;
    }

    /** 解析 userinfo@host:port 与 #name，返回 [userinfo, host, port, name, query] */
    private static String[] parts(String link) {
        String rest = link.substring(link.indexOf("://") + 3);
        String name = "";
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            name = dec(rest.substring(hash + 1));
            rest = rest.substring(0, hash);
        }
        String q = "";
        int qi = rest.indexOf('?');
        if (qi >= 0) {
            q = rest.substring(qi + 1);
            rest = rest.substring(0, qi);
        }
        String user = "";
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            user = rest.substring(0, at);
            rest = rest.substring(at + 1);
        }
        String host = rest;
        String port = "";
        if (rest.startsWith("[")) {
            int end = rest.indexOf(']');
            host = rest.substring(1, end);
            if (end + 1 < rest.length() && rest.charAt(end + 1) == ':') {
                port = rest.substring(end + 2);
            }
        } else {
            int colon = rest.lastIndexOf(':');
            if (colon > 0) {
                host = rest.substring(0, colon);
                port = rest.substring(colon + 1);
            }
        }
        return new String[]{user, host, port, name, q};
    }

    private static JSONObject base(String type, String tag, String host,
                                   String port) throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("tag", tag.isEmpty() ? host : tag);
        o.put("server", host);
        o.put("server_port", Integer.parseInt(port.trim()));
        return o;
    }

    private static void tls(JSONObject o, String serverName, boolean insecure,
                            Map<String, String> q) throws Exception {
        JSONObject tls = new JSONObject();
        tls.put("enabled", true);
        if (serverName != null && !serverName.isEmpty()) {
            tls.put("server_name", serverName);
        }
        if (insecure) tls.put("insecure", true);
        String alpn = q.get("alpn");
        if (alpn != null && !alpn.isEmpty()) {
            JSONArray arr = new JSONArray();
            for (String a : alpn.split(",")) arr.put(a.trim());
            tls.put("alpn", arr);
        }
        String fp = q.get("fp");
        if (fp != null && !fp.isEmpty()) {
            JSONObject utls = new JSONObject();
            utls.put("enabled", true);
            utls.put("fingerprint", fp);
            tls.put("utls", utls);
        }
        o.put("tls", tls);
    }

    /** Reality 必须带 uTLS（内核 initialize 硬要求）：
     *  节点自带 fingerprint 用自带，缺失默认 chrome。 */
    private static void ensureRealityUtls(JSONObject o)
            throws Exception {
        JSONObject tls = o.optJSONObject("tls");
        if (tls == null) return;
        JSONObject reality = tls.optJSONObject("reality");
        if (reality == null || !reality.optBoolean("enabled")) return;
        tls.put("enabled", true);
        JSONObject utls = tls.optJSONObject("utls");
        if (utls == null) {
            utls = new JSONObject();
            tls.put("utls", utls);
        }
        utls.put("enabled", true);
        if (utls.optString("fingerprint").isEmpty()) {
            utls.put("fingerprint", "chrome");
        }
    }

    private static void transport(JSONObject o, Map<String, String> q)
            throws Exception {
        String type = q.getOrDefault("type", "").toLowerCase();
        if ("xhttp".equals(type) || "splithttp".equals(type)) {
            throw new IllegalArgumentException(
                    "unsupported-transport:xhttp");
        }
        if ("ws".equals(type)) {
            JSONObject tr = new JSONObject();
            tr.put("type", "ws");
            tr.put("path", q.getOrDefault("path", "/"));
            String host = q.get("host");
            if (host != null && !host.isEmpty()) {
                JSONObject headers = new JSONObject();
                headers.put("Host", host);
                tr.put("headers", headers);
            }
            String early = q.getOrDefault("wsEarlyData", "");
            if (!early.isEmpty()) {
                try {
                    tr.put("max_early_data", Integer.parseInt(early));
                } catch (Exception ignored) { }
            }
            String earlyHeader = q.getOrDefault("wsEarlyHeader", "");
            if (!earlyHeader.isEmpty()) {
                tr.put("early_data_header_name", earlyHeader);
            }
            o.put("transport", tr);
        } else if ("grpc".equals(type)) {
            JSONObject tr = new JSONObject();
            tr.put("type", "grpc");
            tr.put("service_name", q.getOrDefault("serviceName", ""));
            o.put("transport", tr);
        } else if ("h2".equals(type) || "http".equals(type)) {
            JSONObject tr = new JSONObject();
            tr.put("type", "http");
            String path = q.getOrDefault("h2Path", "");
            if (!path.isEmpty()) tr.put("path", path);
            String host = q.getOrDefault("h2Host", "");
            if (!host.isEmpty()) {
                JSONArray hosts = new JSONArray();
                for (String h : host.split(",")) {
                    if (!h.trim().isEmpty()) {
                        hosts.put(h.trim());
                    }
                }
                if (hosts.length() > 0) tr.put("host", hosts);
            }
            o.put("transport", tr);
        } else if ("httpupgrade".equals(type)) {
            JSONObject tr = new JSONObject();
            tr.put("type", "httpupgrade");
            tr.put("path", q.getOrDefault("path", "/"));
            String host = q.get("host");
            if (host != null && !host.isEmpty()) tr.put("host", host);
            o.put("transport", tr);
        }
    }

    private static JSONObject parseLink(String link,
                                        List<String> unsupported) {
        try {
            String scheme = link.substring(0, link.indexOf("://"))
                    .toLowerCase();
            switch (scheme) {
                case "vless": return parseVless(link);
                case "vmess": return parseVmess(link);
                case "trojan": return parseTrojan(link);
                case "ss": return parseSs(link);
                case "hysteria2":
                case "hy2": return parseHy2(link);
                default:
                    unsupported.add(scheme);
                    return null;
            }
        } catch (Exception e) {
            String msg = e.getMessage();
            if (msg != null && msg.startsWith(
                    "unsupported-transport:")) {
                unsupported.add(msg.substring(
                        "unsupported-transport:".length()));
            }
            return null;
        }
    }

    private static JSONObject parseVless(String link) throws Exception {
        String[] p = parts(link);
        Map<String, String> q = query(p[4]);
        String enc = q.getOrDefault("encryption", "").trim();
        if (!enc.isEmpty() && !"none".equalsIgnoreCase(enc)) {
            throw new IllegalArgumentException(
                    "unsupported-transport:vless-encryption");
        }
        JSONObject o = base("vless", p[3], p[1], p[2]);
        String pe = q.getOrDefault("packetEncoding", "").toLowerCase();
        if ("xudp".equals(pe) || "packetaddr".equals(pe)) {
            o.put("packet_encoding", pe);
        }
        o.put("uuid", dec(p[0]));
        String flow = q.get("flow");
        if (flow != null && !flow.isEmpty()) o.put("flow", flow);
        String security = q.getOrDefault("security", "");
        if ("tls".equals(security) || "reality".equals(security)) {
            tls(o, q.getOrDefault("sni", p[1]),
                    "1".equals(q.get("allowInsecure")), q);
            if ("reality".equals(security)) {
                JSONObject reality = new JSONObject();
                reality.put("enabled", true);
                reality.put("public_key", q.getOrDefault("pbk", ""));
                reality.put("short_id", q.getOrDefault("sid", ""));
                o.getJSONObject("tls").put("reality", reality);
                ensureRealityUtls(o);
            }
        }
        transport(o, q);
        return o;
    }

    private static JSONObject parseVmess(String link) throws Exception {
        String body = link.substring("vmess://".length()).trim();
        if (body.contains("@")) { // vless 式 vmess 链接
            String[] p = parts(link);
            Map<String, String> q = query(p[4]);
            JSONObject o = base("vmess", p[3], p[1], p[2]);
            o.put("uuid", dec(p[0]));
            o.put("security", q.getOrDefault("encryption", "auto"));
            if ("tls".equals(q.get("security"))) {
                tls(o, q.getOrDefault("sni", p[1]), false, q);
            }
            transport(o, q);
            return o;
        }
        String json = tryBase64(body.replaceAll("\\s", ""));
        if (json == null) throw new Exception("vmess base64");
        JSONObject v = new JSONObject(json);
        JSONObject o = base("vmess", v.optString("ps"), v.optString("add"),
                v.optString("port"));
        o.put("uuid", v.optString("id"));
        o.put("alter_id", v.optInt("aid", 0));
        o.put("security", v.optString("scy", "auto"));
        Map<String, String> q = new LinkedHashMap<>();
        q.put("type", v.optString("net"));
        q.put("path", v.optString("path", "/"));
        q.put("host", v.optString("host"));
        if ("tls".equals(v.optString("tls"))) {
            tls(o, v.optString("sni", v.optString("host")), false, q);
        }
        transport(o, q);
        return o;
    }

    private static JSONObject parseTrojan(String link) throws Exception {
        String[] p = parts(link);
        Map<String, String> q = query(p[4]);
        JSONObject o = base("trojan", p[3], p[1], p[2]);
        o.put("password", dec(p[0]));
        tls(o, q.getOrDefault("sni", p[1]),
                "1".equals(q.get("allowInsecure")), q);
        transport(o, q);
        return o;
    }

    private static JSONObject parseSs(String link) throws Exception {
        String[] p = parts(link);
        String user = p[0];
        String method;
        String password;
        if (user.contains(":")) {
            int colon = user.indexOf(':');
            method = dec(user.substring(0, colon));
            password = dec(user.substring(colon + 1));
        } else {
            String decoded = tryBase64(user);
            if (decoded == null || !decoded.contains(":")) {
                throw new Exception("ss userinfo");
            }
            int colon = decoded.indexOf(':');
            method = decoded.substring(0, colon);
            password = decoded.substring(colon + 1);
        }
        JSONObject o = base("shadowsocks", p[3], p[1], p[2]);
        o.put("method", method);
        o.put("password", password);
        return o;
    }

    private static JSONObject parseHy2(String link) throws Exception {
        String[] p = parts(link);
        Map<String, String> q = query(p[4]);
        JSONObject o = base("hysteria2", p[3], p[1], p[2]);
        o.put("password", dec(p[0]));
        tls(o, q.getOrDefault("sni", p[1]),
                "1".equals(q.get("insecure")), q);
        String obfs = q.get("obfs");
        if (obfs != null && !obfs.isEmpty()) {
            JSONObject ob = new JSONObject();
            ob.put("type", obfs);
            ob.put("password", q.getOrDefault("obfs-password", ""));
            o.put("obfs", ob);
        }
        return o;
    }

    // ---- Clash YAML（proxies 段常见字段） ----

    private static void parseClash(String content, List<JSONObject> nodes,
                                   List<String> unsupported,
                                   List<JSONObject> clashGroups) {
        List<Map<String, String>> proxies = new ArrayList<>();
        Map<String, String> cur = null;
        boolean inProxies = false;
        boolean inGroups = false;
        JSONObject curGroup = null;
        JSONArray curMembers = null;
        JSONArray curUse = null;
        boolean inMembers = false;
        boolean inUse = false;
        String section = "";
        for (String rawLine : content.split("\\r?\\n")) {
            String line = rawLine.replace("\t", "  ");
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int indent = line.length() - line.replaceFirst("^ +", "").length();
            if (indent == 0) {
                inProxies = trimmed.startsWith("proxies:");
                inGroups = trimmed.startsWith("proxy-groups:");
                cur = null;
                curGroup = null;
                inMembers = false;
                inUse = false;
                section = "";
                continue;
            }
            if (inGroups) {
                // proxy-groups：name/type/proxies（块列表或 flow），
                // 分组分类每个订阅不一样，保留不丢弃。
                if (trimmed.startsWith("- ")
                        && (trimmed.startsWith("- name:")
                                || trimmed.startsWith("- {")
                                || (indent <= 4 && !inMembers && !inUse))) {
                    inMembers = false;
                    inUse = false;
                    curGroup = new JSONObject();
                    curMembers = new JSONArray();
                    curUse = new JSONArray();
                    try {
                        curGroup.put("members", curMembers);
                        curGroup.put("use", curUse);
                    } catch (Exception ignored) { }
                    clashGroups.add(curGroup);
                    trimmed = trimmed.substring(2).trim();
                    if (trimmed.isEmpty()) continue;
                    if (trimmed.startsWith("{")) {
                        parseFlowGroup(trimmed, curGroup, curMembers);
                        curGroup = null;
                        continue;
                    }
                }
                if (curGroup == null) continue;
                if (inMembers && trimmed.startsWith("- ")) {
                    curMembers.put(unquote(
                            trimmed.substring(2).trim()));
                    continue;
                }
                if (inUse && trimmed.startsWith("- ")) {
                    curUse.put(unquote(trimmed.substring(2).trim()));
                    continue;
                }
                int gcolon = trimmed.indexOf(':');
                if (gcolon <= 0) continue;
                String gkey = trimmed.substring(0, gcolon).trim();
                String gvalue = trimmed.substring(gcolon + 1).trim();
                inMembers = false;
                inUse = false;
                try {
                    if ("name".equals(gkey)) {
                        curGroup.put("name", unquote(gvalue));
                    } else if ("type".equals(gkey)) {
                        curGroup.put("type",
                                unquote(gvalue).toLowerCase());
                    } else if ("include-all".equals(gkey)
                            || "include-all-proxies".equals(gkey)) {
                        curGroup.put("includeAll",
                                String.valueOf(truthy(unquote(gvalue))));
                    } else if ("include-all-providers".equals(gkey)) {
                        curGroup.put("includeAllProviders",
                                String.valueOf(truthy(unquote(gvalue))));
                    } else if ("use".equals(gkey)) {
                        if (gvalue.startsWith("[")) {
                            for (String m : flowList(gvalue)) {
                                curUse.put(m);
                            }
                        } else {
                            inUse = true;
                        }
                    } else if ("filter".equals(gkey)) {
                        curGroup.put("filter", unquote(gvalue));
                    } else if ("exclude-filter".equals(gkey)) {
                        curGroup.put("excludeFilter", unquote(gvalue));
                    } else if ("exclude-type".equals(gkey)) {
                        curGroup.put("excludeType", gvalue);
                    } else if ("proxies".equals(gkey)) {
                        if (gvalue.startsWith("[")) {
                            for (String m : flowList(gvalue)) {
                                curMembers.put(m);
                            }
                        } else {
                            inMembers = true;
                        }
                    }
                } catch (Exception ignored) { }
                continue;
            }
            if (!inProxies) continue;
            if (trimmed.startsWith("- ") && indent >= 4
                    && !section.isEmpty() && cur != null
                    && !trimmed.startsWith("- name:")
                    && !trimmed.startsWith("- {")) {
                // 块列表值（alpn 等）：收集逗号拼接，不误判新节点
                String item = unquote(trimmed.substring(2).trim());
                String prev = cur.get(section);
                cur.put(section,
                        prev == null || prev.isEmpty()
                                ? item : prev + "," + item);
                continue;
            }
            if (trimmed.startsWith("- ")) {
                cur = new LinkedHashMap<>();
                proxies.add(cur);
                section = "";
                trimmed = trimmed.substring(2).trim();
                if (trimmed.isEmpty()) continue;
                if (trimmed.startsWith("{")) {
                    parseFlowMap(trimmed, cur, "");
                    cur = null;
                    continue;
                }
            }
            if (cur == null) continue;
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            String key = trimmed.substring(0, colon).trim();
            String value = unquote(trimmed.substring(colon + 1).trim());
            if (value.isEmpty()) {
                section = key;
                continue;
            }
            if (indent >= 6 && !section.isEmpty()) {
                cur.put(section + "." + key, value);
            } else {
                section = "";
                cur.put(key, value);
            }
        }
        for (Map<String, String> m : proxies) {
            try {
                JSONObject node = clashNode(m, unsupported);
                if (node != null) nodes.add(node);
            } catch (Exception ignored) { }
        }
    }

    /** flow 列表 [a, b, 'c'] -> 成员名（逗号在引号内不拆）。 */
    static List<String> flowList(String s) {
        List<String> out = new ArrayList<>();
        String body = s.trim();
        if (body.startsWith("[")) body = body.substring(1);
        if (body.endsWith("]")) body = body.substring(0, body.length() - 1);
        boolean quote = false;
        char q = 0;
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (quote) {
                if (ch == q) quote = false;
            } else if (ch == '"' || ch == '\'') {
                quote = true;
                q = ch;
            } else if (ch == ',') {
                String item = unquote(body.substring(start, i).trim());
                if (!item.isEmpty()) out.add(item);
                start = i + 1;
            }
        }
        String last = unquote(body.substring(start).trim());
        if (!last.isEmpty()) out.add(last);
        return out;
    }

    /** Clash 分组 flow 写法：- {name: x, type: fallback, proxies: [a, b]} */
    private static void parseFlowGroup(String s, JSONObject group,
                                       JSONArray members) {
        String body = s.trim();
        if (body.startsWith("{")) body = body.substring(1);
        if (body.endsWith("}")) body = body.substring(0, body.length() - 1);
        int depth = 0;
        boolean quote = false;
        char q = 0;
        int start = 0;
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (quote) {
                if (ch == q) quote = false;
            } else if (ch == '"' || ch == '\'') {
                quote = true;
                q = ch;
            } else if (ch == '{' || ch == '[') {
                depth++;
            } else if (ch == '}' || ch == ']') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                parts.add(body.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(body.substring(start));
        for (String part : parts) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            String key = part.substring(0, colon).trim();
            String value = part.substring(colon + 1).trim();
            try {
                if ("name".equals(key)) {
                    group.put("name", unquote(value));
                } else if ("type".equals(key)) {
                    group.put("type", unquote(value).toLowerCase());
                } else if ("include-all".equals(key)
                        || "include-all-proxies".equals(key)) {
                    group.put("includeAll",
                            String.valueOf(truthy(unquote(value))));
                } else if ("include-all-providers".equals(key)) {
                    group.put("includeAllProviders",
                            String.valueOf(truthy(unquote(value))));
                } else if ("use".equals(key)
                        && value.startsWith("[")) {
                    JSONArray use = group.optJSONArray("use");
                    if (use == null) {
                        use = new JSONArray();
                        group.put("use", use);
                    }
                    for (String m : flowList(value)) use.put(m);
                } else if ("filter".equals(key)) {
                    group.put("filter", unquote(value));
                } else if ("exclude-filter".equals(key)) {
                    group.put("excludeFilter", unquote(value));
                } else if ("exclude-type".equals(key)) {
                    group.put("excludeType", value);
                } else if ("proxies".equals(key)
                        && value.startsWith("[")) {
                    for (String m : flowList(value)) members.put(m);
                }
            } catch (Exception ignored) { }
        }
    }

    /** Clash 单行 flow 写法：- {name: x, type: vless, reality-opts: {public-key: y}} */
    static void parseFlowMap(String s, Map<String, String> out,
                                     String prefix) {
        String body = s.trim();
        if (body.startsWith("{")) body = body.substring(1);
        if (body.endsWith("}")) body = body.substring(0, body.length() - 1);
        int depth = 0;
        boolean quote = false;
        char q = 0;
        int start = 0;
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (quote) {
                if (ch == q) quote = false;
            } else if (ch == '"' || ch == '\'') {
                quote = true;
                q = ch;
            } else if (ch == '{' || ch == '[') {
                depth++;
            } else if (ch == '}' || ch == ']') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                parts.add(body.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(body.substring(start));
        for (String part : parts) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            String key = part.substring(0, colon).trim();
            String value = part.substring(colon + 1).trim();
            if (value.startsWith("{")) {
                parseFlowMap(value, out, prefix + key + ".");
            } else if (!value.startsWith("[")) {
                out.put(prefix + key, unquote(value));
            }
        }
    }

    static String unquote(String v) {
        if (v.length() >= 2
                && ((v.startsWith("\"") && v.endsWith("\""))
                || (v.startsWith("'") && v.endsWith("'")))) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    private static boolean truthy(String v) {
        return "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    /** Clash 通用项补齐（与 mihomo 同节点对齐，旧版全丢弃）：
     *  udp:false -> network=tcp；packet-encoding -> packet_encoding；
     *  smux -> multiplex。内核不支持的值不写。 */
    private static void clashCommon(JSONObject o, Map<String, String> m)
            throws Exception {
        if ("false".equalsIgnoreCase(m.getOrDefault("udp", ""))) {
            o.put("network", "tcp");
        }
        String dialer = m.getOrDefault("dialer-proxy", "")
                .trim();
        if (!dialer.isEmpty()) o.put("detour", dialer);
        String pe = m.getOrDefault("packet-encoding", "").toLowerCase();
        if ("xudp".equals(pe) || "packetaddr".equals(pe)) {
            String t = o.optString("type");
            if ("vless".equals(t) || "vmess".equals(t)) {
                o.put("packet_encoding", pe);
            }
        }
        if (truthy(m.getOrDefault("smux.enabled", ""))) {
            JSONObject mux = new JSONObject();
            mux.put("enabled", true);
            String proto = m.getOrDefault("smux.protocol", "smux")
                    .toLowerCase();
            if ("smux".equals(proto) || "yamux".equals(proto)
                    || "h2mux".equals(proto)) {
                mux.put("protocol", proto);
            }
            putIntIf(mux, "max_connections",
                    m.get("smux.max-connections"));
            putIntIf(mux, "min_streams", m.get("smux.min-streams"));
            putIntIf(mux, "max_streams", m.get("smux.max-streams"));
            if (truthy(m.getOrDefault("smux.padding", ""))) {
                mux.put("padding", true);
            }
            if (truthy(m.getOrDefault("smux.brutal-opts.enabled", ""))) {
                JSONObject brutal = new JSONObject();
                brutal.put("enabled", true);
                putIntIf(brutal, "up_mbps",
                        m.get("smux.brutal-opts.up"));
                putIntIf(brutal, "down_mbps",
                        m.get("smux.brutal-opts.down"));
                mux.put("brutal", brutal);
            }
            o.put("multiplex", mux);
        }
    }

    private static void putIntIf(JSONObject o, String key, String v)
            throws Exception {
        if (v == null || v.trim().isEmpty()) return;
        try {
            o.put(key, Integer.parseInt(
                    v.trim().replaceAll("[^0-9-]", "")));
        } catch (Exception ignored) { }
    }

    private static JSONObject clashNode(Map<String, String> m,
                                        List<String> unsupported)
            throws Exception {
        String type = m.getOrDefault("type", "").toLowerCase();
        String name = m.getOrDefault("name", "");
        String server = m.getOrDefault("server", "");
        String port = m.getOrDefault("port", "");
        Map<String, String> q = new LinkedHashMap<>();
        q.put("type", m.getOrDefault("network", ""));
        q.put("path", m.getOrDefault("ws-opts.path", "/"));
        q.put("host", m.getOrDefault("ws-opts.headers.Host",
                m.getOrDefault("ws-headers.Host", "")));
        q.put("serviceName", m.getOrDefault("grpc-opts.grpc-service-name", ""));
        q.put("fp", m.getOrDefault("client-fingerprint", ""));
        // alpn：flow [h2, http/1.1] 或块列表收集的逗号串
        String alpnRaw = m.getOrDefault("alpn", "").trim();
        if (alpnRaw.startsWith("[") && alpnRaw.endsWith("]")) {
            alpnRaw = String.join(",", flowList(alpnRaw));
        }
        if (!alpnRaw.isEmpty()) q.put("alpn", alpnRaw);
        String h2Host = m.getOrDefault("h2-opts.host", "")
                .trim();
        if (h2Host.startsWith("[") && h2Host.endsWith("]")) {
            h2Host = String.join(",", flowList(h2Host));
        }
        q.put("h2Host", h2Host);
        q.put("h2Path", m.getOrDefault("h2-opts.path", ""));
        q.put("wsEarlyData",
                m.getOrDefault("ws-opts.max-early-data", ""));
        q.put("wsEarlyHeader",
                m.getOrDefault("ws-opts.early-data-header-name", ""));
        String network = m.getOrDefault("network", "").toLowerCase();
        boolean xhttpOpts = false;
        for (String k : m.keySet()) {
            if (k.startsWith("xhttp-opts")) xhttpOpts = true;
        }
        if ("xhttp".equals(network) || "splithttp".equals(network)
                || xhttpOpts) {
            unsupported.add("xhttp");
            return null;
        }
        boolean insecure = truthy(m.getOrDefault("skip-cert-verify", ""));
        String sni = m.getOrDefault("servername",
                m.getOrDefault("sni", server));
        switch (type) {
            case "vless": {
                String enc = m.getOrDefault("encryption", "").trim();
                if (!enc.isEmpty() && !"none".equalsIgnoreCase(enc)) {
                    // sing-box 无 VLESS encryption，丢弃参数硬连
                    // 只会连不上：诚实计数跳过
                    unsupported.add("vless-encryption");
                    return null;
                }
                JSONObject o = base("vless", name, server, port);
                o.put("uuid", m.getOrDefault("uuid", ""));
                String flow = m.get("flow");
                if (flow != null && !flow.isEmpty()) o.put("flow", flow);
                if (truthy(m.getOrDefault("tls", ""))
                        || m.containsKey("reality-opts.public-key")) {
                    tls(o, sni, insecure, q);
                    if (m.containsKey("reality-opts.public-key")) {
                        JSONObject reality = new JSONObject();
                        reality.put("enabled", true);
                        reality.put("public_key",
                                m.get("reality-opts.public-key"));
                        reality.put("short_id",
                                m.getOrDefault("reality-opts.short-id", ""));
                        o.getJSONObject("tls").put("reality", reality);
                        ensureRealityUtls(o);
                    }
                }
                transport(o, q);
                clashCommon(o, m);
                return o;
            }
            case "vmess": {
                JSONObject o = base("vmess", name, server, port);
                o.put("uuid", m.getOrDefault("uuid", ""));
                o.put("alter_id",
                        Integer.parseInt(m.getOrDefault("alterId", "0")));
                o.put("security", m.getOrDefault("cipher", "auto"));
                if (truthy(m.getOrDefault("tls", ""))) {
                    tls(o, sni, insecure, q);
                }
                if (truthy(m.getOrDefault("global-padding", ""))) {
                    o.put("global_padding", true);
                }
                if (truthy(m.getOrDefault("authenticated-length", ""))) {
                    o.put("authenticated_length", true);
                }
                transport(o, q);
                clashCommon(o, m);
                return o;
            }
            case "trojan": {
                JSONObject o = base("trojan", name, server, port);
                o.put("password", m.getOrDefault("password", ""));
                tls(o, sni, insecure, q);
                transport(o, q);
                clashCommon(o, m);
                return o;
            }
            case "ss": {
                JSONObject o = base("shadowsocks", name, server, port);
                o.put("method", m.getOrDefault("cipher", ""));
                o.put("password", m.getOrDefault("password", ""));
                // plugin 丢弃=节点假通无流量（低倍率节点常见
                // obfs/v2ray-plugin，FlClash 直喂正常实证）
                String plugin = m.getOrDefault("plugin", "").trim();
                if (!plugin.isEmpty()) {
                    o.put("plugin", plugin);
                    StringBuilder opts = new StringBuilder();
                    for (Map.Entry<String, String> e : m.entrySet()) {
                        if (e.getKey().startsWith("plugin-opts.")) {
                            if (opts.length() > 0) opts.append(';');
                            opts.append(e.getKey().substring(
                                    "plugin-opts.".length()))
                                    .append('=').append(e.getValue());
                        }
                    }
                    if (opts.length() > 0) {
                        o.put("plugin_opts", opts.toString());
                    }
                }
                clashCommon(o, m);
                return o;
            }
            case "tuic": {
                JSONObject o = base("tuic", name, server, port);
                o.put("uuid", m.getOrDefault("uuid", ""));
                o.put("password", m.getOrDefault("password", ""));
                String cc = m.getOrDefault(
                        "congestion-controller", "");
                if (!cc.isEmpty()) {
                    o.put("congestion_control", cc);
                }
                String udpMode = m.getOrDefault(
                        "udp-relay-mode", "");
                if (!udpMode.isEmpty()) {
                    o.put("udp_relay_mode", udpMode);
                }
                if (truthy(m.getOrDefault("reduce-rtt", ""))) {
                    o.put("zero_rtt_handshake", true);
                }
                String hb = m.getOrDefault(
                        "heartbeat-interval", "")
                        .replaceAll("[^0-9]", "");
                if (!hb.isEmpty()) {
                    int ms = Integer.parseInt(hb);
                    o.put("heartbeat",
                            Math.max(1, ms / 1000) + "s");
                }
                tls(o, sni, insecure, q);
                if (truthy(m.getOrDefault("disable-sni", ""))) {
                    o.getJSONObject("tls")
                            .put("disable_sni", true);
                }
                clashCommon(o, m);
                return o;
            }
            case "anytls": {
                JSONObject o = base("anytls", name, server, port);
                o.put("password", m.getOrDefault("password", ""));
                String isc = m.getOrDefault(
                        "idle-session-check-interval", "");
                if (!isc.isEmpty()) {
                    o.put("idle_session_check_interval", isc);
                }
                String ist = m.getOrDefault(
                        "idle-session-timeout", "");
                if (!ist.isEmpty()) {
                    o.put("idle_session_timeout", ist);
                }
                putIntIf(o, "min_idle_session",
                        m.get("min-idle-session"));
                tls(o, sni, insecure, q);
                clashCommon(o, m);
                return o;
            }
            case "hysteria2": {
                JSONObject o = base("hysteria2", name, server, port);
                o.put("password", m.getOrDefault("password", ""));
                tls(o, sni, insecure, q);
                String obfs = m.get("obfs");
                if (obfs != null && !obfs.isEmpty()) {
                    JSONObject ob = new JSONObject();
                    ob.put("type", obfs);
                    ob.put("password", m.getOrDefault("obfs-password", ""));
                    o.put("obfs", ob);
                }
                putIntIf(o, "up_mbps", m.get("up"));
                putIntIf(o, "down_mbps", m.get("down"));
                String ports = m.getOrDefault("ports", "").trim();
                if (!ports.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    for (String p : ports.split(",")) {
                        String v = p.trim();
                        if (!v.isEmpty()) arr.put(v);
                    }
                    if (arr.length() > 0) o.put("server_ports", arr);
                }
                String hop = m.getOrDefault("hop-interval", "").trim();
                if (!hop.isEmpty()) {
                    o.put("hop_interval",
                            hop.matches("\\d+") ? hop + "s" : hop);
                }
                clashCommon(o, m);
                return o;
            }
            case "wireguard": {
                JSONObject o = base("wireguard", name, server,
                        port);
                o.put("private_key",
                        m.getOrDefault("private-key", ""));
                JSONArray address = new JSONArray();
                String ip = m.getOrDefault("ip", "").trim();
                if (!ip.isEmpty()) {
                    address.put(ip.contains("/")
                            ? ip : ip + "/32");
                }
                String ipv6 = m.getOrDefault("ipv6", "").trim();
                if (!ipv6.isEmpty()) {
                    address.put(ipv6.contains("/")
                            ? ipv6 : ipv6 + "/128");
                }
                if (address.length() > 0) {
                    o.put("address", address);
                }
                putIntIf(o, "mtu", m.get("mtu"));
                JSONObject peer = new JSONObject();
                peer.put("server", server);
                peer.put("server_port",
                        Integer.parseInt(port.trim()));
                peer.put("public_key",
                        m.getOrDefault("public-key", ""));
                String psk = m.getOrDefault(
                        "pre-shared-key", "");
                if (!psk.isEmpty()) {
                    peer.put("pre_shared_key", psk);
                }
                String allowed = m.getOrDefault(
                        "allowed-ips", "").trim();
                JSONArray allowArr = new JSONArray();
                if (allowed.startsWith("[")
                        && allowed.endsWith("]")) {
                    for (String a : flowList(allowed)) {
                        allowArr.put(a);
                    }
                } else if (!allowed.isEmpty()) {
                    for (String a : allowed.split(",")) {
                        if (!a.trim().isEmpty()) {
                            allowArr.put(a.trim());
                        }
                    }
                }
                if (allowArr.length() == 0) {
                    allowArr.put("0.0.0.0/0");
                    allowArr.put("::/0");
                }
                peer.put("allowed_ips", allowArr);
                String reserved = m.getOrDefault(
                        "reserved", "").trim();
                if (!reserved.isEmpty()) {
                    JSONArray res = new JSONArray();
                    String body = reserved.replace("[", "")
                            .replace("]", "");
                    for (String v : body.split(",")) {
                        try {
                            res.put(Integer.parseInt(
                                    v.trim()));
                        } catch (Exception ignored) { }
                    }
                    if (res.length() > 0) {
                        peer.put("reserved", res);
                    }
                }
                putIntIf(peer, "persistent_keepalive_interval",
                        m.get("persistent-keepalive"));
                JSONArray peers = new JSONArray();
                peers.put(peer);
                o.put("peers", peers);
                clashCommon(o, m);
                return o;
            }
            case "socks5": {
                if (truthy(m.getOrDefault("tls", ""))) {
                    unsupported.add("socks5-tls");
                    return null;
                }
                JSONObject o = base("socks", name, server, port);
                o.put("version", "5");
                String user = m.getOrDefault("username", "");
                if (!user.isEmpty()) o.put("username", user);
                String pass = m.getOrDefault("password", "");
                if (!pass.isEmpty()) o.put("password", pass);
                clashCommon(o, m);
                return o;
            }
            case "http": {
                JSONObject o = base("http", name, server, port);
                String user = m.getOrDefault("username", "");
                if (!user.isEmpty()) o.put("username", user);
                String pass = m.getOrDefault("password", "");
                if (!pass.isEmpty()) o.put("password", pass);
                if (truthy(m.getOrDefault("tls", ""))) {
                    tls(o, sni, insecure, q);
                }
                clashCommon(o, m);
                return o;
            }
            case "hysteria": {
                String proto = m.getOrDefault("protocol", "")
                        .toLowerCase();
                if (!proto.isEmpty()
                        && !"udp".equals(proto)) {
                    unsupported.add("hysteria-" + proto);
                    return null;
                }
                JSONObject o = base("hysteria", name, server,
                        port);
                String auth = m.getOrDefault("auth-str",
                        m.getOrDefault("auth_str", ""));
                if (!auth.isEmpty()) o.put("auth_str", auth);
                String obfs = m.getOrDefault("obfs", "");
                if (!obfs.isEmpty()) o.put("obfs", obfs);
                putIntIf(o, "up_mbps", m.get("up"));
                putIntIf(o, "down_mbps", m.get("down"));
                tls(o, sni, insecure, q);
                clashCommon(o, m);
                return o;
            }
            default:
                if (!type.isEmpty()) unsupported.add(type);
                return null;
        }
    }


    /**
     * Clash providers 真拉取合并（v0.51）：proxy-provider 节点
     * 并入 nodes 并记录每源最终 tag 供组 use 展开；rule-provider
     * 转 source 规则集落盘，引用与定义记进 _prowl 元数据，
     * 运行期 Store 注入。失败逐项 warning，不整单失败。
     */
    private static JSONObject applyProviders(
            Context ctx, String content, List<JSONObject> nodes,
            List<String> unsupported,
            Map<String, List<String>> providerTags,
            List<String> warnings) throws Exception {
        ClashProviders.Parsed parsed = ClashProviders.parse(content);
        if (!parsed.hasAny() && parsed.ruleSetRefs.isEmpty()) {
            return null;
        }
        if (ctx == null) {
            warnings.add("Clash providers 需在应用内导入才能拉取，已跳过");
            return null;
        }
        JSONObject meta = new JSONObject();
        java.util.Set<String> existingTags =
                new java.util.HashSet<>();
        for (JSONObject n : nodes) {
            existingTags.add(n.optString("tag"));
        }
        // ---- proxy-providers ----
        JSONArray proxyMeta = new JSONArray();
        for (ClashProviders.ProxyDef def : parsed.proxy.values()) {
            String body = ClashProviders.fetchCached(
                    ctx.getFilesDir(), "proxy",
                    "节点源 " + def.name, def.type, def.url,
                    def.path, def.intervalSec, false, warnings);
            if ("http".equals(def.type) && !def.url.isEmpty()) {
                JSONObject pm = new JSONObject();
                pm.put("name", def.name);
                pm.put("url", def.url);
                pm.put("interval", def.intervalSec);
                proxyMeta.put(pm);
            }
            if (body == null) continue;
            List<JSONObject> tmp = new ArrayList<>();
            parseProviderBody(body, tmp, unsupported);
            java.util.regex.Pattern filter = null;
            java.util.regex.Pattern exclude = null;
            try {
                if (!def.filter.isEmpty()) {
                    filter = java.util.regex.Pattern.compile(
                            def.filter);
                }
                if (!def.excludeFilter.isEmpty()) {
                    exclude = java.util.regex.Pattern.compile(
                            def.excludeFilter);
                }
            } catch (Exception e) {
                warnings.add("节点源 " + def.name
                        + " 的 filter 正则无效，已忽略过滤");
            }
            String prefix = def.override.getOrDefault(
                    "additional-prefix", "");
            String suffix = def.override.getOrDefault(
                    "additional-suffix", "");
            List<String> unknownOverride = new ArrayList<>();
            for (String k : def.override.keySet()) {
                if (!"additional-prefix".equals(k)
                        && !"additional-suffix".equals(k)
                        && !"skip-cert-verify".equals(k)
                        && !"udp".equals(k)) {
                    unknownOverride.add(k);
                }
            }
            if (!unknownOverride.isEmpty()) {
                warnings.add("节点源 " + def.name + " 的 override 字段 "
                        + join(unknownOverride) + " 未支持，已忽略");
            }
            List<String> tags = new ArrayList<>();
            int invalid = 0;
            for (JSONObject n : tmp) {
                if (!validNode(n)) { invalid++; continue; }
                String tag = prefix + n.optString("tag") + suffix;
                if (filter != null
                        && !filter.matcher(tag).find()) continue;
                if (exclude != null
                        && exclude.matcher(tag).find()) continue;
                if (truthy(def.override.getOrDefault(
                        "skip-cert-verify", ""))) {
                    JSONObject tls = n.optJSONObject("tls");
                    if (tls != null) tls.put("insecure", true);
                }
                // 重名不静默覆盖：加源名后缀区分，组展开用最终 tag
                if (existingTags.contains(tag)) {
                    tag = tag + " (" + def.name + ")";
                }
                int dup = 2;
                String baseTag = tag;
                while (existingTags.contains(tag)) {
                    tag = baseTag + " " + dup++;
                }
                existingTags.add(tag);
                n.put("tag", tag);
                nodes.add(n);
                tags.add(tag);
            }
            providerTags.put(def.name, tags);
            if (tags.isEmpty()) {
                warnings.add("节点源 " + def.name
                        + " 没有可用节点");
            }
        }
        if (proxyMeta.length() > 0) {
            meta.put("clashProxyProviders", proxyMeta);
        }
        // ---- rule-providers ----
        java.util.Set<String> referenced =
                new java.util.HashSet<>();
        for (String[] ref : parsed.ruleSetRefs) {
            referenced.add(ref[0]);
        }
        JSONArray ruleMeta = new JSONArray();
        Map<String, String> setByProvider = new LinkedHashMap<>();
        for (ClashProviders.RuleDef def : parsed.rule.values()) {
            if (!referenced.contains(def.name)) {
                warnings.add("规则集 " + def.name
                        + " 未被 RULE-SET 引用，未生效");
                continue;
            }
            String body = ClashProviders.fetchCached(
                    ctx.getFilesDir(), "rule",
                    "规则集 " + def.name, def.type, def.url,
                    def.path, def.intervalSec, false, warnings);
            if (body == null) continue;
            JSONObject source = ClashProviders.convertRuleProvider(
                    body, def, warnings);
            if (source == null) continue;
            String file = ClashProviders.saveConverted(
                    ctx.getFilesDir(), def, source);
            String setTag = "clash-" + def.name;
            setByProvider.put(def.name, setTag);
            JSONObject rm = new JSONObject();
            rm.put("name", def.name);
            rm.put("type", def.type);
            rm.put("url", def.url);
            rm.put("path", def.path);
            rm.put("interval", def.intervalSec);
            rm.put("behavior", def.behavior);
            rm.put("format", def.format);
            rm.put("file", file);
            rm.put("set", setTag);
            ruleMeta.put(rm);
        }
        JSONArray clashRules = new JSONArray();
        java.util.Set<String> warnedMissing =
                new java.util.HashSet<>();
        for (String[] ref : parsed.ruleSetRefs) {
            String setTag = setByProvider.get(ref[0]);
            if (setTag == null) {
                if (!parsed.rule.containsKey(ref[0])
                        && warnedMissing.add(ref[0])) {
                    warnings.add("RULE-SET 引用了不存在的规则集 "
                            + ref[0] + "，已跳过");
                }
                continue;
            }
            String target = ref[1];
            if ("DIRECT".equalsIgnoreCase(target)) {
                target = "direct";
            } else if ("REJECT".equalsIgnoreCase(target)
                    || "REJECT-DROP".equalsIgnoreCase(target)) {
                target = "reject";
            }
            JSONObject r = new JSONObject();
            r.put("set", setTag);
            r.put("target", target);
            clashRules.put(r);
        }
        if (ruleMeta.length() > 0) {
            meta.put("clashRuleProviders", ruleMeta);
        }
        if (clashRules.length() > 0) {
            meta.put("clashRules", clashRules);
        }
        return meta.length() > 0 ? meta : null;
    }

    /** provider 节点正文：Clash proxies / 裸列表 / 链接串 / Base64。 */
    private static void parseProviderBody(
            String body, List<JSONObject> out,
            List<String> unsupported) {
        String content = body.trim();
        if (content.startsWith("\uFEFF")) {
            content = content.substring(1).trim();
        }
        if (content.contains("proxies:")) {
            parseClash(content, out, unsupported, new ArrayList<>());
            return;
        }
        if (content.startsWith("- ")) {
            parseClash("proxies:\n" + content, out, unsupported,
                    new ArrayList<>());
            return;
        }
        String text = content;
        String decoded = tryBase64(text.replaceAll("\\s", ""));
        if (decoded != null && decoded.contains("://")) {
            text = decoded;
        } else if (decoded != null
                && decoded.contains("proxies:")) {
            parseClash(decoded, out, unsupported,
                    new ArrayList<>());
            return;
        }
        for (String line : text.split("\\r?\\n")) {
            String link = line.trim();
            if (link.isEmpty() || !link.contains("://")) continue;
            JSONObject node = parseLink(link, unsupported);
            if (node != null) out.add(node);
        }
    }

    private static String buildConfig(List<JSONObject> nodes,
                                      List<JSONObject> clashGroups,
                                      Map<String, List<String>>
                                              providerTags,
                                      JSONObject clashMeta,
                                      List<String> warnings)
            throws Exception {
        // tag 去重
        Map<String, Integer> seen = new LinkedHashMap<>();
        JSONArray tags = new JSONArray();
        for (JSONObject n : nodes) {
            String tag = n.optString("tag");
            int count = seen.containsKey(tag) ? seen.get(tag) + 1 : 1;
            seen.put(tag, count);
            if (count > 1) {
                tag = tag + " " + count;
                n.put("tag", tag);
            }
            tags.put(tag);
        }
        JSONObject root = new JSONObject();
        JSONObject log = new JSONObject();
        log.put("level", "warn");
        root.put("log", log);
        // 入口组：首个自带分组，无分组模板节点选择
        String entryName = "节点选择";
        for (JSONObject g : clashGroups) {
            if (!g.optString("name").isEmpty()) {
                entryName = g.optString("name");
                break;
            }
        }

        JSONObject dns = new JSONObject();
        JSONArray servers = new JSONArray();
        JSONObject remote = new JSONObject();
        remote.put("type", "https");
        remote.put("tag", "remote");
        remote.put("server", "dns.google");
        remote.put("detour", entryName);
        servers.put(remote);
        JSONObject local = new JSONObject();
        local.put("type", "local");
        local.put("tag", "local");
        servers.put(local);
        dns.put("servers", servers);
        dns.put("final", "remote");
        root.put("dns", dns);

        JSONArray inbounds = new JSONArray();
        JSONObject mixed = new JSONObject();
        mixed.put("type", "mixed");
        mixed.put("tag", "mixed-in");
        mixed.put("listen", "127.0.0.1");
        mixed.put("listen_port", 7890);
        inbounds.put(mixed);
        root.put("inbounds", inbounds);

        JSONArray outbounds = new JSONArray();
        // 自带分组保留（名称/顺序/成员）：select->selector、
        // url-test->urltest、fallback->selector+壳管理标记。
        // 无分组才模板 节点选择+自动选择。
        java.util.Set<String> nodeTagSet = new java.util.HashSet<>();
        for (int i = 0; i < tags.length(); i++) {
            nodeTagSet.add(tags.optString(i));
        }
        java.util.Set<String> groupNames = new java.util.HashSet<>();
        for (JSONObject g : clashGroups) {
            String name = g.optString("name");
            if (!name.isEmpty()) groupNames.add(name);
        }
        JSONArray fallbackMeta = new JSONArray();
        JSONArray relayMeta = new JSONArray();
        String firstGroup = "";
        boolean needBlock = false;
        for (JSONObject cg : clashGroups) {
            String name = cg.optString("name");
            if (name.isEmpty() || nodeTagSet.contains(name)) continue;
            String gtype = cg.optString("type");
            JSONArray members = new JSONArray();
            java.util.Set<String> seenM = new java.util.HashSet<>();
            JSONArray rawMembers = cg.optJSONArray("members");
            if (rawMembers != null) {
                for (int j = 0; j < rawMembers.length(); j++) {
                    String m = rawMembers.optString(j);
                    if ("DIRECT".equals(m)) m = "direct";
                    if ("REJECT".equals(m)) m = "block";
                    boolean valid = nodeTagSet.contains(m)
                            || groupNames.contains(m)
                            || "direct".equals(m) || "block".equals(m);
                    if (!valid || !seenM.add(m)) continue;
                    if ("block".equals(m)) needBlock = true;
                    members.put(m);
                }
            }
            // include-all/include-all-proxies：按 mihomo 语义展开
            // 全部节点；use/include-all-providers 展开 provider
            // 节点（v0.51 真拉取合并）。filter/exclude-filter
            // 正则、exclude-type 协议类型过滤共用。
            boolean includeAll = "true".equals(
                    cg.optString("includeAll"));
            JSONArray useArr = cg.optJSONArray("use");
            boolean includeAllProviders = "true".equals(
                    cg.optString("includeAllProviders"));
            if (includeAll || includeAllProviders
                    || (useArr != null && useArr.length() > 0)) {
                java.util.regex.Pattern filter = null;
                java.util.regex.Pattern exclude = null;
                try {
                    if (!cg.optString("filter").isEmpty()) {
                        filter = java.util.regex.Pattern.compile(
                                cg.optString("filter"));
                    }
                    if (!cg.optString("excludeFilter").isEmpty()) {
                        exclude = java.util.regex.Pattern.compile(
                                cg.optString("excludeFilter"));
                    }
                } catch (Exception ignored) { }
                java.util.Set<String> excludeTypes =
                        new java.util.HashSet<>();
                String et = cg.optString("excludeType");
                if (!et.isEmpty()) {
                    for (String t : et.replace("[", "")
                            .replace("]", "").split("[,|]")) {
                        excludeTypes.add(unquote(t.trim())
                                .toLowerCase());
                    }
                }
                java.util.Set<String> wantTags =
                        new java.util.HashSet<>();
                if (includeAll) {
                    for (JSONObject n : nodes) {
                        wantTags.add(n.optString("tag"));
                    }
                }
                if (includeAllProviders) {
                    for (List<String> pTags
                            : providerTags.values()) {
                        wantTags.addAll(pTags);
                    }
                }
                if (useArr != null) {
                    for (int j = 0; j < useArr.length(); j++) {
                        List<String> pTags = providerTags.get(
                                useArr.optString(j));
                        if (pTags != null) wantTags.addAll(pTags);
                    }
                }
                for (JSONObject n : nodes) {
                    String tag = n.optString("tag");
                    if (!wantTags.contains(tag)) continue;
                    if (filter != null
                            && !filter.matcher(tag).find()) continue;
                    if (exclude != null
                            && exclude.matcher(tag).find()) continue;
                    if (excludeTypes.contains(
                            n.optString("type").toLowerCase())) {
                        continue;
                    }
                    if (seenM.add(tag)) members.put(tag);
                }
            }
            if (members.length() == 0) continue;
            JSONObject g = new JSONObject();
            if ("url-test".equals(gtype)
                    || "load-balance".equals(gtype)) {
                g.put("type", "urltest");
                g.put("url",
                        "https://cp.cloudflare.com/generate_204");
                g.put("interval", "3m");
            } else {
                g.put("type", "selector");
                g.put("default", members.optString(0));
                if ("fallback".equals(gtype)) {
                    fallbackMeta.put(name);
                }
                if ("relay".equals(gtype)) {
                    // sing-box 无 relay 原生等价：转 selector
                    // 手动选，整组保留不消失（非链式等价，报告说明）
                    relayMeta.put(name);
                }
            }
            g.put("tag", name);
            g.put("outbounds", members);
            outbounds.put(g);
            if (firstGroup.isEmpty()) firstGroup = name;
        }
        if (firstGroup.isEmpty()) {
            JSONObject selector = new JSONObject();
            selector.put("type", "selector");
            selector.put("tag", "节点选择");
            JSONArray selItems = new JSONArray();
            selItems.put("自动选择");
            selItems.put("direct");
            for (int i = 0; i < tags.length(); i++) {
                selItems.put(tags.get(i));
            }
            selector.put("outbounds", selItems);
            selector.put("default", "自动选择");
            outbounds.put(selector);
            // 自动选择 selector 由壳整轮测速后选最低（同托管生成），
            // 不用内核 urltest 组，避免组批测不重选停在旧节点。
            JSONObject auto = new JSONObject();
            auto.put("type", "selector");
            auto.put("tag", "自动选择");
            auto.put("outbounds", tags);
            auto.put("default", tags.optString(0, ""));
            outbounds.put(auto);
            firstGroup = "节点选择";
            JSONObject meta = new JSONObject();
            meta.put("auto", new JSONArray().put("自动选择"));
            root.put("_prowl", meta);
        } else if (fallbackMeta.length() > 0
                || relayMeta.length() > 0) {
            JSONObject meta = new JSONObject();
            meta.put("fallback", fallbackMeta);
            meta.put("relay", relayMeta);
            root.put("_prowl", meta);
        }
        if (clashMeta != null) {
            JSONObject meta = root.optJSONObject("_prowl");
            if (meta == null) {
                meta = new JSONObject();
                root.put("_prowl", meta);
            }
            // RULE-SET 目标校验：组/节点不存在的规则如实丢弃计数，
            // 不生成指向空气的运行规则
            JSONArray clashRules =
                    clashMeta.optJSONArray("clashRules");
            if (clashRules != null) {
                JSONArray keepRules = new JSONArray();
                int dropped = 0;
                for (int i = 0; i < clashRules.length(); i++) {
                    JSONObject r = clashRules.optJSONObject(i);
                    if (r == null) continue;
                    String target = r.optString("target");
                    if ("direct".equals(target)
                            || "reject".equals(target)
                            || nodeTagSet.contains(target)
                            || groupNames.contains(target)) {
                        keepRules.put(r);
                    } else {
                        dropped++;
                    }
                }
                if (dropped > 0) {
                    warnings.add(dropped
                            + " 条 RULE-SET 规则目标组不存在，已跳过");
                }
                clashMeta.put("clashRules", keepRules);
            }
            java.util.Iterator<String> keys = clashMeta.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                meta.put(k, clashMeta.opt(k));
            }
        }
        for (JSONObject n : nodes) outbounds.put(n);
        JSONObject direct = new JSONObject();
        direct.put("type", "direct");
        direct.put("tag", "direct");
        outbounds.put(direct);
        if (needBlock) {
            JSONObject block = new JSONObject();
            block.put("type", "block");
            block.put("tag", "block");
            outbounds.put(block);
        }
        root.put("outbounds", outbounds);

        JSONObject route = new JSONObject();
        JSONArray rules = new JSONArray();
        JSONObject sniff = new JSONObject();
        sniff.put("action", "sniff");
        rules.put(sniff);
        JSONObject hijack = new JSONObject();
        hijack.put("protocol", "dns");
        hijack.put("action", "hijack-dns");
        rules.put(hijack);
        route.put("rules", rules);
        route.put("final", entryName);
        route.put("auto_detect_interface", true);
        route.put("default_domain_resolver", "local");
        root.put("route", route);

        JSONObject exp = new JSONObject();
        JSONObject cache = new JSONObject();
        cache.put("enabled", true);
        exp.put("cache_file", cache);
        root.put("experimental", exp);
        return root.toString(2);
    }
}
