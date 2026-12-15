package com.willpaulsmith.iso226player;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

/**
 * FFmpeg decoding (src/main/ffdec): what Android's own decoders can't play (DSD, APE, WavPack, TrueHD, DTS, WMA,
 * Musepack, TAK...), and everything when Settings asks for FFmpeg. Files are handed over as file descriptors.
 */
final class FFDecoder {
    static final boolean available;
    static {
        boolean ok;
        try { System.loadLibrary("ffdec"); ok = true; } catch (Throwable t) { ok = false; }
        available = ok;
    }
    private FFDecoder() {}

    static native long open(int fd, String[] err);
    static native void close(long h);
    static native int rate(long h);
    static native int channels(long h);
    static native long mask(long h);
    static native long durationUs(long h);
    static native int bits(long h);
    static native String codec(long h);
    /** Up to maxFrames interleaved float frames; 0 at the end, < 0 on error. */
    static native int read(long h, float[] buf, int maxFrames);
    static native long seek(long h, long us);
    /** title, artist, album, track number, duration (ms), or null. */
    static native String[] tags(int fd);
    static native byte[] cover(int fd);

    static String[] tags(Context c, Uri u) {
        if (!available) return null;
        try (ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(u, "r")) {
            return p == null ? null : tags(p.getFd());
        } catch (Exception e) {
            return null;
        }
    }

    static byte[] cover(Context c, Uri u) {
        if (!available) return null;
        try (ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(u, "r")) {
            return p == null ? null : cover(p.getFd());
        } catch (Exception e) {
            return null;
        }
    }

    static String label(String codec) {
        if (codec.startsWith("dsd") || codec.equals("dst")) return "DSD";
        if (codec.startsWith("pcm")) return "PCM";
        if (codec.startsWith("mp3")) return "MP3";
        if (codec.startsWith("aac")) return "AAC";
        if (codec.startsWith("ac3")) return "Dolby Digital";
        if (codec.startsWith("wma")) return "WMA";
        switch (codec) {
            case "flac": return "FLAC";
            case "alac": return "ALAC";
            case "ape": return "Monkey's Audio";
            case "wavpack": return "WavPack";
            case "tta": return "TTA";
            case "tak": return "TAK";
            case "eac3": return "Dolby Digital Plus";
            case "truehd": return "Dolby TrueHD";
            case "mlp": return "MLP";
            case "dca": return "DTS";
            case "opus": return "Opus";
            case "vorbis": return "Vorbis";
            case "mpc7": case "mpc8": return "Musepack";
            case "als": return "MPEG-4 ALS";
            default: return codec.toUpperCase(java.util.Locale.ROOT);
        }
    }
}
