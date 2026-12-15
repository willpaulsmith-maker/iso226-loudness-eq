package com.willpaulsmith.hpvirt;

/** The C engine (src/main/cpp): virtualiser, bass, Vinyl feel, ISO 226 loudness, limiter. */
final class Native {
    static { System.loadLibrary("hpvirt"); }
    private Native() {}

    static native long create(int rate);
    static native void free(long h);
    /** hp: virt (0/1), room (0 small, 1 medium, 2 large), room level %, bass dB. loud: see Prefs.loudness(). */
    static native void set(long h, int[] hp, int[] loud, float volumeDb);
    /** Interleaved float stereo, in place. */
    static native void process(long h, float[] buf, int frames);
    static native float peak(long h);
    /** The loudness filter (vinyl = 0) or the Vinyl tone (vinyl = 1) at f[] (filled in), for the graph. */
    static native int loudnessCurve(int[] loud, float volumeDb, int vinyl, double[] f, double[] g);
    static native double bassDb(float db, double f);
}
