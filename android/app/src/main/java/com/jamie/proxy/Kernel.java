package com.jamie.proxy;

import android.content.Context;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 统一内核接口（三核地基，吸收 concord-net/FlClash 的
 * capabilities 结构，代码为本项目自写）。
 *
 * 壳只认这层接口：start/stop/reload/select/urlTest/
 * connections/traffic/logs/version/capabilities。
 * 本期 sing-box 实现；mihomo/Concord 下期同接口接入，
 * 自定义包清单声明同形 capabilities，UI 按能力显隐，
 * 不支持的不显示、不做假事件。
 */
interface Kernel {
    String id();
    String name();
    String version(Context c);
    /** 配置格式：singboxJson / clashYaml。 */
    String configFormat();
    /** builtin / custom。 */
    String source();
    boolean available();
    /** 能力声明：协议/传输/规则/功能标签。 */
    List<String> capabilities();

    boolean selectOutbound(String group, String tag);
    boolean urlTest(List<String[]> items);
    boolean tcpTest(Context c);
    void connectClient(Context c);
    void clearRemoteLogs();
    /** 校验配置文本，null=通过，否则错误信息。 */
    String checkConfig(Context c, String content);
}

/** 内核注册表：一处管理三核+自定义，胶囊列表由此生成。 */
final class Kernels {
    private Kernels() {}

    static final String SING_BOX = "sing-box";
    static final String MIHOMO = "mihomo";
    static final String CONCORD = "concord";

    /** 当前启用内核 id（Prefs 一处存，默认 sing-box）。 */
    static String currentId(Context c) {
        String id = Prefs.sp(c).getString("kernelId", SING_BOX);
        if (SING_BOX.equals(id) || MIHOMO.equals(id)
                || CONCORD.equals(id)) return id;
        org.json.JSONObject item = CustomKernels.find(c, id);
        if (item != null) return id;
        return SING_BOX;
    }

    /** 当前启用实际跑的引擎（自定义包映射 baseEngine）。 */
    static String baseEngineId(Context c) {
        String id = currentId(c);
        if (SING_BOX.equals(id) || MIHOMO.equals(id)
                || CONCORD.equals(id)) return id;
        org.json.JSONObject item = CustomKernels.find(c, id);
        String base = item == null ? ""
                : item.optString("baseEngine");
        return MIHOMO.equals(base) || CONCORD.equals(base)
                ? base : SING_BOX;
    }

    static List<Map<String, Object>> snapshotList(Context c) {
        List<Map<String, Object>> out = new ArrayList<>();
        String cur = currentId(c);
        out.add(row(SING_BOX, "sing-box",
                App.coreVersion(c), "singboxJson", "builtin",
                SING_BOX.equals(cur), true, ""));
        out.add(row(MIHOMO, "mihomo", "1.19.36",
                "clashYaml", "builtin",
                MIHOMO.equals(cur), true, ""));
        out.add(row(CONCORD, "Concord", "0.1.1", "clashYaml",
                "builtin", CONCORD.equals(cur), true, ""));
        for (org.json.JSONObject item : CustomKernels.list(c)) {
            String id = item.optString("id");
            boolean avail = true;
            out.add(row(id, item.optString("name"),
                    item.optString("version"),
                    item.optString("format", "clashYaml"),
                    "custom", id.equals(cur), avail,
                    avail ? "" : "comingSoon"));
        }
        return out;
    }

    private static Map<String, Object> row(String id, String name,
            String version, String format, String source,
            boolean enabled, boolean available, String note) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("version", version == null ? "" : version);
        m.put("format", format);
        m.put("source", source);
        m.put("enabled", enabled);
        m.put("available", available);
        m.put("note", note);
        return m;
    }

    static List<String> currentCapabilities(Context c) {
        return current(c).capabilities();
    }

    static Kernel current(Context c) {
        String base = baseEngineId(c);
        if (MIHOMO.equals(base)) return MihomoKernel.INSTANCE;
        if (CONCORD.equals(base)) return ConcordKernel.INSTANCE;
        return SingBoxKernel.INSTANCE;
    }
}

/** sing-box 实现：委托现有 Box/VpnSvc 链，行为不变。 */
final class SingBoxKernel implements Kernel {
    static final SingBoxKernel INSTANCE = new SingBoxKernel();

    @Override public String id() { return Kernels.SING_BOX; }
    @Override public String name() { return "sing-box"; }
    @Override public String version(Context c) {
        return App.coreVersion(c);
    }
    @Override public String configFormat() { return "singboxJson"; }
    @Override public String source() { return "builtin"; }
    @Override public boolean available() { return true; }

    @Override public List<String> capabilities() {
        return Arrays.asList(
                "tun", "urlTest", "connections", "groups",
                "rules", "singboxJson", "clashYamlImport",
                "reality", "vision", "hysteria2", "tuic",
                "shadowtls", "anytls", "wireguard",
                "fakeIp", "quicBlock", "perApp");
    }

    @Override public boolean selectOutbound(String group,
            String tag) {
        return Box.selectOutbound(group, tag);
    }

    @Override public boolean urlTest(List<String[]> items) {
        return Box.urlTestAll(items);
    }

    @Override public boolean tcpTest(Context c) {
        Store.ConfigMeta meta = Store.selected(c);
        String content = meta == null ? null
                : Store.read(c, meta.id);
        return content != null && Box.tcpTest(content);
    }

    @Override public void connectClient(Context c) {
        Box.connectClient(c);
    }

    @Override public void clearRemoteLogs() {
        Box.clearLogsRemote();
    }

    @Override public String checkConfig(Context c,
            String content) {
        try {
            if (!App.ensureLibbox(c)) {
                return "libbox: " + App.libboxError();
            }
            io.nekohasekai.libbox.Libbox.checkConfig(
                    Store.ensureTunInbound(content));
            return null;
        } catch (Throwable e) {
            String msg = e.getMessage();
            return msg == null ? String.valueOf(e) : msg;
        }
    }
}

/** mihomo 实现：c-shared 桥 + external-controller 映射。 */
final class MihomoKernel implements Kernel {
    static final MihomoKernel INSTANCE = new MihomoKernel();

    @Override public String id() { return Kernels.MIHOMO; }
    @Override public String name() { return "mihomo"; }
    @Override public String version(Context c) {
        // 主进程不加载 mihomo .so，版本钉死与桥构建一致
        return App.kernelProcess ? MihomoNative.version()
                : "1.19.36";
    }
    @Override public String configFormat() { return "clashYaml"; }
    @Override public String source() { return "builtin"; }
    @Override public boolean available() { return true; }

    @Override public List<String> capabilities() {
        return Arrays.asList(
                "tun", "urlTest", "connections", "groups",
                "rules", "clashYaml", "reality", "vision",
                "hysteria2", "tuic", "anytls", "wireguard",
                "fakeIp", "quicBlock", "perApp");
    }

    @Override public boolean selectOutbound(String group,
            String tag) {
        return MihomoEngine.selectOutbound(group, tag);
    }

    @Override public boolean urlTest(List<String[]> items) {
        return MihomoEngine.urlTest(items);
    }

    @Override public boolean tcpTest(Context c) {
        Store.ConfigMeta meta = Store.selected(c);
        String content = meta == null ? null
                : Store.read(c, meta.id);
        return content != null && Box.tcpTest(content);
    }

    @Override public void connectClient(Context c) {
        // mihomo 状态由引擎轮询直推账本，无 CommandClient。
    }

    @Override public void clearRemoteLogs() { }

    @Override public String checkConfig(Context c,
            String content) {
        try {
            Store.ConfigMeta meta = Store.selected(c);
            MihomoYaml.Result built = ConfigCompiler.compileYaml(
                    c, "mihomo", content,
                    meta == null ? "" : meta.id, 0, "check", 0).yaml;
            return MihomoNative.check(
                    MihomoEngine.homeDir(c), built.yaml);
        } catch (Throwable e) {
            String msg = e.getMessage();
            return msg == null ? String.valueOf(e) : msg;
        }
    }
}

/** Concord 实现：C ABI + JSON-RPC 事件直推映射。
 *  上游 concord-net/concord 0.1.1（GPL-3.0-or-later）。 */
final class ConcordKernel implements Kernel {
    static final ConcordKernel INSTANCE = new ConcordKernel();

    @Override public String id() { return Kernels.CONCORD; }
    @Override public String name() { return "Concord"; }
    @Override public String version(Context c) { return "0.1.1"; }
    @Override public String configFormat() { return "clashYaml"; }
    @Override public String source() { return "builtin"; }
    @Override public boolean available() { return true; }

    @Override public List<String> capabilities() {
        return Arrays.asList(
                "tun", "urlTest", "connections", "groups",
                "rules", "clashYaml", "reality", "vision",
                "hysteria2", "tuic", "anytls", "wireguard",
                "xhttp", "fakeIp", "quicBlock", "perApp");
    }

    @Override public boolean selectOutbound(String group,
            String tag) {
        return ConcordEngine.selectOutbound(group, tag);
    }

    @Override public boolean urlTest(List<String[]> items) {
        return ConcordEngine.urlTest(items);
    }

    @Override public boolean tcpTest(Context c) {
        Store.ConfigMeta meta = Store.selected(c);
        String content = meta == null ? null
                : Store.read(c, meta.id);
        return content != null && Box.tcpTest(content);
    }

    @Override public void connectClient(Context c) {
        // Concord 状态由 JSON-RPC 事件直推账本。
    }

    @Override public void clearRemoteLogs() { }

    @Override public String checkConfig(Context c,
            String content) {
        // 校验走 YAML 生成路（节点不支持计数跳过）；
        // 内核本体 config.apply 时结构化警告跳过坏节点。
        try {
            Store.ConfigMeta meta = Store.selected(c);
            ConfigCompiler.compileYaml(c, "concord", content,
                    meta == null ? "" : meta.id, 0, "check", 0);
            return null;
        } catch (Throwable e) {
            String msg = e.getMessage();
            return msg == null ? String.valueOf(e) : msg;
        }
    }
}
