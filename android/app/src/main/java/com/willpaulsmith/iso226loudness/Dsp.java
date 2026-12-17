package com.willpaulsmith.iso226loudness;

/**
 * The curves, ported from apo/iso226_dsp.h and apo/vinyl_dsp.h. On Android the filter is Android's
 * DynamicsProcessing pre-EQ: a set of bands, each with an upper cutoff frequency and a gain, so this
 * class works out the wanted gain at each band (loudness curve + vinyl tone) rather than biquads.
 */
final class Dsp {
    private Dsp() {}

    static final int NB = 29;
    static final double[] FREQ = {
        20, 25, 31.5, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500,
        630, 800, 1000, 1250, 1600, 2000, 2500, 3150, 4000, 5000, 6300, 8000,
        10000, 12500};
    private static final double[] AF = {
        0.532, 0.506, 0.480, 0.455, 0.432, 0.409, 0.387, 0.367, 0.349, 0.330,
        0.315, 0.301, 0.288, 0.276, 0.267, 0.259, 0.253, 0.250, 0.246, 0.244,
        0.243, 0.243, 0.243, 0.242, 0.242, 0.245, 0.254, 0.271, 0.301};
    private static final double[] LU = {
        -31.6, -27.2, -23.0, -19.1, -15.9, -13.0, -10.3, -8.1, -6.2, -4.5,
        -3.1, -2.0, -1.1, -0.4, 0.0, 0.3, 0.5, 0.0, -2.7, -4.1,
        -1.0, 1.7, 2.5, 1.2, -2.1, -7.1, -11.2, -10.7, -3.1};
    private static final double[] TF = {
        78.5, 68.7, 59.5, 51.1, 44.0, 37.5, 31.5, 26.5, 22.1, 17.9,
        14.4, 11.4, 8.6, 6.2, 4.4, 3.0, 2.2, 2.4, 3.5, 1.7,
        -1.3, -4.2, -6.0, -5.4, 1.5, 6.0, 12.6, 13.9, 12.3};

    /** Everything the curve depends on (listen is the level actually used, fixed or from the volume). */
    static final class Params {
        double listen = 60, ref = 83;
        int strength = 100, limit = 15;
        boolean extrapolate = true;
        /** Above 12.5 kHz: 0 fade to flat, 1 hold the 12.5 kHz gain, 2 continue the slope (up to the bass boost). */
        int trebleMode = 0;
        boolean vinyl = false;
        int vinylAmount = 100;   // 0..300 (100 = the old full amount of the 200 Hz lift)
        boolean vocal = false;
        int vocalAmount = 50;    // 0..100 %
    }

    // ---------------------------------------------------------------- ISO 226
    static double splAtPhon(int i, double phon) {
        double a = 4.47e-3 * (Math.pow(10.0, 0.025 * phon) - 1.15)
                + Math.pow(0.4 * Math.pow(10.0, (TF[i] + LU[i]) / 10.0 - 9.0), AF[i]);
        return (10.0 / AF[i]) * Math.log10(Math.max(a, 1e-12)) - LU[i] + 94.0;
    }

    static double deviation(int i, double phon) { return splAtPhon(i, phon) - phon; }

    /** Gain (dB) wanted at each of the 29 table frequencies. */
    static double[] targetGains(Params p) {
        double listen = p.listen, ref = p.ref;
        if (!p.extrapolate) {
            listen = Math.min(Math.max(listen, 20.0), 90.0);
            ref = Math.min(Math.max(ref, 20.0), 90.0);
        }
        double s = p.strength / 100.0, lim = p.limit;
        double[] t = new double[NB];
        for (int i = 0; i < NB; ++i)
            t[i] = Math.min(lim, Math.max(-lim, s * (deviation(i, listen) - deviation(i, ref))));
        return t;
    }

    // ---------------------------------------------------------------- biquad magnitudes (RBJ)
    static final double FS = 48000.0;   // the curves are evaluated as at 48 kHz, as the Windows graph does

    private static double[] peaking(double f, double dB, double q) {
        double A = Math.pow(10.0, dB / 40.0), w0 = 2 * Math.PI * f / FS;
        double al = Math.sin(w0) / (2 * q), c = Math.cos(w0), a0 = 1 + al / A;
        return new double[] {(1 + al * A) / a0, -2 * c / a0, (1 - al * A) / a0, -2 * c / a0, (1 - al / A) / a0};
    }

    private static double[] highpass(double f, double q) {
        double w = 2 * Math.PI * f / FS, c = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al;
        double b0 = (1 + c) / 2 / a0;
        return new double[] {b0, -(1 + c) / a0, b0, -2 * c / a0, (1 - al) / a0};
    }

    private static double[] highshelf(double f, double dB) {
        double A = Math.pow(10.0, dB / 40.0), w = 2 * Math.PI * f / FS, c = Math.cos(w);
        double al = Math.sin(w) / Math.sqrt(2.0), sA = 2 * Math.sqrt(A) * al;
        double a0 = (A + 1) - (A - 1) * c + sA;
        return new double[] {
            A * ((A + 1) + (A - 1) * c + sA) / a0,
            -2 * A * ((A - 1) + (A + 1) * c) / a0,
            A * ((A + 1) + (A - 1) * c - sA) / a0,
            2 * ((A - 1) - (A + 1) * c) / a0,
            ((A + 1) - (A - 1) * c - sA) / a0};
    }

    private static double magDb(double[] q, double f) {
        double w = 2 * Math.PI * f / FS;
        double c1 = Math.cos(w), s1 = -Math.sin(w), c2 = Math.cos(2 * w), s2 = -Math.sin(2 * w);
        double nr = q[0] + q[1] * c1 + q[2] * c2, ni = q[1] * s1 + q[2] * s2;
        double dr = 1 + q[3] * c1 + q[4] * c2, di = q[3] * s1 + q[4] * s2;
        return 10.0 * Math.log10((nr * nr + ni * ni) / (dr * dr + di * di));
    }

    // Above 12.5 kHz ISO 226 has no data. The Windows filter's top band (a peaking band at 12.5 kHz, Q 2.15)
    // lets the boost fade to flat; this has the same shape. Hold keeps the 12.5 kHz gain; slope carries on
    // the 10 -> 12.5 kHz rise at the same dB per octave, never past the bass boost (the 20 Hz gain) or the limit
    // (as treble_above() in the Windows filter and pc_loudness.c).
    private static final double[] TOP_BAND = peaking(12500.0, 6.0, 2.15);

    /** Loudness gain (dB) at f, from the 29 table gains (interpolated in dB over log f). */
    static double loudnessDb(double[] t, int trebleMode, double limit, double f) {
        if (f <= FREQ[0]) return t[0];
        if (f >= FREQ[NB - 1]) {
            double t12 = t[NB - 1];
            if (trebleMode == 1) return t12;
            if (trebleMode == 2) {
                double slope = (t12 - t[NB - 2]) / (Math.log(FREQ[NB - 1] / FREQ[NB - 2]) / Math.log(2.0));
                double v = t12 + slope * Math.log(f / FREQ[NB - 1]) / Math.log(2.0);
                double cap = Math.min(Math.max(Math.abs(t[0]), Math.abs(t12)), limit);
                return Math.min(cap, Math.max(-cap, v));
            }
            return t12 * magDb(TOP_BAND, f) / magDb(TOP_BAND, FREQ[NB - 1]);
        }
        int i = 0;
        while (FREQ[i + 1] < f) ++i;
        double x = Math.log(f / FREQ[i]) / Math.log(FREQ[i + 1] / FREQ[i]);
        return t[i] + x * (t[i + 1] - t[i]);
    }

    /**
     * Vinyl tone (dB) at f, as the Windows version (v25): rumble filter, +1 dB at 200 Hz per 100 % (up to +3 at 300 %),
     * a -2.5 dB shelf from 10 kHz and a -1 dB dip at 3.2 kHz that reach their full depth only at 300 %; the dip is
     * made shallower if needed so the 1-6 kHz range never sinks below the curve's lowest point at 6-7 kHz.
     */
    static double vinylDb(int amountPct, double f) {
        double[][] tone = vinylTone(amountPct);
        double r = magDb(highpass(25.0, 0.7071), f);
        for (double[] q : tone) r += magDb(q, f);
        return r;
    }

    /**
     * Vocal presence (dB) at f. Surround Player's vocal enhancement lifts the voice (the centre, or what left and right
     * have in common) and ducks everything else under it while someone speaks; an equaliser can't tell a voice from the
     * rest, so here it is only the lift, gentler, and a little less low-mid mud: at 100 % +7 dB at 3 kHz, +5 dB at 1.1 kHz,
     * -2 dB at 250 Hz.
     */
    static double vocalDb(int amountPct, double f) {
        double a = Math.min(Math.max(amountPct, 0), 100) / 100.0;
        if (a == 0) return 0;
        return magDb(peaking(1100.0, 5.0 * a, 0.9), f) + magDb(peaking(3000.0, 7.0 * a, 1.2), f)
                + magDb(peaking(250.0, -2.0 * a, 0.8), f);
    }

    private static int cachedAmount = -1;
    private static double[][] cachedTone;

    private static synchronized double[][] vinylTone(int amountPct) {
        int a = Math.min(Math.max(amountPct, 0), 300);
        if (a == cachedAmount) return cachedTone;
        double[][] t = new double[3][];
        t[0] = peaking(200.0, a / 100.0, 0.7);
        t[2] = highshelf(10000.0, -2.5 * a / 300.0);
        double gm = -1.0 * a / 300.0;
        t[1] = peaking(3200.0, gm, 1.0);
        if (gm < 0 && lowest(t, 1000.0, 6000.0, 1.01) < lowest(t, 6000.0, 7000.0, 1.002)) {
            double lo = gm, hi = 0.0;
            for (int it = 0; it < 30; ++it) {
                double mid = 0.5 * (lo + hi);
                t[1] = peaking(3200.0, mid, 1.0);
                if (lowest(t, 1000.0, 6000.0, 1.01) < lowest(t, 6000.0, 7000.0, 1.002)) lo = mid; else hi = mid;
            }
            t[1] = peaking(3200.0, hi, 1.0);
        }
        cachedAmount = a;
        cachedTone = t;
        return t;
    }

    private static double lowest(double[][] t, double f0, double f1, double step) {
        double m = 1e9;
        for (double f = f0; f <= f1; f *= step) {
            double r = 0;
            for (double[] q : t) r += magDb(q, f);
            m = Math.min(m, r);
        }
        return m;
    }

    // ---------------------------------------------------------------- the EQ bands
    /** Band centres: 1/6 octave apart from 16 Hz to 20 kHz. */
    static final double[] CENTRE;
    /** Upper cutoff of each band (what DynamicsProcessing asks for); the last one reaches past 20 kHz. */
    static final float[] CUTOFF;

    static {
        int n = (int) Math.round(Math.log(20000.0 / 16.0) / Math.log(2.0) * 6) + 1;
        CENTRE = new double[n];
        CUTOFF = new float[n];
        for (int i = 0; i < n; ++i) {
            CENTRE[i] = 16.0 * Math.pow(2.0, i / 6.0);
            CUTOFF[i] = (float) (CENTRE[i] * Math.pow(2.0, 1.0 / 12.0));
        }
        CUTOFF[n - 1] = 24000f;
    }

    /** The gain of every band, loudness plus (if on) vinyl and vocal presence. */
    static float[] bandGains(Params p) {
        double[] t = targetGains(p);
        float[] g = new float[CENTRE.length];
        for (int i = 0; i < g.length; ++i) {
            double v = loudnessDb(t, p.trebleMode, p.limit, CENTRE[i]);
            if (p.vinyl) v += vinylDb(p.vinylAmount, CENTRE[i]);
            if (p.vocal) v += vocalDb(p.vocalAmount, CENTRE[i]);
            g[i] = (float) v;
        }
        return g;
    }
}
