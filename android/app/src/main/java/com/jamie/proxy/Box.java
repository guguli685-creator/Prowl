package com.jamie.proxy;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;

import io.nekohasekai.libbox.CommandClient;
import io.nekohasekai.libbox.CommandClientHandler;
import io.nekohasekai.libbox.CommandClientOptions;
import io.nekohasekai.libbox.Connection;
import io.nekohasekai.libbox.ConnectionEvent;
import io.nekohasekai.libbox.ConnectionEventIterator;
import io.nekohasekai.libbox.ConnectionEvents;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.LogEntry;
import io.nekohasekai.libbox.LogIterator;
import io.nekohasekai.libbox.OutboundGroup;
import io.nekohasekai.libbox.OutboundGroupItem;
import io.nekohasekai.libbox.OutboundGroupItemIterator;
import io.nekohasekai.libbox.OutboundGroupIterator;
import io.nekohasekai.libbox.StatusMessage;
import io.nekohasekai.libbox.StringIterator;

/**
 * 内核状态中枢：CommandClient 订阅状态/分组/日志/连接，
 * UI 与前台通知都读这里，一处状态多处联动。
 */
final class Box {
    private Box() {}

    static final int STOPPED = 0, STARTING = 1, STARTED = 2, STOPPING = 3;
    static volatile int state = STOPPED;
    /** 用户期望状态一处管理：-1 未定/0 关/1 开。开关永远
     *  可点，最终状态以用户最后一次操作为准；自动连接
     *  不抢手动（manualControl 后自动逻辑让位）。 */
    static volatile int desiredOn = -1;
    /** 本地刚点期望的时刻：迟到镜像不许抢回开关。 */
    static volatile long desiredLocalAt = 0;
    static volatile boolean manualControl = false;
    static volatile String lastError = null;
    /** 首页红字摘要的详情（点按弹窗全文）；无详情为空，
     *  摘要本身说清时不弹重复 snackbar。 */
    static volatile String lastErrorDetail = null;
    /** 失败分类（新手动作卡按类给下一步）：vpn/config/network/
     *  subExpired/nodeTimeout/ruleset/unknown，空=无失败。 */
    static volatile String lastErrorKind = "";

    /** 按错误文本分类，只认关键词不猜：认不出 unknown，
     *  UI 给重试+详情，不编造原因。 */
    static String classifyError(String err) {
        if (err == null || err.isEmpty()) return "";
        String s = err.toLowerCase(java.util.Locale.US);
        if (err.contains("后台自动处理")) return "ruleset";
        if (s.contains("vpn") && (err.contains("权限")
                || s.contains("permission") || s.contains("denied"))) {
            return "vpn";
        }
        if (err.contains("过期") || s.contains("http 401")
                || s.contains("http 403") || err.contains("无权限")) {
            return "subExpired";
        }
        if (err.contains("超时") || s.contains("timeout")
                || s.contains("timed out")) {
            return "nodeTimeout";
        }
        if (err.contains("配置") || s.contains("decode")
                || s.contains("check") || s.contains("invalid")) {
            return "config";
        }
        if (s.contains("network") || s.contains("connect")
                || s.contains("dns") || err.contains("网络")) {
            return "network";
        }
        return "unknown";
    }
    static volatile long startedAt = 0;

    static volatile long uplink, downlink, uplinkTotal, downlinkTotal;
    /** 回滚重启后内核总量从 0 数起，偏移保住本次流量不清零。 */
    static volatile long uplinkTotalOffset, downlinkTotalOffset;
    static volatile int connectionsIn, connectionsOut;
    static volatile long memory;
    static volatile int goroutines;

    /** groupTag -> selected tag；itemTag -> delay ms（-1 未测）。
     *  CommandClient 回调线程写、主线程 snapshot 读，必须并发容器，
     *  普通 LinkedHashMap 跨线程读写会 ConcurrentModificationException。 */
    static final Map<String, String> groupSelected = new ConcurrentHashMap<>();
    static final Map<String, Integer> delays = new ConcurrentHashMap<>();
    /** 延迟真值回推时刻 / delay=0（失败删历史）回推时刻：
     *  区分本轮新结果与旧缓存值，旧版靠「等过 300ms」猜，
     *  旧真值被当本轮 ok 提前释放槽位，数值不准且自动
     *  选择历史不更新。 */
    static final Map<String, Long> delayUpdatedAt =
            new ConcurrentHashMap<>();
    static final Map<String, Long> delayZeroAt =
            new ConcurrentHashMap<>();
    /** 延迟来源：tcp=直连 TCP 连接计时，proxy=libbox urlTest 真延迟。 */
    static volatile String delayKind = "";
    static volatile boolean tcpTesting = false;
    static volatile boolean proxyTesting = false;
    /** 上一轮测速超时比例过高（>50%）：判定测速异常而非节点全死，
     *  UI 不隐藏超时节点并明说。 */
    static volatile boolean delayAnomaly = false;
    /** 主进程镜像：内核进程 CommandClient 是否就绪。 */
    static volatile boolean mirrorClientReady = false;

    // ---- 测速进度契约（MainActivity/Dart 按此接）----
    // PURE-TEST-PLAN-BEGIN（JVM 样本断言抽此段原文运行）
    /** 大节点量阈值：唯一节点 >200 才分批，≤200 全测参数不变。 */
    static final int TEST_BATCH_THRESHOLD = 200;
    /** 优先子集里上次真值最低的个数上限。 */
    static final int TEST_PRIORITY_LOWEST = 100;
    /** TCP 大批量总时长上限：到顶停轮、进度保留 done<total。 */
    static final long TCP_LARGE_DEADLINE_MS = 10L * 60 * 1000;
    static final int TEST_PROGRESS_PROXY = 1;
    static final int TEST_PROGRESS_TCP = 2;

    /**
     * 测速进度（唯一语义，UI 不许另猜）：
     * - 每轮开始：total=本轮计划测的节点数（urltest 含
     *   DIRECT；TCP 大批量按唯一 tag、小批量按提交行数），
     *   done=0，testing 标志同轮置真；
     * - 每有一个节点得出本轮最终结果（真值/真超时/测速失败，
     *   重试与关键节点二次取样不重复计数）done+1；
     * - 分批滚动补测期间 done&lt;total 持续保留，不清零、不跳满；
     * - 全部计划节点测完才 done==total，且保留到下一轮开始
     *   才重置（不清零）；「完成」= !testing &amp;&amp; done==total
     *   &amp;&amp; total&gt;0，单看 done==total 不算（收尾重选/二次
     *   取样期间 testing 仍真）；
     * - 被新轮取代：新轮 begin 原子重置 done/total，旧轮凭
     *   token 失效，一律不许再改进度；
     * - 中途停机/TCP 大批量到总时长上限：冻结 token，字段
     *   保留 done&lt;total、testing 置假，如实显示未测完，
     *   绝不补满冒充完成；下一轮 begin 才重置。
     */
    static volatile int testProgressDone = 0;
    static volatile int testProgressTotal = 0;
    private static final Object testProgressLock = new Object();
    private static int testProgressGen = 0;
    private static int testProgressKind = 0;
    private static volatile long testProgressAdvancedAt = 0;

    /** 开一轮进度并返回 token；旧轮 token 立即失效。 */
    static int beginTestProgress(int kind, int total) {
        synchronized (testProgressLock) {
            testProgressKind = kind;
            testProgressTotal = Math.max(0, total);
            testProgressDone = 0;
            testProgressAdvancedAt = System.currentTimeMillis();
            return ++testProgressGen;
        }
    }

    /** 本轮一个节点得出最终结果时 +1；旧轮/冻结后不计数，
     *  且永不超过 total。调用方负责节流 notifyChanged。 */
    static void advanceTestProgress(int token) {
        synchronized (testProgressLock) {
            if (token != testProgressGen) return;
            if (testProgressDone < testProgressTotal) {
                testProgressDone++;
            }
            testProgressAdvancedAt = System.currentTimeMillis();
        }
    }

    /** 冻结本轮进度（停机/到上限）：字段原样保留，只令
     *  token 失效，迟到结果不许把 done 往上推。 */
    static void freezeTestProgress(int token) {
        synchronized (testProgressLock) {
            if (token == testProgressGen) testProgressGen++;
        }
    }

    /** 停机只冻结代理轮进度：TCP 轮（未连接测速）不受
     *  内核停机影响，不许误冻。 */
    static void freezeProxyTestProgress() {
        synchronized (testProgressLock) {
            if (testProgressKind == TEST_PROGRESS_PROXY) {
                testProgressGen++;
            }
        }
    }

    static boolean isTestProgressCurrent(int token) {
        synchronized (testProgressLock) {
            return token == testProgressGen;
        }
    }

    /** token 已被冻结且尚无新轮接管（冻结令 gen=token+1，
     *  新轮 begin 再递增）：到上限收尾凭此防 clobber 新轮。 */
    static boolean isTestProgressFrozenAt(int token) {
        synchronized (testProgressLock) {
            return testProgressGen == token + 1;
        }
    }

    /** 分批排序结果：order 全量计划序，priorityCount 为
     *  优先子集（选中+收藏+上次最低）个数，order 前
     *  priorityCount 个即优先子集。 */
    static final class TestPlan {
        final java.util.List<String> order;
        final int priorityCount;
        TestPlan(java.util.List<String> order, int priorityCount) {
            this.order = order;
            this.priorityCount = priorityCount;
        }
    }

    /**
     * 大节点量测速计划序（纯逻辑，样本断言同一份）：
     * 1) 当前选中路径节点（按 nodes 原序，确定性）；
     * 2) 收藏节点（按收藏顺序，即置顶顺序）；
     * 3) 其余里上次真值（&gt;0）最低的至多 lowestLimit 个
     *    （延迟升序、同值按原序；选中/收藏已含的最低节点
     *    本就在优先子集内，故优先子集必含全场最低
     *    lowestLimit 个真值节点）；
     * 4) 其余按原序滚动补测。
     * nodes 重复 tag 只留首次；不在 nodes 里的选中/收藏
     * 忽略；无真值/超时旧值不进第 3 级、落第 4 级原序。
     * 未测节点不写任何延迟，旧值保留（调用方保证）。
     */
    static TestPlan planTest(java.util.List<String> nodes,
                             java.util.Collection<String> selected,
                             java.util.List<String> favorites,
                             java.util.Map<String, Integer> delayMap,
                             int lowestLimit) {
        java.util.List<String> order = new ArrayList<>();
        if (nodes == null || nodes.isEmpty()) {
            return new TestPlan(order, 0);
        }
        java.util.LinkedHashSet<String> remaining =
                new java.util.LinkedHashSet<>();
        java.util.Map<String, Integer> index =
                new java.util.HashMap<>();
        for (String n : nodes) {
            if (n == null || n.isEmpty()) continue;
            if (remaining.add(n)) index.put(n, index.size());
        }
        if (selected != null && !selected.isEmpty()) {
            java.util.Set<String> sel =
                    new java.util.HashSet<>(selected);
            for (String n : new ArrayList<>(remaining)) {
                if (sel.contains(n) && remaining.remove(n)) {
                    order.add(n);
                }
            }
        }
        if (favorites != null) {
            for (String f : favorites) {
                if (f != null && remaining.remove(f)) order.add(f);
            }
        }
        if (lowestLimit > 0 && delayMap != null
                && !remaining.isEmpty()) {
            java.util.List<String> cand = new ArrayList<>();
            for (String n : remaining) {
                Integer v = delayMap.get(n);
                if (v != null && v > 0) cand.add(n);
            }
            cand.sort((a, b) -> {
                int c = Integer.compare(delayMap.get(a),
                        delayMap.get(b));
                return c != 0 ? c : Integer.compare(
                        index.get(a), index.get(b));
            });
            int take = Math.min(lowestLimit, cand.size());
            for (int i = 0; i < take; i++) {
                String n = cand.get(i);
                if (remaining.remove(n)) order.add(n);
            }
        }
        int priorityCount = order.size();
        order.addAll(remaining);
        return new TestPlan(order, priorityCount);
    }

    /** planTest 的只要顺序版。 */
    static java.util.List<String> planTestOrder(
            java.util.List<String> nodes,
            java.util.Collection<String> selected,
            java.util.List<String> favorites,
            java.util.Map<String, Integer> delayMap,
            int lowestLimit) {
        return planTest(nodes, selected, favorites, delayMap,
                lowestLimit).order;
    }
    // PURE-TEST-PLAN-END

    /** 收藏节点（大批量优先第 2 级）：需 appContext+当前
     *  配置 id，任一拿不到返回空、跳过该级，不猜不报错。 */
    private static java.util.List<String> favoriteTagsOrEmpty() {
        try {
            Context c = appContext;
            if (c == null) return Collections.emptyList();
            Store.ConfigMeta meta = Store.selected(c);
            if (meta == null) return Collections.emptyList();
            java.util.List<String> favs =
                    Prefs.favoriteNodes(c, meta.id);
            return favs == null ? Collections.emptyList() : favs;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }
    /** TCP 测速代次：新一轮覆盖旧轮，旧结果不回写。 */
    private static final java.util.concurrent.atomic.AtomicInteger tcpGen =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 代理测速代次：新一轮/停机使旧轮失效，旧轮不许把
     *  新一轮真值覆盖成超时。 */
    private static final java.util.concurrent.atomic.AtomicInteger proxyGen =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile java.util.concurrent.ExecutorService tcpPool;

    /** 向线程池提交任务的统一防护（v0.52 崩溃修复）：池已被
     *  新一轮 shutdownNow 时旧轮协调线程仍在 submit 循环里，
     *  AbortPolicy 抛 RejectedExecutionException 无人接会崩
     *  进程。提交前查 isShutdown 并接住拒绝异常，返回 false
     *  由调用方按「任务丢弃」处理（测速/下载收尾丢弃无害，
     *  结果代次判定本来就会忽略旧轮）。全 app 所有
     *  ExecutorService 提交点统一走这里，不许裸 execute/submit。 */
    static boolean tryExecute(
            java.util.concurrent.ExecutorService pool, Runnable task) {
        if (pool == null || pool.isShutdown()) return false;
        try {
            pool.execute(task);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    /** tryExecute 的 submit 版：被拒绝返回 null，调用方如实
     *  按失败/跳过处理，不许把 null 当成功。 */
    static <T> java.util.concurrent.Future<T> trySubmit(
            java.util.concurrent.ExecutorService pool,
            java.util.concurrent.Callable<T> task) {
        if (pool == null || pool.isShutdown()) return null;
        try {
            return pool.submit(task);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return null;
        }
    }

    /** 自动选择周期重测：自动组改 selector 后内核不再 interval
     *  自测，壳每 3 分钟整轮测速选最低（自动测速开关关则停）。 */
    private static final Handler autoHandler =
            new Handler(Looper.getMainLooper());
    private static final Runnable autoTick = new Runnable() {
        @Override public void run() {
            if (state != STARTED || appContext == null) return;
            if (Prefs.autoTest(appContext) && clientReady()) {
                Store.ConfigMeta meta = Store.selected(appContext);
                String content = meta == null ? null
                        : Store.read(appContext, meta.id);
                if (content != null) {
                    urlTestAllInternal(
                            Store.testItems(appContext, content), true);
                }
            }
            autoHandler.postDelayed(this, 3 * 60 * 1000L);
        }
    };
    /** 已发布的连接快照：写方整体替换新列表，永不原地修改已发布列表，
     *  snapshot 遍历自己拿到的引用不会与回调线程 clear/addAll 撞车。 */
    static volatile List<Connection> connections = Collections.emptyList();
    private static final Map<String, Connection> connMap =
            new ConcurrentHashMap<>();
    /** id -> [uplinkTotal, downlinkTotal]。Update 事件只带增量
     *  (uplinkDelta/downlinkDelta)，Connection 里的 total 不随事件更新，
     *  必须像官方 Connections.ApplyEvents 那样自己累加，否则全是 0 B。
     *  AtomicLongArray 保证回调累加与 snapshot 读取不撕裂。 */
    static final Map<String, AtomicLongArray> connTraffic =
            new ConcurrentHashMap<>();
    /** id -> 最后一次有流量增量的时刻（ms），判活跃/空闲/无回包。 */
    static final Map<String, Long> connLastActive =
            new ConcurrentHashMap<>();
    /** id -> 关闭时刻（ms）。关闭连接保留 60 秒供活动页看已断开。 */
    static final Map<String, Long> connClosedAt =
            new ConcurrentHashMap<>();

    private static final StringBuilder logBuf = new StringBuilder();
    /** 内存日志上限（字符）：trace 级别量巨大，只保留最近部分。 */
    private static final int LOG_CAP = 300_000;
    /** 落盘日志上限（字节）与截断后保留量。 */
    private static final long LOG_FILE_CAP = 512 * 1024;
    private static final int LOG_FILE_KEEP = 384 * 1024;
    /** logs() 返回上限（字节）：日志页每秒刷新，不能无限涨拖慢 UI。 */
    private static final int LOG_READ_CAP = 192 * 1024;
    private static volatile boolean logTruncated = false;
    private static volatile Context logContext;

    private static final java.util.regex.Pattern ANSI_CSI =
            java.util.regex.Pattern.compile(
                    "\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final java.util.regex.Pattern ANSI_OSC =
            java.util.regex.Pattern.compile(
                    "\\u001B\\][^\\u0007\\u001B]*(?:\\u0007|\\u001B\\\\)");

    /** 剥离 ANSI 颜色/控制转义：内核日志带 [36mINFO[0m 这类码，
     *  显示与复制都必须是干净文本。写入与读取（旧文件）双路都过。 */
    static String stripAnsi(String s) {
        if (s == null || s.isEmpty()) return s == null ? "" : s;
        if (s.indexOf('\u001B') < 0 && s.indexOf('\r') < 0) return s;
        String out = ANSI_OSC.matcher(s).replaceAll("");
        out = ANSI_CSI.matcher(out).replaceAll("");
        return out.replace("\u001B", "").replace("\r", "");
    }

    /** 诊断日志落盘：进程被杀/原生崩溃后重开仍能看启动链走到哪。 */
    static void initLog(Context c) {
        logContext = c.getApplicationContext();
    }

    interface Listener {
        void onBoxChanged();
    }

    private static final List<Listener> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void addListener(Listener l) {
        synchronized (listeners) {
            if (!listeners.contains(l)) listeners.add(l);
        }
    }

    static void removeListener(Listener l) {
        synchronized (listeners) { listeners.remove(l); }
    }

    static void notifyChanged() {
        main.post(() -> {
            List<Listener> copy;
            synchronized (listeners) { copy = new ArrayList<>(listeners); }
            for (Listener l : copy) {
                try { l.onBoxChanged(); } catch (Exception ignored) { }
            }
        });
    }

    static void setState(int s, String error) {
        state = s;
        if (error != null) {
            lastError = error;
            lastErrorKind = classifyError(error);
        }
        if (s == STARTED && !"ruleset".equals(lastErrorKind)) {
            lastErrorKind = "";
        }
        // 磁贴/小部件状态与内核同一来源，变了就刷
        if (appContext != null) {
            ProxyTileService.requestUpdate(appContext);
            ProxyWidgetProvider.updateAll(appContext);
        }
        if (s == STARTED && appContext != null
                && Prefs.autoTest(appContext)) {
            final Context ctx = appContext;
            new Thread(() -> {
                try { Thread.sleep(1500); } catch (Exception ignored) { }
                // 规则集还在下载时测速会被挤占抬高（选中节点
                // 正载流量）：等下载空闲再测，上限 20 秒。
                long waited = 0;
                while (!RuleSets.downloading.isEmpty()
                        && waited < 20000 && state == STARTED) {
                    try { Thread.sleep(1000); } catch (Exception ignored) { }
                    waited += 1000;
                }
                if (state != STARTED || !clientReady()) return;
                Store.ConfigMeta meta = Store.selected(ctx);
                String content = meta == null ? null
                        : Store.read(ctx, meta.id);
                if (content == null) return;
                urlTestAllInternal(Store.testItems(ctx, content), true);
            }, "auto-test").start();
        }
        if (s == STARTED) {
            autoHandler.removeCallbacks(autoTick);
            autoHandler.postDelayed(autoTick, 3 * 60 * 1000L);
        }
        if (s == STOPPED) {
            autoHandler.removeCallbacks(autoTick);
        }
        if (s == STARTED && startedAt == 0) {
            startedAt = System.currentTimeMillis();
        }
        if (s == STOPPED) {
            startedAt = 0;
            uplink = downlink = 0;
            uplinkTotal = downlinkTotal = 0;
            uplinkTotalOffset = downlinkTotalOffset = 0;
            connectionsIn = connectionsOut = 0;
            memory = 0; goroutines = 0;
            groupSelected.clear();
            // 延迟旧真值保留显示，下轮测速回填替换
            if (appContext != null) {
                Prefs.saveDelayCache(appContext, delays);
            }
            proxyGen.incrementAndGet();
            proxyTesting = false;
            // 进度冻结保留 done<total：停机未测完不假报完成
            freezeProxyTestProgress();
            delayAnomaly = false;
            synchronized (connMap) {
                connMap.clear();
                connections = Collections.emptyList();
                connTraffic.clear();
                connLastActive.clear();
                connClosedAt.clear();
            }
        }
        if (App.kernelProcess && logContext != null) {
            KernelStateFile.write(logContext);
        }
        notifyChanged();
    }

    /** 启动链面包屑：同步落盘并 fsync，原生崩溃也留下最后一步。 */
    static void step(String step) {
        appendLog("STEP " + step, true);
    }

    static synchronized void appendLog(String line) {
        appendLog(line, false);
    }

    private static synchronized void appendLog(String line, boolean sync) {
        appendLogsLocked(Collections.singletonList(line), sync);
    }

    /** 批量写内核日志：一批只开一次文件，trace 级别不逐行开文件拖慢。 */
    static synchronized void appendLogs(List<String> lines) {
        if (lines != null && !lines.isEmpty()) appendLogsLocked(lines, false);
    }

    private static void appendLogsLocked(List<String> lines, boolean sync) {
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date());
        StringBuilder batch = new StringBuilder();
        for (String raw : lines) {
            String line = stripAnsi(raw == null ? "" : raw);
            batch.append(stamp).append(' ').append(line);
            if (!line.endsWith("\n")) batch.append('\n');
        }
        String full = batch.toString();
        logBuf.append(full);
        if (logBuf.length() > LOG_CAP) {
            int cut = logBuf.length() - LOG_CAP;
            int nl = logBuf.indexOf("\n", cut);
            logBuf.delete(0, nl >= 0 ? nl + 1 : cut);
            logTruncated = true;
        }
        Context c = logContext;
        if (c != null) {
            try {
                java.io.File f = new java.io.File(c.getFilesDir(), "diag.log");
                try (java.io.FileOutputStream out =
                             new java.io.FileOutputStream(f, true)) {
                    out.write(full.getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
                    out.flush();
                    if (sync) out.getFD().sync();
                }
                if (f.length() > LOG_FILE_CAP) {
                    byte[] buf = new byte[LOG_FILE_KEEP];
                    try (java.io.RandomAccessFile raf =
                                 new java.io.RandomAccessFile(f, "r")) {
                        raf.seek(f.length() - buf.length);
                        raf.readFully(buf);
                    }
                    // 对齐到行首：不留半行/半个 UTF-8 字符
                    int start = 0;
                    while (start < buf.length && buf[start] != '\n') start++;
                    if (start < buf.length) start++;
                    try (java.io.FileOutputStream out =
                                 new java.io.FileOutputStream(f)) {
                        out.write(buf, start, buf.length - start);
                    }
                    logTruncated = true;
                }
            } catch (Exception ignored) { }
        }
    }

    static synchronized String logs() {
        String body = null;
        boolean truncated = logTruncated;
        Context c = logContext;
        if (c != null) {
            try {
                java.io.File f = new java.io.File(c.getFilesDir(), "diag.log");
                if (f.exists() && f.length() > 0) {
                    int want = (int) Math.min(f.length(), LOG_READ_CAP);
                    byte[] buf = new byte[want];
                    try (java.io.RandomAccessFile raf =
                                 new java.io.RandomAccessFile(f, "r")) {
                        raf.seek(f.length() - want);
                        raf.readFully(buf);
                    }
                    int start = 0;
                    if (f.length() > want) {
                        truncated = true;
                        while (start < buf.length && buf[start] != '\n') {
                            start++;
                        }
                        if (start < buf.length) start++;
                    }
                    body = new String(buf, start, buf.length - start,
                            java.nio.charset.StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) { }
        }
        if (body == null) body = logBuf.toString();
        // 旧版落盘日志带 ANSI 码，读取时同样剥离，复制出去干净
        body = stripAnsi(body);
        String head = "---- Prowl v"
                + (c == null ? "?" : App.versionName(c))
                + " diag.log ----\n";
        String out = head + (truncated
                ? "---- 日志已截断，仅保留最近部分 ----\n" + body
                : body);
        // mihomo 内核日志尾巴并入诊断（桥 logrus 落文件）
        if (c != null) {
            try {
                java.io.File mf = new java.io.File(
                        new java.io.File(c.getFilesDir(), "mihomo"),
                        "mihomo.log");
                if (mf.exists() && mf.length() > 0) {
                    int want = (int) Math.min(mf.length(), 32768);
                    byte[] buf = new byte[want];
                    try (java.io.RandomAccessFile raf =
                                 new java.io.RandomAccessFile(mf, "r")) {
                        raf.seek(mf.length() - want);
                        raf.readFully(buf);
                    }
                    out += "\n---- mihomo.log ----\n" + stripAnsi(
                            new String(buf,
                                    java.nio.charset.StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) { }
        }
        return out;
    }

    static synchronized void clearLogsLocal() {
        logBuf.setLength(0);
        logTruncated = false;
        Context c = logContext;
        if (c != null) {
            try { new java.io.File(c.getFilesDir(), "diag.log").delete(); }
            catch (Exception ignored) { }
        }
    }

    // ---- CommandClient ----

    private static CommandClient client;
    private static boolean clientConnecting = false;
    private static Context appContext;
    /**
     * 订阅代次：每次新建/断开 client 都递增，HandlerImpl 记住自己的代次，
     * 只有当前代次的回调才生效。
     * 根因（日志逐行双份）：旧 client 异步 disconnect 的 disconnected()
     * 回调晚到，无条件把已发布的新 client 置空并触发自动重连，于是
     * 旧、新两个 client 同时订阅 CommandLog/Status/Group/Connections，
     * 每份日志/状态都投递两遍。代次令牌从源头保证任意时刻只有一份
     * 有效订阅，旧回调一律忽略，不做显示层相邻行折叠。
     */
    private static int clientGen = 0;

    static synchronized void connectClient(Context c) {
        appContext = c.getApplicationContext();
        if (client != null || clientConnecting) return;
        clientConnecting = true;
        final int gen = ++clientGen;
        new Thread(() -> {
            CommandClient cl = null;
            try {
                if (!App.ensureLibbox(c)) {
                    synchronized (Box.class) {
                        if (gen == clientGen) clientConnecting = false;
                    }
                    appendLog("command client: libbox not ready: "
                            + App.libboxError());
                    return;
                }
                CommandClientOptions options = new CommandClientOptions();
                options.addCommand(Libbox.CommandStatus);
                options.addCommand(Libbox.CommandGroup);
                options.addCommand(Libbox.CommandLog);
                options.addCommand(Libbox.CommandConnections);
                // 250ms：连接事件/状态近实时（旧 1s 是活动页慢的主因，
                // FlClash 事件直推体感差距在此）；快照侧增量哈希
                // + 节流兜底，不全量重推
                options.setStatusInterval(250_000_000L);
                cl = Libbox.newCommandClient(new HandlerImpl(gen), options);
                synchronized (Box.class) {
                    if (gen != clientGen) {
                        // 已被 disconnect/新一轮 connect 取代：不发布，
                        // 直接断开这个过期 client，不留第二份订阅。
                        try { cl.disconnect(); } catch (Throwable ignored) { }
                        return;
                    }
                    client = cl;
                    clientConnecting = false;
                }
                cl.connect();
            } catch (Throwable e) {
                Log.w("proxy", "command client connect failed", e);
                synchronized (Box.class) {
                    if (gen == clientGen) {
                        client = null;
                        clientConnecting = false;
                    }
                }
            }
        }, "command-client").start();
    }

    static synchronized void disconnectClient() {
        DnsLedger.clear();
        CommandClient cl = client;
        client = null;
        clientConnecting = false;
        clientGen++; // 旧 client 的一切晚到回调从此失效
        if (cl != null) {
            new Thread(() -> {
                try { cl.disconnect(); } catch (Throwable ignored) { }
            }, "command-client-close").start();
        }
    }

    private static boolean isCurrentGen(int gen) {
        synchronized (Box.class) { return gen == clientGen; }
    }

    static boolean selectOutbound(String group, String tag) {
        CommandClient cl;
        synchronized (Box.class) { cl = client; }
        if (cl == null) return false;
        // 乐观更新：选中态立即生效，不被每秒 snapshot 旧状态覆盖；
        // 内核 writeGroups 回推后以真值为准。
        groupSelected.put(group, tag);
        notifyChanged();
        new Thread(() -> {
            try {
                cl.selectOutbound(group, tag);
                groupSelected.put(group, tag);
                // 自动关闭旧连接（隐藏逻辑默认开，无开关）：切换节点后
                // 旧连接继续走旧节点会让改动不生效，关掉让应用重连
                // 立刻走新节点。自动选择内部切换不走这里，不误断。
                try {
                    cl.closeConnections();
                    appendLog("connections closed after outbound switch");
                } catch (Throwable ignored) { }
                notifyChanged();
            } catch (Throwable e) {
                appendLog("select outbound failed: " + e.getMessage());
                lastError = e.getMessage();
                notifyChanged();
            }
        }, "select-outbound").start();
        return true;
    }

    static boolean clientReady() {
        if (!App.kernelProcess) return mirrorClientReady;
        synchronized (Box.class) { return client != null; }
    }

    /**
     * 代理延迟整轮测速。
     *
     * 内核语义（daemon.StartedService.URLTest）：cl.urlTest(tag)
     * 立即返回、内核另起 goroutine 真测（拨号+TLS+HEAD 测速
     * 地址，TCPTimeout 15 秒），结果经 writeGroups 异步回推，
     * 失败则删历史（回推 delay=0，与未测不可分）。旧版只等
     * 800ms 就记超时：直连 DIRECT 测得快有真值，代理节点
     * 全被误杀成超时，隐藏超时一开整组只剩选中+DIRECT。
     *
     * 修法：只测真节点+direct（组 tag 不测，避免整组批测与
     * 单测叠加）；每波至多 10 个（同内核批测并发），等本波
     * 真结果回填或波次上限 6 秒才记超时；已有真值测速中
     * 保留旧值不闪「测速中」；dispatch 本身报错记 -3 测速
     * 失败，与节点真超时 -1 分清；新一轮使旧轮失效。
     * items 为 [tag,type] 对。
     *
     * 大节点量（唯一节点 &gt;200）分批：窗口 6/stagger 50ms/
     * 等 8 秒/重试 1 全部不变（数值准确性优先），只改顺序——
     * planTest 优先子集（选中路径+收藏+上次最低 100）先测，
     * 优先子集测完先重选自动组（不等全量），其余按原序滚动
     * 补测、补完再重选一次。滚动轮不许被 3 分钟自动轮取代
     * （取代即从优先子集重测、尾部永远测不到），进度 90 秒
     * 没推进才视为旧轮已死、允许自动轮接管；手动点按明确
     * 重开一轮不在此限。未轮到的
     * 节点不写 -1/-2，旧值保留；-2 只给已派发的在测节点。
     * ≤200 与旧版完全一致（只选中提前、其余原序、全测）。
     */
    /** 手动测速入口（MainActivity）：大批量滚动中点按=明确
     *  重开一轮（进度重置、优先子集先测），不并入旧轮。 */
    static boolean urlTestAll(java.util.Collection<String[]> items) {
        return urlTestAllInternal(items, false);
    }

    private static boolean urlTestAllInternal(
            java.util.Collection<String[]> items, boolean fromAuto) {
        CommandClient cl;
        synchronized (Box.class) { cl = client; }
        if (cl == null) {
            appendLog("url test: command client not connected");
            return false;
        }
        java.util.Set<String> unique =
                new java.util.LinkedHashSet<>();
        java.util.Set<String> urltestGroups =
                new java.util.LinkedHashSet<>();
        java.util.Map<String, java.util.List<String>> autoSelectors =
                new java.util.LinkedHashMap<>();
        java.util.Map<String, java.util.List<String>> fallbackGroups =
                new java.util.LinkedHashMap<>();
        java.util.Set<String> directTags =
                new java.util.LinkedHashSet<>();
        for (String[] item : items) {
            if (item == null || item.length < 2) continue;
            String tag = item[0], type = item[1];
            if (tag == null || tag.isEmpty()) continue;
            if ("urltest".equals(type)) {
                urltestGroups.add(tag);
                continue;
            }
            if ("auto".equals(type) || "fallback".equals(type)) {
                // 壳管理组：auto 整轮后选成员内最低；
                // fallback 当前失效切成员序下一个可用。
                java.util.List<String> members = new ArrayList<>();
                for (int i = 2; i < item.length; i++) {
                    members.add(item[i]);
                }
                if ("auto".equals(type)) {
                    autoSelectors.put(tag, members);
                } else {
                    fallbackGroups.put(tag, members);
                }
                continue;
            }
            if ("selector".equals(type)
                    || "block".equals(type) || "dns".equals(type)) {
                continue;
            }
            // DIRECT 不混进代理节点并发窗：真机 766ms 虚高，
            // 单独顺序测两次取低，查清真直连慢还是测量污染。
            if ("direct".equals(type)) {
                directTags.add(tag);
                continue;
            }
            unique.add(tag);
        }
        if (unique.isEmpty() && directTags.isEmpty()) return false;
        final java.util.List<String> allNodes =
                new ArrayList<>(unique);
        final java.util.List<String> all =
                new ArrayList<>(unique);
        all.addAll(directTags);
        final boolean large =
                allNodes.size() > TEST_BATCH_THRESHOLD;
        // 自动轮撞上大批量滚动补测且进度在推进：并入本轮，
        // 不取代（取代即尾部永远测不到）；手动点按不在此列。
        // 先粗查免白算计划序，claim 时锁内再查一次防竞态。
        if (large && fromAuto && proxyTesting
                && System.currentTimeMillis()
                        - testProgressAdvancedAt < 90000) {
            appendLog("url test: auto round merged into running"
                    + " done=" + testProgressDone
                    + " total=" + testProgressTotal);
            return true;
        }
        // 优先测当前选中路径节点，开页先有真值
        java.util.Set<String> selectedTags =
                new java.util.HashSet<>(groupSelected.values());
        final int priorityCount;
        final java.util.Set<String> priorityTags;
        if (large) {
            TestPlan plan = planTest(allNodes, selectedTags,
                    favoriteTagsOrEmpty(),
                    new java.util.HashMap<>(delays),
                    TEST_PRIORITY_LOWEST);
            allNodes.clear();
            allNodes.addAll(plan.order);
            priorityCount = plan.priorityCount;
            priorityTags = new java.util.HashSet<>(
                    plan.order.subList(0, priorityCount));
        } else {
            allNodes.sort((a, b) -> Boolean.compare(
                    !selectedTags.contains(a),
                    !selectedTags.contains(b)));
            priorityCount = 0;
            priorityTags = Collections.emptySet();
        }
        final int gen;
        final int progressToken;
        synchronized (Box.class) {
            if (large && fromAuto && proxyTesting
                    && System.currentTimeMillis()
                            - testProgressAdvancedAt < 90000) {
                // 粗查后刚有大轮开测：自动轮并入，不取代
                return true;
            }
            gen = proxyGen.incrementAndGet();
            progressToken = beginTestProgress(
                    TEST_PROGRESS_PROXY, all.size());
            delayKind = "proxy";
            proxyTesting = true;
        }
        notifyChanged();
        new Thread(() -> {
            long roundStart = System.currentTimeMillis();
            // 与 FlClash 同口径：并发 16、单节点超时 8 秒、
            // 单次 HEAD 经代理（gstatic generate_204）。
            // 大批量滚动补测仍窗口 6 防挤爆上行。
            final int window = large ? 6 : 16;
            final long nodeWaitMs = 8000;
            java.util.Map<String, Long> inflight =
                    new java.util.LinkedHashMap<>();
            java.util.Map<String, Integer> attempts =
                    new java.util.HashMap<>();
            java.util.Set<String> done = new java.util.HashSet<>();
            java.util.List<String> queue = new ArrayList<>(allNodes);
            // 大批量：优先子集还剩几个没出最终结果；测完先重选
            int remainingPriority = priorityCount;
            boolean earlyReselected = false;
            int lastSavedDone = 0;
            while (done.size() < allNodes.size()) {
                if (gen != proxyGen.get()) return;
                while (!queue.isEmpty()
                        && inflight.size() < window) {
                    String tag = queue.remove(0);
                    Integer old = delays.get(tag);
                    if (old == null || old <= 0) {
                        delays.put(tag, -2);
                    }
                    try {
                        long dispatchAt = System.currentTimeMillis();
                        cl.urlTest(tag);
                        inflight.put(tag, dispatchAt);
                        attempts.merge(tag, 1, Integer::sum);
                    } catch (Throwable e) {
                        delays.put(tag, -3);
                        done.add(tag);
                        advanceTestProgress(progressToken);
                        if (priorityTags.contains(tag)) {
                            remainingPriority--;
                        }
                        appendLog("url test dispatch failed: "
                                + e.getMessage());
                    }
                }
                notifyChanged();
                try { Thread.sleep(100); }
                catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                java.util.Iterator<java.util.Map.Entry<String, Long>>
                        it = inflight.entrySet().iterator();
                while (it.hasNext()) {
                    java.util.Map.Entry<String, Long> e = it.next();
                    String tag = e.getKey();
                    long dispatchAt = e.getValue();
                    Integer v = delays.get(tag);
                    Long upd = delayUpdatedAt.get(tag);
                    Long zero = delayZeroAt.get(tag);
                    // 本轮真结果：回推时刻晚于派发时刻。
                    boolean fresh = v != null && v > 0
                            && upd != null && upd > dispatchAt;
                    // 内核测失败删历史回推 delay=0：派发后
                    // 500ms 外的 0 视为本轮确认失败，不等满。
                    boolean failedNow = zero != null
                            && zero > dispatchAt + 500
                            && (upd == null || zero > upd);
                    if (fresh) {
                        done.add(tag);
                        advanceTestProgress(progressToken);
                        if (priorityTags.contains(tag)) {
                            remainingPriority--;
                        }
                        it.remove();
                    } else if (failedNow
                            || now - dispatchAt > nodeWaitMs) {
                        it.remove();
                        // 单次采样与 FlClash 一致，不重试取低
                        if (false) {
                        } else {
                            if (v == null || v == -2) {
                                delays.put(tag, -1);
                            }
                            done.add(tag);
                            advanceTestProgress(progressToken);
                            if (priorityTags.contains(tag)) {
                                remainingPriority--;
                            }
                        }
                    }
                }
                // 大批量优先子集测完：先用子集结果重选自动组，
                // 不等全量滚动补测；补完收尾再重选一次。
                if (large && !earlyReselected
                        && priorityCount > 0
                        && priorityCount < allNodes.size()
                        && remainingPriority <= 0
                        && done.size() < allNodes.size()) {
                    earlyReselected = true;
                    if (gen != proxyGen.get()) return;
                    int minPriority = Integer.MAX_VALUE;
                    for (String t : priorityTags) {
                        Integer v = delays.get(t);
                        if (v != null && v > 0 && v < minPriority) {
                            minPriority = v;
                        }
                    }
                    reselectAuto(cl, autoSelectors, allNodes,
                            priorityTags, minPriority, true);
                    if (appContext != null) {
                        Prefs.saveDelayCache(appContext, delays);
                    }
                    lastSavedDone = done.size();
                    notifyChanged();
                }
                // 滚动补测中途落盘延迟缓存：进程被杀不丢已测真值
                if (large && appContext != null
                        && done.size() - lastSavedDone >= 500) {
                    lastSavedDone = done.size();
                    Prefs.saveDelayCache(appContext, delays);
                }
            }
            if (gen != proxyGen.get()) return;
            // DIRECT 单独顺序单次测：不与代理节点并发抢
            // 上行/DNS，766ms 若仍高就是真直连到测速地址慢，
            // 不是并发污染；不凑假值。
            for (String directTag : directTags) {
                Integer best = null;
                for (int attempt = 0; attempt < 1; attempt++) {
                    if (gen != proxyGen.get()) return;
                    Integer old = delays.get(directTag);
                    if ((old == null || old <= 0) && best == null) {
                        delays.put(directTag, -2);
                    }
                    long dispatchAt = System.currentTimeMillis();
                    try {
                        cl.urlTest(directTag);
                    } catch (Throwable e) {
                        // 直连测速地址不通≠直连坏，不标失败
                        if (best == null) delays.remove(directTag);
                        break;
                    }
                    long deadline = dispatchAt + 8000;
                    while (System.currentTimeMillis() < deadline) {
                        if (gen != proxyGen.get()) return;
                        Integer v = delays.get(directTag);
                        Long upd = delayUpdatedAt.get(directTag);
                        Long zero = delayZeroAt.get(directTag);
                        if (v != null && v > 0 && upd != null
                                && upd > dispatchAt) {
                            if (best == null || v < best) best = v;
                            break;
                        }
                        if (zero != null && zero > dispatchAt + 500
                                && (upd == null || zero > upd)) {
                            break;
                        }
                        try { Thread.sleep(100); }
                        catch (InterruptedException e) { return; }
                    }
                    if (best != null) delays.put(directTag, best);
                }
                if (best == null) {
                    Integer v = delays.get(directTag);
                    if (v == null || v <= 0) {
                        delays.remove(directTag);
                    }
                }
                advanceTestProgress(progressToken);
                appendLog("direct-delay=" + delays.get(directTag)
                        + " method=sequential-resample");
                notifyChanged();
            }
            if (gen != proxyGen.get()) return;
            // 自动选择重选：组测速要测全部成员，46 节点远超
            // 旧版等 5 秒就记日志走人，组停在旧节点（香港
            // 186 在场自动停 466）。派发后轮询等选中变化，
            // 上限 20 秒，日志记最终选中与其延迟/全场最低。
            // 内核语义：单节点 urlTest 只存历史，不触发组重选；
            // 组 urlTest 才 performUpdateCheck，但组正在 checking
            // 时派发是 no-op。旧版只等“选中变化”就走，变到非
            // 最低也提前结束（自动 510、Japan 52 在场）。改等
            // 选中延迟 <= 全场最低 + tolerance(50)，每 8 秒
            // 重派一次覆盖 checking no-op，上限 25 秒。
            int minDelay = Integer.MAX_VALUE;
            for (String t : allNodes) {
                Integer v = delays.get(t);
                if (v != null && v > 0 && v < minDelay) minDelay = v;
            }
            // 托管自动选择（selector）：整轮真值确定后壳直接
            // CommandClient 选最低写进自动组。内核 urltest 组
            // 不能被指定选中、组批测 checking 时派发 no-op，
            // 真机停 270ms 而 116ms 在场；selector 路径可证明。
            // 只改自动组内部，入口手动选择不被抢。大批量补测
            // 完成后再重选一次（优先子集先行重选在主队列里）。
            reselectAuto(cl, autoSelectors, allNodes, null,
                    minDelay, false);
            // 故障转移：当前成员确认超时/失败才切成员序下一个
            // 可用（真值>0）；当前可用或全场无真值不乱切。
            for (java.util.Map.Entry<String,
                    java.util.List<String>> e
                    : fallbackGroups.entrySet()) {
                String g = e.getKey();
                String current = groupSelected.get(g);
                Integer curDelay = current == null
                        ? null : delays.get(current);
                if (curDelay != null && curDelay > 0) continue;
                String pick = null;
                for (String m : e.getValue()) {
                    Integer v = delays.get(m);
                    if (v != null && v > 0) { pick = m; break; }
                }
                if (pick == null || pick.equals(current)) continue;
                try {
                    cl.selectOutbound(g, pick);
                    groupSelected.put(g, pick);
                    if (appContext != null) {
                        Store.ConfigMeta meta =
                                Store.selected(appContext);
                        if (meta != null && !meta.rawMode) {
                            Prefs.setManagedDefault(appContext,
                                    meta.id, g, pick);
                        }
                    }
                    appendLog("fallback switched group=" + g);
                } catch (Throwable ex) {
                    appendLog("fallback select failed: "
                            + ex.getMessage());
                }
                notifyChanged();
            }
            if (!urltestGroups.isEmpty()) {
                long deadline = System.currentTimeMillis() + 25000;
                long nextDispatch = 0;
                while (System.currentTimeMillis() < deadline) {
                    if (gen != proxyGen.get()) return;
                    boolean allLowest = true;
                    for (String g : urltestGroups) {
                        String sel = groupSelected.get(g);
                        Integer selDelay = sel == null
                                ? null : delays.get(sel);
                        if (minDelay != Integer.MAX_VALUE
                                && (selDelay == null || selDelay <= 0
                                        || selDelay > minDelay + 50)) {
                            allLowest = false;
                        }
                    }
                    if (allLowest) break;
                    long now = System.currentTimeMillis();
                    if (now >= nextDispatch) {
                        for (String g : urltestGroups) {
                            try { cl.urlTest(g); }
                            catch (Throwable ignored) { }
                        }
                        nextDispatch = now + 8000;
                    }
                    try { Thread.sleep(500); }
                    catch (InterruptedException ignored) { }
                }
                // 组批测可能刷新成员历史：最低值按最新真值重算
                minDelay = Integer.MAX_VALUE;
                for (String t : allNodes) {
                    Integer v = delays.get(t);
                    if (v != null && v > 0 && v < minDelay) {
                        minDelay = v;
                    }
                }
                for (String g : urltestGroups) {
                    String sel = groupSelected.get(g);
                    Integer selDelay = sel == null
                            ? null : delays.get(sel);
                    appendLog("urltest group re-evaluated"
                            + " selected-delay=" + selDelay
                            + " min-delay="
                            + (minDelay == Integer.MAX_VALUE
                                    ? -1 : minDelay));
                }
            }
            if (gen != proxyGen.get()) return;
            proxyTesting = false;
            int ok = 0, timeout = 0, failed = 0;
            java.util.List<Integer> values = new ArrayList<>();
            for (String t : all) {
                Integer v = delays.get(t);
                if (v != null && v > 0) {
                    ok++;
                    if (!directTags.contains(t)) values.add(v);
                } else if (v != null && v == -3) failed++;
                else timeout++;
            }
            values.sort(Integer::compare);
            int min = values.isEmpty() ? -1 : values.get(0);
            int median = values.isEmpty() ? -1
                    : values.get(values.size() / 2);
            int total = all.size();
            delayAnomaly = isDelayAnomaly(total, timeout + failed);
            step("url-test-done total=" + total + " ok=" + ok
                    + " timeout=" + timeout + " failed=" + failed
                    + " anomaly=" + delayAnomaly + " ms="
                    + (System.currentTimeMillis() - roundStart)
                    + " method=libbox-HEAD window=6 stagger=50ms"
                    + " wait=8s retry=1 resample=key"
                    + (large ? " batch=priority priority="
                            + priorityCount : "")
                    + " min=" + min + " median=" + median
                    + " " + NodeDns.lastStats().line()
                    + " " + NodeDns.failureCountsLine());
            if (appContext != null) {
                Prefs.saveDelayCache(appContext, delays);
            }
            notifyChanged();
        }, "url-test-round").start();
        return true;
    }

    /**
     * 自动组重选（整轮收尾与大批量优先子集先行共用同一份，
     * 不许两套逻辑）：restriction 非空=只在优先子集成员里选，
     * 未补测节点不许凭陈旧低值胜出，该组在子集里无成员则
     * 跳过等收尾；restriction 空=全成员（旧版收尾语义，
     * 成员过滤为空时回退全场）。只改自动组内部，入口手动
     * 选择不被抢；选中变化同步托管默认，重启不丢。
     */
    private static void reselectAuto(
            CommandClient cl,
            java.util.Map<String, java.util.List<String>>
                    autoSelectors,
            java.util.List<String> allNodes,
            java.util.Set<String> restriction,
            int minDelay, boolean priorityPhase) {
        java.util.Set<String> nodeSet =
                new java.util.HashSet<>(allNodes);
        for (java.util.Map.Entry<String,
                java.util.List<String>> e
                : autoSelectors.entrySet()) {
            String g = e.getKey();
            String current = groupSelected.get(g);
            java.util.List<String> memberNodes = new ArrayList<>();
            for (String m : e.getValue()) {
                if (nodeSet.contains(m)
                        && (restriction == null
                                || restriction.contains(m))) {
                    memberNodes.add(m);
                }
            }
            if (memberNodes.isEmpty()) {
                if (restriction != null) continue;
                memberNodes = allNodes;
            }
            String pick = pickAutoNode(current, memberNodes, delays);
            if (pick != null && !pick.equals(current)) {
                try {
                    cl.selectOutbound(g, pick);
                    groupSelected.put(g, pick);
                    if (appContext != null) {
                        Store.ConfigMeta meta =
                                Store.selected(appContext);
                        if (meta != null && !meta.rawMode) {
                            Prefs.setManagedDefault(appContext,
                                    meta.id, g, pick);
                        }
                    }
                    current = pick;
                } catch (Throwable ex) {
                    appendLog("auto select failed: "
                            + ex.getMessage());
                }
            }
            // 自动落点落盘（v0.85）：没换也记上次落点，
            // 冷启动/切回自动先显示它，不空选。
            if (current != null && !current.isEmpty()
                    && appContext != null) {
                Store.ConfigMeta meta =
                        Store.selected(appContext);
                if (meta != null && !meta.rawMode) {
                    Prefs.setManagedDefault(appContext,
                            meta.id, g, current);
                }
            }
            Integer selDelay = current == null
                    ? null : delays.get(current);
            appendLog("auto re-evaluated"
                    + (priorityPhase ? " priority" : "")
                    + " selected-delay=" + selDelay
                    + " min-delay="
                    + (minDelay == Integer.MAX_VALUE
                            ? -1 : minDelay));
            notifyChanged();
        }
    }

    /**
     * 自动选择落点（纯逻辑，样本断言同一份）：全场最低真值
     * 节点；当前节点真值在最低 + tolerance(50) 内不乱跳
     * 返回 null；当前超时/失败/无真值或超出 tolerance 返回
     * 最低节点；全场无真值返回 null 不瞎选。
     */
    static String pickAutoNode(String current,
                               java.util.List<String> nodes,
                               java.util.Map<String, Integer> delayMap) {
        String minTag = null;
        int min = Integer.MAX_VALUE;
        for (String t : nodes) {
            Integer v = delayMap.get(t);
            if (v != null && v > 0 && v < min) {
                min = v;
                minTag = t;
            }
        }
        if (minTag == null) return null;
        if (current != null && nodes.contains(current)) {
            Integer cur = delayMap.get(current);
            if (cur != null && cur > 0 && cur <= min + 50) {
                return null;
            }
        }
        return minTag;
    }

    /** 测速链异常防呆：已确认超时+失败占比过半判定测速链
     *  异常（样本断言用同一逻辑）。 */
    static boolean isDelayAnomaly(int total, int bad) {
        // 全军覆没才算测速链路异常；有真值时隐藏照常生效
        return total >= 4 && bad == total;
    }

    /**
     * 独立测速：未连接也能测。从配置节点 server/port 逐个 TCP
     * 连接计时（自适应并发至多 24、超时 3 秒真报错记 -1），不依赖 VPN/内核。
     * 已连接时走 libbox urlTest 代理延迟，两者文案分开不混标。
     *
     * 大节点量（唯一 tag &gt;200）分批：按 planTest 优先序
     * （选中路径+收藏+上次最低 100，其余原序）入队，24 并发
     * 滚动执行，重复 tag 只测首次；去掉 30 秒一刀切截止，
     * 改总时长上限 10 分钟——到顶停轮、进度冻结保留
     * done&lt;total，未测节点保留旧值/空、不写假超时，
     * 统计只算真测过的。排队/未测不写任何标记，只有真测完
     * 才写结果。≤200 与旧版完全一致（原行原序含重复行、
     * 30 秒截止、统计口径不变）。未连接无自动组可重选，
     * 优先序只保证有用结果先到。
     */
    static boolean tcpTest(String content) {
        java.util.List<String[]> parsed = Store.parseNodes(content);
        if (parsed.isEmpty()) return false;
        java.util.Map<String, String[]> firstByTag =
                new java.util.LinkedHashMap<>();
        for (String[] node : parsed) {
            firstByTag.putIfAbsent(node[0], node);
        }
        final boolean large =
                firstByTag.size() > TEST_BATCH_THRESHOLD;
        final java.util.List<String[]> nodes;
        final int priorityCount;
        if (large) {
            TestPlan plan = planTest(
                    new ArrayList<>(firstByTag.keySet()),
                    new java.util.HashSet<>(groupSelected.values()),
                    favoriteTagsOrEmpty(),
                    new java.util.HashMap<>(delays),
                    TEST_PRIORITY_LOWEST);
            nodes = new ArrayList<>();
            for (String tag : plan.order) {
                nodes.add(firstByTag.get(tag));
            }
            priorityCount = plan.priorityCount;
        } else {
            nodes = parsed;
            priorityCount = 0;
        }
        // 新一轮直接覆盖旧轮：旧池 shutdownNow、代次失效不回写。
        // 代次递增+旧池关闭+新池创建放同一同步块：并发调用时
        // tcpPool 不会被旧轮协调线程事后覆盖成已关闭的池。
        // 自适应并发：节点多时 24 并行（46 节点约两波），上限防
        // fd/电量失控；逐个回填、通知节流 150ms 不刷爆快照
        final int gen;
        final int progressToken;
        final java.util.concurrent.ExecutorService pool;
        synchronized (Box.class) {
            gen = tcpGen.incrementAndGet();
            java.util.concurrent.ExecutorService oldPool = tcpPool;
            if (oldPool != null) oldPool.shutdownNow();
            int threads = Math.min(24, Math.max(8, nodes.size()));
            pool = java.util.concurrent.Executors
                    .newFixedThreadPool(threads);
            tcpPool = pool;
            progressToken = beginTestProgress(
                    TEST_PROGRESS_TCP, nodes.size());
            tcpTesting = true;
            delayKind = "tcp";
        }
        notifyChanged();
        new Thread(() -> {
            java.util.concurrent.atomic.AtomicLong lastNotify =
                    new java.util.concurrent.atomic.AtomicLong();
            java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(nodes.size());
            // 本轮真测过的 tag（大批量统计/异常判定只算这些，
            // 未轮到的旧值不许冒充本轮结果）
            java.util.Set<String> testedTags =
                    java.util.concurrent.ConcurrentHashMap.newKeySet();
            java.util.concurrent.atomic.AtomicInteger completed =
                    new java.util.concurrent.atomic.AtomicInteger();
            for (String[] node : nodes) {
                boolean submitted = tryExecute(pool, () -> {
                    long start = System.currentTimeMillis();
                    int delay = -1;
                    java.net.Socket socket = new java.net.Socket();
                    try {
                        socket.connect(new java.net.InetSocketAddress(
                                node[1], Integer.parseInt(node[2])), 3000);
                        delay = (int) Math.max(1,
                                System.currentTimeMillis() - start);
                    } catch (java.net.SocketTimeoutException e) {
                        delay = -1; // 真连接超时
                    } catch (Exception e) {
                        delay = -3; // 测速失败（拒绝/解析等），非超时
                        appendLog("tcp test failed: "
                                + e.getClass().getSimpleName());
                    } finally {
                        try { socket.close(); } catch (Exception ignored) { }
                    }
                    if (gen == tcpGen.get()) {
                        delays.put(node[0], delay);
                        testedTags.add(node[0]);
                        advanceTestProgress(progressToken);
                        // 滚动补测中途落盘：进程被杀不丢已测真值
                        if (large
                                && completed.incrementAndGet() % 500 == 0
                                && appContext != null) {
                            Prefs.saveDelayCache(appContext, delays);
                        }
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - lastNotify.get() >= 150
                                && lastNotify.compareAndSet(
                                        lastNotify.get(), nowMs)) {
                            notifyChanged();
                        }
                    }
                    latch.countDown();
                });
                // 池已被新一轮 shutdown：任务丢弃并补 countDown，
                // 旧轮协调线程尽快退出，不抛异常、不干等满 30 秒
                if (!submitted) latch.countDown();
            }
            // 分段等：被新一轮覆盖后立即退出（排队任务已被
            // shutdownNow 清掉，latch 永远凑不齐，不能死等）。
            // 小批量 30 秒截止不变；大批量滚动补测到 10 分钟
            // 总时长上限才停，不一刀切截断尾部。
            long waitDeadline = System.currentTimeMillis()
                    + (large ? TCP_LARGE_DEADLINE_MS : 30000);
            try {
                while (gen == tcpGen.get()
                        && System.currentTimeMillis() < waitDeadline
                        && !latch.await(200,
                                java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    // 继续等本轮任务收尾
                }
            } catch (InterruptedException ignored) { }
            boolean capped = large && gen == tcpGen.get()
                    && latch.getCount() > 0;
            pool.shutdownNow();
            if (capped) {
                // 到上限：失效代次+冻结进度，迟到任务不回写、
                // 不推进度；未测节点保留旧值/空，不写假超时。
                synchronized (Box.class) {
                    if (gen == tcpGen.get()) {
                        tcpGen.incrementAndGet();
                    }
                }
                freezeTestProgress(progressToken);
            }
            synchronized (Box.class) {
                if (!capped && gen != tcpGen.get()) return;
                // 到上限后已有新轮接管：不许 clobber 新轮状态
                if (capped && tcpGen.get() != gen + 1) return;
                tcpTesting = false;
            }
            if (capped
                    ? !isTestProgressFrozenAt(progressToken)
                    : !isTestProgressCurrent(progressToken)) {
                notifyChanged();
                return;
            }
            int ok = 0, timeout = 0, failed = 0;
            java.util.Collection<String> statTags;
            if (large) {
                statTags = new ArrayList<>(testedTags);
            } else {
                java.util.Set<String> seen =
                        new java.util.HashSet<>();
                for (String[] node : nodes) seen.add(node[0]);
                statTags = seen;
            }
            for (String tag : statTags) {
                Integer v = delays.get(tag);
                if (v != null && v > 0) ok++;
                else if (v != null && v == -3) failed++;
                else timeout++;
            }
            delayAnomaly = isDelayAnomaly(
                    statTags.size(), timeout + failed);
            step("tcp-test-done total=" + statTags.size()
                    + " ok=" + ok
                    + " timeout=" + timeout + " failed=" + failed
                    + " anomaly=" + delayAnomaly
                    + (large ? " planned=" + nodes.size()
                            + " priority=" + priorityCount
                            + " capped=" + capped
                            + " batch=priority" : ""));
            if (appContext != null) {
                Prefs.saveDelayCache(appContext, delays);
            }
            notifyChanged();
        }, "tcp-test").start();
        return true;
    }

    static void clearLogsRemote() {
        CommandClient cl;
        synchronized (Box.class) { cl = client; }
        if (cl == null) return;
        new Thread(() -> {
            try { cl.clearLogs(); } catch (Throwable ignored) { }
        }, "clear-logs").start();
    }

    private static final class HandlerImpl implements CommandClientHandler {
        private final int gen;

        HandlerImpl(int gen) { this.gen = gen; }

        /** 只有当前代次订阅的回调生效；旧 client 晚到回调一律丢弃，
         *  日志/状态/分组/连接都不会双份投递。 */
        private boolean current() { return isCurrentGen(gen); }

        @Override public void connected() {
            if (!current()) return;
            step("command-client-connected");
            notifyChanged();
        }

        @Override public void disconnected(String message) {
            synchronized (Box.class) {
                if (gen != clientGen) return; // 旧 client，不许动新 client
                client = null;
                clientConnecting = false;
            }
            notifyChanged();
            // 运行中 command 连接断了自动重连，速率/分组不冻结
            if ((state == STARTED || state == STARTING) && appContext != null) {
                main.postDelayed(() -> {
                    if (state == STARTED || state == STARTING) {
                        connectClient(appContext);
                    }
                }, 1000);
            }
        }

        @Override public void setDefaultLogLevel(int level) { }

        @Override public void clearLogs() {
            if (!current()) return;
            clearLogsLocal();
            notifyChanged();
        }

        @Override public void writeLogs(LogIterator messageList) {
            if (!current()) return;
            try {
                if (messageList == null) return;
                List<String> batch = new ArrayList<>();
                while (messageList.hasNext()) {
                    LogEntry e = messageList.next();
                    if (e != null && e.getMessage() != null) {
                        batch.add(e.getMessage());
                    }
                }
                // 收集期间可能已被新代次取代，落盘前再确认一次
                if (current()) {
                    appendLogs(batch);
                    for (String line : batch) {
                        DnsLedger.ingest("sing-box", line);
                    }
                }
            } catch (Throwable ignored) { }
            notifyChanged();
        }

        @Override public void writeStatus(StatusMessage message) {
            if (!current() || message == null) return;
            // 计数器重置时差分可为负，源头钳 0，UI/波形/通知都不见负速率
            uplink = Math.max(0, message.getUplink());
            downlink = Math.max(0, message.getDownlink());
            uplinkTotal = Math.max(uplinkTotal,
                    uplinkTotalOffset + message.getUplinkTotal());
            downlinkTotal = Math.max(downlinkTotal,
                    downlinkTotalOffset + message.getDownlinkTotal());
            connectionsIn = message.getConnectionsIn();
            connectionsOut = message.getConnectionsOut();
            memory = message.getMemory();
            goroutines = message.getGoroutines();
            notifyChanged();
        }

        @Override public void writeGroups(OutboundGroupIterator message) {
            if (!current()) return;
            try {
                if (message == null) return;
                while (message.hasNext()) {
                    OutboundGroup g = message.next();
                    if (g == null) continue;
                    if (g.getTag() != null && g.getSelected() != null) {
                        groupSelected.put(g.getTag(), g.getSelected());
                    }
                    OutboundGroupItemIterator items = g.getItems();
                    while (items != null && items.hasNext()) {
                        OutboundGroupItem item = items.next();
                        if (item == null || item.getTag() == null) continue;
                        long delay = item.getURLTestDelay();
                        if (delay > 0) {
                            delays.put(item.getTag(), (int) delay);
                            delayUpdatedAt.put(item.getTag(),
                                    System.currentTimeMillis());
                            delayKind = "proxy";
                        } else {
                            delayZeroAt.put(item.getTag(),
                                    System.currentTimeMillis());
                        }
                    }
                }
            } catch (Throwable ignored) { }
            notifyChanged();
        }

        @Override public void writeOutbounds(OutboundGroupItemIterator message) { }

        @Override public void initializeClashMode(StringIterator modeList,
                                                  String currentMode) { }

        @Override public void updateClashMode(String newMode) { }

        @Override public void writeConnectionEvents(ConnectionEvents events) {
            if (!current()) return;
            try {
                if (events == null) return;
                synchronized (connMap) {
                    if (events.getReset()) {
                        connMap.clear();
                        connTraffic.clear();
                        connLastActive.clear();
                        connClosedAt.clear();
                    }
                    long now = System.currentTimeMillis();
                    // 关闭超 60 秒的连接清掉，活动页只留近期已断开
                    connClosedAt.entrySet().removeIf(e -> {
                        if (now - e.getValue() > 60_000) {
                            connMap.remove(e.getKey());
                            connTraffic.remove(e.getKey());
                            connLastActive.remove(e.getKey());
                            return true;
                        }
                        return false;
                    });
                    ConnectionEventIterator it = events.iterator();
                    while (it != null && it.hasNext()) {
                        ConnectionEvent ev = it.next();
                        if (ev == null) continue;
                        Connection conn = ev.getConnection();
                        long type = ev.getType();
                        if (type == Libbox.ConnectionEventClosed) {
                            if (conn != null) connMap.put(ev.getID(), conn);
                            long closedAt = ev.getClosedAt();
                            connClosedAt.put(ev.getID(),
                                    closedAt > 0 ? closedAt : now);
                        } else if (type == Libbox.ConnectionEventUpdate) {
                            AtomicLongArray t = connTraffic.computeIfAbsent(
                                    ev.getID(), k -> new AtomicLongArray(2));
                            t.addAndGet(0, ev.getUplinkDelta());
                            t.addAndGet(1, ev.getDownlinkDelta());
                            if (ev.getUplinkDelta() > 0
                                    || ev.getDownlinkDelta() > 0) {
                                connLastActive.put(ev.getID(), now);
                            }
                            if (conn != null
                                    && !connMap.containsKey(ev.getID())) {
                                connMap.put(ev.getID(), conn);
                            }
                        } else if (conn != null) {
                            connMap.put(ev.getID(), conn);
                            connClosedAt.remove(ev.getID());
                            AtomicLongArray t = new AtomicLongArray(2);
                            t.set(0, conn.getUplinkTotal());
                            t.set(1, conn.getDownlinkTotal());
                            connTraffic.put(ev.getID(), t);
                            if (conn.getUplinkTotal() > 0
                                    || conn.getDownlinkTotal() > 0) {
                                connLastActive.put(ev.getID(), now);
                            }
                        }
                    }
                    // 整体替换已发布快照，snapshot 遍历旧引用不受影响
                    connections = new ArrayList<>(connMap.values());
                }
            } catch (Throwable ignored) { }
            notifyChanged();
        }
    }

    static String formatRate(long bps) {
        if (bps < 1024) return bps + " B/s";
        if (bps < 1024 * 1024) return String.format("%.1f KB/s", bps / 1024.0);
        return String.format("%.1f MB/s", bps / 1024.0 / 1024.0);
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) {
            return String.format("%.1f MB", bytes / 1024.0 / 1024.0);
        }
        return String.format("%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0);
    }

    static String formatDuration(long ms) {
        long s = ms / 1000;
        return String.format("%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }
}
