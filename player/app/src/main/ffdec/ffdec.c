// FFmpeg decoder for ISO 226 Player (see ffdec.h).
#include "ffdec.h"

#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>

#define IOBUF 65536

typedef struct {
    int fd;
    int64_t size;
} FdIO;

static int fd_read(void *op, uint8_t *buf, int n) {
    FdIO *f = op;
    ssize_t r;
    do r = read(f->fd, buf, (size_t)n); while (r < 0 && errno == EINTR);
    if (r == 0) return AVERROR_EOF;
    return r < 0 ? AVERROR(errno) : (int)r;
}

static int64_t fd_seek(void *op, int64_t off, int whence) {
    FdIO *f = op;
    if (whence & AVSEEK_SIZE) return f->size >= 0 ? f->size : AVERROR(ENOSYS);
    whence &= ~AVSEEK_FORCE;
    off_t r = lseek(f->fd, (off_t)off, whence);
    return r < 0 ? AVERROR(errno) : (int64_t)r;
}

typedef struct {
    FdIO io;
    AVIOContext *avio;
    AVFormatContext *fmt;
} Input;

static void input_close(Input *in) {
    if (in->fmt) avformat_close_input(&in->fmt);
    if (in->avio) { av_freep(&in->avio->buffer); avio_context_free(&in->avio); }
}

static int input_open(Input *in, int fd) {
    memset(in, 0, sizeof(*in));
    in->io.fd = fd;
    struct stat st;
    in->io.size = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) ? (int64_t)st.st_size : -1;
    lseek(fd, 0, SEEK_SET);
    uint8_t *buf = av_malloc(IOBUF);
    if (!buf) return AVERROR(ENOMEM);
    in->avio = avio_alloc_context(buf, IOBUF, 0, &in->io, fd_read, NULL, fd_seek);
    if (!in->avio) { av_free(buf); return AVERROR(ENOMEM); }
    in->fmt = avformat_alloc_context();
    if (!in->fmt) { input_close(in); return AVERROR(ENOMEM); }
    in->fmt->pb = in->avio;
    in->fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    int r = avformat_open_input(&in->fmt, NULL, NULL, NULL);
    if (r < 0) { in->fmt = NULL; input_close(in); return r; }
    r = avformat_find_stream_info(in->fmt, NULL);
    if (r < 0) { input_close(in); return r; }
    return 0;
}

struct FFDec {
    Input in;
    int si;                     // the audio stream
    AVCodecContext *dec;
    AVPacket *pkt;
    AVFrame *frame;
    SwrContext *swr;
    int swr_rate, swr_fmt;      // what swr was set up for (input side)
    AVChannelLayout layout;     // input and output layout
    int rate, out_rate, channels;
    int64_t duration_us;
    int bits;
    float *fifo;                // decoded, converted, not yet read (interleaved)
    int fifo_len, fifo_cap;     // in frames
    int eof, draining;
    char codec[32];
};

static void set_layout(FFDec *d, const AVChannelLayout *src, int nch) {
    av_channel_layout_uninit(&d->layout);
    if (src && src->order == AV_CHANNEL_ORDER_NATIVE && src->nb_channels == nch) av_channel_layout_copy(&d->layout, src);
    else av_channel_layout_default(&d->layout, nch);
}

FFDec *ffd_open(int fd, char *err, int errlen) {
    FFDec *d = calloc(1, sizeof(FFDec));
    if (!d) return NULL;
    int r = input_open(&d->in, fd);
    if (r < 0) {
        if (err) av_strerror(r, err, (size_t)errlen);
        free(d);
        return NULL;
    }
    d->si = av_find_best_stream(d->in.fmt, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
    const AVCodec *c = NULL;
    if (d->si >= 0) c = avcodec_find_decoder(d->in.fmt->streams[d->si]->codecpar->codec_id);
    if (d->si < 0 || !c) {
        if (err) snprintf(err, (size_t)errlen, d->si < 0 ? "no audio in this file" : "no decoder for this audio");
        ffd_close(d);
        return NULL;
    }
    AVStream *st = d->in.fmt->streams[d->si];
    for (unsigned i = 0; i < d->in.fmt->nb_streams; i++)
        if ((int)i != d->si) d->in.fmt->streams[i]->discard = AVDISCARD_ALL;
    d->dec = avcodec_alloc_context3(c);
    avcodec_parameters_to_context(d->dec, st->codecpar);
    d->dec->pkt_timebase = st->time_base;
    r = avcodec_open2(d->dec, c, NULL);
    if (r < 0) {
        if (err) av_strerror(r, err, (size_t)errlen);
        ffd_close(d);
        return NULL;
    }
    snprintf(d->codec, sizeof d->codec, "%s", c->name);
    d->pkt = av_packet_alloc();
    d->frame = av_frame_alloc();
    d->channels = d->dec->ch_layout.nb_channels > 0 ? d->dec->ch_layout.nb_channels : st->codecpar->ch_layout.nb_channels;
    if (d->channels <= 0) d->channels = 2;
    set_layout(d, &d->dec->ch_layout, d->channels);
    d->rate = d->dec->sample_rate > 0 ? d->dec->sample_rate : 44100;
    d->out_rate = d->rate;
    // processed at 96 kHz at most (192 -> 96, 176.4 -> 88.2, DSD -> 88.2): nothing the engine does is above 20 kHz,
    // and 192 kHz would cost twice the processing for nothing
    while (d->out_rate > 96000) d->out_rate /= 2;
    d->duration_us = d->in.fmt->duration > 0 ? d->in.fmt->duration
                   : st->duration > 0 ? av_rescale_q(st->duration, st->time_base, AV_TIME_BASE_Q) : 0;
    d->bits = st->codecpar->bits_per_raw_sample > 0 ? st->codecpar->bits_per_raw_sample
            : av_get_bits_per_sample(st->codecpar->codec_id);
    if (strncmp(d->codec, "dsd", 3) == 0) d->bits = 1;
    d->swr_rate = -1;
    return d;
}

void ffd_close(FFDec *d) {
    if (!d) return;
    swr_free(&d->swr);
    av_frame_free(&d->frame);
    av_packet_free(&d->pkt);
    avcodec_free_context(&d->dec);
    input_close(&d->in);
    av_channel_layout_uninit(&d->layout);
    free(d->fifo);
    free(d);
}

int ffd_rate(const FFDec *d) { return d->out_rate; }
int ffd_channels(const FFDec *d) { return d->channels; }
uint64_t ffd_mask(const FFDec *d) { return d->layout.order == AV_CHANNEL_ORDER_NATIVE ? d->layout.u.mask : 0; }
int64_t ffd_duration_us(const FFDec *d) { return d->duration_us; }
int ffd_bits(const FFDec *d) { return d->bits; }
const char *ffd_codec(const FFDec *d) { return d->codec; }

static int fifo_room(FFDec *d, int frames) {
    if (d->fifo_len + frames <= d->fifo_cap) return 0;
    int cap = d->fifo_cap ? d->fifo_cap : 4096;
    while (cap < d->fifo_len + frames) cap *= 2;
    float *n = realloc(d->fifo, sizeof(float) * (size_t)cap * d->channels);
    if (!n) return AVERROR(ENOMEM);
    d->fifo = n;
    d->fifo_cap = cap;
    return 0;
}

// One decoded frame through swr into the fifo (f NULL: flush swr's delay at the end).
static int convert(FFDec *d, AVFrame *f) {
    if (f) {
        int nch = f->ch_layout.nb_channels;
        if (nch != d->channels) return 0;   // a channel count change mid-stream: skip (rare; would need a reopen)
        if (!d->swr || f->sample_rate != d->swr_rate || f->format != d->swr_fmt) {
            swr_free(&d->swr);
            AVChannelLayout in;
            memset(&in, 0, sizeof in);
            if (f->ch_layout.order == AV_CHANNEL_ORDER_NATIVE) av_channel_layout_copy(&in, &f->ch_layout);
            else av_channel_layout_default(&in, nch);
            int r = swr_alloc_set_opts2(&d->swr, &d->layout, AV_SAMPLE_FMT_FLT, d->out_rate, &in, f->format, f->sample_rate, 0, NULL);
            av_channel_layout_uninit(&in);
            if (r < 0 || swr_init(d->swr) < 0) { swr_free(&d->swr); return AVERROR(EINVAL); }
            d->swr_rate = f->sample_rate;
            d->swr_fmt = f->format;
        }
    }
    if (!d->swr) return 0;
    int want = (int)swr_get_out_samples(d->swr, f ? f->nb_samples : 0) + 32;
    int r = fifo_room(d, want);
    if (r < 0) return r;
    uint8_t *out[1] = {(uint8_t *)(d->fifo + (size_t)d->fifo_len * d->channels)};
    int n = swr_convert(d->swr, out, want, f ? (const uint8_t **)f->extended_data : NULL, f ? f->nb_samples : 0);
    if (n < 0) return n;
    d->fifo_len += n;
    return 0;
}

// Decode until the fifo holds something, or the end.
static int fill(FFDec *d) {
    while (d->fifo_len == 0 && !d->eof) {
        int r = avcodec_receive_frame(d->dec, d->frame);
        if (r == 0) {
            r = convert(d, d->frame);
            av_frame_unref(d->frame);
            if (r < 0) return r;
            continue;
        }
        if (r == AVERROR_EOF) {
            convert(d, NULL);   // what swr still holds
            d->eof = 1;
            break;
        }
        if (r != AVERROR(EAGAIN)) return r;
        if (d->draining) continue;
        r = av_read_frame(d->in.fmt, d->pkt);
        if (r == AVERROR_EOF || (r < 0 && avio_feof(d->in.fmt->pb))) {
            avcodec_send_packet(d->dec, NULL);
            d->draining = 1;
            continue;
        }
        if (r < 0) return r;
        if (d->pkt->stream_index == d->si) {
            r = avcodec_send_packet(d->dec, d->pkt);
            if (r < 0 && r != AVERROR(EAGAIN) && r != AVERROR_INVALIDDATA) { av_packet_unref(d->pkt); return r; }
        }
        av_packet_unref(d->pkt);
    }
    return 0;
}

int ffd_read(FFDec *d, float *out, int max_frames) {
    int r = fill(d);
    if (r < 0) return r;
    int n = d->fifo_len < max_frames ? d->fifo_len : max_frames;
    if (n <= 0) return 0;
    size_t ch = (size_t)d->channels;
    memcpy(out, d->fifo, sizeof(float) * n * ch);
    memmove(d->fifo, d->fifo + n * ch, sizeof(float) * (d->fifo_len - n) * ch);
    d->fifo_len -= n;
    return n;
}

int64_t ffd_seek(FFDec *d, int64_t us) {
    if (us < 0) us = 0;
    AVStream *st = d->in.fmt->streams[d->si];
    int64_t ts = av_rescale_q(us, AV_TIME_BASE_Q, st->time_base);
    if (st->start_time != AV_NOPTS_VALUE) ts += st->start_time;
    int r = av_seek_frame(d->in.fmt, d->si, ts, AVSEEK_FLAG_BACKWARD);
    if (r < 0) r = av_seek_frame(d->in.fmt, -1, us, AVSEEK_FLAG_BACKWARD);
    avcodec_flush_buffers(d->dec);
    swr_free(&d->swr);
    d->swr_rate = -1;
    d->fifo_len = 0;
    d->eof = d->draining = 0;
    if (r < 0) return -1;
    // where it landed: the next packet's time
    return us;
}

int ffd_tags(int fd, char *title, char *artist, char *album, int *track, int64_t *duration_us, int len) {
    Input in;
    title[0] = artist[0] = album[0] = 0;
    *track = 0;
    *duration_us = 0;
    if (input_open(&in, fd) < 0) return -1;
    AVDictionary *dicts[2] = {in.fmt->metadata, NULL};
    int si = av_find_best_stream(in.fmt, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
    if (si >= 0) dicts[1] = in.fmt->streams[si]->metadata;   // Ogg and some others tag the stream
    const char *keys[4] = {"title", "artist", "album", "track"};
    char *outs[3] = {title, artist, album};
    for (int k = 0; k < 4; k++)
        for (int i = 0; i < 2; i++) {
            const AVDictionaryEntry *e = dicts[i] ? av_dict_get(dicts[i], keys[k], NULL, 0) : NULL;
            if (!e && k == 1 && dicts[i]) e = av_dict_get(dicts[i], "album_artist", NULL, 0);
            if (!e) continue;
            if (k < 3) snprintf(outs[k], (size_t)len, "%s", e->value);
            else *track = atoi(e->value);
            break;
        }
    *duration_us = in.fmt->duration > 0 ? in.fmt->duration : 0;
    input_close(&in);
    return 0;
}

uint8_t *ffd_cover(int fd, int *size) {
    Input in;
    *size = 0;
    if (input_open(&in, fd) < 0) return NULL;
    uint8_t *out = NULL;
    for (unsigned i = 0; i < in.fmt->nb_streams; i++) {
        AVStream *s = in.fmt->streams[i];
        if ((s->disposition & AV_DISPOSITION_ATTACHED_PIC) && s->attached_pic.size > 0) {
            out = malloc((size_t)s->attached_pic.size);
            if (out) { memcpy(out, s->attached_pic.data, (size_t)s->attached_pic.size); *size = s->attached_pic.size; }
            break;
        }
    }
    input_close(&in);
    return out;
}
