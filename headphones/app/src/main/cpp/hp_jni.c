// JNI bridge for com.willpaulsmith.hpvirt.Native.
#include <jni.h>
#include <string.h>

#include "hp_virt.h"
#include "hp_drift.h"

// The loudness settings travel as an int array in this order (Prefs.loudness() builds it):
// enabled, listen, ref, strength, limit, extrapolate, keep_level, treble_mode, follow_volume,
// vinyl, vinyl_amount, vinyl_mono_hz, vinyl_warmth, vinyl_noise, vinyl_wow
#define NLOUD 15

static void to_loud(JNIEnv *env, jintArray a, jfloat vol, PCLoudness *l) {
    jint v[NLOUD] = {0};
    jsize n = (*env)->GetArrayLength(env, a);
    (*env)->GetIntArrayRegion(env, a, 0, n < NLOUD ? n : NLOUD, v);
    memset(l, 0, sizeof(*l));
    l->enabled = v[0];
    l->listen_db = v[1];
    l->ref_db = v[2];
    l->strength_pct = v[3];
    l->limit_db = v[4];
    l->extrapolate = v[5];
    l->keep_level = v[6];
    l->treble_mode = v[7];
    l->follow_volume = v[8];
    l->volume_db = vol;
    l->vinyl = v[9];
    l->vinyl_amount_pct = v[10];
    l->vinyl_mono_hz = v[11];
    l->vinyl_warmth_pct = v[12];
    l->vinyl_noise_pct = v[13];
    l->vinyl_wow_pct = v[14];
    pc_loudness_sanitize(l);
}

JNIEXPORT jlong JNICALL Java_com_willpaulsmith_hpvirt_Native_create(JNIEnv *env, jclass cls, jint rate) {
    (void)env; (void)cls;
    return (jlong)(intptr_t)hp_create(rate);
}

JNIEXPORT void JNICALL Java_com_willpaulsmith_hpvirt_Native_free(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    hp_free((HPChain *)(intptr_t)h);
}

// hp: virt, room, room_pct, bass (dB) [, model (0 modelled, 1 BRIR), brir_eq [, pre-gain dB (-12..0) [, vocal % [, upmix]]]]
JNIEXPORT void JNICALL Java_com_willpaulsmith_hpvirt_Native_set(JNIEnv *env, jclass cls, jlong h, jintArray hp,
                                                                jintArray loud, jfloat vol) {
    (void)cls;
    jint v[9] = {0, 1, 70, 0, 0, 1, 0, 0, 0};
    jsize n = (*env)->GetArrayLength(env, hp);
    (*env)->GetIntArrayRegion(env, hp, 0, n < 9 ? n : 9, v);
    HPSettings s = {v[0], v[1], v[2], (float)v[3], v[4], v[5], (float)v[6], v[7], v[8]};
    PCLoudness l;
    to_loud(env, loud, vol, &l);
    hp_set((HPChain *)(intptr_t)h, &s, &l);
}

JNIEXPORT void JNICALL Java_com_willpaulsmith_hpvirt_Native_process(JNIEnv *env, jclass cls, jlong h, jfloatArray buf,
                                                                    jint frames) {
    (void)cls;
    float *p = (*env)->GetPrimitiveArrayCritical(env, buf, NULL);
    if (!p) return;
    hp_process((HPChain *)(intptr_t)h, p, frames);
    (*env)->ReleasePrimitiveArrayCritical(env, buf, p, 0);
}

JNIEXPORT jfloat JNICALL Java_com_willpaulsmith_hpvirt_Native_peak(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    int lim;
    return hp_peak((HPChain *)(intptr_t)h, &lim);
}

// The graph: the loudness filter (at the followed volume) and the Vinyl tone, n points 20 Hz - 20 kHz.
JNIEXPORT jint JNICALL Java_com_willpaulsmith_hpvirt_Native_loudnessCurve(JNIEnv *env, jclass cls, jintArray loud,
                                                                          jfloat vol, jint vinyl, jdoubleArray f,
                                                                          jdoubleArray g) {
    (void)cls;
    PCLoudness l;
    to_loud(env, loud, vol, &l);
    jsize n = (*env)->GetArrayLength(env, f);
    double *fp = (*env)->GetDoubleArrayElements(env, f, NULL), *gp = (*env)->GetDoubleArrayElements(env, g, NULL);
    int got;
    if (vinyl) {
        l.vinyl = 1;
        got = pc_vinyl_curve(&l, 48000, n, fp, gp);
    } else {
        l.enabled = 1;
        l.vinyl = 0;
        got = pc_loudness_curve(&l, 48000, n, fp, gp);
    }
    (*env)->ReleaseDoubleArrayElements(env, f, fp, 0);
    (*env)->ReleaseDoubleArrayElements(env, g, gp, 0);
    return got;
}

JNIEXPORT jdouble JNICALL Java_com_willpaulsmith_hpvirt_Native_bassDb(JNIEnv *env, jclass cls, jfloat db, jdouble f) {
    (void)env; (void)cls;
    return hp_bass_db(db, 48000, f);
}

// Any layout in (ch interleaved channels in Android's order: 6 = 5.1, 8 = 7.1), stereo out.
JNIEXPORT void JNICALL Java_com_willpaulsmith_hpvirt_Native_processMc(JNIEnv *env, jclass cls, jlong h, jfloatArray in,
                                                                      jint ch, jfloatArray out, jint frames) {
    (void)cls;
    float *i = (*env)->GetPrimitiveArrayCritical(env, in, NULL);
    if (!i) return;
    float *o = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
    if (o) {
        hp_process_mc((HPChain *)(intptr_t)h, i, ch, 0, o, frames);
        (*env)->ReleasePrimitiveArrayCritical(env, out, o, 0);
    }
    (*env)->ReleasePrimitiveArrayCritical(env, in, i, JNI_ABORT);
}

JNIEXPORT jboolean JNICALL Java_com_willpaulsmith_hpvirt_Native_surroundSeen(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    return hp_surround_seen((HPChain *)(intptr_t)h) ? JNI_TRUE : JNI_FALSE;
}

// As processMc, with the channel layout (WAVE bits; Android's CHANNEL_OUT mask >> 2; 0 = the usual one for ch).
JNIEXPORT void JNICALL Java_com_willpaulsmith_hpvirt_Native_processLayout(JNIEnv *env, jclass cls, jlong h, jfloatArray in,
                                                                          jint ch, jlong mask, jfloatArray out, jint frames) {
    (void)cls;
    float *i = (*env)->GetPrimitiveArrayCritical(env, in, NULL);
    if (!i) return;
    float *o = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
    if (o) {
        hp_process_mc((HPChain *)(intptr_t)h, i, ch, (uint64_t)mask, o, frames);
        (*env)->ReleasePrimitiveArrayCritical(env, out, o, 0);
    }
    (*env)->ReleasePrimitiveArrayCritical(env, in, i, JNI_ABORT);
}

// The BRIR set: interleaved float, ch channels (14 HeSuVi, 16 Impulcifer hrir.wav, 4 stereo pair) at rate.
// Returns null, or why it couldn't be used.
JNIEXPORT jstring JNICALL Java_com_willpaulsmith_hpvirt_Native_setBrir(JNIEnv *env, jclass cls, jlong h, jfloatArray data,
                                                                      jint ch, jint rate) {
    (void)cls;
    char err[300] = "";
    jsize n = (*env)->GetArrayLength(env, data);
    float *d = (*env)->GetFloatArrayElements(env, data, NULL);
    if (!d) return (*env)->NewStringUTF(env, "out of memory");
    int r = ch > 0 ? hp_set_brir((HPChain *)(intptr_t)h, d, ch, n / ch, rate, err, sizeof err) : -1;
    (*env)->ReleaseFloatArrayElements(env, data, d, JNI_ABORT);
    if (r == 0) return NULL;
    return (*env)->NewStringUTF(env, err[0] ? err : "unusable file");
}

// Clock-drift resampler for the output (see hp_drift.h).
JNIEXPORT jlong JNICALL Java_com_willpaulsmith_hpvirt_Native_driftCreate(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return (jlong)(intptr_t)hp_drift_create();
}

JNIEXPORT void JNICALL Java_com_willpaulsmith_hpvirt_Native_driftFree(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    hp_drift_free((HPDrift *)(intptr_t)h);
}

JNIEXPORT jint JNICALL Java_com_willpaulsmith_hpvirt_Native_drift(JNIEnv *env, jclass cls, jlong h, jfloatArray in,
                                                                  jint frames, jdouble ratio, jfloatArray out) {
    (void)cls;
    jsize cap = (*env)->GetArrayLength(env, out) / 2;
    float *i = (*env)->GetPrimitiveArrayCritical(env, in, NULL);
    if (!i) return 0;
    int m = 0;
    float *o = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
    if (o) {
        m = hp_drift_run((HPDrift *)(intptr_t)h, i, frames, ratio, o, cap);
        (*env)->ReleasePrimitiveArrayCritical(env, out, o, 0);
    }
    (*env)->ReleasePrimitiveArrayCritical(env, in, i, JNI_ABORT);
    return m;
}

// 0 not running, 1 upmixing stereo, 2 on but the content is surround (hp_upmix_state).
JNIEXPORT jint JNICALL Java_com_willpaulsmith_hpvirt_Native_upmixState(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    return hp_upmix_state((HPChain *)(intptr_t)h);
}
