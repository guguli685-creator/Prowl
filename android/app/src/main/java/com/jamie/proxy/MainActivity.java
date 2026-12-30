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
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.core.view.WindowCompat;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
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
import io.nekohasekai.libbox.Connection;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.ProcessInfo;
import io.nekohasekai.libbox.StringIterator;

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
            "bypassApps", "permissions", "presets", "iconColors",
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

    private final Box.Listener boxListener = () -> pushSnapshot(false);
    // 一键导入深链待确认：订阅地址只存原生内存，不进快照/日志，
    // Dart 只拿到名称与来源域名弹确认窗，用户点导入才拉取。
    private String deepLinkUrl = "";
    private String deepLinkName = "";
    private String deepLinkHost = "";
    private int deepLinkSeq = 0;
    private static boolean launchAutoTried = false;

    // 状态栏/导航栏颜色 API35 起弃用（系统强制 edge-to-edge），
    // API<35 仍需显式透明，保留调用。
    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleDeepLink(getIntent());
        SubUpdateReceiver.scheduleAll(this);
        // 延迟旧真值先显，新测回填替换，不开页大片测速中
        if (Box.delays.isEmpty()) {
            Box.delays.putAll(Prefs.delayCache(this));
        }
        // 规则集预取：内置核心集解包 + 缺失集直连试下，不阻塞界面
        RuleSets.prefetchSelected(this);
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
        syncAccentSurfaces();
        // 打开自动连接（默认关）：每进程只试一次，走正常
        // toggleConnect 链（VPN 未授权会弹系统授权，不绕过）
        if (!launchAutoTried && Prefs.autoConnect(this)
                && Box.state == Box.STOPPED
                && Store.selected(this) != null) {
            launchAutoTried = true;
            handler.postDelayed(() -> {
                if (Box.state == Box.STOPPED) {
                    toggleConnect(new MethodChannel.Result() {
                        @Override public void success(Object r) { }
                        @Override public void error(String c,
                                String m, Object d) { }
                        @Override public void notImplemented() { }
                    });
                }
            }, 600);
        }
    }

    /**
     * 选色后全部表面同色：最近任务窗口（图标+标题栏色）、
     * 窗口背景、桌面图标（非手动模式跟强调色）、前台通知。
     */
    @SuppressWarnings("deprecation") // TaskDescription 旧构造，兼容 API<33
    private void syncAccentSurfaces() {
        try {
            int color = Prefs.iconDisplayColor(this);
            // Builder.setIcon 只收资源 id，动态色猫图 Bitmap
            // 只能走旧构造，保留。
            setTaskDescription(new ActivityManager.TaskDescription(
                    Prefs.t(this, "appName"),
                    Prefs.catBitmap(this, 192, color), 0xFFFFFFFF));
            getWindow().setBackgroundDrawable(
                    new ColorDrawable(Prefs.bg(this)));
            if (!"manual".equals(Prefs.iconMode(this))) {
                int idx = Prefs.nearestIconIndex(Prefs.accent(this));
                if (idx != Prefs.iconIndex(this)) applyIconIndex(idx);
            }
            if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
                startService(new Intent(this, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_REFRESH));
            }
        } catch (Throwable e) {
            Box.appendLog("accent sync failed: " + e);
        }
    }

    @Override
    public void configureFlutterEngine(@NonNull FlutterEngine engine) {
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
                    || "prowl".equals(scheme))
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
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        // 壁纸换了动态色跟着变：回前台同步全部表面
        syncAccentSurfaces();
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

    private void pushSnapshot(boolean force) {
        if (sink == null || !foreground) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastPushAt < 300) return;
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
            try { snap = snapshot(curForce); }
            catch (Throwable e) {
                Box.appendLog("snapshot failed: " + e);
            }
            if (snap != null) {
                final Map<String, Object> out = snap;
                handler.post(() -> {
                    if (sink != null && foreground) {
                        try { sink.success(out); }
                        catch (Throwable e) {
                            Box.appendLog("snapshot send failed: " + e);
                        }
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

    private Map<String, Object> snapshot(boolean full) {
        Map<String, Object> m = new HashMap<>();
        m.put("state", Box.state);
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

        List<Map<String, Object>> conns = new ArrayList<>();
        // Box.connections 是写方整体替换的不可变快照引用：先取本地引用
        // 再遍历，回调线程更新连接表不会让这里 CME（旧版锁 connections
        // 本身、写方却在 connMap 锁下 clear/addAll，锁的不是同一把）。
        List<Connection> connSnapshot = Box.connections;
        for (Connection c : connSnapshot) {
            Map<String, Object> cm = new HashMap<>();
            String dest = c.getDomain();
            if (dest == null || dest.isEmpty()) dest = c.getDestination();
            cm.put("destination", dest == null ? "" : dest);
            cm.put("outbound", c.getOutbound() == null ? "" : c.getOutbound());
            cm.put("rule", c.getRule() == null ? "" : c.getRule());
            cm.put("network", c.getNetwork() == null ? "" : c.getNetwork());
            java.util.concurrent.atomic.AtomicLongArray traffic =
                    Box.connTraffic.get(c.getID());
            cm.put("uplinkTotal", traffic != null ? traffic.get(0)
                    : c.getUplinkTotal());
            cm.put("downlinkTotal", traffic != null ? traffic.get(1)
                    : c.getDownlinkTotal());
            String[] app = appInfo(c);
            cm.put("appPackage", app[0]);
            cm.put("appName", app[1]);
            cm.put("appIcon", app[2]);
            conns.add(cm);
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
        m.put("bypassCn", Prefs.bypassCn(this));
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
        m.put("updPrompt", Update.prompt);
        m.put("theme", Prefs.themePref(this));
        m.put("language", Prefs.languagePref(this));
        m.put("insecureTls", Prefs.insecureTls(this));
        m.put("hideTimeout", Prefs.hideTimeout(this));
        m.put("sortByDelay", Prefs.sortByDelay(this));
        m.put("favoriteNodes", Prefs.favoriteNodes(this,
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
        m.put("dynamicColor", Prefs.dynamicColor(this));
        m.put("customColor", Prefs.customColor(this));
        m.put("accent", Prefs.accent(this));
        m.put("accentExplicit", Prefs.accentExplicit(this));
        m.put("crashUnread", App.crashUnread(this));
        List<Integer> presets = new ArrayList<>();
        for (int p : Prefs.SEED_PRESETS) presets.add(p);
        m.put("presets", presets);
        m.put("iconMode", Prefs.iconMode(this));
        m.put("iconIndex", Prefs.iconIndex(this));
        List<Integer> iconColors = new ArrayList<>();
        for (int p : Prefs.ICON_COLORS) iconColors.add(p);
        m.put("iconColors", iconColors);
        m.put("followSystemFont", Prefs.followSystemFont(this));
        m.put("animations", Prefs.animations(this));
        m.put("navStyle", Prefs.navStyle(this));
        m.put("navShowText", Prefs.navShowText(this));
        m.put("navExpand", Prefs.navExpand(this));
        m.put("navShowHome", Prefs.navShow(this, "nav_show_home"));
        m.put("navShowConfigs", Prefs.navShow(this, "nav_show_configs"));
        m.put("navShowRules", Prefs.navShow(this, "nav_show_rules"));
        m.put("coreVersion", App.coreVersion(this));
        m.put("versionName", App.versionName(this));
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
        return m;
    }

    /** package -> [package, 应用名, 图标 PNG base64]，缓存避免每秒快照重解。 */
    private static final Map<String, String[]> appCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private String[] appInfo(Connection c) {
        String pkg = "";
        try {
            ProcessInfo pi = c.getProcessInfo();
            if (pi != null) {
                StringIterator it = pi.packageNames();
                if (it != null && it.hasNext()) pkg = it.next();
                if ((pkg == null || pkg.isEmpty()) && pi.getUserID() > 0) {
                    String[] pkgs = getPackageManager()
                            .getPackagesForUid(pi.getUserID());
                    if (pkgs != null && pkgs.length > 0) pkg = pkgs[0];
                }
                if ((pkg == null || pkg.isEmpty())
                        && pi.getUserName() != null
                        && pi.getUserName().contains(".")) {
                    pkg = pi.getUserName();
                }
            }
        } catch (Throwable ignored) { }
        if (pkg == null || pkg.isEmpty()) return new String[]{"", "", ""};
        return appInfoByPackage(pkg);
    }

    private String[] appInfoByPackage(String pkg) {
        synchronized (appCache) {
            String[] hit = appCache.get(pkg);
            if (hit != null) return hit;
        }
        String name = "", icon = "";
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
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
        synchronized (appCache) {
            if (appCache.size() >= 64) appCache.clear();
            appCache.put(pkg, out);
        }
        return out;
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
            case "getSnapshot": {
                // 全量构建走同一构建池串行（与推送哈希对齐
                // 不交错），主线程只回结果
                clipboardHasLink();
                snapshotExec.execute(() -> {
                    Map<String, Object> snap = null;
                    Throwable err = null;
                    try { snap = snapshot(true); }
                    catch (Throwable e) { err = e; }
                    final Map<String, Object> out = snap;
                    final Throwable ferr = err;
                    handler.post(() -> {
                        if (ferr != null) {
                            result.error("native",
                                    String.valueOf(ferr), null);
                        } else {
                            result.success(out);
                        }
                    });
                });
                break;
            }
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
                if (Box.state == Box.STARTED
                        && !Box.selectOutbound(targetGroup, tag)) {
                    result.error("select", t("selectFailed"), null);
                    break;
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
                result.success(true);
                break;
            }
            case "testDelay": {
                Store.ConfigMeta meta = Store.selected(this);
                String content = meta == null ? null
                        : Store.read(this, meta.id);
                if (content == null) {
                    result.error("noConfig", t("noConfig"), null);
                    break;
                }
                // 已连接优先 libbox urlTest 代理延迟；
                // 未连接走独立 TCP 连接计时，不写死必须启动服务。
                if (Box.state == Box.STARTED && Box.clientReady()) {
                    if (Box.urlTestAll(Store.testItems(this, content))) {
                        Box.delayKind = "proxy";
                        result.success("proxy");
                        break;
                    }
                }
                if (Box.state == Box.STARTED) Box.connectClient(this);
                if (Box.tcpTest(content)) result.success("tcp");
                else result.error("noNodes", t("noNodes"), null);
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
                if ("bypass".equals(key)) Prefs.setBypassCn(this, on);
                else if ("adblock".equals(key)) Prefs.setAdBlock(this, on);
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
                Update.download(this);
                result.success(true);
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
            case "ackUpdatePrompt":
                Update.prompt = false;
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
                Box.clearLogsRemote();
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
            case "setDynamicColor":
                Prefs.setDynamicColor(this, call.<Boolean>argument("value"));
                syncAccentSurfaces();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setCustomColor":
                Prefs.setCustomColor(this, intArg(call, "value"));
                Prefs.setDynamicColor(this, false);
                syncAccentSurfaces();
                pushSnapshot(true);
                result.success(true);
                break;
            case "setPrefBool": {
                String key = call.<String>argument("key");
                java.util.Set<String> allowed = new java.util.HashSet<>(
                        java.util.Arrays.asList("follow_system_font",
                                "animations", "nav_show_text", "nav_expand",
                                "nav_show_home", "nav_show_configs",
                                "nav_show_data"));
                if (!allowed.contains(key)) {
                    result.error("pref", "unknown key", null);
                    break;
                }
                Prefs.setBool(this, key, call.<Boolean>argument("value"));
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setNavStyle":
                Prefs.setInt(this, "nav_style", intArg(call, "value"));
                pushSnapshot(true);
                result.success(true);
                break;
            case "setIconMode": {
                String mode = call.<String>argument("value");
                Prefs.setIconMode(this, mode);
                if ("manual".equals(mode)) {
                    applyIconIndex(Prefs.iconIndex(this));
                } else {
                    applyIconIndex(Prefs.nearestIconIndex(
                            Prefs.iconSourceColor(this, mode)));
                }
                syncAccentSurfaces();
                pushSnapshot(true);
                result.success(true);
                break;
            }
            case "setIconIndex": {
                int idx = intArg(call, "value");
                Prefs.setIconMode(this, "manual");
                applyIconIndex(idx);
                syncAccentSurfaces();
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
                        if (error == null) result.success(t("subUpdated"));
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
                            return err == null ? null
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
            case "getInstalledApps": {
                new Thread(() -> {
                    List<Map<String, Object>> apps = installedApps();
                    handler.post(() -> result.success(apps));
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
                        && !"mixed".equals(stack)) stack = "gvisor";
                if (mtu < 576 || mtu > 65535) {
                    result.error("tun", "MTU 576-65535", null);
                    break;
                }
                Prefs.setTun(this, stack, mtu,
                        Boolean.TRUE.equals(call.<Boolean>argument("strict")),
                        Boolean.TRUE.equals(call.<Boolean>argument("autoRoute")));
                String applied = applyReconnectChange();
                pushSnapshot(true);
                result.success(applied);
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
            default:
                result.notImplemented();
        }
    }

    private void applyRuntimeChange() {
        if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
            Intent intent = new Intent(this, VpnSvc.class)
                    .setAction(VpnSvc.ACTION_RELOAD);
            startService(intent);
        }
    }

    /** 需重建 TUN 才生效的设置（代理范围/TUN 参数）统一走
     *  受控重连：已连接立即重连生效，未连接只保存。 */
    private String applyReconnectChange() {
        if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
            Intent intent = new Intent(this, VpnSvc.class)
                    .setAction(VpnSvc.ACTION_RECONNECT);
            startService(intent);
            return "reconnecting";
        }
        return "saved";
    }

    private void toggleConnect(MethodChannel.Result result) {
        Box.step("toggle-connect state=" + Box.state);
        if (Box.state == Box.STOPPING) {
            result.success("stopping");
            return;
        }
        if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
            Intent intent = new Intent(this, VpnSvc.class)
                    .setAction(VpnSvc.ACTION_STOP);
            startService(intent);
            result.success("stopped");
            return;
        }
        if (Store.selected(this) == null) {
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
        try {
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()
                    || cm.getPrimaryClip() == null
                    || cm.getPrimaryClip().getItemCount() == 0) {
                return false;
            }
            CharSequence text = cm.getPrimaryClip()
                    .getItemAt(0).coerceToText(this);
            if (text == null) return false;
            String v = text.toString().trim().toLowerCase(
                    java.util.Locale.US);
            return v.startsWith("http://") || v.startsWith("https://")
                    || v.startsWith("vless://") || v.startsWith("vmess://")
                    || v.startsWith("trojan://") || v.startsWith("ss://")
                    || v.startsWith("hysteria2://")
                    || v.startsWith("hy2://");
        } catch (Throwable e) {
            return false;
        }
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
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()
                || cm.getPrimaryClip() == null
                || cm.getPrimaryClip().getItemCount() == 0) {
            result.error("clipboard", t("clipboardEmpty"), null);
            return;
        }
        CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
        if (text == null || text.toString().trim().isEmpty()) {
            result.error("clipboard", t("clipboardEmpty"), null);
            return;
        }
        String content = text.toString().trim();
        if (content.startsWith("http://") || content.startsWith("https://")) {
            fetchUrl(content, "", result);
        } else {
            importContent(t("clipboardName"), content, result);
        }
    }

    /** 桌面图标色档切换：先启用新入口再禁用其余，DONT_KILL_APP。 */
    private void applyIconIndex(int index) {
        try {
            PackageManager pm = getPackageManager();
            String pkg = getPackageName();
            pm.setComponentEnabledSetting(
                    new android.content.ComponentName(pkg,
                            pkg + "." + Prefs.ICON_ALIASES[index]),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            for (int i = 0; i < Prefs.ICON_ALIASES.length; i++) {
                if (i == index) continue;
                pm.setComponentEnabledSetting(
                        new android.content.ComponentName(pkg,
                                pkg + "." + Prefs.ICON_ALIASES[i]),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
            }
            Prefs.setIconIndex(this, index);
        } catch (Throwable e) {
            Box.appendLog("icon apply failed: " + e);
        }
    }

    /** 配置编辑保存：libbox check 校验，失败不保存报真实原因；
     *  成功且为当前配置已连接则热重载。 */
    private void saveConfigContent(String id, String content,
                                   MethodChannel.Result result) {
        new Thread(() -> {
            String error = null;
            try {
                if (!App.ensureLibbox(this)) {
                    error = "libbox: " + App.libboxError();
                } else {
                    Libbox.checkConfig(Store.ensureTunInbound(content));
                }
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
                if (!App.ensureLibbox(this)) {
                    error = "libbox: " + App.libboxError();
                } else {
                    Libbox.checkConfig(Store.ensureTunInbound(content));
                }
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
                if (!App.ensureLibbox(this)) {
                    error = "libbox: " + App.libboxError();
                } else {
                    // 无 TUN 自动补入站再校验，不拒绝配置
                    Libbox.checkConfig(Store.ensureTunInbound(converted));
                }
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
            if (resultCode == RESULT_OK) {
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
