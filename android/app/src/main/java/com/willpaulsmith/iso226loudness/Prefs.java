package com.willpaulsmith.iso226loudness;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

/** Settings (SharedPreferences) and the listening level, fixed or worked out from the phone's volume. */
final class Prefs {
    private Prefs() {}

    static final String ENABLED = "enabled";
    static final String FOLLOW = "follow_volume";     // true: listening level follows the volume buttons
    static final String MAX_SPL = "max_spl";          // follow mode: dB SPL at full volume
    static final String LISTEN = "listen";            // fixed mode: dB SPL
    static final String REF = "ref";
    static final String STRENGTH = "strength";
    static final String LIMIT = "limit";
    static final String EXTRAP = "extrapolate";
    static final String KEEP = "keep_level";
    static final String PRE = "pre_gain";            // dB, -12..0: the input turned down before the filter
    static final String HOLD = "hold_treble";         // 1.1: on/off (read only to carry it over)
    static final String TREBLE = "treble_mode";       // 0 fade, 1 hold, 2 continue the slope
    static final String VINYL = "vinyl";
    static final String VINYL_AMT = "vinyl_amount";
    static final String VOCAL = "vocal";            // vocal presence on
    static final String VOCAL_PCT = "vocal_pct";    // its amount, 0..100 %
    static final String BOOT = "start_at_boot";
    // car edition
    static final String PER_APP = "per_app";          // the filter on each app's session (follows the music to Android Auto)
    static final String CAR_AUTO = "car_auto";        // a fixed level while Android is in car mode (Android Auto)
    static final String CAR_LISTEN = "car_listen";

    /** Android is in car mode (Android Auto is connected). */
    static boolean inCar(Context c) {
        android.app.UiModeManager um = c.getSystemService(android.app.UiModeManager.class);
        return um != null && um.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_CAR;
    }

    /** The car level is in use now. */
    static boolean carLevelNow(Context c) {
        return BuildConfig.CAR && get(c).getBoolean(CAR_AUTO, true) && inCar(c);
    }

    static boolean perApp(Context c) {
        return BuildConfig.CAR && get(c).getBoolean(PER_APP, true);
    }

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** The curve parameters, with the listening level as it is right now. */
    static Dsp.Params params(Context c) {
        SharedPreferences s = get(c);
        Dsp.Params p = new Dsp.Params();
        p.listen = currentListen(c);
        p.ref = s.getInt(REF, 83);
        p.strength = s.getInt(STRENGTH, 100);
        p.limit = s.getInt(LIMIT, 15);
        p.extrapolate = s.getBoolean(EXTRAP, true);
        p.trebleMode = trebleMode(c);
        p.vinyl = s.getBoolean(VINYL, false);
        p.vinylAmount = s.getInt(VINYL_AMT, 100);
        p.vocal = s.getBoolean(VOCAL, false);
        p.vocalAmount = s.getInt(VOCAL_PCT, 50);
        return p;
    }

    static int trebleMode(Context c) {
        SharedPreferences s = get(c);
        if (s.contains(TREBLE)) return Math.min(2, Math.max(0, s.getInt(TREBLE, 0)));
        return s.getBoolean(HOLD, false) ? 1 : 0;   // the 1.1 switch
    }

    static double currentListen(Context c) {
        SharedPreferences s = get(c);
        if (carLevelNow(c)) return s.getInt(CAR_LISTEN, 75);   // the car's own volume knob can't be seen
        if (!s.getBoolean(FOLLOW, true)) return s.getInt(LISTEN, 60);
        return Math.max(0.0, s.getInt(MAX_SPL, 100) + volumeDb(c));
    }

    // ---------------------------------------------------------------- the phone's volume
    /**
     * How far (dB) the media volume is below full volume, on the current output. Android's own volume
     * curve for that output when it reports one; otherwise (some Bluetooth headphones, where the phone
     * hands the volume to the headphones) 50 dB spread evenly over the volume steps.
     */
    static double volumeDb(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        int idx = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        if (max <= 0) return 0;
        if (idx <= 0) return -120;
        int dev = outputType(am);
        try {
            float d = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, idx, dev);
            float dMax = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, max, dev);
            float dMin = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, 1, dev);
            if (!Float.isNaN(d) && !Float.isNaN(dMax) && !Float.isNaN(dMin) && dMax - dMin > 6)
                return Math.max(-120.0, d - dMax);
        } catch (RuntimeException ignored) {
            // falls through to the even spread
        }
        return -50.0 * (1.0 - idx / (double) max);
    }

    /** Volume step now and the number of steps, for display. */
    static int[] volumeSteps(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        return new int[] {am.getStreamVolume(AudioManager.STREAM_MUSIC), am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)};
    }

    /** The kind of output media is most likely going to: headphones of any sort first, else the speaker. */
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
