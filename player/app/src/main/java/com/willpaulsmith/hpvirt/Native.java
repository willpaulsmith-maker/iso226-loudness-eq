package com.willpaulsmith.hpvirt;

/** The C engine (src/main/cpp): virtualiser, bass, Vinyl feel, ISO 226 loudness, limiter. */
public final class Native {
    static { System.loadLibrary("hpvirt"); }
    private Native() {}

    public static native long create(int rate);
    public static native void free(long h);
    /** hp: virt (0/1), room (0 small, 1 medium, 2 large), room level %, bass dB, model (0 modelled, 1 BRIR), BRIR
     *  equalised to flat (0/1). loud: see Prefs.loudness(). */
    public static native void set(long h, int[] hp, int[] loud, float volumeDb);
    /** Interleaved float stereo, in place. */
    public static native void process(long h, float[] buf, int frames);
    public static native float peak(long h);
    /** ch interleaved channels in (Android's order: 6 = 5.1, 8 = 7.1), stereo out. */
    public static native void processMc(long h, float[] in, int ch, float[] out, int frames);
    /** As processMc, with the channel layout (WAVE bits = Android's CHANNEL_OUT mask >> 2; 0 = the usual one). */
    public static native void processLayout(long h, float[] in, int ch, long mask, float[] out, int frames);
    /** Whether anything but the front pair carried sound since the last call. */
    public static native boolean surroundSeen(long h);
    /** The stereo upmix: 0 not running, 1 upmixing stereo, 2 on but the content is surround. */
    public static native int upmixState(long h);
    /** The loudness filter (vinyl = 0) or the Vinyl tone (vinyl = 1) at f[] (filled in), for the graph. */
    public static native int loudnessCurve(int[] loud, float volumeDb, int vinyl, double[] f, double[] g);
    public static native double bassDb(float db, double f);
    /** The BRIR set (interleaved, ch = 14 HeSuVi / 16 Impulcifer hrir.wav / 4 stereo pair): null, or why not. */
    public static native String setBrir(long h, float[] data, int ch, int rate);
}
