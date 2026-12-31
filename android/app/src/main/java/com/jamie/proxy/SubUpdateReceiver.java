package com.jamie.proxy;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 订阅自动更新：AlarmManager 真调度（开机重排），抓取→解析→libbox
 * 校验→才写盘；失败保留旧配置并写诊断日志。
 */
public class SubUpdateReceiver extends BroadcastReceiver {
    /** 多订阅同时到期：最多 3 个并发抓取，写盘在 Store 锁内串行，
     *  失败互不影响。 */
    private static final java.util.concurrent.Semaphore UPDATE_SLOTS =
            new java.util.concurrent.Semaphore(3);
    static final String ACTION = "com.jamie.proxy.SUB_UPDATE";

    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            scheduleAll(context);
            // 开机自动连接（默认关）：有配置且 VPN 已授权才真连，
            // 未授权不绕过、只记日志等用户打开应用授权。
            try {
                if (Prefs.autoConnect(context)
                        && Store.selected(context) != null) {
                    if (android.net.VpnService.prepare(context)
                            == null) {
                        Intent start = new Intent(context,
                                VpnSvc.class)
                                .setAction(VpnSvc.ACTION_START);
                        if (android.os.Build.VERSION.SDK_INT
                                >= android.os.Build.VERSION_CODES.O) {
                            context.startForegroundService(start);
                        } else {
                            context.startService(start);
                        }
                        Box.appendLog("开机自动连接：已启动");
                    } else {
                        Box.appendLog("开机自动连接：VPN 未授权，"
                                + "打开应用授权后可用");
                    }
                }
            } catch (Throwable e) {
                Box.appendLog("开机自动连接失败：" + e);
            }
            return;
        }
        String id = intent.getStringExtra("id");
        if (id == null) return;
        final PendingResult pending = goAsync();
        new Thread(() -> {
            boolean acquired = false;
            try {
                UPDATE_SLOTS.acquire();
                acquired = true;
                updateOne(context, id);
            } catch (InterruptedException ignored) {
            } finally {
                if (acquired) UPDATE_SLOTS.release();
                pending.finish();
            }
        }, "sub-auto-update").start();
    }

    static final String UNCHANGED = "unchanged";

    static String sha256(String content) {
        return RuleSets.sha256(content == null ? "" : content);
    }

    /** 内容哈希相同跳过重载（纯判定，测试同口径）。 */
    static boolean sameContent(String existing,
            String incoming) {
        return existing != null && incoming != null
                && sha256(existing).equals(sha256(incoming));
    }

    /** 抓取并更新一份订阅；成功返回 null，无变化返回
     *  UNCHANGED，失败返回原因（旧配置保留）。 */
    static String updateOne(Context c, String id) {
        Store.ConfigMeta meta = Store.get(c, id);
        if (meta == null || !meta.isSub) return "不是订阅配置";
        try {
            String[] fetched = fetch(meta.url);
            String raw = fetched[0];
            java.util.List<String> warnings =
                    new java.util.ArrayList<>();
            String content = SubParser.convert(c, raw, warnings);
            for (String w : warnings) {
                Box.appendLog("订阅更新提示：" + w);
            }
            String mergedInfo = Store.mergeSubInfo(fetched[2],
                    Store.extractSubInfo(content));
            if (!mergedInfo.isEmpty()) meta.subInfo = mergedInfo;
            if (Prefs.dedupeOnUpdate(c)) {
                int[] removed = new int[1];
                content = Store.dedupeNodes(content, removed);
                if (removed[0] > 0) {
                    Box.appendLog("订阅去重：去掉 " + removed[0]
                            + " 个重复节点");
                }
            }
            String existing = Store.read(c, id);
            if (sameContent(existing, content)) {
                // 同哈希：只更新检查时间与流量信息，
                // 不校验/不写盘/不重载/不弹窗提示更新。
                meta.lastUpdate = System.currentTimeMillis();
                Store.saveMeta(c, meta);
                Box.appendLog("订阅无变化（同哈希 "
                        + sha256(content).substring(0, 12)
                        + "），跳过重载：" + meta.name);
                Box.notifyChanged();
                return UNCHANGED;
            }
            String checkErr = KernelClient.checkConfigSync(
                    c, Store.ensureTunInbound(content));
            if (checkErr != null) return checkErr;
            if (!Store.writeContent(c, id, content)) return "写入失败";
            String subInfo = meta.subInfo;
            meta = Store.get(c, id);
            if (meta != null) {
                meta.lastUpdate = System.currentTimeMillis();
                meta.subInfo = subInfo;
                Store.saveMeta(c, meta);
            }
            Box.appendLog("订阅已更新：" + meta.name);
            Store.ConfigMeta sel = Store.selected(c);
            if (sel != null && sel.id.equals(id)
                    && KernelStateFile.isOn(c)) {
                Intent reload = new Intent(c, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_RELOAD);
                c.startService(reload);
            }
            Box.notifyChanged();
            return null;
        } catch (Throwable e) {
            String msg = e.getMessage() == null
                    ? String.valueOf(e) : e.getMessage();
            Box.appendLog("订阅更新失败（保留旧配置）：" + meta.name
                    + "：" + msg);
            return msg;
        }
    }

    /**
     * 返回 [正文, 订阅名(可空), subscription-userinfo(可空)]。
     * 不同面板按 UA 返回不同格式：sing-box UA 拿到网页/未知内容时
     * 依次换 Clash/v2ray UA 重试；HTML 跳转跟一跳；gzip 解压。
     * 诊断日志只记状态/类型/大小，绝不记链接与内容。
     */
    static String[] fetch(String url) throws Exception {
        String[] uas = {"sing-box", "clash.meta/v1.19.0",
                "v2rayN/7.0", "Mozilla/5.0"};
        String[] last = null;
        String[] usable = null;
        Exception lastError = null;
        for (String ua : uas) {
            try {
                String[] r = fetchOnce(url.trim(), ua, 0);
                String type = SubParser.sniffType(r[0]);
                Box.appendLog("订阅抓取 ua=" + ua + " type=" + type
                        + " bytes=" + r[0].length()
                        + " userinfo=" + (!r[2].isEmpty()));
                if (!"html".equals(type) && !"unknown".equals(type)
                        && !"empty".equals(type)) {
                    // 面板常只给 Clash UA 发 subscription-userinfo 头；
                    // 首个可用正文先留住，缺头时继续换 UA 只为补头
                    if (usable == null) usable = r;
                    if (!r[2].isEmpty()) {
                        usable[2] = r[2];
                        return usable;
                    }
                    continue;
                }
                if (last == null) last = r;
            } catch (Exception e) {
                lastError = e;
                Box.appendLog("订阅抓取失败 ua=" + ua + "："
                        + e.getMessage());
            }
        }
        if (usable != null) return usable;
        if (last != null) return last;
        throw lastError == null ? new Exception("订阅抓取失败") : lastError;
    }

    private static String[] fetchOnce(String url, String ua, int depth)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", ua);
        conn.setRequestProperty("Accept",
                "application/json, text/plain, */*");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        int code = conn.getResponseCode();
        String ctype = conn.getContentType();
        if (code < 200 || code >= 300) {
            Box.appendLog("订阅响应 HTTP " + code + " content-type="
                    + (ctype == null ? "?" : ctype));
            throw new Exception("HTTP " + code
                    + (code == 401 || code == 403
                            ? "（链接可能过期或无权限）" : ""));
        }
        String name = "";
        String disposition = conn.getHeaderField("Content-Disposition");
        if (disposition != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("filename\\*?=(?:UTF-8''|\")?([^\";]+)")
                    .matcher(disposition);
            if (m.find()) {
                name = java.net.URLDecoder.decode(m.group(1).trim(), "UTF-8")
                        .replaceAll("\\.(json|yaml|yml|txt)$", "");
            }
        }
        String profileTitle = conn.getHeaderField("profile-title");
        if (profileTitle != null && !profileTitle.trim().isEmpty()) {
            String v = profileTitle.trim();
            if (v.startsWith("base64:")) {
                try {
                    v = new String(android.util.Base64.decode(
                            v.substring(7), android.util.Base64.DEFAULT),
                            StandardCharsets.UTF_8);
                } catch (Exception ignored) { }
            }
            if (!v.isEmpty()) name = v;
        }
        String userinfo = conn.getHeaderField("subscription-userinfo");
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 5 * 1024 * 1024) {
                throw new Exception("订阅内容过大");
            }
        }
        in.close();
        byte[] bytes = out.toByteArray();
        String encoding = conn.getContentEncoding();
        boolean gzip = (encoding != null
                && encoding.toLowerCase().contains("gzip"))
                || (bytes.length > 2
                        && (bytes[0] & 0xFF) == 0x1F
                        && (bytes[1] & 0xFF) == 0x8B);
        if (gzip) {
            try (java.util.zip.GZIPInputStream gz =
                    new java.util.zip.GZIPInputStream(
                            new java.io.ByteArrayInputStream(bytes))) {
                ByteArrayOutputStream plain = new ByteArrayOutputStream();
                while ((n = gz.read(buf)) > 0) {
                    plain.write(buf, 0, n);
                    if (plain.size() > 5 * 1024 * 1024) {
                        throw new Exception("订阅内容过大");
                    }
                }
                bytes = plain.toByteArray();
            }
        }
        String body = new String(bytes, StandardCharsets.UTF_8);
        // HTML 跳转（meta refresh / location.href）跟一跳
        if (depth == 0 && "html".equals(SubParser.sniffType(body))) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?:url\\s*=|location[^=]*=\\s*)([^\\s<>]+)")
                    .matcher(body);
            if (m.find()) {
                String target = new URL(new URL(url),
                        m.group(1).replaceAll("^['\"]|['\"]$", ""))
                        .toString();
                Box.appendLog("订阅 HTML 跳转，跟随一跳");
                String[] r = fetchOnce(target, ua, depth + 1);
                if (r[1].isEmpty()) r[1] = name;
                if (r[2].isEmpty() && userinfo != null) r[2] = userinfo;
                return r;
            }
        }
        return new String[]{body, name,
                userinfo == null ? "" : userinfo};
    }

    private static PendingIntent pendingIntent(Context c, String id) {
        Intent intent = new Intent(c, SubUpdateReceiver.class)
                .setAction(ACTION)
                .putExtra("id", id);
        return PendingIntent.getBroadcast(c, id.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    static void schedule(Context c, Store.ConfigMeta meta) {
        AlarmManager am = (AlarmManager)
                c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = pendingIntent(c, meta.id);
        am.cancel(pi);
        int globalHours = Prefs.subAutoHours(c);
        if (meta.isSub && globalHours > 0) {
            long interval = globalHours * 3_600_000L;
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + interval, interval, pi);
        }
    }

    /** 删除订阅时注销其自动更新闹钟，不留幽灵登记。 */
    static void cancel(Context c, String id) {
        AlarmManager am = (AlarmManager)
                c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pendingIntent(c, id));
    }

    static void scheduleAll(Context c) {
        for (Store.ConfigMeta meta : Store.list(c)) schedule(c, meta);
    }
}
