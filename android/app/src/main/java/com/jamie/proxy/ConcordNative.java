package com.jamie.proxy;

/**
 * Concord 内核 JNI 入口（concord-net/concord 0.1.1，
 * GPL-3.0-or-later，钉 commit 6c554b4）。只在 :kernel
 * 进程加载；平台回调 protect/resolve 由 VpnSvc 注入。
 */
final class ConcordNative {
    private ConcordNative() {}

    interface Host {
        boolean protectFd(int fd);
        int resolveUid(int protocol, String source, String target);
        String resolvePackage(int uid);
    }

    static volatile Host host;
    private static volatile boolean loaded = false;
    private static volatile String loadError = "";

    static synchronized boolean ensureLoaded() {
        if (loaded) return true;
        try {
            System.loadLibrary("concord");
            System.loadLibrary("prowl_concord_jni");
            loaded = true;
            return true;
        } catch (Throwable e) {
            loadError = String.valueOf(e);
            return false;
        }
    }

    static String loadError() { return loadError; }

    // ---- JNI 回调（core 线程调用）----
    public static void onMessage(byte[] data) {
        ConcordEngine.onMessage(data);
    }

    public static boolean onProtect(int fd) {
        Host h = host;
        return h != null && h.protectFd(fd);
    }

    public static int onResolveUid(int protocol, String source,
                                   String target) {
        Host h = host;
        return h == null ? -1 : h.resolveUid(protocol, source, target);
    }

    public static String onResolvePackage(int uid) {
        Host h = host;
        String pkg = h == null ? null : h.resolvePackage(uid);
        return pkg == null ? "" : pkg;
    }

    static native int nativeStart();
    static native long nativeOpen();
    static native int nativeSend(long session, byte[] data);
    static native void nativeClose(long session);
    static native long nativeAdoptFd(int fd);
}
