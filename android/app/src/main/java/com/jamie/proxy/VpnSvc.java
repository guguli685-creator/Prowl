package com.jamie.proxy;

import com.jamie.prowl.R;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.ProxyInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.system.OsConstants;
import android.util.Log;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

import io.nekohasekai.libbox.BridgeOptions;
import io.nekohasekai.libbox.BridgeSession;
import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.ConnectionOwner;
import io.nekohasekai.libbox.ExchangeContext;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.LocalDNSTransport;
import io.nekohasekai.libbox.NeighborUpdateListener;
import io.nekohasekai.libbox.NetworkInterfaceIterator;
import io.nekohasekai.libbox.OverrideOptions;
import io.nekohasekai.libbox.PlatformInterface;
import io.nekohasekai.libbox.PlatformUser;
import io.nekohasekai.libbox.RoutePrefix;
import io.nekohasekai.libbox.RoutePrefixIterator;
import io.nekohasekai.libbox.ShellSession;
import io.nekohasekai.libbox.StringIterator;
import io.nekohasekai.libbox.SystemProxyStatus;
import io.nekohasekai.libbox.TunOptions;
import io.nekohasekai.libbox.WIFIState;

/**
 * VpnService + libbox 平台接口。平台层实现参照官方
 * sing-box-for-android 的 VPNService/PlatformInterfaceWrapper（结构借鉴，
 * 代码为本项目 Java 重写）。
 */
public class VpnSvc extends VpnService implements PlatformInterface,
        io.nekohasekai.libbox.CommandServerHandler {

    public static final String ACTION_START = "com.jamie.proxy.START";
    public static final String ACTION_STOP = "com.jamie.proxy.STOP";
    public static final String ACTION_RELOAD = "com.jamie.proxy.RELOAD";
    public static final String ACTION_RECONNECT = "com.jamie.proxy.RECONNECT";
    public static final String ACTION_REFRESH = "com.jamie.proxy.REFRESH_NOTIF";

    // v0.41 换新渠道：旧 "proxy" 是 IMPORTANCE_LOW，HyperOS
    // 把低重要性通知折叠排底（Jamie：通知不是一直在顶部）；
    // 已建渠道重要性改不了，只能换 ID 迁移并删旧渠道。
    private static final String CHANNEL = "proxy_status";
    private static final int NOTIF_ID = 1;

    private CommandServer server;
    private ParcelFileDescriptor tunFd;
    /** 当前运行内核是否为 mihomo（:kernel 进程内一处状态）。 */
    private volatile boolean mihomoActive = false;
    private volatile boolean concordActive = false;
    private ConnectivityManager connectivity;
    private volatile Network defaultNetwork;
    private InterfaceUpdateListener ifaceListener;
    private ConnectivityManager.NetworkCallback networkCallback;
    private long lastNotifAt = 0;
    /** 上一份成功运行的 runtime 配置与所属配置 id：重载/切配置
     *  失败自动回滚重起它，正在跑的连接不能被坏配置弄死。 */
    private String lastGoodRuntime;
    private String lastGoodConfigId;
    /** 降级运行（规则集没下载好）所属配置：壳子后台经 TUN
     *  下载补齐后热重载。gen 代次使切配置/断开后旧任务失效。 */
    private volatile String degradedConfigId;
    private volatile int ruleSetGen;
    private volatile int ruleSetUpdateGen;
    /** 节点域名预解析代次/已应用状态：后台补齐或网络切换后
     *  只热重载一次，不循环；失败保留旧运行副本。 */
    private volatile int nodeDnsGen;
    private volatile int appliedNodeDnsResolved = -1;
    private volatile String appliedNodeDnsConfigId;
    private volatile String appliedNodeDnsNetworkKey;
    private final java.util.concurrent.atomic.AtomicBoolean
            nodeDnsRefreshRunning =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile String lastDnsServersKey = "";
    private volatile String lastNodeDnsReloadKey = "";

    private final Box.Listener boxListener = () -> updateNotification(false);

    // LocalDns raw exchange 回调池：单线程会成为整组并发瓶颈，
    // 改有界 8 线程（与节点预解析并发同档）。
    private static final java.util.concurrent.Executor DNS_EXECUTOR =
            java.util.concurrent.Executors.newFixedThreadPool(8,
                    runnable -> {
                        Thread t = new Thread(runnable, "local-dns");
                        t.setDaemon(true);
                        return t;
                    });

    @Override public void onCreate() {
        super.onCreate();
        try {
            connectivity = (ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            createChannel();
        } catch (Throwable e) {
            Box.appendLog("vpn service onCreate failed: " + e);
        }
        Box.addListener(boxListener);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            return onStartCommandInner(intent);
        } catch (Throwable e) {
            // 前台服务/通知等任何启动异常：界面报错+日志，不闪退。
            Box.appendLog("vpn service start failed: " + e);
            try { fail(String.valueOf(e)); } catch (Throwable ignored) { }
            return START_NOT_STICKY;
        }
    }

    private int onStartCommandInner(Intent intent) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            Box.desiredOn = 0;
            Prefs.setDesiredOn(this, 0); // 用户关：冷启动不复活
            Box.manualControl = true;
            stopBox();
            return START_NOT_STICKY;
        }
        if (ACTION_REFRESH.equals(action)) {
            // 选色后通知同色刷新，不动内核
            updateNotification(true);
            return START_NOT_STICKY;
        }
        if (ACTION_RELOAD.equals(action)) {
            if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
                new Thread(this::reloadBox, "box-reload").start();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_RECONNECT.equals(action)) {
            // 代理范围/TUN 参数只在 TUN 建立时写入，热重载不重建
            // TUN 不生效：已连接时受控重连一次立即生效。
            if (Box.state == Box.STARTED || Box.state == Box.STARTING) {
                new Thread(this::reconnectBox, "box-reconnect").start();
            }
            return START_NOT_STICKY;
        }
        Box.desiredOn = 1;
        Prefs.setDesiredOn(this, 1); // 用户开：冷启动接着开
        // FGS 覆盖整个切换/启动窗口：toggle 一进来先上前台，
        // 不等内核连接成功，划后台/importance 不掉后台级。
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification(),
                    android.content.pm.ServiceInfo
                            .FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
        } else {
            startForeground(NOTIF_ID, buildNotification());
        }
        Box.step("foreground-started");
        CoreLog.log(this, Kernels.baseEngineId(this),
                "fgs", "started", -1, "state=" + Box.state);
        if (Box.state == Box.STARTED || Box.state == Box.STARTING
                || Box.state == Box.STOPPING) {
            return START_STICKY;
        }
        Box.setState(Box.STARTING, null);
        Box.step("service-start");
        startKernelThread();
        // 连接中被系统/HyperOS 杀进程或划掉后台后，系统可
        // 重建服务；desired=1 落盘，重建走 ACTION_START 恢复。
        // 用户手动关/fail 都 stopSelf，不会被 sticky 复活。
        return START_STICKY;
    }

    /** 连接中划掉后台任务：VPN 前台服务保活，不停内核、
     *  不清 desired；OEM 强杀进程则靠 START_STICKY+desired
     *  落盘在重开/系统重建时恢复。 */
    @Override public void onTaskRemoved(Intent rootIntent) {
        Box.appendLog("task removed desired=" + Box.desiredOn
                + " state=" + Box.state);
        CoreLog.log(this, Kernels.baseEngineId(this),
                "task-removed", Box.desiredOn == 1 ? "keep" : "idle",
                -1, "state=" + Box.state);
        if (Box.desiredOn == 1
                && (Box.state == Box.STARTED
                        || Box.state == Box.STARTING)) {
            updateNotification(true);
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override public IBinder onBind(Intent intent) {
        return super.onBind(intent);
    }

    @Override public void onRevoke() {
        Box.appendLog("VPN 被系统收回或被其他应用接管，已断开");
        CoreLog.log(this, Kernels.baseEngineId(this),
                "vpn-revoke", "disconnected", -1,
                "VPN 被其他应用接管或系统收回");
        Box.desiredOn = 0;
        Prefs.setDesiredOn(this, 0); // 授权被收回：不自动恢复
        stopBox();
    }

    @Override public void onDestroy() {
        Box.removeListener(boxListener);
        try { stopBoxInternal(); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    // ---- 内核启停 ----

    private void startKernelThread() {
        new Thread(this::startBox, "box-start").start();
        // 看门狗：连接中超过 30 秒没起来就报错停下，不无限转圈。
        new Thread(() -> {
            try { Thread.sleep(30_000); } catch (InterruptedException e) { return; }
            if (Box.state == Box.STARTING && Box.desiredOn != 0) {
                Box.appendLog("start watchdog timeout kernel="
                        + Kernels.currentId(VpnSvc.this));
                App.appendCrash(VpnSvc.this, "start-watchdog",
                        "kernel", Kernels.currentId(VpnSvc.this));
                fail("启动超时，请看诊断日志");
            }
        }, "box-watchdog").start();
    }

    /** 启动中途用户改关：检查点中止，不等整链跑完。 */
    private boolean abortIfDesiredOff() {
        if (Box.desiredOn != 0) return false;
        Box.appendLog("start aborted: user desired off");
        try { stopBoxInternal(); } catch (Throwable ignored) { }
        Box.disconnectClient();
        Box.setState(Box.STOPPED, null);
        try { stopForeground(STOP_FOREGROUND_REMOVE); }
        catch (Throwable ignored) { }
        try { stopSelf(); } catch (Throwable ignored) { }
        return true;
    }

    private synchronized void startBox() {
        Box.step("start-box");
        String baseEngine = Kernels.baseEngineId(this);
        if (Box.groupSelected.isEmpty()) {
            Box.groupSelected.putAll(
                    Prefs.loadGroupSelected(this));
        }
        long startT0 = System.currentTimeMillis();
        CoreLog.log(this, baseEngine, "start", "begin", -1,
                "selected=" + Kernels.currentId(this)
                        + " actual=" + baseEngine
                        + " pid=" + android.os.Process.myPid()
                        + " mode=" + Prefs.mode(this)
                        + " groups=" + Box.groupSelected.size());
        if (Kernels.MIHOMO.equals(baseEngine)
                || Kernels.CONCORD.equals(baseEngine)) {
            boolean ok = Kernels.CONCORD.equals(baseEngine)
                    ? startConcord() : startMihomo();
            CoreLog.log(this, baseEngine, "start",
                    ok ? "ok" : "fail",
                    System.currentTimeMillis() - startT0,
                    ok ? "" : String.valueOf(
                            Box.lastErrorDetail));
            if (ok) return;
            // 失败自动回退 sing-box 并提示（不假装切成功）
            Prefs.sp(this).edit()
                    .putString("kernelId", Kernels.SING_BOX)
                    .commit();
            Box.appendLog(baseEngine
                    + " start failed, fallback sing-box");
            CoreLog.log(this, baseEngine, "fallback",
                    "sing-box", -1,
                    String.valueOf(Box.lastErrorDetail));
            App.appendCrash(this, baseEngine + "-fallback",
                    "kernel",
                    String.valueOf(Box.lastErrorDetail));
            // mihomo Go runtime 已加载：同进程再载 libbox
            // 必崩（check-config go.log 实证）。重启进程
            // 回退 sing-box，主进程见标志自动重连。
            // 真因落盘：杀进程后主进程读回显示，不被
            // 「内核已退出」覆盖（真机视频）。
            Prefs.sp(this).edit().putBoolean(
                    "kernelRestartReconnect", true)
                    .putString("kernelFallbackError",
                            Box.lastError == null ? ""
                                    : Box.lastError)
                    .putString("kernelFallbackDetail",
                            Box.lastErrorDetail == null ? ""
                                    : Box.lastErrorDetail)
                    .commit();
            Box.appendLog("fallback via kernel process restart");
            android.os.Process.killProcess(
                    android.os.Process.myPid());
            return;
        }
        try {
            Box.step("libbox-setup");
            if (!App.ensureLibbox(this)) {
                fail("libbox setup: " + App.libboxError());
                return;
            }
            Box.step("libbox-setup-ok");
            Store.ConfigMeta meta = Store.selected(this);
            if (meta == null) {
                fail(Prefs.t(this, "noConfig"));
                return;
            }
            String content = Store.read(this, meta.id);
            if (content == null || content.trim().isEmpty()) {
                fail(Prefs.t(this, "noConfig"));
                return;
            }
            // 无 TUN 入站由 buildRuntimeConfig 自动补，不拒绝。
            // 先起物理网络监测，节点域名预解析经物理网络（非
            // TUN/FakeIP/代理）在 TUN 建立前完成。
            startDefaultNetworkMonitor();
            Box.step("build-runtime-config");
            Prepared prepared = prepareRuntime(content, meta.id, 7000);
            if (prepared.degraded && Prefs.ruleSetAutoUpdate(this)) {
                // 未连接先直连快试一轮（限时），下好就规则齐全
                // 启动；失败不阻塞，降级起来后经 TUN 再下。
                // 自动更新关：只用内置/缓存，不后台下载。
                Box.appendLog("rule-set direct attempt: "
                        + prepared.missing.size() + " missing");
                RuleSets.downloadAllAuto(this, RuleSets.dir(this),
                        prepared.missing, 5000, 8000);
                prepared = prepareRuntime(content, meta.id, 1000);
            }
            if (abortIfDesiredOff()) return;
            Box.step("check-config");
            Libbox.checkConfig(prepared.runtime);
            Box.step("check-config-ok");
            Box.step("new-command-server");
            server = Libbox.newCommandServer(this, this);
            Box.step("command-server-start");
            server.start();
            Box.step("command-server-started");
            OverrideOptions override = new OverrideOptions();
            override.setAutoRedirect(false);
            Box.step("libbox-start-service");
            Box.step("start-or-reload-service");
            server.startOrReloadService(prepared.runtime, override);
            lastGoodRuntime = prepared.runtime;
            lastGoodConfigId = meta.id;
            appliedNodeDnsResolved = prepared.nodeDnsStats.resolved;
            appliedNodeDnsConfigId = meta.id;
            appliedNodeDnsNetworkKey = prepared.nodeDnsNetworkKey;
            Box.step("start-or-reload-ok");
            Box.step("service-started");
            if (prepared.degraded) {
                setDegradedError(prepared);
            } else {
                degradedConfigId = null;
                Box.lastError = null;
                Box.lastErrorDetail = null;
                Box.lastErrorKind = "";
            }
            if (abortIfDesiredOff()) return;
            Box.setState(Box.STARTED, null);
            Box.connectClient(this);
            updateNotification(true);
            if (prepared.degraded) {
                scheduleRuleSetDownload(meta.id);
            } else {
                scheduleRuleSetUpdate(meta.id);
            }
        } catch (Throwable e) {
            Log.e("proxy", "start failed", e);
            fail(friendlyError(e));
        }
    }

    /** 分配空闲回环端口（mihomo 控制口）：新旧包共存
     *  时固定口被旧版占住，新版必撞。失败回 19090。 */
    private static int freeLoopbackPort() {
        try (java.net.ServerSocket ss =
                     new java.net.ServerSocket(0, 1,
                             java.net.InetAddress
                                     .getByName("127.0.0.1"))) {
            return ss.getLocalPort();
        } catch (Throwable e) {
            return 19090;
        }
    }

    /** mihomo 启动：建 TUN（protect 钩子防回环，CMFA
     *  DefaultSocketHook 同路；自身包名排除双保险）
     *  -> YAML 直喂 -> 桥启动。
     *  失败返回 false 由 startBox 回退 sing-box。 */
    private boolean startMihomo() {
        try {
            Box.step("mihomo-start");
            Store.ConfigMeta meta = Store.selected(this);
            if (meta == null) {
                fail(Prefs.t(this, "noConfig"));
                return true;
            }
            String content = Store.read(this, meta.id);
            if (content == null || content.trim().isEmpty()) {
                fail(Prefs.t(this, "noConfig"));
                return true;
            }
            startDefaultNetworkMonitor();
            if (prepare(this) != null) {
                throw new Exception("android: missing vpn permission");
            }
            MihomoNative.host = fd -> protect(fd);
            MihomoNative.protectOk.set(0);
            MihomoNative.protectFail.set(0);
            // v0.74 直调 TUN 口径（ClashH 已验证配置）：
            // MTU 1400、172.19.0.1/30、DNS 下一址
            // 172.19.0.2，与 FakeIP 池不重叠。只影响
            // mihomo 路，Prefs 的 mtu/stack 仍归
            // sing-box/Concord，不动用户设置。
            Builder builder = new Builder()
                    .setSession(Prefs.t(this, "appName"))
                    .setMtu(1400);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false);
            }
            builder.addAddress("172.19.0.1", 30);
            builder.addRoute("0.0.0.0", 0);
            if (Prefs.tunIpv6(this)) {
                builder.addAddress("fdfe:dcba:9876::1", 126);
                builder.addRoute("::", 0);
            }
            builder.addDnsServer("172.19.0.2");
            int scope = Prefs.proxyScopeMode(this);
            if (scope == 1) {
                for (String pkg : Prefs.bypassApps(this)) {
                    if (pkg.equals(getPackageName())) continue;
                    try { builder.addAllowedApplication(pkg); }
                    catch (PackageManager.NameNotFoundException
                            ignored) { }
                }
            } else {
                // 自身流量不进 TUN：内核出站防回环；更新走
                // 直连+镜像兜底（已有通道）。
                try {
                    builder.addDisallowedApplication(
                            getPackageName());
                } catch (PackageManager.NameNotFoundException
                        ignored) { }
                if (scope == 2) {
                    for (String pkg : Prefs.bypassApps(this)) {
                        if (pkg.equals(getPackageName())) continue;
                        try {
                            builder.addDisallowedApplication(pkg);
                        } catch (PackageManager
                                .NameNotFoundException ignored) { }
                    }
                }
            }
            ParcelFileDescriptor pfd = builder.establish();
            if (pfd == null) {
                throw new Exception(
                        "android: vpn not prepared or revoked");
            }
            int fd = pfd.detachFd();
            CoreLog.log(this, "mihomo", "tun-establish", "ok",
                    -1, "fd=" + fd + " addr=172.19.0.1/30"
                            + " route=0.0.0.0/0 dns=172.19.0.2"
                            + " mtu=1400 stack=gVisor direct=true"
                            + " ein=false"
                            + " scope=" + scope
                            + " selfExcluded=" + (scope != 1)
                            + " protectHook=true"
                            + " ipv6=" + Prefs.tunIpv6(this));
            Box.step("mihomo-yaml-build");
            String secret = MihomoEngine.newSecret();
            int controllerPort = freeLoopbackPort();
            MihomoYaml.Result built = ConfigCompiler.compileYaml(
                    this, "mihomo", content, meta.id, fd, secret,
                    controllerPort).yaml;
            CoreLog.log(this, "mihomo", "convert",
                    built.skippedNodes > 0 ? "warn" : "ok", -1,
                    "nodes=" + built.okNodes
                            + " udpNodes=" + built.udpNodes
                            + " types=" + built.nodeTypes
                            + " skipped=" + built.skippedNodes
                            + " skippedTypes="
                            + built.skippedTypes
                            + " groups="
                            + built.selections.size()
                            + " mode=" + Prefs.mode(this)
                            + " port=" + controllerPort);
            if (built.skippedNodes > 0) {
                Box.appendLog("mihomo skipped unsupported nodes: "
                        + built.skippedNodes);
            }
            String err = MihomoEngine.start(
                    this, built.yaml, built.entryGroup, secret,
                    built.selections, fd, controllerPort);
            if (err != null) {
                try {
                    android.os.ParcelFileDescriptor
                            .adoptFd(fd).close();
                } catch (Throwable ignored) { }
                Box.lastError = "mihomo 启动失败，已回退 sing-box";
                Box.lastErrorDetail = err;
                Box.appendLog("mihomo start error: " + err);
                return false;
            }
            mihomoActive = true;
            Box.step("mihomo-started");
            if (abortIfDesiredOff()) return true;
            Box.setState(Box.STARTED, null);
            updateNotification(true);
            return true;
        } catch (Throwable e) {
            Log.e("proxy", "mihomo start failed", e);
            Box.lastError = "mihomo 启动失败，已回退 sing-box";
            Box.lastErrorDetail = friendlyError(e);
            Box.appendLog("mihomo start exception: " + e);
            try { MihomoEngine.stop(); } catch (Throwable ignored) { }
            mihomoActive = false;
            return false;
        }
    }

    /** Concord 启动：建 TUN（protect 回调防回环，自身流量
     *  进 TUN 由内核 protect 出站）-> YAML 直喂 -> RPC。
     *  失败返回 false 由 startBox 回退 sing-box。 */
    private boolean startConcord() {
        try {
            Box.step("concord-start");
            Store.ConfigMeta meta = Store.selected(this);
            if (meta == null) {
                fail(Prefs.t(this, "noConfig"));
                return true;
            }
            String content = Store.read(this, meta.id);
            if (content == null || content.trim().isEmpty()) {
                fail(Prefs.t(this, "noConfig"));
                return true;
            }
            startDefaultNetworkMonitor();
            if (prepare(this) != null) {
                throw new Exception("android: missing vpn permission");
            }
            ConcordNative.host = new ConcordNative.Host() {
                @Override public boolean protectFd(int fd) {
                    return protect(fd);
                }
                @Override public int resolveUid(int protocol,
                        String source, String target) {
                    try {
                        if (connectivity == null) return -1;
                        int uid = connectivity
                                .getConnectionOwnerUid(protocol,
                                        parseAddr(source),
                                        parseAddr(target));
                        return uid == android.os.Process.INVALID_UID
                                ? -1 : uid;
                    } catch (Throwable e) {
                        return -1;
                    }
                }
                @Override public String resolvePackage(int uid) {
                    try {
                        String[] pkgs = getPackageManager()
                                .getPackagesForUid(uid);
                        return pkgs != null && pkgs.length > 0
                                ? pkgs[0] : "";
                    } catch (Throwable e) {
                        return "";
                    }
                }
            };
            Builder builder = new Builder()
                    .setSession(Prefs.t(this, "appName"))
                    .setMtu(Prefs.tunMtu(this));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false);
            }
            builder.addAddress("172.19.0.1", 30);
            builder.addRoute("0.0.0.0", 0);
            if (Prefs.tunIpv6(this)) {
                builder.addAddress("fdfe:dcba:9876::1", 126);
                builder.addRoute("::", 0);
            }
            // Concord 上游 vpn_options 测试口径：地址
            // 172.19.0.1/30 的 DNS 劫持址是下一址
            // 172.19.0.2；旧版给 198.18.0.2 与接口
            // 网段错位，DNS 劫持对不上。
            builder.addDnsServer("172.19.0.2");
            int scope = Prefs.proxyScopeMode(this);
            if (scope == 1) {
                for (String pkg : Prefs.bypassApps(this)) {
                    if (pkg.equals(getPackageName())) continue;
                    try { builder.addAllowedApplication(pkg); }
                    catch (PackageManager.NameNotFoundException
                            ignored) { }
                }
            } else {
                // 与 mihomo 同口径自排除防回环：不单靠
                // protect 回调（朋友机型 protect 失效时
                // 出站回 TUN 黑洞）。protect 仍保留。
                try {
                    builder.addDisallowedApplication(
                            getPackageName());
                } catch (PackageManager.NameNotFoundException
                        ignored) { }
                if (scope == 2) {
                    for (String pkg : Prefs.bypassApps(this)) {
                        if (pkg.equals(getPackageName())) continue;
                        try {
                            builder.addDisallowedApplication(pkg);
                        } catch (PackageManager
                                .NameNotFoundException ignored) { }
                    }
                }
            }
            ParcelFileDescriptor pfd = builder.establish();
            if (pfd == null) {
                throw new Exception(
                        "android: vpn not prepared or revoked");
            }
            int fd = pfd.detachFd();
            CoreLog.log(this, "concord", "tun-establish", "ok",
                    -1, "fd=" + fd + " addr=172.19.0.1/30"
                            + " route=0.0.0.0/0 dns=172.19.0.2"
                            + " mtu=" + Prefs.tunMtu(this)
                            + " scope=" + scope
                            + " selfExcluded=" + (scope != 1)
                            + " protectHook=true"
                            + " ipv6=" + Prefs.tunIpv6(this));
            Box.step("concord-yaml-build");
            MihomoYaml.Result built = ConfigCompiler.compileYaml(
                    this, "concord", content, meta.id, 0, "", 0).yaml;
            CoreLog.log(this, "concord", "convert",
                    built.skippedNodes > 0 ? "warn" : "ok", -1,
                    "nodes=" + built.okNodes
                            + " udpNodes=" + built.udpNodes
                            + " types=" + built.nodeTypes
                            + " skipped=" + built.skippedNodes
                            + " skippedTypes="
                            + built.skippedTypes
                            + " groups="
                            + built.selections.size()
                            + " mode=" + Prefs.mode(this));
            if (built.skippedNodes > 0) {
                Box.appendLog("concord skipped unsupported nodes: "
                        + built.skippedNodes);
            }
            String err = ConcordEngine.start(this, built.yaml,
                    built.entryGroup, fd, Prefs.tunMtu(this),
                    Prefs.tunIpv6(this), meta.id,
                    built.selections);
            if (err != null) {
                Box.lastError = "Concord 启动失败，已回退 sing-box";
                Box.lastErrorDetail = err;
                Box.appendLog("concord start error: " + err);
                return false;
            }
            concordActive = true;
            Box.step("concord-started");
            if (abortIfDesiredOff()) return true;
            Box.setState(Box.STARTED, null);
            updateNotification(true);
            return true;
        } catch (Throwable e) {
            Log.e("proxy", "concord start failed", e);
            Box.lastError = "Concord 启动失败，已回退 sing-box";
            Box.lastErrorDetail = friendlyError(e);
            Box.appendLog("concord start exception: " + e);
            try { ConcordEngine.stop(); } catch (Throwable ignored) { }
            concordActive = false;
            return false;
        }
    }

    private static InetSocketAddress parseAddr(String hostPort) {
        int at = hostPort.lastIndexOf(':');
        String host = hostPort.substring(0, at);
        int port = Integer.parseInt(hostPort.substring(at + 1));
        if (host.startsWith("[")) {
            host = host.substring(1, host.length() - 1);
        }
        return new InetSocketAddress(host, port);
    }

    /** 受控重连：停内核+TUN 后按已保存设置（代理范围/TUN
     *  参数/配置/节点/模式）直接重连，本次流量总量用偏移保住，
     *  不清零。失败由 startBox 的 fail 如实报错停下。 */
    private synchronized void reconnectBox() {
        if (Box.state != Box.STARTED && Box.state != Box.STARTING) return;
        Box.appendLog("reconnecting to apply scope/tun settings");
        final long prevUp = Box.uplinkTotal;
        final long prevDown = Box.downlinkTotal;
        Box.setState(Box.STARTING, null);
        updateNotification(true);
        try { stopBoxInternal(); } catch (Throwable ignored) { }
        Box.disconnectClient();
        // 内核总量从 0 数起：偏移保住本次流量连续
        Box.uplinkTotalOffset = prevUp;
        Box.downlinkTotalOffset = prevDown;
        Box.uplinkTotal = prevUp;
        Box.downlinkTotal = prevDown;
        startBox();
    }

    private synchronized void reloadBox() {
        if (mihomoActive || concordActive) {
            // mihomo 配置变更走受控重连（TUN fd 已交内核，
            // 热重载需重建 TUN 才完整生效）。
            reconnectBox();
            return;
        }
        Store.ConfigMeta meta = Store.selected(this);
        if (meta == null) {
            // 配置删光了：停掉内核，不许继续跑已删除的配置
            Box.desiredOn = 0;
            Prefs.setDesiredOn(this, 0);
            stopBox();
            return;
        }
        if (server == null) return;
        // 回滚锚点：上一份成功运行配置 + 失败前流量总量
        final String prevRuntime = lastGoodRuntime;
        final String prevConfigId = lastGoodConfigId;
        final long prevUpTotal = Box.uplinkTotal;
        final long prevDownTotal = Box.downlinkTotal;
        boolean attempted = false;
        try {
            String content = Store.read(this, meta.id);
            if (content == null) return;
            Prepared prepared = prepareRuntime(content, meta.id, 3000);
            Libbox.checkConfig(prepared.runtime);
            OverrideOptions override = new OverrideOptions();
            override.setAutoRedirect(false);
            attempted = true;
            server.startOrReloadService(prepared.runtime, override);
            lastGoodRuntime = prepared.runtime;
            lastGoodConfigId = meta.id;
            appliedNodeDnsResolved = prepared.nodeDnsStats.resolved;
            appliedNodeDnsConfigId = meta.id;
            appliedNodeDnsNetworkKey = prepared.nodeDnsNetworkKey;
            if (prepared.degraded) {
                setDegradedError(prepared);
            } else {
                degradedConfigId = null;
                Box.lastError = null;
                Box.lastErrorDetail = null;
                Box.lastErrorKind = "";
            }
            Box.appendLog("service reloaded"
                    + (prepared.degraded ? " (degraded)" : ""));
            Box.notifyChanged();
            if (prepared.degraded) {
                scheduleRuleSetDownload(meta.id);
            } else {
                scheduleRuleSetUpdate(meta.id);
            }
        } catch (Throwable e) {
            Box.appendLog("reload failed: " + e.getMessage());
            rollbackAfterFailedReload(meta, prevRuntime, prevConfigId,
                    prevUpTotal, prevDownTotal, attempted, e);
        }
    }

    /** 运行副本准备：全量构建 -> 规则集本地化（有缓存改
     *  local）；没缓存的剥掉降级（已缓存的照常分流），
     *  后台壳子下载补齐。libbox 不再下载任何规则集。 */
    private static final class Prepared {
        String runtime;
        boolean degraded;
        java.util.List<RuleSets.RemoteSet> missing;
        int totalRemote;
        String finalTag;
        NodeDns.Stats nodeDnsStats = new NodeDns.Stats(0, 0, 0, false);
        String nodeDnsNetworkKey = "";
    }

    /** 仅供规则集收集/域名收集的编译文本；失败回退原文，
     *  不喂内核、不冒充运行配置。 */
    private String compileTextForListing(String content,
                                         String configId) {
        try {
            return ConfigCompiler.compileSingBox(
                    this, content, configId).text;
        } catch (Exception e) {
            Box.appendLog("compile listing fallback: "
                    + e.getClass().getSimpleName());
            return content;
        }
    }

    private Prepared prepareRuntime(String content, String configId) {
        return prepareRuntime(content, configId, 0);
    }

    private Prepared prepareRuntime(String content, String configId,
                                    long nodeDnsWaitMs) {
        // 配置编译器统一入口：生成/校验/快照/回滚（双渠道严格）。
        // 无可用快照时抛错，启动/重载如实失败，
        // 不拿坏配置裸奔。
        String full;
        try {
            full = ConfigCompiler.compileSingBox(
                    this, content, configId).text;
        } catch (Exception e) {
            Box.lastError = "配置编译失败";
            Box.lastErrorDetail = "配置或覆写有误，已保留上一份可用配置";
            throw new IllegalStateException("compile-failed", e);
        }
        // 节点域名预解析：物理网络、并发有界、只取 IPv4；
        // 失败/超时不阻断启动，未解析的回退 local+ipv4_only，
        // 后台补齐后只热重载一次。日志只记计数。
        Network physical = physicalNetwork();
        String networkKey = networkKey(physical);
        java.util.List<String> domains =
                Store.collectNodeDomainsJson(full);
        NodeDns.Result nodeDns = NodeDns.prepare(domains, networkKey,
                physical == null ? null : nodeDnsResolver(physical),
                nodeDnsWaitMs);
        if (nodeDns.stats.total > 0) {
            Box.appendLog(nodeDns.stats.line());
        }
        if (nodeDns.stats.pending) {
            final int gen = nodeDnsGen;
            final int snapshotResolved = nodeDns.stats.resolved;
            nodeDns.completion.thenAccept(stats -> {
                Box.appendLog(stats.line() + " "
                        + NodeDns.failureCountsLine());
                if (stats.resolved > snapshotResolved) {
                    maybeReloadForNodeDns(gen, configId, networkKey,
                            stats.resolved);
                }
            });
        }
        // 逐个停用：关掉的集剥定义+引用规则，不下载、不降级
        // 报错；单集停用/装不上只停该集，不拖垮其余。
        String[] stripped = new String[1];
        int disabled = RuleSets.stripDisabled(full,
                Prefs.disabledRuleSets(this, configId), stripped);
        if (disabled > 0) {
            full = stripped[0];
            Box.appendLog("rule-sets disabled by user: " + disabled);
        }
        // 内置核心集兜底：无缓存先解内置，绕过大陆/广告开箱生效
        RuleSets.ensureBundled(this, RuleSets.collect(full));
        Prepared p = new Prepared();
        p.missing = new ArrayList<>();
        int[] total = new int[1];
        String localized = RuleSets.localize(
                RuleSets.dir(this), full, p.missing, total);
        p.totalRemote = total[0];
        p.finalTag = Store.finalOutbound(localized);
        p.degraded = !p.missing.isEmpty();
        String runtime = p.degraded
                ? Store.stripRemoteRuleSetsJson(localized)
                : localized;
        p.runtime = Store.applyNodeDnsJson(runtime, nodeDns.hosts);
        p.nodeDnsStats = nodeDns.stats;
        p.nodeDnsNetworkKey = networkKey;
        return p;
    }

    private NodeDns.Resolver nodeDnsResolver(Network physical) {
        return domain -> {
            InetAddress[] addresses = physical.getAllByName(domain);
            java.util.List<String> out = new ArrayList<>();
            for (InetAddress a : addresses) {
                if (a instanceof Inet4Address) {
                    out.add(stripZone(a.getHostAddress()));
                }
            }
            return out;
        };
    }

    private Network physicalNetwork() {
        Network current = defaultNetwork;
        if (current != null && !isVpn(current)) return current;
        Network picked = pickDefaultNetwork();
        if (picked != null) defaultNetwork = picked;
        return picked;
    }

    private String networkKey(Network network) {
        if (network == null) return "none";
        try {
            return String.valueOf(network.getNetworkHandle());
        } catch (Throwable e) {
            return String.valueOf(network);
        }
    }

    /** 后台预解析补齐后热重载一次：同配置/同网络/同 resolved
     *  只触发一次，启动中则等起来再判，不循环重载。 */
    private void maybeReloadForNodeDns(int gen, String configId,
                                       String networkKey,
                                       int resolved) {
        String reloadKey = configId + "|" + networkKey + "|" + resolved;
        if (reloadKey.equals(lastNodeDnsReloadKey)) return;
        lastNodeDnsReloadKey = reloadKey;
        new Thread(() -> {
            for (int i = 0; i < 40; i++) {
                if (gen != nodeDnsGen) return;
                if (Box.state == Box.STARTED) break;
                if (Box.state != Box.STARTING) return;
                try { Thread.sleep(500); }
                catch (InterruptedException e) { return; }
            }
            if (gen != nodeDnsGen || Box.state != Box.STARTED) return;
            Store.ConfigMeta cur = Store.selected(this);
            if (cur == null || !configId.equals(cur.id)) return;
            if (!networkKey.equals(networkKey(physicalNetwork()))) {
                return;
            }
            if (configId.equals(appliedNodeDnsConfigId)
                    && networkKey.equals(appliedNodeDnsNetworkKey)
                    && resolved <= appliedNodeDnsResolved) return;
            Box.appendLog("node-dns complete, reloading");
            reloadBox();
        }, "node-dns-reload").start();
    }

    /** 物理网络/DNS 变化后后台刷新节点域名；成功才热重载，
     *  全失败保留旧运行副本（旧 hosts 可能仍可用）。 */
    private void scheduleNodeDnsRefresh() {
        if (Box.state != Box.STARTED) return;
        if (!nodeDnsRefreshRunning.compareAndSet(false, true)) return;
        final int gen = nodeDnsGen;
        new Thread(() -> {
            try {
                Store.ConfigMeta cur = Store.selected(this);
                if (cur == null) return;
                String content = Store.read(this, cur.id);
                if (content == null) return;
                String full = compileTextForListing(content, cur.id);
                Network physical = physicalNetwork();
                String key = networkKey(physical);
                NodeDns.Result result = NodeDns.prepare(
                        Store.collectNodeDomainsJson(full), key,
                        physical == null ? null
                                : nodeDnsResolver(physical),
                        7000);
                Box.appendLog(result.stats.line() + " "
                        + NodeDns.failureCountsLine());
                if (gen != nodeDnsGen || Box.state != Box.STARTED) {
                    return;
                }
                Store.ConfigMeta now = Store.selected(this);
                if (now == null || !cur.id.equals(now.id)) return;
                if (result.stats.resolved == 0
                        && result.stats.total > 0) {
                    Box.appendLog("node-dns refresh failed, "
                            + "keeping running config");
                    return;
                }
                if (cur.id.equals(appliedNodeDnsConfigId)
                        && key.equals(appliedNodeDnsNetworkKey)
                        && result.stats.resolved
                                == appliedNodeDnsResolved
                        && !result.stats.pending) return;
                reloadBox();
            } finally {
                nodeDnsRefreshRunning.set(false);
            }
        }, "node-dns-refresh").start();
    }

    /** 降级文案说人话、写准流量去向，只出现一次。 */
    private void setDegradedError(Prepared p) {
        // 只说后台自动处理、不用操作，不引用户去管理页；
        // 托管模式内置集齐全不会走到这里，只有原样模式
        // 订阅自带集还没下好时出现，后台自动补齐。
        Box.lastErrorKind = "ruleset";
        if (p.missing.size() < p.totalRemote) {
            Box.lastError = "部分流量暂时走代理，后台自动处理，不用操作";
        } else if ("direct".equals(p.finalTag)) {
            Box.lastError = "暂时全部直连，后台自动处理，不用操作";
        } else {
            Box.lastError = "暂时全部走代理，后台自动处理，不用操作";
        }
        Box.lastErrorDetail = "后台自动补齐，好了自动恢复，不用操作。";
        Box.appendLog("degraded: " + p.missing.size() + "/"
                + p.totalRemote + " rule-sets missing");
    }

    /**
     * 降级补齐：壳子经 TUN（流量走 final 代理）并发下载缺失
     * 规则集，退避重试；齐了热重载恢复分流、红字消失。
     * 切配置/断开代次失效，旧任务不乱动。
     */
    private void scheduleRuleSetDownload(String configId) {
        degradedConfigId = configId;
        if (!Prefs.ruleSetAutoUpdate(this)) {
            Box.appendLog("rule-set background download skipped: "
                    + "auto-update off");
            return;
        }
        final int gen = ++ruleSetGen;
        new Thread(() -> {
            long[] delays = {10, 30, 60, 180, 300, 600};
            int attempt = 0;
            while (gen == ruleSetGen && Box.state == Box.STARTED
                    && configId.equals(degradedConfigId)) {
                if (!Prefs.ruleSetAutoUpdate(this)) return;
                Store.ConfigMeta cur = Store.selected(this);
                if (cur == null || !configId.equals(cur.id)) return;
                String content = Store.read(this, cur.id);
                if (content == null) return;
                Prepared p = prepareRuntime(content, configId);
                if (!p.degraded) {
                    Box.appendLog("rule-sets complete, reloading");
                    reloadBox();
                    return;
                }
                java.util.List<RuleSets.RemoteSet> want =
                        new ArrayList<>(p.missing);
                for (RuleSets.RemoteSet rs : RuleSets.collect(
                        compileTextForListing(content, configId))) {
                    if (RuleSets.isDisabled(this, configId, rs)) {
                        continue;
                    }
                    boolean dup = false;
                    for (RuleSets.RemoteSet m : want) {
                        if (m.url.equals(rs.url)) dup = true;
                    }
                    if (!dup && !RuleSets.awaAutoPaused(this, rs)
                            && RuleSets.stale(
                                    RuleSets.dir(this), rs)) {
                        want.add(rs);
                    }
                }
                RuleSets.downloadAllAuto(this, RuleSets.dir(this),
                        want, 10000, 30000);
                if (gen != ruleSetGen || Box.state != Box.STARTED) {
                    return;
                }
                Prepared after = prepareRuntime(content, configId);
                if (!after.degraded) {
                    Box.appendLog("rule-sets downloaded, reloading");
                    reloadBox();
                    return;
                }
                long delay = delays[Math.min(attempt,
                        delays.length - 1)];
                attempt++;
                Box.appendLog("rule-set download retry in "
                        + delay + "s, still missing "
                        + after.missing.size());
                try { Thread.sleep(delay * 1000); }
                catch (InterruptedException e) { return; }
            }
        }, "rule-set-download").start();
    }

    /**
     * 规则集定期更新：按各集 update_interval（默认每日）检查，
     * 过期后台下载，内容变了热重载；失败保留旧缓存，半小时
     * 后再试。只在连接中跑（经 TUN 下载）。
     */
    private void scheduleRuleSetUpdate(String configId) {
        if (!Prefs.ruleSetAutoUpdate(this)) {
            Box.appendLog("rule-set auto-update skipped: off");
            return;
        }
        final int gen = ++ruleSetUpdateGen;
        new Thread(() -> {
            while (gen == ruleSetUpdateGen
                    && Box.state == Box.STARTED) {
                if (!Prefs.ruleSetAutoUpdate(this)) return;
                Store.ConfigMeta cur = Store.selected(this);
                if (cur == null || !configId.equals(cur.id)) return;
                String content = Store.read(this, cur.id);
                if (content == null) return;
                // Clash providers 按 interval 刷新（v0.51）：
                // 规则集重拉重转，变了热重载；节点源过期触发
                // 整份订阅更新（节点随订阅链刷新，失败保留旧）
                try {
                    if (ClashProviders.proxyProviderStale(
                            this, content) && cur.isSub) {
                        String err = SubUpdateReceiver.updateOne(
                                this, configId);
                        if (err == null) return;
                        Box.appendLog("clash proxy-provider "
                                + "refresh via sub update failed: "
                                + err);
                    } else if (ClashProviders.refreshRuleProviders(
                            this, content)) {
                        reloadBox();
                        return;
                    }
                } catch (Throwable e) {
                    Box.appendLog("clash provider refresh failed: "
                            + e.getClass().getSimpleName());
                }
                String full = compileTextForListing(content, cur.id);
                java.util.List<RuleSets.RemoteSet> stale =
                        new ArrayList<>();
                for (RuleSets.RemoteSet s : RuleSets.collect(full)) {
                    if (RuleSets.isDisabled(this, configId, s)) {
                        continue;
                    }
                    if (RuleSets.awaAutoPaused(this, s)) continue;
                    if (RuleSets.stale(RuleSets.dir(this), s)) {
                        stale.add(s);
                    }
                }
                if (stale.isEmpty()) {
                    // 有 Clash providers 时保持分钟级巡检等
                    // interval 到期；没有则同旧行为退出
                    if (!ClashProviders.hasProviders(content)) {
                        return;
                    }
                    try { Thread.sleep(60L * 1000); }
                    catch (InterruptedException e) { return; }
                    continue;
                }
                int changed = RuleSets.downloadAllAuto(this,
                        RuleSets.dir(this), stale, 10000, 30000);
                if (gen != ruleSetUpdateGen
                        || Box.state != Box.STARTED) return;
                if (changed > 0) {
                    Box.appendLog("rule-sets updated, reloading");
                    reloadBox();
                    return;
                }
                // 没下成（旧缓存还在跑）：半小时后再试
                try { Thread.sleep(30L * 60 * 1000); }
                catch (InterruptedException e) { return; }
            }
        }, "rule-set-update").start();
    }

    /**
     * 重载/切配置失败回滚：坏配置不能杀掉正在跑的连接。
     * 还没真正 startOrReload（构建/check 阶段失败）旧服务原样
     * 在跑，只恢复当前配置标记；已经尝试过（旧服务可能已被
     * 内核拆掉）就用上一份成功 runtime 重起，流量总量偏移
     * 保住不清零。回滚也失败才停并明确报错。
     */
    private void rollbackAfterFailedReload(Store.ConfigMeta failedMeta,
            String prevRuntime, String prevConfigId,
            long prevUpTotal, long prevDownTotal,
            boolean attempted, Throwable cause) {
        String reason = friendlyError(cause);
        // 当前配置标记恢复到实际运行的那份，不出现标记新配置、
        // 实际已死/实际跑旧配置的错位。旧配置已被删则不恢复标记。
        if (prevConfigId != null && !prevConfigId.equals(failedMeta.id)
                && Store.get(this, prevConfigId) != null) {
            Prefs.setSelectedConfig(this, prevConfigId);
        }
        if (!attempted || prevRuntime == null || server == null) {
            Box.lastError = "重载失败，连接保持";
            Box.lastErrorDetail = reason;
            Box.appendLog("reload failed before apply, "
                    + "running service untouched");
            Box.notifyChanged();
            updateNotification(true);
            return;
        }
        try {
            OverrideOptions override = new OverrideOptions();
            override.setAutoRedirect(false);
            server.startOrReloadService(prevRuntime, override);
            lastGoodRuntime = prevRuntime;
            lastGoodConfigId = prevConfigId;
            // 内核总量从 0 数起：偏移保住本次流量，速率随状态恢复
            Box.uplinkTotalOffset = prevUpTotal;
            Box.downlinkTotalOffset = prevDownTotal;
            Box.uplinkTotal = prevUpTotal;
            Box.downlinkTotal = prevDownTotal;
            if (Box.state != Box.STARTED) Box.setState(Box.STARTED, null);
            Box.lastError = "重载失败，已回滚到上一份配置，连接保持";
            Box.lastErrorDetail = reason;
            Box.appendLog("reload rolled back to previous config");
            Box.connectClient(this);
            updateNotification(true);
            Box.notifyChanged();
        } catch (Throwable rollbackError) {
            Box.appendLog("rollback failed: "
                    + rollbackError.getMessage());
            fail("重载失败且回滚失败，连接已停止（" + reason
                    + "；回滚：" + friendlyError(rollbackError) + "）");
        }
    }

    /** 启动错误中文化：常见原因给中文，细节保留在括号里方便定位。 */
    private static String friendlyError(Throwable e) {
        String m = String.valueOf(e.getMessage());
        String low = m.toLowerCase();
        if (low.contains("address already in use")
                || low.contains("bind:")) {
            return "端口被占用，请关闭占用该端口的软件后重试（" + m + "）";
        }
        if (low.contains("permission denied")) {
            return "权限不足（" + m + "）";
        }
        if (low.contains("decode") || low.contains("unmarshal")
                || low.contains("invalid") || low.contains("missing")) {
            return "配置有误（" + m + "）";
        }
        if (low.contains("no such host") || low.contains("i/o timeout")
                || low.contains("connection refused")) {
            return "网络连接失败（" + m + "）";
        }
        return m;
    }

    private void fail(String message) {
        Box.desiredOn = 0;
        Prefs.setDesiredOn(this, 0);
        Box.appendLog("start failed: " + message);
        // 启动失败也进崩溃日志并提示未读，界面报错不退桌面。
        App.appendCrash(this, "start-failed", "vpn", String.valueOf(message));
        try { stopBoxInternal(); } catch (Throwable ignored) { }
        Box.setState(Box.STOPPED, message);
        try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Throwable ignored) { }
        try { stopSelf(); } catch (Throwable ignored) { }
    }

    private void stopBox() {
        if (Box.state == Box.STOPPED || Box.state == Box.STOPPING) return;
        Box.setState(Box.STOPPING, null);
        new Thread(() -> {
            stopBoxInternal();
            Box.disconnectClient();
            if (Box.state == Box.STOPPING) {
                if (Box.desiredOn == 1) {
                    // 停止中用户又点开：停完自动重启，
                    // 最终状态以最后一次操作为准。
                    Box.appendLog("restart after stop: desired on");
                    Box.setState(Box.STARTING, null);
                    updateNotification(true);
                    startKernelThread();
                } else {
                    Box.setState(Box.STOPPED, null);
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                }
            }
        }, "box-stop").start();
    }

    private synchronized void stopBoxInternal() {
        nodeDnsGen++;
        ruleSetGen++;
        ruleSetUpdateGen++;
        degradedConfigId = null;
        stopDefaultNetworkMonitor();
        if (mihomoActive) {
            try { MihomoEngine.stop(); } catch (Throwable ignored) { }
            mihomoActive = false;
        }
        if (concordActive) {
            try { ConcordEngine.stop(); } catch (Throwable ignored) { }
            concordActive = false;
        }
        // 先关内核服务，再关 TUN fd（顺序反了内核还在用 fd）
        if (server != null) {
            try { server.closeService(); } catch (Throwable ignored) { }
            try { server.close(); } catch (Throwable ignored) { }
            server = null;
        }
        if (tunFd != null) {
            try { tunFd.close(); } catch (Exception ignored) { }
            tunFd = null;
        }
    }

    // ---- 前台通知 ----

    private void createChannel() {
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            // IMPORTANCE_DEFAULT 排位靠前不折叠，但无声无震：
            // 渠道声音置空、关震动，常驻通知不扰人。
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    Prefs.t(this, "appName"),
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
            nm.deleteNotificationChannel("proxy");
        }
    }

    private Notification buildNotification() {
        String title = Prefs.t(this, "appName");
        String text;
        if (Box.state == Box.STARTED) {
            // 正文只留一行速度，不带配置名（长名会折行）
            text = "↓ " + Box.formatRate(Box.downlink)
                    + "  ↑ " + Box.formatRate(Box.uplink);
        } else {
            text = Prefs.t(this, "connecting");
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, VpnSvc.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(Prefs.accent(this))
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(false);
        if (Build.VERSION.SDK_INT >= 31) {
            // 前台服务通知立即显示，不被系统延迟折叠
            b.setForegroundServiceBehavior(
                    Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b
                .addAction(new Notification.Action.Builder(null,
                        Prefs.t(this, "disconnect"), stopPi).build())
                .build();
    }

    private void updateNotification(boolean force) {
        if (Box.state != Box.STARTED && Box.state != Box.STARTING) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastNotifAt < 1000) return;
        lastNotifAt = now;
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) { }
    }

    // ---- 默认网络监测 ----

    private void startDefaultNetworkMonitor() {
        if (connectivity == null) return;
        defaultNetwork = pickDefaultNetwork();
        lastDnsServersKey = dnsServersKey(defaultNetwork);
        if (networkCallback != null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                if (isVpn(network)) return;
                Network picked = pickDefaultNetwork();
                if (picked == null) return;
                boolean changed = !networkKey(picked)
                        .equals(networkKey(defaultNetwork));
                defaultNetwork = picked;
                lastDnsServersKey = dnsServersKey(picked);
                pushDefaultInterface();
                if (changed) {
                    CoreLog.log(VpnSvc.this,
                            Kernels.baseEngineId(VpnSvc.this),
                            "network-change", "available", -1,
                            "默认网络已切换，接口与 DNS 已刷新");
                    scheduleNodeDnsRefresh();
                }
            }
            @Override public void onLost(Network network) {
                if (network.equals(defaultNetwork)) {
                    defaultNetwork = pickDefaultNetwork();
                    lastDnsServersKey = dnsServersKey(defaultNetwork);
                    pushDefaultInterface();
                    CoreLog.log(VpnSvc.this,
                            Kernels.baseEngineId(VpnSvc.this),
                            "network-change", "lost", -1,
                            "默认网络断开，已切到可用网络");
                    scheduleNodeDnsRefresh();
                }
            }
            @Override public void onLinkPropertiesChanged(
                    Network network, LinkProperties lp) {
                if (!network.equals(defaultNetwork)) return;
                String key = dnsServersKey(network);
                boolean dnsChanged = !key.equals(lastDnsServersKey);
                lastDnsServersKey = key;
                pushDefaultInterface();
                if (dnsChanged) scheduleNodeDnsRefresh();
            }
        };
        try {
            connectivity.registerNetworkCallback(
                    new NetworkRequest.Builder()
                            .addCapability(
                                    NetworkCapabilities
                                            .NET_CAPABILITY_INTERNET)
                            .build(), networkCallback);
        } catch (Exception e) {
            Log.w("proxy", "registerNetworkCallback failed", e);
        }
    }

    private void stopDefaultNetworkMonitor() {
        if (connectivity != null && networkCallback != null) {
            try { connectivity.unregisterNetworkCallback(networkCallback); }
            catch (Exception ignored) { }
            networkCallback = null;
        }
    }

    private boolean isVpn(Network network) {
        if (network == null || connectivity == null) return true;
        try {
            NetworkCapabilities cap =
                    connectivity.getNetworkCapabilities(network);
            return cap == null
                    || cap.hasTransport(
                            NetworkCapabilities.TRANSPORT_VPN)
                    || !cap.hasCapability(
                            NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    /** 物理默认网络：VPN 网络永不入选；优先已验证、Wi-Fi/以太网，
     *  避免把蜂窝/未验证网络当 local DNS 出口。 */
    // getAllNetworks API31 起弃用但无等价枚举替代（官方建议
    // 回调跟踪，改动触及内核接口枚举，风险大于收益），保留。
    @SuppressWarnings("deprecation")
    private Network pickDefaultNetwork() {
        if (connectivity == null) return null;
        try {
            Network best = null;
            int bestScore = -1;
            for (Network n : connectivity.getAllNetworks()) {
                if (isVpn(n)) continue;
                NetworkCapabilities cap =
                        connectivity.getNetworkCapabilities(n);
                if (cap == null) continue;
                int score = 0;
                if (cap.hasCapability(NetworkCapabilities
                        .NET_CAPABILITY_VALIDATED)) score += 4;
                if (cap.hasTransport(NetworkCapabilities
                        .TRANSPORT_WIFI)) score += 2;
                if (cap.hasTransport(NetworkCapabilities
                        .TRANSPORT_ETHERNET)) score += 3;
                if (cap.hasCapability(NetworkCapabilities
                        .NET_CAPABILITY_NOT_METERED)) score += 1;
                if (score > bestScore) {
                    bestScore = score;
                    best = n;
                }
            }
            if (best != null) return best;
            Network active = connectivity.getActiveNetwork();
            if (active != null && !isVpn(active)) return active;
        } catch (Exception ignored) { }
        return null;
    }

    private String dnsServersKey(Network network) {
        if (network == null || connectivity == null) return "";
        try {
            LinkProperties lp = connectivity.getLinkProperties(network);
            if (lp == null) return "";
            StringBuilder sb = new StringBuilder();
            for (InetAddress a : lp.getDnsServers()) {
                sb.append(a.getHostAddress()).append(',');
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void pushDefaultInterface() {
        InterfaceUpdateListener listener = ifaceListener;
        if (listener == null) return;
        Network network = defaultNetwork;
        if (network == null) {
            try { listener.updateDefaultInterface("", -1, false, false); }
            catch (Throwable ignored) { }
            return;
        }
        try {
            LinkProperties lp = connectivity.getLinkProperties(network);
            if (lp == null || lp.getInterfaceName() == null) return;
            String name = lp.getInterfaceName();
            int index = -1;
            try {
                NetworkInterface ni = NetworkInterface.getByName(name);
                if (ni != null) index = ni.getIndex();
            } catch (Exception ignored) { }
            NetworkCapabilities cap = connectivity.getNetworkCapabilities(network);
            boolean expensive = cap != null && !cap.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            listener.updateDefaultInterface(name, index, expensive, false);
        } catch (Throwable ignored) { }
    }

    // ---- PlatformInterface ----

    @Override public LocalDNSTransport localDNSTransport() {
        return new LocalDns();
    }

    @Override public boolean usePlatformAutoDetectInterfaceControl() {
        return true;
    }

    @Override public void autoDetectInterfaceControl(int fd) throws Exception {
        protect(fd);
    }

    @Override public int openTun(TunOptions options) throws Exception {
        Box.step("open-tun-enter");
        if (prepare(this) != null) {
            throw new Exception("android: missing vpn permission");
        }
        Builder builder = new Builder()
                .setSession(Prefs.t(this, "appName"))
                .setMtu(options.getMTU());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false);
        }
        boolean hasInet4 = false, hasInet6 = false;
        RoutePrefixIterator inet4 = options.getInet4Address();
        while (inet4.hasNext()) {
            RoutePrefix p = inet4.next();
            builder.addAddress(p.address(), p.prefix());
            hasInet4 = true;
        }
        RoutePrefixIterator inet6 = options.getInet6Address();
        while (inet6.hasNext()) {
            RoutePrefix p = inet6.next();
            builder.addAddress(p.address(), p.prefix());
            hasInet6 = true;
        }
        if (options.getAutoRoute()) {
            String dnsMode = options.getDNSMode() == null ? ""
                    : options.getDNSMode().getValue();
            if (!Libbox.DNSModeDisabled.equals(dnsMode)) {
                try {
                    StringIterator dns = options.getDNSServerAddress();
                    while (dns != null && dns.hasNext()) {
                        builder.addDnsServer(dns.next());
                    }
                } catch (Exception ignored) { }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                boolean has4 = addRoutes(builder, options.getInet4RouteAddress());
                if (!has4 && hasInet4) {
                    builder.addRoute("0.0.0.0", 0);
                }
                boolean has6 = addRoutes(builder, options.getInet6RouteAddress());
                if (!has6 && hasInet6) {
                    builder.addRoute("::", 0);
                }
                excludeRoutes(builder, options.getInet4RouteExcludeAddress());
                excludeRoutes(builder, options.getInet6RouteExcludeAddress());
            } else {
                RoutePrefixIterator r4 = options.getInet4RouteRange();
                while (r4.hasNext()) {
                    RoutePrefix p = r4.next();
                    builder.addRoute(p.address(), p.prefix());
                }
                RoutePrefixIterator r6 = options.getInet6RouteRange();
                while (r6.hasNext()) {
                    RoutePrefix p = r6.next();
                    builder.addRoute(p.address(), p.prefix());
                }
            }
            // 代理范围（用户设置优先于配置 include/exclude，避免 allowed/
            // disallowed 冲突）：0 所有应用 1 只代理选中 2 排除选中
            int scope = Prefs.proxyScopeMode(this);
            if (scope == 1) {
                for (String pkg : Prefs.bypassApps(this)) {
                    if (pkg.equals(getPackageName())) continue;
                    try { builder.addAllowedApplication(pkg); }
                    catch (PackageManager.NameNotFoundException ignored) { }
                }
            } else if (scope == 2) {
                for (String pkg : Prefs.bypassApps(this)) {
                    if (pkg.equals(getPackageName())) continue;
                    try { builder.addDisallowedApplication(pkg); }
                    catch (PackageManager.NameNotFoundException ignored) { }
                }
            }
        }
        if (options.isHTTPProxyEnabled()
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                List<String> bypass = new ArrayList<>();
                StringIterator it = options.getHTTPProxyBypassDomain();
                while (it != null && it.hasNext()) bypass.add(it.next());
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(
                        options.getHTTPProxyServer(),
                        options.getHTTPProxyServerPort(), bypass));
            } catch (Exception ignored) { }
        }
        Box.step("tun-establish");
        ParcelFileDescriptor pfd = builder.establish();
        Box.step("tun-established " + (pfd != null));
        if (pfd == null) {
            throw new Exception("android: vpn not prepared or revoked");
        }
        if (tunFd != null) {
            try { tunFd.close(); } catch (Exception ignored) { }
        }
        tunFd = pfd;
        return pfd.getFd();
    }

    private boolean addRoutes(Builder builder, RoutePrefixIterator it) {
        boolean any = false;
        while (it != null && it.hasNext()) {
            RoutePrefix p = it.next();
            try {
                builder.addRoute(new IpPrefix(
                        InetAddress.getByName(p.address()), p.prefix()));
                any = true;
            } catch (Exception ignored) { }
        }
        return any;
    }

    private void excludeRoutes(Builder builder, RoutePrefixIterator it) {
        while (it != null && it.hasNext()) {
            RoutePrefix p = it.next();
            try {
                builder.excludeRoute(new IpPrefix(
                        InetAddress.getByName(p.address()), p.prefix()));
            } catch (Exception ignored) { }
        }
    }

    @Override public ConnectionOwner findConnectionOwner(int ipProtocol,
            String sourceAddress, int sourcePort,
            String destinationAddress, int destinationPort) throws Exception {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || connectivity == null) {
            throw new Exception("android: connection owner unsupported");
        }
        int uid = connectivity.getConnectionOwnerUid(ipProtocol,
                new InetSocketAddress(sourceAddress, sourcePort),
                new InetSocketAddress(destinationAddress, destinationPort));
        if (uid == android.os.Process.INVALID_UID) {
            throw new Exception("android: connection owner not found");
        }
        String[] packages = getPackageManager().getPackagesForUid(uid);
        ConnectionOwner owner = new ConnectionOwner();
        owner.setUserId(uid);
        owner.setUserName(packages != null && packages.length > 0 ? packages[0] : "");
        owner.setProcessPath("");
        final String[] pkgs = packages == null ? new String[0] : packages;
        owner.setAndroidPackageNames(new StringIterator() {
            private int i = 0;
            @Override public int len() { return pkgs.length; }
            @Override public boolean hasNext() { return i < pkgs.length; }
            @Override public String next() { return pkgs[i++]; }
        });
        return owner;
    }

    @Override public void startDefaultInterfaceMonitor(
            InterfaceUpdateListener listener) {
        Box.step("default-interface-monitor-start");
        ifaceListener = listener;
        pushDefaultInterface();
    }

    @Override public void closeDefaultInterfaceMonitor(
            InterfaceUpdateListener listener) {
        if (ifaceListener == listener) ifaceListener = null;
    }

    @SuppressWarnings("deprecation") // 同 pickDefaultNetwork
    @Override public NetworkInterfaceIterator getInterfaces() throws Exception {
        Box.step("get-interfaces");
        List<io.nekohasekai.libbox.NetworkInterface> out = new ArrayList<>();
        if (connectivity != null) {
            for (Network network : connectivity.getAllNetworks()) {
                LinkProperties lp = connectivity.getLinkProperties(network);
                NetworkCapabilities cap =
                        connectivity.getNetworkCapabilities(network);
                if (lp == null || cap == null || lp.getInterfaceName() == null) {
                    continue;
                }
                String name = lp.getInterfaceName();
                NetworkInterface ni = null;
                try { ni = NetworkInterface.getByName(name); }
                catch (Exception ignored) { }
                if (ni == null) continue;
                io.nekohasekai.libbox.NetworkInterface item =
                        new io.nekohasekai.libbox.NetworkInterface();
                item.setIndex(ni.getIndex());
                int mtu = 0;
                try { mtu = ni.getMTU(); } catch (Exception ignored) { }
                item.setMTU(mtu);
                item.setName(name);
                List<String> addresses = new ArrayList<>();
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    String prefix = toPrefix(ia);
                    if (prefix != null) addresses.add(prefix);
                }
                item.setAddresses(stringIterator(addresses));
                int flags = 0;
                if (cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    flags |= OsConstants.IFF_UP | OsConstants.IFF_RUNNING;
                }
                try {
                    if (ni.isLoopback()) flags |= OsConstants.IFF_LOOPBACK;
                    if (ni.isPointToPoint()) flags |= OsConstants.IFF_POINTOPOINT;
                    if (ni.supportsMulticast()) flags |= OsConstants.IFF_MULTICAST;
                } catch (Exception ignored) { }
                item.setFlags(flags);
                int type;
                if (cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    type = Libbox.InterfaceTypeWIFI;
                } else if (cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    type = Libbox.InterfaceTypeCellular;
                } else if (cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    type = Libbox.InterfaceTypeEthernet;
                } else {
                    type = Libbox.InterfaceTypeOther;
                }
                item.setType(type);
                List<String> dns = new ArrayList<>();
                for (InetAddress a : lp.getDnsServers()) {
                    String host = stripZone(a.getHostAddress());
                    if (host != null) dns.add(host);
                }
                item.setDNSServer(stringIterator(dns));
                List<String> gateway = new ArrayList<>();
                for (android.net.RouteInfo route : lp.getRoutes()) {
                    if (route.getDestination().getPrefixLength() == 0
                            && route.getGateway() != null
                            && !route.getGateway().isAnyLocalAddress()
                            && route.getGateway().getHostAddress() != null) {
                        gateway.add(stripZone(
                                route.getGateway().getHostAddress()));
                    }
                }
                item.setGateway(stringIterator(gateway));
                item.setMetered(!cap.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
                out.add(item);
            }
        }
        Box.step("get-interfaces-ok count=" + out.size());
        final java.util.Iterator<io.nekohasekai.libbox.NetworkInterface> it =
                out.iterator();
        return new NetworkInterfaceIterator() {
            @Override public boolean hasNext() { return it.hasNext(); }
            @Override public io.nekohasekai.libbox.NetworkInterface next() {
                return it.next();
            }
        };
    }

    /**
     * 接口地址转 prefix：照官方 SFA toPrefix，IPv6 必须剥 zone。
     * fe80::1%wlan0/64 送进 libbox 会在 netip.MustParsePrefix
     * 直接 panic（SIGABRT，Java 拦不住）——v0.12 启动闪退根因。
     * 非法地址跳过，绝不把坏字符串送进原生层。
     */
    private static String toPrefix(InterfaceAddress ia) {
        try {
            InetAddress addr = ia.getAddress();
            if (addr == null) return null;
            int len = ia.getNetworkPrefixLength();
            if (addr instanceof Inet6Address) {
                if (len < 0 || len > 128) return null;
                String host = Inet6Address.getByAddress(addr.getAddress())
                        .getHostAddress();
                return stripZone(host) + "/" + len;
            }
            if (len < 0 || len > 32) return null;
            String host = addr.getHostAddress();
            return host == null ? null : stripZone(host) + "/" + len;
        } catch (Exception e) {
            return null;
        }
    }

    private static String stripZone(String host) {
        if (host == null) return null;
        int i = host.indexOf('%');
        return i >= 0 ? host.substring(0, i) : host;
    }

    static StringIterator stringIterator(List<String> values) {
        final java.util.Iterator<String> it = values.iterator();
        return new StringIterator() {
            @Override public int len() { return values.size(); }
            @Override public boolean hasNext() { return it.hasNext(); }
            @Override public String next() { return it.next(); }
        };
    }

    @Override public boolean underNetworkExtension() { return false; }
    @Override public boolean underAppStore() { return false; }
    @Override public boolean includeAllNetworks() { return false; }

    @Override public WIFIState readWIFIState() {
        return Libbox.newWIFIState("", "");
    }

    @Override public void clearDNSCache() { }

    @Override public void sendNotification(
            io.nekohasekai.libbox.Notification notification) {
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm == null || notification == null) return;
        String channel = "core-" + notification.getTypeID();
        if (nm.getNotificationChannel(channel) == null) {
            nm.createNotificationChannel(new NotificationChannel(channel,
                    notification.getTypeName(),
                    NotificationManager.IMPORTANCE_HIGH));
        }
        Notification n = new Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(Prefs.accent(this))
                .setContentTitle(notification.getTitle())
                .setContentText(notification.getBody())
                .setAutoCancel(true)
                .build();
        nm.notify(notification.getIdentifier(),
                notification.getTypeID(), n);
    }

    @Override public void cancelNotification(String identifier, int typeID) {
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(identifier, typeID);
    }

    @Override public void startNeighborMonitor(NeighborUpdateListener listener)
            throws Exception {
        throw new Exception("android: neighbor monitor unsupported");
    }

    @Override public void closeNeighborMonitor(NeighborUpdateListener listener) { }
    @Override public void registerMyInterface(String name) { }
    @Override public boolean usePlatformShell() { return false; }
    @Override public void checkPlatformShell() throws Exception {
        throw new Exception("android: shell unsupported");
    }
    @Override public ShellSession openShellSession(PlatformUser user,
            String command, StringIterator environ, String term,
            int rows, int cols) throws Exception {
        throw new Exception("android: shell unsupported");
    }
    @Override public PlatformUser lookupUser(String username) throws Exception {
        throw new Exception("android: lookup user unsupported");
    }
    @Override public String lookupSFTPServer() throws Exception {
        throw new Exception("android: sftp unsupported");
    }
    @Override public String readSystemSSHHostKey() throws Exception {
        throw new Exception("android: ssh unsupported");
    }
    @Override public String tailscaleHostname() { return ""; }
    @Override public boolean usePlatformBridge() { return false; }
    @Override public BridgeSession createBridge(BridgeOptions options)
            throws Exception {
        throw new Exception("android: bridge unsupported");
    }

    // ---- CommandServerHandler ----

    @Override public void serviceStop() {
        Box.desiredOn = 0;
        Prefs.setDesiredOn(this, 0);
        stopBox();
    }

    @Override public void serviceReload() {
        reloadBox();
    }

    @Override public SystemProxyStatus getSystemProxyStatus() {
        SystemProxyStatus s = new SystemProxyStatus();
        s.setAvailable(false);
        s.setEnabled(false);
        return s;
    }

    @Override public void setSystemProxyEnabled(boolean enabled) { }

    @Override public void triggerNativeCrash() { }

    @Override public void writeDebugMessage(String message) {
        Log.d("sing-box", message);
    }

    @Override public int connectSSHAgent() { return -1; }

    // ---- 本地 DNS：走默认网络的系统解析器 ----

    private final class LocalDns implements LocalDNSTransport {
        @Override public boolean raw() {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        }

        @Override public void lookup(ExchangeContext ctx, String network,
                                     String domain) throws Exception {
            Network net = physicalNetwork();
            if (net == null) {
                NodeDns.noteFailure("local-no-network");
                throw new Exception("missing default interface");
            }
            try {
                InetAddress[] addresses = net.getAllByName(domain);
                StringBuilder sb = new StringBuilder();
                for (InetAddress a : addresses) {
                    boolean v6 = a instanceof Inet6Address;
                    if ("ip4".equals(network) && v6) continue;
                    if ("ip6".equals(network) && !v6) continue;
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(stripZone(a.getHostAddress()));
                }
                if (sb.length() == 0) {
                    NodeDns.noteFailure("local-empty");
                    ctx.errorCode(3);
                } else {
                    ctx.success(sb.toString());
                }
            } catch (java.net.UnknownHostException e) {
                NodeDns.noteFailure("local-unknown-host");
                ctx.errorCode(3);
            } catch (Exception e) {
                NodeDns.noteFailure("local-other");
                throw e;
            }
        }

        @Override public void exchange(ExchangeContext ctx, byte[] message)
                throws Exception {
            Network net = physicalNetwork();
            if (net == null) {
                NodeDns.noteFailure("local-no-network");
                throw new Exception("missing default interface");
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                throw new Exception("raw dns unsupported");
            }
            android.net.DnsResolver resolver =
                    android.net.DnsResolver.getInstance();
            // 不再 FLAG_NO_RETRY：整组并发时单次丢包直接 empty
            // result，允许系统解析器重试；回调走有界线程池。
            resolver.rawQuery(net, message, 0,
                    DNS_EXECUTOR, null,
                    new android.net.DnsResolver.Callback<byte[]>() {
                        @Override public void onAnswer(byte[] answer,
                                                       int rcode) {
                            if (rcode == 0) {
                                ctx.rawSuccess(answer);
                            } else {
                                NodeDns.noteFailure("local-rcode");
                                ctx.errorCode(rcode);
                            }
                        }
                        @Override public void onError(
                                android.net.DnsResolver.DnsException error) {
                            NodeDns.noteFailure("local-exchange-error");
                            Throwable cause = error.getCause();
                            if (cause instanceof
                                    android.system.ErrnoException) {
                                ctx.errnoCode(
                                        ((android.system.ErrnoException)
                                                cause).errno);
                            } else {
                                ctx.errorCode(2);
                            }
                        }
                    });
        }
    }

}
