package com.jamie.proxy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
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
 * 自动检查每天一次；同一版本点稍后后当天不再弹。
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
    static volatile boolean prompt = false;
    private static volatile boolean cancelDownload = false;
    private static volatile HttpURLConnection activeConn;
    static volatile Runnable listener;

    private Update() {}

    private static void changed() {
        Runnable r = listener;
        if (r != null) r.run();
    }

    static boolean autoOn(Context c) {
        return Prefs.sp(c).getBoolean("auto_update", true);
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
        prompt = false;
        changed();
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

    /** 检查更新。auto=true 时节流：关自动/24h 内查过直接返回。 */
    static void check(Context c, boolean auto, Runnable done) {
        if ("checking".equals(state) || "downloading".equals(state)) {
            if (done != null) done.run();
            return;
        }
        if (auto) {
            if (!autoOn(c)) { if (done != null) done.run(); return; }
            long last = Prefs.sp(c).getLong("update_last_check", 0);
            if (System.currentTimeMillis() - last < 24L * 3600 * 1000) {
                if (done != null) done.run();
                return;
            }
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
                apkUrl = DOWNLOAD_BASE + tag + "/Prowl-" + tag + ".apk";
                Prefs.sp(c).edit().putLong("update_last_check",
                        System.currentTimeMillis()).commit();
                if (!version.isEmpty()
                        && compare(version, currentVersion(c)) > 0) {
                    enrichFromApi();
                    state = "available";
                    boolean snoozed = tag.equals(Prefs.sp(c).getString(
                            "update_snooze_version", ""))
                            && today().equals(Prefs.sp(c).getString(
                                    "update_snooze_day", ""));
                    if (auto && !snoozed) {
                        prompt = true;
                        notifyNewVersion(c);
                    }
                } else {
                    state = "latest";
                    prompt = false;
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

    /** 不跟随重定向请求 releases/latest，从 Location 解析 tag。 */
    private static String fetchLatestTag() throws Exception {
        HttpURLConnection conn = open(LATEST_PAGE);
        try {
            conn.setInstanceFollowRedirects(false);
            int code = conn.getResponseCode();
            if (code < 300 || code >= 400)
                throw new Exception("HTTP " + code);
            return parseTag(conn.getHeaderField("Location"));
        } finally {
            conn.disconnect();
        }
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
                        String url = a.optString(
                                "browser_download_url", "");
                        if (!url.isEmpty()) apkUrl = url;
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

    private static void notifyNewVersion(Context c) {
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel("update",
                    Prefs.t(c, "appName"),
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
            Intent open = new Intent(c, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 7, open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(c, "update")
                    .setSmallIcon(R.drawable.ic_stat)
                    .setColor(Prefs.accent(c))
                    .setContentTitle(Prefs.t(c, "appName"))
                    .setContentText(Prefs.t(c, "newVersion") + " " + tag)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .build();
            nm.notify(41, n);
        } catch (Throwable ignored) { }
    }

    private static File apkFile(Context c) {
        File dir = new File(c.getCacheDir(), "updates");
        if (!dir.exists()) dir.mkdirs();
        String safe = tag.isEmpty() ? "latest"
                : tag.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(dir, "Prowl-" + safe + ".apk");
    }

    /** 下载新版 APK，进度经 listener 推快照；取消真取消。 */
    static void download(Context c) {
        if ("downloading".equals(state) || apkUrl.isEmpty()) return;
        state = "downloading";
        error = "";
        progress = 0;
        downloaded = 0;
        total = 0;
        cancelDownload = false;
        changed();
        new Thread(() -> {
            HttpURLConnection conn = null;
            File target = apkFile(c);
            File part = new File(target.getParentFile(),
                    target.getName() + ".part");
            try {
                if (target.isFile() && verify(c, target)) {
                    state = "ready";
                    progress = 100;
                    changed();
                    return;
                }
                conn = open(apkUrl);
                activeConn = conn;
                int code = conn.getResponseCode();
                if (code != 200) throw new Exception("HTTP " + code);
                total = conn.getContentLengthLong();
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long lastPush = 0;
                try (InputStream in = conn.getInputStream();
                        FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelDownload) {
                            part.delete();
                            state = "available";
                            progress = 0;
                            downloaded = 0;
                            changed();
                            return;
                        }
                        out.write(buf, 0, n);
                        md.update(buf, 0, n);
                        downloaded += n;
                        if (downloaded > 128L * 1024 * 1024)
                            throw new Exception("file too large");
                        if (total > 0)
                            progress = (int) (downloaded * 100 / total);
                        long now = System.currentTimeMillis();
                        if (now - lastPush > 300) {
                            lastPush = now;
                            changed();
                        }
                    }
                }
                if (downloaded == 0) throw new Exception("empty file");
                if (!digest.isEmpty()
                        && !digest.equalsIgnoreCase(hex(md.digest()))) {
                    part.delete();
                    throw new Exception("sha256 mismatch");
                }
                if (target.exists()) target.delete();
                if (!part.renameTo(target))
                    throw new Exception("rename failed");
                if (!verify(c, target)) {
                    target.delete();
                    throw new Exception("package verify failed");
                }
                progress = 100;
                state = "ready";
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
    }

    static void cancel() {
        cancelDownload = true;
        HttpURLConnection conn = activeConn;
        if (conn != null) conn.disconnect();
    }

    /** 包名、版本、签名证书与当前安装一致才装。 */
    private static boolean verify(Context c, File apk) {
        try {
            PackageManager pm = c.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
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
            if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
                Signature[] sigs = info.signingInfo.getApkContentsSigners();
                if (sigs != null && sigs.length > 0)
                    return sigs[0].toByteArray();
                return null;
            }
            if (info.signatures != null && info.signatures.length > 0)
                return info.signatures[0].toByteArray();
        } catch (Exception ignored) { }
        return null;
    }

    /** 拉起系统安装；无安装权限先跳系统授权页。返回状态串。 */
    static String install(Context c) {
        File apk = apkFile(c);
        if (!apk.isFile() || !verify(c, apk)) return "notReady";
        if (Build.VERSION.SDK_INT >= 26
                && !c.getPackageManager().canRequestPackageInstalls()) {
            Intent it = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + c.getPackageName()));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(it);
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
