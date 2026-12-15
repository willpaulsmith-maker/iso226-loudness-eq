// FFmpeg decoder for ISO 226 Player: any file FFmpeg can read (DSD, APE, WavPack, ALAC, TrueHD, DTS, WMA, Musepack...),
// read from a file descriptor (Android hands content as descriptors), decoded to interleaved float at the file's own
// rate (halved while above 96 kHz: 192 -> 96, 176.4 -> 88.2, DSD -> 88.2) in the file's own channel layout.
#ifndef FFDEC_H
#define FFDEC_H
#include <stdint.h>

typedef struct FFDec FFDec;

// fd stays the caller's (not closed here); its file position is used by the decoder.
FFDec *ffd_open(int fd, char *err, int errlen);
void ffd_close(FFDec *d);
int ffd_rate(const FFDec *d);
int ffd_channels(const FFDec *d);
uint64_t ffd_mask(const FFDec *d);          // WAVE / FFmpeg channel bits, 0 if unknown
int64_t ffd_duration_us(const FFDec *d);
int ffd_bits(const FFDec *d);               // source bit depth, 0 for lossy / unknown
const char *ffd_codec(const FFDec *d);      // e.g. "flac", "dsd_lsbf_planar"
// Up to max_frames frames into out (channels * frames floats). Returns frames, 0 at the end, < 0 on error.
int ffd_read(FFDec *d, float *out, int max_frames);
// Returns the position reached (us).
int64_t ffd_seek(FFDec *d, int64_t us);

// Tags (title, artist, album, track number) into the buffers (each `len` long; empty if missing); 0 on success.
int ffd_tags(int fd, char *title, char *artist, char *album, int *track, int64_t *duration_us, int len);
// The embedded picture (JPEG / PNG bytes, malloc'd: free it), or NULL.
uint8_t *ffd_cover(int fd, int *size);
#endif
