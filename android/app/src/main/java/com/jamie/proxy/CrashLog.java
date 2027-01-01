package com.jamie.proxy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 崩溃摘要：Go dump 动辄两万 goroutine 全栈倾倒，原因首行被淹没。
 * 流式扫全文，只保留 panic/fatal 首行、崩溃 goroutine 栈、
 * 其余 goroutine 按状态计数；完整原文由调用方另存 crash-full.log。
 * 纯 Java 无 Android 依赖，可桌面 JVM 样本验证。
 */
final class CrashLog {
    static final int SUMMARY_CAP = 16 * 1024;
    static final int FULL_CAP = 8 * 1024 * 1024;
    private static final int STACK_LINE_CAP = 160;
    private static final int DETAIL_CAP = 12 * 1024;
    private static final Pattern GOROUTINE =
            Pattern.compile("^goroutine \\d+ \\[([^\\]]*)\\]:.*$");

    static final class Summary {
        String category = "未知";
        String firstLine = "";
        String body = "";
        int goroutines = 0;
    }

    /** 行累加器：边读边计数，只留崩溃栈一块，内存有界。 */
    private static final class Acc {
        String firstNonEmpty = "";
        String panicLine = "";
        String firstFrame = "";
        boolean fatal = false;
        int goroutines = 0;
        final Map<String, Integer> states = new LinkedHashMap<>();
        StringBuilder captured = null;      // 崩溃 goroutine 栈
        StringBuilder current = null;       // 正在读的块（可能要留）
        boolean currentWanted = false;
        int currentLines = 0;
        boolean captureDone = false;

        void line(String raw) {
            String line = raw == null ? "" : raw;
            String trim = line.trim();
            if (firstNonEmpty.isEmpty() && !trim.isEmpty()) {
                firstNonEmpty = trim;
            }
            if (panicLine.isEmpty()) {
                // go.log 常以 "runtime stack:" 开头，真因在后面
                // （panic/fatal/signal 行可能带时间或日志前缀）。
                int at = -1;
                for (String mark : new String[]{"panic during panic",
                        "panic:", "fatal error:", "unexpected signal",
                        "[signal ", "SIGSEGV", "SIGABRT",
                        "runtime error:"}) {
                    int i = trim.indexOf(mark);
                    if (i >= 0 && (at < 0 || i < at)) at = i;
                }
                if (at >= 0) {
                    panicLine = trim.substring(at);
                    fatal = panicLine.startsWith("fatal error:");
                }
            }
            Matcher m = GOROUTINE.matcher(line);
            if (m.matches()) {
                finishBlock();
                goroutines++;
                String state = m.group(1).split(",")[0].trim();
                if (state.isEmpty()) state = "unknown";
                states.merge(state, 1, Integer::sum);
                // 崩溃栈：panic/fatal 后的第一块，或 [running] 块
                currentWanted = !captureDone
                        && (!panicLine.isEmpty() || state.equals("running"));
                current = currentWanted ? new StringBuilder() : null;
                currentLines = 0;
                if (current != null) {
                    current.append(line).append('\n');
                    currentLines = 1;
                }
                return;
            }
            if (current != null) {
                if (trim.isEmpty()) { finishBlock(); return; }
                if (firstFrame.isEmpty() && trim.contains("(")
                        && !trim.startsWith("goroutine ")) {
                    firstFrame = trim;
                }
                if (currentLines < STACK_LINE_CAP) {
                    current.append(line).append('\n');
                } else if (currentLines == STACK_LINE_CAP) {
                    current.append("…（栈过长，余下见 crash-full.log）\n");
                }
                currentLines++;
            }
        }

        void finishBlock() {
            if (current != null && currentWanted && captured == null) {
                captured = current;
                captureDone = true;
            }
            current = null;
            currentWanted = false;
        }

        Summary build(String source, String detailForNonGo) {
            finishBlock();
            Summary s = new Summary();
            s.goroutines = goroutines;
            boolean goDump = goroutines > 0 || !panicLine.isEmpty();
            if (goDump) {
                if (!panicLine.isEmpty()) {
                    s.category = fatal ? "Go fatal" : "Go panic";
                    s.firstLine = cap(panicLine, 300);
                } else {
                    s.category = "Go 原生崩溃（无 panic 首行）";
                    // 不许只剩 "runtime stack:"：给崩溃栈首帧真因定位
                    String cause = !firstFrame.isEmpty() ? firstFrame
                            : firstNonEmpty;
                    s.firstLine = cause.isEmpty()
                            || cause.equals("runtime stack:")
                            ? "未找到 panic/fatal 首行，见崩溃栈"
                            : cap(cause, 300);
                }
                StringBuilder b = new StringBuilder();
                b.append("goroutine 总数 ").append(goroutines).append("：");
                boolean first = true;
                for (Map.Entry<String, Integer> e : states.entrySet()) {
                    if (!first) b.append("，");
                    first = false;
                    b.append(e.getKey()).append(' ').append(e.getValue());
                }
                b.append('\n');
                if (captured != null) {
                    b.append("崩溃 goroutine 栈：\n").append(captured);
                }
                b.append("完整原文见 crash-full.log\n");
                s.body = cap(b.toString(), SUMMARY_CAP);
                return s;
            }
            String detail = detailForNonGo == null ? "" : detailForNonGo;
            s.firstLine = cap(firstNonEmpty.isEmpty()
                    ? "（无详情）" : firstNonEmpty, 300);
            s.category = categoryFor(source, detail);
            s.body = detail.length() > DETAIL_CAP
                    ? detail.substring(0, DETAIL_CAP)
                            + "\n…（详情过长已截断，保留头部）\n"
                    : detail;
            return s;
        }
    }

    private static String cap(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    /** 非 Go 详情按来源分类；exit 按 ApplicationExitInfo reason。 */
    static String categoryFor(String source, String detail) {
        if (source == null) return "未知";
        switch (source) {
            case "native": return "Java 异常";
            case "flutter": return "Flutter 异常";
            case "start-failed": return "启动失败";
            case "mihomo-fallback": return "mihomo 启动失败回退";
            case "mihomo-poll": return "mihomo 状态接口失败";
            case "concord-fallback": return "Concord 启动失败回退";
            case "start-watchdog": return "启动超时";
            case "exit": {
                int reason = -1;
                Matcher m = Pattern.compile("reason=(\\d+)").matcher(
                        detail == null ? "" : detail);
                if (m.find()) reason = Integer.parseInt(m.group(1));
                switch (reason) {
                    case 4: return "Java 异常";
                    case 5: return "原生 abort";
                    case 6: return "ANR";
                    case 3: return "系统杀进程（低内存，非应用崩溃）";
                    case 2: return "系统杀进程（信号，非应用崩溃）";
                    case 7: return "初始化失败";
                    default: return "系统退出（reason=" + reason + "）";
                }
            }
            default: return "未知";
        }
    }

    /** 字符串详情摘要（Java 异常/退出记录/小 dump）。 */
    static Summary summarize(String source, String detail) {
        Acc acc = new Acc();
        if (detail != null) {
            for (String line : detail.split("\n", -1)) acc.line(line);
        }
        return acc.build(source, detail);
    }

    /**
     * 流式摘要大 dump：全文计数，完整原文同步写 fullCopy（头部保留、
     * 上限 FULL_CAP），内存只留一块栈。
     */
    static Summary summarizeStream(InputStream in, OutputStream fullCopy)
            throws IOException {
        Acc acc = new Acc();
        long copied = 0;
        boolean copyTruncated = false;
        BufferedReader r = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while ((line = r.readLine()) != null) {
            acc.line(line);
            if (fullCopy != null && !copyTruncated) {
                byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
                if (copied + bytes.length <= FULL_CAP) {
                    fullCopy.write(bytes);
                    copied += bytes.length;
                } else {
                    byte[] note = ("…（完整原文超过 " + (FULL_CAP / 1024 / 1024)
                            + "MB，仅保留头部）\n").getBytes(StandardCharsets.UTF_8);
                    fullCopy.write(note);
                    copyTruncated = true;
                }
            }
        }
        if (fullCopy != null) fullCopy.flush();
        return acc.build("native-report", "");
    }
}
