package com.jamie.proxy;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 自定义路由（v0.42）：用户规则卡片模型，智能模式下排在
 * 内置模板之前。字段化繁为简：名称/域名后缀/IP 段/应用/
 * 端口/网络/动作（代理/直连/屏蔽），另可挂规则集链接或
 * 本地规则集文件。存储 custom_routes_v2（旧 custom_rules
 * 是已删功能的残留，不复用）。空列表不改变现有行为。
 */
final class CustomRoutes {
    private CustomRoutes() {}

    static JSONArray load(Context c) {
        try {
            return new JSONArray(Prefs.customRoutes(c));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static void save(Context c, JSONArray rules) {
        Prefs.setCustomRoutes(c, rules.toString());
    }

    private static List<String> strList(JSONObject o, String key) {
        List<String> out = new ArrayList<>();
        JSONArray a = o.optJSONArray(key);
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                String v = a.optString(i).trim();
                if (!v.isEmpty() && !out.contains(v)) out.add(v);
            }
        }
        return out;
    }

    private static JSONArray toArr(List<String> list) {
        JSONArray a = new JSONArray();
        for (String v : list) a.put(v);
        return a;
    }

    /** 归一化一条规则；非法抛 IllegalArgumentException（人话）。 */
    static JSONObject normalize(JSONObject in) throws Exception {
        JSONObject r = new JSONObject();
        String id = in.optString("id").trim();
        r.put("id", id.isEmpty() ? UUID.randomUUID().toString() : id);
        String name = in.optString("name").trim();
        if (name.isEmpty()) throw new IllegalArgumentException("名称不能为空");
        if (name.length() > 40) throw new IllegalArgumentException("名称太长");
        r.put("name", name);
        r.put("enabled", in.optBoolean("enabled", true));
        String action = in.optString("action", "proxy").trim();
        if (!action.equals("proxy") && !action.equals("direct")
                && !action.equals("block")) {
            throw new IllegalArgumentException("动作不对");
        }
        r.put("action", action);
        String network = in.optString("network", "all").trim().toLowerCase();
        if (!network.equals("all") && !network.equals("tcp")
                && !network.equals("udp")) {
            throw new IllegalArgumentException("网络不对");
        }
        r.put("network", network);

        List<String> domains = new ArrayList<>();
        for (String d : strList(in, "domains")) {
            String v = d.toLowerCase()
                    .replaceFirst("^https?://", "")
                    .replaceFirst("^\\*\\.", "")
                    .replaceFirst("^\\.", "")
                    .split("/")[0].split(":")[0];
            if (!v.matches("[a-z0-9\\u4e00-\\u9fa5-]+(\\.[a-z0-9\\u4e00-\\u9fa5-]+)+")) {
                throw new IllegalArgumentException("域名不对：" + d);
            }
            if (!domains.contains(v)) domains.add(v);
        }
        r.put("domains", toArr(domains));

        List<String> cidrs = new ArrayList<>();
        for (String s : strList(in, "cidrs")) {
            if (!validCidr(s)) {
                throw new IllegalArgumentException("IP 段不对：" + s);
            }
            cidrs.add(s);
        }
        r.put("cidrs", toArr(cidrs));

        List<String> apps = new ArrayList<>();
        for (String p : strList(in, "apps")) {
            if (!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) {
                throw new IllegalArgumentException("应用包名不对：" + p);
            }
            apps.add(p);
        }
        r.put("apps", toArr(apps));

        List<String> ports = new ArrayList<>();
        for (String p : strList(in, "ports")) {
            String v = p.replace(" ", "").replace("~", "-");
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^(\\d{1,5})(-(\\d{1,5}))?$").matcher(v);
            if (!m.matches()) {
                throw new IllegalArgumentException("端口不对：" + p);
            }
            int a = Integer.parseInt(m.group(1));
            int b = m.group(3) == null ? a : Integer.parseInt(m.group(3));
            if (a < 1 || b > 65535 || a > b) {
                throw new IllegalArgumentException("端口不对：" + p);
            }
            ports.add(a == b ? String.valueOf(a) : a + "-" + b);
        }
        r.put("ports", toArr(ports));

        String url = in.optString("ruleSetUrl").trim();
        if (!url.isEmpty()) {
            String low = url.toLowerCase().split("\\?")[0];
            if (!(low.startsWith("http://") || low.startsWith("https://"))
                    || !(low.endsWith(".srs") || low.endsWith(".json"))) {
                throw new IllegalArgumentException(
                        "规则集链接要是 .srs 或 .json");
            }
        }
        r.put("ruleSetUrl", url);
        r.put("ruleSetFile", in.optString("ruleSetFile").trim());
        r.put("ruleSetName", in.optString("ruleSetName").trim());

        if (domains.isEmpty() && cidrs.isEmpty() && apps.isEmpty()
                && ports.isEmpty() && url.isEmpty()
                && r.optString("ruleSetFile").isEmpty()) {
            throw new IllegalArgumentException(
                    "至少填一项：域名、IP 段、应用、端口或规则集");
        }
        return r;
    }

    static boolean validCidr(String s) {
        try {
            String[] parts = s.trim().split("/");
            if (parts.length > 2) return false;
            String ip = parts[0];
            boolean v6 = ip.contains(":");
            int max = v6 ? 128 : 32;
            if (parts.length == 2) {
                int p = Integer.parseInt(parts[1]);
                if (p < 0 || p > max) return false;
            }
            if (!v6) {
                String[] oct = ip.split("\\.");
                if (oct.length != 4) return false;
                for (String o : oct) {
                    int v = Integer.parseInt(o);
                    if (v < 0 || v > 255) return false;
                }
            }
            java.net.InetAddress addr = java.net.InetAddress
                    .getByName(ip);
            // getByName 对域名也会解析：只接受字面 IP
            return addr.getHostAddress() != null
                    && (v6 || ip.matches("\\d+\\.\\d+\\.\\d+\\.\\d+"));
        } catch (Exception e) {
            return false;
        }
    }

    /** 保存一条（新增或按 id 更新），返回全部规则。 */
    static JSONArray upsert(Context c, JSONObject in) throws Exception {
        JSONObject rule = normalize(in);
        JSONArray all = load(c);
        boolean replaced = false;
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && rule.optString("id")
                    .equals(o.optString("id"))) {
                all.put(i, rule);
                replaced = true;
            }
        }
        if (!replaced) all.put(rule);
        save(c, all);
        return all;
    }

    static JSONArray delete(Context c, List<String> ids) {
        JSONArray all = load(c);
        JSONArray keep = new JSONArray();
        Set<String> drop = new HashSet<>(ids);
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o == null || !drop.contains(o.optString("id"))) {
                keep.put(all.opt(i));
            }
        }
        save(c, keep);
        return keep;
    }

    static JSONArray setEnabled(Context c, String id, boolean on) {
        JSONArray all = load(c);
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) {
                try { o.put("enabled", on); } catch (Exception ignored) {}
            }
        }
        save(c, all);
        return all;
    }

    static JSONArray setAction(Context c, String id, String action)
            throws Exception {
        JSONArray all = load(c);
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) {
                o.put("action", action);
                all.put(i, normalize(o));
            }
        }
        save(c, all);
        return all;
    }

    // ---- 导入 / 导出 ----

    /** 导出 JSON：本地规则集文件内嵌 base64，导入可完整还原。 */
    static String exportJson(Context c) throws Exception {
        JSONArray all = load(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = new JSONObject(all.optJSONObject(i).toString());
            String file = o.optString("ruleSetFile");
            if (!file.isEmpty()) {
                File f = new File(file);
                if (f.isFile() && f.length() <= 16L * 1024 * 1024) {
                    byte[] data = readAll(f);
                    o.put("ruleSetData", Base64.encodeToString(
                            data, Base64.NO_WRAP));
                }
                o.remove("ruleSetFile");
            }
            out.put(o);
        }
        JSONObject root = new JSONObject();
        root.put("app", "Prowl");
        root.put("kind", "custom-routes");
        root.put("version", 1);
        root.put("rules", out);
        return root.toString(2);
    }

    /**
     * 导入规则 JSON（导出格式/裸数组/单条）。同名冲突自动改名
     * 「名称 (2)」，新 id，不覆盖已有。返回导入条数。
     */
    static int importJson(Context c, String text) throws Exception {
        Object parsed = new org.json.JSONTokener(text).nextValue();
        JSONArray incoming;
        if (parsed instanceof JSONArray) {
            incoming = (JSONArray) parsed;
        } else if (parsed instanceof JSONObject) {
            JSONObject o = (JSONObject) parsed;
            if (o.optJSONArray("rules") != null
                    && ("custom-routes".equals(o.optString("kind"))
                        || o.has("app"))) {
                incoming = o.optJSONArray("rules");
            } else if (o.has("name") || o.has("domains")
                    || o.has("action")) {
                incoming = new JSONArray().put(o);
            } else {
                throw new IllegalArgumentException("不是自定义规则文件");
            }
        } else {
            throw new IllegalArgumentException("不是自定义规则文件");
        }
        JSONArray all = load(c);
        Set<String> names = new HashSet<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null) names.add(o.optString("name"));
        }
        int count = 0;
        for (int i = 0; i < incoming.length(); i++) {
            JSONObject src = incoming.optJSONObject(i);
            if (src == null) continue;
            JSONObject copy = new JSONObject(src.toString());
            copy.remove("id");
            String data = copy.optString("ruleSetData");
            copy.remove("ruleSetData");
            if (!data.isEmpty()) {
                byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                String fmt = copy.optString("ruleSetName")
                        .toLowerCase().endsWith(".json")
                        ? "source" : "binary";
                if (!RuleSets.validBytes(bytes, bytes.length, fmt,
                        bytes.length)) {
                    throw new IllegalArgumentException(
                            "规则集数据不对：" + copy.optString("name"));
                }
                copy.put("ruleSetFile", saveLocalSet(c, bytes, fmt)
                        .getAbsolutePath());
            }
            JSONObject rule = normalize(copy);
            String base = rule.optString("name");
            String name = base;
            int n = 2;
            while (names.contains(name)) name = base + " (" + n++ + ")";
            rule.put("name", name);
            names.add(name);
            all.put(rule);
            count++;
        }
        if (count == 0) throw new IllegalArgumentException("没有可导入的规则");
        save(c, all);
        return count;
    }

    static File localDir(Context c) {
        File d = new File(c.getFilesDir(), "custom-rulesets");
        d.mkdirs();
        return d;
    }

    static File saveLocalSet(Context c, byte[] data, String format)
            throws Exception {
        String ext = "source".equals(format) ? ".json" : ".srs";
        File f = new File(localDir(c),
                RuleSets.sha256(Base64.encodeToString(data,
                        Base64.NO_WRAP)) + ext);
        if (!f.isFile() || f.length() != data.length) {
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(data);
                out.flush();
                out.getFD().sync();
            }
        }
        return f;
    }

    /** 从文件导入规则集（.srs 或 source .json），建一条规则。 */
    static int importRuleSetFile(Context c, String fileName, byte[] data)
            throws Exception {
        String low = fileName.toLowerCase();
        String fmt = low.endsWith(".json") ? "source" : "binary";
        if (!RuleSets.validBytes(data, data.length, fmt, data.length)) {
            throw new IllegalArgumentException("规则集文件不对");
        }
        File f = saveLocalSet(c, data, fmt);
        String name = fileName.replaceAll("\\.(srs|json)$", "");
        if (name.isEmpty()) name = "规则集";
        JSONObject rule = new JSONObject();
        rule.put("name", name);
        rule.put("action", "proxy");
        rule.put("ruleSetFile", f.getAbsolutePath());
        rule.put("ruleSetName", fileName);
        // 同名改名，不覆盖
        JSONArray all = load(c);
        Set<String> names = new HashSet<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null) names.add(o.optString("name"));
        }
        String base = name;
        int n = 2;
        while (names.contains(name)) name = base + " (" + n++ + ")";
        rule.put("name", name);
        all.put(normalize(rule));
        save(c, all);
        return 1;
    }

    /**
     * 从链接导入规则集：壳下载校验，成功才建规则启用；
     * 失败抛错不建（不启用假规则）。阻塞调用，放后台线程。
     */
    static int importRuleSetUrl(Context c, String url, String name,
                                String action) throws Exception {
        JSONObject probe = new JSONObject();
        probe.put("name", name == null || name.trim().isEmpty()
                ? "规则集" : name.trim());
        probe.put("action", action == null ? "proxy" : action);
        probe.put("ruleSetUrl", url == null ? "" : url.trim());
        JSONObject rule = normalize(probe);
        RuleSets.RemoteSet s = new RuleSets.RemoteSet();
        s.tag = "custom-" + rule.optString("id").substring(0, 8);
        s.url = Store.rewriteJsdelivrUrl(rule.optString("ruleSetUrl"));
        s.format = s.url.toLowerCase().split("\\?")[0].endsWith(".json")
                ? "source" : "binary";
        s.intervalMs = 24L * 3600 * 1000;
        boolean ok = RuleSets.downloadOne(
                RuleSets.dir(c), s, 10000, 30000);
        if (!ok && !RuleSets.valid(
                RuleSets.fileFor(RuleSets.dir(c), s), s.format)) {
            String reason = RuleSets.lastFailure.getOrDefault(
                    s.url, "下载失败");
            throw new IllegalArgumentException(
                    "规则集下载失败（" + reason + "），未启用");
        }
        JSONArray all = load(c);
        Set<String> names = new HashSet<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null) names.add(o.optString("name"));
        }
        String base = rule.optString("name");
        String nm = base;
        int n = 2;
        while (names.contains(nm)) nm = base + " (" + n++ + ")";
        rule.put("name", nm);
        all.put(rule);
        save(c, all);
        return 1;
    }

    // ---- 运行时注入 ----

    /**
     * 智能模式注入：用户规则排在内置模板之前（sniff/hijack
     * 固定规则之后）。代理动作走入口组，直连走 direct，
     * 屏蔽走 reject。规则集链接走壳下载本地化链路；
     * 本地规则集文件直接 local。skip 时（降级）不注入。
     */
    static int inject(Context c, JSONObject root, JSONObject route,
                      String content) throws Exception {
        JSONArray all = load(c);
        List<JSONObject> enabled = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && o.optBoolean("enabled", true)) {
                try { enabled.add(normalize(o)); }
                catch (Exception ignored) { }
            }
        }
        if (enabled.isEmpty()) return 0;
        String entry = Store.entryTag(content);
        if (entry == null || entry.isEmpty()) {
            entry = route.optString("final");
        }
        JSONArray sets = route.optJSONArray("rule_set");
        if (sets == null) {
            sets = new JSONArray();
            route.put("rule_set", sets);
        }
        JSONArray newRules = new JSONArray();
        for (JSONObject r : enabled) {
            JSONObject rule = new JSONObject();
            List<String> domains = strList(r, "domains");
            if (!domains.isEmpty()) {
                rule.put("domain_suffix", toArr(domains));
            }
            List<String> cidrs = strList(r, "cidrs");
            if (!cidrs.isEmpty()) rule.put("ip_cidr", toArr(cidrs));
            List<String> apps = strList(r, "apps");
            if (!apps.isEmpty()) rule.put("package_name", toArr(apps));
            List<Integer> ports = new ArrayList<>();
            List<String> ranges = new ArrayList<>();
            for (String p : strList(r, "ports")) {
                if (p.contains("-")) ranges.add(p.replace("-", ":"));
                else ports.add(Integer.parseInt(p));
            }
            if (!ports.isEmpty()) {
                JSONArray pa = new JSONArray();
                for (int p : ports) pa.put(p);
                rule.put("port", pa);
            }
            if (!ranges.isEmpty()) {
                rule.put("port_range", toArr(ranges));
            }
            String network = r.optString("network", "all");
            if (!"all".equals(network)) rule.put("network", network);
            String url = r.optString("ruleSetUrl");
            String file = r.optString("ruleSetFile");
            if (!url.isEmpty() || !file.isEmpty()) {
                String tag = "prowl-custom-"
                        + r.optString("id").substring(0,
                                Math.min(8, r.optString("id").length()));
                boolean exists = false;
                for (int i = 0; i < sets.length(); i++) {
                    JSONObject ex = sets.optJSONObject(i);
                    if (ex != null && tag.equals(ex.optString("tag"))) {
                        exists = true;
                    }
                }
                if (!exists) {
                    JSONObject rs = new JSONObject();
                    rs.put("tag", tag);
                    String fmt = (url + file).toLowerCase()
                            .split("\\?")[0].endsWith(".json")
                            ? "source" : "binary";
                    rs.put("format", fmt);
                    if (!url.isEmpty()) {
                        rs.put("type", "remote");
                        rs.put("url", url);
                        rs.put("update_interval", "1d");
                    } else {
                        rs.put("type", "local");
                        rs.put("path", file);
                    }
                    sets.put(rs);
                }
                rule.put("rule_set", tag);
            }
            rule.put("_prowl_custom", true);
            String action = r.optString("action", "proxy");
            if ("block".equals(action)) {
                rule.put("action", "reject");
            } else if ("direct".equals(action)) {
                Store.ensureDirectPublic(root);
                rule.put("outbound", "direct");
            } else {
                if (entry == null || entry.isEmpty()) continue;
                rule.put("outbound", entry);
            }
            newRules.put(rule);
        }
        if (newRules.length() == 0) return 0;
        JSONArray rules = route.optJSONArray("rules");
        if (rules == null) {
            rules = new JSONArray();
            route.put("rules", rules);
        }
        int insertAt = 0;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r0 = rules.optJSONObject(i);
            if (r0 != null && Store.isFixedRule(r0)) insertAt = i + 1;
        }
        JSONArray merged = new JSONArray();
        for (int i = 0; i < rules.length(); i++) {
            if (i == insertAt) {
                for (int j = 0; j < newRules.length(); j++) {
                    merged.put(newRules.opt(j));
                }
            }
            merged.put(rules.opt(i));
        }
        if (insertAt >= rules.length()) {
            for (int j = 0; j < newRules.length(); j++) {
                merged.put(newRules.opt(j));
            }
        }
        route.put("rules", merged);
        return newRules.length();
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
