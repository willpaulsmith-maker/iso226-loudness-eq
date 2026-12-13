package com.willpaulsmith.iso226loudness;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.audiofx.DynamicsProcessing;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

/**
 * Keeps one DynamicsProcessing effect on the global output mix (audio session 0) and updates its EQ
 * bands whenever a setting, the volume or the output device changes. A foreground service, so Android
 * keeps it (and the effect) alive.
 */
public class LoudnessService extends Service implements SharedPreferences.OnSharedPreferenceChangeListener {

    static final String CHANNEL = "status";
    static final int NOTIFY_ID = 1;

    /** Shown by the activity. */
    static volatile String status = "Off";
    static volatile double currentListen = -1;
    static volatile boolean running = false;

    private DynamicsProcessing dp;
    private AudioManager am;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ContentObserver volumeObserver;
    private BroadcastReceiver volumeReceiver;
    private AudioDeviceCallback deviceCallback;
    private String lastNotice = "";

    private final Runnable applyNow = this::apply;

    static void start(Context c) {
        c.startForegroundService(new Intent(c, LoudnessService.class));
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, LoudnessService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        am = getSystemService(AudioManager.class);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Loudness filter running", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        Notification n = buildNotice("Starting...");
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else
            startForeground(NOTIFY_ID, n);

        createEffect();
        Prefs.get(this).registerOnSharedPreferenceChangeListener(this);

        // volume changes: the (long-standing, unofficial) broadcast, and the settings observer as a backup
        volumeReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { schedule(); }
        };
        IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(volumeReceiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(volumeReceiver, f);
        volumeObserver = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange) { schedule(); }
        };
        getContentResolver().registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver);
        // headphones in/out: the volume curve (and often the volume) changes with the output
        deviceCallback = new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { schedule(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { schedule(); }
        };
        am.registerAudioDeviceCallback(deviceCallback, handler);

        apply();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (dp == null) createEffect();
        apply();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(this);
        try { unregisterReceiver(volumeReceiver); } catch (RuntimeException ignored) { }
        getContentResolver().unregisterContentObserver(volumeObserver);
        am.unregisterAudioDeviceCallback(deviceCallback);
        releaseEffect();
        status = "Off";
        currentListen = -1;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences s, String key) { schedule(); }

    /** Coalesces bursts (a slider being dragged, several volume events) into one update. */
    private void schedule() {
        handler.removeCallbacks(applyNow);
        handler.postDelayed(applyNow, 40);
    }

    // ---------------------------------------------------------------- the effect
    private static DynamicsProcessing.Limiter limiter() {
        // -1 dBFS ceiling, fast attack: catches the peaks a boost pushes over full scale
        return new DynamicsProcessing.Limiter(true, true, 0, 1f, 120f, 10f, -1f, 0f);
    }

    private void createEffect() {
        releaseEffect();
        final int n = Dsp.CUTOFF.length;
        try {
            DynamicsProcessing.Config.Builder b = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    true, n,        // pre-EQ: the curve
                    false, 1,       // multiband compressor: not used
                    false, 1,       // post-EQ: not used
                    true);          // limiter
            b.setPreferredFrameDuration(10f);
            DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, n);
            for (int i = 0; i < n; ++i) eq.setBand(i, new DynamicsProcessing.EqBand(true, Dsp.CUTOFF[i], 0f));
            b.setPreEqAllChannelsTo(eq);
            b.setLimiterAllChannelsTo(limiter());
            dp = new DynamicsProcessing(Integer.MAX_VALUE, 0, b.build());   // session 0: the whole output mix
            dp.setControlStatusListener((effect, granted) -> {
                if (!granted) status = "Another app has taken over the system audio effect";
                schedule();
            });
            dp.setEnabled(true);
        } catch (Throwable t) {
            dp = null;
            status = "This phone did not allow a system-wide audio effect (" + t.getClass().getSimpleName() + ")";
            updateNotice(status);
        }
    }

    private void releaseEffect() {
        if (dp != null) {
            try { dp.setEnabled(false); } catch (RuntimeException ignored) { }
            dp.release();
            dp = null;
        }
    }

    private void apply() {
        Dsp.Params p = Prefs.params(this);
        currentListen = p.listen;
        if (dp == null) return;
        try {
            float[] g = Dsp.bandGains(p);
            float peak = 0f;
            for (int i = 0; i < g.length; ++i) {
                dp.setPreEqBandAllChannelsTo(i, new DynamicsProcessing.EqBand(true, Dsp.CUTOFF[i], g[i]));
                peak = Math.max(peak, g[i]);
            }
            // Keep overall level off: turn everything down by the biggest boost, so nothing needs limiting
            boolean keep = Prefs.get(this).getBoolean(Prefs.KEEP, true);
            dp.setInputGainAllChannelsTo(keep ? 0f : -peak);
            if (!dp.hasControl()) {
                status = "Another app (an equaliser?) is using the system audio effect, so this one is inactive";
            } else {
                boolean follow = Prefs.get(this).getBoolean(Prefs.FOLLOW, true);
                status = String.format(java.util.Locale.UK, "Running: listening level %.0f dB SPL%s",
                        p.listen, follow ? " (from the volume, " + Prefs.outputName(Prefs.outputType(am)) + ")" : "");
            }
        } catch (RuntimeException e) {
            status = "Could not update the effect (" + e.getClass().getSimpleName() + ")";
        }
        updateNotice(status);
    }

    // ---------------------------------------------------------------- notification
    private Notification buildNotice(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("ISO 226 Loudness")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void updateNotice(String text) {
        if (text.equals(lastNotice)) return;
        lastNotice = text;
        getSystemService(NotificationManager.class).notify(NOTIFY_ID, buildNotice(text));
    }
}
