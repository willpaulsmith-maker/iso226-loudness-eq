package com.willpaulsmith.iso226player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;

import com.willpaulsmith.hpvirt.Native;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Plays one file: decoded by Android (MediaExtractor + MediaCodec) or by FFmpeg (FFDecoder: what Android can't play,
 * or everything when the setting asks for it), any channel layout, into the engine (virtualiser or not, bass, Vinyl
 * feel, ISO 226 loudness, limiter), stereo out through an AudioTrack at the file's own sample rate.
 */
final class PlayerEngine {
    private static final String TAG = "ISO226Player";

    interface Listener {
        void onEnded();
        void onError(String message);
    }

    /** Stop or seek: leave the current output loop. */
    private static final class Interrupted extends Exception {
        Interrupted() { super(null, null, false, false); }
    }

    private final Context ctx;
    private final Listener listener;
    private Thread thread;
    private volatile boolean stop, paused;
    private volatile long seekToUs = -1;
    private final Object pauseLock = new Object();

    volatile long durationUs = 0;
    private volatile long baseUs = 0;      // position of the first frame written to the current output
    private volatile AudioTrack track;
    private volatile int rate = 0, channels = 0;
    private long mask = 0;
    volatile String format = "";
    volatile boolean surround = false;
    volatile int upmixState = 0;          // Native.upmixState, for the Playing tab
    int channelsNow() { return channels; }
    volatile String decoder = "";          // "Android" or "FFmpeg"

    private volatile long engine = 0;
    private volatile int[] hp, loud;
    private volatile float volDb;
    private volatile boolean settingsDirty = true;
    private volatile boolean ffmpegFirst = true;
    private volatile Brir.Data brir;          // the BRIR set (the engine takes it at the next block)
    private volatile boolean brirDirty = false;
    volatile String brirError = null;

    PlayerEngine(Context c, Listener l) { ctx = c.getApplicationContext(); listener = l; }

    void settings(int[] hp, int[] loud, float volumeDb, boolean ffmpegFirst) {
        this.hp = hp;
        this.loud = loud;
        this.volDb = volumeDb;
        this.ffmpegFirst = ffmpegFirst;
        settingsDirty = true;
    }

    /** A new BRIR set (null: none; the measured model then falls back to the modelled room). */
    void brir(Brir.Data d) {
        brir = d;
        brirDirty = true;
    }

    void start(Track t, long startMs, boolean play) {
        release();
        stop = false;
        paused = !play;
        seekToUs = startMs > 0 ? startMs * 1000 : -1;
        baseUs = Math.max(0, startMs) * 1000;
        durationUs = t.durationMs * 1000;
        surround = false;
        upmixState = 0;
        format = "";
        decoder = "";
        framesIn = 0;
        peakIn = peakOut = 0;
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
        Log.i(TAG, "decoding " + t.uri + (ffmpegFirst ? ", FFmpeg first" : ", Android's first"));
        try {
            // the chosen decoder first; if it can't play the file (before anything is heard), the other one
            boolean ff = ffmpegFirst && FFDecoder.available;
            try {
                if (ff) runFfmpeg(t); else runAndroid(t, false);
            } catch (Interrupted e) {
                throw e;
            } catch (Throwable e) {
                Log.w(TAG, (ff ? "FFmpeg" : "Android's decoder") + ": " + e);
                if (framesIn > 0 || stop || (!ff && !FFDecoder.available)) throw e;
                if (ff) runAndroid(t, true); else runFfmpeg(t);
            }
        } catch (Interrupted ignored) {
        } catch (Throwable e) {
            Log.e(TAG, "playback", e);
            if (!stop) listener.onError(e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            AudioTrack tr = track;
            track = null;
            if (tr != null) { try { tr.stop(); } catch (RuntimeException ignored) { } tr.release(); }
            if (engine != 0) { Native.free(engine); engine = 0; }
            rate = channels = 0;
        }
    }

    /** Android's decoders. Throws if it can't play the file (before anything is heard, FFmpeg then tries). */
    /** lastResort: FFmpeg has had its go, so play above 96 kHz too (processed at the file's own rate). */
    private void runAndroid(Track t, boolean lastResort) throws Exception {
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
            if (ti < 0) throw new IllegalStateException("no audio Android can read in this file");
            if (!lastResort && in.containsKey(MediaFormat.KEY_SAMPLE_RATE) && in.getInteger(MediaFormat.KEY_SAMPLE_RATE) > 96000
                    && FFDecoder.available)
                throw new IllegalStateException("above 96 kHz: FFmpeg plays it, resampled to 96 / 88.2 kHz");
            ex.selectTrack(ti);
            if (in.containsKey(MediaFormat.KEY_DURATION)) durationUs = in.getLong(MediaFormat.KEY_DURATION);
            String mime = in.getString(MediaFormat.KEY_MIME);
            int bits = in.containsKey("bits-per-sample") ? in.getInteger("bits-per-sample")
                     : in.containsKey(MediaFormat.KEY_PCM_ENCODING) ? bitsOf(in.getInteger(MediaFormat.KEY_PCM_ENCODING)) : 0;
            codec = MediaCodec.createDecoderByType(mime);
            // (no float request: Android's FLAC and raw PCM decoders said they gave float but sent integers, which
            //  played as silence; the output format below says what really comes)
            codec.configure(in, null, null, 0);
            codec.start();
            decoder = "Android";
            String label = codecLabel(mime);
            boolean lossless = mime.contains("flac") || mime.contains("raw") || mime.contains("alac") || mime.contains("wav");

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            int enc = AudioFormat.ENCODING_PCM_16BIT;
            float[] fin = new float[0];
            while (!stop) {
                long sk = seekToUs;
                if (sk >= 0) {
                    ex.seekTo(sk, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                    codec.flush();
                    inputDone = false;
                    long at = ex.getSampleTime();
                    newOutputAt(at >= 0 ? at : sk);
                }
                waitWhilePaused();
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
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || (oi >= 0 && engine == 0)) {
                    // (some decoders hand over audio without announcing its format first: take it from the codec)
                    MediaFormat of = codec.getOutputFormat();
                    int r = of.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? of.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
                    int ch = of.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
                    enc = of.containsKey(MediaFormat.KEY_PCM_ENCODING) ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                    long m = of.containsKey(MediaFormat.KEY_CHANNEL_MASK) ? (of.getInteger(MediaFormat.KEY_CHANNEL_MASK) & 0xffffffffL) >> 2 : 0;
                    if (bits == 0) bits = bitsOf(enc);
                    setFormat(r, ch, m, String.format(Locale.UK, "%s%s", label, bits > 0 && lossless ? " " + bits + "-bit" : ""));
                    Log.i(TAG, "format (Android " + codec.getName() + "): " + of + ", encoding " + enc);
                    if (oi < 0) continue;
                }
                if (oi < 0) continue;
                if (info.size > 0) {
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    ob.order(ByteOrder.LITTLE_ENDIAN);
                    int bps = enc == AudioFormat.ENCODING_PCM_FLOAT || enc == 22 ? 4 : enc == 21 ? 3 : 2;
                    int samples = info.size / bps, frames = samples / channels;
                    if (fin.length < samples) fin = new float[samples];
                    toFloat(ob, enc, fin, samples);
                    codec.releaseOutputBuffer(oi, false);
                    try { deliver(fin, frames); } catch (Interrupted e) { if (stop) throw e; }
                } else {
                    codec.releaseOutputBuffer(oi, false);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 && seekToUs < 0) {
                    playOut();
                    return;
                }
            }
            throw new Interrupted();
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (RuntimeException ignored) { }
            ex.release();
        }
    }

    /** FFmpeg's decoders. */
    private void runFfmpeg(Track t) throws Exception {
        try (ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(t.uri, "r")) {
            if (pfd == null) throw new IllegalStateException("couldn't open the file");
            String[] err = new String[1];
            long h = FFDecoder.open(pfd.getFd(), err);
            if (h == 0) throw new IllegalStateException(err[0] == null || err[0].isEmpty() ? "FFmpeg couldn't read this file" : err[0]);
            try {
                decoder = "FFmpeg";
                long d = FFDecoder.durationUs(h);
                if (d > 0) durationUs = d;
                String codec = FFDecoder.codec(h);
                int bits = FFDecoder.bits(h), r = FFDecoder.rate(h), ch = FFDecoder.channels(h);
                String label = FFDecoder.label(codec);
                if (bits == 1) label = "DSD";
                else if (bits > 0 && !codec.startsWith("mp") && !codec.startsWith("aac") && !codec.equals("opus")
                         && !codec.equals("vorbis") && !codec.startsWith("ac3") && !codec.equals("eac3") && !codec.equals("dca")
                         && !codec.startsWith("wma") && !codec.startsWith("atrac"))
                    label += " " + bits + "-bit";
                setFormat(r, ch, FFDecoder.mask(h), label);
                Log.i(TAG, "format (FFmpeg " + codec + "): " + format);
                if (seekToUs < 0 && baseUs > 0) seekToUs = baseUs;
                float[] buf = new float[2048 * Math.max(1, ch)];
                while (!stop) {
                    long sk = seekToUs;
                    if (sk >= 0) {
                        FFDecoder.seek(h, sk);
                        newOutputAt(sk);
                    }
                    waitWhilePaused();
                    int n = FFDecoder.read(h, buf, 2048);
                    if (n < 0) throw new IllegalStateException("FFmpeg decoding error " + n);
                    if (n == 0) {
                        if (seekToUs >= 0) continue;
                        // opened, but no audio came out at all: let Android's decoder try (FFmpeg's FLAC reader can't
                        // find the frames of some extreme files, such as 24-bit 192 kHz 5.1 noise)
                        if (framesIn == 0 && baseUs == 0) throw new IllegalStateException("FFmpeg found no audio in this file");
                        playOut();
                        return;
                    }
                    try { deliver(buf, n); } catch (Interrupted e) { if (stop) throw e; }
                }
                throw new Interrupted();
            } finally {
                FFDecoder.close(h);
            }
        }
    }

    // ---------------------------------------------------------------- shared output
    private void setFormat(int r, int ch, long m, String label) {
        if (Long.bitCount(m) != ch || ch <= 2) m = 0;   // the engine's usual layout (mono = centre, stereo = front pair)
        mask = m;
        if (r != rate || ch != channels || engine == 0) {
            AudioTrack tr = track;
            track = null;
            if (tr != null) tr.release();
            if (engine != 0) { Native.free(engine); engine = 0; }
            rate = r;
            channels = ch;
            engine = Native.create(r);
            settingsDirty = true;
            brirDirty = true;
        }
        format = String.format(Locale.UK, "%s · %s kHz · %s", label, khz(r), layoutName(ch));
    }

    /** After a seek: a fresh output whose position starts at `us`. */
    private void newOutputAt(long us) {
        AudioTrack tr = track;
        track = null;
        if (tr != null) { try { tr.pause(); tr.flush(); } catch (RuntimeException ignored) { } tr.release(); }
        baseUs = us;
        seekToUs = -1;
    }

    private void waitWhilePaused() {
        synchronized (pauseLock) {
            while (paused && !stop && seekToUs < 0) try { pauseLock.wait(200); } catch (InterruptedException ignored) { }
        }
    }

    private float[] fout = new float[0];

    /** One decoded block through the engine to the output; throws Interrupted on stop or seek. */
    private void deliver(float[] fin, int frames) throws Interrupted {
        if (engine == 0 || frames <= 0) return;
        Brir.Data b = brir;
        if (brirDirty && b != null) {   // before the settings, so a measured room starts with its set
            brirDirty = false;
            long t0 = System.nanoTime();
            String err = Native.setBrir(engine, b.pcm, b.ch, b.rate);
            brirError = err;
            Log.i(TAG, "brir: " + (err == null ? b.describe() : err) + String.format(Locale.UK, " (%.0f ms)", (System.nanoTime() - t0) / 1e6));
        }
        if (settingsDirty && hp != null) {
            settingsDirty = false;
            Native.set(engine, hp, loud, volDb);
        }
        int samples = frames * channels;
        if (fout.length < frames * 2) fout = new float[frames * 2];
        float pi = 0, po = 0;
        for (int k = 0; k < samples; k++) {
            float v = fin[k];
            if (v != v || v > 64f || v < -64f) { fin[k] = 0f; continue; }   // garbage from a decoder: keep it out
            pi = Math.max(pi, Math.abs(v));
        }
        Native.processLayout(engine, fin, channels, mask, fout, frames);
        for (int k = 0; k < frames * 2; k++) po = Math.max(po, Math.abs(fout[k]));
        if (channels > 2 && Native.surroundSeen(engine)) surround = true;
        upmixState = Native.upmixState(engine);
        peakIn = Math.max(peakIn * 0.9f, pi);
        peakOut = Math.max(peakOut * 0.9f, po);
        framesIn += frames;
        if (track == null) track = openTrack(rate);
        if (!paused && track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) try { track.play(); } catch (RuntimeException ignored) { }
        int off = 0;
        while (off < frames * 2) {
            if (stop || seekToUs >= 0) throw new Interrupted();
            int w = track.write(fout, off, frames * 2 - off, AudioTrack.WRITE_NON_BLOCKING);
            if (w < 0) throw new IllegalStateException("audio output error " + w);
            off += w;
            if (off < frames * 2) {
                if (paused) waitWhilePaused();
                else try { Thread.sleep(5); } catch (InterruptedException ignored) { }
            }
        }
        long now = System.currentTimeMillis();
        if (now - lastLog > 2000) { lastLog = now; Log.i(TAG, "diag: " + diag()); }
    }

    /** The end of the file: let the output play out what it holds, then say so. */
    private void playOut() {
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
        if (!stop && seekToUs < 0) listener.onEnded();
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
        if (t.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("the audio output didn't open at " + r + " Hz");
        if (!paused) t.play();
        Log.i(TAG, "output: " + r + " Hz, buffer " + t.getBufferSizeInFrames() + " frames, state " + t.getState());
        return t;
    }

    // ---------------------------------------------------------------- diagnostics (the Playing tab, and the log)
    private volatile long framesIn = 0;
    private volatile float peakIn = 0, peakOut = 0;
    private long lastLog = 0;

    String diag() {
        AudioTrack tr = track;
        String st = tr == null ? "no output" : tr.getPlayState() == AudioTrack.PLAYSTATE_PLAYING ? "output playing"
                  : tr.getPlayState() == AudioTrack.PLAYSTATE_PAUSED ? "output paused" : "output stopped";
        long head = 0;
        int under = 0;
        try { if (tr != null) { head = tr.getPlaybackHeadPosition() & 0xffffffffL; under = tr.getUnderrunCount(); } } catch (RuntimeException ignored) { }
        return String.format(Locale.UK, "%s decoder, %s, %d Hz, %d ch; decoded %.1f s, in %s, out %s; played %.1f s, %d underruns",
                decoder.isEmpty() ? "no" : decoder, st, rate, channels, rate > 0 ? framesIn / (double) rate : 0, db(peakIn),
                db(peakOut), rate > 0 ? head / (double) rate : 0, under);
    }

    private static String db(float p) { return p <= 1e-6f ? "silent" : String.format(Locale.UK, "%.0f dBFS", 20 * Math.log10(p)); }

    // ---------------------------------------------------------------- helpers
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
