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
    private volatile Thread worker;
    private volatile boolean stop;
    private long engine;
    private Sessions sessions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private float volDb = 0;
    private SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener prefsChanged = (s, k) -> {
        if (Prefs.BRIR_URI.equals(k)) new Thread(this::loadBrir, "hpv-brir").start();
        if (Prefs.BLOCK.equals(k)) new Thread(this::restartAudio, "hpv-restart").start();
        push();
    };
    private final Object engineLock = new Object();   // the engine isn't freed while a BRIR set goes in

    /** The BRIR set the settings choose (built in, or the user's file) into the engine. Not on the audio thread. */
    private void loadBrir() {
        Brir.Data d = Brir.current(this);
        if (d == null) return;
        synchronized (engineLock) {
            if (engine == 0) return;
            long t0 = System.nanoTime();
            String err = Native.setBrir(engine, d.pcm, d.ch, d.rate);
            Log.i(TAG, "brir: " + (err == null ? d.describe() : err) + String.format(java.util.Locale.UK, " (%.0f ms)", (System.nanoTime() - t0) / 1e6));
        }
    }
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

    private volatile int runFs;

    /** A new block size: stop the audio thread and start it again with the new buffers (the engine stays). */
    private synchronized void restartAudio() {
        if (worker == null || engine == 0 || !running) return;
        stop = true;
        try { worker.join(2000); } catch (InterruptedException ignored) { }
        if (engine == 0 || !running) return;
        stop = false;
        final int fs = runFs;
        worker = new Thread(() -> run(fs), "hpv-audio");
        worker.setPriority(Thread.MAX_PRIORITY);
        worker.start();
    }

    private void start() {
        AudioManager am = getSystemService(AudioManager.class);
        int rate = 48000;
        try {
            String r = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
            if (r != null) rate = Math.max(44100, Math.min(48000, Integer.parseInt(r)));
        } catch (RuntimeException ignored) { }
        final int fs = rate;
        runFs = fs;
        engine = Native.create(fs);
        volDb = Prefs.volumeDb(this);
        loadBrir();   // before the settings, so a measured room starts with its set (a built-in load takes ~50 ms)
        push();
        stop = false;
        worker = new Thread(() -> run(fs), "hpv-audio");
        worker.setPriority(Thread.MAX_PRIORITY);
        worker.start();
    }

    /** Channels being captured (2, 6 or 8), and whether surround sound has been heard lately. */
    static volatile int captureChannels = 0;
    private volatile long surroundUntil = 0;

    /**
     * Playback capture, asking for 7.1, then 5.1, then stereo: what each phone gives differs. Multichannel is asked for
     * with a channel index mask, so the channels come in the order apps play them (FL FR FC LFE BL BR [SL SR]); stereo
     * apps fill only the first two.
     */
    private AudioRecord openCapture(int fs, int frames) {
        AudioPlaybackCaptureConfiguration.Builder cb = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN);
        for (int uid : Sessions.excludedUids(this)) cb.excludeUid(uid);
        AudioPlaybackCaptureConfiguration cfg = cb.build();
        for (int ch : new int[] {8, 6, 2}) {
            AudioRecord rec = null;
            try {
                AudioFormat.Builder fb = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(fs);
                if (ch == 2) fb.setChannelMask(AudioFormat.CHANNEL_IN_STEREO);
                else fb.setChannelIndexMask((1 << ch) - 1);
                rec = new AudioRecord.Builder().setAudioFormat(fb.build())
                        .setBufferSizeInBytes(Math.max(frames * 8, fs / 5) * ch * 4)   // 8 blocks, at least 200 ms
                        .setAudioPlaybackCaptureConfig(cfg).build();
                if (rec.getState() != AudioRecord.STATE_INITIALIZED || rec.getChannelCount() != ch)
                    throw new IllegalStateException("not initialised with " + ch + " channels");
                rec.startRecording();
                if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("didn't start");
                Log.i(TAG, "capturing " + ch + " channels");
                captureChannels = ch;
                return rec;
            } catch (RuntimeException e) {
                Log.i(TAG, ch + "-channel capture refused: " + e.getMessage());
                if (rec != null) rec.release();
                if (ch == 2) throw e;
            }
        }
        throw new IllegalStateException("no capture");
    }

    private void run(int fs) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        final int ms = Prefs.blockMs(this);
        final int frames = fs * ms / 1000;
        AudioRecord rec = null;
        AudioTrack track = null;
        try {
            rec = openCapture(fs, frames);
            final int ch = rec.getChannelCount();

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
                    .setBufferSizeInBytes(Math.max(trMin * 2, frames * 6 * 8))   // 6 blocks
                    .build();
            // a cushion of two blocks of silence first: the phone being briefly busy then doesn't run it dry
            float[] pad = new float[frames * 2 * 2];
            track.write(pad, 0, pad.length, AudioTrack.WRITE_BLOCKING);
            track.play();
            underruns0 = track.getUnderrunCount();
            outTrack = track;
            Log.i(TAG, "block " + ms + " ms (" + frames + " frames), output buffer " + track.getBufferSizeInFrames() + " frames");
            status = "On";
            float[] in = new float[frames * ch], out = new float[frames * 2];
            int have = 0;   // samples in `in`
            while (!stop) {
                int n = rec.read(in, have, in.length - have, AudioRecord.READ_BLOCKING);
                if (n < 0) throw new IllegalStateException("capture read error " + n);
                have += n;
                int fr = have / ch;
                if (fr == 0) continue;
                for (int k = 0; k < fr * ch; k++)   // the capture carries sound: Sessions uses it to judge what's captured
                    if (in[k] > 1e-4f || in[k] < -1e-4f) { Sessions.heardAt = System.currentTimeMillis(); break; }
                Native.processMc(engine, in, ch, out, fr);
                track.write(out, 0, fr * 2, AudioTrack.WRITE_BLOCKING);
                int rest = have - fr * ch;   // a partial frame (shouldn't happen): keep it
                if (rest > 0) System.arraycopy(in, fr * ch, in, 0, rest);
                have = rest;
                if (ch > 2 && Native.surroundSeen(engine)) surroundUntil = System.currentTimeMillis() + 3000;
            }
        } catch (Throwable t) {
            Log.e(TAG, "audio thread", t);
            status = "Stopped: " + t.getMessage();
            main.post(this::stopSelf);
        } finally {
            if (rec != null) { try { rec.stop(); } catch (RuntimeException ignored) { } rec.release(); }
            outTrack = null;
            if (track != null) { try { track.stop(); } catch (RuntimeException ignored) { } track.release(); }
            captureChannels = 0;
        }
    }

    private volatile AudioTrack outTrack;
    private volatile int underruns0;

    private void updateStatus() {
        if (!running || !status.startsWith("On")) return;
        StringBuilder sb = new StringBuilder("On");
        int ch = captureChannels;
        sb.append(ch == 8 ? " (7.1 capture" : ch == 6 ? " (5.1 capture" : " (stereo capture");
        sb.append(ch > 2 && System.currentTimeMillis() < surroundUntil ? ", surround sound playing" : "");
        sb.append(", ").append(Prefs.blockMs(this)).append(" ms blocks");
        AudioTrack t = outTrack;
        if (t != null) {
            try {
                int u = t.getUnderrunCount() - underruns0;
                if (u > 0) sb.append(", ").append(u).append(u == 1 ? " dropout" : " dropouts");
            } catch (RuntimeException ignored) { }
        }
        sb.append(")");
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
        synchronized (engineLock) { if (engine != 0) { Native.free(engine); engine = 0; } }
        if (projection != null) { projection.stop(); projection = null; }
        running = false;
        if (!status.startsWith("Stopped") && !status.startsWith("Couldn't")) status = "Off";
        super.onDestroy();
    }
}
