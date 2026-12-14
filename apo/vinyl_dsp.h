// vinyl_dsp.h - "vinyl feel" stage (v16), run before the ISO 226 filters. No Windows dependencies.
//
// What it imitates, in signal order:
//   1. Warmth: a little 2nd harmonic, y = x + a * v^2 with v = x low-passed (4th order, <= 8 kHz) so
//      the added harmonics stay below Nyquist (no aliasing). Level-dependent like the real thing:
//      at 100 % a full-scale tone gets its 2nd harmonic at about -26 dB, a -20 dBFS tone at -46 dB.
//   2. Rumble filter: 2nd-order Butterworth high-pass at 25 Hz (also removes the DC the square adds).
//   3. Elliptical EQ (front L/R only): the side signal S = (L-R)/2 is high-passed (Linkwitz-Riley,
//      4th order) at the "mono bass" frequency, so the bass below it is mono, as on a cutting lathe.
//      The mid signal is untouched, so mono content keeps its exact phase and level.
//   4. Cartridge crosstalk: S scaled to 0.9 (about -26 dB separation) and a further -2 dB shelf on
//      S above 6 kHz (separation gets worse with frequency). Both scale with Amount.
//   5. Tone (all channels except LFE): +1 dB bell at 200 Hz (Q 0.7), -1 dB bell at 3.2 kHz (Q 1),
//      a high shelf at 10 kHz. The 200 Hz bell is +1 dB per 100 % of Amount; the shelf reaches -2.5 dB
//      and the 3.2 kHz bell -1 dB only at 300 % (v24, v25: their old full values), and the 3.2 kHz bell
//      is made shallower if it would sink below the curve's lowest point at 6-7 kHz (v25).
//   6. Wow and flutter (v23, off by default): every channel through one modulated delay (Hermite
//      interpolation): wow at 0.55 Hz with a slower 0.31 Hz partner, flutter at 6.3 Hz; at 100 % about
//      0.25 % peak speed change plus 0.04 % flutter. Adds a fixed delay of about 2 ms while it is on.
//   7. Surface noise (v23, off by default): hiss (band-limited noise, 300 Hz - 11 kHz, partly shared
//      between left and right), ticks (short bursts around 3 kHz) and the odd louder, lower pop, on
//      all channels but the LFE. At 100 %: hiss -50 dBFS RMS, about 10 ticks a second peaking near
//      -20 dBFS, a pop every 3 s or so. Only while audio plays (Windows sends silence flags otherwise).
// v23 also lets Amount and Warmth go to 300 %, and Warmth adds a little 3rd harmonic (y -= b * v^3,
// b = 0.015 per 100 %), band-limited to 0.15 fs so it stays below Nyquist.
#pragma once
#include "iso226_dsp.h"
#include <vector>

namespace vinyl {

using iso226::Biquad;
using iso226::PI;

struct Params {
    int enabled = 0;   // VinylEnabled
    int amount = 100;  // VinylAmountPct, 0..300: tone, crosstalk
    int monoHz = 150;  // VinylMonoHz, below 40 = off, up to 300
    int warmth = 30;   // VinylWarmthPct, 0..300
    int noise = 0;     // VinylNoisePct, 0..100: surface noise (hiss, ticks, pops)
    int wow = 0;       // VinylWowPct, 0..100: wow and flutter
};

struct Coeffs {
    int on = 0;
    double wa = 0;          // warmth coefficient a (2nd harmonic)
    double wb = 0;          // warmth coefficient b (3rd harmonic)
    Biquad wlp[2];          // warmth band-limit
    Biquad rumble;
    int sideHpOn = 0;
    Biquad sideHp[2];       // LR4 high-pass on S
    Biquad sideShelf;
    double sideGain = 1.0;
    Biquad tone[3];
    // wow and flutter: delay = base + sum of depth * sin(phase), in samples
    int wowOn = 0;
    double base = 0, dWow = 0, dWow2 = 0, dFlut = 0, iWow = 0, iWow2 = 0, iFlut = 0;
    // surface noise
    int noiseOn = 0;
    double hiss = 0;        // hiss level (linear, RMS of the shaped noise)
    double tickRate = 0;    // ticks per sample (probability)
    double tickAmp = 0;     // tick peak
    double popRate = 0, popAmp = 0;
    double tickDecay = 0, popDecay = 0;
    Biquad hissHp, hissLp, tickBp, popBp;
};

inline Biquad lowpass(double f, double fs, double Q) {
    const double w = 2 * PI * f / fs, c = std::cos(w), al = std::sin(w) / (2 * Q), a0 = 1 + al;
    Biquad q;
    q.b0 = (1 - c) / 2 / a0; q.b1 = (1 - c) / a0; q.b2 = q.b0;
    q.a1 = -2 * c / a0; q.a2 = (1 - al) / a0;
    return q;
}
inline Biquad highpass(double f, double fs, double Q) {
    const double w = 2 * PI * f / fs, c = std::cos(w), al = std::sin(w) / (2 * Q), a0 = 1 + al;
    Biquad q;
    q.b0 = (1 + c) / 2 / a0; q.b1 = -(1 + c) / a0; q.b2 = q.b0;
    q.a1 = -2 * c / a0; q.a2 = (1 - al) / a0;
    return q;
}
using iso226::highshelf;

inline Biquad bandpass(double f, double fs, double Q) {   // RBJ, 0 dB peak
    const double w = 2 * PI * f / fs, c = std::cos(w), al = std::sin(w) / (2 * Q), a0 = 1 + al;
    Biquad q;
    q.b0 = al / a0; q.b1 = 0; q.b2 = -al / a0;
    q.a1 = -2 * c / a0; q.a2 = (1 - al) / a0;
    return q;
}

// Response (dB) of the tone biquads alone at f.
inline double responseDbTone(const Coeffs& c, double fs, double f) {
    const double w = 2 * PI * f / fs;
    double r = 0;
    for (const Biquad& q : c.tone) r += iso226::magDb(q, w);
    return r;
}

inline void clampParams(Params& p) {
    p.amount = std::min(std::max(p.amount, 0), 300);
    p.monoHz = std::min(std::max(p.monoHz, 0), 300);
    p.warmth = std::min(std::max(p.warmth, 0), 300);
    p.noise = std::min(std::max(p.noise, 0), 100);
    p.wow = std::min(std::max(p.wow, 0), 100);
}

inline void design(Params p, double fs, Coeffs& c) {
    c = Coeffs();
    if (!p.enabled || fs < 8000) return;
    clampParams(p);
    const double amt = p.amount / 100.0;
    c.on = 1;
    c.wa = 0.1 * p.warmth / 100.0;
    c.wb = 0.015 * p.warmth / 100.0;
    const double fw = std::min(8000.0, 0.15 * fs);   // 3rd harmonic of the band edge stays below Nyquist
    c.wlp[0] = lowpass(fw, fs, 0.5412);   // 4th-order Butterworth
    c.wlp[1] = lowpass(fw, fs, 1.3066);
    c.rumble = highpass(25.0, fs, 0.7071);
    c.sideHpOn = p.monoHz >= 40;
    if (c.sideHpOn) c.sideHp[0] = c.sideHp[1] = highpass(p.monoHz, fs, 0.7071);
    c.sideShelf = highshelf(6000.0, fs, -2.0 * amt);
    c.sideGain = 1.0 - 0.1 * amt;
    c.tone[0] = iso226::peaking(200.0, fs, 1.0 * amt, 0.7);
    // (the mid dip is set below, after the shelf: it depends on it)
    // the top-end cut is capped at its v16-v23 full value: -2.5 dB at 300 % (v24; -0.83 dB at 100 %)
    c.tone[2] = highshelf(10000.0, fs, -2.5 * p.amount / 300.0);
    // The mid dip at 3.2 kHz: like the top-end cut, its old full -1 dB only at 300 % (v25), and never
    // deeper than the curve gets at 6-7 kHz, so the mids never sit below the treble roll-off that
    // follows them: if the lowest point from 1 to 6 kHz would be under the lowest from 6 to 7 kHz, the
    // dip is made shallower (bisection) until they meet.
    {
        auto lowest = [&](double f0, double f1, double step) {
            double m = 1e9;
            for (double f = f0; f <= f1; f *= step) m = std::min(m, responseDbTone(c, fs, f));
            return m;
        };
        double gm = -1.0 * p.amount / 300.0;
        c.tone[1] = iso226::peaking(3200.0, fs, gm, 1.0);
        if (gm < 0 && lowest(1000.0, 6000.0, 1.01) < lowest(6000.0, 7000.0, 1.002)) {
            double lo = gm, hi = 0.0;   // lo: too deep, hi: shallow enough
            for (int it = 0; it < 30; ++it) {
                const double mid = 0.5 * (lo + hi);
                c.tone[1] = iso226::peaking(3200.0, fs, mid, 1.0);
                if (lowest(1000.0, 6000.0, 1.01) < lowest(6000.0, 7000.0, 1.002)) lo = mid; else hi = mid;
            }
            c.tone[1] = iso226::peaking(3200.0, fs, hi, 1.0);
        }
    }

    if (p.wow > 0) {
        const double w = p.wow / 100.0;
        // a speed change s at rate f needs a delay swing of s / (2 pi f) seconds
        c.dWow = 0.0018 * w / (2 * PI * 0.55) * fs;
        c.dWow2 = 0.0007 * w / (2 * PI * 0.31) * fs;
        c.dFlut = 0.0004 * w / (2 * PI * 6.3) * fs;
        c.iWow = 2 * PI * 0.55 / fs;
        c.iWow2 = 2 * PI * 0.31 / fs;
        c.iFlut = 2 * PI * 6.3 / fs;
        c.base = 0.0015 * fs + c.dWow + c.dWow2 + c.dFlut;   // never below 1.5 ms, room for the swing
        c.wowOn = 1;
    }
    if (p.noise > 0) {
        const double n = p.noise / 100.0;
        c.noiseOn = 1;
        c.hiss = std::pow(10.0, (-70.0 + 20.0 * n) / 20.0);    // -50 dBFS RMS at 100 %
        c.tickRate = (1.0 + 9.0 * n) / fs;                       // 1-10 a second
        c.tickAmp = std::pow(10.0, (-40.0 + 20.0 * n) / 20.0);  // peaks up to about -20 dBFS
        c.popRate = 0.33 * n / fs;
        c.popAmp = std::pow(10.0, (-32.0 + 18.0 * n) / 20.0);   // up to about -14 dBFS
        c.tickDecay = std::exp(-1.0 / (0.00025 * fs));
        c.popDecay = std::exp(-1.0 / (0.0012 * fs));
        c.hissHp = highpass(300.0, fs, 0.7071);
        c.hissLp = lowpass(std::min(11000.0, 0.4 * fs), fs, 0.7071);
        c.tickBp = bandpass(3000.0, fs, 0.9);
        c.popBp = bandpass(900.0, fs, 0.8);
    }
}

// Response (dB) of the per-channel path (rumble + tone) at f: what mono content hears.
inline double responseDb(const Coeffs& c, double fs, double f) {
    if (!c.on) return 0.0;
    const double w = 2 * PI * f / fs;
    double r = iso226::magDb(c.rumble, w);
    for (const Biquad& q : c.tone) r += iso226::magDb(q, w);
    return r;
}

inline double run(const Biquad& q, double* z, double x) {   // transposed direct form II
    const double y = q.b0 * x + z[0];
    z[0] = q.b1 * x - q.a1 * y + z[1];
    z[1] = q.b2 * x - q.a2 * y;
    return y;
}

// Real-time state. init() outside the audio thread; frame() never allocates.
struct Processor {
    static constexpr int MAXCH = 16;
    double z[MAXCH][12] = {};   // per channel: wlp 2, rumble 1, tone 3 biquads
    double sz[6] = {};          // side: hp 2, shelf 1
    unsigned ch = 0;
    int lfe = -1;               // index of the LFE channel, if any
    bool stereo = false;        // channels 0/1 are front left/right
    bool wasOn = false;
    // wow and flutter
    std::vector<double> dl;     // delay lines, interleaved: dl[pos * ch + k]
    int dlen = 0, wpos = 0;
    double ph1 = 0, ph2 = 1.3, ph3 = 0.4;
    bool wowWasOn = false;
    // surface noise
    unsigned long long rng = 0x9E3779B97F4A7C15ull;
    double hz[MAXCH][4] = {};   // hiss filters per channel
    double hzShared[4] = {};
    double tick = 0, pop = 0;   // burst envelopes
    double tz[2] = {}, pz[2] = {};
    double tickPan = 0.5, popPan = 0.5;

    void init(unsigned channels, unsigned long mask, double fs = 48000.0) {
        ch = std::min(channels, (unsigned)MAXCH);
        // up to 1.5 ms + the widest swing at 100 % (about 0.9 ms) + interpolation room: 4 ms is ample
        dlen = (int)(0.004 * std::max(fs, 8000.0)) + 8;
        dl.assign((size_t)dlen * std::max(ch, 1u), 0.0);
        wpos = 0;
        lfe = -1;
        if (mask & 0x8) {   // SPEAKER_LOW_FREQUENCY: its index is the number of mask bits below it
            int n = 0;
            for (unsigned long b = 1; b < 0x8; b <<= 1) n += (mask & b) ? 1 : 0;
            lfe = n;
        }
        stereo = ch >= 2 && (mask == 0 || (mask & 0x3) == 0x3);
        reset();
    }
    void reset() {
        for (auto& r : z) for (double& v : r) v = 0;
        for (double& v : sz) v = 0;
        std::fill(dl.begin(), dl.end(), 0.0);
        for (auto& r : hz) for (double& v : r) v = 0;
        for (double& v : hzShared) v = 0;
        tick = pop = 0;
        tz[0] = tz[1] = pz[0] = pz[1] = 0;
    }

    double uni() {   // xorshift64*: uniform in [-1, 1)
        rng ^= rng >> 12; rng ^= rng << 25; rng ^= rng >> 27;
        return (double)((rng * 2685821657736338717ull) >> 11) * (2.0 / 9007199254740992.0) - 1.0;
    }
    double gauss() { return (uni() + uni() + uni()) * 1.0; }   // roughly normal, RMS 1

    // the delay line read at a fractional delay d (samples), Hermite interpolation
    double tap(unsigned k, double d) const {
        double rp = wpos - d;
        while (rp < 0) rp += dlen;
        const int i1 = (int)rp;
        const double t = rp - i1;
        auto at = [&](int i) { i %= dlen; if (i < 0) i += dlen; return dl[(size_t)i * ch + k]; };
        const double y0 = at(i1 - 1), y1 = at(i1), y2 = at(i1 + 1), y3 = at(i1 + 2);
        const double c1 = 0.5 * (y2 - y0), c2 = y0 - 2.5 * y1 + 2 * y2 - 0.5 * y3, c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
        return ((c3 * t + c2) * t + c1) * t + y1;
    }

    void frame(const Coeffs& c, double* f) {
        if (!c.on) { wasOn = false; return; }
        if (!wasOn) { reset(); wasOn = true; }
        for (unsigned k = 0; k < ch; ++k) {
            if ((int)k == lfe) continue;
            double* s = z[k];
            double x = f[k];
            if (c.wa > 0) {
                const double v = run(c.wlp[1], s + 2, run(c.wlp[0], s, x));
                x += c.wa * v * v - c.wb * v * v * v;
            }
            f[k] = run(c.rumble, s + 4, x);
        }
        if (stereo) {
            const double m = 0.5 * (f[0] + f[1]);
            double sd = 0.5 * (f[0] - f[1]);
            if (c.sideHpOn) sd = run(c.sideHp[1], sz + 2, run(c.sideHp[0], sz, sd));
            sd = run(c.sideShelf, sz + 4, sd) * c.sideGain;
            f[0] = m + sd;
            f[1] = m - sd;
        }
        for (unsigned k = 0; k < ch; ++k) {
            if ((int)k == lfe) continue;
            double* s = z[k] + 6;
            double x = f[k];
            x = run(c.tone[0], s, x);
            x = run(c.tone[1], s + 2, x);
            f[k] = run(c.tone[2], s + 4, x);
        }

        // wow and flutter: all channels (the LFE too, so it stays in time) through one moving delay
        if (c.wowOn && dlen > 0) {
            if (!wowWasOn) { std::fill(dl.begin(), dl.end(), 0.0); wowWasOn = true; }
            for (unsigned k = 0; k < ch; ++k) dl[(size_t)wpos * ch + k] = f[k];
            double d = c.base + c.dWow * std::sin(ph1) + c.dWow2 * std::sin(ph2) + c.dFlut * std::sin(ph3);
            d = std::min(std::max(d, 2.0), (double)dlen - 4);
            for (unsigned k = 0; k < ch; ++k) f[k] = tap(k, d);
            if (++wpos >= dlen) wpos = 0;
            ph1 += c.iWow; if (ph1 > 2 * PI) ph1 -= 2 * PI;
            ph2 += c.iWow2; if (ph2 > 2 * PI) ph2 -= 2 * PI;
            ph3 += c.iFlut * (1.0 + 0.02 * std::sin(ph2)); if (ph3 > 2 * PI) ph3 -= 2 * PI;   // a slightly unsteady flutter
        } else {
            wowWasOn = false;
        }

        // surface noise: hiss (half shared between the channels, half each its own), ticks and pops
        if (c.noiseOn) {
            if (uni() * 0.5 + 0.5 < c.tickRate) { tick = c.tickAmp * (0.15 + 0.85 * std::pow(uni() * 0.5 + 0.5, 3)); tickPan = uni() * 0.5 + 0.5; }
            if (uni() * 0.5 + 0.5 < c.popRate) { pop = c.popAmp * (0.4 + 0.6 * (uni() * 0.5 + 0.5)); popPan = uni() * 0.5 + 0.5; }
            const double tk = run(c.tickBp, tz, tick * uni() * 3.0);
            const double pp = run(c.popBp, pz, pop * uni() * 3.0);
            tick *= c.tickDecay;
            pop *= c.popDecay;
            const double shared = run(c.hissLp, hzShared + 2, run(c.hissHp, hzShared, gauss()));
            for (unsigned k = 0; k < ch; ++k) {
                if ((int)k == lfe) continue;
                const double own = run(c.hissLp, hz[k] + 2, run(c.hissHp, hz[k], gauss()));
                double side = 1.0;   // ticks and pops lean to one side of a stereo pair
                if (stereo && k < 2) side = k == 0 ? 2 * (1 - tickPan) : 2 * tickPan;
                double pside = 1.0;
                if (stereo && k < 2) pside = k == 0 ? 2 * (1 - popPan) : 2 * popPan;
                f[k] += c.hiss * 0.75 * (shared + own) + tk * side + pp * pside;
            }
        }
    }
};

}  // namespace vinyl
