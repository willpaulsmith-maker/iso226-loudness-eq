// The loudness settings struct, as Surround Bridge's core/include/bridge.h has it (pc_loudness.c is
// copied unchanged from there). Keep the two in step.
#ifndef PC_TYPES_HP_H
#define PC_TYPES_HP_H
#ifndef PC_API
#define PC_API __attribute__((visibility("default")))
#endif
typedef struct {
    int enabled;        // 0 = off (bit-exact bypass)
    int listen_db;      // 10..120 dB SPL: how loud it is at your ears
    int ref_db;         // 10..120 dB SPL: the level at which no correction is needed (83 = cinema)
    int strength_pct;   // 0..100: scales the whole correction
    int limit_db;       // 3..30: largest boost or cut at any frequency
    int extrapolate;    // evaluate the formula outside the standard's 20..90 phon range
    int keep_level;     // 1: no headroom cut (peaks go through a limiter), 0: volume lowered by the largest boost
    // 2026-12-14, from the ISO 226 Loudness APO (v19-v25); appended, so older field offsets stay put:
    int treble_mode;      // above 12.5 kHz (no ISO 226 data): 0 fade to flat, 1 hold the 12.5 kHz gain,
                          // 2 continue the 10 -> 12.5 kHz slope, never past the bass boost (the 20 Hz gain)
    int follow_volume;    // 1: listen_db is the level at full volume, and volume_db is added to it
    float volume_db;      // the followed volume in dB (0 = full, negative below); the app reads it
    int vinyl;            // the Vinyl feel stage, before the loudness filters
    int vinyl_amount_pct; // 0..300: tone and narrower stereo (100 = subtle; the top-end cut and the mid dip
                          // reach their full -2.5 / -1 dB only at 300)
    int vinyl_mono_hz;    // bass below this is mono (< 40 = off), up to 300
    int vinyl_warmth_pct; // 0..300: 2nd (and a little 3rd) harmonic, more on loud passages
    int vinyl_noise_pct;  // 0..100: surface noise (hiss, ticks, pops), only while there's sound
    int vinyl_wow_pct;    // 0..100: wow and flutter (adds about 2.4 ms of delay while on)
} PCLoudness;
#endif
