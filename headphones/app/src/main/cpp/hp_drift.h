// Clock-drift correction for the capture -> playback path. The capture runs on the phone's system clock and the
// headphones (USB, Bluetooth, the phone's own DAC) on theirs; the two never agree exactly, so without correction
// the output buffer slowly drains (a dropout every few minutes) or fills. hp_drift resamples the stereo output by a
// ratio within +-0.5 % (a windowed-sinc polyphase filter, so it is transparent), and VirtService steers the ratio
// to keep the output buffer at its target fill.
#ifndef HP_DRIFT_H
#define HP_DRIFT_H

typedef struct HPDrift HPDrift;

HPDrift *hp_drift_create(void);
void hp_drift_free(HPDrift *d);
// n interleaved stereo frames in; out gets up to maxout frames. ratio = output frames per input frame (clamped to
// 0.995..1.005). Returns the frames written (about n * ratio; the remainder carries over to the next call).
int hp_drift_run(HPDrift *d, const float *in, int n, double ratio, float *out, int maxout);

#endif
