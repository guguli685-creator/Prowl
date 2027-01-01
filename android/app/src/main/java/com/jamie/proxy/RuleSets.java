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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 规则集壳子托管下载：libbox 内下载在真机网络/配置下反复失败
 * （jsdelivr 直连重置、raw 本地解析 empty、远程 DoH 仍失败），
 * 不再在 DNS 解析上打补丁。壳子自己下全部远程 rule_set
 * （订阅自带+注入+自定义）到 filesDir/rulesets/<url-hash>，
 * 运行副本改 type=local 指本地文件，彻底绕开 libbox 下载。
 * 连接已建立时壳子流量走 TUN 经节点（final 代理），未连接
 * 直连尝试、失败不阻塞。同一 URL 跨配置共享一份缓存。
 */
final class RuleSets {
    private RuleSets() {}

    static final class RemoteSet {
        String tag;
        String url;
        String format; // binary / source
        long intervalMs;
    }

    private static final long DEFAULT_INTERVAL_MS = 24L * 3600 * 1000;
    private static final int MAX_BYTES = 64 * 1024 * 1024;

    // 下载中集合 + 最近失败原因类（url -> 原因），管理页状态
    // 与运行副本同一来源：所见即所跑。原因只记类（HTTP 码/
    // 格式不对/异常类），不记 URL 原文。
    static final java.util.Set<String> downloading =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    static final Map<String, String> lastFailure =
            new java.util.concurrent.ConcurrentHashMap<>();

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "rulesets");
        d.mkdirs();
        return d;
    }

    /** 秋风广告规则集（壳下载缓存，状态/手动更新同一来源）。 */
    static RemoteSet awaSet() {
        RemoteSet s = new RemoteSet();
        s.tag = "awa-ads";
        s.url = Store.AWA_URL;
        s.format = "source";
        s.intervalMs = DEFAULT_INTERVAL_MS;
        return s;
    }

    /** 秋风缓存更新时间（毫秒，0=还没下到可用缓存）。 */
    static long awaUpdatedAt(Context c) {
        File f = fileFor(dir(c), awaSet());
        return valid(f, "source") ? f.lastModified() : 0;
    }

    static boolean isAwa(RemoteSet s) {
        return s != null && Store.AWA_URL.equals(s.url);
    }

    /** 秋风自动更新是否暂停（手动导入后路期间）。 */
    static boolean awaAutoPaused(Context c, RemoteSet s) {
        return isAwa(s) && Prefs.awaImported(c);
    }

    /**
     * 手动更新秋风：强制重下校验落盘。成功=真下到并校验过
     * （内容没变也算成功）；失败保留旧缓存并返回 false，
     * 不拿旧缓存冒充更新成功。成功同时恢复每日自动更新
     * （清掉手动导入的暂停标记），失败暂停状态原样保留。
     */
    static boolean updateAwa(Context c) {
        int state = downloadOneState(dir(c), awaSet(), 8000, 20000);
        if (state >= 0) Prefs.setAwaImported(c, false);
        return state >= 0;
    }

    /**
     * 手动导入秋风规则文件（后路）：上游新版出 bug 或下不到
     * 时导入本地备份顶上。校验与下载同一标准（合法 sing-box
     * source 规则集 JSON），不合法抛错且旧缓存原样保留；
     * 成功写同一缓存位置立即生效，并暂停每日自动更新，
     * 直到手动「立即更新」成功才恢复。
     */
    static void importAwa(Context c, byte[] data) throws Exception {
        if (data == null || data.length == 0
                || data.length > MAX_BYTES
                || !validBytes(data, data.length, "source",
                        data.length)) {
            throw new IllegalArgumentException("invalid");
        }
        RemoteSet s = awaSet();
        if (saveDownloadedState(dir(c), s, data) < 0) {
            throw new java.io.IOException("save failed");
        }
        Prefs.setAwaImported(c, true);
        lastFailure.remove(Store.AWA_URL);
        Box.appendLog("awa rules imported: " + data.length
                + "B, auto-update paused");
    }

    /** 从运行副本 JSON 收集全部远程 rule_set（URL 去重）。 */
    static List<RemoteSet> collect(String runtimeJson) {
        Map<String, RemoteSet> byUrl = new LinkedHashMap<>();
        try {
            JSONObject root = new JSONObject(runtimeJson);
            JSONObject route = root.optJSONObject("route");
            JSONArray sets = route == null ? null
                    : route.optJSONArray("rule_set");
            if (sets == null) return new ArrayList<>();
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                if (rs == null || !"remote".equals(rs.optString("type"))) {
                    continue;
                }
                String url = Store.rewriteJsdelivrUrl(
                        rs.optString("url").trim());
                if (url == null || url.isEmpty()
                        || byUrl.containsKey(url)) continue;
                RemoteSet s = new RemoteSet();
                s.tag = rs.optString("tag");
                s.url = url;
                s.format = formatOf(rs, url);
                s.intervalMs = parseInterval(rs.opt("update_interval"));
                byUrl.put(url, s);
            }
        } catch (Exception ignored) { }
        return new ArrayList<>(byUrl.values());
    }

    private static String formatOf(JSONObject rs, String url) {
        String f = rs.optString("format");
        if ("binary".equals(f) || "source".equals(f)) return f;
        String u = url.toLowerCase();
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        return u.endsWith(".json") ? "source" : "binary";
    }

    /** update_interval：sing-box duration 字符串（1d/24h/30m），
     *  缺省/解析不出按每日。 */
    static long parseInterval(Object v) {
        if (v instanceof Number) {
            long sec = ((Number) v).longValue();
            return sec > 0 ? sec * 1000 : DEFAULT_INTERVAL_MS;
        }
        if (!(v instanceof String) || ((String) v).trim().isEmpty()) {
            return DEFAULT_INTERVAL_MS;
        }
        String s = ((String) v).trim().toLowerCase();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([0-9]+(?:\\.[0-9]+)?)(ns|us|µs|ms|s|m|h|d)")
                .matcher(s);
        long total = 0;
        boolean any = false;
        while (m.find()) {
            double n = Double.parseDouble(m.group(1));
            long unit;
            switch (m.group(2)) {
                case "d": unit = 24L * 3600 * 1000; break;
                case "h": unit = 3600L * 1000; break;
                case "m": unit = 60L * 1000; break;
                case "s": unit = 1000L; break;
                case "ms": unit = 1L; break;
                default: unit = 0L; break;
            }
            total += (long) (n * unit);
            any = true;
        }
        return any && total > 0 ? total : DEFAULT_INTERVAL_MS;
    }

    static File fileFor(File dir, RemoteSet s) {
        String ext = "source".equals(s.format) ? ".json" : ".srs";
        return new File(dir, sha256(s.url) + ext);
    }

    static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** 缓存文件是否可用：存在、非空、格式校验过。 */
    static boolean valid(File f, String format) {
        try {
            if (f == null || !f.isFile() || f.length() == 0) return false;
            byte[] head = new byte[(int) Math.min(f.length(), 1 << 20)];
            try (FileInputStream in = new FileInputStream(f)) {
                int n = in.read(head);
                if (n <= 0) return false;
                return validBytes(head, n, format, f.length());
            }
        } catch (Exception e) {
            return false;
        }
    }

    static boolean validBytes(byte[] data, int len, String format,
                              long totalLen) {
        if (data == null || len <= 0 || totalLen <= 0) return false;
        if ("source".equals(format)) {
            try {
                String text = new String(data, 0, len,
                        StandardCharsets.UTF_8).trim();
                // 大文件只读了头部时无法完整解析：以 { 开头且
                // 含 rules 键为准；下载落盘前是全量校验。
                if (!text.startsWith("{")) return false;
                if (totalLen <= len) {
                    JSONObject o = new JSONObject(text);
                    return o.optJSONArray("rules") != null;
                }
                return text.contains("\"rules\"");
            } catch (Exception e) {
                return false;
            }
        }
        // SRS 二进制魔数：'S','R','S' + 版本字节
        return len >= 4 && data[0] == 'S' && data[1] == 'R'
                && data[2] == 'S';
    }

    /**
     * 运行副本本地化：有缓存的远程 rule_set 改 type=local
     * path=缓存文件（删 url/http_client/update_interval 等远程
     * 字段）；没缓存的保持 remote 并记入 missing（调用方降级
     * 剥掉 + 后台下载）。返回改写后的 JSON。
     */
    static String localize(File dir, String runtimeJson,
                           List<RemoteSet> missingOut,
                           int[] totalRemoteOut) {
        try {
            JSONObject root = new JSONObject(runtimeJson);
            JSONObject route = root.optJSONObject("route");
            JSONArray sets = route == null ? null
                    : route.optJSONArray("rule_set");
            if (sets == null) {
                if (totalRemoteOut != null) totalRemoteOut[0] = 0;
                return runtimeJson;
            }
            int total = 0;
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                if (rs == null || !"remote".equals(rs.optString("type"))) {
                    continue;
                }
                total++;
                RemoteSet s = new RemoteSet();
                s.tag = rs.optString("tag");
                s.url = Store.rewriteJsdelivrUrl(
                        rs.optString("url").trim());
                s.format = formatOf(rs, s.url);
                s.intervalMs = parseInterval(rs.opt("update_interval"));
                File f = (s.url == null || s.url.isEmpty())
                        ? null : fileFor(dir, s);
                if (f != null && valid(f, s.format)) {
                    rs.put("type", "local");
                    rs.put("format", s.format);
                    rs.put("path", f.getAbsolutePath());
                    rs.remove("url");
                    rs.remove("http_client");
                    rs.remove("download_detour");
                    rs.remove("update_interval");
                    rs.remove("initial_path");
                } else if (missingOut != null) {
                    boolean dup = false;
                    for (RemoteSet m : missingOut) {
                        if (m.url.equals(s.url)) dup = true;
                    }
                    if (!dup) missingOut.add(s);
                }
            }
            if (totalRemoteOut != null) totalRemoteOut[0] = total;
            return root.toString();
        } catch (Exception e) {
            return runtimeJson;
        }
    }

    static boolean stale(File dir, RemoteSet s) {
        File f = fileFor(dir, s);
        if (!valid(f, s.format)) return true;
        return System.currentTimeMillis() - f.lastModified()
                > s.intervalMs;
    }

    /**
     * 并发下载一批规则集（上限 4）。返回内容发生变化的个数
     * （新下载或更新到不同内容）；失败保留旧缓存，只记日志类。
     */
    /**
     * 自动下载入口（每日更新/降级补齐/预取/启动快试）：手动
     * 导入秋风后暂停期间，秋风集一律过滤不自动下，免得 bug
     * 新版被自动拉回来冲掉导入的备份。手动更新不走这里。
     */
    static int downloadAllAuto(Context c, File dir,
                               List<RemoteSet> sets,
                               int connectTimeoutMs,
                               int readTimeoutMs) {
        List<RemoteSet> want = new ArrayList<>();
        for (RemoteSet s : sets) {
            if (awaAutoPaused(c, s)) {
                Box.appendLog("awa auto-update paused (imported),"
                        + " skip");
                continue;
            }
            want.add(s);
        }
        return downloadAll(dir, want, connectTimeoutMs,
                readTimeoutMs);
    }

    static int downloadAll(File dir, List<RemoteSet> sets,
                           int connectTimeoutMs, int readTimeoutMs) {
        if (sets == null || sets.isEmpty()) return 0;
        ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(4, sets.size()));
        List<Future<Boolean>> futures = new ArrayList<>();
        for (RemoteSet s : sets) {
            // 统一防护提交（Box.trySubmit）：被拒返回 null，
            // 下面跳过不计 changed，旧缓存保留
            futures.add(Box.trySubmit(pool, (Callable<Boolean>) () ->
                    downloadOne(dir, s, connectTimeoutMs,
                            readTimeoutMs)));
        }
        int changed = 0;
        for (Future<Boolean> fu : futures) {
            if (fu == null) continue;
            try {
                if (Boolean.TRUE.equals(
                        fu.get(120, TimeUnit.SECONDS))) changed++;
            } catch (Exception ignored) { }
        }
        pool.shutdownNow();
        return changed;
    }

    /** 下一个规则集：校验后原子落盘 fsync。内容变了返回 true。 */
    static boolean downloadOne(File dir, RemoteSet s,
                               int connectTimeoutMs, int readTimeoutMs) {
        return downloadOneState(dir, s, connectTimeoutMs,
                readTimeoutMs) > 0;
    }

    /** 同 downloadOne，三态：1=内容变了，0=下到且校验过但
     *  内容未变，-1=失败（旧缓存保留）。手动更新靠它区分
     *  「真更新成功」与「失败但旧缓存还在」。 */
    static int downloadOneState(File dir, RemoteSet s,
                                int connectTimeoutMs,
                                int readTimeoutMs) {
        String tag = s.tag == null || s.tag.isEmpty() ? "?" : s.tag;
        downloading.add(s.url);
        try {
            byte[] data = fetchWithMirrors(s.url, connectTimeoutMs,
                    readTimeoutMs);
            int state = saveDownloadedState(dir, s, data);
            if (state >= 0) lastFailure.remove(s.url);
            return state;
        } catch (Exception e) {
            String reason = failureReason(e);
            lastFailure.put(s.url, reason);
            // 只记结果类，不记 URL（自定义规则集 URL 可能带 token）
            Box.appendLog("rule-set download failed: " + tag + " "
                    + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? ""
                            : " " + firstLine(e.getMessage())));
            return -1;
        } finally {
            downloading.remove(s.url);
        }
    }

    /** 失败原因类（详情/日志）：人话类，不甩异常类名吓人；
     *  原始异常类只进诊断日志。 */
    static String failureReason(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (m.startsWith("HTTP ")) return m.trim();
        if (e instanceof javax.net.ssl.SSLException) {
            return "网络握手失败";
        }
        if (e instanceof java.net.SocketTimeoutException) return "超时";
        if (e instanceof java.net.UnknownHostException) {
            return "域名解析失败";
        }
        if (e instanceof java.net.ConnectException) return "连不上";
        if (m.contains("too large")) return "文件过大";
        if (m.contains("too many redirects")) return "重定向过多";
        return "下载失败";
    }

    /**
     * 镜像兜底链：raw.githubusercontent 经 TUN 时真机出现
     * SSLHandshakeException（FakeIP+嗅探/节点出口到 GitHub
     * 握手被掐）。同一文件 jsdelivr 镜像经代理可达，依次
     * raw -> cdn.jsdelivr -> fastly.jsdelivr，任一成功即用；
     * 全失败抛最后一个异常，内置版继续跑不降级。
     */
    static java.util.List<String> mirrorUrls(String url) {
        java.util.List<String> out = new ArrayList<>();
        out.add(url);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^https://raw\\.githubusercontent\\.com/"
                        + "([^/]+)/([^/]+)/([^/]+)/(.+)$")
                .matcher(url == null ? "" : url.trim());
        if (m.matches()) {
            String gh = "/gh/" + m.group(1) + "/" + m.group(2)
                    + "@" + m.group(3) + "/" + m.group(4);
            out.add("https://cdn.jsdelivr.net" + gh);
            out.add("https://fastly.jsdelivr.net" + gh);
        }
        return out;
    }

    private static byte[] fetchWithMirrors(String url,
            int connectTimeoutMs, int readTimeoutMs) throws Exception {
        Exception last = null;
        for (String u : mirrorUrls(url)) {
            try {
                return fetch(u, connectTimeoutMs, readTimeoutMs);
            } catch (Exception e) {
                last = e;
                Box.appendLog("rule-set fetch mirror failed: "
                        + e.getClass().getSimpleName());
            }
        }
        throw last == null ? new java.io.IOException("no url") : last;
    }

    /** 下载/导入内容校验 + 原子落盘 fsync；三态：1=内容变了，
     *  0=校验过但与旧缓存相同（mtime 刷新），-1=失败/无效，
     *  旧缓存保留不被冲掉。 */
    static int saveDownloadedState(File dir, RemoteSet s,
                                   byte[] data) {
        String tag = s.tag == null || s.tag.isEmpty() ? "?" : s.tag;
        try {
            if (!validBytes(data, data.length, s.format, data.length)) {
                lastFailure.put(s.url, "格式不对");
                Box.appendLog("rule-set download invalid content: "
                        + tag + " " + data.length + "B");
                return -1;
            }
            File target = fileFor(dir, s);
            boolean changed = true;
            if (target.isFile() && target.length() == data.length) {
                byte[] old = readAll(target);
                if (old != null && java.util.Arrays.equals(old, data)) {
                    changed = false;
                }
            }
            if (changed) {
                dir.mkdirs();
                File tmp = new File(dir, target.getName() + ".tmp-"
                        + Thread.currentThread().getId());
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(data);
                    out.flush();
                    out.getFD().sync();
                }
                if (!tmp.renameTo(target)) {
                    try (FileOutputStream out =
                                 new FileOutputStream(target)) {
                        out.write(data);
                        out.flush();
                        out.getFD().sync();
                    }
                    tmp.delete();
                }
            } else {
                target.setLastModified(System.currentTimeMillis());
            }
            Box.appendLog("rule-set downloaded: " + tag + " "
                    + data.length + "B" + (changed ? "" : " (unchanged)"));
            return changed ? 1 : 0;
        } catch (Exception e) {
            lastFailure.put(s.url, failureReason(e));
            Box.appendLog("rule-set save failed: " + tag + " "
                    + e.getClass().getSimpleName());
            return -1;
        }
    }

    private static String firstLine(String m) {
        String s = m.replaceAll("https?://\\S+", "<url>");
        int i = s.indexOf('\n');
        if (i >= 0) s = s.substring(0, i);
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    private static byte[] readAll(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] fetch(String url, int connectTimeoutMs,
                                int readTimeoutMs) throws Exception {
        String current = url;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection)
                    new URL(current).openConnection();
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent",
                    "sing-box/1.14 (Android; proxy)");
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new java.io.IOException("HTTP " + code);
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new java.io.IOException("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) {
                        throw new java.io.IOException("too large");
                    }
                }
                return out.toByteArray();
            } finally {
                conn.disconnect();
            }
        }
        throw new java.io.IOException("too many redirects");
    }

    // ---- 内置核心规则集兜底 ----
    // geosite-cn / geoip-cn / geosite-category-ads-all 官方 SRS
    // 随 APK 内置（assets/rulesets/，来源 SagerNet sing-geosite/
    // sing-geoip 官方仓库 rule-set 分支，2026-12-28 取，sha256
    // 见 README；sing-box 生态 GPL-3.0 兼容）。首次启动/无缓存
    // 直接用内置 local 启动，绕过大陆与广告屏蔽开箱生效；
    // 壳子后台下载到新版替换缓存并热重载。按 URL 文件名匹配，
    // 订阅自带的同名集（geosite-category-ads-all 等）同样兜底。
    private static final java.util.Map<String, String> BUNDLED =
            new java.util.HashMap<>();
    static {
        BUNDLED.put("geosite-cn.srs", "geosite-cn.srs");
        BUNDLED.put("geoip-cn.srs", "geoip-cn.srs");
        BUNDLED.put("geosite-category-ads-all.srs",
                "geosite-category-ads-all.srs");
        BUNDLED.put("category-ads-all.srs",
                "geosite-category-ads-all.srs");
        // 服务规则集同样内置：托管开关用到的官方集全部随包，
        // 开箱生效，后台下载只作更新，失败用内置版不降级。
        for (String n : new String[]{"category-ai-!cn", "youtube",
                "google", "telegram", "github", "microsoft",
                "apple", "steam", "tiktok"}) {
            BUNDLED.put("geosite-" + n + ".srs",
                    "geosite-" + n + ".srs");
        }
    }

    static String bundledAsset(RemoteSet s) {
        if (s == null || s.url == null) return null;
        String u = s.url;
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int slash = u.lastIndexOf('/');
        String name = slash >= 0 ? u.substring(slash + 1) : u;
        return BUNDLED.get(name.toLowerCase());
    }

    /**
     * 把内置核心集解到缓存目录（缓存缺失/损坏时）。解出的
     * 文件 mtime 置旧，stale 检查会后台下载新版替换；下载
     * 失败内置版继续跑，不降级。
     */
    static void ensureBundled(Context c, List<RemoteSet> sets) {
        File dir = dir(c);
        for (RemoteSet s : sets) {
            String asset = bundledAsset(s);
            if (asset == null) continue;
            File target = fileFor(dir, s);
            if (valid(target, s.format)) continue;
            try (InputStream in = c.getAssets()
                    .open("rulesets/" + asset)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                byte[] data = out.toByteArray();
                if (!validBytes(data, data.length, s.format,
                        data.length)) {
                    Box.appendLog("bundled rule-set invalid: " + asset);
                    continue;
                }
                dir.mkdirs();
                try (FileOutputStream fos =
                             new FileOutputStream(target)) {
                    fos.write(data);
                    fos.flush();
                    fos.getFD().sync();
                }
                // 置旧：后台更新下载新版替换，失败内置版继续跑
                target.setLastModified(1);
                Box.appendLog("bundled rule-set ready: " + s.tag
                        + " " + data.length + "B");
            } catch (Exception e) {
                Box.appendLog("bundled rule-set extract failed: "
                        + asset + " "
                        + e.getClass().getSimpleName());
            }
        }
    }

    // ---- 规则集逐个可控（管理页）----
    // 不是所有规则集都能装上：逐个开关，关掉剥定义+引用规则
    // 热重载、不再下载它；打开恢复并触发下载。状态从运行副本
    // 构建结果 + 缓存文件 + 下载状态同一来源算，所见即所跑。

    static final class AnySet {
        String tag;
        String type; // remote / local / inline
        String url;
        String path;
        String format;
        long intervalMs;
        String key;

        RemoteSet toRemote() {
            RemoteSet s = new RemoteSet();
            s.tag = tag;
            s.url = url;
            s.format = format;
            s.intervalMs = intervalMs;
            return s;
        }
    }

    /** 停用键：sha256(tag|url)，不落 URL 原文（可能带 token）。 */
    static String keyOf(String tag, String type, String url,
                        String path) {
        String id = url != null && !url.isEmpty() ? url
                : (path != null && !path.isEmpty() ? path : type);
        return sha256((tag == null ? "" : tag) + "|" + id);
    }

    static String keyOf(RemoteSet s) {
        return keyOf(s.tag, "remote", s.url, null);
    }

    static boolean isDisabled(Context c, String configId, RemoteSet s) {
        return Prefs.disabledRuleSets(c, configId).contains(keyOf(s));
    }

    /** 运行副本全部 rule_set（remote/local/inline，不去重：
     *  同 tag 不同 URL 是两集，各自可控）。 */
    static List<AnySet> collectAll(String runtimeJson) {
        List<AnySet> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(runtimeJson);
            JSONObject route = root.optJSONObject("route");
            JSONArray sets = route == null ? null
                    : route.optJSONArray("rule_set");
            if (sets == null) return out;
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                if (rs == null) continue;
                AnySet a = new AnySet();
                a.tag = rs.optString("tag");
                a.type = rs.optString("type");
                a.url = Store.rewriteJsdelivrUrl(
                        rs.optString("url").trim());
                a.path = rs.optString("path");
                a.format = formatOf(rs, a.url == null ? "" : a.url);
                a.intervalMs = parseInterval(rs.opt("update_interval"));
                a.key = keyOf(a.tag, a.type, a.url, a.path);
                out.add(a);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /**
     * 停用剥离：关掉的集删定义 + 引用它们的 route/dns 规则
     * （含逻辑嵌套，复用降级过滤）。单集停用/失败只停该集，
     * 不拖垮其余。返回剥掉的集数。
     */
    static int stripDisabled(String runtimeJson,
                             java.util.Set<String> disabledKeys,
                             String[] outJson) {
        outJson[0] = runtimeJson;
        if (disabledKeys == null || disabledKeys.isEmpty()) return 0;
        try {
            JSONObject root = new JSONObject(runtimeJson);
            JSONObject route = root.optJSONObject("route");
            if (route == null) return 0;
            JSONArray sets = route.optJSONArray("rule_set");
            if (sets == null) return 0;
            java.util.Set<String> removedTags =
                    new java.util.HashSet<>();
            JSONArray keep = new JSONArray();
            int stripped = 0;
            for (int i = 0; i < sets.length(); i++) {
                JSONObject rs = sets.optJSONObject(i);
                if (rs == null) { keep.put(sets.opt(i)); continue; }
                String url = Store.rewriteJsdelivrUrl(
                        rs.optString("url").trim());
                String key = keyOf(rs.optString("tag"),
                        rs.optString("type"), url,
                        rs.optString("path"));
                // 智能基线集不可停用（v1.04）
                boolean baselineSet = "geosite-cn".equals(
                        rs.optString("tag"))
                        || "geoip-cn".equals(rs.optString("tag"));
                if (!baselineSet && disabledKeys.contains(key)) {
                    removedTags.add(rs.optString("tag"));
                    stripped++;
                } else {
                    keep.put(rs);
                }
            }
            if (stripped == 0) return 0;
            // 同 tag 还有启用集时引用规则保留（指向启用那份）
            for (int i = 0; i < keep.length(); i++) {
                JSONObject rs = keep.optJSONObject(i);
                if (rs != null) removedTags.remove(rs.optString("tag"));
            }
            route.put("rule_set", keep);
            if (!removedTags.isEmpty()) {
                JSONArray rules = route.optJSONArray("rules");
                if (rules != null) {
                    route.put("rules", Store.filterRuleSetRules(
                            rules, removedTags));
                }
                JSONObject dns = root.optJSONObject("dns");
                if (dns != null && dns.optJSONArray("rules") != null) {
                    dns.put("rules", Store.filterRuleSetRules(
                            dns.optJSONArray("rules"), removedTags));
                }
            }
            outJson[0] = root.toString();
            return stripped;
        } catch (Exception e) {
            return 0;
        }
    }

    // 管理页集清单缓存：buildRuntimeConfig 有端口探测等副作用，
    // 不能每秒快照都跑；签名（配置内容+影响注入的偏好）不变
    // 复用清单，状态（缓存文件/下载中/失败）每快照现算。
    private static String cachedSig;
    private static List<AnySet> cachedSets;

    private static synchronized List<AnySet> setsFor(
            Context c, String configId, String content) {
        String sig = configId + "|" + content.hashCode()
                + "|" + Prefs.mode(c)
                + "|" + Prefs.adBlock(c) + "|" + Prefs.adSource(c)
                + "|" + Prefs.ruleCategorySig(c)
                + "|" + Prefs.overrideMode(c)
                + "|" + Prefs.overrideServices(c)
                + "|" + Prefs.customRuleSets(c).hashCode()
                + "|" + Prefs.customRules(c).hashCode()
                + "|" + Prefs.overrideEnabled(c)
                + "|" + Prefs.overrideJson(c).hashCode()
                + "|" + Store.isManagedSelected(c)
                + "|" + (Store.selected(c) == null ? ""
                        : Store.selected(c).isSub + "/"
                                + Store.selected(c).rawMode)
                + "|" + Prefs.managedDefaultsSig(c, configId);
        if (!sig.equals(cachedSig) || cachedSets == null) {
            String full;
            try {
                full = ConfigCompiler.compileSingBox(
                        c, content, configId).text;
            } catch (Exception e) {
                full = content; // 仅清单收集，不喂内核
            }
            cachedSets = collectAll(full);
            cachedSig = sig;
        }
        return cachedSets;
    }

    /** 当前有效清单全部 key（批量开关用，与管理页同一清单）。 */
    static List<String> currentKeys(Context c, String configId,
                                    String content) {
        List<String> out = new ArrayList<>();
        for (AnySet a : setsFor(c, configId, content)) out.add(a.key);
        return out;
    }

    /** 托管模式下订阅自带但不使用的规则集 tag（单独分组展示，
     *  无开关不误导成已停用）；原样/本地模式返回空。 */
    static List<String> unusedTags(Context c, String configId,
                                   String content) {
        List<String> out = new ArrayList<>();
        if (content == null || !Store.isManagedSelected(c)) return out;
        java.util.Set<String> effective = new java.util.HashSet<>();
        for (AnySet a : setsFor(c, configId, content)) {
            effective.add(a.tag);
        }
        for (AnySet a : collectAll(content)) {
            if (a.tag != null && !a.tag.isEmpty()
                    && !effective.contains(a.tag)
                    && !out.contains(a.tag)) {
                out.add(a.tag);
            }
        }
        return out;
    }

    static AnySet findByKey(Context c, String configId,
                            String content, String key) {
        for (AnySet a : setsFor(c, configId, content)) {
            if (a.key.equals(key)) return a;
        }
        return null;
    }

    /**
     * 管理页状态清单：每集 key/tag/type/enabled/state/size/
     * updated/reason。state: disabled/bundled/cached/downloading/
     * failed/missing/local/inline。
     */
    static List<Map<String, Object>> describe(
            Context c, String configId, String content) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (content == null) return out;
        List<AnySet> sets = setsFor(c, configId, content);
        // 内置核心集先解包，状态才是真值（开箱可用）
        List<RemoteSet> remotes = new ArrayList<>();
        for (AnySet a : sets) {
            if ("remote".equals(a.type) && a.url != null
                    && !a.url.isEmpty()) remotes.add(a.toRemote());
        }
        ensureBundled(c, remotes);
        java.util.Set<String> disabled =
                Prefs.disabledRuleSets(c, configId);
        File dir = dir(c);
        for (AnySet a : sets) {
            Map<String, Object> m = new LinkedHashMap<>();
            boolean enabled = !disabled.contains(a.key);
            m.put("key", a.key);
            m.put("tag", a.tag == null || a.tag.isEmpty()
                    ? "未命名" : a.tag);
            m.put("type", a.type);
            m.put("enabled", enabled);
            String state;
            long size = 0;
            long updated = 0;
            String reason = "";
            if (!enabled) {
                state = "disabled";
            } else if ("inline".equals(a.type)) {
                state = "inline";
            } else if ("local".equals(a.type)) {
                File f = a.path == null || a.path.isEmpty()
                        ? null : new File(a.path);
                if (f != null && f.isFile() && f.length() > 0) {
                    state = "local";
                    size = f.length();
                    updated = f.lastModified();
                } else {
                    state = "failed";
                    reason = "文件不存在";
                }
            } else if (a.url == null || a.url.isEmpty()) {
                state = "failed";
                reason = "没有下载地址";
            } else {
                RemoteSet rs = a.toRemote();
                File f = fileFor(dir, rs);
                boolean ok = valid(f, a.format);
                reason = lastFailure.getOrDefault(a.url, "");
                if (downloading.contains(a.url)) {
                    state = "downloading";
                    if (ok) { size = f.length(); updated = f.lastModified(); }
                } else if (ok) {
                    size = f.length();
                    // 内置解包 mtime 置旧（1）：还没下载到新版
                    if (f.lastModified() <= 1
                            && bundledAsset(rs) != null) {
                        state = "bundled";
                    } else {
                        state = "cached";
                        updated = f.lastModified();
                    }
                } else if (!reason.isEmpty()) {
                    state = "failed";
                } else {
                    state = "missing";
                }
            }
            m.put("state", state);
            m.put("size", size);
            m.put("updated", updated);
            m.put("reason", reason);
            out.add(m);
        }
        return out;
    }

    /**
     * 未连接预取：当前配置缺失的规则集直连试下（后台、失败
     * 不阻塞）。连接中不走这里（VpnSvc 经 TUN 下载）。
     */
    static void prefetchSelected(Context c) {
        if (KernelStateFile.isOn(c)) {
            return;
        }
        new Thread(() -> {
            try {
                Store.ConfigMeta meta = Store.selected(c);
                if (meta == null) return;
                String content = Store.read(c, meta.id);
                if (content == null) return;
                String runtime;
                try {
                    runtime = ConfigCompiler.compileSingBox(
                            c, content, meta.id).text;
                } catch (Exception e) {
                    runtime = content; // 仅预取收集，不喂内核
                }
                String[] stripped = new String[1];
                stripDisabled(runtime,
                        Prefs.disabledRuleSets(c, meta.id), stripped);
                runtime = stripped[0];
                ensureBundled(c, collect(runtime));
                if (!Prefs.ruleSetAutoUpdate(c)) {
                    Box.appendLog("rule-set prefetch skipped: "
                            + "auto-update off");
                    return;
                }
                List<RemoteSet> missing = new ArrayList<>();
                localize(dir(c), runtime, missing, null);
                if (!missing.isEmpty()) {
                    Box.appendLog("rule-set prefetch direct: "
                            + missing.size() + " missing");
                    downloadAllAuto(c, dir(c), missing, 8000, 20000);
                }
            } catch (Throwable ignored) { }
        }, "rule-set-prefetch").start();
    }
}
