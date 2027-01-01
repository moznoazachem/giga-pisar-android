// The bridge between Kotlin (TinyAsr.kt) and libtinyasr. Built by scripts/build-tinyasr.sh.
// Text goes back as UTF-8 bytes: NewStringUTF wants Java's own variant and aborts on some characters.
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "tinyasr.h"

#define P(type, handle) ((type *)(intptr_t)(handle))
#define JNI(ret, name) JNIEXPORT ret JNICALL Java_ru_gigapisar_speech_TinyAsr_##name

static jbyteArray bytes(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    jsize n = (jsize)strlen(s);
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a != NULL) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)s);
    return a;
}

JNI(jlong, nativeLoad)(JNIEnv *env, jobject self, jbyteArray asr, jbyteArray vad, jint threads) {
    (void)self;
    jsize asr_len = (*env)->GetArrayLength(env, asr), vad_len = (*env)->GetArrayLength(env, vad);
    jbyte *a = (*env)->GetByteArrayElements(env, asr, NULL);
    jbyte *v = (*env)->GetByteArrayElements(env, vad, NULL);
    tinyasr_models *m = NULL;
    char err[256];
    if (a != NULL && v != NULL) {
        m = tinyasr_load((const uint8_t *)a, (size_t)asr_len, (const uint8_t *)v, (size_t)vad_len, err, sizeof err);
        if (m != NULL) tinyasr_set_threads(m, (uint32_t)threads);
    }
    if (a != NULL) (*env)->ReleaseByteArrayElements(env, asr, a, JNI_ABORT);
    if (v != NULL) (*env)->ReleaseByteArrayElements(env, vad, v, JNI_ABORT);
    return (jlong)(intptr_t)m;
}

JNI(void, nativeFree)(JNIEnv *env, jobject self, jlong models) {
    (void)env; (void)self;
    tinyasr_free(P(tinyasr_models, models));
}

JNI(jlong, nativeSession)(JNIEnv *env, jobject self, jlong models) {
    (void)env; (void)self;
    char err[256];
    return (jlong)(intptr_t)tinyasr_session_new(P(tinyasr_models, models), "ru", NULL, 0, 0, err, sizeof err);
}

JNI(jbyteArray, nativePush)(JNIEnv *env, jobject self, jlong session, jfloatArray pcm, jint count) {
    (void)self;
    float x[1600];
    if (count < 0 || count > 1600 || count > (*env)->GetArrayLength(env, pcm)) return NULL;
    (*env)->GetFloatArrayRegion(env, pcm, 0, count, x);
    return bytes(env, tinyasr_session_push(P(tinyasr_session, session), x, (size_t)count));
}

JNI(jbyteArray, nativeFinish)(JNIEnv *env, jobject self, jlong session) {
    (void)self;
    return bytes(env, tinyasr_session_finish(P(tinyasr_session, session)));
}

JNI(void, nativeSessionFree)(JNIEnv *env, jobject self, jlong session) {
    (void)env; (void)self;
    tinyasr_session_free(P(tinyasr_session, session));
}
