package com.jamie.proxy;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 配置编译器纯核心（无 Android 依赖，可离机真跑）：
 * JSON 解析/规范化、语义 Dry-Run 校验、SHA-256、原子落盘。
 * 流水线：输入 -> 生成（驱动翻译）-> 安全不变量校验 ->
 * 规范化 -> 哈希 -> 原子快照；失败保留上一份可用快照。
 * 错误只带阶段与类别，绝不带订阅/节点秘密原文。
 */
final class CompilerCore {
    private CompilerCore() {}

    static final class CompileException extends Exception {
        final String stage;
        final String type;
        CompileException(String stage, String type) {
            super(stage + "/" + type);
            this.stage = stage;
            this.type = type;
        }
    }

    // ---- SHA-256 ----
    static String sha256(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 unavailable");
        }
    }

    // ---- JSON 解析（确定性：对象键排序输出）----
    static Object parseJson(String text) throws CompileException {
        Parser p = new Parser(text == null ? "" : text);
        Object v = p.value();
        p.ws();
        if (!p.end()) throw new CompileException("input", "json-trailing");
        return v;
    }

    private static final class Parser {
        private final String s;
        private int i;
        Parser(String s) { this.s = s; }
        boolean end() { return i >= s.length(); }
        void ws() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
                else break;
            }
        }
        private char peek() throws CompileException {
            ws();
            if (end()) throw new CompileException("input", "json-eof");
            return s.charAt(i);
        }
        Object value() throws CompileException {
            char c = peek();
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (c == 't') { literal("true"); return Boolean.TRUE; }
            if (c == 'f') { literal("false"); return Boolean.FALSE; }
            if (c == 'n') { literal("null"); return null; }
            return number();
        }
        private void literal(String lit) throws CompileException {
            if (!s.startsWith(lit, i)) {
                throw new CompileException("input", "json-literal");
            }
            i += lit.length();
        }
        private Map<String, Object> object() throws CompileException {
            Map<String, Object> out = new LinkedHashMap<>();
            i++; // {
            if (peek() == '}') { i++; return out; }
            while (true) {
                if (peek() != '"') {
                    throw new CompileException("input", "json-key");
                }
                String k = string();
                if (peek() != ':') {
                    throw new CompileException("input", "json-colon");
                }
                i++;
                out.put(k, value());
                char c = peek();
                if (c == ',') { i++; continue; }
                if (c == '}') { i++; return out; }
                throw new CompileException("input", "json-object");
            }
        }
        private List<Object> array() throws CompileException {
            List<Object> out = new ArrayList<>();
            i++; // [
            if (peek() == ']') { i++; return out; }
            while (true) {
                out.add(value());
                char c = peek();
                if (c == ',') { i++; continue; }
                if (c == ']') { i++; return out; }
                throw new CompileException("input", "json-array");
            }
        }
        private String string() throws CompileException {
            StringBuilder sb = new StringBuilder();
            i++; // "
            while (true) {
                if (end()) throw new CompileException("input", "json-string");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (end()) {
                        throw new CompileException("input", "json-escape");
                    }
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': {
                            if (i + 4 > s.length()) {
                                throw new CompileException(
                                        "input", "json-unicode");
                            }
                            try {
                                sb.append((char) Integer.parseInt(
                                        s.substring(i, i + 4), 16));
                            } catch (NumberFormatException ex) {
                                throw new CompileException(
                                        "input", "json-unicode");
                            }
                            i += 4;
                            break;
                        }
                        default:
                            throw new CompileException(
                                    "input", "json-escape");
                    }
                } else {
                    sb.append(c);
                }
            }
        }
        private Object number() throws CompileException {
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            boolean dot = false, exp = false;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c >= '0' && c <= '9') { i++; continue; }
                if (c == '.' && !dot && !exp) { dot = true; i++; continue; }
                if ((c == 'e' || c == 'E') && !exp) {
                    exp = true; i++;
                    if (i < s.length()
                            && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                    continue;
                }
                break;
            }
            if (start == i) throw new CompileException("input", "json-value");
            String raw = s.substring(start, i);
            try {
                // 规范化数值：1.0 与 1 同输出，哈希稳定
                return new java.math.BigDecimal(raw)
                        .stripTrailingZeros();
            } catch (NumberFormatException e) {
                throw new CompileException("input", "json-number");
            }
        }
    }

    /** 规范化 JSON：键排序、无空白、数值规范化。同输入同输出。 */
    static String canonicalJson(String text) throws CompileException {
        StringBuilder sb = new StringBuilder();
        writeCanonical(parseJson(text), sb);
        return sb.toString();
    }

    private static void writeCanonical(Object v, StringBuilder sb) {
        if (v == null) { sb.append("null"); return; }
        if (v instanceof Boolean) { sb.append(v); return; }
        if (v instanceof java.math.BigDecimal) {
            sb.append(((java.math.BigDecimal) v).toPlainString());
            return;
        }
        if (v instanceof String) { writeString((String) v, sb); return; }
        if (v instanceof List) {
            sb.append('[');
            boolean first = true;
            for (Object e : (List<?>) v) {
                if (!first) sb.append(',');
                first = false;
                writeCanonical(e, sb);
            }
            sb.append(']');
            return;
        }
        if (v instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> sorted =
                    new TreeMap<>((Map<String, Object>) v);
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : sorted.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeString(e.getKey(), sb);
                sb.append(':');
                writeCanonical(e.getValue(), sb);
            }
            sb.append('}');
            return;
        }
        writeString(String.valueOf(v), sb);
    }

    private static void writeString(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    // ---- 语义校验辅助 ----
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        return v instanceof Map ? (Map<String, Object>) v : null;
    }
    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object v) {
        return v instanceof List ? (List<Object>) v : null;
    }
    private static String asStr(Object v) {
        return v instanceof String ? (String) v : "";
    }
    private static void fail(String type) throws CompileException {
        throw new CompileException("validate", type);
    }

    /**
     * sing-box Dry-Run：引用完整性 + 模式优先级 + 智能基线不变量。
     * mode 0智能 1全局 2直连；expectBaseline=托管生成时查基线
     * （国内域名直连先于 GeoIP 纯 IP 兜底、私网直连、sniff、
     * 国内 DNS 本地解析、FakeIP）。原样模式不强加基线。
     */
    static void validateSingBox(String canonical, int mode,
                                boolean expectBaseline)
            throws CompileException {
        Map<String, Object> root = asMap(parseJson(canonical));
        if (root == null) fail("root-not-object");
        List<Object> outs = asList(root.get("outbounds"));
        if (outs == null || outs.isEmpty()) fail("no-outbounds");
        Map<String, Map<String, Object>> byTag = new LinkedHashMap<>();
        int realNodes = 0;
        for (Object o : outs) {
            Map<String, Object> ob = asMap(o);
            if (ob == null) fail("outbound-not-object");
            String tag = asStr(ob.get("tag"));
            String type = asStr(ob.get("type"));
            if (tag.isEmpty() || type.isEmpty()) fail("outbound-no-tag");
            if (byTag.put(tag, ob) != null) fail("duplicate-tag");
            if (!asStr(ob.get("server")).isEmpty()) {
                realNodes++;
                Object port = ob.get("server_port");
                if (port instanceof java.math.BigDecimal) {
                    int p = ((java.math.BigDecimal) port).intValue();
                    if (p < 1 || p > 65535) fail("bad-server-port");
                }
            }
        }
        if (mode != 2 && realNodes == 0) fail("no-real-nodes");
        for (Map<String, Object> ob : byTag.values()) {
            String type = asStr(ob.get("type"));
            if ("selector".equals(type) || "urltest".equals(type)) {
                List<Object> members = asList(ob.get("outbounds"));
                if (members == null || members.isEmpty()) {
                    fail("empty-group");
                }
                for (Object m : members) {
                    if (!byTag.containsKey(asStr(m))) {
                        fail("group-member-missing");
                    }
                }
                String def = asStr(ob.get("default"));
                if (!def.isEmpty()) {
                    boolean in = false;
                    for (Object m : members) {
                        if (def.equals(asStr(m))) in = true;
                    }
                    if (!in) fail("group-default-outside");
                }
            }
            String detour = asStr(ob.get("detour"));
            if (!detour.isEmpty() && !byTag.containsKey(detour)) {
                fail("detour-missing");
            }
        }
        Map<String, Object> route = asMap(root.get("route"));
        if (route == null) fail("no-route");
        String fin = asStr(route.get("final"));
        if (fin.isEmpty() || !byTag.containsKey(fin)) {
            fail("final-missing");
        }
        String finType = asStr(byTag.get(fin).get("type"));
        if (mode == 2 && !"direct".equals(fin)) fail("direct-final");
        if (mode != 2 && ("direct".equals(finType)
                || "block".equals(finType))) {
            fail("proxy-final-is-direct");
        }
        java.util.Set<String> ruleSets = new java.util.HashSet<>();
        List<Object> sets = asList(route.get("rule_set"));
        if (sets != null) {
            for (Object s : sets) {
                Map<String, Object> rs = asMap(s);
                if (rs != null) ruleSets.add(asStr(rs.get("tag")));
            }
        }
        List<Object> rules = asList(route.get("rules"));
        if (rules == null) rules = new ArrayList<>();
        for (Object r : rules) validateRule(r, byTag, ruleSets);
        // DNS 引用完整性
        Map<String, String> dnsTypes = new LinkedHashMap<>();
        Map<String, Object> dns = asMap(root.get("dns"));
        if (dns != null) {
            List<Object> servers = asList(dns.get("servers"));
            if (servers != null) {
                for (Object s : servers) {
                    Map<String, Object> sv = asMap(s);
                    if (sv == null) continue;
                    String tag = asStr(sv.get("tag"));
                    if (!tag.isEmpty()
                            && dnsTypes.put(tag,
                                    asStr(sv.get("type"))) != null) {
                        fail("duplicate-dns-tag");
                    }
                    String detour = asStr(sv.get("detour"));
                    if (!detour.isEmpty()
                            && !byTag.containsKey(detour)) {
                        fail("dns-detour-missing");
                    }
                }
            }
            String dnsFinal = asStr(dns.get("final"));
            if (!dnsFinal.isEmpty()
                    && !dnsTypes.containsKey(dnsFinal)) {
                fail("dns-final-missing");
            }
            if (mode == 2 && !dnsFinal.isEmpty()
                    && !"local".equals(dnsTypes.get(dnsFinal))) {
                fail("direct-dns-not-local");
            }
            List<Object> dnsRules = asList(dns.get("rules"));
            if (dnsRules != null) {
                for (Object r : dnsRules) {
                    Map<String, Object> dr = asMap(r);
                    if (dr == null) continue;
                    String server = asStr(dr.get("server"));
                    if (!server.isEmpty()
                            && !dnsTypes.containsKey(server)) {
                        fail("dns-rule-server-missing");
                    }
                    checkRuleSetRefs(dr, ruleSets);
                }
            }
        }
        if (mode == 0 && expectBaseline) {
            int siteAt = -1, geoAt = -1;
            boolean priv = false, sniff = false;
            for (int i = 0; i < rules.size(); i++) {
                Map<String, Object> r = asMap(rules.get(i));
                if (r == null) continue;
                if ("sniff".equals(asStr(r.get("action")))) sniff = true;
                if (Boolean.TRUE.equals(r.get("ip_is_private"))
                        && "direct".equals(asStr(r.get("outbound")))) {
                    priv = true;
                }
                if (ruleSetIs(r, "geosite-cn")
                        && "direct".equals(asStr(r.get("outbound")))) {
                    siteAt = i;
                }
                if (isGeoIpPureIpRule(r)) geoAt = i;
            }
            if (!sniff) fail("baseline-no-sniff");
            if (!priv) fail("baseline-no-private-direct");
            if (siteAt < 0) fail("baseline-no-geosite-cn");
            if (geoAt < 0) fail("baseline-geoip-not-pure-ip");
            if (siteAt > geoAt) fail("baseline-domain-after-geoip");
            // 基线必须排广告拒绝之前（v1.04 国内站被抢类）
            for (int i = 0; i < siteAt; i++) {
                Map<String, Object> r = asMap(rules.get(i));
                if (r != null && ruleSetIs(r, "category-ads-all")) {
                    fail("baseline-after-ads");
                }
            }
            if (dns == null) fail("baseline-no-dns");
            boolean fake = dnsTypes.containsValue("fakeip");
            if (!fake) fail("baseline-no-fakeip");
            boolean cnLocal = false;
            List<Object> dnsRules = asList(dns.get("rules"));
            if (dnsRules != null) {
                for (Object r : dnsRules) {
                    Map<String, Object> dr = asMap(r);
                    String srvType = dr == null ? ""
                            : dnsTypes.get(asStr(dr.get("server")));
                    if (dr != null && ruleSetIs(dr, "geosite-cn")
                            && ("local".equals(srvType)
                                    || "https".equals(srvType))) {
                        cnLocal = true;
                    }
                }
            }
            if (!cnLocal) fail("baseline-cn-dns-not-local");
        }
    }

    private static boolean ruleSetIs(Map<String, Object> r, String tag) {
        Object v = r.get("rule_set");
        if (tag.equals(asStr(v))) return true;
        List<Object> list = asList(v);
        if (list != null) {
            for (Object e : list) if (tag.equals(asStr(e))) return true;
        }
        return false;
    }

    /** GeoIP 兜底必须是 logical and(geoip-cn, 无域名)。 */
    private static boolean isGeoIpPureIpRule(Map<String, Object> r) {
        if (!"logical".equals(asStr(r.get("type")))) return false;
        if (!"direct".equals(asStr(r.get("outbound")))) return false;
        List<Object> subs = asList(r.get("rules"));
        if (subs == null) return false;
        boolean geo = false, noDomain = false;
        for (Object s : subs) {
            Map<String, Object> sub = asMap(s);
            if (sub == null) continue;
            if (ruleSetIs(sub, "geoip-cn")) geo = true;
            if (Boolean.TRUE.equals(sub.get("invert"))
                    && !asStr(sub.get("domain_regex")).isEmpty()) {
                noDomain = true;
            }
        }
        return geo && noDomain;
    }

    private static void checkRuleSetRefs(Map<String, Object> r,
            java.util.Set<String> ruleSets) throws CompileException {
        Object v = r.get("rule_set");
        if (v instanceof String && !((String) v).isEmpty()
                && !ruleSets.contains(v)) {
            fail("rule-set-undefined");
        }
        List<Object> list = asList(v);
        if (list != null) {
            for (Object e : list) {
                if (!ruleSets.contains(asStr(e))) {
                    fail("rule-set-undefined");
                }
            }
        }
    }

    private static void validateRule(Object r,
            Map<String, Map<String, Object>> byTag,
            java.util.Set<String> ruleSets) throws CompileException {
        Map<String, Object> rule = asMap(r);
        if (rule == null) fail("rule-not-object");
        String outbound = asStr(rule.get("outbound"));
        if (!outbound.isEmpty() && !byTag.containsKey(outbound)) {
            fail("rule-outbound-missing");
        }
        checkRuleSetRefs(rule, ruleSets);
        List<Object> subs = asList(rule.get("rules"));
        if (subs != null) {
            for (Object s : subs) validateRule(s, byTag, ruleSets);
        }
    }

    /**
     * mihomo/Concord YAML Dry-Run：模式行、段完整、MATCH 兜底、
     * 智能基线（域名先于 GeoIP no-resolve、私网 CIDR、DNS 分工、
     * sniffer 纯 IP）。entry 必须在分组或节点中出现。
     */
    static void validateYaml(String yaml, int mode, String entry)
            throws CompileException {
        if (yaml == null || yaml.isEmpty()) fail("yaml-empty");
        String wantMode = mode == 1 ? "mode: global"
                : mode == 2 ? "mode: direct" : "mode: rule";
        if (!yaml.contains("\n" + wantMode + "\n")
                && !yaml.startsWith(wantMode)) {
            fail("yaml-mode");
        }
        for (String section : new String[]{
                "proxies:\n", "proxy-groups:\n", "rules:\n",
                "dns:\n", "sniffer:\n"}) {
            if (!yaml.contains(section)) fail("yaml-section");
        }
        if (entry == null || entry.isEmpty()
                || !yaml.contains("'" + entry.replace("'", "''") + "'")) {
            fail("yaml-entry-missing");
        }
        String[] lines = yaml.split("\n");
        // geosite: 前缀套逗号后每一项，+.cn 之类域名通配
        // 混进同一键会被当 geosite 列表名，内核启动即
        // 失败回退（v1.08 真机）。生成与回滚快照都拦。
        for (String line : lines) {
            if (line.contains("geosite:")
                    && line.contains("+.")) {
                fail("yaml-geosite-wildcard-mixed");
            }
        }
        String lastRule = "";
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("- '") || t.startsWith("- \"")) {
                lastRule = t;
            }
        }
        String wantMatch = mode == 2 ? "MATCH,DIRECT"
                : "MATCH," + entry;
        if (!lastRule.contains(wantMatch)) fail("yaml-match-final");
        if (mode == 0) {
            int siteAt = yaml.indexOf("GEOSITE,cn,DIRECT");
            int geoAt = yaml.indexOf("GEOIP,cn,DIRECT,no-resolve");
            if (siteAt < 0) fail("yaml-no-geosite-cn");
            if (geoAt < 0) fail("yaml-geoip-not-no-resolve");
            if (siteAt > geoAt) fail("yaml-domain-after-geoip");
            if (!yaml.contains("DOMAIN-SUFFIX,cn,DIRECT")) {
                fail("yaml-no-cn-tld");
            }
            int adsAt = yaml.indexOf(
                    "GEOSITE,category-ads-all,REJECT");
            if (adsAt >= 0 && adsAt < siteAt) {
                fail("yaml-baseline-after-ads");
            }
            if (yaml.contains("GEOIP,cn,DIRECT'")) {
                fail("yaml-geoip-unconditional");
            }
            for (String cidr : new String[]{
                    "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
                    "IP-CIDR,172.16.0.0/12,DIRECT,no-resolve",
                    "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
                    "IP-CIDR6,fc00::/7,DIRECT,no-resolve"}) {
                if (!yaml.contains(cidr)) fail("yaml-private-cidr");
            }
            if (!yaml.contains("nameserver-policy:")
                    || !yaml.contains("'geosite:cn,private':")
                    || !yaml.contains("'+.cn':")) {
                fail("yaml-dns-policy");
            }
            if (!yaml.contains("parse-pure-ip: true")) {
                fail("yaml-sniffer-pure-ip");
            }
            if (!yaml.contains("direct-nameserver:")
                    || !yaml.contains("proxy-server-nameserver:")) {
                fail("yaml-dns-split");
            }
        }
        if (mode == 1 && yaml.contains("GEOSITE,cn,DIRECT")) {
            fail("yaml-global-has-cn-direct");
        }
    }

    // ---- 原子落盘 ----
    /**
     * tmp 写满 + fsync + 原子 rename；中途失败删 tmp，
     * 目标文件原样保留（写中断不损坏上一快照）。
     */
    static void writeAtomic(File target, String text)
            throws Exception {
        writeAtomic(target, text, null);
    }

    static void writeAtomic(File target, String text, Runnable midHook)
            throws Exception {
        File dir = target.getParentFile();
        if (dir != null) dir.mkdirs();
        File tmp = new File(dir, target.getName() + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                int half = bytes.length / 2;
                out.write(bytes, 0, half);
                if (midHook != null) midHook.run();
                out.write(bytes, half, bytes.length - half);
                out.flush();
                out.getFD().sync();
            }
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception atomicUnsupported) {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
    }

    static String readFile(File f) {
        try {
            if (!f.isFile()) return null;
            return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** 快照文件：kernel-configId-mode.snapshot（内容含节点秘密，
     *  只落应用私有目录，与原配置同级保护）。 */
    static File snapshotFile(File dir, String kernel,
                             String configId, int mode) {
        String safe = (kernel + "-" + configId + "-m" + mode)
                .replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(dir, safe + ".snapshot");
    }
}
