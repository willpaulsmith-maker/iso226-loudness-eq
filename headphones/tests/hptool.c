// hptool <in.f32> <out.f32> <rate> [ch=2 (input channels; 6 = 5.1, 8 = 7.1) virt=1 room=1 roompct=70 bass=0 loud=0 listen=60 ref=83 vinyl=0 vamount=100 treble=0 block=960
//         vocal=0 (percent) model=0 (1 BRIR) beq=1 brir=<raw f32 file> brirch=14 brirrate=48000 mswap=<frame: toggle the model>]
// Raw interleaved float stereo in and out (ffmpeg -f f32le -ac 2).
#include "hp_virt.h"   // build: see .github/workflows/headphones.yml
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
int main(int argc, char **argv) {
    if (argc < 4) return 2;
    FILE *fi = fopen(argv[1], "rb"), *fo = fopen(argv[2], "wb");
    int rate = atoi(argv[3]);
    HPSettings s = {1, 1, 70, 0, 0, 1};
    const char *brir = NULL;
    int brirch = 14, brirrate = 48000, mswap = -1;
    PCLoudness l; memset(&l, 0, sizeof l);
    l.listen_db = 60; l.ref_db = 83; l.strength_pct = 100; l.limit_db = 15; l.extrapolate = 1; l.keep_level = 1;
    l.vinyl_amount_pct = 100; l.vinyl_mono_hz = 150; l.vinyl_warmth_pct = 30;
    int block = 960, swap = -1, ch = 2;
    for (int i = 4; i < argc; i++) {
        char k[32]; double v;
        if (!strncmp(argv[i], "brir=", 5)) { brir = argv[i] + 5; continue; }
        if (sscanf(argv[i], "%31[^=]=%lf", k, &v) != 2) continue;
        if (!strcmp(k, "virt")) s.virt = (int)v; else if (!strcmp(k, "room")) s.room = (int)v;
        else if (!strcmp(k, "roompct")) s.room_pct = (int)v; else if (!strcmp(k, "bass")) s.bass_db = (float)v;
        else if (!strcmp(k, "loud")) l.enabled = (int)v; else if (!strcmp(k, "listen")) l.listen_db = (int)v;
        else if (!strcmp(k, "ref")) l.ref_db = (int)v; else if (!strcmp(k, "vinyl")) l.vinyl = (int)v;
        else if (!strcmp(k, "vamount")) l.vinyl_amount_pct = (int)v; else if (!strcmp(k, "treble")) l.treble_mode = (int)v; else if (!strcmp(k, "vwow")) l.vinyl_wow_pct = (int)v; else if (!strcmp(k, "vnoise")) l.vinyl_noise_pct = (int)v;
        else if (!strcmp(k, "block")) block = (int)v; else if (!strcmp(k, "swap")) swap = (int)v; else if (!strcmp(k, "ch")) ch = (int)v;
        else if (!strcmp(k, "model")) s.model = (int)v; else if (!strcmp(k, "pre")) s.pre_db = (float)v; else if (!strcmp(k, "vocal")) s.vocal_pct = (int)v; else if (!strcmp(k, "beq")) s.brir_eq = (int)v;
        else if (!strcmp(k, "brirch")) brirch = (int)v; else if (!strcmp(k, "brirrate")) brirrate = (int)v;
        else if (!strcmp(k, "mswap")) mswap = (int)v;
    }
    HPChain *c = hp_create(rate);
    if (brir) {
        FILE *fb = fopen(brir, "rb");
        if (!fb) { fprintf(stderr, "no %s\n", brir); return 1; }
        fseek(fb, 0, SEEK_END); long bytes = ftell(fb); fseek(fb, 0, SEEK_SET);
        float *d = malloc(bytes); if (fread(d, 1, bytes, fb) != (size_t)bytes) bytes = 0; fclose(fb);
        char err[300];
        clock_t tb = clock();
        if (hp_set_brir(c, d, brirch, (int)(bytes / 4 / brirch), brirrate, err, sizeof err)) { fprintf(stderr, "brir: %s\n", err); return 1; }
        fprintf(stderr, "brir loaded in %.0f ms\n", 1000.0 * (clock() - tb) / CLOCKS_PER_SEC);
        free(d);
    }
    hp_set(c, &s, &l);
    float *b = malloc(sizeof(float) * ch * block), *o = malloc(sizeof(float) * 2 * block);
    size_t n; long total = 0;
    clock_t t0 = clock();
    while ((n = fread(b, sizeof(float) * ch, block, fi)) > 0) { if (swap >= 0 && total >= swap) { s.virt = !s.virt; s.room = 2; hp_set(c, &s, &l); swap = -1; }
        if (mswap >= 0 && total >= mswap) { s.model = !s.model; hp_set(c, &s, &l); mswap = -1; }
        hp_process_mc(c, b, ch, 0, o, (int)n); fwrite(o, sizeof(float) * 2, n, fo); total += n; }
    double sec = (double)(clock() - t0) / CLOCKS_PER_SEC;
    fprintf(stderr, "%ld frames, %.3f s CPU (%.1fx real time)\n", total, sec, total / (double)rate / (sec > 0 ? sec : 1e-9));
    hp_free(c); fclose(fi); fclose(fo); return 0;
}
