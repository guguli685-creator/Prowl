package com.jamie.proxy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 配置存储与生成：多配置本地文件、模式/绕过/广告开关真改生成配置。
 * 原始配置永不被改写（节点默认选择除外，那是用户明确点选的结果）。
 */
final class Store {
    private Store() {}

    static final class ConfigMeta {
        String id;
        String name;
        long updated;
        // 订阅字段（非订阅为空/默认）
        boolean isSub;
        String url = "";
        boolean autoUpdate;
        int intervalMin = 1440;
        boolean trust;
        /** 订阅模式：false=托管生成（默认，只取节点规则我们
         *  生成）；true=原样模式（用订阅自带规则，旧链保留）。
         *  本地配置恒原样，此字段不生效。 */
        boolean rawMode;
        long lastUpdate;
        long size;
        String subInfo = "";
    }

    static File configDir(Context c) {
        File d = new File(c.getFilesDir(), "configs");
        d.mkdirs();
        return d;
    }

    private static File indexFile(Context c) {
        return new File(configDir(c), "index.json");
    }

    private static File indexBackupFile(Context c) {
        return new File(configDir(c), "index.json.bak");
    }

    private static String readTextFile(File f) {
        try {
            if (!f.exists() || f.length() == 0) return null;
            byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONArray parseIndex(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            return null;
        }
    }

    private static int liveEntryCount(Context c, JSONArray arr) {
        if (arr == null) return 0;
        int n = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && new File(configDir(c),
                    o.optString("id") + ".json").exists()) n++;
        }
        return n;
    }

    /** 配置索引三处备份：index.json / index.json.bak /
     *  SharedPreferences。主索引空/坏但备份有活配置时自动
     *  恢复并回写；全丢时从配置正文重建。绝不用空覆盖。 */
    private static synchronized JSONArray index(Context c) {
        JSONArray primary = parseIndex(readTextFile(indexFile(c)));
        JSONArray backup = parseIndex(
                readTextFile(indexBackupFile(c)));
        JSONArray prefs = parseIndex(
                Prefs.sp(c).getString("configIndex", null));
        JSONArray[] sources = {primary, backup, prefs};
        for (JSONArray arr : sources) {
            if (liveEntryCount(c, arr) > 0) {
                if (arr != primary) {
                    Box.appendLog("config index recovered entries="
                            + liveEntryCount(c, arr));
                    CoreLog.log(c, "-", "config-recover", "index",
                            -1, "entries=" + liveEntryCount(c, arr));
                    saveIndexInternal(c, arr, false);
                }
                return mergeDuplicatesOnce(c, arr);
            }
        }
        // 有合法空索引（用户删光）不重建，避免删掉的复活。
        if (primary != null || backup != null || prefs != null) {
            return primary != null ? primary
                    : backup != null ? backup : prefs;
        }
        JSONArray rebuilt = rebuildIndexFromFiles(c);
        if (rebuilt.length() > 0) {
            Box.appendLog("config index rebuilt from files entries="
                    + rebuilt.length());
            CoreLog.log(c, "-", "config-recover", "rebuild",
                    -1, "entries=" + rebuilt.length());
            saveIndexInternal(c, rebuilt, false);
        }
        return rebuilt;
    }


    private static boolean duplicateMergeDone;

    /** 同名不同配置自动编号：xxx、xxx（1）、xxx（2）。 */
    static String uniqueConfigName(String name,
            java.util.Collection<String> taken) {
        String base = name == null || name.trim().isEmpty()
                ? "subscription" : name.trim();
        if (!taken.contains(base)) return base;
        for (int i = 1; ; i++) {
            String cand = base + "（" + i + "）";
            if (!taken.contains(cand)) return cand;
        }
    }

    /**
     * 已有重复安全合并（启动一次）：只合并同 ID 的真重复
     * （改名两个一起变、勾选串联的根因类），优先保留
     * 当前选中；同订阅链接/同内容但 ID 不同是用户有意
     * 导入的副本（好友分享），保留并自动编号（1）（2）。
     * 先落索引再删多余正文，不丢配置。
     */
    private static synchronized JSONArray mergeDuplicatesOnce(
            Context c, JSONArray arr) {
        if (duplicateMergeDone || arr == null) return arr;
        duplicateMergeDone = true;
        try {
            String selectedId = Prefs.selectedConfig(c);
            java.util.Map<String, JSONObject> keepByKey =
                    new java.util.LinkedHashMap<>();
            java.util.List<JSONObject> entries = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) entries.add(o);
            }
            java.util.Map<JSONObject, String> keyOf =
                    new java.util.IdentityHashMap<>();
            for (JSONObject o : entries) {
                String id = o.optString("id");
                // 只合并同 ID 真重复；同链接/同内容不同 ID
                // 是有意副本，保留并在下面自动编号。
                String idKey = "id:" + id;
                JSONObject keeper = keepByKey.get(idKey);
                if (keeper == null) {
                    keepByKey.put(idKey, o);
                    keyOf.put(o, idKey);
                } else {
                    keyOf.put(o, "drop:" + System.nanoTime());
                }
            }
            JSONArray out = new JSONArray();
            java.util.Set<String> names = new HashSet<>();
            java.util.List<String> dropIds = new ArrayList<>();
            String keptSelected = "";
            for (JSONObject o : entries) {
                String key = keyOf.get(o);
                if (key == null || key.startsWith("drop:")) {
                    if (!o.optString("id").equals(selectedId)) {
                        dropIds.add(o.optString("id"));
                    }
                    continue;
                }
                String nm = uniqueConfigName(
                        o.optString("name"), names);
                o.put("name", nm);
                names.add(nm);
                out.put(o);
                if (o.optString("id").equals(selectedId)) {
                    keptSelected = selectedId;
                }
            }
            boolean changed = out.length() != arr.length()
                    || !out.toString().equals(arr.toString());
            if (changed) {
                if (!saveIndexInternal(c, out, true)) return arr;
                java.util.Set<String> keptIds = new HashSet<>();
                for (int i = 0; i < out.length(); i++) {
                    keptIds.add(out.optJSONObject(i)
                            .optString("id"));
                }
                for (String drop : dropIds) {
                    if (keptIds.contains(drop)) continue;
                    new File(configDir(c), drop + ".json").delete();
                    new File(configDir(c),
                            drop + ".json.bak").delete();
                }
                if (keptSelected.isEmpty() && out.length() > 0) {
                    Prefs.setSelectedConfig(c, out.optJSONObject(0)
                            .optString("id"));
                }
                CoreLog.log(c, "-", "config-dedupe", "merged",
                        -1, "kept=" + out.length());
            }
            return out;
        } catch (Exception e) {
            return arr;
        }
    }

    private static JSONArray rebuildIndexFromFiles(Context c) {
        JSONArray arr = new JSONArray();
        File[] files = configDir(c).listFiles((dir, name) ->
                name.endsWith(".json") && !"index.json".equals(name));
        if (files == null) return arr;
        java.util.Arrays.sort(files,
                java.util.Comparator.comparingLong(File::lastModified));
        for (File f : files) {
            String raw = readTextFile(f);
            if (raw == null) continue;
            try {
                new JSONObject(raw);
            } catch (Exception e) {
                continue;
            }
            String id = f.getName().replaceFirst("\\.json$", "");
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", id);
                o.put("updated", f.lastModified());
                o.put("size", f.length());
            } catch (Exception ignored) { }
            arr.put(o);
        }
        return arr;
    }

    private static boolean saveIndex(Context c, JSONArray arr) {
        return saveIndexInternal(c, arr, false);
    }

    private static synchronized boolean saveIndexInternal(
            Context c, JSONArray arr, boolean allowEmpty) {
        if (arr == null) return false;
        if (!allowEmpty && arr.length() == 0) {
            // 空状态不许覆盖已有配置索引（掉配置根治）。
            JSONArray backup = parseIndex(
                    readTextFile(indexBackupFile(c)));
            JSONArray prefs = parseIndex(
                    Prefs.sp(c).getString("configIndex", null));
            if (liveEntryCount(c, backup) > 0
                    || liveEntryCount(c, prefs) > 0) {
                Box.appendLog("config index empty overwrite blocked");
                CoreLog.log(c, "-", "config-recover",
                        "empty-overwrite-blocked", -1, "");
                return false;
            }
        }
        String raw = arr.toString();
        boolean ok = false;
        try {
            writeFileSync(indexFile(c), raw);
            writeFileSync(indexBackupFile(c), raw);
            ok = true;
        } catch (Exception e) {
            Box.appendLog("config index file save failed: " + e);
        }
        boolean prefsOk = Prefs.sp(c).edit()
                .putString("configIndex", raw).commit();
        return ok || prefsOk;
    }

    /** 配置原子落盘：同目录 tmp 写满 fsync 后 rename，
     *  中途被杀旧配置完好，不截断覆盖。 */
    private static void writeFileSync(File f, String content)
            throws Exception {
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        File tmp = new File(dir, f.getName() + ".tmp-"
                + System.nanoTime());
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            }
            try {
                java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception atomicFail) {
                java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    static List<ConfigMeta> list(Context c) {
        List<ConfigMeta> out = new ArrayList<>();
        JSONArray arr = index(c);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            ConfigMeta m = new ConfigMeta();
            m.id = o.optString("id");
            m.name = o.optString("name");
            m.updated = o.optLong("updated");
            m.isSub = o.optBoolean("isSub");
            m.url = o.optString("url");
            m.autoUpdate = o.optBoolean("autoUpdate");
            m.intervalMin = o.optInt("intervalMin", 1440);
            m.trust = o.optBoolean("trust");
            m.rawMode = o.optBoolean("rawMode");
            m.lastUpdate = o.optLong("lastUpdate");
            m.size = o.optLong("size");
            m.subInfo = o.optString("subInfo");
            if (new File(configDir(c), m.id + ".json").exists()) out.add(m);
        }
        return out;
    }

    static ConfigMeta selected(Context c) {
        String id = Prefs.selectedConfig(c);
        for (ConfigMeta m : list(c)) if (m.id.equals(id)) return m;
        List<ConfigMeta> all = list(c);
        return all.isEmpty() ? null : all.get(0);
    }

    static String read(Context c, String id) {
        File f = new File(configDir(c), id + ".json");
        String raw = readTextFile(f);
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                new JSONObject(raw);
                return raw;
            } catch (Exception ignored) { }
        }
        File bak = new File(configDir(c), id + ".json.bak");
        String backup = readTextFile(bak);
        if (backup != null && !backup.trim().isEmpty()) {
            try {
                new JSONObject(backup);
                writeFileSync(f, backup);
                Box.appendLog("config content recovered from backup id="
                        + id);
                CoreLog.log(c, "-", "config-recover", "content",
                        -1, "id=" + id);
                return backup;
            } catch (Exception ignored) { }
        }
        return raw;
    }

    // ---- 快照缓存：每秒快照不重读文件、不重解析 JSON ----
    // 文件未变（mtime+长度）返回同一 String 实例，解析缓存按
    // 实例身份命中；配置一改写 mtime 变，自动失效，无脏读。
    private static final java.util.Map<String, Object[]> readCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    static String readCached(Context c, String id) {
        File f = new File(configDir(c), id + ".json");
        long mt = f.lastModified(), len = f.length();
        Object[] hit = readCache.get(id);
        if (hit != null && (Long) hit[0] == mt && (Long) hit[1] == len
                && hit[2] != null) {
            return (String) hit[2];
        }
        String content = read(c, id);
        // 缓存上限：配置再多也只留最近几份正文，防常驻膨胀
        if (readCache.size() >= 8) readCache.clear();
        readCache.put(id, new Object[]{mt, len, content});
        return content;
    }

    private static String parseCacheContent;
    private static List<Group> parseCacheGroups;
    private static String parseCacheFinal;
    private static boolean parseCacheBypass;
    private static boolean parseCacheAd;
    private static String rulesCacheKey;
    private static List<RuleRow> rulesCache;

    private static synchronized void ensureParseCache(String content) {
        if (content == parseCacheContent) return;
        parseCacheContent = content;
        parseCacheGroups = null;
        parseCacheFinal = null;
        parseCacheBypass = hasBypassRule(content);
        parseCacheAd = hasAdBlockRule(content);
        rulesCache = null;
        rulesCacheKey = null;
    }

    static synchronized List<Group> parseGroupsCached(String content) {
        ensureParseCache(content);
        if (parseCacheGroups == null) {
            parseCacheGroups = parseGroups(content);
        }
        return parseCacheGroups;
    }

    // 节点数按内容实例缓存（多配置轮流查不互相冲掉）
    private static final java.util.Map<String, Integer> nodeCountCache =
            new java.util.IdentityHashMap<>();

    static synchronized int nodeCountCached(String content) {
        Integer hit = nodeCountCache.get(content);
        if (hit != null) return hit;
        int n = nodeCount(content);
        if (nodeCountCache.size() > 16) nodeCountCache.clear();
        nodeCountCache.put(content, n);
        return n;
    }

    static synchronized String finalOutboundCached(String content) {
        ensureParseCache(content);
        if (parseCacheFinal == null) {
            parseCacheFinal = finalOutbound(content);
        }
        return parseCacheFinal;
    }

    static synchronized boolean hasBypassCached(String content) {
        ensureParseCache(content);
        return parseCacheBypass;
    }

    static synchronized boolean hasAdCached(String content) {
        ensureParseCache(content);
        return parseCacheAd;
    }

    static synchronized List<RuleRow> orderedRulesCached(
            Context c, String content) {
        ensureParseCache(content);
        // 规则顺序偏好变了也要失效：key 带上顺序串
        String key = String.join(",", ruleOrder(c,
                Prefs.selectedConfig(c)))
                + "|" + isManagedSelected(c)
                + "|" + Prefs.overrideServices(c);
        if (rulesCache == null || !key.equals(rulesCacheKey)) {
            rulesCache = orderedRules(c, content);
            rulesCacheKey = key;
        }
        return rulesCache;
    }

    static synchronized ConfigMeta add(Context c, String name, String content) {
        return addInternal(c, name, content, false, "");
    }

    /** 文件原子落盘 + 完整元数据一次提交索引；任一步失败
     *  清掉新文件并回 null，已有配置不受影响。 */
    private static synchronized ConfigMeta addInternal(
            Context c, String name, String content,
            boolean isSub, String url) {
        // 同订阅链接/同内容再次导入 = 有意副本（好友分享）：
        // 不弹窗、不合并，唯一 ID 新增，同名自动编号
        // xxx（1）、xxx（2），改名/多选各自独立。
        java.util.Set<String> takenNames = new HashSet<>();
        for (ConfigMeta old : list(c)) takenNames.add(old.name);
        name = uniqueConfigName(name, takenNames);
        String id = "c" + java.util.UUID.randomUUID()
                .toString().replace("-", "");
        File file = new File(configDir(c), id + ".json");
        try {
            writeFileSync(file, content);
            writeFileSync(new File(configDir(c), id + ".json.bak"),
                    content);
        } catch (Exception e) {
            return null;
        }
        ConfigMeta m = new ConfigMeta();
        m.id = id;
        m.name = name;
        m.updated = System.currentTimeMillis();
        m.isSub = isSub;
        m.url = url == null ? "" : url;
        m.autoUpdate = false;
        m.lastUpdate = isSub ? System.currentTimeMillis() : 0;
        m.size = content.getBytes(StandardCharsets.UTF_8).length;
        JSONArray arr = index(c);
        JSONObject o = new JSONObject();
        try {
            putMeta(o, m);
        } catch (Exception e) {
            file.delete();
            return null;
        }
        arr.put(o);
        if (!saveIndex(c, arr) || get(c, id) == null
                || read(c, id) == null) {
            file.delete();
            return null;
        }
        return m;
    }

    static synchronized void rename(Context c, String id, String name) {
        JSONArray arr = index(c);
        java.util.Set<String> taken = new HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !id.equals(o.optString("id"))) {
                taken.add(o.optString("name"));
            }
        }
        String unique = uniqueConfigName(name, taken);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) {
                try { o.put("name", unique); }
                catch (Exception ignored) { }
                break; // 改名只改一份
            }
        }
        saveIndex(c, arr);
    }

    static ConfigMeta get(Context c, String id) {
        for (ConfigMeta m : list(c)) if (m.id.equals(id)) return m;
        return null;
    }

    private static void putMeta(JSONObject o, ConfigMeta m) throws Exception {
        o.put("id", m.id);
        o.put("name", m.name);
        o.put("updated", m.updated);
        o.put("isSub", m.isSub);
        o.put("url", m.url);
        o.put("autoUpdate", m.autoUpdate);
        o.put("intervalMin", m.intervalMin);
        o.put("trust", m.trust);
        o.put("rawMode", m.rawMode);
        o.put("lastUpdate", m.lastUpdate);
        o.put("size", m.size);
        o.put("subInfo", m.subInfo);
    }

    static synchronized void saveMeta(Context c, ConfigMeta meta) {
        JSONArray arr = index(c);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && meta.id.equals(o.optString("id"))) {
                try { putMeta(o, meta); } catch (Exception ignored) { }
                break;
            }
        }
        saveIndex(c, arr);
    }

    /** 写配置内容并更新 updated/size（订阅更新/手动编辑共用）。 */
    static synchronized boolean writeContent(Context c, String id, String content) {
        try {
            File target = new File(configDir(c), id + ".json");
            String previous = readTextFile(target);
            if (previous != null && !previous.isEmpty()) {
                writeFileSync(new File(configDir(c), id + ".json.bak"),
                        previous);
            }
            writeFileSync(target, content);
            ConfigMeta m = get(c, id);
            if (m != null) {
                m.updated = System.currentTimeMillis();
                m.size = content.getBytes(StandardCharsets.UTF_8).length;
                saveMeta(c, m);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static synchronized ConfigMeta addSub(Context c, String name, String url,
                             String content) {
        return addInternal(c, name, content, true, url);
    }

    static synchronized void delete(Context c, List<String> ids) {
        JSONArray arr = index(c);
        JSONArray keep = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (!ids.contains(o.optString("id"))) keep.put(o);
        }
        // 先落索引再删正文：中途被杀不复活、不丢其余配置。
        if (!saveIndexInternal(c, keep, true)) return;
        for (String id : ids) {
            new File(configDir(c), id + ".json").delete();
            new File(configDir(c), id + ".json.bak").delete();
        }
        if (ids.contains(Prefs.selectedConfig(c))) {
            List<ConfigMeta> rest = list(c);
            Prefs.setSelectedConfig(c, rest.isEmpty() ? "" : rest.get(0).id);
        }
    }

    /** 点选节点（未连接时）写回分组 default，连接时由内核即时切换。 */
    static synchronized boolean setGroupDefault(Context c, String configId,
                                   String groupTag, String itemTag) {
        String content = read(c, configId);
        if (content == null) return false;
        try {
            JSONObject root = new JSONObject(content);
            JSONArray outs = root.optJSONArray("outbounds");
            if (outs == null) return false;
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o != null && groupTag.equals(o.optString("tag"))
                        && "selector".equals(o.optString("type"))) {
                    o.put("default", itemTag);
                    writeFileSync(new File(configDir(c), configId + ".json"),
                            root.toString(2));
                    return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    // ---- 配置解析（节点页/规则页只读展示） ----

    /** 信息假节点（剩余流量/到期/官网等）：不是真节点。 */
    static boolean isInfoTag(String tag) {
        if (tag == null) return false;
        String t = tag.toLowerCase();
        return t.contains("剩余流量") || t.contains("已用流量")
                || t.contains("总流量") || t.contains("流量：")
                || t.contains("流量:") || t.contains("到期")
                || t.contains("过期") || t.contains("订阅信息")
                || t.contains("官网") || t.contains("traffic")
                || t.contains("expire") || t.contains("remaining")
                // 良心云类：距离下次重置剩余/流量重置/套餐到期
                || t.contains("重置") || t.contains("套餐")
                || t.contains("剩余天数") || t.contains("有效期")
                || t.contains("下次") || t.contains("reset")
                || t.contains("距离") && t.contains("天");
    }


    // ---- 订阅信息（剩余流量/到期）：响应头优先，假节点文案兜底 ----

    /**
     * 从信息假节点文案提取订阅信息，输出与 subscription-userinfo
     * 同格式（upload/download/total/expire，另加 remain/resetDays）。
     * 只认明确数字，不编造；提取不到返回空串。假节点本身仍被
     * isInfoTag 剔除，不进节点列表。
     */
    static String extractSubInfo(String content) {
        if (content == null || content.isEmpty()) return "";
        long remain = -1, used = -1, total = -1, expire = 0;
        int resetDays = -1;
        java.util.regex.Matcher m;
        m = java.util.regex.Pattern.compile(
                "(?:剩余流量|剩余|remaining|remain)[^0-9]{0,6}([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|MB|T|G|M)\\b",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(content);
        if (m.find()) remain = toBytes(m.group(1), m.group(2));
        m = java.util.regex.Pattern.compile(
                "(?:已用流量|已用|used)[^0-9]{0,6}([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|MB|T|G|M)\\b",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(content);
        if (m.find()) used = toBytes(m.group(1), m.group(2));
        m = java.util.regex.Pattern.compile(
                "(?:总流量|总量|total)[^0-9]{0,6}([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|MB|T|G|M)\\b",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(content);
        if (m.find()) total = toBytes(m.group(1), m.group(2));
        m = java.util.regex.Pattern.compile(
                "(?:到期|过期|有效期|expire|expiry)[^0-9]{0,8}(20[0-9]{2})[-/]([0-9]{1,2})[-/]([0-9]{1,2})",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(content);
        if (m.find()) {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.clear();
            cal.set(Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)) - 1,
                    Integer.parseInt(m.group(3)), 23, 59, 59);
            expire = cal.getTimeInMillis() / 1000;
        }
        m = java.util.regex.Pattern.compile(
                "(?:距离下次重置剩余|下次重置|流量重置|重置剩余|reset)[^0-9]{0,8}([0-9]+)\\s*(?:天|days?)",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(content);
        if (m.find()) resetDays = Integer.parseInt(m.group(1));
        if (remain < 0 && used < 0 && total < 0 && expire == 0
                && resetDays < 0) return "";
        if (total < 0 && remain >= 0 && used >= 0) total = remain + used;
        if (used < 0 && total >= 0 && remain >= 0) used = Math.max(0, total - remain);
        StringBuilder sb = new StringBuilder();
        if (used >= 0) sb.append("upload=0; download=").append(used).append("; ");
        if (total >= 0) sb.append("total=").append(total).append("; ");
        if (remain >= 0) sb.append("remain=").append(remain).append("; ");
        if (expire > 0) sb.append("expire=").append(expire).append("; ");
        if (resetDays >= 0) sb.append("resetDays=").append(resetDays).append("; ");
        return sb.toString().trim();
    }

    private static long toBytes(String num, String unit) {
        double v = Double.parseDouble(num);
        String u = unit.toUpperCase();
        long mul = u.startsWith("T") ? (1L << 40)
                : u.startsWith("G") ? (1L << 30) : (1L << 20);
        return (long) (v * mul);
    }

    /** 响应头优先；头缺失字段用假节点提取补（resetDays 等）。 */
    static String mergeSubInfo(String header, String extracted) {
        String h = header == null ? "" : header.trim();
        String e = extracted == null ? "" : extracted.trim();
        if (h.isEmpty()) return e;
        if (e.isEmpty()) return h;
        StringBuilder sb = new StringBuilder(h);
        for (String part : e.split(";")) {
            String kv = part.trim();
            int eq = kv.indexOf('=');
            if (eq <= 0) continue;
            String key = kv.substring(0, eq).trim();
            boolean covered = h.contains(key + "=")
                    || ("remain".equals(key) && h.contains("total="))
                    || (("upload".equals(key) || "download".equals(key))
                        && h.contains("download="));
            if (!covered) {
                if (sb.length() > 0 && !sb.toString().endsWith(";")) sb.append(";");
                sb.append(" ").append(kv).append(";");
            }
        }
        return sb.toString().trim();
    }

    static final class Group {
        String tag;
        String type;
        String selected;
        boolean region; // 旧地区组标记（v0.33 起不再生成）
        String kind = "selector"; // selector/urltest/fallback（显示类型）
        boolean internal; // 模板内部服务组：路由用，首页不显示
        String autoTag = ""; // 单菜单的自动选择组 tag
        String autoSelected = ""; // 自动组当前节点
        final List<String[]> items = new ArrayList<>(); // tag, type
    }

    /**
     * 组行延迟：内核只回推真节点历史，selector 地区组/服务组
     * 本身没有延迟（真机整排 —）。组行取当前选中出口真值；
     * 选中无真值时取组内最低真值；都没有才回退组自身旧历史/
     * 选中测速状态。自动选择同理，不用旧组历史盖住新选中。
     */
    static Integer groupDelay(java.util.Map<String, Group> byTag,
                              java.util.Map<String, String> selectedByTag,
                              java.util.Map<String, Integer> delays,
                              String tag) {
        return groupDelay(byTag, selectedByTag, delays, tag,
                new java.util.HashSet<>());
    }

    private static Integer groupDelay(
            java.util.Map<String, Group> byTag,
            java.util.Map<String, String> selectedByTag,
            java.util.Map<String, Integer> delays, String tag,
            java.util.Set<String> seen) {
        if (tag == null || tag.isEmpty()) return null;
        Group group = byTag.get(tag);
        if (group == null) return delays.get(tag);
        if (!seen.add(tag)) return null;
        String selected = selectedByTag.get(tag);
        if (selected == null || selected.isEmpty()) {
            selected = group.selected;
        }
        Integer selectedDelay = selected == null ? null
                : groupDelay(byTag, selectedByTag, delays, selected,
                        new java.util.HashSet<>(seen));
        if (selectedDelay != null && selectedDelay > 0) {
            return selectedDelay;
        }
        Integer min = null;
        for (String[] item : group.items) {
            Integer d = groupDelay(byTag, selectedByTag, delays,
                    item[0], new java.util.HashSet<>(seen));
            if (d != null && d > 0 && (min == null || d < min)) {
                min = d;
            }
        }
        if (min != null) return min;
        Integer own = delays.get(tag);
        if (own != null && own > 0) return own;
        if (selectedDelay != null) return selectedDelay;
        return own;
    }

    /** 读配置 _prowl 元数据里的 tag 集合（auto/fallback/internal）。 */
    static java.util.Set<String> prowlSet(JSONObject root, String key) {
        java.util.Set<String> out = new java.util.HashSet<>();
        JSONObject meta = root == null ? null : root.optJSONObject("_prowl");
        JSONArray a = meta == null ? null : meta.optJSONArray(key);
        if (a != null) {
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        }
        return out;
    }

    static List<Group> parseGroups(String content) {
        List<Group> out = new ArrayList<>();
        if (content == null) return out;
        try {
            JSONObject root = new JSONObject(content);
            JSONArray outs = root.optJSONArray("outbounds");
            if (outs == null) return out;
            java.util.Map<String, String> typeByTag = new java.util.HashMap<>();
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o != null) typeByTag.put(o.optString("tag"), o.optString("type"));
            }
            // Prowl 元数据：壳管理自动组(urltest 显示)/故障转移组/
            // 模板内部组。运行副本与校验副本会剥掉，不喂内核。
            java.util.Set<String> autoSet = prowlSet(root, "auto");
            java.util.Set<String> fallbackSet = prowlSet(root, "fallback");
            java.util.Set<String> internalSet = prowlSet(root, "internal");
            java.util.Set<String> relaySet = prowlSet(root, "relay");
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null) continue;
                String type = o.optString("type");
                if (!"selector".equals(type) && !"urltest".equals(type)) continue;
                Group g = new Group();
                g.tag = o.optString("tag");
                g.type = type;
                g.kind = fallbackSet.contains(g.tag) ? "fallback"
                        : relaySet.contains(g.tag) ? "relay"
                        : ("urltest".equals(type)
                                || autoSet.contains(g.tag))
                                ? "urltest" : "selector";
                g.internal = internalSet.contains(g.tag);
                g.selected = o.optString("default");
                JSONArray items = o.optJSONArray("outbounds");
                if (items != null) {
                    boolean hasReal = false;
                    for (int j = 0; j < items.length(); j++) {
                        if (!isInfoTag(items.optString(j))) hasReal = true;
                    }
                    java.util.Set<String> seenItem =
                            new java.util.HashSet<>();
                    for (int j = 0; j < items.length(); j++) {
                        String tag = items.optString(j);
                        if (hasReal && isInfoTag(tag)) continue;
                        if (!seenItem.add(tag)) continue;
                        g.items.add(new String[]{tag,
                                typeByTag.containsKey(tag) ? typeByTag.get(tag) : ""});
                    }
                }
                if (g.selected.isEmpty() && !g.items.isEmpty()) {
                    g.selected = g.items.get(0)[0];
                }
                out.add(g);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** 节点清单（tag/server/port）：未连接 TCP 测速用。 */
    static List<String[]> parseNodes(String content) {
        List<String[]> out = new ArrayList<>();
        if (content == null) return out;
        try {
            JSONArray outs = new JSONObject(content)
                    .optJSONArray("outbounds");
            if (outs == null) return out;
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null) continue;
                String type = o.optString("type");
                if ("selector".equals(type) || "urltest".equals(type)
                        || "direct".equals(type) || "block".equals(type)
                        || "dns".equals(type)) continue;
                String server = o.optString("server");
                int port = o.optInt("server_port", 0);
                String tag = o.optString("tag");
                if (!tag.isEmpty() && !server.isEmpty() && port > 0
                        && !isInfoTag(tag)) {
                    out.add(new String[]{tag, server,
                            String.valueOf(port)});
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    static final class RuleRow {
        String match;
        String outbound;
        JSONObject raw;
    }

    static List<RuleRow> parseRules(String content) {
        List<RuleRow> out = new ArrayList<>();
        if (content == null) return out;
        try {
            JSONObject root = new JSONObject(content);
            ensureTun(root);
            JSONObject route = root.optJSONObject("route");
            if (route == null) return out;
            JSONArray rules = route.optJSONArray("rules");
            if (rules != null) {
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject r = rules.optJSONObject(i);
                    if (r == null) continue;
                    RuleRow row = new RuleRow();
                    row.raw = r;
                    row.match = summarizeRule(r);
                    String ob = r.optString("outbound");
                    String action = r.optString("action");
                    row.outbound = !ob.isEmpty() ? ob
                            : (!action.isEmpty() ? action : "route");
                    out.add(row);
                }
            }
        } catch (Exception ignored) { }
        return out;
    }


    static boolean isFixedRule(JSONObject r) {
        String act = r == null ? "" : r.optString("action");
        return "sniff".equals(act) || "hijack-dns".equals(act)
                || "resolve".equals(act);
    }

    static List<String> ruleOrder(Context c, String configId) {
        List<String> out = new ArrayList<>();
        try {
            String raw = Prefs.sp(c).getString("rule_order_" + configId, "");
            if (raw != null && !raw.isEmpty()) {
                JSONArray a = new JSONArray(raw);
                for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
            }
        } catch (Exception ignored) { }
        return out;
    }

    static void setRuleOrder(Context c, String configId, List<String> sigs) {
        JSONArray a = new JSONArray();
        for (String sig : sigs) a.put(sig);
        Prefs.sp(c).edit().putString("rule_order_" + configId, a.toString())
                .apply();
    }

    /** 按保存顺序重排非固定规则；固定规则恒在最前。 */
    static JSONArray applyRuleOrder(Context c, JSONArray rules) {
        // 规则拖动排序已删：旧保存顺序不再应用，固定模板原序。
        return rules;
    }

    static List<RuleRow> orderedRules(Context c, String content) {
        List<RuleRow> rows = parseRules(effectiveContent(c, content));
        try {
            JSONArray customs = new JSONArray(Prefs.customRules(c));
            List<RuleRow> merged = new ArrayList<>();
            int insertAt = 0;
            for (int i = 0; i < rows.size(); i++) {
                if (isFixedRule(rows.get(i).raw)) insertAt = i + 1;
            }
            merged.addAll(rows.subList(0, insertAt));
            for (int i = 0; i < customs.length(); i++) {
                JSONObject r = customs.optJSONObject(i);
                if (r == null) continue;
                RuleRow row = new RuleRow();
                row.raw = r;
                row.match = summarizeRule(r);
                String ob = r.optString("outbound");
                String act = r.optString("action");
                row.outbound = !ob.isEmpty() ? ob
                        : (!act.isEmpty() ? act : "route");
                merged.add(row);
            }
            merged.addAll(rows.subList(insertAt, rows.size()));
            rows = merged;
        } catch (Exception ignored) { }
        ConfigMeta meta = selected(c);
        if (meta == null) return rows;
        List<String> order = ruleOrder(c, meta.id);
        if (order.isEmpty()) return rows;
        List<RuleRow> fixed = new ArrayList<>();
        List<RuleRow> rest = new ArrayList<>();
        for (RuleRow r : rows) {
            if (isFixedRule(r.raw)) fixed.add(r); else rest.add(r);
        }
        rest.sort((a, b) -> {
            int ia = order.indexOf(a.raw.toString());
            int ib = order.indexOf(b.raw.toString());
            if (ia < 0) ia = Integer.MAX_VALUE;
            if (ib < 0) ib = Integer.MAX_VALUE;
            return Integer.compare(ia, ib);
        });
        fixed.addAll(rest);
        return fixed;
    }

    static String finalOutbound(String content) {
        if (content == null) return "";
        try {
            JSONObject route = new JSONObject(content).optJSONObject("route");
            return route == null ? "" : route.optString("final");
        } catch (Exception e) {
            return "";
        }
    }

    private static String summarizeRule(JSONObject r) {
        // 人话摘要：规则集 overseas-ai / 域名后缀 x / 私有 IP，
        // 不再 rule_set: 原始字段两行重复。
        String[][] keys = {
                {"rule_set", "规则集 "}, {"domain", "域名 "},
                {"domain_suffix", "域名后缀 "},
                {"domain_keyword", "域名关键字 "},
                {"geosite", "站点集 "}, {"geoip", "IP 集 "},
                {"ip_cidr", "IP 段 "}, {"process_name", "进程 "},
                {"package_name", "应用 "}, {"protocol", "协议 "},
                {"port", "端口 "}, {"network", "网络 "},
                {"inbound", "入站 "}};
        List<String> parts = new ArrayList<>();
        if (r.optBoolean("ip_is_private")) parts.add("私有 IP");
        for (String[] kv : keys) {
            if (!r.has(kv[0])) continue;
            Object v = r.opt(kv[0]);
            String str;
            if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                List<String> items = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) items.add(a.optString(i));
                str = String.join(", ", items);
            } else {
                str = String.valueOf(v);
            }
            if (!str.isEmpty()) parts.add(kv[1] + str);
            if (parts.size() >= 4) break;
        }
        if (parts.isEmpty()) {
            String act = r.optString("action");
            if ("sniff".equals(act)) return "嗅探域名";
            if ("hijack-dns".equals(act)) return "劫持 DNS";
            if ("resolve".equals(act)) return "解析域名";
            if ("reject".equals(act)) return "屏蔽";
            java.util.Iterator<String> it = r.keys();
            while (it.hasNext() && parts.size() < 3) {
                String k = it.next();
                if (!"outbound".equals(k) && !"action".equals(k)) parts.add(k);
            }
        }
        return String.join(" · ", parts);
    }

    /**
     * 无 TUN 入站自动补标准 TUN 入站（主流客户端做法），不拒绝配置。
     * 已有 TUN 原样返回；解析失败原样返回交给 checkConfig 报真因。
     */
    /** 旧 DNS 格式迁移（sing-box 1.14 已移除 legacy）：
     *  servers[].address 拆 type/server/server_port/path，
     *  dns.fakeip 顶层改 fakeip server。导入与运行时都过一遍。 */

    /**
     * detour 清洗：一劳永逸。凡 detour 指向「空 direct 出口」
     * （type=direct 且除 type/tag 外无有效字段）一律删 detour
     * 字段——语义等价（本来直连），sing-box 1.14 启动时却拒绝
     * 这种无意义写法（detour to an empty direct outbound makes
     * no sense，check 还查不出来）。全树递归扫所有 detour 位置：
     * dns.servers、outbounds、endpoints、http_clients、rule_set
     * http_client/download_detour 迁移产物、domain_resolver 等。
     * direct 带有效字段（override 字段/proxy_protocol 等）保留不动。
     * 导入与运行副本都过，幂等。返回删掉的处数。
     */
    static int cleanEmptyDirectDetours(JSONObject root) {
        java.util.Set<String> emptyDirect = new java.util.HashSet<>();
        JSONArray outs = root.optJSONArray("outbounds");
        if (outs != null) {
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null || !"direct".equals(o.optString("type"))) {
                    continue;
                }
                boolean effective = false;
                java.util.Iterator<String> keys = o.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if ("type".equals(k) || "tag".equals(k)) continue;
                    Object v = o.opt(k);
                    if (v == null || JSONObject.NULL.equals(v)) continue;
                    if (v instanceof String
                            && ((String) v).isEmpty()) continue;
                    if (v instanceof Boolean && !(Boolean) v) continue;
                    if (v instanceof Number
                            && ((Number) v).doubleValue() == 0) continue;
                    if (v instanceof JSONArray
                            && ((JSONArray) v).length() == 0) continue;
                    if (v instanceof JSONObject
                            && ((JSONObject) v).length() == 0) continue;
                    effective = true;
                    break;
                }
                if (!effective) emptyDirect.add(o.optString("tag"));
            }
        }
        if (emptyDirect.isEmpty()) return 0;
        int[] removed = {0};
        cleanDetoursIn(root, emptyDirect, removed);
        if (removed[0] > 0) {
            Box.appendLog("detour 清洗：删除指向空 direct 的 detour "
                    + removed[0] + " 处");
        }
        return removed[0];
    }

    private static void cleanDetoursIn(Object node,
            java.util.Set<String> emptyDirect, int[] removed) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (String field : new String[]{"detour", "download_detour"}) {
                Object v = o.opt(field);
                if (v instanceof String
                        && emptyDirect.contains((String) v)) {
                    o.remove(field);
                    removed[0]++;
                }
            }
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                cleanDetoursIn(o.opt(keys.next()), emptyDirect, removed);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                cleanDetoursIn(a.opt(i), emptyDirect, removed);
            }
        }
    }

    static String migrateLegacyDnsContent(String content) {
        try {
            JSONObject root = new JSONObject(content);
            migrateLegacyDns(root);
            cleanEmptyDirectDetours(root);
            rewriteJsdelivrUrls(root);
            return root.toString();
        } catch (Exception e) {
            return content;
        }
    }

    /**
     * 规则集 URL 通用改写：jsdelivr（cdn/testingcf/fastly/gcore
     * 等镜像域名）一律换 GitHub raw。Jamie 真机踩过：jsdelivr
     * 直连被掐、经代理也常超时，规则集首下失败拖垮启动；
     * 订阅自带规则集大量用 jsdelivr，不能只改我们注入的。
     * 形如 https://testingcf.jsdelivr.net/gh/owner/repo@branch/path
     * -> https://raw.githubusercontent.com/owner/repo/branch/path。
     * 全树递归扫所有字符串值，导入与运行副本都过，幂等。
     */
    static String rewriteJsdelivrUrl(String url) {
        if (url == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^https?://[A-Za-z0-9.-]*jsdelivr\\.net/gh/"
                        + "([^/@]+)/([^/@]+)@([^/]+)/(.+)$")
                .matcher(url.trim());
        if (!m.matches()) return url;
        return "https://raw.githubusercontent.com/" + m.group(1)
                + "/" + m.group(2) + "/" + m.group(3) + "/" + m.group(4);
    }

    static int rewriteJsdelivrUrls(JSONObject root) {
        int[] changed = {0};
        rewriteJsdelivrIn(root, changed);
        if (changed[0] > 0) {
            Box.appendLog("rule-set url 改写 jsdelivr->raw "
                    + changed[0] + " 处");
        }
        return changed[0];
    }

    private static void rewriteJsdelivrIn(Object node, int[] changed) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            java.util.List<String> keys = new ArrayList<>();
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) keys.add(it.next());
            for (String k : keys) {
                Object v = o.opt(k);
                if (v instanceof String) {
                    String fixed = rewriteJsdelivrUrl((String) v);
                    if (!fixed.equals(v)) {
                        try { o.put(k, fixed); } catch (Exception ignored) { }
                        changed[0]++;
                    }
                } else {
                    rewriteJsdelivrIn(v, changed);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                Object v = a.opt(i);
                if (v instanceof String) {
                    String fixed = rewriteJsdelivrUrl((String) v);
                    if (!fixed.equals(v)) {
                        try { a.put(i, fixed); } catch (Exception ignored) { }
                        changed[0]++;
                    }
                } else {
                    rewriteJsdelivrIn(v, changed);
                }
            }
        }
    }

    private static boolean isIpLiteral(String host) {
        if (host == null || host.isEmpty()) return true;
        if (host.contains(":")) return true; // IPv6
        return host.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    /**
     * 节点域名解析（v0.32 根治 empty result）：
     * - 真节点 outbound / endpoint peer / detour DoH 服务器域名
     *   一律强制 domain_resolver + strategy=ipv4_only（TUN 只有
     *   inet4，AAAA/双栈只会拖出空应答）；已有 domain_resolver
     *   也覆盖，不留订阅 DNS/无 strategy。IP literal 不动。
     * - 壳预解析成功的域名指向 node-hosts（predefined），
     *   urltest 零 DNS 查询；未成功的回退 local+ipv4_only。
     * - route.default_domain_resolver 保持远程 DoH，绝不一刀切
     *   local/hosts（那会把下载/普通域名打进空应答）。
     */
    private static JSONObject resolverObj(String tag) throws Exception {
        JSONObject dr = new JSONObject();
        dr.put("server", tag);
        dr.put("strategy", "ipv4_only");
        return dr;
    }

    private static String ensureLocalDnsTag(JSONObject root)
            throws Exception {
        JSONObject dns = root.optJSONObject("dns");
        if (dns == null) {
            dns = new JSONObject();
            root.put("dns", dns);
        }
        JSONArray servers = dns.optJSONArray("servers");
        if (servers == null) {
            servers = new JSONArray();
            dns.put("servers", servers);
        }
        String localTag = "";
        java.util.Set<String> tags = new java.util.HashSet<>();
        for (int i = 0; i < servers.length(); i++) {
            JSONObject sv = servers.optJSONObject(i);
            if (sv == null) continue;
            tags.add(sv.optString("tag"));
            if (localTag.isEmpty()
                    && "local".equals(sv.optString("type"))) {
                localTag = sv.optString("tag");
                sv.remove("detour"); // 本地解析不许绕代理
            }
        }
        if (localTag.isEmpty()) {
            localTag = tags.contains("local") ? "direct-dns" : "local";
            JSONObject local = new JSONObject();
            local.put("type", "local");
            local.put("tag", localTag);
            servers.put(local);
        }
        return localTag;
    }

    private static boolean isRealNodeType(String type) {
        return !"selector".equals(type) && !"urltest".equals(type)
                && !"block".equals(type) && !"dns".equals(type);
    }

    private static String hostOfStun(String value) {
        if (value == null) return "";
        String v = value.trim();
        if (v.startsWith("stun:")) v = v.substring(5);
        if (v.startsWith("stuns:")) v = v.substring(6);
        if (v.startsWith("[")) return ""; // IPv6 literal
        int colon = v.lastIndexOf(':');
        if (colon > 0 && v.indexOf(':') == colon) {
            v = v.substring(0, colon);
        }
        return v;
    }

    private static void addDomain(java.util.Set<String> out,
                                  String host) {
        if (host == null) return;
        String h = NodeDns.normalize(host);
        if (!h.isEmpty() && !isIpLiteral(h)) out.add(h);
    }

    /** 运行副本全部需预解析的域名：真节点 server、endpoint
     *  peer、detour DNS server、STUN server（去重）。 */
    static java.util.List<String> collectNodeDomains(JSONObject root) {
        java.util.LinkedHashSet<String> out =
                new java.util.LinkedHashSet<>();
        JSONArray outs = root.optJSONArray("outbounds");
        if (outs != null) {
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null || !isRealNodeType(o.optString("type"))) {
                    continue;
                }
                addDomain(out, o.optString("server"));
                JSONObject realm = o.optJSONObject("realm");
                if (realm != null) {
                    JSONArray stun = realm.optJSONArray("stun_servers");
                    if (stun != null) {
                        for (int j = 0; j < stun.length(); j++) {
                            addDomain(out, hostOfStun(stun.optString(j)));
                        }
                    } else if (!realm.optString("stun_servers").isEmpty()) {
                        addDomain(out, hostOfStun(
                                realm.optString("stun_servers")));
                    }
                }
            }
        }
        JSONArray endpoints = root.optJSONArray("endpoints");
        if (endpoints != null) {
            for (int i = 0; i < endpoints.length(); i++) {
                JSONObject ep = endpoints.optJSONObject(i);
                if (ep == null) continue;
                addDomain(out, ep.optString("server"));
                JSONArray peers = ep.optJSONArray("peers");
                if (peers != null) {
                    for (int j = 0; j < peers.length(); j++) {
                        JSONObject peer = peers.optJSONObject(j);
                        if (peer != null) {
                            addDomain(out, peer.optString("address"));
                        }
                    }
                }
            }
        }
        JSONObject dns = root.optJSONObject("dns");
        JSONArray servers = dns == null ? null
                : dns.optJSONArray("servers");
        if (servers != null) {
            for (int i = 0; i < servers.length(); i++) {
                JSONObject sv = servers.optJSONObject(i);
                if (sv == null) continue;
                String type = sv.optString("type");
                if ("local".equals(type) || "fakeip".equals(type)
                        || "hosts".equals(type)
                        || "dhcp".equals(type)) continue;
                addDomain(out, sv.optString("server"));
            }
        }
        collectStunDomains(root, out);
        return new ArrayList<>(out);
    }

    private static void collectStunDomains(Object node,
                                           java.util.Set<String> out) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            if (o.has("stun_domain_resolver")) {
                JSONArray stun = o.optJSONArray("stun_servers");
                if (stun != null) {
                    for (int i = 0; i < stun.length(); i++) {
                        addDomain(out, hostOfStun(stun.optString(i)));
                    }
                } else if (!o.optString("stun_servers").isEmpty()) {
                    addDomain(out, hostOfStun(
                            o.optString("stun_servers")));
                }
            }
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                collectStunDomains(o.opt(keys.next()), out);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                collectStunDomains(a.opt(i), out);
            }
        }
    }

    static java.util.List<String> collectNodeDomainsJson(
            String runtimeJson) {
        try {
            return collectNodeDomains(new JSONObject(runtimeJson));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static String tagFor(String domain,
                                 java.util.Map<String,
                                         java.util.List<String>> hosts,
                                 String hostsTag, String localTag) {
        java.util.List<String> ips = hosts.get(
                NodeDns.normalize(domain));
        return ips != null && !ips.isEmpty() ? hostsTag : localTag;
    }

    private static void applyStunResolvers(
            Object node,
            java.util.Map<String, java.util.List<String>> hosts,
            String hostsTag, String localTag) throws Exception {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            if (o.has("stun_domain_resolver")) {
                java.util.List<String> domains = new ArrayList<>();
                JSONArray stun = o.optJSONArray("stun_servers");
                if (stun != null) {
                    for (int i = 0; i < stun.length(); i++) {
                        String h = hostOfStun(stun.optString(i));
                        if (!h.isEmpty() && !isIpLiteral(h)) {
                            domains.add(NodeDns.normalize(h));
                        }
                    }
                } else if (!o.optString("stun_servers").isEmpty()) {
                    String h = hostOfStun(o.optString("stun_servers"));
                    if (!h.isEmpty() && !isIpLiteral(h)) {
                        domains.add(NodeDns.normalize(h));
                    }
                }
                boolean allResolved = !domains.isEmpty();
                for (String d : domains) {
                    java.util.List<String> ips = hosts.get(d);
                    if (ips == null || ips.isEmpty()) allResolved = false;
                }
                o.put("stun_domain_resolver", resolverObj(
                        allResolved ? hostsTag : localTag));
            }
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                applyStunResolvers(o.opt(keys.next()), hosts,
                        hostsTag, localTag);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                applyStunResolvers(a.opt(i), hosts, hostsTag, localTag);
            }
        }
    }

    /** 注入 node-hosts 并强制全部节点域名解析器。hosts 为空时
     *  全部回退 local+ipv4_only，仍不留订阅 resolver。 */
    static void applyNodeDns(JSONObject root,
                             java.util.Map<String,
                                     java.util.List<String>> hosts)
            throws Exception {
        if (hosts == null) hosts = java.util.Collections.emptyMap();
        String localTag = ensureLocalDnsTag(root);
        JSONObject dns = root.optJSONObject("dns");
        JSONArray servers = dns.optJSONArray("servers");

        // node-hosts：已有同名 hosts 替换 predefined（不留旧映射），
        // 同名非 hosts 避让新 tag；hosts 为空则移除旧 node-hosts。
        String hostsTag = "node-hosts";
        JSONObject existingHosts = null;
        java.util.Set<String> tags = new java.util.HashSet<>();
        java.util.Map<String, String> serverType =
                new java.util.HashMap<>();
        for (int i = 0; i < servers.length(); i++) {
            JSONObject sv = servers.optJSONObject(i);
            if (sv == null) continue;
            String tag = sv.optString("tag");
            tags.add(tag);
            serverType.put(tag, sv.optString("type"));
            if ("node-hosts".equals(tag)
                    && "hosts".equals(sv.optString("type"))) {
                existingHosts = sv;
            }
        }
        if (existingHosts == null && tags.contains(hostsTag)) {
            hostsTag = "node-dns-hosts";
            int n = 2;
            while (tags.contains(hostsTag)) {
                hostsTag = "node-dns-hosts-" + (n++);
            }
        }
        if (!hosts.isEmpty()) {
            JSONObject predefined = new JSONObject();
            for (java.util.Map.Entry<String,
                    java.util.List<String>> e : hosts.entrySet()) {
                JSONArray ips = new JSONArray();
                for (String ip : e.getValue()) {
                    if (NodeDns.isIpv4(ip)) ips.put(ip);
                }
                if (ips.length() > 0) {
                    predefined.put(NodeDns.normalize(e.getKey()), ips);
                }
            }
            if (predefined.length() > 0) {
                JSONObject hostsServer = existingHosts != null
                        ? existingHosts : new JSONObject();
                hostsServer.put("type", "hosts");
                hostsServer.put("tag", hostsTag);
                hostsServer.remove("detour");
                hostsServer.remove("domain_resolver");
                hostsServer.put("predefined", predefined);
                if (existingHosts == null) servers.put(hostsServer);
                serverType.put(hostsTag, "hosts");
            } else {
                hosts = java.util.Collections.emptyMap();
            }
        }
        if (hosts.isEmpty() && existingHosts != null) {
            JSONArray keep = new JSONArray();
            for (int i = 0; i < servers.length(); i++) {
                if (servers.opt(i) != existingHosts) {
                    keep.put(servers.opt(i));
                }
            }
            dns.put("servers", keep);
            servers = keep;
            serverType.remove("node-hosts");
        }

        JSONArray outs = root.optJSONArray("outbounds");
        if (outs != null) {
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null || !isRealNodeType(o.optString("type"))) {
                    continue;
                }
                String server = o.optString("server");
                if (!server.isEmpty() && !isIpLiteral(server)) {
                    o.put("domain_resolver", resolverObj(tagFor(
                            server, hosts, hostsTag, localTag)));
                }
            }
        }
        JSONArray endpoints = root.optJSONArray("endpoints");
        if (endpoints != null) {
            for (int i = 0; i < endpoints.length(); i++) {
                JSONObject ep = endpoints.optJSONObject(i);
                if (ep == null) continue;
                java.util.List<String> domains = new ArrayList<>();
                if (!ep.optString("server").isEmpty()
                        && !isIpLiteral(ep.optString("server"))) {
                    domains.add(NodeDns.normalize(
                            ep.optString("server")));
                }
                JSONArray peers = ep.optJSONArray("peers");
                if (peers != null) {
                    for (int j = 0; j < peers.length(); j++) {
                        JSONObject peer = peers.optJSONObject(j);
                        if (peer != null
                                && !peer.optString("address").isEmpty()
                                && !isIpLiteral(
                                        peer.optString("address"))) {
                            domains.add(NodeDns.normalize(
                                    peer.optString("address")));
                        }
                    }
                }
                if (!domains.isEmpty()) {
                    boolean allResolved = true;
                    for (String d : domains) {
                        java.util.List<String> ips = hosts.get(d);
                        if (ips == null || ips.isEmpty()) {
                            allResolved = false;
                        }
                    }
                    ep.put("domain_resolver", resolverObj(
                            allResolved ? hostsTag : localTag));
                }
            }
        }
        for (int i = 0; i < servers.length(); i++) {
            JSONObject sv = servers.optJSONObject(i);
            if (sv == null) continue;
            String type = sv.optString("type");
            if ("local".equals(type) || "fakeip".equals(type)
                    || "hosts".equals(type) || "dhcp".equals(type)) {
                continue;
            }
            String server = sv.optString("server");
            if (!server.isEmpty() && !isIpLiteral(server)) {
                sv.put("domain_resolver", resolverObj(tagFor(
                        server, hosts, hostsTag, localTag)));
            }
        }
        applyStunResolvers(root, hosts, hostsTag, localTag);

        // route.default_domain_resolver 保持远程 DoH
        JSONObject route = root.optJSONObject("route");
        if (route == null) {
            route = new JSONObject();
            root.put("route", route);
        }
        Object def = route.opt("default_domain_resolver");
        String defTag = def instanceof JSONObject
                ? ((JSONObject) def).optString("server")
                : String.valueOf(def == null ? "" : def);
        String defType = serverType.get(defTag);
        if (defTag.isEmpty() || "local".equals(defType)
                || "fakeip".equals(defType)
                || "hosts".equals(defType)
                || defTag.equals(localTag)
                || defTag.equals(hostsTag)) {
            String remoteTag = "";
            for (int i = 0; i < servers.length(); i++) {
                JSONObject sv = servers.optJSONObject(i);
                if (sv == null) continue;
                String type = sv.optString("type");
                if ("https".equals(type) || "tls".equals(type)
                        || "quic".equals(type) || "h3".equals(type)
                        || "tcp".equals(type) || "udp".equals(type)) {
                    remoteTag = sv.optString("tag");
                    break;
                }
            }
            if (remoteTag.isEmpty()) {
                remoteTag = tags.contains("remote-dns")
                        ? "node-remote-dns" : "remote-dns";
                JSONObject doh = new JSONObject();
                doh.put("type", "https");
                doh.put("tag", remoteTag);
                doh.put("server", "1.1.1.1");
                doh.put("path", "/dns-query");
                String entry = entrySelectorTag(root);
                if (!entry.isEmpty()) doh.put("detour", entry);
                JSONObject tls = new JSONObject();
                tls.put("enabled", true);
                tls.put("server_name", "cloudflare-dns.com");
                doh.put("tls", tls);
                servers.put(doh);
            }
            JSONObject ddr = new JSONObject();
            ddr.put("server", remoteTag);
            ddr.put("strategy", "ipv4_only");
            route.put("default_domain_resolver", ddr);
        }
    }

    static String applyNodeDnsJson(
            String runtimeJson,
            java.util.Map<String, java.util.List<String>> hosts) {
        try {
            JSONObject root = new JSONObject(runtimeJson);
            applyNodeDns(root, hosts);
            return root.toString();
        } catch (Exception e) {
            return runtimeJson;
        }
    }

    private static void ensureDirectDomainResolver(JSONObject root)
            throws Exception {
        applyNodeDns(root, java.util.Collections.emptyMap());
    }

    /** 入口 selector tag（首个 selector，无则 route.final）。 */
    private static String entrySelectorTag(JSONObject root) {
        JSONArray outs = root.optJSONArray("outbounds");
        if (outs != null) {
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o != null && "selector".equals(o.optString("type"))) {
                    return o.optString("tag");
                }
            }
        }
        JSONObject route = root.optJSONObject("route");
        String fin = route == null ? "" : route.optString("final");
        return "direct".equals(fin) ? "" : fin;
    }

    /**
     * 规则集下载解析分流：下载域名经代理远程 DoH 解析。
     * - 找配置已有带 detour 的远程 DNS（https/tls/quic）复用；
     *   没有就注入 download-dns（1.1.1.1 DoH，IP 直连免解析，
     *   detour=入口 selector）。
     * - 所有 http_clients 补 detour=入口（缺失/直连时）+
     *   domain_resolver=远程 DoH；远程 rule_set 没写
     *   http_client 的统一挂 proxy-download。
     * - route.default_domain_resolver 缺失或指向
     *   local/fakeip/hosts 时改指远程 DoH（节点域名已逐个
     *   写 local，不受影响）。
     * - 下载域名在 dns.rules 最前加一条直达远程 DoH，绕开
     *   配置自带 FakeIP/AAAA 空应答规则。
     */
    private static void ensureDownloadResolver(JSONObject root)
            throws Exception {
        JSONObject route = root.optJSONObject("route");
        JSONArray sets = route == null ? null
                : route.optJSONArray("rule_set");
        boolean hasRemote = false;
        java.util.Set<String> downloadHosts =
                new java.util.LinkedHashSet<>();
        if (sets != null) {
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                if (rs == null || !"remote".equals(rs.optString("type"))) {
                    continue;
                }
                hasRemote = true;
                String url = rs.optString("url");
                try {
                    String host = new java.net.URI(url).getHost();
                    if (host != null && !host.isEmpty()) {
                        downloadHosts.add(host);
                    }
                } catch (Exception ignored) { }
            }
        }
        if (!hasRemote) return;
        String entry = entrySelectorTag(root);
        JSONObject dns = root.optJSONObject("dns");
        if (dns == null) {
            dns = new JSONObject();
            root.put("dns", dns);
        }
        JSONArray servers = dns.optJSONArray("servers");
        if (servers == null) {
            servers = new JSONArray();
            dns.put("servers", servers);
        }
        String remoteTag = "";
        java.util.Set<String> tags = new java.util.HashSet<>();
        java.util.Map<String, String> serverType =
                new java.util.HashMap<>();
        for (int i = 0; i < servers.length(); i++) {
            JSONObject sv = servers.optJSONObject(i);
            if (sv == null) continue;
            String tag = sv.optString("tag");
            tags.add(tag);
            serverType.put(tag, sv.optString("type"));
            String type = sv.optString("type");
            if (remoteTag.isEmpty()
                    && ("https".equals(type) || "tls".equals(type)
                            || "quic".equals(type) || "h3".equals(type))
                    && !sv.optString("detour").isEmpty()
                    && !"direct".equals(sv.optString("detour"))) {
                remoteTag = tag;
            }
        }
        if (remoteTag.isEmpty()) {
            remoteTag = tags.contains("download-dns")
                    ? "proxy-download-dns" : "download-dns";
            JSONObject doh = new JSONObject();
            doh.put("type", "https");
            doh.put("tag", remoteTag);
            doh.put("server", "1.1.1.1");
            doh.put("path", "/dns-query");
            if (!entry.isEmpty()) doh.put("detour", entry);
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", "cloudflare-dns.com");
            doh.put("tls", tls);
            servers.put(doh);
            serverType.put(remoteTag, "https");
        }
        // http_clients：detour + domain_resolver 远程 DoH
        JSONArray clients = root.optJSONArray("http_clients");
        if (clients == null) {
            clients = new JSONArray();
            root.put("http_clients", clients);
        }
        boolean hasProxyDownload = false;
        for (int i = 0; i < clients.length(); i++) {
            JSONObject cl = clients.optJSONObject(i);
            if (cl == null) continue;
            if ("proxy-download".equals(cl.optString("tag"))) {
                hasProxyDownload = true;
            }
            String detour = cl.optString("detour");
            if ((detour.isEmpty() || "direct".equals(detour))
                    && !entry.isEmpty()) {
                cl.put("detour", entry);
            }
            JSONObject dr = new JSONObject();
            dr.put("server", remoteTag);
            dr.put("strategy", "ipv4_only");
            cl.put("domain_resolver", dr);
            if (!cl.has("connect_timeout")) {
                cl.put("connect_timeout", "10s");
            }
        }
        if (!hasProxyDownload) {
            JSONObject cl = new JSONObject();
            cl.put("tag", "proxy-download");
            if (!entry.isEmpty()) cl.put("detour", entry);
            JSONObject dr = new JSONObject();
            dr.put("server", remoteTag);
            dr.put("strategy", "ipv4_only");
            cl.put("domain_resolver", dr);
            cl.put("connect_timeout", "10s");
            clients.put(cl);
        }
        for (int i = 0; i < sets.length(); i++) {
            JSONObject rs = sets.optJSONObject(i);
            if (rs != null && "remote".equals(rs.optString("type"))
                    && !rs.has("http_client")) {
                rs.put("http_client", "proxy-download");
            }
        }
        // default_domain_resolver 不许指 local/fakeip/hosts
        if (route != null) {
            Object def = route.opt("default_domain_resolver");
            String defTag = def instanceof JSONObject
                    ? ((JSONObject) def).optString("server")
                    : String.valueOf(def == null ? "" : def);
            String defType = serverType.get(defTag);
            if (defTag.isEmpty() || "local".equals(defType)
                    || "fakeip".equals(defType)
                    || "hosts".equals(defType)) {
                route.put("default_domain_resolver", remoteTag);
            }
        }
        // 下载域名 dns.rules 置顶直达远程 DoH，绕 FakeIP/空应答
        if (!downloadHosts.isEmpty()) {
            JSONArray dnsRules = dns.optJSONArray("rules");
            if (dnsRules == null) {
                dnsRules = new JSONArray();
                dns.put("rules", dnsRules);
            }
            boolean already = false;
            for (int i = 0; i < dnsRules.length(); i++) {
                JSONObject r = dnsRules.optJSONObject(i);
                if (r != null && remoteTag.equals(r.optString("server"))
                        && r.toString().contains("raw.githubusercontent")) {
                    already = true;
                }
            }
            if (!already) {
                JSONObject rule = new JSONObject();
                JSONArray domains = new JSONArray();
                for (String h : downloadHosts) domains.put(h);
                rule.put("domain", domains);
                rule.put("server", remoteTag);
                JSONArray merged = new JSONArray();
                merged.put(rule);
                for (int i = 0; i < dnsRules.length(); i++) {
                    merged.put(dnsRules.opt(i));
                }
                dns.put("rules", merged);
            }
        }
    }

    /**
     * 降级启动：剥掉全部远程 rule_set 定义 + 引用它们的
     * route/dns 规则（订阅自带与我们注入的一视同仁）。
     * 规则集首下失败不许成为启动单点故障：先降级起来，
     * 后台重试完整配置，缓存成功后热重载补上。
     */
    static int stripRemoteRuleSets(JSONObject root) {
        int stripped = 0;
        try {
            JSONObject route = root.optJSONObject("route");
            if (route == null) return 0;
            JSONArray sets = route.optJSONArray("rule_set");
            if (sets == null) return 0;
            java.util.Set<String> removed = new java.util.HashSet<>();
            JSONArray keepSets = new JSONArray();
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                if (rs != null && "remote".equals(rs.optString("type"))) {
                    removed.add(rs.optString("tag"));
                    stripped++;
                } else {
                    keepSets.put(sets.opt(i));
                }
            }
            if (removed.isEmpty()) return 0;
            route.put("rule_set", keepSets);
            JSONArray rules = route.optJSONArray("rules");
            if (rules != null) {
                route.put("rules", filterRuleSetRules(rules, removed));
            }
            JSONObject dns = root.optJSONObject("dns");
            if (dns != null && dns.optJSONArray("rules") != null) {
                dns.put("rules", filterRuleSetRules(
                        dns.optJSONArray("rules"), removed));
            }
            Box.appendLog("degraded start: stripped " + stripped
                    + " remote rule-sets, will retry in background");
        } catch (Exception ignored) { }
        return stripped;
    }

    static JSONArray filterRuleSetRules(JSONArray rules,
            java.util.Set<String> removed) throws Exception {
        JSONArray keep = new JSONArray();
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            if (r == null) { keep.put(rules.opt(i)); continue; }
            Object rs = r.opt("rule_set");
            boolean hit = false;
            if (rs instanceof JSONArray) {
                JSONArray a = (JSONArray) rs;
                for (int j = 0; j < a.length(); j++) {
                    if (removed.contains(a.optString(j))) hit = true;
                }
            } else if (rs != null && removed.contains(String.valueOf(rs))) {
                hit = true;
            }
            if (hit) continue;
            JSONArray sub = r.optJSONArray("rules");
            if (sub != null) {
                JSONArray filtered = filterRuleSetRules(sub, removed);
                if (filtered.length() == 0) continue;
                r.put("rules", filtered);
            }
            keep.put(r);
        }
        return keep;
    }

    /**
     * 剪未引用规则集定义：订阅/导入配置自带 rule_set 定义，
     * 但引用规则被托管模板/开关过滤后定义成孤儿——内核校验
     * 或壳下载会拿它当单点故障，导入/启动直接失败。
     * route+dns 规则（含逻辑嵌套）没引用的定义一律删，
     * 引用的原样保留。导入校验与运行副本收尾共用。
     */
    static void pruneUnreferencedRuleSets(JSONObject root) {
        try {
            JSONObject route = root.optJSONObject("route");
            if (route == null) {
                route = new JSONObject();
                root.put("route", route);
            }
            JSONArray sets = route.optJSONArray("rule_set");
            if (sets == null) sets = new JSONArray();
            java.util.Set<String> refs = new java.util.HashSet<>();
            collectRuleSetRefs(route.optJSONArray("rules"), refs);
            JSONObject dns = root.optJSONObject("dns");
            if (dns != null) {
                collectRuleSetRefs(dns.optJSONArray("rules"), refs);
            }
            // 悬空引用修复：route/dns 规则引用了不存在的定义
            // （订阅自带 dns 规则引 category-ads-all 但定义缺失/
            // 标签不一致）内核直接 initialize dns router 失败、
            // 导入整单挂。已知官方集补定义，未知集摘引用规则，
            // 绝不让悬空引用进内核校验。
            java.util.Set<String> defined = new java.util.HashSet<>();
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                if (rs != null && !rs.optString("tag").isEmpty()) {
                    defined.add(rs.optString("tag"));
                }
            }
            java.util.Set<String> unknown = new java.util.HashSet<>();
            int repaired = 0;
            for (String ref : refs) {
                if (ref.isEmpty() || defined.contains(ref)) continue;
                String url = officialRuleSetUrl(ref);
                if (url == null) {
                    unknown.add(ref);
                    continue;
                }
                JSONObject rs = new JSONObject();
                rs.put("type", "remote");
                rs.put("tag", ref);
                rs.put("format", "binary");
                rs.put("url", url);
                rs.put("update_interval", "1d");
                sets.put(rs);
                defined.add(ref);
                repaired++;
            }
            if (!unknown.isEmpty()) {
                JSONArray rules = route.optJSONArray("rules");
                if (rules != null) {
                    route.put("rules",
                            filterRuleSetRules(rules, unknown));
                }
                if (dns != null
                        && dns.optJSONArray("rules") != null) {
                    dns.put("rules", filterRuleSetRules(
                            dns.optJSONArray("rules"), unknown));
                }
                // 摘完引用后重算，孤儿定义下面一并剪
                refs.clear();
                collectRuleSetRefs(route.optJSONArray("rules"), refs);
                if (dns != null) {
                    collectRuleSetRefs(dns.optJSONArray("rules"), refs);
                }
            }
            if (repaired > 0 || !unknown.isEmpty()) {
                Box.appendLog("dangling rule-set refs repaired: "
                        + repaired + " synthesized, "
                        + unknown.size() + " unknown dropped");
            }
            JSONArray keep = new JSONArray();
            int pruned = 0;
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                String tag = rs == null ? "" : rs.optString("tag");
                if (tag.isEmpty() || refs.contains(tag)) {
                    keep.put(sets.opt(i));
                } else {
                    pruned++;
                }
            }
            if (keep.length() == 0) route.remove("rule_set");
            else route.put("rule_set", keep);
            if (pruned > 0) {
                Box.appendLog("pruned unreferenced rule-sets: "
                        + pruned);
            }
        } catch (Exception ignored) { }
    }

    /** 已知官方规则集 tag -> SRS 直链；未知返回 null。 */
    private static String officialRuleSetUrl(String tag) {
        String t = tag.toLowerCase();
        switch (t) {
            case "category-ads-all":
            case "adblock":
            case "anti-ad":
                return "https://raw.githubusercontent.com/SagerNet/"
                        + "sing-geosite/rule-set/"
                        + "geosite-category-ads-all.srs";
            case "cn":
            case "category-cn":
                return "https://raw.githubusercontent.com/SagerNet/"
                        + "sing-geosite/rule-set/geosite-cn.srs";
            case "cn-ip":
                return "https://raw.githubusercontent.com/SagerNet/"
                        + "sing-geoip/rule-set/geoip-cn.srs";
            case "private":
            case "lan-ip":
                return "https://raw.githubusercontent.com/SagerNet/"
                        + "sing-geoip/rule-set/geoip-private.srs";
            case "gfw":
                return "https://raw.githubusercontent.com/SagerNet/"
                        + "sing-geosite/rule-set/geosite-gfw.srs";
            default:
                break;
        }
        if (t.startsWith("geosite-") && t.length() > 8
                && t.matches("[a-z0-9@!._-]+")) {
            return "https://raw.githubusercontent.com/SagerNet/"
                    + "sing-geosite/rule-set/" + t + ".srs";
        }
        if (t.startsWith("geoip-") && t.length() > 6
                && t.matches("[a-z0-9@!._-]+")) {
            return "https://raw.githubusercontent.com/SagerNet/"
                    + "sing-geoip/rule-set/" + t + ".srs";
        }
        return null;
    }

    private static void collectRuleSetRefs(Object node,
            java.util.Set<String> refs) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                collectRuleSetRefs(a.opt(i), refs);
            }
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            Object rs = o.opt("rule_set");
            if (rs instanceof JSONArray) {
                JSONArray a = (JSONArray) rs;
                for (int i = 0; i < a.length(); i++) {
                    refs.add(a.optString(i));
                }
            } else if (rs != null) {
                refs.add(String.valueOf(rs));
            }
            JSONArray sub = o.optJSONArray("rules");
            if (sub != null) collectRuleSetRefs(sub, refs);
        }
    }

    /** JSON 字符串版降级剥离：本地化后仍 remote 的（没缓存）
     *  剥定义+引用规则，已 local 的保留照常分流。 */
    static String stripRemoteRuleSetsJson(String runtimeJson) {
        try {
            JSONObject root = new JSONObject(runtimeJson);
            stripRemoteRuleSets(root);
            return root.toString();
        } catch (Exception e) {
            return runtimeJson;
        }
    }

    /** cache_file 共享：启用 + 去掉 cache_id/path 分隔，
     *  规则集缓存跨配置复用，切配置不重复首下。 */
    private static void ensureSharedCache(JSONObject root)
            throws Exception {
        JSONObject exp = root.optJSONObject("experimental");
        if (exp == null) {
            exp = new JSONObject();
            root.put("experimental", exp);
        }
        JSONObject cache = exp.optJSONObject("cache_file");
        if (cache == null) {
            cache = new JSONObject();
            exp.put("cache_file", cache);
        }
        cache.put("enabled", true);
        cache.remove("cache_id");
        cache.remove("path");
    }

    /** 运行副本收尾统一过：jsdelivr 改写、直连解析、共享缓存、
     *  空 direct detour 清洗、selector default 失效修正。 */

    /**
     * 智能基线优先（v1.04 类修复）：国内站打不开而国外
     * 正常，根因类是广告/自定义/导入规则排在绕过大陆
     * 基线之前抢走或拒绝国内域名，且国内 DNS 依赖系统
     * UDP。基线提到广告/自定义/其余规则之前（服务集
     * 仍在基线之前：geosite-cn 与 googlevideo 类重叠
     * 主机先判服务代理，不回退商店卡死问题）；DNS 同序，
     * 国内域名改国内 DoH 直连解析。不加开关，模式最高。
     */
    private static void promoteSmartBaseline(JSONObject root) {
        try {
            JSONObject route = root.optJSONObject("route");
            if (route == null) return;
            ensureDirect(root);
            JSONArray rules = route.optJSONArray("rules");
            if (rules == null) {
                rules = new JSONArray();
                route.put("rules", rules);
            }
            java.util.List<Object> head = new ArrayList<>();
            java.util.List<Object> service = new ArrayList<>();
            java.util.List<Object> baseline = new ArrayList<>();
            java.util.List<Object> rest = new ArrayList<>();
            boolean hasSite = false, hasTld = false;
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r == null) { rest.add(rules.opt(i)); continue; }
                String act = r.optString("action");
                String t = r.toString().toLowerCase();
                boolean direct = "direct".equals(
                        r.optString("outbound"));
                if ("sniff".equals(act)
                        || "hijack-dns".equals(act)
                        || "resolve".equals(act)
                        || r.optBoolean("ip_is_private")
                        || t.contains("connectivitycheck")
                        || t.contains("captive.apple.com")
                        || t.contains("msftconnecttest")
                        || (t.contains("package_name")
                                && t.contains("github.com"))) {
                    head.add(r);
                } else if (direct && t.contains("geosite-cn")) {
                    baseline.add(r); hasSite = true;
                } else if (direct && t.contains("\".cn\"")) {
                    baseline.add(r); hasTld = true;
                } else if (direct && t.contains("geoip-cn")) {
                    baseline.add(r);
                } else if (t.contains("geosite-google")
                        || t.contains("geosite-youtube")
                        || t.contains("geosite-telegram")
                        || t.contains("geosite-github")
                        || t.contains("geosite-microsoft")
                        || t.contains("geosite-apple")
                        || t.contains("geosite-steam")
                        || t.contains("geosite-tiktok")
                        || t.contains("category-ai")
                        || t.contains("fcm.googleapis.com")
                        || t.contains("mtalk.google.com")) {
                    service.add(r);
                } else {
                    rest.add(r);
                }
            }
            if (!hasTld) {
                JSONObject tld = new JSONObject();
                tld.put("domain_suffix",
                        new JSONArray().put(".cn"));
                tld.put("outbound", "direct");
                baseline.add(hasSite ? 1 : 0, tld);
            }
            JSONArray merged = new JSONArray();
            for (Object o : head) merged.put(o);
            for (Object o : service) merged.put(o);
            for (Object o : baseline) merged.put(o);
            for (Object o : rest) merged.put(o);
            route.put("rules", merged);
            // DNS 同序 + 国内 DoH
            JSONObject dns = root.optJSONObject("dns");
            if (dns == null) return;
            JSONArray servers = dns.optJSONArray("servers");
            if (servers == null) {
                servers = new JSONArray();
                dns.put("servers", servers);
            }
            String cnTag = "";
            java.util.Set<String> tags = new java.util.HashSet<>();
            for (int i = 0; i < servers.length(); i++) {
                JSONObject sv = servers.optJSONObject(i);
                if (sv == null) continue;
                tags.add(sv.optString("tag"));
                if ("https".equals(sv.optString("type"))
                        && "223.5.5.5".equals(
                                sv.optString("server"))) {
                    cnTag = sv.optString("tag");
                }
            }
            if (cnTag.isEmpty()) {
                cnTag = tags.contains("cn-dns")
                        ? "cn-doh" : "cn-dns";
                JSONObject sv = new JSONObject();
                sv.put("type", "https");
                sv.put("tag", cnTag);
                sv.put("server", "223.5.5.5");
                servers.put(sv);
            }
            JSONArray dnsRules = dns.optJSONArray("rules");
            if (dnsRules == null) {
                dnsRules = new JSONArray();
                dns.put("rules", dnsRules);
            }
            java.util.List<Object> dHead = new ArrayList<>();
            java.util.List<Object> dService = new ArrayList<>();
            java.util.List<Object> dBase = new ArrayList<>();
            java.util.List<Object> dRest = new ArrayList<>();
            boolean dnsSite = false, dnsTld = false;
            for (int i = 0; i < dnsRules.length(); i++) {
                JSONObject r = dnsRules.optJSONObject(i);
                if (r == null) {
                    dRest.add(dnsRules.opt(i)); continue;
                }
                String t = r.toString().toLowerCase();
                if (t.contains("\"aaaa\"")
                        && "reject".equals(
                                r.optString("action"))) {
                    dHead.add(r);
                } else if (t.contains("connectivitycheck")
                        || t.contains("captive.apple.com")
                        || t.contains("msftconnecttest")) {
                    dHead.add(r);
                } else if (t.contains("geosite-cn")) {
                    r.put("server", cnTag);
                    r.remove("action");
                    dBase.add(r); dnsSite = true;
                } else if (t.contains("\".cn\"")) {
                    r.put("server", cnTag);
                    r.remove("action");
                    dBase.add(r); dnsTld = true;
                } else if (t.contains("geosite-google")
                        || t.contains("geosite-youtube")
                        || t.contains("geosite-telegram")
                        || t.contains("geosite-github")
                        || t.contains("geosite-microsoft")
                        || t.contains("geosite-apple")
                        || t.contains("geosite-steam")
                        || t.contains("geosite-tiktok")
                        || t.contains("category-ai")) {
                    dService.add(r);
                } else {
                    dRest.add(r);
                }
            }
            if (!dnsTld) {
                JSONObject tld = new JSONObject();
                tld.put("domain_suffix",
                        new JSONArray().put(".cn"));
                tld.put("server", cnTag);
                dBase.add(dnsSite ? 1 : 0, tld);
            }
            JSONArray dMerged = new JSONArray();
            for (Object o : dHead) dMerged.put(o);
            for (Object o : dService) dMerged.put(o);
            for (Object o : dBase) dMerged.put(o);
            for (Object o : dRest) dMerged.put(o);
            dns.put("rules", dMerged);
        } catch (Exception ignored) { }
    }

    private static String finalizeRuntime(Context c, JSONObject root) {
        try {
            root.remove("_prowl"); // Prowl 元数据不喂内核
            JSONObject rt0 = root.optJSONObject("route");
            JSONArray rules0 = rt0 == null ? null
                    : rt0.optJSONArray("rules");
            if (rules0 != null) {
                for (int i = 0; i < rules0.length(); i++) {
                    JSONObject r0 = rules0.optJSONObject(i);
                    if (r0 != null) r0.remove("_prowl_custom");
                }
            }
            rewriteJsdelivrUrls(root);
            ensureDirectDomainResolver(root);
            // 连通性检查类域名统一走直连+本地解析（类处理，
            // 不逐域名适配）：connectivitycheck/generate_204
            // 检查失败时系统判定网络未验证，Play 商店会一直
            // 「等待中」不下载。真机证据：connectivitycheck
            // 多条连接下行 0 B 反复断开、play-fe 最大 110 KB、
            // 无 MB 级下载连接。主流 Clash fake-ip-filter 同样
            // 把 connectivitycheck 排除出 FakeIP 走真实解析。
            // 只限检查类主机，www.gstatic.com 测速不在内。
            try {
                JSONArray ccDomains = new JSONArray()
                        .put("connectivitycheck.gstatic.com")
                        .put("connectivitycheck.android.com")
                        .put("captive.apple.com")
                        .put("www.msftconnecttest.com")
                        .put("ipv6.msftconnecttest.com")
                        .put("detectportal.firefox.com");
                JSONObject rtCc = root.optJSONObject("route");
                if (rtCc != null) {
                    ensureDirect(root);
                    JSONArray rulesCc = rtCc.optJSONArray("rules");
                    if (rulesCc == null) {
                        rulesCc = new JSONArray();
                        rtCc.put("rules", rulesCc);
                    }
                    boolean existsCc = false;
                    for (int i = 0; i < rulesCc.length(); i++) {
                        JSONObject r = rulesCc.optJSONObject(i);
                        if (r != null && r.toString().contains(
                                "connectivitycheck.gstatic.com")) {
                            existsCc = true;
                            break;
                        }
                    }
                    if (!existsCc) {
                        JSONObject cc = new JSONObject();
                        cc.put("domain", ccDomains);
                        cc.put("outbound", "direct");
                        int at = 0;
                        for (int i = 0; i < rulesCc.length(); i++) {
                            JSONObject r = rulesCc.optJSONObject(i);
                            String act = r == null ? ""
                                    : r.optString("action");
                            if ("sniff".equals(act)
                                    || "hijack-dns".equals(act)
                                    || "resolve".equals(act)) at = i + 1;
                        }
                        JSONArray mergedCc = new JSONArray();
                        for (int i = 0; i < rulesCc.length(); i++) {
                            if (i == at) mergedCc.put(cc);
                            mergedCc.put(rulesCc.opt(i));
                        }
                        if (at >= rulesCc.length()) mergedCc.put(cc);
                        rtCc.put("rules", mergedCc);
                    }
                }
                JSONObject dnsCc = root.optJSONObject("dns");
                if (dnsCc != null) {
                    String localTag = "";
                    JSONArray serversCc = dnsCc.optJSONArray("servers");
                    if (serversCc != null) {
                        for (int i = 0; i < serversCc.length(); i++) {
                            JSONObject sv = serversCc.optJSONObject(i);
                            if (sv != null && "local".equals(
                                    sv.optString("type"))) {
                                localTag = sv.optString("tag");
                                break;
                            }
                        }
                    }
                    if (!localTag.isEmpty()) {
                        JSONArray dnsRulesCc = dnsCc.optJSONArray("rules");
                        if (dnsRulesCc == null) {
                            dnsRulesCc = new JSONArray();
                            dnsCc.put("rules", dnsRulesCc);
                        }
                        boolean existsDns = false;
                        for (int i = 0; i < dnsRulesCc.length(); i++) {
                            JSONObject r = dnsRulesCc.optJSONObject(i);
                            if (r != null && r.toString().contains(
                                    "connectivitycheck.gstatic.com")) {
                                existsDns = true;
                                break;
                            }
                        }
                        if (!existsDns) {
                            JSONObject dr = new JSONObject();
                            dr.put("domain", ccDomains);
                            // 只限 A：AAAA 交回 IPv6 关态 reject，
                            // 不拿真实 v6 却无 v6 路由空等
                            dr.put("query_type",
                                    new JSONArray().put("A"));
                            dr.put("server", localTag);
                            JSONArray mergedDns = new JSONArray();
                            mergedDns.put(dr);
                            for (int i = 0; i < dnsRulesCc.length(); i++) {
                                mergedDns.put(dnsRulesCc.opt(i));
                            }
                            dnsCc.put("rules", mergedDns);
                        }
                    }
                }
            } catch (Exception ignored) { }
            // 更新通道不依赖分流模式：本应用访问 github 域名
            // 一律经代理入口（直连模式下检查/下载更新也走代理，
            // 不被直连模式拖死）；只限本包+github 域名，
            // 用户其他流量与自定义规则不受影响。无 selector
            // （纯直连配置）跳过，更新走镜像兜底。
            try {
                String entry = "";
                JSONArray outs0 = root.optJSONArray("outbounds");
                if (outs0 != null) {
                    for (int i = 0; i < outs0.length(); i++) {
                        JSONObject o = outs0.optJSONObject(i);
                        if (o != null && "selector".equals(
                                o.optString("type"))) {
                            entry = o.optString("tag");
                            break;
                        }
                    }
                }
                JSONObject rt = root.optJSONObject("route");
                if (!entry.isEmpty() && rt != null) {
                    JSONArray rules = rt.optJSONArray("rules");
                    if (rules == null) {
                        rules = new JSONArray();
                        rt.put("rules", rules);
                    }
                    boolean exists = false;
                    for (int i = 0; i < rules.length(); i++) {
                        JSONObject r = rules.optJSONObject(i);
                        if (r != null && r.toString().contains(
                                c.getPackageName())
                                && r.toString().contains("github.com")) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        JSONObject upd = new JSONObject();
                        upd.put("package_name",
                                new JSONArray().put(
                                        c.getPackageName()));
                        upd.put("domain_suffix", new JSONArray()
                                .put("github.com")
                                .put("githubusercontent.com")
                                .put("githubassets.com"));
                        upd.put("outbound", entry);
                        int at = 0;
                        while (at < rules.length()) {
                            JSONObject r = rules.optJSONObject(at);
                            String act = r == null ? ""
                                    : r.optString("action");
                            if ("sniff".equals(act)
                                    || "hijack-dns".equals(act)
                                    || "resolve".equals(act)) at++;
                            else break;
                        }
                        JSONArray merged = new JSONArray();
                        for (int i = 0; i < at; i++) {
                            merged.put(rules.opt(i));
                        }
                        merged.put(upd);
                        for (int i = at; i < rules.length(); i++) {
                            merged.put(rules.opt(i));
                        }
                        rt.put("rules", merged);
                    }
                }
            } catch (Exception ignored) { }
            // 规则集改壳子托管下载（RuleSets）：运行副本远程
            // rule_set 本地化为 local 文件，不再给 libbox 注入
            // 下载解析器（download-dns/http_client 那条路真机
            // 反复失败，v0.25 退役）。
            ensureSharedCache(root);
            // selector default 指向不存在的成员（如关掉地区分组后
            // 入口 default 还指着地区组）修正为首个成员，保启动。
            JSONArray outs = root.optJSONArray("outbounds");
            if (outs != null) {
                for (int i = 0; i < outs.length(); i++) {
                    JSONObject o = outs.optJSONObject(i);
                    if (o == null
                            || !"selector".equals(o.optString("type"))) {
                        continue;
                    }
                    JSONArray members = o.optJSONArray("outbounds");
                    String def = o.optString("default");
                    if (members == null || members.length() == 0) {
                        o.remove("default");
                        continue;
                    }
                    boolean ok = false;
                    for (int j = 0; j < members.length(); j++) {
                        if (def.equals(members.optString(j))) ok = true;
                    }
                    if (!ok) o.put("default", members.optString(0));
                }
            }
        } catch (Exception ignored) { }
        if (Prefs.mode(c) == 0) promoteSmartBaseline(root);
        pruneUnreferencedRuleSets(root);
        cleanEmptyDirectDetours(root);
        return root.toString();
    }

    // v0.33 地区组已停生成（FlClash 默认也没有）：单菜单
    // 自动选择+DIRECT+真实节点，不再注入地区 selector。

    private static String displayCacheContent;
    private static boolean displayCacheRegion;
    private static List<Group> displayCacheGroups;

    /** 内部全部分组（入口/自动/服务组）：只供选择/出口解析，
     *  首页不平铺。v0.33 起不再注入地区组。按内容实例缓存。 */
    static synchronized List<Group> displayGroups(
            Context c, String content) {
        content = effectiveContent(c, content);
        if (content == displayCacheContent
                && displayCacheGroups != null) {
            return displayCacheGroups;
        }
        List<Group> groups = parseGroups(content);
        displayCacheContent = content;
        displayCacheRegion = false;
        displayCacheGroups = groups;
        return groups;
    }

    /**
     * 首页单菜单（v0.33）：只一个「节点选择」菜单，成员
     * 自动选择 + DIRECT + 全部真实节点，每节点只一次。
     * 地区组/服务组/自动组不再平铺成独立菜单（节点在多组
     * 重复、排版变形是真机大 bug）。原样模式订阅自带地区组
     * 也不平铺，只取入口与真实节点，不删原配置内容。
     * selected 入参为入口当前选中（内核回推优先），指向已
     * 不存在成员（旧地区组）时修正到自动选择。
     */
    static Group menuGroup(Context c, String content,
                           String entrySelected,
                           java.util.Map<String, String> selectedByTag) {
        String effective = effectiveContent(c, content);
        if (effective == null) return null;
        try {
            JSONObject root = new JSONObject(effective);
            JSONArray outs = root.optJSONArray("outbounds");
            if (outs == null) return null;
            java.util.Map<String, JSONObject> byTag =
                    new java.util.LinkedHashMap<>();
            JSONObject entry = null;
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null) continue;
                byTag.put(o.optString("tag"), o);
                if (entry == null
                        && "selector".equals(o.optString("type"))) {
                    entry = o;
                }
            }
            if (entry == null) return null;
            // 自动组：优先 tag=自动选择，其次入口成员里的 urltest
            String autoTag = "";
            if (byTag.containsKey("自动选择")) {
                autoTag = "自动选择";
            } else {
                JSONArray members = entry.optJSONArray("outbounds");
                if (members != null) {
                    for (int i = 0; i < members.length(); i++) {
                        JSONObject o = byTag.get(members.optString(i));
                        if (o != null && "urltest".equals(
                                o.optString("type"))) {
                            autoTag = o.optString("tag");
                            break;
                        }
                    }
                }
            }
            String directTag = "";
            for (JSONObject o : byTag.values()) {
                if ("direct".equals(o.optString("type"))) {
                    directTag = o.optString("tag");
                    break;
                }
            }
            Group menu = new Group();
            menu.tag = entry.optString("tag");
            menu.type = "selector";
            menu.autoTag = autoTag;
            java.util.Set<String> seen = new java.util.HashSet<>();
            if (!autoTag.isEmpty() && seen.add(autoTag)) {
                JSONObject auto = byTag.get(autoTag);
                menu.items.add(new String[]{autoTag,
                        auto == null ? "selector"
                                : auto.optString("type")});
                String sel = selectedByTag == null ? null
                        : selectedByTag.get(autoTag);
                if (sel == null || sel.isEmpty()) {
                    sel = auto == null ? ""
                            : auto.optString("default");
                }
                menu.autoSelected = sel == null ? "" : sel;
            }
            if (!directTag.isEmpty() && seen.add(directTag)) {
                menu.items.add(new String[]{directTag, "direct"});
            }
            for (JSONObject o : byTag.values()) {
                String type = o.optString("type");
                if ("selector".equals(type) || "urltest".equals(type)
                        || "direct".equals(type) || "block".equals(type)
                        || "dns".equals(type)) continue;
                String tag = o.optString("tag");
                if (tag.isEmpty() || o.optString("server").isEmpty()
                        || isInfoTag(tag) || !seen.add(tag)) continue;
                menu.items.add(new String[]{tag, type});
            }
            if (menu.items.isEmpty()) return null;
            String selected = entrySelected;
            if (selected == null || selected.isEmpty()) {
                selected = entry.optString("default");
            }
            boolean valid = false;
            for (String[] item : menu.items) {
                if (item[0].equals(selected)) valid = true;
            }
            if (!valid) {
                selected = !autoTag.isEmpty() ? autoTag
                        : menu.items.get(0)[0];
            }
            menu.selected = selected;
            return menu;
        } catch (Exception e) {
            return null;
        }
    }

    /** 组成员递归展开到叶子（节点/direct），嵌套防循环去重。 */
    private static void expandMembers(
            Group g, java.util.Map<String, Group> byTag,
            java.util.List<String> out,
            java.util.Set<String> seenGroups) {
        if (g == null || !seenGroups.add(g.tag)) return;
        for (String[] item : g.items) {
            Group child = byTag.get(item[0]);
            if (child != null) {
                expandMembers(child, byTag, out, seenGroups);
            } else if (!out.contains(item[0])) {
                out.add(item[0]);
            }
        }
    }

    /**
     * 测速清单：全部真实节点 + direct 各一次（不按组重复收集），
     * 另带壳管理组标记：[tag,"auto",成员...] 整轮后选最低、
     * [tag,"fallback",成员...] 当前失效切下一个可用、
     * [tag,"urltest"] 原样内核 urltest 组派发重选。
     */
    static java.util.List<String[]> testItems(Context c,
                                              String content) {
        java.util.List<String[]> out = new ArrayList<>();
        String effective = effectiveContent(c, content);
        if (effective == null) return out;
        try {
            JSONObject root = new JSONObject(effective);
            JSONArray outs = root.optJSONArray("outbounds");
            if (outs == null) return out;
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null) continue;
                String type = o.optString("type");
                String tag = o.optString("tag");
                if (tag.isEmpty() || !seen.add(tag)) continue;
                if ("selector".equals(type) || "urltest".equals(type)
                        || "block".equals(type) || "dns".equals(type)) {
                    continue;
                }
                if (!"direct".equals(type)
                        && (o.optString("server").isEmpty()
                                || isInfoTag(tag))) {
                    continue;
                }
                out.add(new String[]{tag, type});
            }
            List<Group> groups = parseGroups(effective);
            java.util.Map<String, Group> byTag =
                    new java.util.HashMap<>();
            for (Group g : groups) byTag.put(g.tag, g);
            for (Group g : groups) {
                if ("urltest".equals(g.type)) {
                    out.add(new String[]{g.tag, "urltest"});
                } else if ("urltest".equals(g.kind)
                        || "fallback".equals(g.kind)) {
                    // 嵌套组引用递归展开到真实节点，防循环
                    java.util.List<String> leaves = new ArrayList<>();
                    expandMembers(g, byTag, leaves,
                            new java.util.HashSet<>());
                    String[] marker = new String[leaves.size() + 2];
                    marker[0] = g.tag;
                    marker[1] = "fallback".equals(g.kind)
                            ? "fallback" : "auto";
                    for (int i = 0; i < leaves.size(); i++) {
                        marker[i + 2] = leaves.get(i);
                    }
                    out.add(marker);
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    /**
     * 入口组自动判定（结构识别，不按名字）：route.final 指向的组
     * 优先；其次被规则引用最多、成员最全的 selector；其次首个
     * selector；再其次首个分组。未知组名原样显示不丢组。
     */
    static String entryTag(String effective) {
        if (effective == null) return "";
        try {
            JSONObject root = new JSONObject(effective);
            List<Group> groups = parseGroups(effective);
            JSONObject route = root.optJSONObject("route");
            String fin = route == null ? "" : route.optString("final");
            for (Group g : groups) {
                if (g.tag.equals(fin)) return g.tag;
            }
            java.util.Map<String, Integer> refs =
                    new java.util.HashMap<>();
            JSONArray rules = route == null ? null
                    : route.optJSONArray("rules");
            if (rules != null) {
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject r = rules.optJSONObject(i);
                    if (r == null) continue;
                    String ob = r.optString("outbound");
                    if (!ob.isEmpty()) refs.merge(ob, 1, Integer::sum);
                }
            }
            Group best = null;
            long bestScore = -1;
            for (Group g : groups) {
                if (!"selector".equals(g.type) || g.internal) continue;
                long score = refs.getOrDefault(g.tag, 0) * 100000L
                        + g.items.size();
                if (score > bestScore) {
                    bestScore = score;
                    best = g;
                }
            }
            if (best != null) return best.tag;
            for (Group g : groups) {
                if ("selector".equals(g.type)) return g.tag;
            }
            return groups.isEmpty() ? "" : groups.get(0).tag;
        } catch (Exception e) {
            return "";
        }
    }

    static void migrateLegacyDns(JSONObject root) throws Exception {
        migrateLegacy(root);
        JSONObject dns = root.optJSONObject("dns");
        if (dns == null) return;
        dns.remove("independent_cache");
        JSONObject fakeip = dns.optJSONObject("fakeip");
        if (fakeip != null) dns.remove("fakeip");
        JSONArray servers = dns.optJSONArray("servers");
        if (servers == null) servers = new JSONArray();
        boolean hasFakeipServer = false;
        for (int i = 0; i < servers.length(); i++) {
            JSONObject sv = servers.optJSONObject(i);
            if (sv == null) continue;
            if ("fakeip".equals(sv.optString("type"))) hasFakeipServer = true;
            String type = sv.optString("type");
            if (!type.isEmpty() && !"legacy".equals(type)) continue;
            String address = sv.optString("address").trim();
            sv.remove("address");
            sv.remove("type");
            // 旧字段改名/上移
            String resolver = sv.optString("address_resolver");
            sv.remove("address_resolver");
            String addrStrategy = sv.optString("address_strategy");
            sv.remove("address_strategy");
            if (!resolver.isEmpty()) {
                if (addrStrategy.isEmpty()) {
                    sv.put("domain_resolver", resolver);
                } else {
                    JSONObject dr = new JSONObject();
                    dr.put("server", resolver);
                    dr.put("strategy", addrStrategy);
                    sv.put("domain_resolver", dr);
                }
            }
            String strategy = sv.optString("strategy");
            if (!strategy.isEmpty()) {
                sv.remove("strategy");
                if (!dns.has("strategy")) dns.put("strategy", strategy);
            }
            if (sv.has("client_subnet")) {
                Object cs = sv.opt("client_subnet");
                sv.remove("client_subnet");
                if (!dns.has("client_subnet")) dns.put("client_subnet", cs);
            }
            migrateDnsAddress(sv, address, fakeip);
            if ("fakeip".equals(sv.optString("type"))) hasFakeipServer = true;
        }
        if (fakeip != null && fakeip.optBoolean("enabled", true)
                && !hasFakeipServer) {
            JSONObject sv = new JSONObject();
            sv.put("type", "fakeip");
            sv.put("tag", "fakeip");
            if (fakeip.has("inet4_range")) {
                sv.put("inet4_range", fakeip.opt("inet4_range"));
            }
            if (fakeip.has("inet6_range")) {
                sv.put("inet6_range", fakeip.opt("inet6_range"));
            }
            servers.put(sv);
        }
        if (servers.length() > 0) dns.put("servers", servers);
    }

/**
     * 旧格式全量迁移（sing-box 1.13/1.14 已移除字段）：
     * inbound sniff/domain_strategy 等 -> route rule actions；
     * tun inet4/6 地址合并；dns/block 特殊出口 -> rule actions；
     * outbound domain_strategy -> domain_resolver；
     * direct override -> route-options；rule_set download_detour
     * -> http_client；cache store_rdrc -> store_dns。
     * 导入与运行时都过，幂等。
     */
    private static void migrateLegacy(JSONObject root) throws Exception {
        JSONArray newRules = new JSONArray();
        // ---- inbounds ----
        JSONArray ins = root.optJSONArray("inbounds");
        if (ins != null) {
            for (int i = 0; i < ins.length(); i++) {
                JSONObject in = ins.optJSONObject(i);
                if (in == null) continue;
                boolean sniff = in.optBoolean("sniff");
                Object sniffTimeout = in.opt("sniff_timeout");
                String domainStrategy = in.optString("domain_strategy");
                boolean udpUnmap = in.optBoolean(
                        "udp_disable_domain_unmapping");
                boolean legacy = in.has("sniff")
                        || in.has("sniff_override_destination")
                        || in.has("sniff_timeout")
                        || in.has("domain_strategy")
                        || in.has("udp_disable_domain_unmapping");
                in.remove("sniff");
                in.remove("sniff_override_destination");
                in.remove("sniff_timeout");
                in.remove("domain_strategy");
                in.remove("udp_disable_domain_unmapping");
                in.remove("proxy_protocol");
                in.remove("proxy_protocol_accept_no_header");
                if ("tun".equals(in.optString("type"))) {
                    mergeTunField(in, "inet4_address", "inet6_address",
                            "address");
                    mergeTunField(in, "inet4_route_address",
                            "inet6_route_address", "route_address");
                    mergeTunField(in, "inet4_route_exclude_address",
                            "inet6_route_exclude_address",
                            "route_exclude_address");
                    in.remove("gso");
                }
                if (!legacy) continue;
                String tag = in.optString("tag");
                if (tag.isEmpty()) {
                    tag = "legacy-in-" + i;
                    in.put("tag", tag);
                }
                if (!domainStrategy.isEmpty()) {
                    JSONObject r = new JSONObject();
                    r.put("inbound", tag);
                    r.put("action", "resolve");
                    r.put("strategy", domainStrategy);
                    newRules.put(r);
                }
                if (sniff) {
                    JSONObject r = new JSONObject();
                    r.put("inbound", tag);
                    r.put("action", "sniff");
                    if (sniffTimeout != null) r.put("timeout", sniffTimeout);
                    newRules.put(r);
                }
                if (udpUnmap) {
                    JSONObject r = new JSONObject();
                    r.put("inbound", tag);
                    r.put("action", "route-options");
                    r.put("udp_disable_domain_unmapping", true);
                    newRules.put(r);
                }
            }
        }
        // ---- outbounds ----
        JSONArray outs = root.optJSONArray("outbounds");
        java.util.Set<String> dnsTags = new java.util.HashSet<>();
        java.util.Set<String> blockTags = new java.util.HashSet<>();
        if (outs != null) {
            JSONArray keep = new JSONArray();
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o == null) { keep.put(outs.opt(i)); continue; }
                String type = o.optString("type");
                if ("dns".equals(type)) {
                    dnsTags.add(o.optString("tag"));
                    continue;
                }
                if ("block".equals(type)) {
                    blockTags.add(o.optString("tag"));
                    continue;
                }
                // outbound 上的 legacy inbound 字段一并清
                o.remove("sniff");
                o.remove("sniff_override_destination");
                o.remove("sniff_timeout");
                o.remove("udp_disable_domain_unmapping");
                String ds = o.optString("domain_strategy");
                o.remove("domain_strategy");
                if (!ds.isEmpty() && !o.optString("server").isEmpty()) {
                    Object dr = o.opt("domain_resolver");
                    JSONObject resolver;
                    if (dr instanceof JSONObject) {
                        resolver = (JSONObject) dr;
                    } else {
                        resolver = new JSONObject();
                        String server = dr instanceof String
                                && !((String) dr).isEmpty()
                                ? (String) dr : dnsServerTag(root);
                        resolver.put("server", server);
                    }
                    if (!resolver.has("strategy")) {
                        resolver.put("strategy", ds);
                    }
                    o.put("domain_resolver", resolver);
                }
                if ("direct".equals(type)
                        && (o.has("override_address")
                                || o.has("override_port"))) {
                    JSONObject r = new JSONObject();
                    r.put("action", "route-options");
                    if (o.has("override_address")) {
                        r.put("override_address",
                                o.opt("override_address"));
                    }
                    if (o.has("override_port")) {
                        r.put("override_port", o.opt("override_port"));
                    }
                    o.remove("override_address");
                    o.remove("override_port");
                    o.remove("proxy_protocol");
                    // 仅当 direct 是最终出口时全局 route-options
                    // 才等价；否则丢弃旧字段保启动，日志留痕。
                    JSONObject route0 = root.optJSONObject("route");
                    if (route0 != null && o.optString("tag").equals(
                            route0.optString("final"))) {
                        newRules.put(r);
                    } else {
                        Box.appendLog("legacy direct override dropped: "
                                + o.optString("tag"));
                    }
                }
                keep.put(o);
            }
            // 组引用清掉 dns/block 特殊出口
            if (!dnsTags.isEmpty() || !blockTags.isEmpty()) {
                for (int i = 0; i < keep.length(); i++) {
                    JSONObject o = keep.optJSONObject(i);
                    if (o == null) continue;
                    JSONArray members = o.optJSONArray("outbounds");
                    if (members != null) {
                        JSONArray fixed = new JSONArray();
                        for (int j = 0; j < members.length(); j++) {
                            String t = members.optString(j);
                            if (!dnsTags.contains(t)
                                    && !blockTags.contains(t)) {
                                fixed.put(t);
                            }
                        }
                        o.put("outbounds", fixed);
                    }
                    if (dnsTags.contains(o.optString("default"))
                            || blockTags.contains(o.optString("default"))) {
                        o.remove("default");
                    }
                }
            }
            root.put("outbounds", keep);
        }
        // ---- route rules: dns/block 出口改 action，新规则置顶 ----
        JSONObject route = root.optJSONObject("route");
        if (route == null && newRules.length() > 0) {
            route = new JSONObject();
            root.put("route", route);
        }
        if (route != null) {
            JSONArray rules = route.optJSONArray("rules");
            if (rules == null) rules = new JSONArray();
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r == null) continue;
                String ob = r.optString("outbound");
                if (dnsTags.contains(ob)) {
                    r.remove("outbound");
                    r.put("action", "hijack-dns");
                } else if (blockTags.contains(ob)) {
                    r.remove("outbound");
                    r.put("action", "reject");
                }
            }
            if (newRules.length() > 0) {
                JSONArray merged = new JSONArray();
                for (int i = 0; i < newRules.length(); i++) {
                    merged.put(newRules.opt(i));
                }
                for (int i = 0; i < rules.length(); i++) {
                    merged.put(rules.opt(i));
                }
                route.put("rules", merged);
            }
            if (dnsTags.contains(route.optString("final"))
                    || blockTags.contains(route.optString("final"))) {
                route.remove("final");
            }
            // 缺 default_domain_resolver 是 1.14 移除项警告，补上
            if (!route.has("default_domain_resolver")
                    && root.optJSONObject("dns") != null) {
                route.put("default_domain_resolver", dnsServerTag(root));
            }
            // rule_set download_detour -> http_client
            JSONArray sets = route.optJSONArray("rule_set");
            if (sets != null) {
                for (int i = 0; i < sets.length(); i++) {
                    JSONObject rs = sets.optJSONObject(i);
                    if (rs == null || !rs.has("download_detour")) continue;
                    String detour = rs.optString("download_detour");
                    rs.remove("download_detour");
                    if (!detour.isEmpty() && !rs.has("http_client")) {
                        String clientTag = "legacy-download-" + detour;
                        JSONArray clients = root.optJSONArray(
                                "http_clients");
                        if (clients == null) {
                            clients = new JSONArray();
                            root.put("http_clients", clients);
                        }
                        boolean exists = false;
                        for (int j = 0; j < clients.length(); j++) {
                            JSONObject cl = clients.optJSONObject(j);
                            if (cl != null && clientTag.equals(
                                    cl.optString("tag"))) exists = true;
                        }
                        if (!exists) {
                            JSONObject cl = new JSONObject();
                            cl.put("tag", clientTag);
                            cl.put("detour", detour);
                            clients.put(cl);
                        }
                        rs.put("http_client", clientTag);
                    }
                }
            }
        }
        // ---- experimental cache_file store_rdrc -> store_dns ----
        JSONObject exp = root.optJSONObject("experimental");
        if (exp != null) {
            JSONObject cache = exp.optJSONObject("cache_file");
            if (cache != null && cache.has("store_rdrc")) {
                if (!cache.has("store_dns")) {
                    cache.put("store_dns", cache.opt("store_rdrc"));
                }
                cache.remove("store_rdrc");
            }
            JSONObject clash = exp.optJSONObject("clash_api");
            if (clash != null && clash.has("store_rdrc")) {
                clash.remove("store_rdrc");
            }
        }
    }

    private static void mergeTunField(JSONObject in, String v4, String v6,
                                      String target) throws Exception {
        if (!in.has(v4) && !in.has(v6)) return;
        JSONArray merged = new JSONArray();
        JSONArray existing = in.optJSONArray(target);
        if (existing != null) {
            for (int i = 0; i < existing.length(); i++) {
                merged.put(existing.opt(i));
            }
        } else if (in.has(target)) {
            merged.put(in.opt(target));
        }
        for (String key : new String[]{v4, v6}) {
            JSONArray arr = in.optJSONArray(key);
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    merged.put(arr.opt(i));
                }
            } else if (in.has(key)) {
                merged.put(in.opt(key));
            }
            in.remove(key);
        }
        in.put(target, merged);
    }

    /** domain_resolver 用的 DNS server tag：dns.final/首个/local。 */
    private static String dnsServerTag(JSONObject root) throws Exception {
        JSONObject dns = root.optJSONObject("dns");
        if (dns != null) {
            String fin = dns.optString("final");
            if (!fin.isEmpty()) return fin;
            JSONArray servers = dns.optJSONArray("servers");
            if (servers != null) {
                for (int i = 0; i < servers.length(); i++) {
                    JSONObject sv = servers.optJSONObject(i);
                    if (sv != null && !sv.optString("tag").isEmpty()) {
                        return sv.optString("tag");
                    }
                }
            }
        }
        // 无 DNS 配置：补 local server 供 resolver 引用
        if (dns == null) {
            dns = new JSONObject();
            root.put("dns", dns);
        }
        JSONArray servers = dns.optJSONArray("servers");
        if (servers == null) {
            servers = new JSONArray();
            dns.put("servers", servers);
        }
        JSONObject local = new JSONObject();
        local.put("type", "local");
        local.put("tag", "local");
        servers.put(local);
        return "local";
    }

    private static void migrateDnsAddress(JSONObject sv, String address,
                                          JSONObject fakeip) throws Exception {
        String a = address == null ? "" : address.trim();
        if (a.isEmpty() || "local".equals(a)) {
            sv.put("type", "local");
            return;
        }
        if ("fakeip".equals(a)) {
            sv.put("type", "fakeip");
            if (fakeip != null) {
                if (fakeip.has("inet4_range")) {
                    sv.put("inet4_range", fakeip.opt("inet4_range"));
                }
                if (fakeip.has("inet6_range")) {
                    sv.put("inet6_range", fakeip.opt("inet6_range"));
                }
            }
            return;
        }
        if (a.startsWith("rcode://")) {
            // 无等价新类型：hosts 空表近似空响应，不拖垮导入
            sv.put("type", "hosts");
            sv.remove("detour");
            sv.remove("domain_resolver");
            return;
        }
        if (a.equals("dhcp") || a.startsWith("dhcp://")) {
            sv.put("type", "dhcp");
            String iface = a.startsWith("dhcp://") ? a.substring(7) : "";
            if (!iface.isEmpty() && !"auto".equals(iface)) {
                sv.put("interface", iface);
            }
            return;
        }
        String scheme = "";
        String rest = a;
        int sep = a.indexOf("://");
        if (sep > 0) {
            scheme = a.substring(0, sep).toLowerCase();
            rest = a.substring(sep + 3);
        }
        String path = "";
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            path = rest.substring(slash);
            rest = rest.substring(0, slash);
        }
        String host = rest;
        int port = 0;
        if (rest.startsWith("[")) {
            int end = rest.indexOf(']');
            host = rest.substring(1, Math.max(1, end));
            if (end + 1 < rest.length() && rest.charAt(end + 1) == ':') {
                try { port = Integer.parseInt(rest.substring(end + 2)); }
                catch (Exception ignored) { }
            }
        } else {
            int colon = rest.lastIndexOf(':');
            if (colon > 0) {
                try {
                    port = Integer.parseInt(rest.substring(colon + 1));
                    host = rest.substring(0, colon);
                } catch (Exception ignored) { }
            }
        }
        String type;
        switch (scheme) {
            case "https": type = "https"; break;
            case "http": type = "https"; break;
            case "tls": type = "tls"; break;
            case "quic": type = "quic"; break;
            case "h3": type = "h3"; break;
            case "tcp": type = "tcp"; break;
            case "udp": default: type = "udp"; break;
        }
        sv.put("type", type);
        sv.put("server", host);
        if (port > 0) sv.put("server_port", port);
        if ("https".equals(type) || "h3".equals(type)) {
            sv.put("path", path.isEmpty() ? "/dns-query" : path);
        }
    }

    static String ensureTunInbound(String content) {
        try {
            JSONObject root = new JSONObject(content);
            root.remove("_prowl"); // Prowl 元数据不喂内核校验
            migrateLegacyDns(root);
            pruneUnreferencedRuleSets(root);
            cleanEmptyDirectDetours(root);
            ensureTun(root);
            return root.toString();
        } catch (Exception e) {
            return content;
        }
    }

    private static void ensureTun(JSONObject root) throws Exception {
        JSONArray ins = root.optJSONArray("inbounds");
        if (ins == null) {
            ins = new JSONArray();
            root.put("inbounds", ins);
        }
        for (int i = 0; i < ins.length(); i++) {
            JSONObject o = ins.optJSONObject(i);
            if (o != null && "tun".equals(o.optString("type"))) return;
        }
        JSONObject tun = new JSONObject();
        tun.put("type", "tun");
        tun.put("tag", "tun-in");
        tun.put("mtu", 9000);
        tun.put("address", new JSONArray().put("172.19.0.1/30"));
        tun.put("auto_route", true);
        tun.put("strict_route", true);
        tun.put("stack", "mixed");
        // TUN 放最前面，其余入站保留
        JSONArray merged = new JSONArray();
        merged.put(tun);
        for (int i = 0; i < ins.length(); i++) merged.put(ins.opt(i));
        root.put("inbounds", merged);
    }

    /**
     * IPv6 开关真写入运行副本（默认关=现状 TUN 只有 inet4）：
     * 关：TUN 去掉 v6 地址与 v6 路由、FakeIP 去 inet6_range、
     *     DNS 首条 reject AAAA 且 strategy=ipv4_only，不泄漏
     *     真实 AAAA（现状 FakeIP 给 AAAA 但 TUN 无 v6 路由，
     *     应用拿假 v6 只会空等回退，关态一并收干净）。
     * 开：TUN 加 fdfe:dcba:9876::1/126（VpnSvc 见 v6 地址
     *     自动加 ::/0 路由）、FakeIP inet6_range 补齐、AAAA
     *     走 FakeIP、摘掉关态的 AAAA reject 与 ipv4_only。
     * 节点域名解析两种状态都保持 ipv4_only（防 empty result，
     * 与 TUN 是否双栈无关）。原配置不动，只改运行副本。
     */
    static void applyIpv6(JSONObject root, boolean on) throws Exception {
        JSONArray ins = root.optJSONArray("inbounds");
        if (ins != null) {
            for (int i = 0; i < ins.length(); i++) {
                JSONObject in = ins.optJSONObject(i);
                if (in == null || !"tun".equals(in.optString("type"))) {
                    continue;
                }
                JSONArray addr = in.optJSONArray("address");
                JSONArray kept = new JSONArray();
                boolean has4 = false, has6 = false;
                if (addr != null) {
                    for (int j = 0; j < addr.length(); j++) {
                        String a = addr.optString(j);
                        boolean v6 = a.contains(":");
                        if (v6 && !on) continue;
                        if (v6) has6 = true; else has4 = true;
                        kept.put(a);
                    }
                }
                if (!has4) kept.put("172.19.0.1/30");
                if (on && !has6) kept.put("fdfe:dcba:9876::1/126");
                in.put("address", kept);
                if (!on) {
                    JSONArray ra = in.optJSONArray("route_address");
                    if (ra != null) {
                        JSONArray keptRa = new JSONArray();
                        for (int j = 0; j < ra.length(); j++) {
                            String a = ra.optString(j);
                            if (!a.contains(":")) keptRa.put(a);
                        }
                        if (keptRa.length() == 0) {
                            in.remove("route_address");
                        } else {
                            in.put("route_address", keptRa);
                        }
                    }
                }
            }
        }
        JSONObject dns = root.optJSONObject("dns");
        if (dns == null) return;
        java.util.Set<String> fakeTags = new java.util.HashSet<>();
        JSONArray servers = dns.optJSONArray("servers");
        if (servers != null) {
            for (int i = 0; i < servers.length(); i++) {
                JSONObject sv = servers.optJSONObject(i);
                if (sv == null
                        || !"fakeip".equals(sv.optString("type"))) {
                    continue;
                }
                fakeTags.add(sv.optString("tag"));
                if (on) {
                    if (!sv.has("inet6_range")) {
                        sv.put("inet6_range", "fc00::/18");
                    }
                } else {
                    sv.remove("inet6_range");
                }
            }
        }
        JSONArray rules = dns.optJSONArray("rules");
        JSONArray keptRules = new JSONArray();
        boolean hasAaaaReject = false;
        if (rules != null) {
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r == null) continue;
                Object qt = r.opt("query_type");
                java.util.List<String> types =
                        new java.util.ArrayList<>();
                if (qt instanceof JSONArray) {
                    JSONArray qa = (JSONArray) qt;
                    for (int j = 0; j < qa.length(); j++) {
                        types.add(qa.optString(j));
                    }
                } else if (qt instanceof String) {
                    types.add((String) qt);
                }
                boolean ours = types.size() == 1
                        && "AAAA".equals(types.get(0))
                        && "reject".equals(r.optString("action"));
                if (ours) {
                    hasAaaaReject = true;
                    if (on) continue; // 开态摘掉关态 reject
                }
                if (!on && types.contains("AAAA")) {
                    types.remove("AAAA");
                    if (types.isEmpty()) continue;
                    JSONArray qa = new JSONArray();
                    for (String t : types) qa.put(t);
                    r.put("query_type", qa);
                }
                if (on && fakeTags.contains(r.optString("server"))
                        && !types.isEmpty()
                        && !types.contains("AAAA")) {
                    JSONArray qa = new JSONArray();
                    for (String t : types) qa.put(t);
                    qa.put("AAAA");
                    r.put("query_type", qa);
                }
                keptRules.put(r);
            }
        }
        if (!on && !hasAaaaReject) {
            JSONObject rej = new JSONObject();
            rej.put("query_type", new JSONArray().put("AAAA"));
            rej.put("action", "reject");
            JSONArray withRej = new JSONArray();
            withRej.put(rej);
            for (int i = 0; i < keptRules.length(); i++) {
                withRej.put(keptRules.opt(i));
            }
            keptRules = withRej;
        }
        dns.put("rules", keptRules);
        if (on) {
            if ("ipv4_only".equals(dns.optString("strategy"))) {
                dns.remove("strategy");
            }
        } else {
            dns.put("strategy", "ipv4_only");
        }
    }

    /** 配置是否有 tun 入站。 */
    static boolean hasTunInbound(String content) {
        try {
            JSONArray ins = new JSONObject(content).optJSONArray("inbounds");
            if (ins == null) return false;
            for (int i = 0; i < ins.length(); i++) {
                JSONObject o = ins.optJSONObject(i);
                if (o != null && "tun".equals(o.optString("type"))) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    // ---- 开关真生效：生成配置变换 ----

    private static boolean ruleTextContains(JSONObject r, String needle) {
        return r.toString().toLowerCase().contains(needle);
    }

    /** 配置里是否存在绕过大陆类直连规则（cn 规则集/geosite 直连）。 */
    static boolean hasBypassRule(String content) {
        for (RuleRow row : parseRules(content)) {
            String t = row.raw.toString().toLowerCase();
            if ((t.contains("geosite-cn") || t.contains("\"cn\"")
                    || t.contains("geoip-cn") || t.contains("cn-ip")
                    || t.contains("category-cn"))
                    && "direct".equals(row.outbound)) return true;
        }
        return false;
    }

    /** 配置里是否存在广告屏蔽规则（ads 规则集 -> reject/block）。 */
    static boolean hasAdBlockRule(String content) {
        for (RuleRow row : parseRules(content)) {
            String t = row.raw.toString().toLowerCase();
            if ((t.contains("ads") || t.contains("adblock")
                    || t.contains("anti-ad"))
                    && ("reject".equals(row.outbound)
                        || "block".equals(row.outbound)
                        || t.contains("\"action\":\"reject\""))) return true;
        }
        return false;
    }

    /** 注入官方远程 rule-set + 路由规则（只改运行副本）。
     *  下载走当前代理组（http_clients detour），cache_file 缓存。 */
    private static void injectRuleSet(JSONObject root, JSONObject route,
                                      String content, boolean bypass)
            throws Exception {
        String proxyGroup = "";
        for (Group g : parseGroups(content)) {
            if ("selector".equals(g.type)) { proxyGroup = g.tag; break; }
        }
        if (proxyGroup.isEmpty()) {
            String fin = route.optString("final");
            if (!fin.isEmpty() && !"direct".equals(fin)) proxyGroup = fin;
        }
        if (!proxyGroup.isEmpty()) {
            JSONArray clients = root.optJSONArray("http_clients");
            if (clients == null) {
                clients = new JSONArray();
                root.put("http_clients", clients);
            }
            boolean hasClient = false;
            for (int i = 0; i < clients.length(); i++) {
                JSONObject cl = clients.optJSONObject(i);
                if (cl != null && "proxy-download".equals(cl.optString("tag"))) {
                    hasClient = true;
                }
            }
            if (!hasClient) {
                JSONObject client = new JSONObject();
                client.put("tag", "proxy-download");
                client.put("detour", proxyGroup);
                client.put("connect_timeout", "10s");
                clients.put(client);
            }
        }
        JSONObject exp = root.optJSONObject("experimental");
        if (exp == null) {
            exp = new JSONObject();
            root.put("experimental", exp);
        }
        JSONObject cache = exp.optJSONObject("cache_file");
        if (cache == null) {
            cache = new JSONObject();
            exp.put("cache_file", cache);
        }
        cache.put("enabled", true);

        JSONArray ruleSets = route.optJSONArray("rule_set");
        if (ruleSets == null) {
            ruleSets = new JSONArray();
            route.put("rule_set", ruleSets);
        }
        String[][] sets = bypass
                ? new String[][]{
                        {"geosite-cn", "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-cn.srs"},
                        {"geoip-cn", "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-cn.srs"}}
                : new String[][]{
                        {"category-ads-all", "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-category-ads-all.srs"}};
        for (String[] set : sets) {
            boolean exists = false;
            for (int i = 0; i < ruleSets.length(); i++) {
                JSONObject rs = ruleSets.optJSONObject(i);
                if (rs != null && set[0].equals(rs.optString("tag"))) {
                    exists = true;
                }
            }
            if (!exists) {
                JSONObject rs = new JSONObject();
                rs.put("type", "remote");
                rs.put("tag", set[0]);
                rs.put("format", "binary");
                rs.put("url", set[1]);
                if (!proxyGroup.isEmpty()) {
                    rs.put("http_client", "proxy-download");
                }
                rs.put("update_interval", "1d");
                ruleSets.put(rs);
            }
        }
        JSONObject rule = new JSONObject();
        JSONArray bypassRules = null;
        if (bypass) {
            ensureDirect(root);
            bypassRules = bypassCnRules();
        } else {
            rule.put("rule_set", "category-ads-all");
            rule.put("action", "reject");
        }
        JSONArray rules = route.optJSONArray("rules");
        if (rules == null) {
            rules = new JSONArray();
            route.put("rules", rules);
        }
        // 插在 sniff/hijack-dns/resolve 动作规则之后、其余规则之前
        int insertAt = 0;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            String act = r == null ? "" : r.optString("action");
            if ("sniff".equals(act) || "hijack-dns".equals(act)
                    || "resolve".equals(act)) {
                insertAt = i + 1;
            }
        }
        JSONArray merged = new JSONArray();
        for (int i = 0; i < rules.length(); i++) {
            if (i == insertAt) {
                if (bypassRules != null) {
                    for (int j = 0; j < bypassRules.length(); j++) {
                        merged.put(bypassRules.opt(j));
                    }
                } else {
                    merged.put(rule);
                }
            }
            merged.put(rules.opt(i));
        }
        if (insertAt >= rules.length()) {
            if (bypassRules != null) {
                for (int j = 0; j < bypassRules.length(); j++) {
                    merged.put(bypassRules.opt(j));
                }
            } else {
                merged.put(rule);
            }
        }
        route.put("rules", merged);
    }


    static final String AWA_URL = "https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/Filters/AWAvenue-Ads-Rule-Singbox.json";
    private static void injectAwa(JSONObject root, JSONObject route) {
        try {
            JSONArray sets = route.optJSONArray("rule_set");
            if (sets == null) { sets = new JSONArray(); route.put("rule_set", sets); }
            boolean has = false;
            for (int i = 0; i < sets.length(); i++) {
                JSONObject d = sets.optJSONObject(i);
                if (d != null && "awa-ads".equals(d.optString("tag"))) has = true;
            }
            if (!has) sets.put(new JSONObject().put("type", "remote").put("tag", "awa-ads")
                    .put("format", "source").put("url", AWA_URL).put("update_interval", "1d"));
            JSONArray rules = route.optJSONArray("rules");
            if (rules == null) { rules = new JSONArray(); route.put("rules", rules); }
            rules.put(new JSONObject().put("rule_set", "awa-ads").put("action", "reject"));
            JSONObject dns = root.optJSONObject("dns");
            if (dns != null) {
                JSONArray dr = dns.optJSONArray("rules");
                if (dr == null) { dr = new JSONArray(); dns.put("rules", dr); }
                JSONArray nd = new JSONArray();
                nd.put(new JSONObject().put("rule_set", "awa-ads").put("action", "reject").put("no_drop", true));
                for (int i = 0; i < dr.length(); i++) nd.put(dr.opt(i));
                dns.put("rules", nd);
            }
        } catch (Exception ignored) {}
    }

    /**
     * Clash rule-provider 注入（v0.51）：转换落盘的 source
     * 规则集以 local 引用进运行配置，RULE-SET 规则追加在
     * 现有规则之后（自定义/预置优先，provider 兜底分流）。
     * 本地文件不存在的集跳过，不生成指向空气的引用。
     */
    private static void injectClashRuleSets(Context c,
                                            JSONObject root,
                                            JSONObject route,
                                            JSONObject meta) {
        try {
            if (meta == null) return;
            JSONArray providers =
                    meta.optJSONArray("clashRuleProviders");
            JSONArray clashRules = meta.optJSONArray("clashRules");
            if (providers == null || clashRules == null) return;
            JSONArray sets = route.optJSONArray("rule_set");
            if (sets == null) {
                sets = new JSONArray();
                route.put("rule_set", sets);
            }
            java.util.Set<String> haveSets =
                    new java.util.HashSet<>();
            for (int i = 0; i < sets.length(); i++) {
                JSONObject d = sets.optJSONObject(i);
                if (d != null) haveSets.add(d.optString("tag"));
            }
            java.util.Set<String> addedSets =
                    new java.util.HashSet<>();
            for (int i = 0; i < providers.length(); i++) {
                JSONObject p = providers.optJSONObject(i);
                if (p == null) continue;
                String tag = p.optString("set");
                java.io.File f = ClashProviders.convertedFile(
                        c.getFilesDir(), p.optString("file"));
                if (tag.isEmpty() || !f.isFile()) continue;
                addedSets.add(tag);
                if (haveSets.contains(tag)) continue;
                JSONObject rs = new JSONObject();
                rs.put("type", "local");
                rs.put("tag", tag);
                rs.put("format", "source");
                rs.put("path", f.getAbsolutePath());
                sets.put(rs);
            }
            if (addedSets.isEmpty()) return;
            java.util.Set<String> outboundTags =
                    new java.util.HashSet<>();
            JSONArray outs = root.optJSONArray("outbounds");
            if (outs != null) {
                for (int i = 0; i < outs.length(); i++) {
                    JSONObject o = outs.optJSONObject(i);
                    if (o != null) {
                        outboundTags.add(o.optString("tag"));
                    }
                }
            }
            JSONArray rules = route.optJSONArray("rules");
            if (rules == null) {
                rules = new JSONArray();
                route.put("rules", rules);
            }
            for (int i = 0; i < clashRules.length(); i++) {
                JSONObject r = clashRules.optJSONObject(i);
                if (r == null) continue;
                String set = r.optString("set");
                String target = r.optString("target");
                if (!addedSets.contains(set)) continue;
                JSONObject rule = new JSONObject();
                rule.put("rule_set", set);
                if ("reject".equals(target)) {
                    rule.put("action", "reject");
                } else if (outboundTags.contains(target)) {
                    rule.put("outbound", target);
                } else {
                    continue;
                }
                rules.put(rule);
            }
        } catch (Exception ignored) { }
    }

    /** 托管覆写服务 -> 官方 sing-geosite rule-set 名（FCM 用域名后缀）。 */
    private static final String[][] OVERRIDE_SERVICES = {
            {"ai", "category-ai-!cn"},
            {"youtube", "youtube"},
            {"google", "google"},
            {"telegram", "telegram"},
            {"github", "github"},
            {"microsoft", "microsoft"},
            {"apple", "apple"},
            {"steam", "steam"},
            {"tiktok", "tiktok"},
    };

    /** 托管覆写：开启的服务注入官方 rule-set，出口走手动/自动分组。 */
    private static void injectManagedOverride(Context c, JSONObject root,
                                              JSONObject route, String content)
            throws Exception {
        java.util.Set<String> services = Prefs.overrideServices(c);
        if (services.isEmpty()) return;
        boolean auto = "auto".equals(Prefs.overrideMode(c));
        String group = "";
        for (Group g : parseGroups(content)) {
            if (auto ? "urltest".equals(g.type) : "selector".equals(g.type)) {
                group = g.tag;
                break;
            }
        }
        if (group.isEmpty()) {
            for (Group g : parseGroups(content)) { group = g.tag; break; }
        }
        if (group.isEmpty()) return;
        // 下载客户端 + 缓存（同 injectRuleSet）
        JSONArray clients = root.optJSONArray("http_clients");
        if (clients == null) {
            clients = new JSONArray();
            root.put("http_clients", clients);
        }
        boolean hasClient = false;
        for (int i = 0; i < clients.length(); i++) {
            JSONObject cl = clients.optJSONObject(i);
            if (cl != null && "proxy-download".equals(cl.optString("tag"))) {
                hasClient = true;
            }
        }
        if (!hasClient) {
            JSONObject client = new JSONObject();
            client.put("tag", "proxy-download");
            client.put("detour", group);
            client.put("connect_timeout", "10s");
            clients.put(client);
        }
        JSONObject exp = root.optJSONObject("experimental");
        if (exp == null) { exp = new JSONObject(); root.put("experimental", exp); }
        JSONObject cache = exp.optJSONObject("cache_file");
        if (cache == null) { cache = new JSONObject(); exp.put("cache_file", cache); }
        cache.put("enabled", true);

        JSONArray ruleSets = route.optJSONArray("rule_set");
        if (ruleSets == null) {
            ruleSets = new JSONArray();
            route.put("rule_set", ruleSets);
        }
        JSONArray newRules = new JSONArray();
        JSONArray serviceTags = new JSONArray();
        for (String[] svc : OVERRIDE_SERVICES) {
            if (!services.contains(svc[0])) continue;
            String tag = "geosite-" + svc[1];
            boolean exists = false;
            for (int i = 0; i < ruleSets.length(); i++) {
                JSONObject rs = ruleSets.optJSONObject(i);
                if (rs != null && tag.equals(rs.optString("tag"))) exists = true;
            }
            if (!exists) {
                JSONObject rs = new JSONObject();
                rs.put("type", "remote");
                rs.put("tag", tag);
                rs.put("format", "binary");
                rs.put("url", "https://raw.githubusercontent.com/SagerNet/"
                        + "sing-geosite/rule-set/" + tag + ".srs");
                rs.put("http_client", "proxy-download");
                rs.put("update_interval", "1d");
                ruleSets.put(rs);
            }
            JSONObject rule = new JSONObject();
            rule.put("rule_set", tag);
            // 规则目的地优先映射自带同义分组（AI服务/影音娱乐/
            // 游戏下载等），其次模板服务组，找不到走入口组；
            // 国内直连/广告规则在托管模板里，不受分组保留影响。
            String dest = group;
            JSONArray destOuts = root.optJSONArray("outbounds");
            if (destOuts != null) {
                for (int i = 0; i < destOuts.length(); i++) {
                    JSONObject o = destOuts.optJSONObject(i);
                    if (o == null) continue;
                    String t = o.optString("type");
                    if (!"selector".equals(t)
                            && !"urltest".equals(t)) continue;
                    if (groupMatchesService(o.optString("tag"),
                            svc[0])) {
                        dest = o.optString("tag");
                        break;
                    }
                }
            }
            if (dest.equals(group)) {
                String svcGroup = serviceGroupOf(svc[0]);
                if (!svcGroup.isEmpty() && hasOutbound(root, svcGroup)) {
                    dest = svcGroup;
                }
            }
            rule.put("outbound", dest);
            newRules.put(rule);
            serviceTags.put(tag);
        }
        // DNS 与路由同序（商店下载卡死类修复）：route 里
        // 服务集排 geosite-cn 直连之前，DNS 却只有 cn->local
        // 在 FakeIP 之前，重叠主机（geosite-cn 含 googlevideo
        // 类标签）先被本地解析成真实国内 IP，连接再被服务集
        // 判代理，境外节点回连国内 IP 慢/限速。服务集 DNS
        // 规则插 cn->local 之前走 FakeIP，不逐域名适配。
        if (serviceTags.length() > 0) {
            JSONObject dnsObj = root.optJSONObject("dns");
            if (dnsObj != null) {
                String fakeTag = "";
                JSONArray dnsServers =
                        dnsObj.optJSONArray("servers");
                if (dnsServers != null) {
                    for (int i = 0; i < dnsServers.length(); i++) {
                        JSONObject sv =
                                dnsServers.optJSONObject(i);
                        if (sv != null && "fakeip".equals(
                                sv.optString("type"))) {
                            fakeTag = sv.optString("tag");
                            break;
                        }
                    }
                }
                if (!fakeTag.isEmpty()) {
                    JSONArray dnsRules =
                            dnsObj.optJSONArray("rules");
                    if (dnsRules == null) {
                        dnsRules = new JSONArray();
                        dnsObj.put("rules", dnsRules);
                    }
                    boolean existsSvcDns = false;
                    for (int i = 0; i < dnsRules.length(); i++) {
                        JSONObject r =
                                dnsRules.optJSONObject(i);
                        if (r != null && fakeTag.equals(
                                r.optString("server"))
                                && r.toString().contains(
                                        "geosite-")) {
                            existsSvcDns = true;
                            break;
                        }
                    }
                    if (!existsSvcDns) {
                        JSONObject svcDns = new JSONObject();
                        svcDns.put("rule_set", serviceTags);
                        svcDns.put("query_type",
                                new JSONArray().put("A"));
                        svcDns.put("server", fakeTag);
                        int at = dnsRules.length();
                        for (int i = 0; i < dnsRules.length();
                                i++) {
                            JSONObject r =
                                    dnsRules.optJSONObject(i);
                            if (r != null && r.toString()
                                    .contains("geosite-cn")) {
                                at = i;
                                break;
                            }
                        }
                        JSONArray mergedDns = new JSONArray();
                        for (int i = 0; i < dnsRules.length();
                                i++) {
                            if (i == at) mergedDns.put(svcDns);
                            mergedDns.put(dnsRules.opt(i));
                        }
                        if (at >= dnsRules.length()) {
                            mergedDns.put(svcDns);
                        }
                        dnsObj.put("rules", mergedDns);
                    }
                }
            }
        }
        if (services.contains("fcm")) {
            JSONObject rule = new JSONObject();
            rule.put("domain_suffix", new JSONArray()
                    .put("fcm.googleapis.com").put("mtalk.google.com"));
            rule.put("outbound", group);
            newRules.put(rule);
        }
        JSONArray rules = route.optJSONArray("rules");
        if (rules == null) { rules = new JSONArray(); route.put("rules", rules); }
        // 服务预置排自定义规则之后：用户明确直连/屏蔽优先，
        // 预置只兜底分流，不盖用户规则。
        int insertAt = 0;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            String act = r == null ? "" : r.optString("action");
            if ("sniff".equals(act) || "hijack-dns".equals(act)
                    || "resolve".equals(act)
                    || (r != null && r.optBoolean("_prowl_custom"))) {
                insertAt = i + 1;
            }
        }
        JSONArray merged = new JSONArray();
        for (int i = 0; i < rules.length(); i++) {
            if (i == insertAt) {
                for (int j = 0; j < newRules.length(); j++) merged.put(newRules.opt(j));
            }
            merged.put(rules.opt(i));
        }
        if (insertAt >= rules.length()) {
            for (int j = 0; j < newRules.length(); j++) merged.put(newRules.opt(j));
        }
        route.put("rules", merged);
    }

    /** 自定义覆写：JSON 深合并（对象递归，数组/标量替换）。 */
    private static void deepMerge(JSONObject target, JSONObject patch)
            throws Exception {
        java.util.Iterator<String> keys = patch.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object v = patch.opt(k);
            JSONObject tv = target.optJSONObject(k);
            if (v instanceof JSONObject && tv != null) {
                deepMerge(tv, (JSONObject) v);
            } else {
                target.put(k, v);
            }
        }
    }

    private static void applyCustomOverride(Context c, JSONObject root)
            throws Exception {
        if (!Prefs.overrideEnabled(c)) return;
        String json = Prefs.overrideJson(c);
        if (json == null || json.trim().isEmpty()) return;
        deepMerge(root, new JSONObject(json));
    }

    /**
     * 按当前模式与开关生成真正喂给内核的配置：
     * 规则模式 = 原配置（开关关则摘掉对应规则）；
     * 全局 = 清空路由规则，final 指向第一个分组（无分组则原 final）；
     * 直连 = 清空路由规则，final 指向 direct（没有则补一个）。
     */
    /** 更新订阅去重：server+port+协议+凭证哈希判重，保留第一个，
     *  组引用/route final/规则出口同步修正到保留节点。 */
    static String dedupeNodes(String content, int[] removedOut) {
        try {
            JSONObject root = new JSONObject(content);
            JSONArray obs = root.optJSONArray("outbounds");
            if (obs == null) return content;
            java.util.Map<String, String> seen = new java.util.HashMap<>();
            java.util.Map<String, String> remap = new java.util.HashMap<>();
            JSONArray keep = new JSONArray();
            int removed = 0;
            for (int i = 0; i < obs.length(); i++) {
                JSONObject o = obs.optJSONObject(i);
                if (o == null) { keep.put(obs.opt(i)); continue; }
                String server = o.optString("server");
                if (server.isEmpty()) { keep.put(o); continue; }
                String cred = o.optString("uuid") + "|"
                        + o.optString("password") + "|"
                        + o.optString("private_key") + "|"
                        + o.optString("username") + "|"
                        + o.optString("method") + "|"
                        + o.optString("flow");
                String hash;
                try {
                    byte[] d = java.security.MessageDigest
                            .getInstance("SHA-256").digest(cred.getBytes(
                                    java.nio.charset.StandardCharsets.UTF_8));
                    StringBuilder hb = new StringBuilder();
                    for (byte b : d) hb.append(String.format("%02x", b));
                    hash = hb.toString();
                } catch (Exception e) { hash = cred; }
                String key = o.optString("type") + "|" + server + "|"
                        + o.optInt("server_port") + "|" + hash;
                String keptTag = seen.get(key);
                if (keptTag != null) {
                    remap.put(o.optString("tag"), keptTag);
                    removed++;
                    continue;
                }
                seen.put(key, o.optString("tag"));
                keep.put(o);
            }
            if (removed == 0) return content;
            // 修正组引用
            for (int i = 0; i < keep.length(); i++) {
                JSONObject o = keep.optJSONObject(i);
                if (o == null) continue;
                JSONArray members = o.optJSONArray("outbounds");
                if (members != null) {
                    JSONArray fixed = new JSONArray();
                    java.util.Set<String> added = new java.util.HashSet<>();
                    for (int j = 0; j < members.length(); j++) {
                        String tag = members.optString(j);
                        tag = remap.getOrDefault(tag, tag);
                        if (added.add(tag)) fixed.put(tag);
                    }
                    o.put("outbounds", fixed);
                }
                for (String field : new String[]{"default", "detour"}) {
                    String v = o.optString(field);
                    if (remap.containsKey(v)) o.put(field, remap.get(v));
                }
            }
            root.put("outbounds", keep);
            JSONObject route = root.optJSONObject("route");
            if (route != null) {
                String fin = route.optString("final");
                if (remap.containsKey(fin)) route.put("final", remap.get(fin));
                JSONArray rules = route.optJSONArray("rules");
                if (rules != null) {
                    for (int i = 0; i < rules.length(); i++) {
                        JSONObject r = rules.optJSONObject(i);
                        if (r == null) continue;
                        String ob = r.optString("outbound");
                        if (remap.containsKey(ob)) {
                            r.put("outbound", remap.get(ob));
                        }
                    }
                }
            }
            if (removedOut != null && removedOut.length > 0) {
                removedOut[0] = removed;
            }
            return root.toString();
        } catch (Exception e) {
            return content;
        }
    }

    /** 配置节点数（非分组/直连出口），配置列表副行显示。 */
    static int nodeCount(String content) {
        return parseNodes(content).size();
    }

    /**
     * 运行副本清洗：剔除假节点/坏凭证节点（订阅流量信息节点、坏 UUID、
     * Reality 公钥缺失），组引用/默认/route final 同步修正；
     * selector 默认指向 urltest 时改首个真实节点，避免规则集与 DNS
     * 下载在测速前先撞死节点导致启动失败。原配置不动。
     */
    private static void sanitizeOutbounds(JSONObject root) throws Exception {
        JSONArray outs = root.optJSONArray("outbounds");
        if (outs == null) return;
        // Reality 出站强制 uTLS（类修复）：JSON 订阅/原样/
        // 托管全部路径统一规范化，缺 fingerprint 默认
        // chrome，单节点缺 uTLS 不再拖垮整份配置初始化。
        for (int i = 0; i < outs.length(); i++) {
            JSONObject o = outs.optJSONObject(i);
            if (o == null) continue;
            JSONObject tls = o.optJSONObject("tls");
            if (tls == null) continue;
            JSONObject reality = tls.optJSONObject("reality");
            if (reality == null || !reality.optBoolean("enabled")) {
                continue;
            }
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
        java.util.Set<String> groupTags = new java.util.HashSet<>();
        for (int i = 0; i < outs.length(); i++) {
            JSONObject o = outs.optJSONObject(i);
            if (o != null && ("selector".equals(o.optString("type"))
                    || "urltest".equals(o.optString("type")))) {
                groupTags.add(o.optString("tag"));
            }
        }
        // 先数可用节点：剔除永不删光整份（列表显示 N 节点、
        // 启动却无节点可用的口径不一致根因）。
        int usable = 0;
        for (int i = 0; i < outs.length(); i++) {
            JSONObject o = outs.optJSONObject(i);
            if (o == null) continue;
            String type = o.optString("type");
            boolean leaf = !groupTags.contains(o.optString("tag"))
                    && !"direct".equals(type) && !"block".equals(type)
                    && !"dns".equals(type)
                    && !o.optString("server").isEmpty();
            if (leaf && !isInfoTag(o.optString("tag"))
                    && SubParser.validNode(o)
                    && SubParser.credentialOk(o)) usable++;
        }
        JSONArray keep = new JSONArray();
        java.util.Set<String> dropped = new java.util.HashSet<>();
        String firstNode = "";
        String firstAnyNode = "";
        for (int i = 0; i < outs.length(); i++) {
            JSONObject o = outs.optJSONObject(i);
            if (o == null) { keep.put(outs.opt(i)); continue; }
            String type = o.optString("type");
            boolean leaf = !groupTags.contains(o.optString("tag"))
                    && !"direct".equals(type) && !"block".equals(type)
                    && !"dns".equals(type);
            boolean hasServer = leaf && !o.optString("server").isEmpty();
            // 假节点有替代才剔；坏凭证节点同理。无替代全保留，
            // 让 libbox check/启动报真实原因而不是无节点。
            if (hasServer && usable > 0
                    && (isInfoTag(o.optString("tag"))
                            || !SubParser.validNode(o)
                            || !SubParser.credentialOk(o))) {
                dropped.add(o.optString("tag"));
                continue;
            }
            if (hasServer && firstAnyNode.isEmpty()) {
                firstAnyNode = o.optString("tag");
            }
            if (hasServer && firstNode.isEmpty()
                    && SubParser.validNode(o)
                    && SubParser.credentialOk(o)) {
                firstNode = o.optString("tag");
            }
            keep.put(o);
        }
        if (firstNode.isEmpty()) firstNode = firstAnyNode;
        if (!dropped.isEmpty()) {
            Box.appendLog("dropped invalid nodes: " + dropped.size());
        }
        for (int i = 0; i < keep.length(); i++) {
            JSONObject o = keep.optJSONObject(i);
            if (o == null) continue;
            JSONArray members = o.optJSONArray("outbounds");
            if (members != null) {
                JSONArray fixed = new JSONArray();
                for (int j = 0; j < members.length(); j++) {
                    String tag = members.optString(j);
                    if (!dropped.contains(tag)) fixed.put(tag);
                }
                o.put("outbounds", fixed);
            }
            String def = o.optString("default");
            // selector default 指向组（自动选择/地区组）是合法
            // 默认出口，不许改成首节点——否则默认自动选择被
            // 悄悄换成第一个节点。只修指向已剔除节点的 default。
            if ("selector".equals(o.optString("type"))
                    && dropped.contains(def)
                    && !firstNode.isEmpty()) {
                o.put("default", firstNode);
            } else if (dropped.contains(def) && !firstNode.isEmpty()) {
                o.put("default", firstNode);
            }
        }
        root.put("outbounds", keep);
        JSONObject route = root.optJSONObject("route");
        if (route != null && dropped.contains(route.optString("final"))
                && !firstNode.isEmpty()) {
            route.put("final", firstNode);
        }
    }

    // ---- 托管生成（订阅默认）----
    // 吃订阅规则不是办法：订阅自带 inbounds/route/dns/rule_set
    // 一律不吃，只取真节点，分组/规则/DNS/规则集全部我们生成。
    // 原样模式保留旧链（迁移/detour 清洗/降级全在）。本地
    // JSON 恒原样。生成结果是「基础配置」，后面同一条
    // buildRuntimeConfig 链继续叠自定义规则/开关/地区组/覆写，
    // 展示（displayGroups/orderedRules）与运行同一来源。

    /** 每一个配置默认托管生成（订阅/本地不分，Jamie 定案）；
     *  rawMode=true 是用户手动切的原样，升级不覆盖。 */
    static boolean isManagedSelected(Context c) {
        ConfigMeta m = selected(c);
        return m != null && !m.rawMode;
    }

    private static String managedCacheContent;
    private static String managedCacheSig;
    private static String managedCacheResult;

    /** 当前配置的有效基础内容：托管订阅=生成配置，其余原样。 */
    static synchronized String effectiveContent(Context c, String content) {
        return effectiveContent(c, content, false);
    }

    /** strict=编译器路：托管生成失败抛错，不回退原配置假成功。 */
    static synchronized String effectiveContent(Context c, String content,
                                                boolean strict) {
        if (content == null) return null;
        ConfigMeta m = selected(c);
        if (m == null || m.rawMode) return content;
        String sig = m.id
                + "|" + Prefs.ruleCategorySig(c)
                + "|" + Prefs.overrideServices(c)
                + "|" + Prefs.managedDefaultsSig(c, m.id);
        if (content == managedCacheContent
                && sig.equals(managedCacheSig)
                && managedCacheResult != null) {
            return managedCacheResult;
        }
        String generated = generateManaged(c, content, m.id, strict);
        managedCacheContent = content;
        managedCacheSig = sig;
        managedCacheResult = generated;
        return generated;
    }

    private static boolean hasOutbound(JSONObject root, String tag) {
        JSONArray outs = root.optJSONArray("outbounds");
        if (outs == null) return false;
        for (int i = 0; i < outs.length(); i++) {
            JSONObject o = outs.optJSONObject(i);
            if (o != null && tag.equals(o.optString("tag"))) return true;
        }
        return false;
    }

    /** 托管服务组：托管开关 -> 服务组名（规则由
     *  injectManagedOverride 指向同名组）。 */
    private static String serviceGroupOf(String svc) {
        switch (svc) {
            case "ai": return "AI服务";
            case "youtube": case "tiktok": return "影音娱乐";
            case "steam": return "游戏下载";
            case "telegram": return "即时通讯";
            default: return "";
        }
    }

    /** 服务语义归类关键词（多语言）：组名含关键词即映射，
     *  识别不到走入口组，不因组名陌生丢组或报错。 */
    private static String[] serviceKeywords(String svc) {
        switch (svc) {
            case "ai": return new String[]{"AI服务", "人工智能",
                    "chatgpt", "openai", "claude", "gemini"};
            case "youtube": case "tiktok":
                return new String[]{"影音", "流媒体", "视频",
                        "youtube", "netflix", "media", "stream",
                        "tiktok", "disney"};
            case "steam": return new String[]{"游戏", "game",
                    "steam", "下载", "download"};
            case "telegram": return new String[]{"即时通讯", "电报",
                    "telegram", "通讯"};
            case "google": return new String[]{"谷歌", "google"};
            case "github": return new String[]{"github"};
            default: return new String[0];
        }
    }

    /** 组名是否语义匹配服务：AI 用词边界防 Thailand 误命中。 */
    private static boolean groupMatchesService(String tag, String svc) {
        if ("ai".equals(svc)
                && tag.matches("(?i)(^|[^a-z])ai([^a-z]|$)")) {
            return true;
        }
        String lower = tag.toLowerCase();
        for (String kw : serviceKeywords(svc)) {
            if (lower.contains(kw.toLowerCase())) return true;
        }
        return false;
    }

    /** 绕过大陆两条：国内域名直连；国内 IP 只在无域名
     *  （纯 IP 连接）时直连。国外域名解析到国内 CDN IP
     *  不许被 geoip-cn 误判直连（商店下载卡住类问题）：
     *  有域名一律按域名判定，非国内域名落 final 代理，
     *  新国外服务自动走代理，不逐个适配。 */
    private static JSONArray bypassCnRules() throws Exception {
        JSONArray out = new JSONArray();
        JSONObject site = new JSONObject();
        site.put("rule_set", "geosite-cn");
        site.put("outbound", "direct");
        out.put(site);
        // .cn 顶级域名类兜底：geosite 清单漏收的国内站
        // （如 juejin.cn 类）不逐站适配，整类直连。
        JSONObject tld = new JSONObject();
        tld.put("domain_suffix", new JSONArray().put(".cn"));
        tld.put("outbound", "direct");
        out.put(tld);
        JSONObject ip = new JSONObject();
        ip.put("type", "logical");
        ip.put("mode", "and");
        JSONArray subs = new JSONArray();
        subs.put(new JSONObject().put("rule_set", "geoip-cn"));
        JSONObject noDomain = new JSONObject();
        noDomain.put("domain_regex", ".+");
        noDomain.put("invert", true);
        subs.put(noDomain);
        ip.put("rules", subs);
        ip.put("outbound", "direct");
        out.put(ip);
        return out;
    }

    /** 出口链递归解析到叶子 tag（selector default 链）。 */
    private static String resolveLeaf(JSONArray outs, String tag) {
        java.util.Map<String, JSONObject> byTag =
                new java.util.HashMap<>();
        if (outs != null) {
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o != null) byTag.put(o.optString("tag"), o);
            }
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        String cur = tag;
        while (cur != null && byTag.containsKey(cur)
                && seen.add(cur)) {
            JSONObject o = byTag.get(cur);
            String type = o.optString("type");
            if (!"selector".equals(type)
                    && !"urltest".equals(type)) return cur;
            String def = o.optString("default");
            if (def.isEmpty()) {
                JSONArray m = o.optJSONArray("outbounds");
                def = m == null || m.length() == 0
                        ? "" : m.optString(0);
            }
            if (def.isEmpty()) return cur;
            cur = def;
        }
        return cur == null ? "" : cur;
    }

    private static boolean leafIsDirect(JSONArray outs, String tag) {
        String leaf = resolveLeaf(outs, tag);
        if (outs != null) {
            for (int i = 0; i < outs.length(); i++) {
                JSONObject o = outs.optJSONObject(i);
                if (o != null && leaf.equals(o.optString("tag"))) {
                    String t = o.optString("type");
                    return "direct".equals(t) || "block".equals(t)
                            || "dns".equals(t);
                }
            }
        }
        return "direct".equals(leaf) || "block".equals(leaf);
    }

    /** 智能模式 final 兜底：托管配置 final 必须落代理入口，
     *  不许空/直连/屏蔽/指向不存在出口（国外服务默认代理）。
     *  用户自定义 JSON 覆写在之后应用，仍可改 final。 */
    private static void ensureSmartFinal(JSONObject root) {
        try {
            JSONObject route = root.optJSONObject("route");
            if (route == null) return;
            JSONArray outs = root.optJSONArray("outbounds");
            String fin = route.optString("final");
            boolean bad = fin.isEmpty() || leafIsDirect(outs, fin);
            if (!bad && outs != null) {
                boolean exists = false;
                for (int i = 0; i < outs.length(); i++) {
                    JSONObject o = outs.optJSONObject(i);
                    if (o != null && fin.equals(o.optString("tag"))) {
                        exists = true;
                    }
                }
                bad = !exists;
            }
            if (!bad) return;
            if (outs != null) {
                for (int i = 0; i < outs.length(); i++) {
                    JSONObject o = outs.optJSONObject(i);
                    if (o == null) continue;
                    String t = o.optString("type");
                    if (("selector".equals(t) || "urltest".equals(t))
                            && !leafIsDirect(outs,
                                    o.optString("tag"))) {
                        route.put("final", o.optString("tag"));
                        return;
                    }
                }
                for (int i = 0; i < outs.length(); i++) {
                    JSONObject o = outs.optJSONObject(i);
                    if (o != null && !o.optString("server").isEmpty()
                            && !leafIsDirect(outs,
                                    o.optString("tag"))) {
                        route.put("final", o.optString("tag"));
                        return;
                    }
                }
            }
        } catch (Exception ignored) { }
    }

    static String generateManaged(Context c, String content,
                                  String configId) {
        return generateManaged(c, content, configId, false);
    }

    static String generateManaged(Context c, String content,
                                  String configId, boolean strict) {
        try {
            JSONObject src = new JSONObject(content);
            JSONArray srcOuts = src.optJSONArray("outbounds");
            if (srcOuts == null) {
                if (strict) throw new IllegalStateException("no-outbounds");
                return content;
            }
            // 只取真节点：真协议 outbound，信息假节点剔除
            JSONArray nodes = new JSONArray();
            List<String> nodeTags = new ArrayList<>();
            java.util.Set<String> nodeTagSet = new java.util.HashSet<>();
            for (int i = 0; i < srcOuts.length(); i++) {
                JSONObject o = srcOuts.optJSONObject(i);
                if (o == null) continue;
                String type = o.optString("type");
                if ("selector".equals(type) || "urltest".equals(type)
                        || "direct".equals(type) || "block".equals(type)
                        || "dns".equals(type)) continue;
                String tag = o.optString("tag");
                if (tag.isEmpty() || o.optString("server").isEmpty()
                        || isInfoTag(tag)) continue;
                if (!nodeTagSet.add(tag)) continue;
                nodes.put(new JSONObject(o.toString()));
                nodeTags.add(tag);
            }
            if (nodeTags.isEmpty()) {
                if (strict) throw new IllegalStateException("no-nodes");
                return content;
            }
            // 节点引用清洗：detour 只保留指向真节点的；
            // domain_resolver 指向订阅 DNS 一律剥（链上补 local）
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject o = nodes.optJSONObject(i);
                if (o == null) continue;
                String detour = o.optString("detour");
                if (!detour.isEmpty() && !nodeTagSet.contains(detour)) {
                    o.remove("detour");
                }
                o.remove("domain_resolver");
            }
            // 原选择映射：原入口 default 递归解析到真节点，
            // 同名节点保留为节点选择默认
            String prevNode = "";
            java.util.Map<String, JSONObject> byTag =
                    new java.util.HashMap<>();
            String entryTag = "";
            for (int i = 0; i < srcOuts.length(); i++) {
                JSONObject o = srcOuts.optJSONObject(i);
                if (o == null) continue;
                byTag.put(o.optString("tag"), o);
                if (entryTag.isEmpty()
                        && "selector".equals(o.optString("type"))) {
                    entryTag = o.optString("tag");
                }
            }
            String cur = entryTag;
            java.util.Set<String> seen = new java.util.HashSet<>();
            boolean viaAuto = false;
            while (cur != null && byTag.containsKey(cur)
                    && seen.add(cur)) {
                JSONObject o = byTag.get(cur);
                String type = o.optString("type");
                if ("urltest".equals(type)
                        || "自动选择".equals(cur)) {
                    // 经自动组解析出的首节点不是手动选择，
                    // 旧地区 default 修正时应回自动选择，
                    // 不能把自动首节点冒充手动节点。
                    viaAuto = true;
                    break;
                }
                if (!"selector".equals(type)) break;
                String def = o.optString("default");
                if (def.isEmpty()) {
                    JSONArray members = o.optJSONArray("outbounds");
                    def = members == null || members.length() == 0
                            ? "" : members.optString(0);
                }
                cur = def;
            }
            if (!viaAuto && cur != null
                    && nodeTagSet.contains(cur)) prevNode = cur;

            JSONObject root = new JSONObject();
            JSONObject log = new JSONObject();
            log.put("level", "warn");
            log.put("timestamp", true);
            root.put("log", log);

            JSONArray outs = new JSONArray();
            // 分组分类每个配置不一样（Jamie 2026-12-28）：优先保留
            // 配置/订阅自带分组（名称/顺序/成员/选中），首页分组
            // 列表点开看成员，不平铺重复。无自带分组的纯节点才用
            // 模板 节点选择（自动选择+DIRECT+节点）。不生成地区组。
            // urltest 组转 selector 由壳整轮测速选最低（内核 urltest
            // 不能被 CommandClient 指定、组批测 no-op 真机停旧节点），
            // 显示仍 URLTest；fallback 组同理壳管理故障转移。
            java.util.Set<String> srcFallback = prowlSet(src, "fallback");
            java.util.Set<String> srcRelay = prowlSet(src, "relay");
            java.util.List<JSONObject> srcGroups = new ArrayList<>();
            java.util.Set<String> srcGroupTags =
                    new java.util.HashSet<>();
            for (int i = 0; i < srcOuts.length(); i++) {
                JSONObject o = srcOuts.optJSONObject(i);
                if (o == null) continue;
                String type = o.optString("type");
                if (!"selector".equals(type)
                        && !"urltest".equals(type)) continue;
                String tag = o.optString("tag");
                if (tag.isEmpty() || nodeTagSet.contains(tag)
                        || !srcGroupTags.add(tag)) continue;
                srcGroups.add(o);
            }
            JSONArray autoMeta = new JSONArray();
            JSONArray fallbackMeta = new JSONArray();
            JSONArray relayMeta = new JSONArray();
            JSONArray internalMeta = new JSONArray();
            String entryTagOut = "";
            java.util.Set<String> madeGroups = new java.util.HashSet<>();
            boolean needBlock = false;
            if (!srcGroups.isEmpty()) {
                for (JSONObject sg : srcGroups) {
                    String tag = sg.optString("tag");
                    boolean isAuto = "urltest".equals(
                            sg.optString("type"));
                    boolean isFallback = srcFallback.contains(tag);
                    JSONArray members = new JSONArray();
                    java.util.Set<String> seenM =
                            new java.util.HashSet<>();
                    JSONArray rawMembers = sg.optJSONArray("outbounds");
                    if (rawMembers != null) {
                        for (int j = 0; j < rawMembers.length(); j++) {
                            String m = rawMembers.optString(j);
                            if ("DIRECT".equals(m)) m = "direct";
                            if ("REJECT".equals(m)) m = "block";
                            boolean valid = nodeTagSet.contains(m)
                                    || srcGroupTags.contains(m)
                                    || "direct".equals(m)
                                    || "block".equals(m);
                            if (!valid || isInfoTag(m)
                                    || !seenM.add(m)) continue;
                            if ("block".equals(m)) needBlock = true;
                            members.put(m);
                        }
                    }
                    if (members.length() == 0) continue;
                    JSONObject g = new JSONObject();
                    g.put("type", "selector");
                    g.put("tag", tag);
                    g.put("outbounds", members);
                    String def = Prefs.managedDefault(c, configId, tag);
                    if (!seenM.contains(def)) def = sg.optString("default");
                    if ("DIRECT".equals(def)) def = "direct";
                    if ("REJECT".equals(def)) def = "block";
                    if (!seenM.contains(def)) {
                        def = members.optString(0);
                    }
                    g.put("default", def);
                    outs.put(g);
                    madeGroups.add(tag);
                    if (isAuto) autoMeta.put(tag);
                    if (isFallback) fallbackMeta.put(tag);
                    if (srcRelay.contains(tag)) relayMeta.put(tag);
                    if (entryTagOut.isEmpty()) entryTagOut = tag;
                }
                // 入口自动判定：原 route.final 指向的组优先，
                // 其次规则引用最多/成员最全的 selector。
                String srcFinal = "";
                JSONObject srcRoute = src.optJSONObject("route");
                if (srcRoute != null) {
                    srcFinal = srcRoute.optString("final");
                }
                if (madeGroups.contains(srcFinal)) {
                    entryTagOut = srcFinal;
                } else {
                    java.util.Map<String, Integer> refs =
                            new java.util.HashMap<>();
                    JSONArray srcRules = srcRoute == null ? null
                            : srcRoute.optJSONArray("rules");
                    if (srcRules != null) {
                        for (int i = 0; i < srcRules.length(); i++) {
                            JSONObject r = srcRules.optJSONObject(i);
                            if (r == null) continue;
                            String ob = r.optString("outbound");
                            if (!ob.isEmpty()) {
                                refs.merge(ob, 1, Integer::sum);
                            }
                        }
                    }
                    long bestScore = -1;
                    for (int i = 0; i < outs.length(); i++) {
                        JSONObject g = outs.optJSONObject(i);
                        if (g == null || !"selector".equals(
                                g.optString("type"))) continue;
                        JSONArray m = g.optJSONArray("outbounds");
                        long score = refs.getOrDefault(
                                g.optString("tag"), 0) * 100000L
                                + (m == null ? 0 : m.length());
                        if (score > bestScore) {
                            bestScore = score;
                            entryTagOut = g.optString("tag");
                        }
                    }
                }
            }
            if (madeGroups.isEmpty()) {
                // 纯节点模板：节点选择 + 自动选择 + 内部服务组
                // （服务组只供智能分流，首页不显示）。
                JSONObject entry = new JSONObject();
                entry.put("type", "selector");
                entry.put("tag", "节点选择");
                JSONArray entryMembers = new JSONArray();
                entryMembers.put("自动选择");
                entryMembers.put("direct");
                for (String t : nodeTags) entryMembers.put(t);
                entry.put("outbounds", entryMembers);
                String entryDefault = Prefs.managedDefault(
                        c, configId, "节点选择");
                if (!"自动选择".equals(entryDefault)
                        && !"direct".equals(entryDefault)
                        && !nodeTagSet.contains(entryDefault)) {
                    entryDefault = prevNode.isEmpty()
                            ? "自动选择" : prevNode;
                    if (!nodeTagSet.contains(entryDefault)) {
                        entryDefault = "自动选择";
                    }
                }
                entry.put("default", entryDefault);
                outs.put(entry);
                madeGroups.add("节点选择");
                entryTagOut = "节点选择";
                JSONObject auto = new JSONObject();
                auto.put("type", "selector");
                auto.put("tag", "自动选择");
                JSONArray autoMembers = new JSONArray();
                for (String t : nodeTags) autoMembers.put(t);
                auto.put("outbounds", autoMembers);
                String autoDefault = Prefs.managedDefault(
                        c, configId, "自动选择");
                if (!nodeTagSet.contains(autoDefault)) {
                    autoDefault = nodeTagSet.contains(prevNode)
                            ? prevNode : nodeTags.get(0);
                }
                auto.put("default", autoDefault);
                outs.put(auto);
                madeGroups.add("自动选择");
                autoMeta.put("自动选择");
                java.util.Set<String> services =
                        Prefs.overrideServices(c);
                for (String svc : services) {
                    String group = serviceGroupOf(svc);
                    if (group.isEmpty()
                            || !madeGroups.add(group)) continue;
                    JSONObject g = new JSONObject();
                    g.put("type", "selector");
                    g.put("tag", group);
                    JSONArray members = new JSONArray();
                    members.put("自动选择");
                    members.put("节点选择");
                    for (String t : nodeTags) members.put(t);
                    g.put("outbounds", members);
                    String def = Prefs.managedDefault(
                            c, configId, group);
                    if (!"自动选择".equals(def)
                            && !"节点选择".equals(def)
                            && !nodeTagSet.contains(def)) {
                        def = "自动选择";
                    }
                    g.put("default", def);
                    outs.put(g);
                    internalMeta.put(group);
                }
            }
            for (int i = 0; i < nodes.length(); i++) {
                outs.put(nodes.opt(i));
            }
            JSONObject direct = new JSONObject();
            direct.put("type", "direct");
            direct.put("tag", "direct");
            outs.put(direct);
            if (needBlock) {
                JSONObject block = new JSONObject();
                block.put("type", "block");
                block.put("tag", "block");
                outs.put(block);
            }
            root.put("outbounds", outs);
            JSONObject prowlMeta = new JSONObject();
            prowlMeta.put("auto", autoMeta);
            prowlMeta.put("fallback", fallbackMeta);
            prowlMeta.put("relay", relayMeta);
            prowlMeta.put("internal", internalMeta);
            // Clash providers 元数据随托管生成携带，运行期注入
            // 规则集/按 interval 刷新靠它（v0.51）
            JSONObject srcMeta = src.optJSONObject("_prowl");
            if (srcMeta != null) {
                for (String k : new String[]{
                        "clashProxyProviders",
                        "clashRuleProviders", "clashRules"}) {
                    if (srcMeta.has(k)) {
                        prowlMeta.put(k, srcMeta.opt(k));
                    }
                }
            }
            root.put("_prowl", prowlMeta);

            // 入口组订阅默认直连（如漏网之鱼 default=DIRECT）
            // 且用户没显式选过：默认改首个非直连成员，智能
            // 模式国外流量默认走代理；用户选过直连的尊重。
            if (!entryTagOut.isEmpty()
                    && Prefs.managedDefault(c, configId, entryTagOut)
                            .isEmpty()
                    && leafIsDirect(outs, entryTagOut)) {
                for (int i = 0; i < outs.length(); i++) {
                    JSONObject o = outs.optJSONObject(i);
                    if (o == null || !entryTagOut.equals(
                            o.optString("tag"))) continue;
                    JSONArray members = o.optJSONArray("outbounds");
                    if (members != null) {
                        for (int j = 0; j < members.length(); j++) {
                            String m = members.optString(j);
                            if (!leafIsDirect(outs, m)) {
                                o.put("default", m);
                                break;
                            }
                        }
                    }
                }
            }

            // DNS：FakeIP + 远程 DoH 经代理 + 本地解析节点域名
            JSONObject dns = new JSONObject();
            JSONArray servers = new JSONArray();
            JSONObject remote = new JSONObject();
            remote.put("type", "https");
            remote.put("tag", "remote-dns");
            remote.put("server", "1.1.1.1");
            remote.put("detour", entryTagOut);
            servers.put(remote);
            JSONObject local = new JSONObject();
            local.put("type", "local");
            local.put("tag", "local");
            servers.put(local);
            // 国内域名走国内 DoH 直连解析，不依赖系统 UDP
            // DNS（运营商 DNS 超时/劫持时国内站打不开，
            // 国外 FakeIP 却正常）；与 mihomo 路同口径。
            JSONObject cnDnsServer = new JSONObject();
            cnDnsServer.put("type", "https");
            cnDnsServer.put("tag", "cn-dns");
            cnDnsServer.put("server", "223.5.5.5");
            servers.put(cnDnsServer);
            JSONObject fakeip = new JSONObject();
            fakeip.put("type", "fakeip");
            fakeip.put("tag", "fakeip");
            fakeip.put("inet4_range", "198.18.0.0/15");
            fakeip.put("inet6_range", "fc00::/18");
            servers.put(fakeip);
            dns.put("servers", servers);
            JSONArray dnsRules = new JSONArray();
            JSONObject cnDns = new JSONObject();
            cnDns.put("rule_set", "geosite-cn");
            cnDns.put("server", "cn-dns");
            dnsRules.put(cnDns);
            JSONObject tldDns = new JSONObject();
            tldDns.put("domain_suffix",
                    new JSONArray().put(".cn"));
            tldDns.put("server", "cn-dns");
            dnsRules.put(tldDns);
            JSONObject fakeRule = new JSONObject();
            fakeRule.put("query_type",
                    new JSONArray().put("A").put("AAAA"));
            fakeRule.put("server", "fakeip");
            dnsRules.put(fakeRule);
            dns.put("rules", dnsRules);
            dns.put("final", "remote-dns");
            root.put("dns", dns);

            // 路由：sniff/hijack-dns/私有 IP 直连/广告屏蔽/
            // 绕过大陆，final 节点选择。规则集只用内置核心
            // （壳下载本地化），托管服务集链上注入。
            JSONObject route = new JSONObject();
            JSONArray rules = new JSONArray();
            JSONObject sniff = new JSONObject();
            sniff.put("action", "sniff");
            rules.put(sniff);
            JSONObject hijack = new JSONObject();
            hijack.put("protocol", "dns");
            hijack.put("action", "hijack-dns");
            rules.put(hijack);
            JSONObject priv = new JSONObject();
            priv.put("ip_is_private", true);
            priv.put("outbound", "direct");
            rules.put(priv);
            JSONObject ads = new JSONObject();
            ads.put("rule_set", "category-ads-all");
            ads.put("action", "reject");
            rules.put(ads);
            JSONArray bypassRules = bypassCnRules();
            for (int i = 0; i < bypassRules.length(); i++) {
                rules.put(bypassRules.opt(i));
            }
            route.put("rules", rules);
            JSONArray ruleSets = new JSONArray();
            String[][] coreSets = {
                    {"geosite-cn", "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-cn.srs"},
                    {"geoip-cn", "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-cn.srs"},
                    {"category-ads-all", "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-category-ads-all.srs"},
            };
            for (String[] set : coreSets) {
                JSONObject rs = new JSONObject();
                rs.put("type", "remote");
                rs.put("tag", set[0]);
                rs.put("format", "binary");
                rs.put("url", set[1]);
                rs.put("update_interval", "1d");
                ruleSets.put(rs);
            }
            route.put("rule_set", ruleSets);
            route.put("final", entryTagOut);
            JSONObject ddr = new JSONObject();
            ddr.put("server", "remote-dns");
            route.put("default_domain_resolver", ddr);
            route.put("auto_detect_interface", true);
            root.put("route", route);

            JSONObject exp = new JSONObject();
            JSONObject cache = new JSONObject();
            cache.put("enabled", true);
            cache.put("store_fakeip", true);
            exp.put("cache_file", cache);
            root.put("experimental", exp);
            Box.appendLog("managed generate: nodes=" + nodeTags.size()
                    + " groups=" + madeGroups.size());
            return root.toString();
        } catch (Exception e) {
            Box.appendLog("managed generate failed: "
                    + e.getClass().getSimpleName());
            if (strict) {
                throw e instanceof IllegalStateException
                        ? (IllegalStateException) e
                        : new IllegalStateException("managed-generate", e);
            }
            return content;
        }
    }

    /** 直连模式最高优先级：DNS 全本地真实解析，
     *  不走 FakeIP/远程 detour，否则直连到假 IP 国内打不开。 */
    private static void forceDirectDns(JSONObject root) {
        try {
            JSONObject dns = root.optJSONObject("dns");
            if (dns == null) { dns = new JSONObject(); root.put("dns", dns); }
            JSONArray servers = dns.optJSONArray("servers");
            if (servers == null) { servers = new JSONArray(); dns.put("servers", servers); }
            boolean hasLocal = false;
            for (int i = 0; i < servers.length(); i++) {
                JSONObject sv = servers.optJSONObject(i);
                if (sv != null && "local".equals(sv.optString("type"))) hasLocal = true;
            }
            if (!hasLocal) {
                JSONObject local = new JSONObject();
                local.put("type", "local"); local.put("tag", "local");
                servers.put(local);
            }
            dns.put("rules", new JSONArray());
            dns.put("final", "local");
            JSONObject route = root.optJSONObject("route");
            if (route != null) {
                JSONObject ddr = new JSONObject();
                ddr.put("server", "local");
                route.put("default_domain_resolver", ddr);
            }
        } catch (Exception ignored) { }
    }

    /** 智能基线归一：原样配置里无条件 geoip-cn 直连会把
     *  国外域名解析到的国内 CDN IP 误判直连。改成
     *  geosite-cn 域名直连 + geoip-cn 仅无域名纯 IP 兜底，
     *  与托管生成同一逻辑。 */
    private static void normalizeCnDirectRules(JSONObject route) {
        try {
            JSONArray rules = route.optJSONArray("rules");
            if (rules == null) return;
            JSONArray out = new JSONArray();
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r == null) { out.put(rules.opt(i)); continue; }
                String t = r.toString().toLowerCase();
                boolean unconditionalGeoIp = t.contains("geoip-cn")
                        && "direct".equals(r.optString("outbound"))
                        && !"logical".equals(r.optString("type"));
                if (!unconditionalGeoIp) { out.put(r); continue; }
                if (t.contains("geosite-cn")) {
                    JSONObject site = new JSONObject();
                    site.put("rule_set", "geosite-cn");
                    site.put("outbound", "direct");
                    out.put(site);
                }
                out.put(bypassCnRules().opt(1));
            }
            route.put("rules", out);
        } catch (Exception ignored) { }
    }

    /** 全局模式全部代理：摘掉国内域名本地解析，DNS 不留半截直连。 */
    private static void stripCnLocalDns(JSONObject root) {
        JSONObject dnsObj = root.optJSONObject("dns");
        JSONArray dnsRules = dnsObj == null ? null
                : dnsObj.optJSONArray("rules");
        if (dnsRules == null) return;
        JSONArray keepDns = new JSONArray();
        for (int i = 0; i < dnsRules.length(); i++) {
            JSONObject r = dnsRules.optJSONObject(i);
            String rt = r == null ? ""
                    : r.toString().toLowerCase();
            if (rt.contains("geosite-cn")
                    || rt.contains("\".cn\"")) continue;
            keepDns.put(dnsRules.opt(i));
        }
        try { dnsObj.put("rules", keepDns); } catch (Exception ignored) { }
    }

    static String buildRuntimeConfig(Context c, String content) {
        return buildRuntimeConfig(c, content, false);
    }

    static String buildRuntimeConfig(Context c, String content,
                                     boolean skipInjectedRuleSets) {
        return buildRuntimeConfig(c, content, skipInjectedRuleSets, false);
    }

    /** strict=编译器路：生成失败抛错、跳过端口探测（确定性：
     *  同输入同输出，不随环境占用变化）。 */
    static String buildRuntimeConfig(Context c, String content,
                                     boolean skipInjectedRuleSets,
                                     boolean strict) {
        try {
            // Clash providers 元数据在原始存储配置里，先捕获
            // （托管生成也会携带，双保险）
            JSONObject clashMeta = null;
            try {
                clashMeta = new JSONObject(content)
                        .optJSONObject("_prowl");
            } catch (Exception ignored) { }
            // 托管订阅：基础内容换成我们生成的，同一条链继续
            content = effectiveContent(c, content, strict);
            JSONObject root = new JSONObject(content);
            migrateLegacyDns(root);
            // 内核日志收至 warn：info 级逐连接日志在大下载时
            // 持续写盘/回调抢 CPU，诊断靠壳层日志与连接事件。
            JSONObject logObj = root.optJSONObject("log");
            if (logObj == null) {
                logObj = new JSONObject();
                root.put("log", logObj);
            }
            logObj.put("level", "warn");
            sanitizeOutbounds(root);
            ensureTun(root);
            // TUN 设置真写入运行副本 TUN 入站
            JSONArray tunIns = root.optJSONArray("inbounds");
            if (tunIns != null) {
                for (int i = 0; i < tunIns.length(); i++) {
                    JSONObject in = tunIns.optJSONObject(i);
                    if (in != null && "tun".equals(in.optString("type"))) {
                        in.put("stack", Prefs.tunStack(c));
                        in.put("mtu", Prefs.tunMtu(c));
                        in.put("strict_route", Prefs.tunStrict(c));
                        in.put("auto_route", Prefs.tunAutoRoute(c));
                        // 诊断日志留痕：运行副本实际协议栈/MTU，
                        // 迁移 mixed 是否真生效一眼可查
                        Box.appendLog("tun stack=" + Prefs.tunStack(c)
                                + " mtu=" + Prefs.tunMtu(c));
                    }
                }
            }
            // IPv6 开关一处管理：三模式/规则总开关关都走这里
            applyIpv6(root, Prefs.tunIpv6(c));
            if (!strict) fixPortConflicts(root);
            // 测速地址设置真生效：写进运行副本全部 urltest 出口
            // （旧版只存偏好没写配置，改了等于没改）。interval
            // 缺失或超过 3 分钟收至 3m（主流档），自动选择不
            // 长时间停在旧节点；tolerance 保留配置原值。
            JSONArray testOuts = root.optJSONArray("outbounds");
            if (testOuts != null) {
                for (int i = 0; i < testOuts.length(); i++) {
                    JSONObject o = testOuts.optJSONObject(i);
                    if (o == null
                            || !"urltest".equals(o.optString("type"))) {
                        continue;
                    }
                    o.put("url", Prefs.testUrl(c));
                    long iv = RuleSets.parseInterval(
                            o.opt("update_interval") != null
                                    ? o.opt("update_interval")
                                    : o.opt("interval"));
                    if (iv > 3L * 60 * 1000 || iv <= 0) {
                        o.put("interval", "3m");
                    }
                }
            }
            // 忽略证书错误：只改运行副本，关则原样（恢复配置原值）
            if (Prefs.insecureTls(c)) {
                JSONArray outs = root.optJSONArray("outbounds");
                if (outs != null) {
                    for (int i = 0; i < outs.length(); i++) {
                        JSONObject o = outs.optJSONObject(i);
                        if (o == null) continue;
                        JSONObject tls = o.optJSONObject("tls");
                        if (tls != null) tls.put("insecure", true);
                    }
                }
            }
            JSONObject route = root.optJSONObject("route");
            if (route == null) {
                route = new JSONObject();
                root.put("route", route);
            }
            // 活动页显示软件图标/应用名：运行副本打开进程识别，原配置不动
            route.put("find_process", true);
            // 信任此订阅：关（默认）= 运行副本剥离订阅自带入站只留 TUN；
            // 开 = 保留订阅入站。原配置不动。
            ConfigMeta selMeta = selected(c);
            if (selMeta != null && selMeta.isSub && !selMeta.trust) {
                JSONArray inbounds = root.optJSONArray("inbounds");
                if (inbounds != null) {
                    JSONArray keepIn = new JSONArray();
                    for (int i = 0; i < inbounds.length(); i++) {
                        JSONObject in = inbounds.optJSONObject(i);
                        if (in != null && "tun".equals(in.optString("type"))) {
                            keepIn.put(in);
                        }
                    }
                    root.put("inbounds", keepIn);
                }
            }
            int mode = Prefs.mode(c);
            if (mode == 1 || mode == 2) {
                // 保留 sniff/hijack-dns/resolve 动作规则，只清分流规则
                JSONArray keep = new JSONArray();
                JSONArray old = route.optJSONArray("rules");
                if (old != null) {
                    for (int i = 0; i < old.length(); i++) {
                        JSONObject r = old.optJSONObject(i);
                        if (r == null) continue;
                        String act = r.optString("action");
                        if ("sniff".equals(act) || "hijack-dns".equals(act)
                                || "resolve".equals(act)) keep.put(r);
                    }
                }
                route.put("rules", keep);
                if (mode == 2) {
                    ensureDirect(root);
                    route.put("final", "direct");
                    forceDirectDns(root);
                } else {
                    // 全局全部代理：final 指向第一个 selector 分组，
                    // 国内本地 DNS 一并摘除；模式最高，自定义覆写
                    // 不得压过全局/直连。
                    stripCnLocalDns(root);
                    for (Group g : parseGroups(content)) {
                        if ("selector".equals(g.type)) {
                            route.put("final", g.tag);
                            break;
                        }
                    }
                }
                // v0.33 不生成地区组：入口只自动+DIRECT+节点
                // 降级：远程 rule_set 定义本身也会触发首下，
                // 全局/直连模式同样剥掉，启动不被下载拖垮。
                if (skipInjectedRuleSets) stripRemoteRuleSets(root);
                return finalizeRuntime(c, root);
            }
            // 智能模式基线归一（总开关开/关都先做，基线不被压掉）
            normalizeCnDirectRules(route);
            if (!Prefs.rulesMaster(c)) {
                // 规则总开关关：预置+自定义不注入，但智能国内
                // 直连基线与内网直连保留，其余走入口代理组。
                JSONArray keep = new JSONArray();
                JSONArray old = route.optJSONArray("rules");
                if (old != null) {
                    for (int i = 0; i < old.length(); i++) {
                        JSONObject r = old.optJSONObject(i);
                        if (r == null) continue;
                        String act = r.optString("action");
                        String t = r.toString().toLowerCase();
                        // 模式最高：智能国内直连不被总开关压过
                        boolean cnDirect = (t.contains("geosite-cn")
                                || t.contains("geoip-cn")
                                || t.contains("\".cn\""))
                                && "direct".equals(r.optString("outbound"));
                        if ("sniff".equals(act) || "hijack-dns".equals(act)
                                || "resolve".equals(act)
                                || r.optBoolean("ip_is_private")
                                || cnDirect) keep.put(r);
                    }
                }
                route.put("rules", keep);
                // DNS 只摘广告类，国内本地解析保留（智能国内直连）
                // 基础规则保留不破坏解析链。
                JSONObject dnsObj = root.optJSONObject("dns");
                JSONArray dnsRules = dnsObj == null ? null
                        : dnsObj.optJSONArray("rules");
                if (dnsRules != null) {
                    JSONArray keepDns = new JSONArray();
                    for (int i = 0; i < dnsRules.length(); i++) {
                        JSONObject r = dnsRules.optJSONObject(i);
                        String t = r == null ? ""
                                : r.toString().toLowerCase();
                        if (t.contains("ads") || t.contains("awa")) continue;
                        keepDns.put(dnsRules.opt(i));
                    }
                    dnsObj.put("rules", keepDns);
                }
                if (!skipInjectedRuleSets && !hasBypassRule(content)) {
                    injectRuleSet(root, route, content, true);
                }
                if (skipInjectedRuleSets) stripRemoteRuleSets(root);
                if (selMeta == null || !selMeta.rawMode) {
                    ensureSmartFinal(root);
                }
                return finalizeRuntime(c, root);
            }
            // 自定义路由注入（v0.42）：用户规则排内置模板之前，
            // 降级重试时整段跳过先保证启动。QUIC 预置紧随其后。
            int customCount = 0;
            if (!skipInjectedRuleSets) {
                try {
                    if (Prefs.ruleCategoryOn(c, "custom")) {
                        customCount = CustomRoutes.inject(c, root, route,
                                content);
                    }
                } catch (Exception e) {
                    Box.appendLog("custom routes inject failed: "
                            + e.getClass().getSimpleName());
                }
                if (Prefs.ruleCategoryOn(c, "basic")
                        && Prefs.blockQuic(c)) {
                    try {
                        JSONObject quic = new JSONObject();
                        quic.put("network", "udp");
                        quic.put("port", 443);
                        quic.put("action", "reject");
                        JSONArray qr = route.optJSONArray("rules");
                        if (qr == null) {
                            qr = new JSONArray();
                            route.put("rules", qr);
                        }
                        int at = 0;
                        for (int i = 0; i < qr.length(); i++) {
                            JSONObject r0 = qr.optJSONObject(i);
                            if (r0 != null && isFixedRule(r0)) at = i + 1;
                        }
                        at += customCount;
                        JSONArray mergedQ = new JSONArray();
                        for (int i = 0; i < qr.length(); i++) {
                            if (i == at) mergedQ.put(quic);
                            mergedQ.put(qr.opt(i));
                        }
                        if (at >= qr.length()) mergedQ.put(quic);
                        route.put("rules", mergedQ);
                    } catch (Exception ignored) { }
                }
            }
            // 用户拖动重排的规则顺序（固定规则恒最前）
            JSONArray ordered = route.optJSONArray("rules");
            if (ordered != null) route.put("rules", applyRuleOrder(c, ordered));
            // 规则模式：开关摘规则。v0.45 秋风独立成类：开关开
            // 即用秋风替代内置广告（不依赖内置类/屏蔽广告子开关），
            // 关则回内置（内置屏蔽广告开时）。
            boolean basicOn = Prefs.ruleCategoryOn(c, "basic");
            // 模式最高：智能国内直连是内置基线（无开关），
            // 规则总开关/内置类开关都不得压掉基线。
            boolean adblock = basicOn && Prefs.adBlock(c);
            boolean awa = Prefs.awaOn(c);
            JSONArray rules = route.optJSONArray("rules");
            if (rules != null && (!adblock || awa)) {
                JSONArray keep = new JSONArray();
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject r = rules.optJSONObject(i);
                    if (r == null) { keep.put(rules.opt(i)); continue; }
                    String t = r.toString().toLowerCase();
                    String ob = r.optString("outbound");
                    boolean isAd = (t.contains("ads") || t.contains("adblock")
                            || t.contains("anti-ad"))
                            && ("reject".equals(ob) || "block".equals(ob)
                            || "reject".equals(r.optString("action")));
                    if (r.optBoolean("_prowl_custom")) {
                        keep.put(r);
                        continue;
                    }
                    if (isAd && (!adblock || awa)) continue;
                    keep.put(r);
                }
                route.put("rules", keep);
            }
            // 配置无国内直连基线规则：运行副本注入官方 rule-set。
            if (!skipInjectedRuleSets && !hasBypassRule(content)) {
                injectRuleSet(root, route, content, true);
            }
            if (!skipInjectedRuleSets && awa) {
                injectAwa(root, route);
            } else if ((adblock || awa) && !hasAdBlockRule(content)) {
                // 秋风下载失败降级时回退内置，不中断
                injectRuleSet(root, route, content, false);
            }
            if (!skipInjectedRuleSets) {
                injectManagedOverride(c, root, route, content);
                // Clash rule-provider 规则集注入（本地文件，
                // 降级模式跳过先保启动）
                JSONObject meta = clashMeta;
                if (meta == null
                        || !meta.has("clashRuleProviders")) {
                    meta = root.optJSONObject("_prowl");
                }
                injectClashRuleSets(c, root, route, meta);
            }
            if (selMeta == null || !selMeta.rawMode) {
                ensureSmartFinal(root);
            }
            applyCustomOverride(c, root);
            // v0.33 不生成地区组：入口只自动+DIRECT+节点
            // 降级启动：订阅自带远程规则集一并剥掉（overseas-ai/
            // geolocation-!cn 等不是我们注入的，旧 skip 只跳注入
            // 项，第二次必挂同一错），后台重试完整配置补上。
            if (skipInjectedRuleSets) stripRemoteRuleSets(root);
            return finalizeRuntime(c, root);
        } catch (Exception e) {
            if (strict) {
                throw e instanceof IllegalStateException
                        ? (IllegalStateException) e
                        : new IllegalStateException("runtime-generate", e);
            }
            return content;
        }
    }

    /**
     * 端口冲突自动避让（只改运行副本，原配置不动）：
     * 我们用 CommandClient，不依赖 Clash API；配置里的 clash_api
     * external_controller、v2ray_api listen、mixed/socks/http 等入站
     * listen_port 若已被别的软件占用，探测换空闲端口，绝不因端口
     * 占用启动失败。
     */
    private static void fixPortConflicts(JSONObject root) {
        Set<Integer> reserved = new HashSet<>();
        try {
            JSONObject exp = root.optJSONObject("experimental");
            if (exp != null) {
                JSONObject clash = exp.optJSONObject("clash_api");
                if (clash != null) {
                    String ctrl = clash.optString("external_controller");
                    String fixed = fixHostPort(ctrl, reserved);
                    if (fixed != null && !fixed.equals(ctrl)) {
                        clash.put("external_controller", fixed);
                        Box.appendLog("port conflict: clash_api "
                                + ctrl + " -> " + fixed);
                    }
                }
                JSONObject v2ray = exp.optJSONObject("v2ray_api");
                if (v2ray != null) {
                    String listen = v2ray.optString("listen");
                    String fixed = fixHostPort(listen, reserved);
                    if (fixed != null && !fixed.equals(listen)) {
                        v2ray.put("listen", fixed);
                        Box.appendLog("port conflict: v2ray_api "
                                + listen + " -> " + fixed);
                    }
                }
            }
            JSONArray ins = root.optJSONArray("inbounds");
            if (ins != null) {
                for (int i = 0; i < ins.length(); i++) {
                    JSONObject in = ins.optJSONObject(i);
                    if (in == null || !in.has("listen_port")) continue;
                    int port = in.optInt("listen_port", 0);
                    if (port <= 0) continue;
                    String listen = in.optString("listen");
                    if (reserved.contains(port)
                            || portOccupied(listen, port)) {
                        int free = freePort(listen, reserved);
                        if (free > 0) {
                            in.put("listen_port", free);
                            Box.appendLog("port conflict: inbound "
                                    + in.optString("type") + " "
                                    + port + " -> " + free);
                            port = free;
                        }
                    }
                    reserved.add(port);
                }
            }
        } catch (Exception ignored) { }
    }

    /** host:port 形式地址端口被占用则换空闲端口；无冲突/解析不了返回原值。 */
    private static String fixHostPort(String hostPort, Set<Integer> reserved) {
        if (hostPort == null || hostPort.trim().isEmpty()) return hostPort;
        String s = hostPort.trim();
        int colon = s.lastIndexOf(':');
        if (colon < 0) return hostPort;
        String host = s.substring(0, colon);
        int port;
        try {
            port = Integer.parseInt(s.substring(colon + 1).trim());
        } catch (Exception e) {
            return hostPort;
        }
        if (port <= 0) return hostPort;
        String bindHost = host;
        if (bindHost.startsWith("[") && bindHost.endsWith("]")) {
            bindHost = bindHost.substring(1, bindHost.length() - 1);
        }
        if (!reserved.contains(port) && !portOccupied(bindHost, port)) {
            reserved.add(port);
            return hostPort;
        }
        int free = freePort(bindHost, reserved);
        if (free <= 0) return hostPort;
        reserved.add(free);
        return host + ":" + free;
    }

    private static InetAddress bindAddress(String listen) {
        try {
            if (listen == null || listen.trim().isEmpty()
                    || "0.0.0.0".equals(listen.trim())
                    || "::".equals(listen.trim())) {
                return null; // 通配绑定
            }
            return InetAddress.getByName(listen.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** TCP 或 UDP 任一被占用都算冲突（mixed/socks 两样都听）。 */
    private static boolean portOccupied(String listen, int port) {
        InetAddress addr = bindAddress(listen);
        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(false);
            ss.bind(addr == null
                    ? new InetSocketAddress(port)
                    : new InetSocketAddress(addr, port));
        } catch (Exception e) {
            return true;
        }
        try (DatagramSocket ds = new DatagramSocket(null)) {
            ds.setReuseAddress(false);
            ds.bind(addr == null
                    ? new InetSocketAddress(port)
                    : new InetSocketAddress(addr, port));
        } catch (Exception e) {
            return true;
        }
        return false;
    }

    private static int freePort(String listen, Set<Integer> reserved) {
        InetAddress addr = bindAddress(listen);
        for (int attempt = 0; attempt < 20; attempt++) {
            int port = -1;
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(false);
                ss.bind(addr == null
                        ? new InetSocketAddress(0)
                        : new InetSocketAddress(addr, 0));
                port = ss.getLocalPort();
            } catch (Exception ignored) { }
            // 关闭探测 socket 后再查占用（UDP 可能被占）
            if (port > 0 && !reserved.contains(port)
                    && !portOccupied(listen, port)) {
                return port;
            }
        }
        return -1;
    }

    static void ensureDirectPublic(JSONObject root) throws Exception {
        ensureDirect(root);
    }

    private static void ensureDirect(JSONObject root) throws Exception {
        JSONArray outs = root.optJSONArray("outbounds");
        if (outs == null) {
            outs = new JSONArray();
            root.put("outbounds", outs);
        }
        for (int i = 0; i < outs.length(); i++) {
            JSONObject o = outs.optJSONObject(i);
            if (o != null && "direct".equals(o.optString("tag"))) return;
        }
        JSONObject d = new JSONObject();
        d.put("type", "direct");
        d.put("tag", "direct");
        outs.put(d);
    }

    /** 域名试一试：只做 domain/domain_suffix/domain_keyword 简单匹配。 */
    static int tryDomain(String content, String domain) {
        String d = domain.trim().toLowerCase();
        if (d.isEmpty()) return -2;
        List<RuleRow> rules = parseRules(content);
        for (int i = 0; i < rules.size(); i++) {
            JSONObject r = rules.get(i).raw;
            if (matchList(r.optJSONArray("domain"), d, 0)) return i;
            if (matchList(r.optJSONArray("domain_suffix"), d, 1)) return i;
            if (matchList(r.optJSONArray("domain_keyword"), d, 2)) return i;
            String single = r.optString("domain_suffix");
            if (!single.isEmpty() && (d.equals(single) || d.endsWith("." + single))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matchList(JSONArray arr, String d, int kind) {
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            String v = arr.optString(i).toLowerCase();
            if (kind == 0 && d.equals(v)) return true;
            if (kind == 1 && (d.equals(v) || d.endsWith("." + v))) return true;
            if (kind == 2 && d.contains(v)) return true;
        }
        return false;
    }
}
