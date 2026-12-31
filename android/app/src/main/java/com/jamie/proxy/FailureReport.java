package com.jamie.proxy;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 脱敏失败报告：朋友一键复制回传定位。只含内核/阶段/
 * 错误聚合/协议类型计数/Android 版本/旧包共存，
 * 绝不含订阅链接、UUID、节点地址、目标域名/IP 清单。
 */
final class FailureReport {
    private FailureReport() {}

    static String build(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("Prowl failure report\n");
        sb.append("version=").append(Update.currentVersion(c))
                .append('\n');
        sb.append("android=").append(Build.VERSION.RELEASE)
                .append(" api=").append(Build.VERSION.SDK_INT)
                .append(" device=").append(Build.MANUFACTURER)
                .append(' ').append(Build.MODEL).append('\n');
        sb.append("kernelSelected=")
                .append(Kernels.currentId(c))
                .append(" kernelActual=")
                .append(Kernels.baseEngineId(c))
                .append(" switching=")
                .append(KernelClient.isSwitching())
                .append('\n');
        sb.append("state=").append(Box.state)
                .append(" desired=").append(Box.desiredOn)
                .append(" mode=").append(Prefs.mode(c))
                .append(" scope=")
                .append(Prefs.proxyScopeMode(c))
                .append(" ipv6=").append(Prefs.tunIpv6(c))
                .append(" mtu=").append(Prefs.tunMtu(c))
                .append('\n');
        sb.append("oldPackageInstalled=")
                .append(installed(c, "com.jamie.proxy"))
                .append('\n');
        sb.append("lastError=")
                .append(sanitize(Box.lastError))
                .append('\n');
        sb.append("lastErrorDetail=")
                .append(sanitize(Box.lastErrorDetail))
                .append('\n');
        sb.append(configSummary(c)).append('\n');
        String tail = CoreLog.tail(c);
        String[] lines = tail.split("\n");
        // 错误聚合：阶段+结果计数，不逐条目标清单
        Map<String, Integer> agg = new LinkedHashMap<>();
        for (String line : lines) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length >= 5
                    && ("fail".equals(parts[4])
                            || "warn".equals(parts[4])
                            || "timeout".equals(parts[4]))) {
                String key = parts[2] + "/" + parts[3]
                        + "/" + parts[4];
                agg.merge(key, 1, Integer::sum);
            }
        }
        sb.append("errorAgg=").append(agg).append('\n');
        sb.append("--- core log tail (sanitized) ---\n");
        int from = Math.max(0, lines.length - 60);
        for (int i = from; i < lines.length; i++) {
            if (!lines[i].trim().isEmpty()) {
                sb.append(sanitize(lines[i])).append('\n');
            }
        }
        return sb.toString();
    }

    private static boolean installed(Context c, String pkg) {
        try {
            PackageInfo info = c.getPackageManager()
                    .getPackageInfo(pkg, 0);
            return info != null;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 节点只报协议类型计数与组数，不报名称/地址。 */
    private static String configSummary(Context c) {
        try {
            Store.ConfigMeta meta = Store.selected(c);
            if (meta == null) return "config=none";
            String content = Store.read(c, meta.id);
            if (content == null) return "config=unreadable";
            JSONObject root = new JSONObject(content);
            JSONArray outs = root.optJSONArray("outbounds");
            Map<String, Integer> types = new LinkedHashMap<>();
            int groups = 0;
            int nodes = 0;
            if (outs != null) {
                for (int i = 0; i < outs.length(); i++) {
                    JSONObject o = outs.optJSONObject(i);
                    if (o == null) continue;
                    String type = o.optString("type");
                    if ("selector".equals(type)
                            || "urltest".equals(type)) {
                        groups++;
                    } else if (!"direct".equals(type)
                            && !"block".equals(type)
                            && !"dns".equals(type)) {
                        nodes++;
                        types.merge(type, 1, Integer::sum);
                    }
                }
            }
            return "configNodes=" + nodes + " groups=" + groups
                    + " protocolTypes=" + types
                    + " isSub=" + meta.isSub
                    + " rawMode=" + meta.rawMode;
        } catch (Throwable e) {
            return "config=parse-failed";
        }
    }

    static String sanitize(String s) {
        if (s == null) return "";
        String out = s;
        out = out.replaceAll("https?://\\S+", "<url>");
        out = out.replaceAll(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"
                        + "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
                "<uuid>");
        out = out.replaceAll(
                "(?i)(secret|password|token|uuid)=\\S+",
                "$1=<redacted>");
        // 节点/组名不进报告
        out = out.replaceAll(
                "\\b(want|now|target|entry|host|dest)=\\S+",
                "$1=<name>");
        // 公网 IP 脱敏，保留 TUN/DNS 基础设施地址
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
                .matcher(out);
        StringBuffer buf = new StringBuffer();
        while (m.find()) {
            String ip = m.group();
            boolean keep = ip.startsWith("172.19.")
                    || ip.startsWith("198.18.")
                    || ip.startsWith("10.")
                    || ip.startsWith("192.168.")
                    || ip.equals("223.5.5.5")
                    || ip.equals("119.29.29.29")
                    || ip.equals("1.1.1.1")
                    || ip.equals("8.8.8.8")
                    || ip.equals("127.0.0.1");
            m.appendReplacement(buf,
                    keep ? ip : "<ip>");
        }
        m.appendTail(buf);
        out = buf.toString();
        // 域名脱敏（保留基础设施 DoH 域名）
        out = out.replaceAll(
                "\\b(?!doh\\.pub\\b|dns\\.alidns\\.com\\b)"
                        + "[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+"
                        + "(?::\\d+)?\\b",
                "<host>");
        return out;
    }
}
