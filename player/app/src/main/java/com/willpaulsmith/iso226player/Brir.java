package com.willpaulsmith.iso226player;

import android.content.Context;
import android.net.Uri;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * BRIR sets for the "measured" room model: the built-in one (assets/brir/measured-room.wav, a real living room,
 * deconvolved from Impulcifer's MIT-licensed demo recordings by scripts/make_brir.py) or a WAV file of the user's.
 * Files: 14 channels (HeSuVi / Impulcifer hesuvi.wav), 16 (Impulcifer hrir.wav) or 4 (a stereo pair FL-L FL-R FR-L
 * FR-R); 16/24/32-bit PCM or 32/64-bit float.
 */
final class Brir {
    private Brir() {}

    static final String BUILT_IN = "brir/measured-room.wav";

    static final class Data {
        final float[] pcm;     // interleaved
        final int ch, rate, frames;
        final String name;
        final boolean builtIn;
        Data(float[] pcm, int ch, int rate, int frames, String name, boolean builtIn) {
            this.pcm = pcm; this.ch = ch; this.rate = rate; this.frames = frames; this.name = name; this.builtIn = builtIn;
        }
        String describe() {
            String sp = ch == 14 ? "7 speakers" : ch == 16 ? "7 speakers + LFE" : "a stereo pair";
            return String.format(Locale.UK, "%s: %s, %.0f ms, %s kHz", builtIn ? "Built in: a real living room (measured)"
                    : name, sp, 1000.0 * frames / rate, rate % 1000 == 0 ? String.valueOf(rate / 1000) : String.valueOf(rate / 1000.0));
        }
    }

    private static Data cache;
    private static String cacheKey;   // the URI it came from, "" = built in

    /** The set the settings choose (the user's file, else the built-in one); the built-in one if the file is gone. */
    static synchronized Data current(Context c) {
        String uri = Prefs.get(c).getString(Prefs.BRIR_URI, "");
        if (cache != null && uri.equals(cacheKey)) return cache;
        Data d;
        try {
            d = uri.isEmpty() ? builtIn(c) : load(c, Uri.parse(uri), Prefs.get(c).getString(Prefs.BRIR_NAME, "your file"));
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("ISO226Player", "BRIR: " + e.getMessage() + "; using the built-in set");
            try { d = builtIn(c); } catch (IOException e2) { return null; }
        }
        cache = d;
        cacheKey = uri;
        return d;
    }

    static Data builtIn(Context c) throws IOException {
        try (InputStream in = c.getAssets().open(BUILT_IN)) { return parse(in, "built in", true); }
    }

    static Data load(Context c, Uri u, String name) throws IOException {
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            if (in == null) throw new IOException("can't open " + name);
            return parse(in, name, false);
        }
    }

    // ---------------------------------------------------------------- WAV
    static Data parse(InputStream raw, String name, boolean builtIn) throws IOException {
        DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(raw, 1 << 16));
        byte[] id = new byte[4];
        in.readFully(id);
        if (!"RIFF".equals(new String(id, "US-ASCII"))) throw new IOException(name + " isn't a WAV file");
        le32(in);
        in.readFully(id);
        if (!"WAVE".equals(new String(id, "US-ASCII"))) throw new IOException(name + " isn't a WAV file");
        int fmt = -1, ch = 0, rate = 0, bits = 0;
        while (true) {
            try { in.readFully(id); } catch (EOFException e) { throw new IOException(name + ": no audio data"); }
            long size = le32(in) & 0xffffffffL;
            String cid = new String(id, "US-ASCII");
            if (cid.equals("fmt ")) {
                byte[] f = new byte[(int) size];
                in.readFully(f);
                fmt = u16(f, 0);
                ch = u16(f, 2);
                rate = (int) (u16(f, 4) | ((long) u16(f, 6) << 16));
                bits = u16(f, 14);
                if (fmt == 0xFFFE && size >= 26) fmt = u16(f, 24);   // WAVE_FORMAT_EXTENSIBLE: the subformat
                if ((size & 1) != 0) in.skipBytes(1);
            } else if (cid.equals("data")) {
                if (fmt < 0) throw new IOException(name + ": no format chunk");
                if (ch != 14 && ch != 16 && ch != 4)
                    throw new IOException(name + " has " + ch + " channels: a BRIR file needs 14 (HeSuVi / Impulcifer "
                            + "hesuvi.wav), 16 (Impulcifer hrir.wav) or 4 (a stereo pair)");
                if (rate < 8000 || rate > 768000) throw new IOException(name + ": sample rate " + rate + " Hz");
                boolean flt = fmt == 3;
                if (!(fmt == 1 && (bits == 16 || bits == 24 || bits == 32)) && !(flt && (bits == 32 || bits == 64)))
                    throw new IOException(name + ": " + bits + "-bit " + (flt ? "float" : fmt == 1 ? "PCM" : "format " + fmt)
                            + " isn't supported (16/24/32-bit PCM or float)");
                int bps = bits / 8;
                long frames = size / ((long) bps * ch);
                frames = Math.min(frames, 2L * rate);   // the engine uses at most 1.2 s
                float[] pcm = new float[(int) (frames * ch)];
                byte[] buf = new byte[bps * ch * 1024];
                int at = 0;
                for (long done = 0; done < frames; ) {
                    int n = (int) Math.min(1024, frames - done);
                    in.readFully(buf, 0, n * bps * ch);
                    for (int i = 0, o = 0; i < n * ch; i++, o += bps) pcm[at++] = sample(buf, o, bits, flt);
                    done += n;
                }
                return new Data(pcm, ch, rate, (int) frames, name, builtIn);
            } else {
                long skip = size + (size & 1);
                while (skip > 0) { int s = in.skipBytes((int) Math.min(skip, 1 << 20)); if (s <= 0) throw new EOFException(); skip -= s; }
            }
        }
    }

    private static float sample(byte[] b, int o, int bits, boolean flt) {
        if (flt) {
            if (bits == 32) return Float.intBitsToFloat((b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | b[o + 3] << 24);
            long v = 0;
            for (int i = 7; i >= 0; i--) v = (v << 8) | (b[o + i] & 0xff);
            return (float) Double.longBitsToDouble(v);
        }
        switch (bits) {
            case 16: return (short) ((b[o] & 0xff) | b[o + 1] << 8) / 32768f;
            case 24: return ((b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | b[o + 2] << 16) / 8388608f;
            default: return ((b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | b[o + 3] << 24) / 2147483648f;
        }
    }

    private static int le32(DataInputStream in) throws IOException {
        int a = in.readUnsignedByte(), b = in.readUnsignedByte(), c = in.readUnsignedByte(), d = in.readUnsignedByte();
        return a | b << 8 | c << 16 | d << 24;
    }

    private static int u16(byte[] f, int o) { return (f[o] & 0xff) | (f[o + 1] & 0xff) << 8; }
}
