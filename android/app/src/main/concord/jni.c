// JNI shim for libconcord.so (concord-net/concord, GPL-3.0-or-later).
// Java side: com.jamie.proxy.ConcordNative. Own glue, structure only.
#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef bool (*Deliver)(void *context, const uint8_t *data, uintptr_t len);
typedef void (*Release)(void *context);
typedef bool (*Protect)(void *context, int32_t fd);
typedef int32_t (*ResolveUid)(void *context, int32_t protocol,
                              const char *source, const char *target);
typedef uintptr_t (*ResolvePackage)(void *context, int32_t uid,
                                    uint8_t *buffer, uintptr_t capacity);
typedef struct {
    void *context;
    Protect protect;
    ResolveUid resolve_uid;
    ResolvePackage resolve_package;
    Release release;
} ConcordPlatformHost;

extern int32_t concord_start(void (*on_thread_start)(void *), void *context);
extern int32_t concord_set_platform_host(const ConcordPlatformHost *host);
extern uint64_t concord_open_callback(Deliver deliver, void *context,
                                      Release release);
extern int32_t concord_send(uint64_t session, const uint8_t *data,
                            uintptr_t len);
extern void concord_close(uint64_t session);
extern uint64_t concord_adopt_fd(int32_t fd);

static JavaVM *g_vm = NULL;
static jclass g_cls = NULL;

static JNIEnv *attach(bool *attached) {
    JNIEnv *env = NULL;
    *attached = false;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK)
        return env;
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK)
        return NULL;
    *attached = true;
    return env;
}

static void on_thread_start(void *context) {
    (void)context;
    bool attached;
    attach(&attached); // keep attached for core thread life
}

static bool deliver(void *context, const uint8_t *data, uintptr_t len) {
    (void)context;
    bool attached;
    JNIEnv *env = attach(&attached);
    if (!env) return false;
    jmethodID m = (*env)->GetStaticMethodID(env, g_cls, "onMessage",
                                            "([B)V");
    if (!m) return false;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (!arr) return false;
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len,
                               (const jbyte *)data);
    (*env)->CallStaticVoidMethod(env, g_cls, m, arr);
    (*env)->DeleteLocalRef(env, arr);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return false;
    }
    return true;
}

static bool protect_cb(void *context, int32_t fd) {
    (void)context;
    bool attached;
    JNIEnv *env = attach(&attached);
    if (!env) return false;
    jmethodID m = (*env)->GetStaticMethodID(env, g_cls, "onProtect",
                                            "(I)Z");
    if (!m) return false;
    jboolean r = (*env)->CallStaticBooleanMethod(env, g_cls, m, fd);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return false;
    }
    return r == JNI_TRUE;
}

static int32_t resolve_uid_cb(void *context, int32_t protocol,
                              const char *source, const char *target) {
    (void)context;
    bool attached;
    JNIEnv *env = attach(&attached);
    if (!env) return -1;
    jmethodID m = (*env)->GetStaticMethodID(
        env, g_cls, "onResolveUid",
        "(ILjava/lang/String;Ljava/lang/String;)I");
    if (!m) return -1;
    jstring s = (*env)->NewStringUTF(env, source);
    jstring t = (*env)->NewStringUTF(env, target);
    jint r = (*env)->CallStaticIntMethod(env, g_cls, m, protocol, s, t);
    (*env)->DeleteLocalRef(env, s);
    (*env)->DeleteLocalRef(env, t);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return -1;
    }
    return r;
}

static uintptr_t resolve_package_cb(void *context, int32_t uid,
                                    uint8_t *buffer, uintptr_t capacity) {
    (void)context;
    bool attached;
    JNIEnv *env = attach(&attached);
    if (!env) return 0;
    jmethodID m = (*env)->GetStaticMethodID(
        env, g_cls, "onResolvePackage", "(I)Ljava/lang/String;");
    if (!m) return 0;
    jstring s = (jstring)(*env)->CallStaticObjectMethod(env, g_cls, m, uid);
    if ((*env)->ExceptionCheck(env) || !s) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    const char *utf = (*env)->GetStringUTFChars(env, s, NULL);
    size_t len = strlen(utf);
    if (len <= capacity) memcpy(buffer, utf, len);
    (*env)->ReleaseStringUTFChars(env, s, utf);
    (*env)->DeleteLocalRef(env, s);
    return len;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;
    jclass cls = (*env)->FindClass(env, "com/jamie/proxy/ConcordNative");
    if (!cls) return JNI_ERR;
    g_cls = (jclass)(*env)->NewGlobalRef(env, cls);
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_jamie_proxy_ConcordNative_nativeStart(JNIEnv *env, jclass c) {
    (void)env; (void)c;
    if (concord_start(on_thread_start, NULL) != 0) return -1;
    ConcordPlatformHost host = {NULL, protect_cb, resolve_uid_cb,
                                resolve_package_cb, NULL};
    return concord_set_platform_host(&host);
}

JNIEXPORT jlong JNICALL
Java_com_jamie_proxy_ConcordNative_nativeOpen(JNIEnv *env, jclass c) {
    (void)env; (void)c;
    return (jlong)concord_open_callback(deliver, NULL, NULL);
}

JNIEXPORT jint JNICALL
Java_com_jamie_proxy_ConcordNative_nativeSend(JNIEnv *env, jclass c,
                                              jlong session,
                                              jbyteArray data) {
    (void)c;
    jsize len = (*env)->GetArrayLength(env, data);
    jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
    int32_t r = concord_send((uint64_t)session, (const uint8_t *)bytes,
                             (uintptr_t)len);
    (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
    return r;
}

JNIEXPORT void JNICALL
Java_com_jamie_proxy_ConcordNative_nativeClose(JNIEnv *env, jclass c,
                                               jlong session) {
    (void)env; (void)c;
    concord_close((uint64_t)session);
}

JNIEXPORT jlong JNICALL
Java_com_jamie_proxy_ConcordNative_nativeAdoptFd(JNIEnv *env, jclass c,
                                                 jint fd) {
    (void)env; (void)c;
    return (jlong)concord_adopt_fd(fd);
}
