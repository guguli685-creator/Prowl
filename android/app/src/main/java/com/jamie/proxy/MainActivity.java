package com.jamie.proxy;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import android.app.ActivityManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.RoundedCorner;
import android.view.Window;
import android.view.WindowInsets;

import androidx.annotation.NonNull;
import androidx.core.view.WindowCompat;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.flutter.embedding.android.FlutterActivity;
import io.flutter.embedding.engine.FlutterEngine;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;

/**
 * Flutter 桥接：界面在 Dart，原生真链路（App/Box/Store/Prefs/VpnSvc）
 * 原样保留。MethodChannel 做动作，EventChannel 推状态快照。
 */
public class MainActivity extends FlutterActivity {
    private static final String METHOD = "com.jamie.proxy/methods";
    private static final String EVENTS = "com.jamie.proxy/events";
    private static final int REQ_VPN = 1001;
    private static final int REQ_FILE = 1002;
    private static final int REQ_NOTIF = 1003;
    private static final int REQ_ROUTE_FILE = 1004;
    private static final int REQ_ROUTE_EXPORT = 1005;
    private static final int REQ_AWA_FILE = 1006;
    private static final int REQ_KERNEL_FILE = 1007;
    private static final int REQ_SCOPE_FILE = 1008;
    private static final int REQ_SCOPE_EXPORT = 1009;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private EventChannel.EventSink sink;
    private long lastPushAt = 0;
    // 后台停推送：退后台后快照全停（内核/通知/自动选择照常），
    // 回前台 onResume 立即全量补推。
    private volatile boolean foreground = true;
    // 增量快照：大块字段哈希未变不重推，Dart 侧合并；
    // 全量推送（冷启动/回前台/getSnapshot）重置哈希对齐。
    private static final String[] BIG_KEYS = {
            "configs", "groups", "connections", "customRoutes",
            "bypassApps", "permissions", "presets",
            "presetServices", "favoriteNodes"};
    private final java.util.Map<String, Integer> lastBlockHash =
            new java.util.HashMap<>();
    // 快照构建移出主线程（v0.56 五千节点压测）：groups 大块
    // 构建 43-49ms/推全在主线程会掉帧。单线程构建池串行
    // 构建、合并待推请求，主线程只 sink.success 发小图；
    // groups/configs 大块另有结构缓存，未变不重建。
    private final java.util.concurrent.ExecutorService snapshotExec =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread th = new Thread(r, "snapshot-build");
                th.setDaemon(true);
                return th;
            });
    private boolean snapshotBuilding = false;
    // getSnapshot 单飞：与事件推送共用同一次构建，不再
    // 冷启动串行建两遍全量快照（FlClash 式合并）。
    private final java.util.List<MethodChannel.Result>
            pendingSnapshotResults = new java.util.ArrayList<>();
    private boolean snapshotPending = false;
    private boolean snapshotPendingForce = false;
    // groups 大块缓存：键=配置身份+有效内容实例+选中+延迟
    // 哈希+模式+展开组，任一变化下一推即重建，不陈旧。
    private String groupsCacheKey;
    private List<Map<String, Object>> groupsCache;
    private String groupsCacheCurrent = "";
    private String groupsCacheEntry = "";
    private String groupsCacheExit = "";
    private String groupsCacheExpanded = "";
    private String configsCacheKey;
    private List<Map<String, Object>> configsCache;
    private MethodChannel.Result pendingVpnResult;
    private MethodChannel.Result pendingImportResult;
    private MethodChannel.Result pendingRouteResult;
    private MethodChannel.Result pendingAwaResult;
    private MethodChannel.Result pendingKernelResult;
    private MethodChannel.Result pendingScopeResult;
    private String pendingScopeExportJson = "";

    private final Box.Listener boxListener = () -> pushSnapshot(false);
    // 一键导入深链待确认：订阅地址只存原生内存，不进快照/日志，
    // Dart 只拿到名称与来源域名弹确认窗，用户点导入才拉取。
    private String deepLinkUrl = "";
    private String deepLinkName = "";
    private String deepLinkHost = "";
    private int deepLinkSeq = 0;
    private static boolean launchAutoTried = false;
    private boolean firstSnapshotLogged = false;

    // 状态栏/导航栏颜色 API35 起弃用（系统强制 edge-to-edge），
    // API<35 仍需显式透明，保留调用。
    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleDeepLink(getIntent());
        KernelClient.bind(this);
        // 启动提速（吸收 FlClash 重活后置）：订阅闹钟重排与
        // 规则集预取不挡首帧，空闲 1.5s 后再做。
        handler.postDelayed(() -> {
            SubUpdateReceiver.scheduleAll(this);
            RuleSets.prefetchSelected(this);
        }, 1500);
        // 延迟旧真值先显，新测回填替换，不开页大片测速中
        if (Box.delays.isEmpty()) {
            Box.delays.putAll(Prefs.delayCache(this));
        }
        // 现代 edge-to-edge：内容延伸到状态栏/导航栏下，
        // 蓝顶栏与状态栏融为一体、底栏与导航栏融为一体，无黑边。
        Window w = getWindow();
        WindowCompat.setDecorFitsSystemWindows(w, false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            w.setStatusBarContrastEnforced(false);
            w.setNavigationBarContrastEnforced(false);
        }
        // 图标对账/位图/通知刷新不堵首帧，首屏后做。
        handler.postDelayed(this::syncAccentSurfaces, 900);
        CoreLog.log(this, "-", "startup", "activity-create",
                System.currentTimeMillis() - App.processStartAt, "");
        // 打开自动连接（默认关）：每进程只试一次，走正常
        // toggleConnect 链（VPN 未授权会弹系统授权，不绕过）
        // 冷启动恢复（v0.80 状态记忆）：上次开着（desired_on=1）
        // 打开应用接着开，与自动连接开关合并一条链；区别是
        // 仅靠记忆恢复时不弹 VPN 授权（未授权就静默不连，
        // 不打扰），自动连接开着才走原授权弹窗。手动关过
        // desired_on=0 永不复活。开机仍只归自动连接开关管。
        boolean rememberedOn = Prefs.desiredOn(this) == 1;
        // 假状态修复（v1.04）：自动连接关时 desired 不恢复、
        // 不冒充已连接；等桥接回报真实 VPN 状态后对账，
        // VPN 真死了清 desired 显示未连接，还活着才已连接。
        if (!launchAutoTried && Prefs.autoConnect(this)
                && rememberedOn) {
            launchAutoTried = true;
            if (Box.desiredOn < 0) Box.desiredOn = 1;
            scheduleDesiredRestore(0);
        } else if (rememberedOn && !Prefs.autoConnect(this)) {
            handler.postDelayed(() -> {
                if (Box.state == Box.STOPPED
                        && !Prefs.autoConnect(this)) {
                    Box.desiredOn = 0;
                    Prefs.setDesiredOn(this, 0);
                    CoreLog.log(this, "-", "fake-state",
                            "cleared", -1,
                            "vpn-dead auto-connect-off");
                    pushSnapshot(true);
                }
            }, 1500);
        }
    }

    /**
     * 选色后全部表面同色：最近任务窗口（图标+标题栏色）、
     * 窗口背景、桌面图标（非手动模式跟强调色）、前台通知。
     */
    @SuppressWarnings("deprecation") // TaskDescription 旧构造，兼容 API<33
    private void syncAccentSurfaces() {
        try {
            reconcileIconAlias();
            int color = Prefs.iconDisplayColor(this);
            // Builder.setIcon 只收资源 id，猫图 Bitmap
            // 只能走旧构造，保留。
            // 后台任务图标与桌面当前图标统一
            android.graphics.Bitmap taskIcon = Prefs.iconStyle(this) > 0
                    ? Prefs.currentIconBitmap(this)
                    : Prefs.catBitmap(this, 192, color);
            setTaskDescription(new ActivityManager.TaskDescription(
                    Prefs.t(this, "appName"), taskIcon, 0xFFFFFFFF));
            getWindow().setBackgroundDrawable(
                    new ColorDrawable(Prefs.bg(this)));
            int style = Prefs.iconStyle(this);
            if (Prefs.consumeIconMigratePending(this)) {
                if (style <= 0) applyIconIndex(Prefs.iconIndex(this));
                else applyIconStyle(style);
            }
            // Box.state 在主进程是镜像可能陈旧；以落盘期望状态为准，
            // 连接中换图标/选色必刷通知，不再留旧图标。
            if (Prefs.desiredOn(this) == 1) {
                startService(new Intent(this, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_REFRESH));
            }
        } catch (Throwable e) {
            Box.appendLog("accent sync failed: " + e);
        }
    }

    @Override
    public void configureFlutterEngine(@NonNull FlutterEngine engine) {
        CoreLog.log(this, "-", "startup", "engine-configure",
                System.currentTimeMillis() - App.processStartAt, "");
        super.configureFlutterEngine(engine);
        new MethodChannel(engine.getDartExecutor().getBinaryMessenger(), METHOD)
                .setMethodCallHandler(this::onMethodCall);
        new EventChannel(engine.getDartExecutor().getBinaryMessenger(), EVENTS)
                .setStreamHandler(new EventChannel.StreamHandler() {
                    @Override public void onListen(Object args,
                                                   EventChannel.EventSink s) {
                        sink = s;
                        pushSnapshot(true);
                    }
                    @Override public void onCancel(Object args) { sink = null; }
                });
        Box.addListener(boxListener);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDeepLink(intent);
        pushSnapshot(true);
    }

    /**
     * 一键导入深链（v0.51 补 Clash 生态短板）：机场面板
     * clash://install-config?url=...&name=...、自有
     * prowl://install-config 同格式、sing-box
     * sing-box://import-remote-profile?url=...#名称。
     * 只登记待确认，不静默导入；地址不写日志。
     */
    private void handleDeepLink(Intent intent) {
        try {
            if (intent == null
                    || !Intent.ACTION_VIEW.equals(intent.getAction())) {
                return;
            }
            Uri data = intent.getData();
            if (data == null) return;
            String scheme = data.getScheme() == null ? ""
                    : data.getScheme().toLowerCase();
            String host = data.getHost() == null ? ""
                    : data.getHost().toLowerCase();
            boolean ok = ("clash".equals(scheme)
                    || "prowl".equals(scheme)
                    || "prowl-test".equals(scheme))
                    && "install-config".equals(host)
                    || "sing-box".equals(scheme)
                    && "import-remote-profile".equals(host);
            if (!ok) return;
            String url = data.getQueryParameter("url");
            if (url == null || url.trim().isEmpty()) return;
            url = url.trim();
            String lower = url.toLowerCase();
            if (!lower.startsWith("http://")
                    && !lower.startsWith("https://")) {
                return;
            }
            String name = data.getQueryParameter("name");
            if ((name == null || name.trim().isEmpty())
                    && data.getFragment() != null) {
                name = data.getFragment();
            }
            String subHost = "";
            try { subHost = new URL(url).getHost(); }
            catch (Exception ignored) { }
            deepLinkUrl = url;
            deepLinkName = name == null ? "" : name.trim();
            deepLinkHost = subHost == null ? "" : subHost;
            deepLinkSeq++;
            Box.appendLog("deep link import request received");
        } catch (Throwable e) {
            Box.appendLog("deep link parse failed: "
                    + e.getClass().getSimpleName());
        }
    }

    @Override protected void onDestroy() {
        Box.removeListener(boxListener);
        KernelClient.unbind(this);
        super.onDestroy();
    }

    private boolean resumedOnce = false;

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        // 冷启动 onCreate 已同步过，首次 resume 不重复跑
        // （猫图描绘+图标别名 IPC）；之后回前台才同步壁纸色。
        if (resumedOnce) syncAccentSurfaces();
        resumedOnce = true;
        // 回前台立即全量补推，后台期间的变化一次对齐
        pushSnapshot(true);
    }

    @Override protected void onPause() {
        foreground = false;
        super.onPause();
    }

    private String t(String key) { return Prefs.t(this, key); }

    /**
     * Dart int 超 int32（如无符号 ARGB 0xFFxxxxxx）经 codec 变 Long，
     * call.<Integer>argument 会 ClassCastException——色盘色轮
     * 「没办法自定义、用了闪退」根因。统一按 Number 取。
     */
    private static int intArg(MethodCall call, String key) {
        Object v = call.argument(key);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    private boolean pushTrailingScheduled = false;

    private void pushSnapshot(boolean force) {
        if (sink == null || !foreground) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastPushAt < 120) {
            // trailing 节流：窗口内事件不丢，窗口末补推一发
            // （旧版直接 return 丢推，要等下一轮 1s 状态才刷新）
            if (!pushTrailingScheduled) {
                pushTrailingScheduled = true;
                handler.postDelayed(() -> {
                    pushTrailingScheduled = false;
                    pushSnapshot(false);
                }, 120 - (now - lastPushAt));
            }
            return;
        }
        lastPushAt = now;
        // 剪贴板只在主线程读（3 秒缓存），构建线程只读缓存值
        clipboardHasLink();
        synchronized (snapshotExec) {
            if (snapshotBuilding) {
                // 构建中合并待推：只记最新一推，force 粘性，
                // 不排队堆积、数据不陈旧（构建完立刻再建一推）
                snapshotPending = true;
                snapshotPendingForce |= force;
                return;
            }
            snapshotBuilding = true;
        }
        snapshotExec.execute(() -> buildAndSend(force));
    }

    /** 后台构建循环：建完回主线程发送，有待推就再建一推。 */
    private void buildAndSend(boolean force) {
        boolean curForce = force;
        while (true) {
            Map<String, Object> snap = null;
            long snapStart = System.currentTimeMillis();
            try { snap = snapshot(curForce); }
            catch (Throwable e) {
                Box.appendLog("snapshot failed: " + e);
                CoreLog.log(this, "-", "startup", "snapshot-failed",
                        System.currentTimeMillis() - snapStart,
                        String.valueOf(e));
                // 失败也必须回 Dart，绝不让冷启动无限等。
                snap = new HashMap<>();
                snap.put("configs", Store.list(this).isEmpty()
                        ? new ArrayList<>()
                        : snapshotConfigsOnly());
                snap.put("_full", false);
            }
            long snapMs = System.currentTimeMillis() - snapStart;
            if (snapMs > 500) {
                CoreLog.log(this, "-", "startup", "snapshot-slow",
                        snapMs, "force=" + curForce);
            }
            if (snap != null) {
                if (!firstSnapshotLogged) {
                    firstSnapshotLogged = true;
                    CoreLog.log(this, "-", "startup", "first-snapshot",
                            System.currentTimeMillis()
                                    - App.processStartAt,
                            "buildMs=" + (System.currentTimeMillis()
                                    - snapStart));
                }
                final Map<String, Object> out = snap;
                java.util.List<MethodChannel.Result> waiting;
                synchronized (snapshotExec) {
                    waiting = new java.util.ArrayList<>(
                            pendingSnapshotResults);
                    pendingSnapshotResults.clear();
                }
                handler.post(() -> {
                    if (sink != null && foreground) {
                        try { sink.success(out); }
                        catch (Throwable e) {
                            Box.appendLog("snapshot send failed: " + e);
                        }
                    }
                    for (MethodChannel.Result r : waiting) {
                        try { r.success(out); }
                        catch (Throwable ignored) { }
                    }
                });
            }
            synchronized (snapshotExec) {
                if (!snapshotPending) {
                    snapshotBuilding = false;
                    return;
                }
                snapshotPending = false;
                curForce = snapshotPendingForce;
                snapshotPendingForce = false;
            }
            if (!foreground) {
                synchronized (snapshotExec) {
                    snapshotBuilding = false;
                }
                return;
            }
        }
    }

    // ---- 状态快照 ----

    /** 快照构建失败兜底：至少把配置列表给 Dart，
     *  不让掉配置/空状态无限等待。 */
    private List<Map<String, Object>> snapshotConfigsOnly() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Store.ConfigMeta c : Store.list(this)) {
            Map<String, Object> cm = new HashMap<>();
            cm.put("id", c.id);
            cm.put("name", c.name);
            cm.put("isSub", c.isSub);
            cm.put("url", c.url);
            cm.put("nodeCount", 0);
            out.add(cm);
        }
        return out;
    }

    private Map<String, Object> snapshot(boolean full) {
        Map<String, Object> m = new HashMap<>();
        m.put("state", Box.state);
        m.put("desiredOn", Box.desiredOn);
        m.put("lastError", Box.lastError);
        m.put("lastErrorDetail", Box.lastErrorDetail);
        m.put("lastErrorKind", Box.lastErrorKind);
        m.put("startedAt", Box.startedAt);
        m.put("uplink", Box.uplink);
        m.put("downlink", Box.downlink);
        m.put("uplinkTotal", Box.uplinkTotal);
        m.put("downlinkTotal", Box.downlinkTotal);
        m.put("connectionsIn", Box.connectionsIn);
        m.put("connectionsOut", Box.connectionsOut);
        m.put("memory", Box.memory);
        // 进程真实占用 PSS（KB->B），每份快照现取，实时准确
        m.put("memoryPss", android.os.Debug.getPss() * 1024L);
        m.put("goroutines", Box.goroutines);

        Store.ConfigMeta meta = Store.selected(this);
        String content = meta == null ? null
                : Store.readCached(this, meta.id);
        m.put("selectedConfigId", meta == null ? "" : meta.id);
        m.put("selectedConfigName", meta == null ? "" : meta.name);

        // configs 大块缓存：元数据列表哈希未变不重建
        java.util.List<Store.ConfigMeta> metaList = Store.list(this);
        StringBuilder ck = new StringBuilder();
        for (Store.ConfigMeta c : metaList) {
            ck.append(c.id).append('|').append(c.name).append('|')
                    .append(c.updated).append('|').append(c.size)
                    .append('|').append(c.lastUpdate).append('|')
                    .append(c.autoUpdate).append('|')
                    .append(c.intervalMin).append('|').append(c.trust)
                    .append('|').append(c.rawMode).append('|')
                    .append(c.isSub).append('|')
                    .append(c.url == null ? 0 : c.url.hashCode())
                    .append('|').append(c.subInfo).append(';');
        }
        String configsKey = ck.toString();
        List<Map<String, Object>> configs;
        if (configsKey.equals(configsCacheKey)
                && configsCache != null) {
            configs = configsCache;
        } else {
        configs = new ArrayList<>();
        for (Store.ConfigMeta c : metaList) {
            Map<String, Object> cm = new HashMap<>();
            cm.put("id", c.id);
            cm.put("name", c.name);
            cm.put("updated", c.updated);
            cm.put("isSub", c.isSub);
            cm.put("url", c.url);
            cm.put("autoUpdate", c.autoUpdate);
            cm.put("intervalMin", c.intervalMin);
            cm.put("trust", c.trust);
            cm.put("rawMode", c.rawMode);
            cm.put("lastUpdate", c.lastUpdate);
            cm.put("size", c.size);
            cm.put("subInfo", c.subInfo);
            String body = Store.readCached(this, c.id);
            cm.put("nodeCount", body == null ? 0 : Store.nodeCountCached(body));
            configs.add(cm);
        }
        configsCacheKey = configsKey;
        configsCache = configs;
        }
        m.put("configs", configs);

        // 首页分组列表（v0.35）：配置自带分组各一行，点开才看
        // 成员，不平铺重复；模板内部服务组不显示。入口/出口
        // 沿入口组选中递归解析到真实节点。
        List<Map<String, Object>> groups = new ArrayList<>();
        String currentNode = "";
        String entryNode = "";
        String exitNode = "";
        String expandedGroup = "";
        // groups 大块缓存键：配置/内容实例/选中/延迟/模式/
        // 展开组任一变化即失效，下一推重建不陈旧；流量类
        // 高频字段不在键内，空闲推送直接命中缓存。
        String groupsKey = null;
        if (content != null) {
            String eff0 = Store.effectiveContent(this, content);
            groupsKey = (meta == null ? "" : meta.id) + "|"
                    + System.identityHashCode(content) + "|"
                    + System.identityHashCode(eff0) + "|"
                    + Box.groupSelected.hashCode() + "|"
                    + Box.delays.size() + ":" + Box.delays.hashCode()
                    + "|" + Prefs.mode(this) + "|"
                    + (meta == null ? ""
                            : Prefs.expandedGroup(this, meta.id));
        }
        if (groupsKey != null && groupsKey.equals(groupsCacheKey)
                && groupsCache != null) {
            groups = groupsCache;
            currentNode = groupsCacheCurrent;
            entryNode = groupsCacheEntry;
            exitNode = groupsCacheExit;
            expandedGroup = groupsCacheExpanded;
        } else if (content != null) {
            String effective = Store.effectiveContent(this, content);
            java.util.Map<String, Store.Group> byTag =
                    new java.util.HashMap<>();
            java.util.Map<String, String> selByTag =
                    new java.util.HashMap<>();
            List<Store.Group> allGroups =
                    Store.displayGroups(this, content);
            for (Store.Group g : allGroups) {
                byTag.put(g.tag, g);
                String sel = Box.groupSelected.get(g.tag);
                if (sel == null || sel.isEmpty()) sel = g.selected;
                boolean valid = false;
                for (String[] item : g.items) {
                    if (item[0].equals(sel)) valid = true;
                }
                if (!valid && !g.items.isEmpty()) {
                    sel = g.items.get(0)[0];
                }
                selByTag.put(g.tag, sel == null ? "" : sel);
            }
            String entryGroup = Store.entryTag(effective);
            expandedGroup = meta == null ? ""
                    : Prefs.expandedGroup(this, meta.id);
            boolean expandedValid = false;
            for (Store.Group g : allGroups) {
                if (!g.internal && g.tag.equals(expandedGroup)) {
                    expandedValid = true;
                }
            }
            if (!expandedValid) expandedGroup = entryGroup;
            for (Store.Group g : allGroups) {
                if (g.internal) continue;
                Map<String, Object> gm = new HashMap<>();
                gm.put("tag", g.tag);
                gm.put("type", g.type);
                gm.put("kind", g.kind);
                gm.put("active", g.tag.equals(entryGroup));
                String selected = selByTag.get(g.tag);
                gm.put("selected", selected);
                gm.put("delay", Store.groupDelay(
                        byTag, selByTag, Box.delays, g.tag));
                List<Map<String, Object>> items = new ArrayList<>();
                for (String[] item : g.items) {
                    Map<String, Object> im = new HashMap<>();
                    im.put("tag", item[0]);
                    Store.Group memberGroup = byTag.get(item[0]);
                    im.put("type", memberGroup != null
                            ? memberGroup.kind : item[1]);
                    if (memberGroup != null) {
                        im.put("current",
                                selByTag.get(item[0]));
                        im.put("delay", Store.groupDelay(
                                byTag, selByTag, Box.delays,
                                item[0]));
                    } else {
                        im.put("delay", Box.delays.get(item[0]));
                    }
                    items.add(im);
                }
                gm.put("items", items);
                groups.add(gm);
            }
            if (!entryGroup.isEmpty()) {
                currentNode = selByTag.getOrDefault(entryGroup, "");
                // 递归解析出口：组->选中->组...到真实节点/direct
                String cur = currentNode;
                java.util.Set<String> seen =
                        new java.util.HashSet<>();
                while (byTag.containsKey(cur) && seen.add(cur)) {
                    String next = selByTag.get(cur);
                    if (next == null || next.isEmpty()) break;
                    cur = next;
                }
                exitNode = cur == null ? "" : cur;
                entryNode = byTag.containsKey(currentNode)
                        ? currentNode : exitNode;
                if (exitNode.isEmpty()) exitNode = currentNode;
                if (Prefs.mode(this) == 2) exitNode = "direct";
            }
            groupsCacheKey = groupsKey;
            groupsCache = groups;
            groupsCacheCurrent = currentNode;
            groupsCacheEntry = entryNode;
            groupsCacheExit = exitNode;
            groupsCacheExpanded = expandedGroup;
        }
        m.put("groups", groups);
        m.put("currentNode", currentNode);
        m.put("entryNode", entryNode);
        m.put("exitNode", exitNode);
        Integer curDelay = exitNode.isEmpty() ? null
                : Box.delays.get(exitNode);
        if ((curDelay == null || curDelay <= 0)
                && !currentNode.isEmpty()) {
            Integer fallback = Box.delays.get(currentNode);
            if (fallback != null && fallback > 0) curDelay = fallback;
        }
        m.put("currentDelay", curDelay);
        m.put("delayKind", Box.delayKind);
        m.put("tcpTesting", Box.tcpTesting);
        m.put("proxyTesting", Box.proxyTesting);
        // 测速分批进度（v0.56）：已测/计划总数，大批量
        // 滚动补测期间 done<total 诚实显示，不假报完成
        m.put("testDone", Box.testProgressDone);
        m.put("testTotal", Box.testProgressTotal);
        m.put("delayAnomaly", Box.delayAnomaly);

        // 活动读连接账本（内核进程事件直推 snapshot+增量，
        // 主进程不碰 libbox Connection 对象）
        List<Map<String, Object>> conns = new ArrayList<>();
        int iconTotal = 0, iconPkg = 0, iconUid = 0,
                iconHit = 0, iconOwner = 0;
        for (Map<String, Object> rec
                : ConnectionLedger.records()) {
            Map<String, Object> cm = new HashMap<>(rec);
            String pkg = String.valueOf(
                    cm.getOrDefault("appPackage", ""));
            Object uidObj = cm.get("uid");
            long uid = uidObj instanceof Number
                    ? ((Number) uidObj).longValue() : 0;
            iconTotal++;
            if (!pkg.isEmpty() && !"null".equals(pkg)) iconPkg++;
            if (uid > 0) iconUid++;
            // 内核进程识别在真机常给空包名/uid（find_process
            // 回调时连接已关或源址对不上）。主进程按四元组
            // 用 getConnectionOwnerUid 再反查一次兜底，
            // 只查未关闭连接，结果按四元组缓存。
            if (uid <= 0) {
                long owner = resolveOwnerUid(cm);
                if (owner > 0) {
                    uid = owner;
                    iconOwner++;
                    cm.put("uid", uid);
                }
            }
            // 内核给的常是进程名（com.x.y:persistent / .sandbox），
            // 直接查包失败图标全占位。归一化：去冒号后缀、逐段
            // 缩短试查；仍不行用 uid 反查包名兜底。
            String connId = String.valueOf(cm.getOrDefault("id", ""));
            String[] app = connAppCache.get(connId);
            if (app == null) {
                app = resolveApp(pkg, uid);
                if (!app[2].isEmpty() && !connId.isEmpty()) {
                    if (connAppCache.size() >= 512) connAppCache.clear();
                    connAppCache.put(connId, app);
                }
            }
            if (!app[2].isEmpty()) iconHit++;
            cm.put("appPackage", app[0]);
            cm.put("appName", app[1]);
            cm.put("appIcon", app[2]);
            conns.add(cm);
        }
        // 图标探针：首轮 + 每 60 秒一行核心日志，
        // total/pkg/uid/owner/icon 五数定位断在哪层。
        long nowMs = System.currentTimeMillis();
        if (iconTotal > 0 && nowMs - lastIconProbeAt > 60_000) {
            lastIconProbeAt = nowMs;
            CoreLog.log(this, "-", "app-icon",
                    iconHit > 0 ? "ok" : "fail", -1,
                    "total=" + iconTotal + " pkg=" + iconPkg
                            + " uid=" + iconUid
                            + " owner=" + iconOwner
                            + " icon=" + iconHit);
        }
        m.put("connections", conns);

        m.put("mode", Prefs.mode(this));
        m.put("rulesMaster", Prefs.rulesMaster(this));
        m.put("rulesCatBuiltin", Prefs.ruleCategoryOn(this, "builtin"));
        m.put("rulesCatBasic", Prefs.ruleCategoryOn(this, "basic"));
        m.put("rulesCatService", Prefs.ruleCategoryOn(this, "service"));
        m.put("rulesCatCustom", Prefs.ruleCategoryOn(this, "custom"));
        m.put("awaOn", Prefs.awaOn(this));
        m.put("awaUpdatedAt", RuleSets.awaUpdatedAt(this));
        m.put("awaDownloading",
                RuleSets.downloading.contains(Store.AWA_URL));
        String awaFail = RuleSets.lastFailure.get(Store.AWA_URL);
        m.put("awaFailure", awaFail == null ? "" : awaFail);
        m.put("awaImported", Prefs.awaImported(this));
        m.put("presetAdBlock", Prefs.adBlock(this));
        m.put("presetQuic", Prefs.blockQuic(this));
        Map<String, Object> presetSvc = new HashMap<>();
        for (String svc : Prefs.DEFAULT_SERVICES) {
            presetSvc.put(svc, Prefs.serviceOn(this, svc));
        }
        m.put("presetServices", presetSvc);
        m.put("customRoutes", Prefs.customRoutes(this));
        m.put("autoUpdate", Update.autoOn(this));
        m.put("updState", Update.state);
        m.put("updTag", Update.tag);
        m.put("updNotes", Update.notes);
        m.put("updError", Update.error);
        m.put("updProgress", Update.progress);
        m.put("updDownloaded", Update.downloaded);
        m.put("updTotal", Update.total);
        m.put("updSnoozed", Update.snoozedToday(this));
        m.put("updCanInstall", Update.canInstall(this));
        m.put("theme", Prefs.themePref(this));
        m.put("themeStyle", Prefs.themeStyle(this));
        m.put("language", Prefs.languagePref(this));
        m.put("insecureTls", Prefs.insecureTls(this));
        m.put("hideTimeout", Prefs.hideTimeout(this));
        m.put("sortByDelay", Prefs.sortByDelay(this));
        m.put("favoriteNodes", Prefs.favoriteNodes(this,
                meta == null ? "" : meta.id));
        m.put("nodeRemarks", Prefs.nodeRemarks(this,
                meta == null ? "" : meta.id));
        m.put("menuCollapsed", Prefs.menuCollapsed(this));
        m.put("expandedGroup", expandedGroup);
        m.put("bypassApps", new ArrayList<>(Prefs.bypassApps(this)));
        m.put("proxyScopeMode", Prefs.proxyScopeMode(this));
        m.put("subAutoHours", Prefs.subAutoHours(this));
        m.put("testUrl", Prefs.testUrl(this));
        m.put("autoTest", Prefs.autoTest(this));
        m.put("dedupeOnUpdate", Prefs.dedupeOnUpdate(this));
        m.put("tunStack", Prefs.tunStack(this));
        m.put("tunMtu", Prefs.tunMtu(this));
        m.put("tunStrict", Prefs.tunStrict(this));
        m.put("tunAutoRoute", Prefs.tunAutoRoute(this));
        m.put("tunIpv6", Prefs.tunIpv6(this));
        m.put("customColor", Prefs.customColor(this));
        m.put("accent", Prefs.accent(this));
        m.put("accentExplicit", Prefs.accentExplicit(this));
        m.put("crashUnread", App.crashUnread(this));
        List<Integer> presets = new ArrayList<>();
        for (int p : Prefs.SEED_PRESETS) presets.add(p);
        m.put("presets", presets);
        m.put("iconStyle", Prefs.iconStyle(this));
        m.put("followSystemFont", Prefs.followSystemFont(this));
        m.put("animations", Prefs.animations(this));
        m.put("navPage", Prefs.navPage(this));
        m.put("guideSeen", Prefs.guideSeen(this));
        m.put("legacyInstalled", legacyInstalled());
        m.put("navShowText", Prefs.navShowText(this));
        m.put("quickSwitch", Prefs.quickSwitch(this));
        m.put("navShowHome", Prefs.navShow(this, "nav_show_home"));
        m.put("navShowConfigs", Prefs.navShow(this, "nav_show_configs"));
        m.put("navShowRules", Prefs.navShow(this, "nav_show_rules"));
        m.put("coreVersion", App.coreVersion(this));
        m.put("kernelId", Kernels.currentId(this));
        m.put("kernels", Kernels.snapshotList(this));
        m.put("kernelCapabilities",
                Kernels.currentCapabilities(this));
        m.put("versionName", App.versionName(this));
        m.put("isTestBuild", App.isTestBuild(this));
        m.put("permissions", permissions());
        // 新手开箱状态：保活/自启/剪贴板检测（只给布尔，
        // 不记录剪贴板内容）
        m.put("batteryIgnoring", batteryIgnoring());
        m.put("keepAliveDismissed", Prefs.keepAliveDismissed(this));
        m.put("autoConnect", Prefs.autoConnect(this));
        // 只读主线程刷新的缓存值：构建线程不碰剪贴板
        m.put("clipboardHasLink", clipCacheVal);
        m.put("deepLinkSeq", deepLinkSeq);
        m.put("deepLinkName", deepLinkName);
        m.put("deepLinkHost", deepLinkHost);
        // 增量：大块哈希未变就摘掉，Dart 合并保留旧值；
        // 全量带 _full 标记，Dart 整表替换并以此对齐哈希。
        synchronized (lastBlockHash) {
            if (full) lastBlockHash.clear();
            for (String k : BIG_KEYS) {
                Object v = m.get(k);
                int h = v == null ? 0 : v.hashCode();
                Integer prev = lastBlockHash.put(k, h);
                if (!full && prev != null && prev == h) m.remove(k);
            }
        }
        m.put("_full", full);
        // codec 边界总闸：快照任意嵌套 JSONObject/JSONArray
        // 全转 Map/List（Concord timing 崩溃循环根因），
        // getSnapshot 与事件推送共用此出口。
        @SuppressWarnings("unchecked")
        Map<String, Object> safe = (Map<String, Object>)
                ConnectionLedger.codecSafe(m);
        return safe;
    }

    /** package -> [package, 应用名, 图标 PNG base64]，缓存避免每秒快照重解。 */
    private static final Map<String, String[]> appCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private String[] appInfoByPackage(String pkg) {
        synchronized (appCache) {
            String[] hit = appCache.get(pkg);
            if (hit != null) return hit;
        }
        String name = "", icon = "";
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai;
            try {
                ai = pm.getApplicationInfo(pkg, 0);
            } catch (Throwable e) {
                ai = pm.getApplicationInfo(pkg,
                        PackageManager.MATCH_DISABLED_COMPONENTS
                                | PackageManager.MATCH_UNINSTALLED_PACKAGES);
            }
            name = String.valueOf(pm.getApplicationLabel(ai));
            Drawable d = pm.getApplicationIcon(ai);
            int size = 96;
            Bitmap bmp = Bitmap.createBitmap(size, size,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(canvas);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            icon = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable ignored) { }
        String[] out = new String[]{pkg, name, icon};
        // 失败不缓存：权限/包可见性恢复后下轮自愈，
        // 旧版空图标缓存到进程死。
        if (!icon.isEmpty()) {
            synchronized (appCache) {
                if (appCache.size() >= 128) appCache.clear();
                appCache.put(pkg, out);
            }
        }
        return out;
    }

    private static long lastIconProbeAt = 0;
    /** 连接 id -> 已识别应用，断开保留期内图标不丢。 */
    private static final Map<String, String[]> connAppCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Long> ownerCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static InetSocketAddress parseAddrPort(String v) {
        if (v == null) return null;
        String t = v.trim();
        int colon = t.lastIndexOf(':');
        if (colon <= 0) return null;
        String host = t.substring(0, colon)
                .replace("[", "").replace("]", "");
        try {
            int port = Integer.parseInt(t.substring(colon + 1));
            return new InetSocketAddress(
                    InetAddress.getByName(host), port);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 四元组反查连接所属 uid（内核没给包名/uid 时兜底）。 */
    private long resolveOwnerUid(Map<String, Object> cm) {
        Object closed = cm.get("closedAt");
        if (closed instanceof Number
                && ((Number) closed).longValue() > 0) return 0;
        String src = String.valueOf(cm.getOrDefault("source", ""));
        String dst = String.valueOf(cm.getOrDefault("destAddr", ""));
        String net = String.valueOf(cm.getOrDefault("network", ""));
        if (src.isEmpty() || dst.isEmpty()) return 0;
        String key = net + "|" + src + "|" + dst;
        Long hit = ownerCache.get(key);
        if (hit != null) return hit;
        long uid = 0;
        try {
            ConnectivityManager cmgr = (ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            InetSocketAddress s = parseAddrPort(src);
            InetSocketAddress d = parseAddrPort(dst);
            if (cmgr != null && s != null && d != null
                    && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                int proto = "udp".equalsIgnoreCase(net) ? 17 : 6;
                int u = cmgr.getConnectionOwnerUid(proto, s, d);
                if (u != android.os.Process.INVALID_UID && u > 0) {
                    uid = u;
                }
            }
        } catch (Throwable ignored) { }
        if (uid > 0) {
            if (ownerCache.size() >= 256) ownerCache.clear();
            ownerCache.put(key, uid);
        }
        return uid;
    }

    /** 进程名/包名/uid 三路归一化到真包名+图标。 */
    private String[] resolveApp(String raw, long uid) {
        String pkg = raw == null ? "" : raw.trim();
        int colon = pkg.indexOf(':');
        if (colon > 0) pkg = pkg.substring(0, colon);
        // 逐段缩短：com.a.b.c -> com.a.b -> com.a
        String cand = pkg;
        while (cand.contains(".")) {
            String[] app = appInfoByPackage(cand);
            if (!app[2].isEmpty()) return app;
            cand = cand.substring(0, cand.lastIndexOf('.'));
        }
        if (uid > 0) {
            try {
                String[] pkgs = getPackageManager()
                        .getPackagesForUid((int) uid);
                if ((pkgs == null || pkgs.length == 0)
                        && uid >= 100000) {
                    pkgs = getPackageManager()
                            .getPackagesForUid((int) (uid % 100000));
                }
                if (pkgs != null) {
                    // 共享 uid 多包：优先与进程名前缀一致的，
                    // 否则第一个有图标的。
                    String[] first = null;
                    for (String p : pkgs) {
                        String[] app = appInfoByPackage(p);
                        if (app[2].isEmpty()) continue;
                        if (first == null) first = app;
                        if (!pkg.isEmpty()
                                && (pkg.startsWith(p)
                                || p.startsWith(pkg))) {
                            return app;
                        }
                    }
                    if (first != null) return first;
                }
            } catch (Throwable ignored) { }
        }
        return new String[]{pkg, "", ""};
    }

    private List<Map<String, Object>> installedApps() {
        PackageManager pm = getPackageManager();
        java.util.Set<String> bypass = Prefs.bypassApps(this);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if (!ai.enabled) continue;
            if (ai.packageName.equals(getPackageName())) continue;
            String[] info = appInfoByPackage(ai.packageName);
            Map<String, Object> m = new HashMap<>();
            m.put("package", ai.packageName);
            m.put("name", info[1].isEmpty() ? ai.packageName : info[1]);
            m.put("icon", info[2]);
            m.put("system",
                    (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
            out.add(m);
        }
        out.sort((a, b) -> {
            boolean as = bypass.contains(a.get("package"));
            boolean bs = bypass.contains(b.get("package"));
            if (as != bs) return as ? -1 : 1;
            boolean ay = Boolean.TRUE.equals(a.get("system"));
            boolean by = Boolean.TRUE.equals(b.get("system"));
            if (ay != by) return ay ? 1 : -1;
            return String.valueOf(a.get("name"))
                    .compareToIgnoreCase(String.valueOf(b.get("name")));
        });
        return out;
    }

    private List<Map<String, Object>> permissions() {
        String[][] list = {
                {"permInternet", "internet"},
                {"permNetworkState", "network_state"},
                {"permNotification", Manifest.permission.POST_NOTIFICATIONS},
                {"permForeground", "foreground"},
                {"permForegroundExempt", "foreground_exempt"},
                {"permQueryAll", "query_all"},
                {"permBoot", "boot"},
                {"permBattery", "battery"},
                {"permInstall", "install"},
        };
        List<Map<String, Object>> out = new ArrayList<>();
        for (String[] p : list) {
            Map<String, Object> pm = new HashMap<>();
            pm.put("labelKey", p[0]);
            pm.put("key", p[1]);
            pm.put("granted", permGranted(p[1]));
            out.add(pm);
        }
        return out;
    }

    private boolean permGranted(String key) {
        if ("battery".equals(key)) return batteryIgnoring();
        if ("install".equals(key)) {
            return Build.VERSION.SDK_INT < 26
                    || getPackageManager().canRequestPackageInstalls();
        }
        switch (key) {
            case "internet":
            case "network_state":
            case "foreground":
            case "foreground_exempt":
            case "query_all":
            case "boot":
                return true; // normal 权限，安装即授予
            default:
                if (Build.VERSION.SDK_INT < 33
                        && Manifest.permission.POST_NOTIFICATIONS.equals(key)) {
                    return true;
                }
                return checkSelfPermission(key) == PackageManager.PERMISSION_GRANTED;
        }
    }

    // ---- 动作 ----

    private void onMethodCall(MethodCall call, MethodChannel.Result result) {
        try {
            dispatch(call, result);
        } catch (Throwable e) {
            // 任何桥接异常都回界面报错+写诊断日志，绝不闪退。
            Box.appendLog("method " + call.method + " failed: " + e);
            try { result.error("native", String.valueOf(e), null); }
            catch (Throwable ignored) { }
            pushSnapshot(true);
        }
    }

    private void dispatch(MethodCall call, MethodChannel.Result result) {
        switch (call.method) {
            case "screenCornerRadius": {
                // 贴边容器圆角跟系统屏幕圆角走：API 31+ 读
                // WindowInsets roundedCorners（每台手机自己报，
                // 不写死机型），回 dp；读不到回 -1，Dart 回退默认档。
                double radiusDp = -1;
                if (Build.VERSION.SDK_INT >= 31) {
                    WindowInsets insets =
                            getWindow().getDecorView().getRootWindowInsets();
                    if (insets != null) {
                        int[] positions = {
                                RoundedCorner.POSITION_BOTTOM_LEFT,
                                RoundedCorner.POSITION_BOTTOM_RIGHT,
                                RoundedCorner.POSITION_TOP_LEFT,
                                RoundedCorner.POSITION_TOP_RIGHT};
                        int maxPx = 0;
                        for (int pos : positions) {
                            RoundedCorner corner =
                                    insets.getRoundedCorner(pos);
                            if (corner != null) {
                                maxPx = Math.max(maxPx, corner.getRadius());
                            }
                        }
                        float density =
                                getResources().getDisplayMetrics().density;
                        if (maxPx > 0 && density > 0) {
                            radiusDp = maxPx / density;
                        }
                    }
                }
                result.success(radiusDp);
                break;
            }
            case "getSnapshot": {
                // 单飞：已有构建在跑就挂队等同一份结果，
                // 没有就启动一轮全量构建并挂队。冷启动
                // onListen 推送与 Dart _refresh 只建一遍。
                clipboardHasLink();
                boolean startBuild;
                synchronized (snapshotExec) {
                    pendingSnapshotResults.add(result);
                    if (snapshotBuilding) {
                        snapshotPending = true;
                        snapshotPendingForce = true;
                        startBuild = false;
                    } else {
                        snapshotBuilding = true;
                        startBuild = true;
                    }
                }
                if (startBuild) {
                    snapshotExec.execute(() -> buildAndSend(true));
                }
                break;
            }
            case "moveToBack":
                // 退出最小化（FlClash 同款）：返回键不销毁
                // Activity/引擎，下次点图标只是 resume，超级快。
                moveTaskToBack(true);
                result.success(true);
                break;
            case "getCrashLog":
                App.markCrashSeen(this);
                result.success(App.crashLogTail(this));
                pushSnapshot(true);
                break;
            case "copyCrashLog": {
                ClipboardManager cm2 = (ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                if (cm2 != null) {
                    cm2.setPrimaryClip(ClipData.newPlainText("crash",
                            App.crashLogTail(this)));
                }
                result.success(true);
                break;
            }
            case "getCoreLog":
                result.success(CoreLog.tail(this));
                break;
            case "copyCoreLog": {
                ClipboardManager cm3 = (ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                if (cm3 != null) {
                    cm3.setPrimaryClip(ClipData.newPlainText("core",
                            CoreLog.tail(this)));
                }
                result.success(true);
                break;
            }
            case "copyFailureReport": {
                ClipboardManager cm4 = (ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                if (cm4 != null) {
                    cm4.setPrimaryClip(ClipData.newPlainText(
                            "report",
                            FailureReport.build(this)));
                }
                result.success(true);
                break;
            }
            case "clearCoreLog":
                CoreLog.clear(this);
                result.success(true);
                break;
            case "clearCrashLog":
                App.clearCrashLog(this);
                App.markCrashSeen(this);
                pushSnapshot(true);
                result.success(true);
                break;
            case "logError": {
                String msg = call.argument("message");
                App.appendCrash(this, "flutter", "main",
                        msg == null ? "" : msg);
                Box.appendLog("flutter error: " + msg);
                result.success(true);
                break;
            }
            case "getLogs":
                result.success(Box.logs() + App.crashLogTail(this));
                break;
            case "toggleConnect":
                toggleConnect(result);
                break;
            case "selectNode": {
                String group = call.argument("group");
                String tag = call.argument("tag");
                Store.ConfigMeta meta = Store.selected(this);
                String content = meta == null ? null
                        : Store.read(this, meta.id);
                // 分组选择语义（v0.35）：selector/fallback 组点成员
                // 真切换该组；壳管理自动组（selector）点成员手动
                // 指定、整轮测速后仍选最低；原样内核 urltest 组
                // 不能指定选中，点成员切入口组到该节点。服务组
                // 选择不误改入口，入口选择不误改服务组。
                String targetGroup = null;
                if (content != null) {
                    java.util.List<Store.Group> groups =
                            Store.displayGroups(this, content);
                    Store.Group clicked = null;
                    for (Store.Group g : groups) {
                        if (g.tag.equals(group)) clicked = g;
                    }
                    if (clicked != null
                            && "selector".equals(clicked.type)) {
                        targetGroup = group;
                    } else if (clicked != null) {
                        String entry = Store.entryTag(
                                Store.effectiveContent(this, content));
                        for (Store.Group g : groups) {
                            if (!g.tag.equals(entry)
                                    || !"selector".equals(g.type)) {
                                continue;
                            }
                            for (String[] item : g.items) {
                                if (item[0].equals(tag)) {
                                    targetGroup = entry;
                                }
                            }
                        }
                    }
                }
                if (targetGroup == null) {
                    result.error("select",
                            "该组由测速自动选择，无法手动切换", null);
                    break;
                }
                if (Box.state == Box.STARTED) {
                    // 乐观更新镜像，内核回推真值对齐
                    Box.groupSelected.put(targetGroup, tag);
                Prefs.saveGroupSelected(this,
                        Box.groupSelected);
                    Prefs.saveGroupSelected(this,
                            Box.groupSelected);
                    try {
                        org.json.JSONObject args =
                                new org.json.JSONObject();
                        args.put("group", targetGroup);
                        args.put("tag", tag);
                        KernelClient.command("select", args,
                                (ok, r, err) -> {
                                    if (!ok) {
                                        Box.appendLog(
                                                "select failed: "
                                                        + err);
                                    }
                                    pushSnapshot(true);
                                });
                    } catch (Throwable e) {
                        result.error("select",
                                t("selectFailed"), null);
                        break;
                    }
                }
                Box.groupSelected.put(targetGroup, tag);
                if (meta != null) {
                    if (!meta.rawMode) {
                        Prefs.setManagedDefault(this, meta.id,
                                targetGroup, tag);
                    } else {
                        Store.setGroupDefault(this, meta.id,
                                targetGroup, tag);
                    }
                }
                pushSnapshot(true);
                handler.postDelayed(() -> pushSnapshot(true), 300);
                // 切回自动（v0.85）：先显示上次自动落点（已落盘
                // 托管默认，不空选），再触发测速由程序筛最快，
                // 整轮后 reselectAuto 更新落点并落盘。
                boolean tagIsAuto = "自动选择".equals(tag);
                if (!tagIsAuto && content != null) {
                    for (Store.Group g
                            : Store.displayGroups(this, content)) {
                        if (g.tag.equals(tag)
                                && ("urltest".equals(g.type)
                                        || "urltest".equals(g.kind))) {
                            tagIsAuto = true;
                        }
                    }
                }
                if (tagIsAuto && Box.state == Box.STARTED
                        && Box.clientReady()) {
                    KernelClient.command("urlTest", null,
                            (ok, r, err) -> {
                                if (ok) Box.delayKind = "proxy";
                                pushSnapshot(true);
                            });
                }
                result.success(true);
                break;
            }
            case "testDelay": {
                Store.ConfigMeta meta = Store.selected(this);
                if (meta == null) {
                    result.error("noConfig", t("noConfig"), null);
                    break;
                }
                // 已连接经内核 urlTest 代理延迟；未连接 TCP。
                // 两路都经 IPC 在内核进程跑，主进程不加载 libbox。
                boolean[] replied = {false};
                if (Box.state == Box.STARTED
                        && Box.clientReady()) {
                    KernelClient.command("urlTest", null,
                            (ok, r, err) -> handler.post(() -> {
                                if (replied[0]) return;
                                if (ok) {
                                    replied[0] = true;
                                    Box.delayKind = "proxy";
                                    result.success("proxy");
                                } else {
                                    tcpTestViaKernel(result,
                                            replied);
                                }
                            }));
                } else {
                    if (Box.state == Box.STARTED) {
                        KernelClient.command("connectClient",
                                null, null);
                    }
                    tcpTestViaKernel(result, replied);
                }
                break;
            }
            case "resetDefaults": {
                Prefs.resetDefaults(this);
                // 全部配置回托管生成默认
                for (Store.ConfigMeta m : Store.list(this)) {
                    if (m.rawMode) {
                        m.rawMode = false;
                        Store.saveMeta(this, m);
                    }
                }
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setMode":
                Prefs.setMode(this, intArg(call, "value"));
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setRulesMaster":
                Prefs.setRulesMaster(this,
                        Boolean.TRUE.equals(call.<Boolean>argument("value")));
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setRuleCategory":
                Prefs.setRuleCategoryOn(this,
                        call.<String>argument("key"),
                        Boolean.TRUE.equals(call.<Boolean>argument("value")));
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setPresetRule": {
                String key = call.<String>argument("key");
                Boolean v = call.argument("value");
                boolean on = v == null || v;
                if ("adblock".equals(key)) Prefs.setAdBlock(this, on);
                else if ("quic".equals(key)) Prefs.setBlockQuic(this, on);
                else if (key != null) Prefs.setServiceOn(this, key, on);
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setAwa": {
                Prefs.setAwaOn(this,
                        Boolean.TRUE.equals(call.<Boolean>argument("value")));
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(Prefs.awaOn(this));
                break;
            }
            case "updateAwa": {
                new Thread(() -> {
                    boolean ok = RuleSets.updateAwa(this);
                    String fail = RuleSets.lastFailure.get(Store.AWA_URL);
                    handler.post(() -> {
                        applyRuntimeChange();
                        pushSnapshot(true);
                        if (ok) result.success(true);
                        else result.error("awa",
                                fail == null ? "下载失败" : fail, null);
                    });
                }, "update-awa").start();
                break;
            }
            case "importAwaFile": {
                // 后路导入：与自定义路由导入同一文件选择逻辑
                pendingAwaResult = result;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    startActivityForResult(intent, REQ_AWA_FILE);
                } catch (Exception e) {
                    pendingAwaResult = null;
                    result.error("pick", String.valueOf(e.getMessage()),
                            null);
                }
                break;
            }
            case "saveCustomRoute": {
                try {
                    String json = call.<String>argument("rule");
                    CustomRoutes.upsert(this,
                            new org.json.JSONObject(json));
                    applyRuntimeChange();
                    pushSnapshot(true);
                    result.success(true);
                } catch (Exception e) {
                    result.error("route", e.getMessage(), null);
                }
                break;
            }
            case "deleteCustomRoutes": {
                List<String> ids = call.argument("ids");
                CustomRoutes.delete(this,
                        ids == null ? new ArrayList<>() : ids);
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setCustomRouteEnabled": {
                Boolean v = call.argument("value");
                CustomRoutes.setEnabled(this,
                        call.<String>argument("id"), v == null || v);
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setCustomRouteAction": {
                try {
                    CustomRoutes.setAction(this,
                            call.<String>argument("id"),
                            call.<String>argument("action"));
                    applyRuntimeChange();
                    pushSnapshot(true);
                    result.success(true);
                } catch (Exception e) {
                    result.error("route", e.getMessage(), null);
                }
                break;
            }
            case "importCustomRouteFile": {
                pendingRouteResult = result;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    startActivityForResult(intent, REQ_ROUTE_FILE);
                } catch (Exception e) {
                    pendingRouteResult = null;
                    result.error("pick", String.valueOf(e.getMessage()),
                            null);
                }
                break;
            }
            case "importCustomRuleSetUrl": {
                String url = call.<String>argument("url");
                String name = call.<String>argument("name");
                String action = call.<String>argument("action");
                new Thread(() -> {
                    try {
                        int n = CustomRoutes.importRuleSetUrl(
                                this, url, name, action);
                        handler.post(() -> {
                            applyRuntimeChange();
                            pushSnapshot(true);
                            result.success(n);
                        });
                    } catch (Exception e) {
                        handler.post(() -> result.error("route",
                                e.getMessage(), null));
                    }
                }, "import-ruleset-url").start();
                break;
            }
            case "exportCustomRoutes": {
                pendingRouteResult = result;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_TITLE,
                        "prowl-custom-routes.json");
                try {
                    startActivityForResult(intent, REQ_ROUTE_EXPORT);
                } catch (Exception e) {
                    pendingRouteResult = null;
                    result.error("export",
                            String.valueOf(e.getMessage()), null);
                }
                break;
            }
            case "shareCustomRoutes": {
                try {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/json");
                    send.putExtra(Intent.EXTRA_TEXT,
                            CustomRoutes.exportJson(this));
                    send.putExtra(Intent.EXTRA_SUBJECT,
                            "prowl-custom-routes.json");
                    startActivity(Intent.createChooser(send, "Prowl"));
                    result.success(true);
                } catch (Exception e) {
                    result.error("export", e.getMessage(), null);
                }
                break;
            }
            case "importProxyScope": {
                pendingScopeResult = result;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    startActivityForResult(intent, REQ_SCOPE_FILE);
                } catch (Exception e) {
                    pendingScopeResult = null;
                    result.error("pick", String.valueOf(e.getMessage()),
                            null);
                }
                break;
            }
            case "exportProxyScope": {
                try {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("kind", "prowl-proxy-scope");
                    o.put("mode", intArg(call, "mode"));
                    org.json.JSONArray arr = new org.json.JSONArray();
                    List<String> pkgs = call.argument("packages");
                    if (pkgs != null) for (String p : pkgs) arr.put(p);
                    o.put("packages", arr);
                    pendingScopeExportJson = o.toString(2);
                } catch (Exception e) {
                    result.error("export", e.getMessage(), null);
                    break;
                }
                pendingScopeResult = result;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_TITLE,
                        "prowl-proxy-scope.json");
                try {
                    startActivityForResult(intent, REQ_SCOPE_EXPORT);
                } catch (Exception e) {
                    pendingScopeResult = null;
                    result.error("export",
                            String.valueOf(e.getMessage()), null);
                }
                break;
            }
            case "checkUpdate": {
                boolean auto = Boolean.TRUE.equals(
                        call.<Boolean>argument("auto"));
                Update.listener = () -> pushSnapshot(true);
                Update.check(this, auto,
                        () -> handler.post(() -> {
                            pushSnapshot(true);
                            result.success(Update.state);
                        }));
                break;
            }
            case "downloadUpdate":
                Update.listener = () -> pushSnapshot(true);
                result.success(Update.download(this));
                break;
            case "cancelUpdate":
                Update.cancel();
                result.success(true);
                break;
            case "installUpdate":
                result.success(Update.install(this));
                break;
            case "snoozeUpdate":
                Update.snooze(this);
                pushSnapshot(true);
                result.success(true);
                break;
            case "setAutoUpdate": {
                Boolean v = call.argument("value");
                Update.setAutoOn(this, v == null || v);
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setMenuCollapsed": {
                Boolean v = call.argument("value");
                Prefs.setMenuCollapsed(this, v != null && v);
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setExpandedGroup": {
                Store.ConfigMeta meta = Store.selected(this);
                if (meta != null) {
                    Prefs.setExpandedGroup(this, meta.id,
                            call.argument("value"));
                }
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "selectConfig":
                Prefs.setSelectedConfig(this, call.<String>argument("id"));
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            case "deleteConfigs": {
                List<String> ids = call.argument("ids");
                if (ids == null) ids = new ArrayList<>();
                // 删订阅同时注销自动更新；Store.delete 删文件+元数据，
                // 删当前配置自动切到剩余第一份，删光 selected 置空，
                // applyRuntimeChange 重载新配置/无配置时停内核。
                for (String id : ids) SubUpdateReceiver.cancel(this, id);
                Store.delete(this, ids);
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "renameConfig":
                Store.rename(this, call.<String>argument("id"),
                        call.<String>argument("name"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "importClipboard":
                importFromClipboard(result);
                break;
            case "clipboardCandidate":
                result.success(clipboardCandidate());
                break;
            case "markClipboardAutoHandled":
                Prefs.setAutoClipHash(this,
                        call.<String>argument("hash"));
                result.success(true);
                break;
            case "openLegacyApp":
                openLegacyApp(result);
                break;
            case "importUrl":
                fetchUrl(call.<String>argument("url"), "", result);
                break;
            case "confirmDeepLinkImport": {
                String url = deepLinkUrl;
                String name = deepLinkName;
                deepLinkUrl = "";
                deepLinkName = "";
                deepLinkHost = "";
                if (url.isEmpty()) {
                    result.error("deeplink", t("importFailed"), null);
                } else {
                    fetchUrl(url, name, result);
                }
                pushSnapshot(true);
                break;
            }
            case "dismissDeepLink":
                deepLinkUrl = "";
                deepLinkName = "";
                deepLinkHost = "";
                pushSnapshot(true);
                result.success(true);
                break;
            case "pickFile": {
                pendingImportResult = result;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    startActivityForResult(intent, REQ_FILE);
                } catch (Exception e) {
                    pendingImportResult = null;
                    result.error("pick", String.valueOf(e.getMessage()), null);
                }
                break;
            }
            case "clearLogs":
                App.clearCrashLog(this);
                Box.clearLogsLocal();
                KernelClient.command("clearRemoteLogs",
                        null, null);
                result.success(true);
                break;
            case "copyLogs": {
                ClipboardManager cm = (ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("log",
                            Box.logs() + App.crashLogTail(this)));
                }
                result.success(true);
                break;
            }
            case "setLanguage":
                Prefs.setLanguagePref(this, intArg(call, "value"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "setTheme":
                Prefs.setThemePref(this, intArg(call, "value"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "setThemeStyle":
                Prefs.setThemeStyle(this, intArg(call, "value"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "clearCustomColor":
                Prefs.clearCustomColor(this);
                syncAccentSurfaces();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setCustomColor":
                Prefs.setCustomColor(this, intArg(call, "value"));
                syncAccentSurfaces();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setPrefBool": {
                String key = call.<String>argument("key");
                java.util.Set<String> allowed = new java.util.HashSet<>(
                        java.util.Arrays.asList("follow_system_font",
                                "animations", "nav_show_text", "quick_switch",
                                "nav_show_home", "nav_show_configs",
                                "nav_show_data", "guide_seen"));
                if (!allowed.contains(key)) {
                    result.error("pref", "unknown key", null);
                    break;
                }
                Prefs.setBool(this, key, call.<Boolean>argument("value"));
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setNavPage":
                Prefs.setNavPage(this, intArg(call, "value"));
                result.success(true);
                break;
            case "setIconStyle": {
                int style = intArg(call, "value");
                if (style <= 0) {
                    applyIconIndex(2);
                } else {
                    applyIconStyle(style);
                }
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "getConfigContent": {
                String content = Store.read(this,
                        call.<String>argument("id"));
                result.success(content == null ? "" : content);
                break;
            }
            case "saveConfigContent": {
                String id = call.<String>argument("id");
                String content = call.<String>argument("content");
                saveConfigContent(id, content, result);
                break;
            }
            case "updateSubscription": {
                String id = call.<String>argument("id");
                new Thread(() -> {
                    String error = SubUpdateReceiver.updateOne(this, id);
                    handler.post(() -> {
                        pushSnapshot(true);
                        if (error == null) {
                            result.success(t("subUpdated"));
                        } else if (SubUpdateReceiver.UNCHANGED
                                .equals(error)) {
                            result.success(t("latestVersion"));
                        }
                        else result.error("sub", error, null);
                    });
                }, "sub-manual-update").start();
                break;
            }
            case "updateAllSubscriptions": {
                // 配置页下拉刷新：真更新全部订阅，并发上限 3，
                // 失败保留旧配置并明说哪份失败。
                new Thread(() -> {
                    java.util.List<Store.ConfigMeta> subs =
                            new ArrayList<>();
                    for (Store.ConfigMeta c : Store.list(this)) {
                        if (c.isSub) subs.add(c);
                    }
                    if (subs.isEmpty()) {
                        handler.post(() -> {
                            pushSnapshot(true);
                            result.success("没有订阅配置");
                        });
                        return;
                    }
                    java.util.concurrent.ExecutorService pool =
                            java.util.concurrent.Executors
                                    .newFixedThreadPool(
                                            Math.min(3, subs.size()));
                    java.util.List<java.util.concurrent.Future<String>>
                            futures = new ArrayList<>();
                    for (Store.ConfigMeta c : subs) {
                        // 统一防护提交（Box.trySubmit）：被拒返回
                        // null，下面按该份失败如实计数
                        futures.add(Box.trySubmit(pool, () -> {
                            String err = SubUpdateReceiver
                                    .updateOne(this, c.id);
                            return err == null
                                    || SubUpdateReceiver
                                            .UNCHANGED.equals(err)
                                    ? null
                                    : c.name + "：" + err;
                        }));
                    }
                    int ok = 0;
                    java.util.List<String> failed = new ArrayList<>();
                    for (java.util.concurrent.Future<String> f
                            : futures) {
                        if (f == null) {
                            failed.add("更新任务被拒绝");
                            continue;
                        }
                        try {
                            String r = f.get(180,
                                    java.util.concurrent.TimeUnit
                                            .SECONDS);
                            if (r == null) ok++;
                            else failed.add(r);
                        } catch (Exception e) {
                            failed.add(String.valueOf(e.getMessage()));
                        }
                    }
                    pool.shutdownNow();
                    String summary = failed.isEmpty()
                            ? "订阅已更新（" + ok + " 份）"
                            : "更新成功 " + ok + " 份，失败 "
                                    + failed.size()
                                    + " 份（旧配置保留）："
                                    + String.join("；", failed);
                    handler.post(() -> {
                        pushSnapshot(true);
                        result.success(summary);
                    });
                }, "sub-update-all").start();
                break;
            }
            case "saveSubscription": {
                String id = call.<String>argument("id");
                Store.ConfigMeta meta = Store.get(this, id);
                if (meta == null) {
                    result.error("sub", "config not found", null);
                    break;
                }
                boolean trustBefore = meta.trust;
                boolean rawBefore = meta.rawMode;
                meta.name = call.<String>argument("name");
                meta.url = call.<String>argument("url");
                meta.autoUpdate = call.<Boolean>argument("autoUpdate");
                meta.intervalMin = Math.max(15, intArg(call, "intervalMin"));
                meta.trust = call.<Boolean>argument("trust");
                Boolean raw = call.<Boolean>argument("rawMode");
                if (raw != null) meta.rawMode = raw;
                Store.saveMeta(this, meta);
                SubUpdateReceiver.schedule(this, meta);
                Store.ConfigMeta sel = Store.selected(this);
                if ((trustBefore != meta.trust
                        || rawBefore != meta.rawMode) && sel != null
                        && sel.id.equals(id)) {
                    Box.appendLog("config mode: "
                            + (meta.rawMode ? "raw" : "managed"));
                    applyRuntimeChange();
                }
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setConfigMode": {
                String id = call.<String>argument("id");
                Store.ConfigMeta meta = Store.get(this, id);
                if (meta == null) {
                    result.error("config", "config not found", null);
                    break;
                }
                boolean raw = Boolean.TRUE.equals(
                        call.<Boolean>argument("rawMode"));
                if (meta.rawMode != raw) {
                    meta.rawMode = raw;
                    Store.saveMeta(this, meta);
                    Box.appendLog("config mode: "
                            + (raw ? "raw" : "managed"));
                    Store.ConfigMeta sel = Store.selected(this);
                    if (sel != null && sel.id.equals(id)) {
                        applyRuntimeChange();
                    }
                }
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setInsecureTls":
                Prefs.setInsecureTls(this, call.<Boolean>argument("value"));
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setSortByDelay":
                Prefs.setSortByDelay(this,
                        Boolean.TRUE.equals(call.<Boolean>argument("value")));
                pushSnapshot(true);
                result.success(true);
                break;
            case "setHideTimeout":
                Prefs.setHideTimeout(this, call.<Boolean>argument("value"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "toggleFavorite": {
                Store.ConfigMeta favMeta = Store.selected(this);
                String favTag = call.argument("tag");
                if (favMeta == null || favTag == null || favTag.isEmpty()) {
                    result.error("favorite", "no config", null);
                    break;
                }
                boolean now = Prefs.toggleFavoriteNode(
                        this, favMeta.id, favTag);
                pushSnapshot(true);
                result.success(now);
                break;
            }
            case "setNodeRemark": {
                Store.ConfigMeta rmMeta = Store.selected(this);
                String rmTag = call.argument("tag");
                if (rmMeta == null || rmTag == null
                        || rmTag.isEmpty()) {
                    result.error("remark", "no config", null);
                    break;
                }
                Prefs.setNodeRemark(this, rmMeta.id, rmTag,
                        call.argument("remark"));
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "getInstalledApps": {
                new Thread(() -> {
                    List<Map<String, Object>> apps = installedApps();
                    handler.post(() -> result.success(
                            ConnectionLedger.codecSafe(apps)));
                }, "apps-list").start();
                break;
            }
            case "setBypassApps": {
                java.util.List<String> pkgs = call.argument("packages");
                Prefs.setBypassApps(this, pkgs == null
                        ? new java.util.HashSet<>()
                        : new java.util.HashSet<>(pkgs));
                String applied = applyReconnectChange();
                pushSnapshot(true);
                result.success(applied);
                break;
            }
            case "setProxyScope": {
                java.util.List<String> pkgs = call.argument("packages");
                Prefs.setProxyScopeMode(this, intArg(call, "mode"));
                Prefs.setBypassApps(this, pkgs == null
                        ? new java.util.HashSet<>()
                        : new java.util.HashSet<>(pkgs));
                String applied = applyReconnectChange();
                pushSnapshot(true);
                result.success(applied);
                break;
            }
            case "setSubAutoHours":
                Prefs.setSubAutoHours(this, intArg(call, "value"));
                SubUpdateReceiver.scheduleAll(this);
                pushSnapshot(true);
                result.success(true);
                break;
            case "setTestUrl": {
                String url = call.<String>argument("value");
                if (url == null || !(url.startsWith("http://")
                        || url.startsWith("https://"))) {
                    result.error("url", "URL", null);
                    break;
                }
                Prefs.setTestUrl(this, url.trim());
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setAutoTest":
                Prefs.setAutoTest(this,
                        Boolean.TRUE.equals(call.argument("value")));
                result.success(null);
                break;
            case "setDedupeOnUpdate":
                Prefs.setDedupeOnUpdate(this,
                        call.<Boolean>argument("value"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "setTunSettings": {
                String stack = call.<String>argument("stack");
                int mtu = intArg(call, "mtu");
                if (!"gvisor".equals(stack) && !"system".equals(stack)
                        && !"mixed".equals(stack)) stack = "mixed";
                if (mtu < 576 || mtu > 65535) {
                    result.error("tun", "MTU 576-65535", null);
                    break;
                }
                Prefs.setTun(this, stack, mtu,
                        Boolean.TRUE.equals(call.<Boolean>argument("strict")),
                        Boolean.TRUE.equals(call.<Boolean>argument("autoRoute")),
                        Boolean.TRUE.equals(call.<Boolean>argument("ipv6")));
                String applied = applyReconnectChange();
                pushSnapshot(true);
                result.success(applied);
                break;
            }
            case "permAll": {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                        Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{
                            Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
                }
                if (!batteryIgnoring()) {
                    openBatterySettings(result);
                } else if (Build.VERSION.SDK_INT >= 26
                        && !getPackageManager().canRequestPackageInstalls()) {
                    startActivity(new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())));
                    result.success("requested");
                } else {
                    result.success("allowed");
                }
                break;
            }
            case "permClick":
                onPermClick(call.<String>argument("key"), result);
                break;
            case "openBatterySettings":
                openBatterySettings(result);
                break;
            case "openAutoStartSettings":
                openAutoStartSettings(result);
                break;
            case "dismissKeepAlive":
                Prefs.setKeepAliveDismissed(this, true);
                pushSnapshot(true);
                result.success(true);
                break;
            case "setAutoConnect":
                Prefs.setAutoConnect(this,
                        call.<Boolean>argument("value"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "openAppSettings":
                openAppSettings(result);
                break;
            case "openUrl": {
                String url = call.<String>argument("url");
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    result.success(true);
                } catch (Exception e) {
                    result.error("openUrl", String.valueOf(e.getMessage()), null);
                }
                break;
            }
            case "kernelSelect": {
                String id = call.<String>argument("id");
                org.json.JSONObject customItem =
                        CustomKernels.find(this, id);
                boolean selectable = Kernels.SING_BOX.equals(id)
                        || Kernels.MIHOMO.equals(id)
                        || Kernels.CONCORD.equals(id)
                        || customItem != null;
                if (selectable) {
                    String prevBase = Kernels.baseEngineId(this);
                    boolean wasOnSel = kernelWasOn();
                    CoreLog.log(this, id, "select", "info", -1,
                            "from=" + prevBase + " wasOn=" + wasOnSel
                                    + " state=" + Box.state);
                    Prefs.sp(this).edit()
                            .putString("kernelId", id).commit();
                    String nextBase = Kernels.baseEngineId(this);
                    if (!prevBase.equals(nextBase)) {
                        // 双 Go runtime 同进程必崩（check-config
                        // 阶段 go.log 实证）：换引擎必须重启
                        // :kernel 进程，已连接自动重连。
                        KernelClient.restartKernelProcess(
                                this, wasOnSel);
                    } else {
                        applyReconnectChange();
                    }
                    pushSnapshot(true);
                    result.success(true);
                } else {
                    result.error("kernel",
                            t("kernelComing"), null);
                }
                break;
            }
            case "kernelImport": {
                pendingKernelResult = result;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    startActivityForResult(intent, REQ_KERNEL_FILE);
                } catch (Exception e) {
                    pendingKernelResult = null;
                    result.error("pick",
                            String.valueOf(e.getMessage()), null);
                }
                break;
            }
            case "kernelDelete": {
                List<String> ids = call.argument("ids");
                // 删当前启用先切回 sing-box 再删
                if (ids != null && ids.contains(
                        Kernels.currentId(this))) {
                    String prevBase = Kernels.baseEngineId(this);
                    boolean wasOn = kernelWasOn();
                    Prefs.sp(this).edit()
                            .putString("kernelId", Kernels.SING_BOX)
                            .commit();
                    if (!prevBase.equals(
                            Kernels.baseEngineId(this))) {
                        KernelClient.restartKernelProcess(
                                this, wasOn);
                    } else if (wasOn) {
                        applyReconnectChange();
                    }
                }
                int removed = CustomKernels.delete(this, ids);
                pushSnapshot(true);
                if (removed > 0) result.success("已删除 " + removed);
                else result.error("kernel",
                        "内置内核不可删除", null);
                break;
            }
            case "kernelReset": {
                String prevBase = Kernels.baseEngineId(this);
                boolean wasOn = kernelWasOn();
                Prefs.resetKernel(this);
                if (!prevBase.equals(
                        Kernels.baseEngineId(this))) {
                    KernelClient.restartKernelProcess(
                            this, wasOn);
                } else if (wasOn) {
                    applyReconnectChange();
                }
                pushSnapshot(true);
                result.success(true);
                break;
            }
            default:
                result.notImplemented();
        }
    }

    /** 脏退出恢复：desired=1 且配置还在、VPN 已授权时，
     *  等状态落到 STOPPED 后自动拉起；STOPPING 退避重试，
     *  手动操作/手动关优先，绝不复活 desired=0。 */
    private void scheduleDesiredRestore(int attempt) {
        handler.postDelayed(() -> {
            if (Box.manualControl
                    || !Prefs.autoConnect(this)
                    || Prefs.desiredOn(this) == 0) return;
            if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
                Box.desiredOn = 1;
                return;
            }
            if (Box.state == Box.STOPPING && attempt < 10) {
                scheduleDesiredRestore(attempt + 1);
                return;
            }
            if (Box.state != Box.STOPPED
                    || Store.selected(this) == null
                    || VpnService.prepare(this) != null) {
                return;
            }
            Box.appendLog("desired restore after dirty exit");
            toggleConnect(new MethodChannel.Result() {
                @Override public void success(Object r) { }
                @Override public void error(String c,
                        String m, Object d) { }
                @Override public void notImplemented() { }
            }, false);
        }, attempt == 0 ? 600 : 1000);
    }

    private void syncDesiredToKernel(boolean manual) {
        try {
            org.json.JSONObject args =
                    new org.json.JSONObject();
            args.put("desired", Box.desiredOn);
            args.put("manual", manual);
            KernelClient.command("setDesired", args, null);
        } catch (Throwable ignored) { }
    }

    private void tcpTestViaKernel(
            MethodChannel.Result result, boolean[] replied) {
        KernelClient.command("tcpTest", null,
                (ok, r, err) -> handler.post(() -> {
                    if (replied[0]) return;
                    replied[0] = true;
                    if (ok) result.success("tcp");
                    else result.error("noNodes",
                            t("noNodes"), null);
                }));
    }

    /** 切核前是否在连：状态或期望任一为开都算，
     *  状态镜像迟到时不漏重连。 */
    private boolean kernelWasOn() {
        return Box.state == Box.STARTED
                || Box.state == Box.STARTING
                || Box.desiredOn == 1;
    }

    private void applyRuntimeChange() {
        Prefs.flush(this);
        if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
            Intent intent = new Intent(this, VpnSvc.class)
                    .setAction(VpnSvc.ACTION_RELOAD);
            startService(intent);
        }
    }

    /** 需重建 TUN 才生效的设置（代理范围/TUN 参数）统一走
     *  受控重连：已连接立即重连生效，未连接只保存。 */
    private String applyReconnectChange() {
        Prefs.flush(this);
        if (Box.state == Box.STARTED || Box.state == Box.STARTING
                || Box.desiredOn == 1) {
            Intent intent = new Intent(this, VpnSvc.class)
                    .setAction(VpnSvc.ACTION_RECONNECT);
            startService(intent);
            return "reconnecting";
        }
        return "saved";
    }

    private void toggleConnect(MethodChannel.Result result) {
        toggleConnect(result, true);
    }

    private void toggleConnect(MethodChannel.Result result,
                               boolean manual) {
        Box.step("toggle-connect state=" + Box.state
                + " desired=" + Box.desiredOn
                + " manual=" + manual);
        if (manual) Box.manualControl = true;
        // 期望状态翻转：STOPPING 中点按不被吞，记期望开，
        // 停完自动再起；STARTING 中点按记期望关，启动链
        // 检查点中止。最终以最后一次操作为准。
        boolean wantOn = Box.desiredOn >= 0
                ? Box.desiredOn == 0
                : !(Box.state == Box.STARTED
                        || Box.state == Box.STARTING);
        if (!manual) wantOn = true;
        Box.desiredOn = wantOn ? 1 : 0;
        Prefs.setDesiredOn(this, Box.desiredOn);
        Box.desiredLocalAt = System.currentTimeMillis();
        CoreLog.log(this, Kernels.baseEngineId(this),
                "toggle", wantOn ? "on" : "off", -1,
                "state=" + Box.state);
        syncDesiredToKernel(manual);
        if (wantOn && KernelClient.isSwitching()) {
            // 切核中点连接：排队等旧进程死透由状态机
            // 拉起，不把 ACTION_START 发给垂死旧进程
            // （旧 Go runtime 载新引擎必崩/假成功）。
            CoreLog.log(this, Kernels.baseEngineId(this),
                    "toggle", "queued-switching", -1, "");
            result.success("starting");
            return;
        }
        if (!wantOn) {
            if (Box.state == Box.STARTED
                    || Box.state == Box.STARTING) {
                Intent intent = new Intent(this, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_STOP);
                startService(intent);
            }
            result.success("stopped");
            return;
        }
        if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
            result.success("started");
            return;
        }
        if (Box.state == Box.STOPPING) {
            // 已记期望开，VpnSvc 停完自动重启，不吞点按
            result.success("starting");
            return;
        }
        if (Store.selected(this) == null) {
            Box.desiredOn = 0;
            Prefs.setDesiredOn(this, 0);
            result.success("noConfig");
            return;
        }
        try {
            Intent prepare = VpnService.prepare(this);
            Box.step("vpn-prepare " + (prepare == null ? "granted" : "ask"));
            if (prepare != null) {
                pendingVpnResult = result;
                startActivityForResult(prepare, REQ_VPN);
            } else {
                startVpn();
                result.success("started");
            }
        } catch (Throwable e) {
            pendingVpnResult = null;
            Box.desiredOn = 0;
            Prefs.setDesiredOn(this, 0);
            Box.appendLog("toggle connect failed: " + e);
            Box.setState(Box.STOPPED, String.valueOf(e));
            result.error("start", String.valueOf(e), null);
        }
    }

    private void startVpn() {
        Box.step("start-vpn-service");
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
        Intent intent = new Intent(this, VpnSvc.class)
                .setAction(VpnSvc.ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    /** 电池优化白名单真实状态（PowerManager 现查）。 */
    private boolean batteryIgnoring() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(
                    getPackageName());
        } catch (Throwable e) {
            return false;
        }
    }

    // ---- 旧包迁移：只检测/打开，不读旧沙盒 ----
    private volatile long legacyCacheAt = 0;
    private volatile boolean legacyCacheVal = false;

    private boolean legacyInstalled() {
        if ("com.jamie.proxy".equals(getPackageName())) return false;
        long now = System.currentTimeMillis();
        if (now - legacyCacheAt < 30000) return legacyCacheVal;
        legacyCacheAt = now;
        try {
            getPackageManager().getPackageInfo("com.jamie.proxy", 0);
            legacyCacheVal = true;
        } catch (Throwable e) {
            legacyCacheVal = false;
        }
        return legacyCacheVal;
    }

    private void openLegacyApp(MethodChannel.Result result) {
        try {
            Intent intent = getPackageManager()
                    .getLaunchIntentForPackage("com.jamie.proxy");
            if (intent == null) {
                result.error("legacy", t("importFailed"), null);
                return;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            result.success(true);
        } catch (Throwable e) {
            result.error("legacy", String.valueOf(e.getMessage()), null);
        }
    }

    /** 剪贴板候选：只回状态与 SHA-256，不把订阅内容给 Dart。
     *  严格识别单个订阅 URL / 节点串；同 URL 已导入回
     *  duplicate（Dart 直接导入副本不弹窗），异链接回
     *  candidate（弹窗确认）；autoHandled 防同一链接
     *  每次开引导都复制一份。 */
    private java.util.Map<String, Object> clipboardCandidate() {
        java.util.Map<String, Object> out = new java.util.HashMap<>();
        out.put("status", "none");
        out.put("hash", "");
        out.put("configCount", Store.list(this).size());
        out.put("autoHandled", false);
        String candidate = clipboardImportCandidate();
        if (candidate == null) return out;
        String hash = sha256Hex(candidate);
        out.put("hash", hash);
        out.put("autoHandled", hash.equals(Prefs.autoClipHash(this)));
        // 脱敏信息供确认弹窗：只给域名/类型，不给完整链接
        String host = "";
        String type = "subscription";
        try {
            java.net.URI uri = new java.net.URI(candidate);
            host = uri.getHost() == null ? "" : uri.getHost();
            if (!"http".equalsIgnoreCase(uri.getScheme())
                    && !"https".equalsIgnoreCase(uri.getScheme())) {
                type = "node";
            }
        } catch (Exception ignored) { }
        out.put("host", host);
        out.put("type", type);
        for (Store.ConfigMeta m : Store.list(this)) {
            if (m.isSub && candidate.equals(
                    m.url == null ? "" : m.url.trim())) {
                out.put("status", "duplicate");
                return out;
            }
        }
        out.put("status", "candidate");
        return out;
    }

    private String clipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()
                    || cm.getPrimaryClip() == null
                    || cm.getPrimaryClip().getItemCount() == 0) return null;
            CharSequence text = cm.getPrimaryClip()
                    .getItemAt(0).coerceToText(this);
            return text == null ? null : text.toString().trim();
        } catch (Throwable e) {
            return null;
        }
    }

    /** 从剪贴板提取可导入内容：纯链接/节点串直接用；
     *  混在说明文字里的单个 http(s) 链接也能提取。 */
    private String clipboardImportCandidate() {
        String text = clipboardText();
        if (text == null || text.isEmpty()) return null;
        String lower = text.toLowerCase(java.util.Locale.US);
        String[] schemes = {"vless://", "vmess://", "trojan://",
                "ss://", "hysteria2://", "hy2://", "tuic://",
                "anytls://"};
        for (String scheme : schemes) {
            if (lower.startsWith(scheme)
                    && !text.contains(" ") && !text.contains("\n")) {
                return text;
            }
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "https?://[^\\s<>\"']+",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(text);
        if (!m.find()) return null;
        String url = m.group();
        while (!url.isEmpty() && ".,;:!?)]}。，；）】"
                .indexOf(url.charAt(url.length() - 1)) >= 0) {
            url = url.substring(0, url.length() - 1);
        }
        try {
            java.net.URL parsed = new java.net.URL(url);
            if (parsed.getHost() == null || parsed.getHost().isEmpty()
                    || !parsed.getHost().contains(".")) return null;
        } catch (Exception e) {
            return null;
        }
        return url;
    }

    private String sha256Hex(String value) {
        try {
            byte[] digest = java.security.MessageDigest
                    .getInstance("SHA-256").digest(value.getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(value.hashCode());
        }
    }

    /** 剪贴板是否有可导入链接/节点串：只回布尔，不记录内容。
     *  Android 10+ 只有前台聚焦时读得到，读不到回 false。 */
    private volatile long clipCacheAt = 0;
    private volatile boolean clipCacheVal = false;

    private boolean clipboardHasLink() {
        // 每秒快照不重复读剪贴板：3 秒缓存，回前台全量时
        // 已过缓存期自然刷新。
        long now = System.currentTimeMillis();
        if (now - clipCacheAt < 3000) return clipCacheVal;
        clipCacheAt = now;
        clipCacheVal = clipboardHasLinkNow();
        return clipCacheVal;
    }

    private boolean clipboardHasLinkNow() {
        return clipboardImportCandidate() != null;
    }

    /** 跳电池优化白名单申请页；失败回退应用详情。 */
    private void openBatterySettings(MethodChannel.Result result) {
        try {
            Intent intent = new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
            result.success(true);
        } catch (Throwable e) {
            openAppSettings(result);
        }
    }

    /** 跳自启动管理（HyperOS/小米安全中心）；没有该页回退应用详情。 */
    private void openAutoStartSettings(MethodChannel.Result result) {
        String[][] targets = {
                {"com.miui.securitycenter",
                 "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.huawei.systemmanager",
                 "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.coloros.safecenter",
                 "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.vivo.permissionmanager",
                 "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
        };
        for (String[] t : targets) {
            try {
                Intent intent = new Intent();
                intent.setComponent(new android.content.ComponentName(
                        t[0], t[1]));
                startActivity(intent);
                result.success(true);
                return;
            } catch (Throwable ignored) { }
        }
        openAppSettings(result);
    }

    private void onPermClick(String key, MethodChannel.Result result) {
        try {
            if ("install".equals(key)) {
                if (Build.VERSION.SDK_INT >= 26
                        && !getPackageManager()
                                .canRequestPackageInstalls()) {
                    Intent it = new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(it);
                    result.success("requested");
                } else {
                    result.success("allowed");
                }
                return;
            }
            if ("battery".equals(key)) {
                if (batteryIgnoring()) {
                    result.success("allowed");
                } else {
                    openBatterySettings(result);
                }
                return;
            }
            if (Manifest.permission.POST_NOTIFICATIONS.equals(key)) {
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(key)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{key}, REQ_NOTIF);
                    result.success("requested");
                } else {
                    result.success("allowed");
                }
            } else {
                openAppSettings(result);
            }
        } catch (Exception e) {
            result.error("perm", String.valueOf(e.getMessage()), null);
        }
    }

    private void openAppSettings(MethodChannel.Result result) {
        try {
            Intent intent = new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
            result.success(true);
        } catch (Exception e) {
            result.error("settings", String.valueOf(e.getMessage()), null);
        }
    }

    // ---- 导入 ----

    private void importFromClipboard(MethodChannel.Result result) {
        String content = clipboardText();
        if (content == null || content.isEmpty()) {
            result.error("clipboard", t("clipboardEmpty"), null);
            return;
        }
        String candidate = clipboardImportCandidate();
        if (candidate != null
                && (candidate.startsWith("http://")
                        || candidate.startsWith("https://"))) {
            // 同链接再次导入：真导入为副本，Store 自动编号
            // （1）（2），不弹窗、不短路假成功。
            fetchUrl(candidate, "", result);
        } else {
            importContent(t("clipboardName"),
                    candidate == null ? content : candidate, result);
        }
    }

    /** 主流别名策略：全包只留一个 LAUNCHER 别名启用。
     *  先启用新入口、再禁用其余全部，DONT_KILL_APP 不杀进程，
     *  桌面不会出现双图标/图标消失窗口。 */
    private void enableIconAlias(String alias) {
        enableIconAliasOnce(alias);
        // 小米/HyperOS 设置与桌面图标缓存旧状态：延迟重申一次
        // 同状态（新启用、旧禁用），逼系统刷新缓存；守卫防用户
        // 已切走时误改。非小米不做，避免无谓组件变更广播。
        if (isXiaomi()) {
            handler.postDelayed(() -> {
                try {
                    if (alias.equals(expectedIconAlias())) {
                        enableIconAliasOnce(alias);
                        Box.appendLog("icon alias reassert(mi): " + alias);
                    }
                } catch (Throwable e) {
                    Box.appendLog("icon alias reassert failed: " + e);
                }
            }, 700);
        }
    }

    /** 只做一轮启用/禁用，不再排延迟（重申与对账共用）。 */
    private void enableIconAliasOnce(String alias) {
        PackageManager pm = getPackageManager();
        String pkg = getPackageName();
        pm.setComponentEnabledSetting(
                new android.content.ComponentName(pkg, "com.jamie.proxy." + alias),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP);
        for (String a : Prefs.ICON_ALIASES) {
            if (!a.equals(alias)) pm.setComponentEnabledSetting(
                    new android.content.ComponentName(pkg, "com.jamie.proxy." + a),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        }
        for (String a : Prefs.ICON_SCHEME_ALIASES) {
            if (!a.equals(alias)) pm.setComponentEnabledSetting(
                    new android.content.ComponentName(pkg, "com.jamie.proxy." + a),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        }
    }

    private boolean isXiaomi() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND)
                .toLowerCase(java.util.Locale.ROOT);
        return m.contains("xiaomi") || m.contains("redmi")
                || m.contains("poco");
    }

    /** 当前应启用的别名：与落盘 icon_style/icon_index 一处对齐。 */
    private String expectedIconAlias() {
        int style = Prefs.iconStyle(this);
        if (style <= 0) return Prefs.ICON_ALIASES[Prefs.iconIndex(this)];
        return Prefs.ICON_SCHEME_ALIASES[
                Math.min(style - 1, Prefs.ICON_SCHEME_ALIASES.length - 1)];
    }

    private boolean aliasEnabled(String alias) {
        int state = getPackageManager().getComponentEnabledSetting(
                new android.content.ComponentName(
                        getPackageName(), "com.jamie.proxy." + alias));
        if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            return true;
        }
        if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                || state
                == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                || state
                == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) {
            return false;
        }
        // DEFAULT：跟清单，默认只 MainAliasBlue 启用
        return "MainAliasBlue".equals(alias);
    }

    /** 别名对账：回前台/同步表面时核实际启用集与落盘是否一致，
     *  多开/错开/全关（小米缓存漂移）立即按落盘修复并记日志。 */
    private void reconcileIconAlias() {
        try {
            String expected = expectedIconAlias();
            java.util.List<String> enabled = new java.util.ArrayList<>();
            for (String a : Prefs.ICON_ALIASES) {
                if (aliasEnabled(a)) enabled.add(a);
            }
            for (String a : Prefs.ICON_SCHEME_ALIASES) {
                if (aliasEnabled(a)) enabled.add(a);
            }
            if (enabled.size() == 1 && enabled.get(0).equals(expected)) {
                return;
            }
            Box.appendLog("icon alias reconcile: enabled=" + enabled
                    + " expected=" + expected);
            enableIconAlias(expected);
            ProxyTileService.requestUpdate(this);
            ProxyWidgetProvider.updateAll(this);
        } catch (Throwable e) {
            Box.appendLog("icon alias reconcile failed: " + e);
        }
    }

    private void applyIconIndex(int index) {
        try {
            enableIconAlias(Prefs.ICON_ALIASES[index]);
            Prefs.setIconIndex(this, index);
            Prefs.setIconStyle(this, 0);
            ProxyTileService.requestUpdate(this);
            ProxyWidgetProvider.updateAll(this);
            syncAccentSurfaces();
        } catch (Throwable e) {
            Box.appendLog("icon apply failed: " + e);
        }
    }

    private void applyIconStyle(int style) {
        try {
            enableIconAlias(Prefs.ICON_SCHEME_ALIASES[style - 1]);
            Prefs.setIconStyle(this, style);
            ProxyTileService.requestUpdate(this);
            ProxyWidgetProvider.updateAll(this);
            syncAccentSurfaces();
        } catch (Throwable e) {
            Box.appendLog("icon style apply failed: " + e);
        }
    }

    /** 配置编辑保存：libbox check 校验，失败不保存报真实原因；
     *  成功且为当前配置已连接则热重载。 */
    private void saveConfigContent(String id, String content,
                                   MethodChannel.Result result) {
        new Thread(() -> {
            String error = null;
            try {
                error = KernelClient.checkConfigSync(this,
                        Store.ensureTunInbound(content));
            } catch (Throwable e) {
                error = e.getMessage() == null
                        ? String.valueOf(e) : e.getMessage();
            }
            final String finalError = error;
            handler.post(() -> {
                if (finalError != null) {
                    result.error("invalid",
                            t("configInvalid") + "：" + finalError, null);
                    return;
                }
                if (!Store.writeContent(this, id, content)) {
                    result.error("save", t("importFailed"), null);
                    return;
                }
                Store.ConfigMeta sel = Store.selected(this);
                if (sel != null && sel.id.equals(id)) applyRuntimeChange();
                pushSnapshot(true);
                result.success(t("saved"));
            });
        }, "save-config").start();
    }

    private void fetchUrl(String url, String nameOverride,
                          MethodChannel.Result result) {
        if (url == null || url.trim().isEmpty()) {
            result.error("url", t("importFailed"), null);
            return;
        }
        final String finalUrl = url.trim();
        new Thread(() -> {
            try {
                String[] fetched = SubUpdateReceiver.fetch(finalUrl);
                String name = nameOverride == null
                        || nameOverride.trim().isEmpty()
                        ? fetched[1] : nameOverride.trim();
                if (name == null || name.isEmpty()) {
                    try { name = new URL(finalUrl).getHost(); }
                    catch (Exception ignored) { name = "subscription"; }
                }
                final String finalName = name;
                handler.post(() -> importSubscription(
                        finalName, finalUrl, fetched[0], fetched[2], result));
            } catch (Exception e) {
                handler.post(() -> result.error("url",
                        t("importFailed") + "：" + e.getMessage(), null));
            }
        }, "fetch-config").start();
    }

    private String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 5 * 1024 * 1024) {
                throw new Exception("config too large");
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 链接导入建订阅：解析（JSON/Base64/Clash）→校验→存订阅配置。 */
    private void importSubscription(String name, String url, String raw,
                                    String subInfo,
                                    MethodChannel.Result result) {
        new Thread(() -> {
            String error = null;
            String content = null;
            List<String> warnings = new ArrayList<>();
            try {
                content = SubParser.convert(this, raw, warnings);
                error = KernelClient.checkConfigSync(this,
                        Store.ensureTunInbound(content));
            } catch (Throwable e) {
                error = e.getMessage() == null
                        ? String.valueOf(e) : e.getMessage();
            }
            final String finalError = error;
            final String finalContent = content;
            handler.post(() -> {
                if (finalError != null) {
                    Box.appendLog("订阅导入失败：" + finalError);
                    result.error("invalid",
                            t("importFailed") + "：" + finalError, null);
                    return;
                }
                Store.ConfigMeta meta = Store.addSub(
                        this, name, url, finalContent);
                String mergedInfo = Store.mergeSubInfo(subInfo,
                        Store.extractSubInfo(finalContent));
                if (meta != null && !mergedInfo.isEmpty()) {
                    meta.subInfo = mergedInfo;
                    Store.saveMeta(this, meta);
                }
                if (meta == null) {
                    result.error("import", t("importFailed"), null);
                    return;
                }
                Prefs.setSelectedConfig(this, meta.id);
                // 新手开箱：新订阅默认出口=自动选择（最低延迟），
                // 入口组名以订阅自带为准（良心云/节点选择等），
                // 入口含自动选择成员才设；之后用户选的持久化优先
                String entry = Store.entryTag(finalContent);
                if (!entry.isEmpty()
                        && Prefs.managedDefault(this, meta.id,
                                entry).isEmpty()) {
                    for (Store.Group g : Store.parseGroups(
                            finalContent)) {
                        if (!g.tag.equals(entry)) continue;
                        for (String[] item : g.items) {
                            if ("自动选择".equals(item[0])) {
                                Prefs.setManagedDefault(this,
                                        meta.id, entry, "自动选择");
                            }
                        }
                    }
                }
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(warnings.isEmpty()
                        ? t("imported")
                        : t("imported") + "\n"
                                + String.join("\n", warnings));
            });
        }, "import-sub").start();
    }

    /** 导入校验：libbox checkConfig 真校验，错误原样给出。 */
    private void importContent(String name, String content,
                               MethodChannel.Result result) {
        new Thread(() -> {
            String error = null;
            String converted = content;
            List<String> warnings = new ArrayList<>();
            try {
                // JSON 直用；Base64 节点串/Clash YAML 同样可导入
                converted = SubParser.convert(this, content,
                        warnings);
                // 无 TUN 自动补入站再校验，不拒绝配置
                error = KernelClient.checkConfigSync(this,
                        Store.ensureTunInbound(converted));
            } catch (Throwable e) {
                error = String.valueOf(e.getMessage());
            }
            final String finalError = error;
            final String finalContent = converted;
            handler.post(() -> {
                if (finalError != null) {
                    Box.appendLog("配置校验未通过：" + finalError);
                    result.error("invalid",
                            t("configInvalid") + "：" + finalError, null);
                    return;
                }
                Store.ConfigMeta meta = Store.add(this, name, finalContent);
                if (meta == null) {
                    result.error("import", t("importFailed"), null);
                    return;
                }
                Prefs.setSelectedConfig(this, meta.id);
                applyRuntimeChange();
                pushSnapshot(true);
                result.success(warnings.isEmpty()
                        ? t("imported")
                        : t("imported") + "\n"
                                + String.join("\n", warnings));
            });
        }, "import-check").start();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode,
                                              Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            MethodChannel.Result r = pendingVpnResult;
            pendingVpnResult = null;
            Box.step("vpn-grant-result " + resultCode);
            if (resultCode == RESULT_OK && Box.desiredOn == 0) {
                // 授权弹窗期间用户已改主意关：不启动
                if (r != null) r.success("stopped");
            } else if (resultCode == RESULT_OK) {
                try {
                    startVpn();
                    if (r != null) r.success("started");
                } catch (Throwable e) {
                    Box.appendLog("start after vpn grant failed: " + e);
                    Box.setState(Box.STOPPED, String.valueOf(e));
                    if (r != null) r.error("start", String.valueOf(e), null);
                }
            } else {
                Box.lastError = t("vpnPermission");
                Box.lastErrorKind = "vpn";
                Box.lastErrorDetail = "";
                if (r != null) r.error("vpn", t("vpnPermission"), null);
            }
            pushSnapshot(true);
        } else if (requestCode == REQ_FILE) {
            MethodChannel.Result r = pendingImportResult;
            pendingImportResult = null;
            if (r == null) return;
            if (resultCode != RESULT_OK || data == null
                    || data.getData() == null) {
                r.success("cancelled");
                return;
            }
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    InputStream in = getContentResolver().openInputStream(uri);
                    String content = readAll(in);
                    in.close();
                    String name = uri.getLastPathSegment();
                    if (name == null || name.isEmpty()) name = "config";
                    int slash = name.lastIndexOf('/');
                    if (slash >= 0) name = name.substring(slash + 1);
                    final String finalName = name;
                    handler.post(() -> importContent(finalName, content, r));
                } catch (Exception e) {
                    handler.post(() -> r.error("file",
                            t("importFailed") + "：" + e.getMessage(), null));
                }
            }, "read-config-file").start();
        } else if (requestCode == REQ_ROUTE_FILE
                || requestCode == REQ_ROUTE_EXPORT) {
            MethodChannel.Result r = pendingRouteResult;
            pendingRouteResult = null;
            if (r == null) return;
            if (resultCode != RESULT_OK || data == null
                    || data.getData() == null) {
                r.success("cancelled");
                return;
            }
            Uri uri = data.getData();
            boolean isExport = requestCode == REQ_ROUTE_EXPORT;
            new Thread(() -> {
                try {
                    if (isExport) {
                        try (java.io.OutputStream out =
                                getContentResolver()
                                        .openOutputStream(uri, "wt")) {
                            out.write(CustomRoutes.exportJson(this)
                                    .getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                        handler.post(() -> r.success("exported"));
                        return;
                    }
                    byte[] bytes;
                    try (InputStream in = getContentResolver()
                            .openInputStream(uri)) {
                        ByteArrayOutputStream bos =
                                new ByteArrayOutputStream();
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                            if (bos.size() > 32 * 1024 * 1024) {
                                throw new Exception("file too large");
                            }
                        }
                        bytes = bos.toByteArray();
                    }
                    String name = uri.getLastPathSegment();
                    if (name == null || name.isEmpty()) name = "rules";
                    int slash = name.lastIndexOf('/');
                    if (slash >= 0) name = name.substring(slash + 1);
                    String low = name.toLowerCase();
                    int count;
                    boolean binary = bytes.length >= 3
                            && bytes[0] == 'S' && bytes[1] == 'R'
                            && bytes[2] == 'S';
                    if (binary || low.endsWith(".srs")) {
                        count = CustomRoutes.importRuleSetFile(
                                this, name, bytes);
                    } else {
                        String text = new String(bytes,
                                StandardCharsets.UTF_8);
                        // source 规则集 {rules:[{domain_suffix..}]}
                        // 与导出格式区分：无 kind 且规则条目是
                        // sing-box 匹配字段时按规则集文件导入。
                        boolean sourceSet = false;
                        try {
                            org.json.JSONObject o =
                                    new org.json.JSONObject(text);
                            org.json.JSONArray rs =
                                    o.optJSONArray("rules");
                            if (rs != null && !o.has("kind")
                                    && rs.length() > 0) {
                                org.json.JSONObject first =
                                        rs.optJSONObject(0);
                                if (first != null && !first.has("name")
                                        && !first.has("action")) {
                                    sourceSet = true;
                                }
                            }
                        } catch (Exception ignored) { }
                        count = sourceSet
                                ? CustomRoutes.importRuleSetFile(
                                        this, name, bytes)
                                : CustomRoutes.importJson(this, text);
                    }
                    final int finalCount = count;
                    handler.post(() -> {
                        applyRuntimeChange();
                        pushSnapshot(true);
                        r.success(finalCount);
                    });
                } catch (Exception e) {
                    handler.post(() -> r.error("route",
                            e.getMessage(), null));
                }
            }, "custom-route-file").start();
        } else if (requestCode == REQ_SCOPE_FILE
                || requestCode == REQ_SCOPE_EXPORT) {
            MethodChannel.Result r = pendingScopeResult;
            pendingScopeResult = null;
            if (r == null) return;
            if (resultCode != RESULT_OK || data == null
                    || data.getData() == null) {
                r.success("cancelled");
                return;
            }
            Uri uri = data.getData();
            boolean isExport = requestCode == REQ_SCOPE_EXPORT;
            new Thread(() -> {
                try {
                    if (isExport) {
                        try (java.io.OutputStream out =
                                getContentResolver()
                                        .openOutputStream(uri, "wt")) {
                            out.write(pendingScopeExportJson
                                    .getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                        handler.post(() -> r.success("exported"));
                        return;
                    }
                    String text;
                    try (InputStream in = getContentResolver()
                            .openInputStream(uri)) {
                        ByteArrayOutputStream bos =
                                new ByteArrayOutputStream();
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                            if (bos.size() > 4 * 1024 * 1024) {
                                throw new Exception("file too large");
                            }
                        }
                        text = new String(bos.toByteArray(),
                                StandardCharsets.UTF_8).trim();
                    }
                    // 认导出 JSON、包名数组、纯文本包名清单三种
                    int mode = -1;
                    List<String> pkgs = new ArrayList<>();
                    try {
                        org.json.JSONObject o =
                                new org.json.JSONObject(text);
                        mode = o.optInt("mode", -1);
                        org.json.JSONArray arr =
                                o.optJSONArray("packages");
                        if (arr == null) arr = o.optJSONArray("apps");
                        if (arr == null) {
                            arr = o.optJSONArray("bypassApps");
                        }
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                pkgs.add(arr.optString(i));
                            }
                        }
                    } catch (Exception notObject) {
                        try {
                            org.json.JSONArray arr =
                                    new org.json.JSONArray(text);
                            for (int i = 0; i < arr.length(); i++) {
                                pkgs.add(arr.optString(i));
                            }
                        } catch (Exception notArray) {
                            for (String tok : text.split("[\\s,;]+")) {
                                if (tok.contains(".")
                                        && tok.matches(
                                                "[A-Za-z0-9_.]+")) {
                                    pkgs.add(tok);
                                }
                            }
                        }
                    }
                    Map<String, Object> out = new HashMap<>();
                    out.put("mode", mode);
                    out.put("packages", pkgs);
                    handler.post(() -> r.success(out));
                } catch (Exception e) {
                    handler.post(() -> r.error("scope",
                            e.getMessage(), null));
                }
            }, "proxy-scope-file").start();
        } else if (requestCode == REQ_KERNEL_FILE) {
            MethodChannel.Result r = pendingKernelResult;
            pendingKernelResult = null;
            if (r == null) return;
            if (resultCode != RESULT_OK || data == null
                    || data.getData() == null) {
                r.success("cancelled");
                return;
            }
            Uri uri = data.getData();
            new Thread(() -> {
                try (InputStream in = getContentResolver()
                        .openInputStream(uri)) {
                    org.json.JSONObject item =
                            CustomKernels.importPack(this, in);
                    handler.post(() -> {
                        pushSnapshot(true);
                        r.success("已导入 "
                                + item.optString("name"));
                    });
                } catch (Exception e) {
                    handler.post(() -> r.error("kernel_import",
                            String.valueOf(e.getMessage()), null));
                }
            }, "import-kernel-file").start();
        } else if (requestCode == REQ_AWA_FILE) {
            MethodChannel.Result r = pendingAwaResult;
            pendingAwaResult = null;
            if (r == null) return;
            if (resultCode != RESULT_OK || data == null
                    || data.getData() == null) {
                r.success("cancelled");
                return;
            }
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    byte[] bytes;
                    try (InputStream in = getContentResolver()
                            .openInputStream(uri)) {
                        ByteArrayOutputStream bos =
                                new ByteArrayOutputStream();
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                            if (bos.size() > 32 * 1024 * 1024) {
                                throw new Exception("file too large");
                            }
                        }
                        bytes = bos.toByteArray();
                    }
                    RuleSets.importAwa(this, bytes);
                    handler.post(() -> {
                        applyRuntimeChange();
                        pushSnapshot(true);
                        r.success(true);
                    });
                } catch (IllegalArgumentException e) {
                    // 不是合法规则集：旧缓存未动，界面给本地化原因
                    handler.post(() -> r.error("awa_invalid",
                            "invalid", null));
                } catch (Exception e) {
                    handler.post(() -> r.error("awa_import",
                            String.valueOf(e.getMessage()), null));
                }
            }, "import-awa-file").start();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        pushSnapshot(true);
    }
}
