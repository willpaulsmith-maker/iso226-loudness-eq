package com.willpaulsmith.hpvirt;

/** The C engine (src/main/cpp): virtualiser, bass, Vinyl feel, ISO 226 loudness, limiter. */
final class Native {
    static { System.loadLibrary("hpvirt"); }
    private Native() {}

    static native long create(int rate);
    static native void free(long h);
    /** hp: virt (0/1), room (0 small, 1 medium, 2 large), room level %, bass dB, model (0 modelled, 1 BRIR), BRIR
     *  equalised to flat (0/1). loud: see Prefs.loudness(). */
    static native void set(long h, int[] hp, int[] loud, float volumeDb);
    /** Interleaved float stereo, in place. */
    static native void process(long h, float[] buf, int frames);
    static native float peak(long h);
    /** ch interleaved channels in (Android's order: 6 = 5.1, 8 = 7.1), stereo out. */
    static native void processMc(long h, float[] in, int ch, float[] out, int frames);
    /** Whether anything but the front pair carried sound since the last call. */
    static native boolean surroundSeen(long h);
    /** 0 not running, 1 upmixing stereo, 2 on but the content is surround. */
    static native int upmixState(long h);
    /** The loudness filter (vinyl = 0) or the Vinyl tone (vinyl = 1) at f[] (filled in), for the graph. */
    static native int loudnessCurve(int[] loud, float volumeDb, int vinyl, double[] f, double[] g);
    static native double bassDb(float db, double f);
    /** The BRIR set (interleaved, ch = 14 HeSuVi / 16 Impulcifer hrir.wav / 4 stereo pair): null, or why not. */
    static native String setBrir(long h, float[] data, int ch, int rate);
    /** Clock-drift resampler for the stereo output (hp_drift.c). */
    static native long driftCreate();
    static native void driftFree(long d);
    /** frames of interleaved stereo in; returns the frames put in out (about frames x ratio). */
    static native int drift(long d, float[] in, int frames, double ratio, float[] out);
}
