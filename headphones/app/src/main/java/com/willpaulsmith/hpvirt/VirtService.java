package com.willpaulsmith.hpvirt;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.util.List;

/**
 * Captures what other apps play (Android's playback capture, through a MediaProjection the user allows),
 * runs it through the engine and plays the result; Sessions mutes the apps' own output meanwhile.
 */
public class VirtService extends Service {
    private static final String TAG = "HPV.Service";
    static final String EXTRA_CODE = "code", EXTRA_DATA = "data";
    private static final String CHANNEL = "hpv";

    static volatile boolean running = false;
    static volatile String status = "Off";

    private MediaProjection projection;
    private Thread worker;
    private volatile boolean stop;
    private long engine;
    private Sessions sessions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private float volDb = 0;
    private SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener prefsChanged = (s, k) -> push();
    private AudioManager.AudioPlaybackCallback playbackCallback;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            float v = Prefs.volumeDb(VirtService.this);
            if (Math.abs(v - volDb) >= 0.1f) { volDb = v; push(); }
            new Thread(() -> { sessions.poll(); updateStatus(); }).start();
            main.postDelayed(this, 1000);
        }
    };

    static void stop(Context c) { c.stopService(new Intent(c, VirtService.class)); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || projection != null) return START_NOT_STICKY;
        startForegroundNow();
        MediaProjectionManager pm = getSystemService(MediaProjectionManager.class);
        try {
            projection = pm.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), intent.getParcelableExtra(EXTRA_DATA));
        } catch (RuntimeException e) {
            projection = null;
        }
        if (projection == null) {
            status = "Couldn't start the audio capture (permission refused)";
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(VirtService.this::stopSelf); }
        }, main);

        prefs = Prefs.get(this);
        prefs.registerOnSharedPreferenceChangeListener(prefsChanged);
        sessions = new Sessions(this);
        running = true;
        start();
        playbackCallback = new AudioManager.AudioPlaybackCallback() {
            @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                new Thread(() -> sessions.poll()).start();
            }
        };
        getSystemService(AudioManager.class).registerAudioPlaybackCallback(playbackCallback, main);
        main.post(tick);
        return START_NOT_STICKY;
    }

    private void startForegroundNow() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Headphone Virtualiser", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Headphone Virtualiser is on")
                .setContentText("Processing what apps play")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, n);
    }

    private void push() {
        long e = engine;
        if (e == 0) return;
        Native.set(e, Prefs.virt(this), Prefs.loudness(this), volDb);
    }

    private void start() {
        AudioManager am = getSystemService(AudioManager.class);
        int rate = 48000;
        try {
            String r = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
            if (r != null) rate = Math.max(44100, Math.min(48000, Integer.parseInt(r)));
        } catch (RuntimeException ignored) { }
        final int fs = rate;
        engine = Native.create(fs);
        volDb = Prefs.volumeDb(this);
        push();
        stop = false;
        worker = new Thread(() -> run(fs), "hpv-audio");
        worker.setPriority(Thread.MAX_PRIORITY);
        worker.start();
    }

    private void run(int fs) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        final int frames = 480 * fs / 48000;   // 10 ms
        AudioRecord rec = null;
        AudioTrack track = null;
        try {
            AudioFormat inFmt = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(fs).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build();
            AudioPlaybackCaptureConfiguration.Builder cb = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN);
            for (int uid : Sessions.excludedUids(this)) cb.excludeUid(uid);
            int recMin = AudioRecord.getMinBufferSize(fs, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
            rec = new AudioRecord.Builder().setAudioFormat(inFmt)
                    .setBufferSizeInBytes(Math.max(recMin, frames * 8 * 4))
                    .setAudioPlaybackCaptureConfig(cb.build()).build();

            AudioFormat outFmt = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(fs).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
            AudioAttributes attr = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)   // never capture ourselves
                    .build();
            int trMin = AudioTrack.getMinBufferSize(fs, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
            track = new AudioTrack.Builder().setAudioAttributes(attr).setAudioFormat(outFmt)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(trMin, frames * 8 * 4))
                    .build();
            rec.startRecording();
            track.play();
            status = "On";
            float[] buf = new float[frames * 2];
            while (!stop) {
                int n = rec.read(buf, 0, buf.length, AudioRecord.READ_BLOCKING);
                if (n <= 0) { if (n < 0) throw new IllegalStateException("capture read error " + n); continue; }
                Native.process(engine, buf, n / 2);
                track.write(buf, 0, n, AudioTrack.WRITE_BLOCKING);
            }
        } catch (Throwable t) {
            Log.e(TAG, "audio thread", t);
            status = "Stopped: " + t.getMessage();
            main.post(this::stopSelf);
        } finally {
            if (rec != null) { try { rec.stop(); } catch (RuntimeException ignored) { } rec.release(); }
            if (track != null) { try { track.stop(); } catch (RuntimeException ignored) { } track.release(); }
        }
    }

    private void updateStatus() {
        if (!running || !status.startsWith("On")) return;
        StringBuilder sb = new StringBuilder("On");
        List<String> apps = sessions.processedApps();
        sb.append(apps.isEmpty() ? " — nothing playing yet" : " — processing " + label(apps));
        List<String> blocked = sessions.blockedApps();
        if (!blocked.isEmpty()) sb.append("\nPlaying unprocessed (they don't allow capture): ").append(label(blocked));
        if (sessions.error() != null) sb.append("\n").append(sessions.error());
        status = sb.toString();
    }

    private String label(List<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (String p : pkgs) {
            if (sb.length() > 0) sb.append(", ");
            try {
                sb.append(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(p, 0)));
            } catch (Exception e) {
                sb.append(p);
            }
        }
        return sb.toString();
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(tick);
        if (playbackCallback != null) getSystemService(AudioManager.class).unregisterAudioPlaybackCallback(playbackCallback);
        stop = true;
        if (worker != null) {
            try { worker.join(1000); } catch (InterruptedException ignored) { }
        }
        if (sessions != null) sessions.releaseAll();   // the apps play normally again
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(prefsChanged);
        if (engine != 0) { Native.free(engine); engine = 0; }
        if (projection != null) { projection.stop(); projection = null; }
        running = false;
        if (!status.startsWith("Stopped") && !status.startsWith("Couldn't")) status = "Off";
        super.onDestroy();
    }
}
