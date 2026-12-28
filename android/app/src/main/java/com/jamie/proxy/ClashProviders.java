package com.jamie.proxy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Clash proxy-providers / rule-providers 兼容（v0.51 补短板）。
 * 此前这两段被整段忽略：只有 provider 的订阅导入直接失败，
 * 混合订阅 provider 节点与 RULE-SET 规则静默丢失。
 *
 * 真生效子集：
 * - proxy-provider http 拉取节点（YAML proxies / 节点链接 /
 *   Base64），filter/exclude-filter、override 前后缀与
 *   skip-cert-verify，组 use / include-all-providers 展开；
 * - rule-provider http 拉取并转 sing-box source 规则集落盘，
 *   RULE-SET 引用注入运行配置（behavior domain/ipcidr/
 *   classical，format yaml/text；mrs 二进制如实提示不支持）；
 * - 壳下载缓存按 interval 复用/刷新，失败用旧缓存并提示，
 *   没缓存如实跳过，绝不假装导入成功；
 * - type file 只读设备上真实存在的路径，不存在如实跳过；
 * - health-check 不单独跑，壳自动选择测速代偿（不假装）。
 */
final class ClashProviders {
    private ClashProviders() {}

    static final class ProxyDef {
        String name = "";
        String type = "";
        String url = "";
        String path = "";
        long intervalSec = 0;
        String filter = "";
        String excludeFilter = "";
        final Map<String, String> override = new LinkedHashMap<>();
    }

    static final class RuleDef {
        String name = "";
        String type = "";
        String url = "";
        String path = "";
        long intervalSec = 0;
        String behavior = "";
        String format = "";
    }

    static final class Parsed {
        final LinkedHashMap<String, ProxyDef> proxy =
                new LinkedHashMap<>();
        final LinkedHashMap<String, RuleDef> rule =
                new LinkedHashMap<>();
        /** RULE-SET 引用：[provider 名, 目标]，按订阅顺序。 */
        final List<String[]> ruleSetRefs = new ArrayList<>();

        boolean hasAny() {
            return !proxy.isEmpty() || !rule.isEmpty();
        }
    }

    // ---- 解析 ----

    static Parsed parse(String content) {
        Parsed out = new Parsed();
        String section = "";
        ProxyDef curProxy = null;
        RuleDef curRule = null;
        String nested = "";
        int nameIndent = -1;
        for (String rawLine : content.split("\\r?\\n")) {
            String line = rawLine.replace("\t", "  ");
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int indent = line.length()
                    - line.replaceFirst("^ +", "").length();
            if (indent == 0) {
                if (trimmed.startsWith("proxy-providers:")) {
                    section = "proxy";
                } else if (trimmed.startsWith("rule-providers:")) {
                    section = "rule";
                } else if (trimmed.startsWith("rules:")) {
                    section = "rules";
                } else {
                    section = "";
                }
                curProxy = null;
                curRule = null;
                nested = "";
                nameIndent = -1;
                continue;
            }
            if ("rules".equals(section)) {
                if (!trimmed.startsWith("- ")) continue;
                String item = SubParser.unquote(
                        trimmed.substring(2).trim());
                String[] parts = item.split(",");
                if (parts.length >= 3
                        && "RULE-SET".equalsIgnoreCase(
                                parts[0].trim())) {
                    out.ruleSetRefs.add(new String[]{
                            parts[1].trim(), parts[2].trim()});
                }
                continue;
            }
            if (!"proxy".equals(section) && !"rule".equals(section)) {
                continue;
            }
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            String key = SubParser.unquote(
                    trimmed.substring(0, colon).trim());
            String value = trimmed.substring(colon + 1).trim();
            if (nameIndent < 0) nameIndent = indent;
            if (indent == nameIndent) {
                // provider 名行（块写法 value 空，flow 写法 value={...}）
                nested = "";
                if ("proxy".equals(section)) {
                    curProxy = new ProxyDef();
                    curProxy.name = key;
                    out.proxy.put(key, curProxy);
                    curRule = null;
                    if (value.startsWith("{")) {
                        Map<String, String> flow =
                                new LinkedHashMap<>();
                        SubParser.parseFlowMap(value, flow, "");
                        for (Map.Entry<String, String> e
                                : flow.entrySet()) {
                            applyProxyKey(curProxy, e.getKey(),
                                    e.getValue());
                        }
                    }
                } else {
                    curRule = new RuleDef();
                    curRule.name = key;
                    out.rule.put(key, curRule);
                    curProxy = null;
                    if (value.startsWith("{")) {
                        Map<String, String> flow =
                                new LinkedHashMap<>();
                        SubParser.parseFlowMap(value, flow, "");
                        for (Map.Entry<String, String> e
                                : flow.entrySet()) {
                            applyRuleKey(curRule, e.getKey(),
                                    e.getValue());
                        }
                    }
                }
                continue;
            }
            // provider 字段行 / 嵌套行（override、health-check）
            if (value.isEmpty()) {
                nested = key;
                continue;
            }
            String fullKey = nested.isEmpty() ? key : nested + "." + key;
            if (value.startsWith("{")) {
                Map<String, String> flow = new LinkedHashMap<>();
                SubParser.parseFlowMap(value, flow, key + ".");
                for (Map.Entry<String, String> e : flow.entrySet()) {
                    if (curProxy != null) {
                        applyProxyKey(curProxy, e.getKey(),
                                e.getValue());
                    } else if (curRule != null) {
                        applyRuleKey(curRule, e.getKey(),
                                e.getValue());
                    }
                }
                continue;
            }
            String v = SubParser.unquote(value);
            if (curProxy != null) applyProxyKey(curProxy, fullKey, v);
            else if (curRule != null) applyRuleKey(curRule, fullKey, v);
        }
        return out;
    }

    private static void applyProxyKey(ProxyDef d, String key,
                                      String value) {
        switch (key) {
            case "type": d.type = value.toLowerCase(); break;
            case "url": d.url = value; break;
            case "path": d.path = value; break;
            case "interval":
                try { d.intervalSec = Long.parseLong(value.trim()); }
                catch (Exception ignored) { }
                break;
            case "filter": d.filter = value; break;
            case "exclude-filter": d.excludeFilter = value; break;
            default:
                if (key.startsWith("override.")) {
                    d.override.put(key.substring(9), value);
                }
                break;
        }
    }

    private static void applyRuleKey(RuleDef d, String key,
                                     String value) {
        switch (key) {
            case "type": d.type = value.toLowerCase(); break;
            case "url": d.url = value; break;
            case "path": d.path = value; break;
            case "interval":
                try { d.intervalSec = Long.parseLong(value.trim()); }
                catch (Exception ignored) { }
                break;
            case "behavior": d.behavior = value.toLowerCase(); break;
            case "format": d.format = value.toLowerCase(); break;
            default: break;
        }
    }

    // ---- 拉取与缓存 ----

    static File dir(File filesDir) {
        File d = new File(filesDir, "clash-providers");
        d.mkdirs();
        return d;
    }

    static File dir(Context c) {
        return dir(c.getFilesDir());
    }

    private static File cacheFile(File filesDir, String kind,
                                  String url) {
        return new File(dir(filesDir),
                RuleSets.sha256(kind + "|" + url) + ".cache");
    }

    static File convertedFile(File filesDir, String fileName) {
        return new File(dir(filesDir), fileName);
    }

    private static boolean fresh(File f, long intervalSec) {
        if (!f.isFile() || f.length() == 0) return false;
        if (intervalSec <= 0) return true;
        return System.currentTimeMillis() - f.lastModified()
                <= intervalSec * 1000L;
    }

    private static String readFile(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 16 * 1024 * 1024) return null;
            }
            return new String(out.toByteArray(),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeFile(File f, byte[] data) {
        try {
            File tmp = new File(f.getParentFile(),
                    f.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) {
                try (FileOutputStream out =
                             new FileOutputStream(f)) {
                    out.write(data);
                }
                tmp.delete();
            }
        } catch (Exception ignored) { }
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "clash.meta/v1.19.0");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code);
        }
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 16 * 1024 * 1024) {
                throw new Exception("文件过大");
            }
        }
        in.close();
        byte[] bytes = out.toByteArray();
        String enc = conn.getContentEncoding();
        boolean gzip = (enc != null
                && enc.toLowerCase().contains("gzip"))
                || (bytes.length > 2
                        && (bytes[0] & 0xFF) == 0x1F
                        && (bytes[1] & 0xFF) == 0x8B);
        if (gzip) {
            try (java.util.zip.GZIPInputStream gz =
                    new java.util.zip.GZIPInputStream(
                            new java.io.ByteArrayInputStream(bytes))) {
                ByteArrayOutputStream plain =
                        new ByteArrayOutputStream();
                while ((n = gz.read(buf)) > 0) {
                    plain.write(buf, 0, n);
                    if (plain.size() > 16 * 1024 * 1024) {
                        throw new Exception("文件过大");
                    }
                }
                bytes = plain.toByteArray();
            }
        }
        return bytes;
    }

    /**
     * 取 provider 内容：缓存新鲜直接用；过期/强制重下，失败
     * 用旧缓存并提示；没缓存失败如实跳过。label 如「节点源 x」。
     * 返回 null 表示没取到（warning 已记）。
     */
    static String fetchCached(File filesDir, String kind,
                              String label, String type, String url,
                              String path, long intervalSec,
                              boolean force,
                              List<String> warnings) {
        if ("file".equals(type)) {
            List<File> candidates = new ArrayList<>();
            if (path != null && !path.isEmpty()) {
                candidates.add(new File(path));
                candidates.add(new File(filesDir, path));
                candidates.add(new File(dir(filesDir),
                        new File(path).getName()));
            }
            for (File f : candidates) {
                if (f.isFile()) {
                    String body = readFile(f);
                    if (body != null && !body.trim().isEmpty()) {
                        return body;
                    }
                }
            }
            warnings.add(label + " 是本地文件类型，设备上找不到该文件，已跳过");
            return null;
        }
        if (!"http".equals(type)) {
            warnings.add(label + " 类型 " + type + " 不支持，已跳过");
            return null;
        }
        if (url == null || url.isEmpty()) {
            warnings.add(label + " 没有 url，已跳过");
            return null;
        }
        File cache = cacheFile(filesDir, kind, url);
        if (!force && fresh(cache, intervalSec)) {
            String body = readFile(cache);
            if (body != null && !body.trim().isEmpty()) return body;
        }
        try {
            byte[] data = download(url);
            String body = new String(data, StandardCharsets.UTF_8);
            if (body.trim().isEmpty()) {
                throw new Exception("内容为空");
            }
            writeFile(cache, data);
            return body;
        } catch (Exception e) {
            String cached = cache.isFile() ? readFile(cache) : null;
            if (cached != null && !cached.trim().isEmpty()) {
                warnings.add(label + " 拉取失败（"
                        + RuleSets.failureReason(e) + "），已用缓存");
                return cached;
            }
            warnings.add(label + " 拉取失败（"
                    + RuleSets.failureReason(e) + "），已跳过");
            return null;
        }
    }

    // ---- rule-provider 转 sing-box source 规则集 ----

    /** payload 行：yaml 取 payload: 列表，text 取全部非空行。 */
    static List<String> payloadLines(String content, String format) {
        List<String> lines = new ArrayList<>();
        if ("text".equals(format)) {
            for (String raw : content.split("\\r?\\n")) {
                String s = raw.trim();
                if (!s.isEmpty() && !s.startsWith("#")) lines.add(s);
            }
            return lines;
        }
        boolean inPayload = false;
        for (String raw : content.split("\\r?\\n")) {
            String line = raw.replace("\t", "  ");
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int indent = line.length()
                    - line.replaceFirst("^ +", "").length();
            if (indent == 0) {
                inPayload = trimmed.startsWith("payload:");
                String rest = inPayload
                        ? trimmed.substring("payload:".length()).trim()
                        : "";
                if (rest.startsWith("[")) {
                    lines.addAll(SubParser.flowList(rest));
                }
                continue;
            }
            if (inPayload && trimmed.startsWith("- ")) {
                lines.add(SubParser.unquote(
                        trimmed.substring(2).trim()));
            }
        }
        // yaml 没写 payload: 段时按纯行兜底（部分源就是裸列表）
        if (lines.isEmpty() && !content.contains("payload:")) {
            for (String raw : content.split("\\r?\\n")) {
                String s = raw.trim();
                if (s.startsWith("- ")) {
                    lines.add(SubParser.unquote(
                            s.substring(2).trim()));
                }
            }
        }
        return lines;
    }

    /**
     * 转 source 规则集 JSON。mrs 返回 null 并记 warning；
     * 不支持的 classical 条目计数提示，不整单失败。
     */
    static JSONObject convertRuleProvider(String content,
                                          RuleDef def,
                                          List<String> warnings) {
        String format = def.format.isEmpty() ? "yaml" : def.format;
        if ("mrs".equals(format)) {
            warnings.add("规则集 " + def.name
                    + " 是 mrs 二进制格式，不支持，已跳过");
            return null;
        }
        List<String> lines = payloadLines(content, format);
        JSONArray rules = new JSONArray();
        Map<String, JSONArray> buckets = new LinkedHashMap<>();
        int skipped = 0;
        try {
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (line.isEmpty()) continue;
                if ("ipcidr".equals(def.behavior)) {
                    if (validCidr(line)) {
                        bucket(buckets, "ip_cidr").put(line);
                    } else skipped++;
                } else if ("classical".equals(def.behavior)) {
                    if (!classicalLine(line, buckets)) skipped++;
                } else {
                    // domain（缺省）：+.x 后缀含本级，*.x 后缀，
                    // 裸域名精确
                    if (line.startsWith("+.")) {
                        bucket(buckets, "domain_suffix")
                                .put(line.substring(2));
                    } else if (line.startsWith("*.")) {
                        bucket(buckets, "domain_suffix")
                                .put(line.substring(2));
                    } else if (line.contains(".")) {
                        bucket(buckets, "domain").put(line);
                    } else skipped++;
                }
            }
            for (Map.Entry<String, JSONArray> e
                    : buckets.entrySet()) {
                if (e.getValue().length() == 0) continue;
                JSONObject r = new JSONObject();
                r.put(e.getKey(), e.getValue());
                rules.put(r);
            }
        } catch (Exception e) {
            warnings.add("规则集 " + def.name + " 转换失败，已跳过");
            return null;
        }
        if (skipped > 0) {
            warnings.add("规则集 " + def.name + " 有 " + skipped
                    + " 条不支持的条目已跳过");
        }
        if (rules.length() == 0) {
            warnings.add("规则集 " + def.name + " 没有可用条目，已跳过");
            return null;
        }
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("rules", rules);
            return root;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONArray bucket(Map<String, JSONArray> buckets,
                                    String key) {
        JSONArray a = buckets.get(key);
        if (a == null) {
            a = new JSONArray();
            buckets.put(key, a);
        }
        return a;
    }

    private static boolean validCidr(String s) {
        int slash = s.lastIndexOf('/');
        if (slash <= 0) return false;
        try {
            int bits = Integer.parseInt(s.substring(slash + 1));
            String addr = s.substring(0, slash);
            if (addr.contains(":")) return bits >= 0 && bits <= 128;
            String[] parts = addr.split("\\.");
            if (parts.length != 4 || bits < 0 || bits > 32) {
                return false;
            }
            for (String p : parts) {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean classicalLine(
            String line, Map<String, JSONArray> buckets) {
        String[] parts = line.split(",");
        if (parts.length < 2) return false;
        String kind = parts[0].trim().toUpperCase();
        String value = parts[1].trim();
        switch (kind) {
            case "DOMAIN":
                bucket(buckets, "domain").put(value);
                return true;
            case "DOMAIN-SUFFIX":
                bucket(buckets, "domain_suffix").put(value);
                return true;
            case "DOMAIN-KEYWORD":
                bucket(buckets, "domain_keyword").put(value);
                return true;
            case "IP-CIDR":
            case "IP-CIDR6":
                if (!validCidr(value)) return false;
                bucket(buckets, "ip_cidr").put(value);
                return true;
            case "SRC-IP-CIDR":
                if (!validCidr(value)) return false;
                bucket(buckets, "source_ip_cidr").put(value);
                return true;
            case "DST-PORT":
                try {
                    bucket(buckets, "port")
                            .put(Integer.parseInt(value));
                    return true;
                } catch (Exception e) {
                    return false;
                }
            default:
                return false;
        }
    }

    /** 转换结果落盘，返回文件名（meta 只记文件名，路径运行时拼）。 */
    static String saveConverted(File filesDir, RuleDef def,
                                JSONObject source) {
        String key = def.url.isEmpty() ? def.path : def.url;
        String name = RuleSets.sha256("rule|" + key) + ".json";
        writeFile(convertedFile(filesDir, name),
                source.toString().getBytes(StandardCharsets.UTF_8));
        return name;
    }

    // ---- 按 interval 刷新（连接中 VpnSvc 定期调用） ----

    private static JSONObject prowlMeta(String storedContent) {
        try {
            return new JSONObject(storedContent)
                    .optJSONObject("_prowl");
        } catch (Exception e) {
            return null;
        }
    }

    /** 规则集 provider 过期则重拉重转，内容变了返回 true。 */
    static boolean refreshRuleProviders(Context c,
                                        String storedContent) {
        JSONObject meta = prowlMeta(storedContent);
        JSONArray providers = meta == null ? null
                : meta.optJSONArray("clashRuleProviders");
        if (providers == null || providers.length() == 0) {
            return false;
        }
        boolean changed = false;
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = providers.optJSONObject(i);
            if (p == null) continue;
            long interval = p.optLong("interval", 0);
            if (interval <= 0) continue;
            File converted = convertedFile(c.getFilesDir(),
                    p.optString("file"));
            if (fresh(converted, interval)) continue;
            RuleDef def = new RuleDef();
            def.name = p.optString("name");
            def.type = p.optString("type", "http");
            def.url = p.optString("url");
            def.path = p.optString("path");
            def.intervalSec = interval;
            def.behavior = p.optString("behavior");
            def.format = p.optString("format");
            List<String> warnings = new ArrayList<>();
            String body = fetchCached(c.getFilesDir(), "rule",
                    "规则集 " + def.name, def.type, def.url,
                    def.path, interval, true, warnings);
            for (String w : warnings) Box.appendLog(w);
            if (body == null) continue;
            JSONObject source = convertRuleProvider(body, def,
                    warnings);
            if (source == null) continue;
            String before = converted.isFile()
                    ? readFile(converted) : null;
            String after = source.toString();
            if (!after.equals(before)) {
                writeFile(converted,
                        after.getBytes(StandardCharsets.UTF_8));
                changed = true;
                Box.appendLog("clash rule-provider updated: "
                        + def.name);
            } else {
                // 内容没变也刷新 mtime，免得每分钟重拉
                converted.setLastModified(
                        System.currentTimeMillis());
            }
        }
        return changed;
    }

    /** 节点源 provider 缓存是否过期（过期触发整份订阅更新）。 */
    static boolean proxyProviderStale(Context c,
                                      String storedContent) {
        JSONObject meta = prowlMeta(storedContent);
        JSONArray providers = meta == null ? null
                : meta.optJSONArray("clashProxyProviders");
        if (providers == null) return false;
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = providers.optJSONObject(i);
            if (p == null) continue;
            long interval = p.optLong("interval", 0);
            if (interval <= 0) continue;
            File cache = cacheFile(c.getFilesDir(), "proxy",
                    p.optString("url"));
            if (!fresh(cache, interval)) return true;
        }
        return false;
    }

    static boolean hasProviders(String storedContent) {
        JSONObject meta = prowlMeta(storedContent);
        if (meta == null) return false;
        JSONArray a = meta.optJSONArray("clashRuleProviders");
        JSONArray b = meta.optJSONArray("clashProxyProviders");
        return (a != null && a.length() > 0)
                || (b != null && b.length() > 0);
    }
}
