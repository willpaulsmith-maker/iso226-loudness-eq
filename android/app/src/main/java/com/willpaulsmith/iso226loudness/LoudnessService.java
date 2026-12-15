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
    private AppSessions sessions;            // per-app mode (car edition)
    private BroadcastReceiver sessionReceiver, carReceiver;
    private final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final Runnable pollSessions = new Runnable() {
        @Override public void run() {
            AppSessions s = sessions;
            if (s != null) worker.execute(() -> { s.poll(); handler.post(applyNow); });
            handler.postDelayed(this, 2000);
        }
    };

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

        if (BuildConfig.CAR) {
            // music players announce their sessions for equaliser apps (per-app mode without the adb step)
            sessionReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    AppSessions s = sessions;
                    if (s == null) return;
                    int sid = i.getIntExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, 0);
                    String pkg = i.getStringExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME);
                    boolean open = android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(i.getAction());
                    worker.execute(() -> { s.announce(sid, pkg, open); s.poll(); handler.post(applyNow); });
                }
            };
            IntentFilter sf = new IntentFilter(android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
            sf.addAction(android.media.audiofx.AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(sessionReceiver, sf, Context.RECEIVER_EXPORTED);
            else registerReceiver(sessionReceiver, sf);
            // car mode in and out (Android Auto): the car level
            carReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) { schedule(); }
            };
            IntentFilter cf = new IntentFilter(android.app.UiModeManager.ACTION_ENTER_CAR_MODE);
            cf.addAction(android.app.UiModeManager.ACTION_EXIT_CAR_MODE);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(carReceiver, cf, Context.RECEIVER_EXPORTED);
            else registerReceiver(carReceiver, cf);
            handler.post(pollSessions);
        }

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
        if (sessionReceiver != null) try { unregisterReceiver(sessionReceiver); } catch (RuntimeException ignored) { }
        if (carReceiver != null) try { unregisterReceiver(carReceiver); } catch (RuntimeException ignored) { }
        releaseEffect();
        worker.shutdown();
        status = "Off";
        currentListen = -1;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences s, String key) {
        if (Prefs.PER_APP.equals(key)) createEffect();   // switching between the output mix and per-app
        schedule();
    }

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

    private static DynamicsProcessing.Config config() {
        final int n = Dsp.CUTOFF.length;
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
        return b.build();
    }

    private void createEffect() {
        releaseEffect();
        if (Prefs.perApp(this)) {
            // per-app mode: an effect on each playing app's session (see AppSessions), none on the output mix
            sessions = new AppSessions(this, sid -> {
                DynamicsProcessing d = new DynamicsProcessing(Integer.MAX_VALUE, sid, config());
                d.setEnabled(true);
                return d;
            });
            AppSessions s = sessions;
            worker.execute(() -> { s.poll(); handler.post(applyNow); });
            return;
        }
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
        if (sessions != null) {
            AppSessions s = sessions;
            sessions = null;
            s.releaseAll();
        }
        if (dp != null) {
            try { dp.setEnabled(false); } catch (RuntimeException ignored) { }
            dp.release();
            dp = null;
        }
    }

    private void apply() {
        Dsp.Params p = Prefs.params(this);
        currentListen = p.listen;
        if (sessions != null) { applyPerApp(p); return; }
        if (dp == null) return;
        try {
            setGains(dp, p);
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

    /** The curve into one effect; returns nothing, throws on a failed update. */
    private void setGains(DynamicsProcessing d, Dsp.Params p) {
        float[] g = Dsp.bandGains(p);
        float peak = 0f;
        for (int i = 0; i < g.length; ++i) {
            d.setPreEqBandAllChannelsTo(i, new DynamicsProcessing.EqBand(true, Dsp.CUTOFF[i], g[i]));
            peak = Math.max(peak, g[i]);
        }
        // the pre-gain, and with Keep overall level off everything down by the biggest boost too, so nothing needs limiting
        boolean keep = Prefs.get(this).getBoolean(Prefs.KEEP, true);
        float pre = Math.max(-12, Math.min(0, Prefs.get(this).getInt(Prefs.PRE, 0)));
        d.setInputGainAllChannelsTo(pre + (keep ? 0f : -peak));
    }

    private void applyPerApp(Dsp.Params p) {
        int ok = 0;
        for (DynamicsProcessing d : sessions.effects()) {
            try { setGains(d, p); ok++; } catch (RuntimeException ignored) { }
        }
        java.util.List<String> apps = sessions.apps();
        StringBuilder names = new StringBuilder();
        for (String a : apps) {
            if (names.length() > 0) names.append(", ");
            try { names.append(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(a, 0))); }
            catch (Exception e) { names.append(a); }
        }
        String level = String.format(java.util.Locale.UK, "listening level %.0f dB SPL%s", p.listen,
                Prefs.carLevelNow(this) ? " (car level: Android Auto)" : Prefs.get(this).getBoolean(Prefs.FOLLOW, true) ? " (from the volume)" : "");
        status = "Running per app: " + level + "\n" + (ok == 0 ? "No music app playing yet" : "Processing " + names)
                + (AppSessions.hasDump(this) ? "" : "\n(Only apps that announce themselves to equalisers: see Setup for all apps)");
        updateNotice(ok == 0 ? "Per app: waiting for music" : "Per app: " + names);
    }

    // ---------------------------------------------------------------- notification
    private Notification buildNotice(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(getString(R.string.app_name))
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
