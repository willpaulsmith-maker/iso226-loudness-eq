package com.willpaulsmith.iso226player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Size;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Background playback: the queue, the PlayerEngine, a MediaSession (lock screen, headset and Bluetooth buttons, the
 * media notification), audio focus, and pausing when headphones are unplugged. The screen talks to it through get().
 */
public class PlaybackService extends Service {
    private static final String CHANNEL = "playback";
    static final String ACT_TOGGLE = "toggle", ACT_NEXT = "next", ACT_PREV = "prev", ACT_CLOSE = "close";

    private static volatile PlaybackService instance;
    static PlaybackService get() { return instance; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private PlayerEngine engine;
    private final List<Track> queue = new ArrayList<>();
    private int index = -1;
    private volatile Bitmap art, artSmall;   // the screen's, and a small copy for the notification and lock screen

    private static Bitmap scaled(Bitmap b, int max) {
        int w = b.getWidth(), h = b.getHeight();
        if (w <= max && h <= max) return b;
        float s = max / (float) Math.max(w, h);
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), true);
    }
    private volatile String error = null;
    private MediaSession session;
    private AudioManager am;
    private AudioFocusRequest focus;
    private boolean resumeOnFocus = false;
    private float lastVol = 999;
    private SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener prefsChanged = (s, k) -> pushSettings();

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { pause(); }   // headphones unplugged
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            float v = Prefs.volumeDb(PlaybackService.this);
            if (Math.abs(v - lastVol) >= 0.1f) pushSettings();
            updateState();
            main.postDelayed(this, 500);
        }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        am = getSystemService(AudioManager.class);
        prefs = Prefs.get(this);
        prefs.registerOnSharedPreferenceChangeListener(prefsChanged);
        engine = new PlayerEngine(this, new PlayerEngine.Listener() {
            @Override public void onEnded() { main.post(() -> { if (index + 1 < queue.size()) skip(1); else { pause(); seekTo(0); } }); }
            @Override public void onError(String m) { main.post(() -> { error = m; if (index + 1 < queue.size()) skip(1); else pause(); }); }
        });
        pushSettings();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW));
        session = new MediaSession(this, "ISO226Player");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { skip(1); }
            @Override public void onSkipToPrevious() { previous(); }
            @Override public void onSeekTo(long ms) { seekTo(ms); }
            @Override public void onStop() { pause(); }
        });
        session.setActive(true);
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener(fc -> {
                    if (fc == AudioManager.AUDIOFOCUS_LOSS) { resumeOnFocus = false; pause(); }
                    else if (fc == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT || fc == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                        if (isPlaying()) { resumeOnFocus = true; pause(); }
                    } else if (fc == AudioManager.AUDIOFOCUS_GAIN && resumeOnFocus) { resumeOnFocus = false; play(); }
                }, main)
                .build();
        startForegroundNow();
        main.post(tick);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundNow();
        String a = intent == null ? null : intent.getAction();
        if (ACT_TOGGLE.equals(a)) toggle();
        else if (ACT_NEXT.equals(a)) skip(1);
        else if (ACT_PREV.equals(a)) previous();
        else if (ACT_CLOSE.equals(a)) { pause(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        starter.shutdown();
        engine.release();
        am.abandonAudioFocusRequest(focus);
        try { unregisterReceiver(noisy); } catch (RuntimeException ignored) { }
        prefs.unregisterOnSharedPreferenceChangeListener(prefsChanged);
        session.release();
        instance = null;
        super.onDestroy();
    }

    // ---------------------------------------------------------------- the queue
    void setQueue(List<Track> tracks, int start) {
        queue.clear();
        queue.addAll(tracks);
        index = -1;
        if (!queue.isEmpty()) open(Math.max(0, Math.min(start, queue.size() - 1)), true);
    }

    List<Track> queue() { return queue; }
    int index() { return index; }
    Track current() { return index >= 0 && index < queue.size() ? queue.get(index) : null; }
    Bitmap art() { return art; }
    String takeError() { String e = error; error = null; return e; }
    boolean isPlaying() { return index >= 0 && !engine.isPaused(); }
    long position() { return engine.positionMs(); }
    long duration() { return engine.durationUs / 1000; }
    String format() { return engine.format; }
    boolean surround() { return engine.surround; }
    int upmixState() { return engine.upmixState; }
    int channels() { return engine.channelsNow(); }
    String diag() { return engine.diag(); }

    // starting a track waits for the previous one's decoder to stop: never on the screen's thread
    private final java.util.concurrent.ExecutorService starter = java.util.concurrent.Executors.newSingleThreadExecutor();

    private void open(int i, boolean play) {
        index = i;
        Track t = queue.get(i);
        if (play && am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) play = false;
        final boolean p = play;
        android.util.Log.i("ISO226Player", "open " + t.uri + ", play " + p);
        starter.execute(() -> engine.start(t, 0, p));
        art = null;
        artSmall = null;
        updateMeta(t);
        new Thread(() -> {
            Bitmap b = loadArt(this, t, 1000);
            Bitmap small = b == null ? null : scaled(b, 384);
            main.post(() -> { if (current() == t) { art = b; artSmall = small; updateMeta(t); } });
        }).start();
        updateState();
    }

    void play() {
        if (index < 0) return;
        if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        engine.play();
        updateState();
    }

    void pause() {
        engine.pause();
        updateState();
    }

    void toggle() { if (isPlaying()) pause(); else play(); }

    void skip(int d) {
        if (queue.isEmpty()) return;
        int n = index + d;
        if (n < 0 || n >= queue.size()) return;
        open(n, true);
    }

    /** Back to the start of the track, or to the previous one in its first 3 seconds. */
    void previous() {
        if (position() > 3000 || index == 0) seekTo(0); else skip(-1);
    }

    void seekTo(long ms) {
        engine.seekTo(ms);
        updateState();
    }

    private String brirKey = null;   // the BRIR file the engine has ("" = built in)

    void pushSettings() {
        String key = prefs.getString(Prefs.BRIR_URI, "");
        if (!key.equals(brirKey) && !starter.isShutdown()) {   // load it away from the main thread; the engine picks it up
            brirKey = key;
            starter.execute(() -> engine.brir(Brir.current(this)));
        }
        lastVol = Prefs.volumeDb(this);
        engine.settings(Prefs.virt(this), Prefs.loudness(this), lastVol, prefs.getInt(Prefs.DECODER, 0) == 0);
    }

    // ---------------------------------------------------------------- media session and notification
    private void updateMeta(Track t) {
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, t.durationMs);
        if (artSmall != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artSmall);
        session.setMetadata(m.build());
        startForegroundNow();
    }

    private boolean lastPlaying = false;

    private void updateState() {
        boolean p = isPlaying();
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(p ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position(), p ? 1f : 0f)
                .build());
        if (p != lastPlaying) { lastPlaying = p; startForegroundNow(); }
    }

    private PendingIntent action(String a, int code) {
        return PendingIntent.getService(this, code, new Intent(this, PlaybackService.class).setAction(a), PendingIntent.FLAG_IMMUTABLE);
    }

    private void startForegroundNow() {
        Track t = current();
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        boolean p = isPlaying();
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(t == null ? "ISO 226 Player" : t.title)
                .setContentText(t == null ? "" : t.line())
                .setLargeIcon(artSmall)
                .setContentIntent(open)
                .setOngoing(p)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_previous), "Previous", action(ACT_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, p ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                        p ? "Pause" : "Play", action(ACT_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_next), "Next", action(ACT_NEXT, 3)).build())
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Close", action(ACT_CLOSE, 4)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
    }

    // ---------------------------------------------------------------- album art
    /** The file's own picture, else the album's (MediaStore), else a cover image from its folder. */
    static Bitmap loadArt(Context c, Track t, int size) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(c, t.uri);
            byte[] pic = r.getEmbeddedPicture();
            if (pic != null) {
                Bitmap b = decode(pic, size);
                if (b != null) return b;
            }
        } catch (RuntimeException ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        if (t.albumId >= 0) {
            try {
                Uri a = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, t.albumId);
                return c.getContentResolver().loadThumbnail(a, new Size(size, size), null);
            } catch (Exception ignored) { }
        }
        byte[] ff = FFDecoder.cover(c, t.uri);   // what Android can't read (DSF, APE, WavPack...)
        if (ff != null) {
            Bitmap b = decode(ff, size);
            if (b != null) return b;
        }
        if (t.folderArt != null) {
            try (InputStream in = c.getContentResolver().openInputStream(t.folderArt)) {
                byte[] all = in.readAllBytes();
                return decode(all, size);
            } catch (Exception ignored) { }
        }
        return null;
    }

    private static Bitmap decode(byte[] data, int size) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        int s = 1;
        while (o.outWidth / (s * 2) >= size && o.outHeight / (s * 2) >= size) s *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = s;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }
}
