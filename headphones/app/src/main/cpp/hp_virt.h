// Headphone virtualiser: stereo in, binaural stereo out, as if from two loudspeakers at +-30 degrees in a room.
//
// The chain (hp_process, interleaved float stereo, in place):
//   Vinyl feel (pc_loudness.c, before everything: it shapes the "record") -> bass shelf (100 Hz)
//   -> virtualiser (head model + early reflections + late reverb) -> ISO 226 loudness (pc_loudness.c)
//   -> limiter (linked, no latency, -1 dBFS)
//
// The virtualiser:
//   * Head: Brown & Duda's spherical-head model (1998): a first-order head-shadow filter and the
//     interaural time delay for each ear, from the angle between the source and the ear.
//   * Direct sound from two speakers at -30 / +30 degrees.
//   * Early reflections: the six first-order image sources of each speaker in a shoebox room, each
//     with its own delay, 1/r level, wall loss (level and a top-end roll-off) and direction at the ears.
//   * Late reverb: an 8-line feedback delay network (Hadamard), decay time and line lengths from the
//     room, decorrelated left and right ear outputs.
//   * The direct + early mix is levelled so a centred mono signal comes out at 0 dB in the mids, and a
//     high shelf evens out the head model's top-end loss for it.
// Room sizes: 0 small (study), 1 medium (living room), 2 large (hall). Changing a setting crossfades
// from the old design to the new one over ~85 ms.
#ifndef HP_VIRT_H
#define HP_VIRT_H

#include "pc_loudness.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    int virt;            // 0 = no virtualisation (plain stereo), 1 = on
    int room;            // 0 small, 1 medium, 2 large
    int room_pct;        // 0..100: level of the room (reflections + reverb); 0 = head model only
    float bass_db;       // -12..+12: low shelf at 100 Hz
} HPSettings;

typedef struct HPChain HPChain;

HPChain *hp_create(int rate);
void hp_free(HPChain *c);
// Thread-safe against hp_process (applied at the start of the next block).
void hp_set(HPChain *c, const HPSettings *s, const PCLoudness *l);
// Interleaved float stereo, in place.
void hp_process(HPChain *c, float *buf, int frames);
// Output peak since the last call (linear), and whether the limiter acted.
float hp_peak(HPChain *c, int *limited);

// For the settings graph: the bass shelf's response (dB) at f.
double hp_bass_db(float bass_db, int rate, double f);

#ifdef __cplusplus
}
#endif
#endif
