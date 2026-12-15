package com.willpaulsmith.iso226player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Process;
import android.util.Log;

import com.willpaulsmith.hpvirt.Native;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Plays one file: Android's own decoders (MediaExtractor + MediaCodec: FLAC, MP3, AAC/M4A, WAV, Ogg Vorbis, Opus and
 * whatever else the phone decodes), any channel layout, into the engine (virtualiser or not, bass, Vinyl feel, ISO 226
 * loudness, limiter), stereo out through an AudioTrack at the file's own sample rate.
 */
final class PlayerEngine {
    private static final String TAG = "ISO226Player";

    interface Listener {
        void onEnded();
        void onError(String message);
    }

    private final Context ctx;
    private final Listener listener;
    private Thread thread;
    private volatile boolean stop, paused;
    private volatile long seekToUs = -1;
    private final Object pauseLock = new Object();

    // what's playing (for the screen)
    volatile long durationUs = 0;
    private volatile long baseUs = 0;      // position of the first frame written since the last (re)start
    private volatile AudioTrack track;
    private volatile int rate = 0, channels = 0;
    volatile String format = "";
    volatile boolean surround = false;     // the file has more than two channels with sound in them

    private volatile long engine = 0;
    private volatile int[] hp, loud;
    private volatile float volDb;
    private volatile boolean settingsDirty = true;

    PlayerEngine(Context c, Listener l) { ctx = c.getApplicationContext(); listener = l; }

    /** The engine settings (from Prefs) and the phone's volume (dB) for Adapt to the volume. */
    void settings(int[] hp, int[] loud, float volumeDb) {
        this.hp = hp;
        this.loud = loud;
        this.volDb = volumeDb;
        settingsDirty = true;
    }

    void start(Track t, long startMs, boolean play) {
        release();
        stop = false;
        paused = !play;
        seekToUs = startMs > 0 ? startMs * 1000 : -1;
        baseUs = Math.max(0, startMs) * 1000;
        durationUs = t.durationMs * 1000;
        surround = false;
        format = "";
        thread = new Thread(() -> run(t), "decode");
        thread.start();
    }

    void play() {
        synchronized (pauseLock) { paused = false; pauseLock.notifyAll(); }
        AudioTrack tr = track;
        if (tr != null) try { tr.play(); } catch (RuntimeException ignored) { }
    }

    void pause() {
        paused = true;
        AudioTrack tr = track;
        if (tr != null) try { tr.pause(); } catch (RuntimeException ignored) { }
    }

    boolean isPaused() { return paused; }

    void seekTo(long ms) {
        seekToUs = Math.max(0, ms) * 1000;
        synchronized (pauseLock) { pauseLock.notifyAll(); }
    }

    long positionMs() {
        AudioTrack tr = track;
        if (seekToUs >= 0) return seekToUs / 1000;
        if (tr == null || rate == 0) return baseUs / 1000;
        try {
            long head = tr.getPlaybackHeadPosition() & 0xffffffffL;
            return (baseUs + head * 1000000L / rate) / 1000;
        } catch (RuntimeException e) {
            return baseUs / 1000;
        }
    }

    void release() {
        stop = true;
        synchronized (pauseLock) { pauseLock.notifyAll(); }
        Thread t = thread;
        if (t != null && t != Thread.currentThread()) {
            try { t.join(2000); } catch (InterruptedException ignored) { }
        }
        thread = null;
    }

    // ---------------------------------------------------------------- the decode thread
    private void run(Track t) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(ctx, t.uri, null);
            int ti = -1;
            MediaFormat in = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { ti = i; in = f; break; }
            }
            if (ti < 0) throw new IllegalStateException("no audio in this file");
            ex.selectTrack(ti);
            if (in.containsKey(MediaFormat.KEY_DURATION)) durationUs = in.getLong(MediaFormat.KEY_DURATION);
            String mime = in.getString(MediaFormat.KEY_MIME);
            int bits = in.containsKey("bits-per-sample") ? in.getInteger("bits-per-sample")
                     : in.containsKey(MediaFormat.KEY_PCM_ENCODING) ? bitsOf(in.getInteger(MediaFormat.KEY_PCM_ENCODING)) : 0;
            codec = MediaCodec.createDecoderByType(mime);
            in.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);   // float out where the decoder can
            codec.configure(in, null, null, 0);
            codec.start();
            String codecName = codecLabel(mime);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            int enc = AudioFormat.ENCODING_PCM_16BIT;
            long mask = 0;
            float[] fin = new float[0], fout = new float[0];
            while (!stop) {
                // seek
                long sk = seekToUs;
                if (sk >= 0) {
                    ex.seekTo(sk, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                    codec.flush();
                    inputDone = false;
                    AudioTrack tr = track;
                    if (tr != null) { try { tr.pause(); tr.flush(); } catch (RuntimeException ignored) { } }
                    long at = ex.getSampleTime();
                    baseUs = at >= 0 ? at : sk;
                    if (tr != null) { tr.release(); track = null; }   // a fresh track: its position starts at 0 again
                    seekToUs = -1;
                }
                // paused: wait (the track is paused too)
                if (paused) {
                    synchronized (pauseLock) {
                        while (paused && !stop && seekToUs < 0) try { pauseLock.wait(200); } catch (InterruptedException ignored) { }
                    }
                    continue;
                }
                if (!inputDone) {
                    int ii = codec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer b = codec.getInputBuffer(ii);
                        int n = ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 5000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    int r = of.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    enc = of.containsKey(MediaFormat.KEY_PCM_ENCODING) ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                    mask = of.containsKey(MediaFormat.KEY_CHANNEL_MASK) ? (of.getInteger(MediaFormat.KEY_CHANNEL_MASK) & 0xffffffffL) >> 2 : 0;
                    if (Long.bitCount(mask) != ch) mask = 0;   // no usable mask: the engine takes the usual layout
                    if (bits == 0) bits = bitsOf(enc);
                    if (r != rate || ch != channels) {
                        if (track != null) { track.release(); track = null; }
                        if (engine != 0) { Native.free(engine); engine = 0; }
                        rate = r;
                        channels = ch;
                        engine = Native.create(r);
                        settingsDirty = true;
                    }
                    format = String.format(Locale.UK, "%s%s · %s kHz · %s", codecName, bits > 0 && lossless(mime) ? " " + bits + "-bit" : "",
                            khz(r), layoutName(ch));
                    continue;
                }
                if (oi < 0) continue;
                if (settingsDirty && engine != 0 && hp != null) {
                    settingsDirty = false;
                    Native.set(engine, hp, loud, volDb);
                }
                if (info.size > 0 && engine != 0) {
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    ob.order(ByteOrder.LITTLE_ENDIAN);
                    int bps = enc == AudioFormat.ENCODING_PCM_FLOAT || enc == 22 ? 4 : enc == 21 ? 3 : 2;
                    int samples = info.size / bps, frames = samples / channels;
                    if (fin.length < samples) fin = new float[samples];
                    if (fout.length < frames * 2) fout = new float[frames * 2];
                    toFloat(ob, enc, fin, samples);
                    codec.releaseOutputBuffer(oi, false);
                    if (track == null) track = openTrack(rate);
                    if (!paused && track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) try { track.play(); } catch (RuntimeException ignored) { }
                    Native.processLayout(engine, fin, channels, mask, fout, frames);
                    if (channels > 2 && Native.surroundSeen(engine)) surround = true;
                    int off = 0;
                    while (off < frames * 2 && !stop && seekToUs < 0) {
                        int w = track.write(fout, off, frames * 2 - off, AudioTrack.WRITE_NON_BLOCKING);
                        if (w < 0) throw new IllegalStateException("audio output error " + w);
                        off += w;
                        if (off < frames * 2) {
                            if (paused) {   // hold the rest until playing again
                                synchronized (pauseLock) {
                                    while (paused && !stop && seekToUs < 0) try { pauseLock.wait(200); } catch (InterruptedException ignored) { }
                                }
                            } else {
                                try { Thread.sleep(5); } catch (InterruptedException ignored) { }
                            }
                        }
                    }
                } else {
                    codec.releaseOutputBuffer(oi, false);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    // let the track play out what it holds, then say so
                    AudioTrack tr = track;
                    if (tr != null) {
                        long end = System.currentTimeMillis() + 3000;
                        int last = -1;
                        while (!stop && seekToUs < 0 && System.currentTimeMillis() < end) {
                            int head = tr.getPlaybackHeadPosition();
                            if (head == last && !paused) break;
                            last = head;
                            try { Thread.sleep(100); } catch (InterruptedException ignored) { }
                        }
                    }
                    if (!stop && seekToUs < 0) { listener.onEnded(); return; }
                }
            }
        } catch (Throwable e) {
            Log.e(TAG, "playback", e);
            if (!stop) listener.onError(e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (RuntimeException ignored) { }
            ex.release();
            AudioTrack tr = track;
            track = null;
            if (tr != null) { try { tr.stop(); } catch (RuntimeException ignored) { } tr.release(); }
            if (engine != 0) { Native.free(engine); engine = 0; }
            rate = channels = 0;
        }
    }

    private AudioTrack openTrack(int r) {
        AudioFormat f = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(r)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
        int min = AudioTrack.getMinBufferSize(r, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(f).setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(Math.max(min * 2, r / 5 * 8))   // ~200 ms
                .build();
        if (!paused) t.play();
        return t;
    }

    private static void toFloat(ByteBuffer b, int enc, float[] out, int n) {
        switch (enc) {
            case AudioFormat.ENCODING_PCM_FLOAT:
                b.asFloatBuffer().get(out, 0, n);
                break;
            case 22:   // 32-bit integer
                for (int i = 0; i < n; i++) out[i] = b.getInt() / 2147483648f;
                break;
            case 21:   // 24-bit packed
                for (int i = 0; i < n; i++) {
                    int lo = b.get() & 0xff, mid = b.get() & 0xff, hi = b.get();
                    out[i] = ((hi << 16) | (mid << 8) | lo) / 8388608f;
                }
                break;
            default:   // 16-bit
                for (int i = 0; i < n; i++) out[i] = b.getShort() / 32768f;
        }
    }

    private static int bitsOf(int enc) {
        return enc == AudioFormat.ENCODING_PCM_FLOAT ? 0 : enc == 22 ? 32 : enc == 21 ? 24 : enc == AudioFormat.ENCODING_PCM_8BIT ? 8 : 16;
    }

    private static boolean lossless(String mime) {
        return mime.contains("flac") || mime.contains("raw") || mime.contains("alac") || mime.contains("wav");
    }

    private static String codecLabel(String mime) {
        String m = mime.substring(mime.indexOf('/') + 1).toLowerCase(Locale.ROOT);
        switch (m) {
            case "mpeg": return "MP3";
            case "mp4a-latm": return "AAC";
            case "raw": return "PCM";
            case "vorbis": return "Vorbis";
            case "opus": return "Opus";
            case "flac": return "FLAC";
            case "alac": return "ALAC";
            case "ac3": return "Dolby Digital";
            case "eac3": return "Dolby Digital Plus";
            default: return m.toUpperCase(Locale.ROOT);
        }
    }

    private static String khz(int r) {
        return r % 1000 == 0 ? String.valueOf(r / 1000) : String.format(Locale.UK, "%.1f", r / 1000.0);
    }

    static String layoutName(int ch) {
        switch (ch) {
            case 1: return "mono";
            case 2: return "stereo";
            case 6: return "5.1";
            case 8: return "7.1";
            default: return ch + " channels";
        }
    }
}
