package com.willpaulsmith.iso226player;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

/** Settings (SharedPreferences; the same keys as the Headphone Virtualiser), and the phone's volume for Adapt to the volume. */
final class Prefs {
    private Prefs() {}

    static final String DECODER = "decoder";           // 0 FFmpeg first (Android's when FFmpeg can't), 1 Android's first
    static final String LAST_FOLDER = "last_folder";   // a folder opened with Open folder (persisted permission)
    static final String ORDER = "order";               // library order: 0 album, 1 artist, 2 title
    // virtualiser
    static final String VIRT = "virt";
    static final String ROOM = "room";               // 0 small, 1 medium, 2 large
    static final String ROOM_PCT = "room_pct";
    static final String BASS = "bass";               // dB, -12..12
    static final String VOCAL = "vocal";             // vocal enhancement on
    static final String VOCAL_PCT = "vocal_pct";     // its amount, 0..100 %
    static final String UPMIX = "upmix";             // stereo upmix: 0 off, 1 Music, 2 Movies & TV, 3 Wide
    static final String PRE = "pre_gain";            // dB, -12..0: the input turned down before everything else
    static final String MODEL = "room_model";        // 0 modelled (head model + reflections + reverb), 1 measured (BRIR)
    static final String BRIR_EQ = "brir_eq";         // BRIR: equalise to flat
    static final String BRIR_URI = "brir_uri";       // the user's BRIR file ("" = the built-in set)
    static final String BRIR_NAME = "brir_name";
    // loudness (as the ISO 226 Loudness app)
    static final String LOUD = "loud";
    static final String FOLLOW = "follow_volume";
    static final String MAX_SPL = "max_spl";
    static final String LISTEN = "listen";
    static final String REF = "ref";
    static final String STRENGTH = "strength";
    static final String LIMIT = "limit";
    static final String EXTRAP = "extrapolate";
    static final String KEEP = "keep_level";
    static final String TREBLE = "treble_mode";
    // Vinyl feel
    static final String VINYL = "vinyl";
    static final String V_AMOUNT = "vinyl_amount";
    static final String V_MONO = "vinyl_mono";
    static final String V_WARMTH = "vinyl_warmth";
    static final String V_NOISE = "vinyl_noise";
    static final String V_WOW = "vinyl_wow";

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static int[] virt(Context c) {
        SharedPreferences s = get(c);
        return new int[] {s.getBoolean(VIRT, true) ? 1 : 0, s.getInt(ROOM, 1), s.getInt(ROOM_PCT, 70), s.getInt(BASS, 0),
                s.getInt(MODEL, 0), s.getBoolean(BRIR_EQ, true) ? 1 : 0, s.getInt(PRE, 0),
                s.getBoolean(VOCAL, false) ? s.getInt(VOCAL_PCT, 50) : 0, s.getInt(UPMIX, 0)};
    }

    /** The engine's loudness settings, in hp_jni.c's order. */
    static int[] loudness(Context c) {
        SharedPreferences s = get(c);
        boolean follow = s.getBoolean(FOLLOW, true);
        return new int[] {
            s.getBoolean(LOUD, false) ? 1 : 0,
            follow ? s.getInt(MAX_SPL, 100) : s.getInt(LISTEN, 60),
            s.getInt(REF, 83), s.getInt(STRENGTH, 100), s.getInt(LIMIT, 15),
            s.getBoolean(EXTRAP, true) ? 1 : 0, s.getBoolean(KEEP, true) ? 1 : 0,
            s.getInt(TREBLE, 0), follow ? 1 : 0,
            s.getBoolean(VINYL, false) ? 1 : 0, s.getInt(V_AMOUNT, 100), s.getInt(V_MONO, 150),
            s.getInt(V_WARMTH, 30), s.getInt(V_NOISE, 0), s.getInt(V_WOW, 0)};
    }

    /** The listening level in use now (follow: level at full volume + the phone's volume). */
    static double listenNow(Context c) {
        SharedPreferences s = get(c);
        if (!s.getBoolean(FOLLOW, true)) return s.getInt(LISTEN, 60);
        return Math.max(0.0, s.getInt(MAX_SPL, 100) + volumeDb(c));
    }

    // ---------------------------------------------------------------- the phone's volume
    /**
     * How far (dB) the media volume is below full volume, on the current output: Android's own volume
     * curve for that output when it reports one, else 50 dB spread evenly over the steps (some Bluetooth
     * headphones, where the phone hands the volume to the headphones).
     */
    static float volumeDb(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        int idx = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        if (max <= 0) return 0;
        if (idx <= 0) return -96;
        int dev = outputType(am);
        try {
            float d = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, idx, dev);
            float dMax = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, max, dev);
            float dMin = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, 1, dev);
            if (!Float.isNaN(d) && !Float.isNaN(dMax) && !Float.isNaN(dMin) && dMax - dMin > 6)
                return Math.max(-96f, d - dMax);
        } catch (RuntimeException ignored) {
            // falls through to the even spread
        }
        return (float) (-50.0 * (1.0 - idx / (double) max));
    }

    static int[] volumeSteps(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        return new int[] {am.getStreamVolume(AudioManager.STREAM_MUSIC), am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)};
    }

    static int outputType(AudioManager am) {
        final int[] order = {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* TYPE_BLE_HEADSET (API 31) */, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE};
        AudioDeviceInfo[] devs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        for (int t : order)
            for (AudioDeviceInfo d : devs)
                if (d.getType() == t) return t;
        return AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
    }

    static String outputName(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: case 26: return "Bluetooth";
            case AudioDeviceInfo.TYPE_USB_HEADSET: case AudioDeviceInfo.TYPE_USB_DEVICE: return "USB";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "wired headphones";
            default: return "speaker";
        }
    }
}
