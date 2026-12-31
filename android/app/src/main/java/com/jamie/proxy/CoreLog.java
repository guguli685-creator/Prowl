package com.jamie.proxy;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 核心日志：专查内核切换/启动/回退/流量映射。
 * 每行 时间 引擎 阶段 结果 耗时 错误真因，跨进程追加
 * 同一文件（主进程记切换，:kernel 记启动/流量）。
 * 上限 256KB 截头保尾，复制/删除同崩溃日志模板。
 */
final class CoreLog {
    private CoreLog() {}

    private static final long MAX_BYTES = 256 * 1024;
    private static Context appContext;

    static void init(Context c) {
        if (c != null) appContext = c.getApplicationContext();
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), "core.log");
    }

    /** stage 阶段，result ok/fail/info，ms 耗时(-1 无)。 */
    static synchronized void log(Context c, String engine,
            String stage, String result, long ms, String detail) {
        try {
            if (c != null) init(c);
            if (appContext == null) return;
            String ts = new SimpleDateFormat(
                    "MM-dd HH:mm:ss.SSS", Locale.US)
                    .format(new Date());
            StringBuilder sb = new StringBuilder();
            sb.append(ts).append(' ')
                    .append(engine == null ? "-" : engine)
                    .append(' ').append(stage)
                    .append(' ').append(result);
            if (ms >= 0) sb.append(' ').append(ms).append("ms");
            if (detail != null && !detail.isEmpty()) {
                sb.append(' ').append(detail.replace('\n', ' '));
            }
            sb.append('\n');
            File f = file(appContext);
            try (FileOutputStream out =
                         new FileOutputStream(f, true)) {
                out.write(sb.toString()
                        .getBytes(StandardCharsets.UTF_8));
            }
            if (f.length() > MAX_BYTES) trim(f);
        } catch (Throwable ignored) { }
    }

    static void log(String engine, String stage, String result,
                    long ms, String detail) {
        log(appContext, engine, stage, result, ms, detail);
    }

    private static void trim(File f) {
        try (RandomAccessFile raf =
                     new RandomAccessFile(f, "rw")) {
            long keep = MAX_BYTES / 2;
            raf.seek(f.length() - keep);
            byte[] buf = new byte[(int) keep];
            int n = raf.read(buf);
            String tail = new String(buf, 0, Math.max(0, n),
                    StandardCharsets.UTF_8);
            int nl = tail.indexOf('\n');
            if (nl >= 0) tail = tail.substring(nl + 1);
            raf.setLength(0);
            raf.write(tail.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
    }

    static synchronized String tail(Context c) {
        try {
            File f = file(c);
            if (!f.exists()) return "";
            long len = f.length();
            long from = Math.max(0, len - 128 * 1024);
            try (RandomAccessFile raf =
                         new RandomAccessFile(f, "r")) {
                raf.seek(from);
                byte[] buf = new byte[(int) (len - from)];
                int n = raf.read(buf);
                return new String(buf, 0, Math.max(0, n),
                        StandardCharsets.UTF_8);
            }
        } catch (Throwable e) {
            return "";
        }
    }

    static synchronized void clear(Context c) {
        try {
            File f = file(c);
            if (f.exists()) {
                try (FileOutputStream out =
                             new FileOutputStream(f)) {
                    out.write(new byte[0]);
                }
            }
        } catch (Throwable ignored) { }
    }
}
