package com.jamie.proxy;

import android.content.Context;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;

/**
 * 配置编译器统一入口（三核共用，驱动只翻译）：
 * 内置基线模板 + 已校验规则集 + 订阅节点 + 用户覆写层
 * -> 生成 -> 安全不变量/Dry-Run 校验 -> 规范化 -> SHA-256
 * -> 原子落盘快照。生成失败保留上一份可用快照并结构化
 * 报错（阶段/类别），不假成功、不让连接裸奔。
 * 正式版与测试版双渠道启用同一严格流水线。
 * 原始订阅/规则永不被改写，编译只读输入、只写快照。
 */
final class ConfigCompiler {
    private ConfigCompiler() {}

    static final class Result {
        String kernel;
        int mode;
        String text;
        String sha256;
        String inputSha256;
        boolean rolledBack;
        MihomoYaml.Result yaml; // mihomo/concord 驱动结果
    }

    private static File snapshotDir(Context c) {
        return new File(c.getFilesDir(), "compiler");
    }

    /** 输入指纹：订阅正文 + 模式/规则/覆写/选择状态签名。
     *  只存哈希，不落原文。 */
    private static String inputFingerprint(Context c, String kernel,
            String content, String configId, int mode) {
        StringBuilder sig = new StringBuilder();
        sig.append(kernel).append('|').append(mode).append('|')
                .append(configId).append('|')
                .append(Prefs.rulesMaster(c)).append('|')
                .append(Prefs.ruleCategorySig(c)).append('|')
                .append(new java.util.TreeSet<>(
                        Prefs.overrideServices(c))).append('|')
                .append(Prefs.managedDefaultsSig(c, configId))
                .append('|')
                .append(Prefs.overrideEnabled(c)
                        ? CompilerCore.sha256(
                                Prefs.overrideJson(c) == null
                                        ? "" : Prefs.overrideJson(c))
                        : "-")
                .append('|')
                .append(CompilerCore.sha256(
                        CustomRoutes.load(c).toString()))
                .append('|')
                .append(new TreeMap<>(Box.groupSelected))
                .append('|').append(Prefs.tunIpv6(c))
                .append('|').append(Prefs.tunStack(c))
                .append('|').append(Prefs.tunMtu(c));
        return CompilerCore.sha256(
                CompilerCore.sha256(content == null ? "" : content)
                        + "|" + sig);
    }

    /** 输入阶段校验：订阅 JSON 可解析、覆写 JSON 可解析。
     *  坏输入在此拦截，不进生成、不碰上一快照。 */
    private static void validateInput(Context c, String content)
            throws CompilerCore.CompileException {
        if (content == null || content.trim().isEmpty()) {
            throw new CompilerCore.CompileException(
                    "input", "empty-config");
        }
        CompilerCore.parseJson(content);
        if (Prefs.overrideEnabled(c)) {
            String json = Prefs.overrideJson(c);
            if (json != null && !json.trim().isEmpty()) {
                try {
                    CompilerCore.parseJson(json);
                } catch (CompilerCore.CompileException e) {
                    throw new CompilerCore.CompileException(
                            "override", e.type);
                }
            }
        }
    }

    private static void logOk(Context c, Result r, long t0) {
        CoreLog.log(c, r.kernel, "compile", "ok",
                System.currentTimeMillis() - t0,
                "mode=" + r.mode
                        + " sha=" + r.sha256.substring(0, 12)
                        + " input=" + r.inputSha256.substring(0, 12)
                        + (r.mode == 0
                                ? " baseline=cn-first" : "")
                        + (r.rolledBack ? " rolled-back" : ""));
    }

    private static void logFail(Context c, String kernel, int mode,
            CompilerCore.CompileException e, boolean rolledBack) {
        // 结构化报错：阶段/类别/模式，不含订阅链接/UUID/节点秘密
        CoreLog.log(c, kernel, "compile", "fail", -1,
                "stage=" + e.stage + " type=" + e.type
                        + " mode=" + mode
                        + (rolledBack ? " rolled-back" : " no-snapshot"));
    }

    private static CompilerCore.CompileException wrap(
            String stage, Throwable e) {
        if (e instanceof CompilerCore.CompileException) {
            return (CompilerCore.CompileException) e;
        }
        String msg = e.getMessage();
        // 只保留已知类别词，异常原文可能带节点信息，不入日志
        String type = e.getClass().getSimpleName();
        if (msg != null && msg.matches("[a-z0-9-]{3,40}")) {
            type = msg;
        }
        return new CompilerCore.CompileException(stage, type);
    }

    /** sing-box 编译：生成 -> 校验 -> 规范化 -> 原子快照。 */
    static Result compileSingBox(Context c, String content,
                                 String configId) throws Exception {
        int mode = Prefs.mode(c);
        long t0 = System.currentTimeMillis();
        String inputSha = inputFingerprint(
                c, "sing-box", content, configId, mode);
        File snap = CompilerCore.snapshotFile(
                snapshotDir(c), "sing-box", configId, mode);
        try {
            validateInput(c, content);
            String generated = Store.buildRuntimeConfig(
                    c, content, false, true);
            String canonical = CompilerCore.canonicalJson(generated);
            Store.ConfigMeta meta = Store.selected(c);
            boolean baseline = meta == null || !meta.rawMode;
            CompilerCore.validateSingBox(canonical, mode, baseline);
            CompilerCore.writeAtomic(snap, canonical);
            Result r = new Result();
            r.kernel = "sing-box";
            r.mode = mode;
            r.text = canonical;
            r.sha256 = CompilerCore.sha256(canonical);
            r.inputSha256 = inputSha;
            logOk(c, r, t0);
            return r;
        } catch (Throwable e) {
            CompilerCore.CompileException ce = wrap("generate", e);
            String prev = CompilerCore.readFile(snap);
            if (prev != null && !prev.isEmpty()) {
                try {
                    CompilerCore.validateSingBox(
                            prev, mode, false);
                    Result r = new Result();
                    r.kernel = "sing-box";
                    r.mode = mode;
                    r.text = prev;
                    r.sha256 = CompilerCore.sha256(prev);
                    r.inputSha256 = inputSha;
                    r.rolledBack = true;
                    logFail(c, "sing-box", mode, ce, true);
                    return r;
                } catch (Throwable ignored) { }
            }
            logFail(c, "sing-box", mode, ce, false);
            throw ce;
        }
    }

    /**
     * mihomo/Concord 编译：同一入口，驱动翻译 YAML。
     * 回滚快照的控制端口/secret 改写为本次值，API 鉴权对齐。
     */
    static Result compileYaml(Context c, String kernel, String content,
            String configId, int tunFd, String secret,
            int controllerPort) throws Exception {
        int mode = Prefs.mode(c);
        long t0 = System.currentTimeMillis();
        String inputSha = inputFingerprint(
                c, kernel, content, configId, mode);
        File snap = CompilerCore.snapshotFile(
                snapshotDir(c), kernel, configId, mode);
        File metaFile = new File(snap.getParentFile(),
                snap.getName() + ".meta");
        try {
            validateInput(c, content);
            MihomoYaml.Result built = MihomoYaml.build(c, content,
                    configId, tunFd, secret, controllerPort, true);
            CompilerCore.validateYaml(
                    built.yaml, mode, built.entryGroup);
            CompilerCore.writeAtomic(snap, built.yaml);
            CompilerCore.writeAtomic(metaFile,
                    encodeMeta(built));
            Result r = new Result();
            r.kernel = kernel;
            r.mode = mode;
            r.yaml = built;
            r.text = built.yaml;
            r.sha256 = CompilerCore.sha256(built.yaml);
            r.inputSha256 = inputSha;
            logOk(c, r, t0);
            return r;
        } catch (Throwable e) {
            CompilerCore.CompileException ce = wrap("generate", e);
            String prev = CompilerCore.readFile(snap);
            String metaText = CompilerCore.readFile(metaFile);
            if (prev != null && !prev.isEmpty()
                    && metaText != null) {
                try {
                    MihomoYaml.Result restored = decodeMeta(metaText);
                    String yaml = rewriteController(
                            prev, secret, controllerPort);
                    CompilerCore.validateYaml(
                            yaml, mode, restored.entryGroup);
                    restored.yaml = yaml;
                    Result r = new Result();
                    r.kernel = kernel;
                    r.mode = mode;
                    r.yaml = restored;
                    r.text = yaml;
                    r.sha256 = CompilerCore.sha256(yaml);
                    r.inputSha256 = inputSha;
                    r.rolledBack = true;
                    logFail(c, kernel, mode, ce, true);
                    return r;
                } catch (Throwable ignored) { }
            }
            logFail(c, kernel, mode, ce, false);
            throw ce;
        }
    }

    /** 快照元数据：入口组 + 组选择（Base64 防特殊字符）。 */
    private static String encodeMeta(MihomoYaml.Result built) {
        StringBuilder sb = new StringBuilder();
        sb.append("entry=").append(b64(built.entryGroup)).append('\n');
        for (Map.Entry<String, String> e
                : built.selections.entrySet()) {
            sb.append("sel=").append(b64(e.getKey()))
                    .append(':').append(b64(e.getValue()))
                    .append('\n');
        }
        return sb.toString();
    }

    private static MihomoYaml.Result decodeMeta(String text) {
        MihomoYaml.Result r = new MihomoYaml.Result();
        for (String line : text.split("\n")) {
            if (line.startsWith("entry=")) {
                r.entryGroup = unb64(line.substring(6));
            } else if (line.startsWith("sel=")) {
                String[] parts = line.substring(4).split(":", 2);
                if (parts.length == 2) {
                    r.selections.put(unb64(parts[0]), unb64(parts[1]));
                }
            }
        }
        return r;
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(
                (s == null ? "" : s)
                        .getBytes(StandardCharsets.UTF_8));
    }

    private static String unb64(String s) {
        return new String(Base64.getDecoder().decode(s),
                StandardCharsets.UTF_8);
    }

    /** 回滚 YAML 的控制端口/secret 对齐本次启动参数。 */
    static String rewriteController(String yaml, String secret,
                                    int controllerPort) {
        String out = yaml.replaceAll(
                "(?m)^external-controller:.*$",
                "external-controller: 127.0.0.1:"
                        + (controllerPort > 0 ? controllerPort : 19090));
        out = out.replaceAll("(?m)^secret:.*$",
                "secret: " + MihomoYaml.q(secret == null ? "" : secret));
        return out;
    }
}
