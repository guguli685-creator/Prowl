// JNI shim for libmihomo.so (c-shared Go bridge).
// Java side: com.jamie.proxy.MihomoNative.
#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>

extern char *prowl_mihomo_version(void);
extern char *prowl_mihomo_check(const char *home, const char *yaml);
extern char *prowl_mihomo_start(const char *home, const char *yaml,
                                int32_t fd, int32_t ipv6);
extern void prowl_mihomo_stop(void);
extern int32_t prowl_mihomo_tun_fd(void);
extern void prowl_mihomo_free(char *p);
typedef int (*prowl_protect_cb)(int32_t fd);
extern void prowl_mihomo_set_protect(prowl_protect_cb cb);

static JavaVM *g_vm = NULL;
static jclass g_cls = NULL;

static int protect_cb(int32_t fd) {
    JNIEnv *env = NULL;
    bool attached = false;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env,
                         JNI_VERSION_1_6) != JNI_OK) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env,
                                         NULL) != JNI_OK)
            return 0;
        attached = true;
    }
    jmethodID m = (*env)->GetStaticMethodID(
        env, g_cls, "onProtect", "(I)Z");
    int r = 0;
    if (m) {
        r = (*env)->CallStaticBooleanMethod(env, g_cls, m,
                                            fd) == JNI_TRUE;
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            r = 0;
        }
    }
    if (attached) (*g_vm)->DetachCurrentThread(g_vm);
    return r;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env,
                      JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;
    jclass cls = (*env)->FindClass(
        env, "com/jamie/proxy/MihomoNative");
    if (!cls) return JNI_ERR;
    g_cls = (jclass)(*env)->NewGlobalRef(env, cls);
    return JNI_VERSION_1_6;
}

static jstring wrap(JNIEnv *env, char *p) {
    if (p == NULL) return NULL;
    jstring s = (*env)->NewStringUTF(env, p);
    prowl_mihomo_free(p);
    return s;
}

JNIEXPORT jstring JNICALL
Java_com_jamie_proxy_MihomoNative_nativeVersion(JNIEnv *env, jclass c) {
    return wrap(env, prowl_mihomo_version());
}

JNIEXPORT jstring JNICALL
Java_com_jamie_proxy_MihomoNative_nativeCheck(
        JNIEnv *env, jclass c, jstring home, jstring yaml) {
    const char *h = (*env)->GetStringUTFChars(env, home, NULL);
    const char *y = (*env)->GetStringUTFChars(env, yaml, NULL);
    char *err = prowl_mihomo_check(h, y);
    (*env)->ReleaseStringUTFChars(env, home, h);
    (*env)->ReleaseStringUTFChars(env, yaml, y);
    return wrap(env, err);
}

JNIEXPORT jstring JNICALL
Java_com_jamie_proxy_MihomoNative_nativeStart(
        JNIEnv *env, jclass c, jstring home, jstring yaml,
        jint fd, jint ipv6) {
    const char *h = (*env)->GetStringUTFChars(env, home, NULL);
    const char *y = (*env)->GetStringUTFChars(env, yaml, NULL);
    prowl_mihomo_set_protect(protect_cb);
    char *err = prowl_mihomo_start(h, y, fd, ipv6);
    (*env)->ReleaseStringUTFChars(env, home, h);
    (*env)->ReleaseStringUTFChars(env, yaml, y);
    return wrap(env, err);
}

JNIEXPORT void JNICALL
Java_com_jamie_proxy_MihomoNative_nativeStop(JNIEnv *env, jclass c) {
    prowl_mihomo_stop();
}

JNIEXPORT jint JNICALL
Java_com_jamie_proxy_MihomoNative_nativeTunFd(JNIEnv *env, jclass c) {
    return prowl_mihomo_tun_fd();
}
