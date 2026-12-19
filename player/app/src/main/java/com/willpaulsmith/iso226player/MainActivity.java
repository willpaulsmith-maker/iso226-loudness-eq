package com.willpaulsmith.iso226player;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;

/** Now playing, the library, the sound settings and About. */
public class MainActivity extends Activity {
    private static final int REQ_FOLDER = 3, REQ_PERM = 4, REQ_BRIR = 5;
    static final String MANUAL_URL = "https://github.com/willpaulsmith-maker/iso226-loudness-eq/blob/android/docs/ISO226_Player_Manual.md";

    private SharedPreferences prefs;
    private float dp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private View[] pages;
    private Button[] tabs;

    // now playing
    private ImageView artView;
    private TextView npTitle, npLine, npFormat, npTimes;
    private SeekBar npSeek;
    private Button playBtn;
    private boolean dragging = false;
    private boolean syncing = false;   // a control is being moved to match a setting changed elsewhere
    private Bitmap shownArt;
    private Track shownTrack;

    // library
    private final List<Track> all = new ArrayList<>();
    private List<Track> shown = new ArrayList<>();
    private ArrayAdapter<Track> adapter;
    private EditText search;
    private TextView libSource;

    // sound
    private LinearLayout col;
    private GraphView graph;
    private View npUpmix;
    private View followGroup, fixedGroup, virtGroup, loudGroup, vinylGroup, vocalGroup, sizeGroup, brirGroup, npSize;
    private TextView followInfo, brirInfo;

    // SharedPreferences only keeps weak references to its listeners: keep them here
    private final List<SharedPreferences.OnSharedPreferenceChangeListener> listeners = new ArrayList<>();
    private void listen(SharedPreferences.OnSharedPreferenceChangeListener l) {
        listeners.add(l);
        prefs.registerOnSharedPreferenceChangeListener(l);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshNowPlaying();
            handler.postDelayed(this, 300);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Prefs.get(this);
        dp = getResources().getDisplayMetrics().density;
        StallWatch.start(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        String[] names = {"Playing", "Library", "Sound", "About"};
        tabs = new Button[names.length];
        pages = new View[] {nowPlaying(), library(), sound(), about()};
        for (int i = 0; i < names.length; i++) {
            Button t = new Button(this, null, android.R.attr.borderlessButtonStyle);
            t.setText(names[i]);
            final int k = i;
            t.setOnClickListener(v -> show(k));
            tabs[i] = t;
            bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(bar);
        for (View p : pages) root.addView(p, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        show(PlaybackService.get() != null && PlaybackService.get().current() != null ? 0 : 1);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_AUDIO}, REQ_PERM);
        loadLibrary();
        handleOpen(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handleOpen(i); }
    @Override protected void onResume() { super.onResume(); handler.post(tick); refreshSound(); }
    @Override protected void onPause() { super.onPause(); handler.removeCallbacks(tick); }
    @Override protected void onDestroy() {
        for (SharedPreferences.OnSharedPreferenceChangeListener l : listeners) prefs.unregisterOnSharedPreferenceChangeListener(l);
        super.onDestroy();
    }

    private void show(int k) {
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == k ? View.VISIBLE : View.GONE);
            tabs[i].setAlpha(i == k ? 1f : 0.55f);
        }
    }

    // ---------------------------------------------------------------- playing
    private void playList(List<Track> list, int at) {
        android.util.Log.i("ISO226Player", "play list of " + list.size() + " from " + at + ", service " + (PlaybackService.get() != null));
        if (list.isEmpty()) return;
        List<Track> copy = new ArrayList<>(list);
        PlaybackService s = PlaybackService.get();
        if (s != null) { s.setQueue(copy, at); show(0); return; }
        startForegroundService(new Intent(this, PlaybackService.class));
        handler.post(new Runnable() {   // wait for the service to start
            int tries = 0;
            @Override public void run() {
                PlaybackService ps = PlaybackService.get();
                if (ps != null) { ps.setQueue(copy, at); show(0); }
                else if (++tries < 50) handler.postDelayed(this, 50);
            }
        });
    }

    /** "Open with" from a file manager or another app. */
    private void handleOpen(Intent i) {
        if (i == null || !Intent.ACTION_VIEW.equals(i.getAction()) || i.getData() == null) return;
        // (the emulator test picks the decoder this way: 0 FFmpeg first, 1 Android's first)
        if (i.hasExtra("decoder")) prefs.edit().putInt(Prefs.DECODER, i.getIntExtra("decoder", 0)).commit();
        if (i.hasExtra("heavy")) {   // (the emulator test: everything on, the large room)
            boolean h = i.getBooleanExtra("heavy", false);
            prefs.edit().putBoolean(Prefs.VIRT, true).putInt(Prefs.ROOM, h ? 2 : 1).putInt(Prefs.ROOM_PCT, h ? 100 : 70)
                    .putBoolean(Prefs.LOUD, h).putBoolean(Prefs.VINYL, h).putInt(Prefs.V_WOW, h ? 50 : 0).commit();
        }
        if (i.hasExtra("model")) prefs.edit().putInt(Prefs.MODEL, i.getIntExtra("model", 0)).commit();   // (the test: 1 = BRIR)
        Uri u = i.getData();
        android.util.Log.i("ISO226Player", "open with: " + u + (i.hasExtra("heavy") ? ", heavy " + i.getBooleanExtra("heavy", false) : ""));
        new Thread(() -> {
            Track t = Library.tags(this, u, u.getLastPathSegment());
            handler.post(() -> { List<Track> l = new ArrayList<>(); l.add(t); playList(l, 0); });
        }).start();
        setIntent(new Intent());
    }

    private View nowPlaying() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * dp);
        v.setPadding(pad, pad, pad, pad);
        artView = new ImageView(this) {
            @Override protected void onMeasure(int w, int h) {   // square, as wide as there's room for
                int width = MeasureSpec.getSize(w), height = MeasureSpec.getSize(h);
                int s = height > 0 ? Math.min(width, height) : width;
                setMeasuredDimension(s, s);
            }
        };
        artView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        artView.setImageResource(R.drawable.ic_art_none);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        ap.gravity = Gravity.CENTER_HORIZONTAL;
        v.addView(artView, ap);
        npTitle = text(v, "", 20, true);
        npTitle.setPadding(0, (int) (12 * dp), 0, 0);
        npLine = text(v, "Pick something in Library", 15, false);
        npFormat = text(v, "", 12, false);
        npFormat.setAlpha(0.7f);
        npSeek = new SeekBar(this);
        npSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) npTimes.setText(time(p) + " / " + time(s.getMax())); }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                PlaybackService ps = PlaybackService.get();
                if (ps != null) ps.seekTo(s.getProgress());
            }
        });
        v.addView(npSeek);
        npTimes = text(v, "", 12, false);
        npTimes.setGravity(Gravity.END);
        LinearLayout ctl = new LinearLayout(this);
        ctl.setGravity(Gravity.CENTER);
        Button prev = new Button(this), next = new Button(this);
        playBtn = new Button(this);
        prev.setText("⏮");
        playBtn.setText("▶");
        next.setText("⏭");
        for (Button bt : new Button[] {prev, playBtn, next}) { bt.setTextSize(22); ctl.addView(bt); }
        prev.setOnClickListener(x -> { PlaybackService s = PlaybackService.get(); if (s != null) s.previous(); });
        next.setOnClickListener(x -> { PlaybackService s = PlaybackService.get(); if (s != null) s.skip(1); });
        playBtn.setOnClickListener(x -> { PlaybackService s = PlaybackService.get(); if (s != null) s.toggle(); });
        v.addView(ctl);
        // quick switch: the virtualiser, and the room
        Switch virt = new Switch(this);
        virt.setText("Headphone virtualiser (speakers in a room)");
        virt.setChecked(prefs.getBoolean(Prefs.VIRT, true));
        virt.setOnCheckedChangeListener((x, c) -> { if (!syncing) prefs.edit().putBoolean(Prefs.VIRT, c).apply(); });
        v.addView(virt);
        RadioGroup model = radio(v, Prefs.MODEL, 0, "Modelled room", "Measured (BRIR)");
        model.setOrientation(LinearLayout.HORIZONTAL);
        RadioGroup room = radio(v, Prefs.ROOM, 1, "Small", "Medium", "Large");
        room.setOrientation(LinearLayout.HORIZONTAL);
        npSize = room;
        room.setVisibility(prefs.getInt(Prefs.MODEL, 0) == 0 ? View.VISIBLE : View.GONE);
        // the stereo upmix: shown while a stereo track plays with the virtualiser on
        LinearLayout up = new LinearLayout(this);
        up.setOrientation(LinearLayout.VERTICAL);
        TextView upl = new TextView(this);
        upl.setText("Stereo upmix to 5.1");
        up.addView(upl);
        RadioGroup upr = radio(up, Prefs.UPMIX, 0, "Off", "Music", "Movies", "Wide");
        upr.setOrientation(LinearLayout.HORIZONTAL);
        v.addView(up);
        npUpmix = up;
        up.setVisibility(View.GONE);
        listen((s, k) -> {   // the size only means something for the modelled room
            if (Prefs.MODEL.equals(k)) handler.post(() -> npSize.setVisibility(prefs.getInt(Prefs.MODEL, 0) == 0 ? View.VISIBLE : View.GONE));
        });
        listen((s, k) -> {   // the Sound tab changes it too: follow, later and without answering back
            if (!Prefs.VIRT.equals(k)) return;
            handler.post(() -> {
                boolean on = prefs.getBoolean(Prefs.VIRT, true);
                if (virt.isChecked() == on) return;
                syncing = true;
                try { virt.setChecked(on); } finally { syncing = false; }
            });
        });
        return v;
    }

    private void refreshNowPlaying() {
        PlaybackService s = PlaybackService.get();
        Track t = s == null ? null : s.current();
        if (s != null) {
            String err = s.takeError();
            if (err != null) Toast.makeText(this, "Couldn't play: " + err, Toast.LENGTH_LONG).show();
        }
        if (t == null) { playBtn.setText("▶"); return; }
        if (t != shownTrack) {
            shownTrack = t;
            npTitle.setText(t.title);
            npLine.setText(t.line());
            shownArt = null;
            artView.setImageResource(R.drawable.ic_art_none);
            if (adapter != null) adapter.notifyDataSetChanged();
        }
        Bitmap a = s.art();
        if (a != null && a != shownArt) { shownArt = a; artView.setImageBitmap(a); }
        String f = s.format();
        boolean virt = prefs.getBoolean(Prefs.VIRT, true);
        int ch = s.channels();
        npUpmix.setVisibility(virt && ch > 0 && ch <= 2 ? View.VISIBLE : View.GONE);
        String how = !virt ? "virtualiser off" : s.upmixState() == 1 ? "stereo upmixed to 5.1, each channel a speaker"
                : (s.surround() ? "each channel a speaker in the room" : "virtual speakers")
                + (prefs.getInt(Prefs.MODEL, 0) == 1 ? " (measured room, BRIR)" : "");
        npFormat.setText((f.isEmpty() ? "" : f + " · " + how) + "\n" + s.diag());
        long d = s.duration(), p = s.position();
        if (!dragging) {
            npSeek.setMax((int) Math.max(1, d));
            npSeek.setProgress((int) Math.min(p, d));
            npTimes.setText(time(p) + " / " + time(d));
        }
        playBtn.setText(s.isPlaying() ? "⏸" : "▶");
    }

    private static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.UK, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                         : String.format(Locale.UK, "%d:%02d", s / 60, s % 60);
    }

    // ---------------------------------------------------------------- library
    private View library() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * dp);
        v.setPadding(pad, pad, pad, 0);
        LinearLayout row = new LinearLayout(this);
        Button phone = new Button(this), folder = new Button(this);
        phone.setText("Phone's music");
        folder.setText("Open folder…");
        row.addView(phone, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(folder, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        v.addView(row);
        phone.setOnClickListener(x -> { prefs.edit().remove(Prefs.LAST_FOLDER).apply(); loadLibrary(); });
        folder.setOnClickListener(x -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER));
        libSource = text(v, "", 13, false);
        libSource.setAlpha(0.75f);
        RadioGroup order = radio(v, Prefs.ORDER, 0, "Album", "Artist", "Title");
        order.setOrientation(LinearLayout.HORIZONTAL);
        listen((s, k) -> {
            if (Prefs.ORDER.equals(k)) { Library.sort(all, s.getInt(k, 0)); filter(); }
        });
        search = new EditText(this);
        search.setHint("Search titles, artists, albums");
        search.setSingleLine();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { filter(); }
            @Override public void afterTextChanged(Editable e) { }
        });
        v.addView(search);
        ListView list = new ListView(this);
        adapter = new ArrayAdapter<Track>(this, android.R.layout.simple_list_item_2, android.R.id.text1, shown) {
            @Override public View getView(int pos, View cv, ViewGroup parent) {
                View row = super.getView(pos, cv, parent);
                Track t = getItem(pos);
                TextView a = row.findViewById(android.R.id.text1), b = row.findViewById(android.R.id.text2);
                PlaybackService s = PlaybackService.get();
                boolean cur = s != null && s.current() != null && s.current().uri.equals(t.uri);
                a.setText((cur ? "▶ " : "") + t.title);
                a.setTypeface(null, cur ? Typeface.BOLD : Typeface.NORMAL);
                b.setText(t.line() + (t.durationMs > 0 ? "  · " + time(t.durationMs) : ""));
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, x, pos, id) -> playList(shown, pos));
        v.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return v;
    }

    private void loadLibrary() {
        String f = prefs.getString(Prefs.LAST_FOLDER, null);
        if (f != null) {
            Uri tree = Uri.parse(f);
            libSource.setText("Reading the folder…");
            new Thread(() -> {
                List<Track> l = Library.folder(this, tree);
                handler.post(() -> setLibrary(l, "Folder: " + folderName(tree) + " (" + l.size() + " tracks, in folder order)"));
            }).start();
            return;
        }
        String perm = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            libSource.setText("Allow access to your music to see it here (or use Open folder).");
            requestPermissions(new String[] {perm}, REQ_PERM);
            return;
        }
        libSource.setText("Reading your music…");
        new Thread(() -> {
            List<Track> l = Library.phoneMusic(this, prefs.getInt(Prefs.ORDER, 0));
            handler.post(() -> setLibrary(l, "Phone's music (" + l.size() + " tracks)"));
        }).start();
    }

    private void setLibrary(List<Track> l, String label) {
        all.clear();
        all.addAll(l);
        if (prefs.getString(Prefs.LAST_FOLDER, null) == null) Library.sort(all, prefs.getInt(Prefs.ORDER, 0));
        libSource.setText(label);
        filter();
    }

    private void filter() {
        shown = Library.filter(all, search.getText().toString());
        adapter.clear();
        adapter.addAll(shown);
        adapter.notifyDataSetChanged();
    }

    private String displayName(Uri u) {
        try (android.database.Cursor c = getContentResolver().query(u, new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) { }
        String l = u.getLastPathSegment();
        return l == null ? "your file" : l;
    }

    private static String folderName(Uri tree) {
        String id = DocumentsContract.getTreeDocumentId(tree);
        int c = id.lastIndexOf(':');
        String p = c >= 0 ? id.substring(c + 1) : id;
        return p.isEmpty() ? id : p;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_BRIR && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            String name = displayName(u);
            new Thread(() -> {   // check it before using it
                String err = null;
                try { Brir.load(this, u, name); } catch (java.io.IOException | RuntimeException e) { err = e.getMessage(); }
                String e2 = err;
                handler.post(() -> {
                    if (e2 != null) { Toast.makeText(this, "Can't use it: " + e2, Toast.LENGTH_LONG).show(); return; }
                    try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (RuntimeException ignored) { }
                    prefs.edit().putString(Prefs.BRIR_NAME, name).putString(Prefs.BRIR_URI, u.toString()).apply();
                    Toast.makeText(this, "Using " + name, Toast.LENGTH_SHORT).show();
                });
            }).start();
        }
        if (req == REQ_FOLDER && res == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            try { getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (RuntimeException ignored) { }
            prefs.edit().putString(Prefs.LAST_FOLDER, tree.toString()).apply();
            loadLibrary();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req == REQ_PERM && prefs.getString(Prefs.LAST_FOLDER, null) == null) {
            String perm = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
            if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED && all.isEmpty()) loadLibrary();
        }
    }

    // ---------------------------------------------------------------- sound
    private View sound() {
        ScrollView sv = new ScrollView(this);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * dp);
        col.setPadding(pad, pad, pad, pad);
        sv.addView(col);
        graph = new GraphView(this, 0xff888888);
        col.addView(graph);

        heading(col, "Pre-gain");
        addSlider(col, "Pre-gain (headroom)", Prefs.PRE, 0, -12, 0, v -> v == 0 ? "0 dB (off)" : v + " dB");
        note(col, "Turns the sound down before everything else, so the boosts that follow (bass, the room, loudness, vinyl warmth) "
                + "have room to work and the final limiter rarely has to squeeze loud passages. Make up the level with the volume.");

        heading(col, "Vocals");
        Switch voc = addSwitch(col, "Vocal enhancement", Prefs.VOCAL, false);
        LinearLayout vcg = group(col);
        addSlider(vcg, "Amount", Prefs.VOCAL_PCT, 50, 0, 100, v -> v == 0 ? "0 % (does nothing)" : v + " %");
        note(vcg, "Brings voices forward: lifts them, and turns the rest down in the same range while someone speaks or sings. It looks "
                + "for the voice in the centre channel (films) and in the middle between left and right (most music), so a snare or "
                + "a solo there comes up too. Sound at one side only is left alone. If loud passages sound squeezed, lower Pre-gain.");
        vocalGroup = vcg;
        voc.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.VOCAL, c).apply(); showGroups(); });

        heading(col, "Headphone virtualiser");
        Switch virt = addSwitch(col, "Virtual speakers in a room (stereo, 5.1 and 7.1)", Prefs.VIRT, true);
        LinearLayout vg = group(col);
        text(vg, "Room model", 14, false).setPadding(0, (int) (6 * dp), 0, 0);
        radio(vg, Prefs.MODEL, 0, "Modelled: a head model, early reflections and reverb, in a room of the size you choose",
                "Measured: full binaural room impulse responses (BRIR), convolved");
        LinearLayout sg = group(vg);
        text(sg, "Room size", 14, false).setPadding(0, (int) (6 * dp), 0, 0);
        radio(sg, Prefs.ROOM, 1, "Small (a study)", "Medium (a living room)", "Large (a hall)");
        sizeGroup = sg;
        LinearLayout bg = group(vg);
        brirInfo = text(bg, "", 14, false);
        brirInfo.setPadding(0, (int) (6 * dp), 0, 0);
        LinearLayout row = new LinearLayout(this);
        Button load = new Button(this), builtIn = new Button(this);
        load.setText("Load a BRIR file…");
        builtIn.setText("Use the built-in set");
        row.addView(load);
        row.addView(builtIn);
        bg.addView(row);
        load.setOnClickListener(x -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            try { startActivityForResult(pick, REQ_BRIR); } catch (RuntimeException e) { Toast.makeText(this, "No file picker", Toast.LENGTH_LONG).show(); }
        });
        builtIn.setOnClickListener(x -> prefs.edit().putString(Prefs.BRIR_URI, "").putString(Prefs.BRIR_NAME, "").apply());
        addSwitch(bg, "Equalise to flat (so a centred voice sounds neutral)", Prefs.BRIR_EQ, true);
        note(bg, "Every speaker is convolved with what a real room did to it at each ear: the full reflections and reverb, "
                + "your ears' cues included. The built-in set is a living room measured with in-ear microphones (from "
                + "Impulcifer's demo). Your own: a WAV of 14 channels (HeSuVi, or Impulcifer's hesuvi.wav), 16 (Impulcifer's "
                + "hrir.wav) or 4 (a stereo pair: FL-L, FL-R, FR-L, FR-R). Turn \"Equalise to flat\" off for your own Impulcifer "
                + "measurement if it already includes headphone compensation. Room level scales everything after the first "
                + "2.5 ms (the direct sound).");
        brirGroup = bg;
        listen((s, k) -> {
            if (Prefs.MODEL.equals(k)) handler.post(this::showGroups);
            if (Prefs.BRIR_URI.equals(k)) handler.post(this::showBrir);
        });
        showBrir();
        addSlider(vg, "Room level", Prefs.ROOM_PCT, 70, 0, 100, v -> v == 0 ? "none (speakers only)" : v + " %");
        note(vg, "Stereo comes from two speakers 30 degrees either side; 5.1 and 7.1 files put each channel on its own speaker "
                + "around you. Off: plain stereo (surround files are mixed down to stereo). For headphones, not speakers.");
        TextView ul = new TextView(this);
        ul.setText("Stereo upmix");
        ul.setTypeface(Typeface.DEFAULT_BOLD);
        ul.setPadding(0, (int) (10 * dp), 0, 0);
        vg.addView(ul);
        radio(vg, Prefs.UPMIX, 0, "Off", "Music", "Movies & TV", "Wide");
        note(vg, "Spreads stereo tracks over 5.1 virtual speakers, as Surround Player's upmix does: what is in the middle "
                + "(voices) goes to the centre speaker, the room sound and anything out of phase to the rear pair, and the rest "
                + "and the bass stay in the front pair. Music keeps the centre light and the rears gentle; Movies & TV puts "
                + "voices firmly in the centre; Wide opens everything out. 5.1 and 7.1 files play as they are. The Playing "
                + "tab shows it while a stereo track plays.");
        virtGroup = vg;
        virt.setOnCheckedChangeListener((v, c) -> { if (!syncing) prefs.edit().putBoolean(Prefs.VIRT, c).apply(); showGroups(); });
        listen((s, k) -> {
            if (!Prefs.VIRT.equals(k)) return;
            handler.post(() -> {
                boolean on = prefs.getBoolean(Prefs.VIRT, true);
                if (virt.isChecked() == on) return;
                syncing = true;
                try { virt.setChecked(on); } finally { syncing = false; }
                showGroups();
            });
        });

        heading(col, "Bass");
        addSlider(col, "Bass (100 Hz)", Prefs.BASS, 0, -12, 12, v -> (v > 0 ? "+" : "") + v + " dB");

        heading(col, "Loudness (ISO 226)");
        Switch loud = addSwitch(col, "Loudness compensation", Prefs.LOUD, false);
        LinearLayout lg = group(col);
        Switch follow = addSwitch(lg, "Adapt to the volume (the level follows the volume buttons)", Prefs.FOLLOW, true);
        LinearLayout fg = group(lg);
        addSlider(fg, "Level at full volume", Prefs.MAX_SPL, 100, 70, 130, v -> v + " dB SPL");
        followInfo = new TextView(this);
        fg.addView(followInfo);
        note(fg, "How loud your headphones play at full volume (about 100 dB SPL is typical). Turning the volume down adds more "
                + "correction, like the loudness button on a hi-fi amplifier.");
        followGroup = fg;
        LinearLayout xg = group(lg);
        addSlider(xg, "Listening level", Prefs.LISTEN, 60, 10, 120, v -> v + " dB SPL");
        fixedGroup = xg;
        follow.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.FOLLOW, c).apply(); showGroups(); });
        addSlider(lg, "Reference level", Prefs.REF, 83, 10, 120, v -> v + " dB SPL");
        addSlider(lg, "Strength", Prefs.STRENGTH, 100, 0, 100, v -> v + " %");
        addSlider(lg, "Max boost / cut", Prefs.LIMIT, 15, 3, 30, v -> v + " dB");
        addSwitch(lg, "Extrapolate beyond ISO 226 range (20-90 phon)", Prefs.EXTRAP, true);
        addSwitch(lg, "Keep overall level (no headroom cut; peaks are limited)", Prefs.KEEP, true);
        text(lg, "Treble above 12.5 kHz (ISO 226 has no data there)", 14, false).setPadding(0, (int) (8 * dp), 0, 0);
        radio(lg, Prefs.TREBLE, 0, "Fade the boost to flat", "Hold the 12.5 kHz boost up to 20 kHz", "Continue the slope, up to the bass boost");
        loudGroup = lg;
        loud.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.LOUD, c).apply(); showGroups(); });

        heading(col, "Vinyl feel");
        Switch vin = addSwitch(col, "Vinyl feel (shapes the record, before the room)", Prefs.VINYL, false);
        LinearLayout ng = group(col);
        addSlider(ng, "Vinyl amount", Prefs.V_AMOUNT, 100, 0, 300, v -> v + " %");
        note(ng, "Warmth around 200 Hz, softer mids and top, narrower stereo. 100 % is subtle; the top-end cut and mid dip reach "
                + "their full depth only at 300 %.");
        addSlider(ng, "Mono bass below", Prefs.V_MONO, 150, 0, 300, v -> v < 40 ? "off" : v + " Hz");
        addSlider(ng, "Warmth", Prefs.V_WARMTH, 30, 0, 300, v -> v + " %");
        addSlider(ng, "Surface noise", Prefs.V_NOISE, 0, 0, 100, v -> v == 0 ? "off" : v + " %");
        addSlider(ng, "Wow & flutter", Prefs.V_WOW, 0, 0, 100, v -> v == 0 ? "off" : v + " %");
        vinylGroup = ng;
        vin.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.VINYL, c).apply(); showGroups(); });
        note(col, "Nothing ever goes above -1 dBFS: a limiter at the end turns peaks down smoothly.");

        heading(col, "Decoder");
        radio(col, Prefs.DECODER, 0, "FFmpeg, and Android's for what FFmpeg can't play (best: full 24-bit)",
                "Android's, and FFmpeg for what Android can't play");
        note(col, FFDecoder.available
                ? "FFmpeg plays everything Android does at full resolution (Android's own decoders give 16-bit), plus DSD (DSF, "
                  + "DFF), APE, WavPack, TrueHD, DTS, WMA, Musepack, TAK and more, and reads their tags and cover art. Takes "
                  + "effect from the next track. The Playing tab says which decoder is in use."
                : "FFmpeg isn't in this build.");
        showGroups();
        sv.setVisibility(View.GONE);
        return sv;
    }

    private void showGroups() {
        boolean follow = prefs.getBoolean(Prefs.FOLLOW, true);
        followGroup.setVisibility(follow ? View.VISIBLE : View.GONE);
        fixedGroup.setVisibility(follow ? View.GONE : View.VISIBLE);
        virtGroup.setVisibility(prefs.getBoolean(Prefs.VIRT, true) ? View.VISIBLE : View.GONE);
        boolean measured = prefs.getInt(Prefs.MODEL, 0) == 1;
        sizeGroup.setVisibility(measured ? View.GONE : View.VISIBLE);
        brirGroup.setVisibility(measured ? View.VISIBLE : View.GONE);
        loudGroup.setVisibility(prefs.getBoolean(Prefs.LOUD, false) ? View.VISIBLE : View.GONE);
        vinylGroup.setVisibility(prefs.getBoolean(Prefs.VINYL, false) ? View.VISIBLE : View.GONE);
        vocalGroup.setVisibility(prefs.getBoolean(Prefs.VOCAL, false) ? View.VISIBLE : View.GONE);
        refreshSound();
    }

    /** What the BRIR set is (read away from the main thread: a file can take a moment). */
    private void showBrir() {
        if (brirInfo == null) return;
        brirInfo.setText("Set: …");
        new Thread(() -> {
            Brir.Data d = Brir.current(this);
            String uri = prefs.getString(Prefs.BRIR_URI, "");
            String t = d == null ? "Set: none (couldn't read one)"
                    : "Set: " + d.describe() + (!uri.isEmpty() && d.builtIn ? " (your file couldn't be read)" : "");
            handler.post(() -> brirInfo.setText(t));
        }).start();
    }

    private void refreshSound() {
        if (graph == null) return;
        float vol = Prefs.volumeDb(this);
        if (followInfo != null) {
            int[] v = Prefs.volumeSteps(this);
            followInfo.setText(String.format(Locale.UK, "Now: volume %d of %d on %s, %.1f dB below full, so %.0f dB SPL",
                    v[0], v[1], Prefs.outputName(Prefs.outputType(getSystemService(android.media.AudioManager.class))),
                    -vol, Prefs.listenNow(this)));
        }
        graph.update(Prefs.loudness(this), prefs.getInt(Prefs.BASS, 0), vol);
    }

    // ---------------------------------------------------------------- about
    private View about() {
        LinearLayout a = new LinearLayout(this);
        a.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (32 * dp);
        a.setPadding(pad, pad, pad, pad);
        String version = "?";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException ignored) { }
        text(a, "ISO 226 Player\n\nVersion " + version, 18, false);
        Button manual = new Button(this);
        manual.setText("Open the user manual");
        manual.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(MANUAL_URL))); } catch (RuntimeException ignored) { }
        });
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = pad;
        a.addView(manual, mp);
        // stall reports (the screen thread stuck for more than 0.7 s): to send if the app freezes
        heading(a, "If the app freezes");
        TextView rep = text(a, "", 11, false);
        rep.setTypeface(Typeface.MONOSPACE);
        rep.setTextIsSelectable(true);
        Runnable showRep = () -> rep.setText(StallWatch.reports(this));
        showRep.run();
        LinearLayout rb = new LinearLayout(this);
        Button copy = new Button(this), clr = new Button(this), upd = new Button(this);
        copy.setText("Copy report");
        upd.setText("Refresh");
        clr.setText("Clear");
        copy.setOnClickListener(v -> {
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                    android.content.ClipData.newPlainText("ISO 226 Player report", StallWatch.reports(this)));
            Toast.makeText(this, "Copied: paste it into a message", Toast.LENGTH_SHORT).show();
        });
        upd.setOnClickListener(v -> showRep.run());
        clr.setOnClickListener(v -> { StallWatch.clear(this); showRep.run(); });
        rb.addView(copy);
        rb.addView(upd);
        rb.addView(clr);
        a.addView(rb);
        TextView cr = text(a, "Plays FLAC, MP3, M4A/AAC, WAV, Ogg Vorbis, Opus and whatever else your phone decodes, in stereo or "
                + "multichannel. The sound engine is the Headphone Virtualiser's: head model after C. P. Brown and R. O. Duda (1998), "
                + "ISO 226:2003 loudness and the Vinyl feel as in Surround Bridge and the ISO 226 Loudness program. The built-in "
                + "measured room (BRIR) comes from the demo recordings of Impulcifer by Jaakko Pasanen (MIT licence).", 12, false);
        cr.setAlpha(0.75f);
        cr.setPadding(0, pad, 0, 0);
        ScrollView s = new ScrollView(this);
        s.addView(a);
        s.setVisibility(View.GONE);
        return s;
    }

    // ---------------------------------------------------------------- building blocks
    private TextView text(LinearLayout parent, String s, int size, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(t);
        return t;
    }

    private void heading(LinearLayout parent, String s) {
        text(parent, s, 17, true).setPadding(0, (int) (18 * dp), 0, (int) (4 * dp));
    }

    private void note(LinearLayout parent, String s) {
        TextView t = text(parent, s, 12, false);
        t.setAlpha(0.75f);
        t.setPadding(0, (int) (2 * dp), 0, (int) (6 * dp));
    }

    private LinearLayout group(LinearLayout parent) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        parent.addView(g, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return g;
    }

    private Switch addSwitch(LinearLayout parent, String label, String key, boolean def) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setChecked(prefs.getBoolean(key, def));
        s.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
        s.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(key, c).apply(); refreshSound(); });
        parent.addView(s);
        return s;
    }

    private RadioGroup radio(LinearLayout parent, String key, int def, String... names) {
        RadioGroup g = new RadioGroup(this);
        int[] ids = new int[names.length];
        for (int i = 0; i < names.length; ++i) {
            RadioButton r = new RadioButton(this);
            r.setText(names[i]);
            r.setId(View.generateViewId());
            ids[i] = r.getId();
            g.addView(r);
        }
        g.check(ids[Math.max(0, Math.min(names.length - 1, prefs.getInt(key, def)))]);
        g.setOnCheckedChangeListener((gr, id) -> {
            if (syncing) return;   // moved to match the other copy of this setting: not a choice of the user's
            for (int i = 0; i < ids.length; ++i) if (ids[i] == id && prefs.getInt(key, def) != i) prefs.edit().putInt(key, i).apply();
            refreshSound();
        });
        // The same setting shown on two tabs (the room size): follow the other copy, later and without answering back.
        // (Done at once, the two copies set each other off for ever and the screen froze.)
        listen((s, k) -> {
            if (!key.equals(k)) return;
            handler.post(() -> {
                int i = Math.max(0, Math.min(names.length - 1, prefs.getInt(key, def)));
                if (g.getCheckedRadioButtonId() == ids[i]) return;
                syncing = true;
                try { g.check(ids[i]); } finally { syncing = false; }
            });
        });
        parent.addView(g);
        return g;
    }

    private void addSlider(LinearLayout parent, String label, String key, int def, int min, int max, IntFunction<String> fmt) {
        TextView t = new TextView(this);
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(Math.min(max, Math.max(min, prefs.getInt(key, def))));
        Runnable showValue = () -> t.setText(label + ": " + fmt.apply(bar.getProgress()));
        showValue.run();
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean fromUser) {
                showValue.run();
                if (fromUser) { prefs.edit().putInt(key, v).apply(); refreshSound(); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        t.setPadding(0, (int) (8 * dp), 0, 0);
        parent.addView(t);
        parent.addView(bar);
    }
}
