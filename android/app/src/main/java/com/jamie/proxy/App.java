package com.jamie.proxy;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Locale;

import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.SetupOptions;

/** 应用入口：libbox 初始化（只做一次）+ 崩溃日志落盘。 */
public class App extends Application {
    static final long processStartAt = System.currentTimeMillis();
    /** 进程判定：:kernel 进程只跑内核，主进程只跑 UI+壳。 */
    static volatile boolean kernelProcess = false;
    private static volatile boolean libboxReady = false;
    private static String pendingExitDetail = null;
    private static String pendingExitProcess = "";
    private static volatile String libboxError = null;

    /** 版本单一来源：PackageInfo（manifest 由 pubspec 经
     *  build.sh 注入），crash/诊断/关于/通知全读这里，
     *  不许再写死版本号字符串（曾写死 v0.14）。 */
    static String versionName(Context c) {
        try {
            String v = c.getPackageManager()
                    .getPackageInfo(c.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Exception e) {
            return "";
        }
    }

    /** 测试版 flavor 包名后缀 .test，与正式版并存隔离；
     *  运行时一处判定，更新禁用/关于标识/通知名都读它。 */
    static boolean isTestBuild(Context c) {
        return c != null && "com.jamie.prowl.test"
                .equals(c.getPackageName());
    }

    static long versionCode(Context c) {
        try {
            return c.getPackageManager()
                    .getPackageInfo(c.getPackageName(), 0)
                    .getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        String proc = "";
        try {
            proc = android.app.Application
                    .getProcessName();
        } catch (Throwable ignored) { }
        kernelProcess = proc != null
                && proc.endsWith(":kernel");
        Box.initLog(this);
        CoreLog.log(this, "-", "startup", "app-create", -1,
                "proc=" + proc);
        CoreLog.init(this);
        installCrashLog();
        if (kernelProcess) {
            // 内核进程不做崩溃导入/退出记录（主进程一处做，
            // 双进程同写 crash.log 必打架）
            return;
        }
        recordLastExit();
        boolean imported = importNativeCrashReports();
        if (!imported && pendingExitDetail != null) {
            appendCrash(this, "exit", pendingExitProcess, pendingExitDetail);
        }
        pendingExitDetail = null;
        // libbox 懒初始化：未连接不加载 Go 运行时，压常驻内存；
        // 连接/校验/导入/订阅更新各入口都先 ensureLibbox。
    }

    /**
     * 原生崩溃（Go panic/SIGSEGV）Java 层拦不住，进程直接没了。
     * 下次启动读系统记录的退出原因，异常退出写入崩溃日志并提示未读。
     */
    private void recordLastExit() {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            if (am == null) return;
            java.util.List<android.app.ApplicationExitInfo> list =
                    am.getHistoricalProcessExitReasons(getPackageName(), 0, 5);
            if (list == null || list.isEmpty()) return;
            android.app.ApplicationExitInfo info = list.get(0);
            long ts = info.getTimestamp();
            long seen = Prefs.sp(this).getLong("lastExitSeen", 0);
            if (ts <= seen) return;
            Prefs.sp(this).edit().putLong("lastExitSeen", ts).apply();
            int reason = info.getReason();
            boolean abnormal =
                    reason == android.app.ApplicationExitInfo.REASON_CRASH
                    || reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
                    || reason == android.app.ApplicationExitInfo.REASON_ANR
                    || reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY
                    || reason == android.app.ApplicationExitInfo.REASON_SIGNALED
                    || reason == android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE;
            if (abnormal) {
                pendingExitProcess = info.getProcessName();
                boolean systemKill =
                        reason == android.app.ApplicationExitInfo.REASON_SIGNALED
                        || reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY;
                pendingExitDetail = (systemKill
                        ? "系统杀进程，非应用崩溃；配置未丢，"
                                + "重开会按上次开关状态恢复。\n"
                        : "")
                        + "reason=" + reason + " status=" + info.getStatus()
                        + " importance=" + info.getImportance()
                        + " description=" + info.getDescription();
                Box.appendLog("last process exit: reason=" + reason
                        + " status=" + info.getStatus()
                        + " " + info.getDescription());
            }
        } catch (Throwable ignored) { }
    }

    /**
     * libbox 把 Go panic 堆栈写到 working/CrashReport-proxy.log，
     * 下次 Setup 时归档到 working/crash_reports 下 go.log。
     * 启动时（Setup 之前）把没看过的原生崩溃报告并进 crash.log，
     * 数据页崩溃日志直接能看能复制，不用凭空猜。
     */
    private boolean importNativeCrashReports() {
        boolean imported = false;
        try {
            File working = new File(getFilesDir(), "working");
            java.util.List<File> candidates = new java.util.ArrayList<>();
            candidates.add(new File(working, "CrashReport-proxy.log"));
            candidates.add(new File(working, "CrashReport-proxy.log.old"));
            File reports = new File(working, "crash_reports");
            File[] dirs = reports.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    if (d.isDirectory()) candidates.add(new File(d, "go.log"));
                }
            }
            for (File f : candidates) {
                if (!f.exists() || f.length() == 0) continue;
                String key = "nativeCrashSeen:" + f.getAbsolutePath();
                long mark = f.lastModified() * 1000003L + f.length();
                if (Prefs.sp(this).getLong(key, 0) == mark) continue;
                Prefs.sp(this).edit().putLong(key, mark).apply();
                // 流式扫全文摘要（旧版只读尾 64KB，panic 首行被截掉）；
                // 完整原文另存 crash-full.log（最新一份，头部保留有界）。
                CrashLog.Summary sum;
                try (java.io.InputStream in = new java.io.FileInputStream(f);
                     java.io.OutputStream full = new java.io.FileOutputStream(
                             new File(getFilesDir(), "crash-full.log"))) {
                    sum = CrashLog.summarizeStream(in, full);
                }
                String extra = "来源文件=" + f.getName()
                        + (pendingExitDetail != null
                                ? "\n退出=" + pendingExitDetail : "");
                appendCrashRecord(this, sum, extra);
                imported = true;
                Box.appendLog("native crash report imported: " + f.getName()
                        + " " + sum.category);
            }
        } catch (Throwable ignored) { }
        return imported;
    }

    private void installCrashLog() {
        Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                appendCrash(this, "native", t.getName(), sw.toString());
            } catch (Exception ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    /** libbox Setup：base/working/temp 三目录，日志上限 3000 行。 */
    public static synchronized boolean ensureLibbox(Context c) {
        if (libboxReady) return true;
        if (!kernelProcess) {
            // 主进程绝不加载 Go 运行时（三核隔离地基）；
            // 校验类需求走 KernelClient IPC 到内核进程。
            libboxError = "libbox only in kernel process";
            return false;
        }
        try {
            File base = c.getFilesDir();
            File working = new File(base, "working");
            File temp = c.getCacheDir();
            working.mkdirs();
            temp.mkdirs();
            SetupOptions options = new SetupOptions();
            options.setBasePath(base.getAbsolutePath());
            options.setWorkingPath(working.getAbsolutePath());
            options.setTempPath(temp.getAbsolutePath());
            options.setFixAndroidStack(true);
            options.setCommandServerListenPort(0);
            options.setCommandServerSecret("");
            options.setLogMaxLines(3000);
            options.setDebug(false);
            options.setCrashReportSource("Prowl");
            options.setAppVersion(String.valueOf(versionCode(c)));
            options.setAppMarketingVersion(versionName(c));
            Libbox.setup(options);
            try {
                String tag = Locale.getDefault().toLanguageTag();
                Libbox.setLocale(tag);
            } catch (Exception ignored) { }
            libboxReady = true;
            libboxError = null;
            try {
                Prefs.sp(c).edit()
                        .putString("coreVersion", Libbox.version())
                        .apply();
            } catch (Throwable ignored) { }
            return true;
        } catch (Throwable e) {
            libboxError = String.valueOf(e.getMessage());
            Log.e("proxy", "libbox setup failed", e);
            return false;
        }
    }

    /** 崩溃落盘：先摘要再写，最新记录在最前，第一行就是原因。 */
    public static synchronized void appendCrash(Context c, String source,
            String thread, String detail) {
        CrashLog.Summary sum = CrashLog.summarize(source,
                Box.stripAnsi(detail == null ? "" : detail));
        appendCrashRecord(c, sum,
                "来源=" + source + " thread=" + thread);
    }

    static synchronized void appendCrashRecord(Context c,
            CrashLog.Summary sum, String extra) {
        try {
            File f = new File(c.getFilesDir(), "crash.log");
            String stamp = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new java.util.Date());
            StringBuilder rec = new StringBuilder();
            rec.append("---- Prowl ").append(stamp)
                    .append(" v").append(versionName(c)).append(" ----\n");
            rec.append("类别：").append(sum.category).append('\n');
            rec.append("原因：").append(sum.firstLine).append('\n');
            rec.append("阶段：").append(lastStep(c)).append('\n');
            if (extra != null && !extra.isEmpty()) {
                rec.append(extra).append('\n');
            }
            rec.append(Box.stripAnsi(sum.body == null ? "" : sum.body));
            if (!rec.toString().endsWith("\n")) rec.append('\n');
            rec.append('\n');
            String old = "";
            if (f.exists() && f.length() > 0) {
                byte[] buf = new byte[(int) Math.min(f.length(), 128 * 1024)];
                try (java.io.RandomAccessFile raf =
                             new java.io.RandomAccessFile(f, "r")) {
                    raf.readFully(buf);
                }
                old = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
                if (!old.contains("类别：")) {
                    // 旧版整段 dump：移去 crash-full.log，不再占摘要页
                    File full = new File(c.getFilesDir(), "crash-full.log");
                    if (!full.exists()) {
                        try (FileWriter w = new FileWriter(full)) {
                            w.write(old);
                        }
                    }
                    old = "";
                }
            }
            String all = rec + old;
            // 有界：超限从尾部按整条记录丢最旧，永不切掉记录头
            if (all.length() > 128 * 1024) {
                int cut = all.lastIndexOf("\n---- Prowl ", 128 * 1024);
                all = cut > 0 ? all.substring(0, cut + 1)
                        : all.substring(0, 128 * 1024);
            }
            try (FileWriter w = new FileWriter(f)) {
                w.write(all);
            }
        } catch (Exception ignored) { }
    }

    /** 最后阶段面包屑：diag.log 里最后一条 STEP。 */
    private static String lastStep(Context c) {
        try {
            File f = new File(c.getFilesDir(), "diag.log");
            if (!f.exists() || f.length() == 0) return "无";
            int want = (int) Math.min(f.length(), 32 * 1024);
            byte[] buf = new byte[want];
            try (java.io.RandomAccessFile raf =
                         new java.io.RandomAccessFile(f, "r")) {
                raf.seek(f.length() - want);
                raf.readFully(buf);
            }
            String tail = new String(buf,
                    java.nio.charset.StandardCharsets.UTF_8);
            int i = tail.lastIndexOf(" STEP ");
            if (i < 0) return "无";
            int end = tail.indexOf('\n', i);
            return tail.substring(i + 6, end < 0 ? tail.length() : end)
                    .trim();
        } catch (Exception e) {
            return "无";
        }
    }

    public static long crashLogSize(Context c) {
        try {
            File f = new File(c.getFilesDir(), "crash.log");
            return f.exists() ? f.length() : 0;
        } catch (Exception e) { return 0; }
    }

    /** 有未读崩溃：文件大小与上次看过时不同。 */
    public static boolean crashUnread(Context c) {
        long size = crashLogSize(c);
        return size > 0 && size != Prefs.sp(c).getLong("crashSeenSize", 0);
    }

    public static void markCrashSeen(Context c) {
        Prefs.sp(c).edit().putLong("crashSeenSize", crashLogSize(c)).apply();
    }

    /** 崩溃摘要全文（最新在前、文件有界），复制默认复制摘要版。 */
    public static String crashLogTail(Context c) {
        try {
            File f = new File(c.getFilesDir(), "crash.log");
            if (!f.exists() || f.length() == 0) return "";
            byte[] buf = new byte[(int) Math.min(f.length(), 128 * 1024)];
            try (java.io.RandomAccessFile raf =
                         new java.io.RandomAccessFile(f, "r")) {
                raf.readFully(buf);
            }
            return "\n---- crash.log（摘要，完整原文见 crash-full.log）----\n"
                    + Box.stripAnsi(new String(buf,
                            java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            return "";
        }
    }

    public static void clearCrashLog(Context c) {
        try {
            new File(c.getFilesDir(), "crash.log").delete();
            new File(c.getFilesDir(), "crash-full.log").delete();
        }
        catch (Exception ignored) { }
    }

    public static boolean libboxReady() { return libboxReady; }
    public static String libboxError() { return libboxError; }

    /** 打包内核版本（升级内核时同步改这里）。 */
    static final String BUNDLED_CORE = "1.14.12";

    /** 内核版本：不为显示版本号去加载 Go 运行时。已初始化
     *  时现取并缓存；未初始化只认与打包版本一致的缓存，
     *  覆盖安装后旧缓存不盖新版显示，其余用打包版本。 */
    public static String coreVersion(Context c) {
        if (libboxReady) {
            try {
                return Libbox.version();
            } catch (Throwable ignored) { }
        }
        String cached = Prefs.sp(c).getString("coreVersion", "");
        return BUNDLED_CORE.equals(cached) ? cached : BUNDLED_CORE;
    }
}
