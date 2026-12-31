package com.jamie.proxy;

/**
 * mihomo 内核 JNI 入口（c-shared 自建桥，见
 * go/mihomo-bridge）。只在 :kernel 进程加载，一次只跑
 * 选中内核；主进程永不 load，避免双 Go runtime 共存。
 */
final class MihomoNative {
    private MihomoNative() {}

    interface Host { boolean protectFd(int fd); }
    static volatile Host host;
    static final java.util.concurrent.atomic.AtomicInteger
            protectOk = new java.util.concurrent.atomic
                    .AtomicInteger();
    static final java.util.concurrent.atomic.AtomicInteger
            protectFail = new java.util.concurrent.atomic
                    .AtomicInteger();

    /** Go 桥 DefaultSocketHook 回调（CMFA 同路）：
     *  出站 socket 建连前 protect 出 TUN 防回环。旧版
     *  只靠 addDisallowedApplication 自身包名，:kernel
     *  进程出站仍被取消（真机 dial context canceled）。 */
    public static boolean onProtect(int fd) {
        Host h = host;
        boolean ok = h != null && h.protectFd(fd);
        if (ok) protectOk.incrementAndGet();
        else protectFail.incrementAndGet();
        return ok;
    }

    private static volatile boolean loaded = false;
    private static volatile String loadError = "";

    static synchronized boolean ensureLoaded() {
        if (loaded) return true;
        try {
            System.loadLibrary("mihomo");
            System.loadLibrary("prowl_mihomo_jni");
            loaded = true;
            return true;
        } catch (Throwable e) {
            loadError = String.valueOf(e);
            return false;
        }
    }

    static String loadError() { return loadError; }

    static String version() {
        return ensureLoaded() ? nativeVersion() : "";
    }

    /** null=通过，否则错误信息。 */
    static String check(String homeDir, String yaml) {
        if (!ensureLoaded()) return "mihomo load: " + loadError;
        return nativeCheck(homeDir, yaml);
    }

    /** null=启动成功，否则错误信息。fd>0 时桥内直调
     *  sing_tun.New 传 fd（绕 YAML parseTun 写死地址）。 */
    static String start(String homeDir, String yaml,
                        int tunFd, boolean ipv6) {
        if (!ensureLoaded()) return "mihomo load: " + loadError;
        return nativeStart(homeDir, yaml, tunFd, ipv6 ? 1 : 0);
    }

    /** 直调 TUN 真 fd，0=未起来（tun-verify 真口径）。 */
    static int tunFd() {
        return loaded ? nativeTunFd() : 0;
    }

    static void stop() {
        if (loaded) {
            try { nativeStop(); } catch (Throwable ignored) { }
        }
    }

    private static native String nativeVersion();
    private static native String nativeCheck(String home, String yaml);
    private static native String nativeStart(String home, String yaml,
                                             int fd, int ipv6);
    private static native void nativeStop();
    private static native int nativeTunFd();
}
