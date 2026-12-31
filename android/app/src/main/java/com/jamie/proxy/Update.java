package com.jamie.proxy;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * 检查更新（照 Keyo 那套）：查 GitHub 最新 Release，比对版本，
 * 有新版下载 APK，校验包名/版本/签名证书（与当前安装一致，
 * 当前 debug 签名同理）后拉起系统安装。失败不假装已是最新，
 * 界面给打开 Release 页的真实入口。
 * 打开软件自动检查（开关开时每次冷启动查）；同一版本
 * 点稍后后当天不再弹，下次打开（次日）或更新版本再弹。
 * 下载走 Release 直链 DOWNLOAD_BASE+tag/Prowl-tag.apk，
 * 应用内直下跟随重定向到 CDN，不跳浏览器。
 */
final class Update {
    static final String LATEST_API =
            "https://api.github.com/repos/guguli685-creator/Prowl/releases/latest";
    static final String LATEST_PAGE =
            "https://github.com/guguli685-creator/Prowl/releases/latest";
    static final String DOWNLOAD_BASE =
            "https://github.com/guguli685-creator/Prowl/releases/download/";
    static final String RELEASES_PAGE =
            "https://github.com/guguli685-creator/Prowl/releases";
    // 更新通道不依赖当前分流模式：已连接时运行副本有
    // 本应用 github 域名经代理入口规则（Store.finalizeRuntime）；
    // 未连接/直连模式 GitHub 不通时按序换镜像直链兜底
    // （2026-12 国内实测可用，校验 sha/包名/签名不变）。
    static final String[] MIRRORS = {
            "https://gh-proxy.com/",
            "https://ghproxy.imciel.com/",
            "https://tvv.tw/",
    };

    // 状态机：idle/checking/latest/available/downloading/ready/error
    static volatile String state = "idle";
    static volatile String tag = "";
    static volatile String version = "";
    static volatile String notes = "";
    static volatile String error = "";
    static volatile String apkUrl = "";
    static volatile String digest = "";
    static volatile int progress = 0;
    static volatile long downloaded = 0;
    static volatile long total = 0;
    private static volatile boolean cancelDownload = false;
    private static volatile HttpURLConnection activeConn;
    static volatile Runnable listener;

    private Update() {}

    private static void changed() {
        Runnable r = listener;
        if (r != null) r.run();
    }

    static boolean autoOn(Context c) {
        // 测试版不认正式版更新渠道，自动检查恒关
        return !App.isTestBuild(c)
                && Prefs.sp(c).getBoolean("auto_update", true);
    }

    static void setAutoOn(Context c, boolean on) {
        Prefs.sp(c).edit().putBoolean("auto_update", on).commit();
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .format(new Date());
    }

    static void snooze(Context c) {
        Prefs.sp(c).edit()
                .putString("update_snooze_version", tag)
                .putString("update_snooze_day", today())
                .commit();
        changed();
    }

    /** 当前版本今天点过稍后：当天不再自动弹。 */
    static boolean snoozedToday(Context c) {
        return !tag.isEmpty()
                && tag.equals(Prefs.sp(c).getString(
                        "update_snooze_version", ""))
                && today().equals(Prefs.sp(c).getString(
                        "update_snooze_day", ""));
    }

    static boolean canInstall(Context c) {
        return Build.VERSION.SDK_INT < 26
                || c.getPackageManager().canRequestPackageInstalls();
    }

    static String currentVersion(Context c) {
        try {
            PackageInfo info = c.getPackageManager()
                    .getPackageInfo(c.getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    static int compare(String a, String b) {
        String[] pa = a.replaceFirst("^v", "").split("[^0-9]+");
        String[] pb = b.replaceFirst("^v", "").split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length && !pa[i].isEmpty()
                    ? Integer.parseInt(pa[i]) : 0;
            int vb = i < pb.length && !pb[i].isEmpty()
                    ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    static boolean validDigest(String d) {
        return d != null && d.matches("[0-9a-fA-F]{64}");
    }

    /** 更新判定单一来源：返回 latest/available/ready。
     *  远程 digest（Release asset 元数据）与已装包哈希
     *  一致不弹不下；与已下载包一致直接 ready 不重下；
     *  digest 缺失回退版本号；同版异哈希（重发修复）
     *  提示；远程更旧不降级提示。 */
    static String decide(String remoteVersion,
            String currentVersion, String remoteDigest,
            String installedHash, String downloadedHash) {
        int cmp = compare(remoteVersion, currentVersion);
        if (validDigest(remoteDigest)) {
            if (remoteDigest.equalsIgnoreCase(installedHash)) {
                return "latest";
            }
            if (cmp < 0) return "latest";
            if (remoteDigest.equalsIgnoreCase(
                    downloadedHash)) {
                return "ready";
            }
            return "available";
        }
        return cmp > 0 ? "available" : "latest";
    }

    static String sha256File(File f) {
        if (f == null || !f.isFile()) return "";
        try {
            MessageDigest md =
                    MessageDigest.getInstance("SHA-256");
            try (InputStream in =
                    new java.io.FileInputStream(f)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            }
            return hex(md.digest());
        } catch (Exception e) {
            return "";
        }
    }

    /** 已装 APK 哈希，缓存于偏好（版本+更新时间键）。 */
    static String installedHash(Context c) {
        try {
            PackageInfo info = c.getPackageManager()
                    .getPackageInfo(c.getPackageName(), 0);
            String key = info.versionName + "|"
                    + info.lastUpdateTime;
            String cachedKey = Prefs.sp(c).getString(
                    "installed_apk_hash_key", "");
            String cached = Prefs.sp(c).getString(
                    "installed_apk_hash", "");
            if (key.equals(cachedKey) && validDigest(cached)) {
                return cached;
            }
            String hash = sha256File(new File(
                    info.applicationInfo.sourceDir));
            if (validDigest(hash)) {
                Prefs.sp(c).edit()
                        .putString("installed_apk_hash_key", key)
                        .putString("installed_apk_hash", hash)
                        .commit();
            }
            return hash;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 检查更新。auto=true（打开软件）时：开关关直接返回，
     * 开则每次冷启动都查——发版当天打开就能查到弹窗，
     * 不被节流挡住；弹窗频率由稍后记录与 Dart 会话判定管。
     * 已下载待装（ready）不重查，免得盖掉待装状态。
     */
    static void check(Context c, boolean auto, Runnable done) {
        if (App.isTestBuild(c)) {
            state = "test";
            error = "";
            changed();
            if (done != null) done.run();
            return;
        }
        if ("checking".equals(state) || "downloading".equals(state)
                || (auto && "ready".equals(state))) {
            if (done != null) done.run();
            return;
        }
        if (auto && !autoOn(c)) {
            if (done != null) done.run();
            return;
        }
        state = "checking";
        error = "";
        changed();
        new Thread(() -> {
            try {
                // 主通道不用 API：releases/latest 302 到 tag 页，
                // Location 里就是最新 tag。未认证 API 限流
                // 60 次/小时/IP，代理出口 IP 多人共用必撞 403，
                // 只配当锦上添花（补说明/digest），不能当主路。
                String found = fetchLatestTag();
                if (found.isEmpty())
                    throw new Exception("no tag in redirect");
                tag = found;
                version = tag.replaceFirst("^v", "");
                notes = "";
                digest = "";
                // 直链：releases/download/<tag>/Prowl-<tag>.apk
                apkUrl = DOWNLOAD_BASE + tag + "/Prowl-" + tag + ".apk";
                if (!version.isEmpty()) {
                    // 同版也要拿 digest 比哈希（重发修复
                    // 同版异包要提示，同包不弹）。
                    enrichFromApi();
                    String downloadedHash = sha256File(
                            apkFile(c));
                    state = decide(version, currentVersion(c),
                            digest, installedHash(c),
                            downloadedHash);
                    if ("ready".equals(state)) {
                        progress = 100;
                    }
                    Box.appendLog("update decide state=" + state
                            + " digest="
                            + (validDigest(digest)
                                    ? digest.substring(0, 12)
                                    : "none"));
                    // 弹窗由 Dart 按状态判定（自动开关/稍后/同版
                    // 已弹），这里不再发通知重复打扰。
                } else {
                    state = "latest";
                }
            } catch (Exception e) {
                state = "error";
                error = Prefs.t(c, "updateCheckFailed");
                Box.appendLog("update check failed: " + e);
            } finally {
                changed();
                if (done != null) done.run();
            }
        }, "update-check").start();
    }

    /**
     * 查最新 tag 多通道：GitHub 直达（已连接时经代理入口规则
     * 走代理）失败自动换镜像直链，逐个试到拿到 tag。
     * 每通道手动跟重定向链，任一跳 Location 含 tag 即得。
     */
    private static String fetchLatestTag() throws Exception {
        Exception last = null;
        java.util.List<String> channels = new java.util.ArrayList<>();
        channels.add(LATEST_PAGE);
        for (String m : MIRRORS) channels.add(m + LATEST_PAGE);
        for (String url : channels) {
            try {
                String tag = fetchTagFrom(url);
                if (!tag.isEmpty()) {
                    Box.appendLog("update check channel ok: "
                            + channelName(url));
                    return tag;
                }
                last = new Exception("no tag: " + channelName(url));
            } catch (Exception e) {
                last = e;
                Box.appendLog("update check channel fail "
                        + channelName(url) + ": " + e);
            }
        }
        throw last == null ? new Exception("no channel") : last;
    }

    private static String channelName(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String fetchTagFrom(String start) throws Exception {
        String url = start;
        for (int hop = 0; hop < 6; hop++) {
            String tag = parseTag(url);
            if (!tag.isEmpty()) return tag;
            HttpURLConnection conn = open(url);
            try {
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(10000);
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                String loc = conn.getHeaderField("Location");
                tag = parseTag(loc);
                if (!tag.isEmpty()) return tag;
                if (code < 300 || code >= 400 || loc == null
                        || loc.isEmpty())
                    throw new Exception("HTTP " + code);
                url = new URL(new URL(url), loc).toString();
            } finally {
                conn.disconnect();
            }
        }
        return "";
    }

    /** .../releases/tag/v0.46 -> v0.46；异常一律返回空不崩。 */
    static String parseTag(String location) {
        if (location == null) return "";
        int i = location.indexOf("/releases/tag/");
        if (i < 0) return "";
        String rest = location.substring(i + "/releases/tag/".length());
        int cut = rest.length();
        for (char sep : new char[] {'/', '?', '#'}) {
            int j = rest.indexOf(sep);
            if (j >= 0 && j < cut) cut = j;
        }
        String t = rest.substring(0, cut).trim();
        // tag 至少含一个数字且只含安全字符，否则视为异常
        if (t.isEmpty() || !t.matches("[A-Za-z0-9._-]*[0-9][A-Za-z0-9._-]*"))
            return "";
        return t;
    }

    /**
     * 锦上添花：有新版时尝试 API 补更新说明与 asset digest。
     * 拿不到（403 限流/超时）不算失败，说明留空、跳过 digest
     * 校验，包名/版本/签名校验照旧。
     */
    private static void enrichFromApi() {
        HttpURLConnection conn = null;
        try {
            conn = open(LATEST_API);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept",
                    "application/vnd.github+json");
            if (conn.getResponseCode() != 200) return;
            String body;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                body = out.toString(StandardCharsets.UTF_8.name());
            }
            JSONObject root = new JSONObject(body);
            if (!tag.equals(root.optString("tag_name", ""))) return;
            notes = root.optString("body", "");
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (name.equals("Prowl-" + tag + ".apk")) {
                        // 下载地址保持拼好的直链，只取 digest。
                        digest = a.optString("digest", "")
                                .replaceFirst("^sha256:", "");
                        break;
                    }
                }
            }
        } catch (Exception e) {
            Box.appendLog("update enrich skipped: " + e);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static File apkFile(Context c) {
        File dir = new File(c.getCacheDir(), "updates");
        if (!dir.exists()) dir.mkdirs();
        String safe = tag.isEmpty() ? "latest"
                : tag.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(dir, "Prowl-" + safe + ".apk");
    }

    /**
     * 下载新版 APK，进度经 listener 推快照；取消真取消。
     * 返回 started/downloading/noUrl，Dart 据此立刻反馈，
     * 不许点了没反应（旧版静默 return 是断点之一）。
     */
    static String download(Context c) {
        if (App.isTestBuild(c)) return "test";
        Box.appendLog("update download click state=" + state
                + " tag=" + tag);
        if ("downloading".equals(state)) return "downloading";
        if (apkUrl.isEmpty()) {
            Box.appendLog("update download noUrl");
            return "noUrl";
        }
        state = "downloading";
        error = "";
        progress = 0;
        downloaded = 0;
        total = 0;
        cancelDownload = false;
        changed();
        Box.appendLog("update download start " + apkUrl);
        new Thread(() -> {
            HttpURLConnection conn = null;
            File target = apkFile(c);
            File part = new File(target.getParentFile(),
                    target.getName() + ".part");
            try {
                if (target.isFile() && verify(c, target)
                        && (!validDigest(digest)
                                || digest.equalsIgnoreCase(
                                        sha256File(target)))) {
                    Box.appendLog("update download cached ready"
                            + " same-hash no redownload");
                    state = "ready";
                    progress = 100;
                    changed();
                    return;
                }
                // 多通道：GitHub 直链（已连接经代理入口）失败
                // 自动换镜像直链，逐个试；校验不变。
                java.util.List<String> channels =
                        new java.util.ArrayList<>();
                channels.add(apkUrl);
                for (String m : MIRRORS) channels.add(m + apkUrl);
                Exception lastFail = null;
                boolean got = false;
                for (String url : channels) {
                    if (cancelDownload) break;
                    try {
                        progress = 0;
                        downloaded = 0;
                        total = 0;
                        changed();
                        conn = open(url);
                        activeConn = conn;
                        int code = conn.getResponseCode();
                        if (code != 200)
                            throw new Exception("HTTP " + code);
                        total = conn.getContentLengthLong();
                        MessageDigest md =
                                MessageDigest.getInstance("SHA-256");
                        long lastPush = 0;
                        try (InputStream in = conn.getInputStream();
                                FileOutputStream out =
                                        new FileOutputStream(part)) {
                            byte[] buf = new byte[32768];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                if (cancelDownload) break;
                                out.write(buf, 0, n);
                                md.update(buf, 0, n);
                                downloaded += n;
                                if (downloaded > 128L * 1024 * 1024)
                                    throw new Exception("file too large");
                                if (total > 0) progress =
                                        (int) (downloaded * 100 / total);
                                long now = System.currentTimeMillis();
                                if (now - lastPush > 300) {
                                    lastPush = now;
                                    changed();
                                }
                            }
                        }
                        if (cancelDownload) break;
                        if (downloaded == 0)
                            throw new Exception("empty file");
                        if (!digest.isEmpty() && !digest.equalsIgnoreCase(
                                hex(md.digest())))
                            throw new Exception("sha256 mismatch");
                        got = true;
                        Box.appendLog("update download channel ok: "
                                + channelName(url));
                        break;
                    } catch (Exception e) {
                        lastFail = e;
                        part.delete();
                        Box.appendLog("update download channel fail "
                                + channelName(url) + ": " + e);
                    } finally {
                        activeConn = null;
                        if (conn != null) conn.disconnect();
                        conn = null;
                    }
                }
                if (cancelDownload) {
                    part.delete();
                    state = "available";
                    progress = 0;
                    downloaded = 0;
                    changed();
                    return;
                }
                if (!got) throw lastFail == null
                        ? new Exception("no channel") : lastFail;
                if (target.exists()) target.delete();
                if (!part.renameTo(target))
                    throw new Exception("rename failed");
                if (!verify(c, target)) {
                    target.delete();
                    throw new Exception("package verify failed");
                }
                progress = 100;
                state = "ready";
                Box.appendLog("update download done verified bytes="
                        + downloaded);
            } catch (Exception e) {
                if (cancelDownload) {
                    part.delete();
                    state = "available";
                    progress = 0;
                    downloaded = 0;
                } else {
                    state = "error";
                    error = Prefs.t(c, "updateDownloadFailed");
                    Box.appendLog("update download failed: " + e);
                }
            } finally {
                activeConn = null;
                if (conn != null) conn.disconnect();
                changed();
            }
        }, "update-download").start();
        return "started";
    }

    static void cancel() {
        Box.appendLog("update download cancel");
        cancelDownload = true;
        HttpURLConnection conn = activeConn;
        if (conn != null) conn.disconnect();
    }

    /** 包名、版本、签名证书与当前安装一致才装。 */
    private static boolean verify(Context c, File apk) {
        try {
            PackageManager pm = c.getPackageManager();
            int flags = PackageManager.GET_SIGNING_CERTIFICATES;
            PackageInfo archive = pm.getPackageArchiveInfo(
                    apk.getAbsolutePath(), flags);
            if (archive == null) return false;
            if (!c.getPackageName().equals(archive.packageName))
                return false;
            if (archive.versionName == null
                    || compare(archive.versionName,
                            currentVersion(c)) <= 0)
                return false;
            if (!version.isEmpty()
                    && compare(archive.versionName, version) != 0)
                return false;
            PackageInfo current = pm.getPackageInfo(
                    c.getPackageName(), flags);
            byte[] a = firstCert(archive);
            byte[] b = firstCert(current);
            return a != null && b != null && Arrays.equals(a, b);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] firstCert(PackageInfo info) {
        try {
            if (info.signingInfo != null) {
                Signature[] sigs = info.signingInfo.getApkContentsSigners();
                if (sigs != null && sigs.length > 0)
                    return sigs[0].toByteArray();
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** 拉起系统安装；无安装权限先跳系统授权页。返回状态串。 */
    static String install(Context c) {
        if (App.isTestBuild(c)) return "test";
        File apk = apkFile(c);
        Box.appendLog("update install click exists=" + apk.isFile());
        if (!apk.isFile() || !verify(c, apk)) {
            Box.appendLog("update install notReady verify failed");
            return "notReady";
        }
        if (Build.VERSION.SDK_INT >= 26
                && !c.getPackageManager().canRequestPackageInstalls()) {
            Intent it = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + c.getPackageName()));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(it);
            Box.appendLog("update install needPermission");
            return "needPermission";
        }
        Uri uri = FileProvider.getUriForFile(c,
                c.getPackageName() + ".fileprovider", apk);
        Intent it = new Intent(Intent.ACTION_VIEW);
        it.setDataAndType(uri,
                "application/vnd.android.package-archive");
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        c.startActivity(it);
        Box.appendLog("update install launched");
        return "installing";
    }

    private static HttpURLConnection open(String address) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL(address).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "Prowl");
        conn.setInstanceFollowRedirects(true);
        return conn;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
