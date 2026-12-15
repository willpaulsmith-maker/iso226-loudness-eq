// JNI bridge for com.willpaulsmith.iso226player.FFDecoder (ffdec.c).
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include <libavutil/log.h>

#include "ffdec.h"

#define F(name) Java_com_willpaulsmith_iso226player_FFDecoder_##name

JNIEXPORT jlong JNICALL F(open)(JNIEnv *env, jclass c, jint fd, jobjectArray err) {
    (void)c;
    av_log_set_level(AV_LOG_ERROR);
    char e[256] = "";
    FFDec *d = ffd_open(fd, e, sizeof e);
    if (!d && err && (*env)->GetArrayLength(env, err) > 0) (*env)->SetObjectArrayElement(env, err, 0, (*env)->NewStringUTF(env, e));
    return (jlong)(intptr_t)d;
}
JNIEXPORT void JNICALL F(close)(JNIEnv *env, jclass c, jlong h) { (void)env; (void)c; ffd_close((FFDec *)(intptr_t)h); }
JNIEXPORT jint JNICALL F(rate)(JNIEnv *env, jclass c, jlong h) { (void)env; (void)c; return ffd_rate((FFDec *)(intptr_t)h); }
JNIEXPORT jint JNICALL F(channels)(JNIEnv *env, jclass c, jlong h) { (void)env; (void)c; return ffd_channels((FFDec *)(intptr_t)h); }
JNIEXPORT jlong JNICALL F(mask)(JNIEnv *env, jclass c, jlong h) { (void)env; (void)c; return (jlong)ffd_mask((FFDec *)(intptr_t)h); }
JNIEXPORT jlong JNICALL F(durationUs)(JNIEnv *env, jclass c, jlong h) { (void)env; (void)c; return ffd_duration_us((FFDec *)(intptr_t)h); }
JNIEXPORT jint JNICALL F(bits)(JNIEnv *env, jclass c, jlong h) { (void)env; (void)c; return ffd_bits((FFDec *)(intptr_t)h); }
JNIEXPORT jstring JNICALL F(codec)(JNIEnv *env, jclass c, jlong h) { (void)c; return (*env)->NewStringUTF(env, ffd_codec((FFDec *)(intptr_t)h)); }

JNIEXPORT jint JNICALL F(read)(JNIEnv *env, jclass c, jlong h, jfloatArray buf, jint max_frames) {
    (void)c;
    float *p = (*env)->GetFloatArrayElements(env, buf, NULL);
    if (!p) return -1;
    int n = ffd_read((FFDec *)(intptr_t)h, p, max_frames);
    (*env)->ReleaseFloatArrayElements(env, buf, p, 0);
    return n;
}

JNIEXPORT jlong JNICALL F(seek)(JNIEnv *env, jclass c, jlong h, jlong us) {
    (void)env; (void)c;
    return ffd_seek((FFDec *)(intptr_t)h, us);
}

// title, artist, album, track number, duration (ms); null if the file can't be read
JNIEXPORT jobjectArray JNICALL F(tags)(JNIEnv *env, jclass c, jint fd) {
    (void)c;
    av_log_set_level(AV_LOG_ERROR);
    char t[512], a[512], al[512];
    int track;
    int64_t dur;
    if (ffd_tags(fd, t, a, al, &track, &dur, sizeof t) != 0) return NULL;
    jobjectArray out = (*env)->NewObjectArray(env, 5, (*env)->FindClass(env, "java/lang/String"), NULL);
    char n[32], d[32];
    snprintf(n, sizeof n, "%d", track);
    snprintf(d, sizeof d, "%lld", (long long)(dur / 1000));
    const char *v[5] = {t, a, al, n, d};
    for (int i = 0; i < 5; i++) (*env)->SetObjectArrayElement(env, out, i, (*env)->NewStringUTF(env, v[i]));
    return out;
}

JNIEXPORT jbyteArray JNICALL F(cover)(JNIEnv *env, jclass c, jint fd) {
    (void)c;
    int size;
    uint8_t *p = ffd_cover(fd, &size);
    if (!p) return NULL;
    jbyteArray out = (*env)->NewByteArray(env, size);
    (*env)->SetByteArrayRegion(env, out, 0, size, (const jbyte *)p);
    free(p);
    return out;
}
