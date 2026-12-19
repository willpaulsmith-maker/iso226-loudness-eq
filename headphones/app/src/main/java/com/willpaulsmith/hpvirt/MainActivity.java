package com.willpaulsmith.hpvirt;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.function.IntFunction;

/** The settings screen. Settings are saved at once; the service picks them up by itself. */
public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 7, REQ_PERMS = 8, REQ_BRIR = 9;
    static final String MANUAL_URL =
        "https://github.com/willpaulsmith-maker/iso226-loudness-eq/blob/android/docs/Headphone_Virtualiser_Manual.md";

    private SharedPreferences prefs;
    private LinearLayout col;
    private float dp;
    private Switch onSwitch;
    private boolean settingSwitch = false;
    private long startingUntil = 0;   // the switch stays on while the service starts
    private TextView status, setupText, followInfo;
    private Button grantRecord;
    private RadioGroup upmixRadio;
    private TextView upmixNow;
    private View setupGroup, followGroup, fixedGroup, vinylGroup, vocalGroup, loudGroup, virtGroup, sizeGroup, brirGroup;
    private TextView brirInfo;
    private GraphView graph;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Prefs.get(this);
        dp = getResources().getDisplayMetrics().density;
        int pad = (int) (16 * dp);

        // two tabs: Settings and About
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs = new LinearLayout(this);
        Button tSettings = new Button(this, null, android.R.attr.borderlessButtonStyle);
        Button tAbout = new Button(this, null, android.R.attr.borderlessButtonStyle);
        tSettings.setText("Settings");
        tAbout.setText("About");
        tabs.addView(tSettings, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabs.addView(tAbout, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(tabs);

        ScrollView scroll = new ScrollView(this);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        ScrollView aboutScroll = about(pad);
        root.addView(aboutScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        View.OnClickListener pick = v -> {
            boolean a = v == tAbout;
            scroll.setVisibility(a ? View.GONE : View.VISIBLE);
            aboutScroll.setVisibility(a ? View.VISIBLE : View.GONE);
            tSettings.setAlpha(a ? 0.55f : 1f);
            tAbout.setAlpha(a ? 1f : 0.55f);
        };
        tSettings.setOnClickListener(pick);
        tAbout.setOnClickListener(pick);
        tAbout.setAlpha(0.55f);

        TextView title = new TextView(this);
        title.setText("Headphone Virtualiser");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        onSwitch = new Switch(this);
        onSwitch.setText("On (processes what other apps play)");
        onSwitch.setPadding(0, (int) (8 * dp), 0, (int) (4 * dp));
        onSwitch.setOnCheckedChangeListener((v, on) -> {
            if (settingSwitch) return;
            if (on) startProcessing(); else VirtService.stop(this);
        });
        col.addView(onSwitch);
        status = new TextView(this);
        status.setPadding(0, 0, 0, (int) (6 * dp));
        col.addView(status);

        // ---- setup (shown until everything is granted)
        LinearLayout sg = group(col);
        heading(sg, "Setup");
        setupText = new TextView(this);
        sg.addView(setupText);
        grantRecord = new Button(this);
        grantRecord.setText("Allow audio capture");
        grantRecord.setOnClickListener(v -> askPermissions());
        sg.addView(grantRecord);
        note(sg, "One time only, from a computer with adb (Android's USB debugging), so the app can see which apps "
                + "are playing and silence their unprocessed sound:");
        TextView cmd = new TextView(this);
        cmd.setText(adbCommands());
        cmd.setTypeface(Typeface.MONOSPACE);
        cmd.setTextSize(12);
        cmd.setTextIsSelectable(true);
        sg.addView(cmd);
        Button copy = new Button(this);
        copy.setText("Copy the commands");
        copy.setOnClickListener(v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("adb", adbCommands()));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        sg.addView(copy);
        note(sg, "The second command is optional: it stops Android asking to share the screen each time you switch on. "
                + "If it does ask, choose the entire screen (only the sound is used; nothing is recorded or kept).");
        setupGroup = sg;

        graph = new GraphView(this, status.getCurrentTextColor());
        col.addView(graph);

        // ---- block size
        heading(col, "Block size");
        radio(col, Prefs.BLOCK, 1, "10 ms (the least delay)", "20 ms (recommended)", "40 ms (if you still hear dropouts)");
        note(col, "How much sound is processed at a time. Bigger blocks keep the sound going when the phone is briefly busy, "
                + "at the cost of a little more delay (about three blocks in all). The status line counts any dropouts.");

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
        voc.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.VOCAL, c).apply(); show(); });

        // ---- virtualiser
        heading(col, "Headphone virtualisation");
        Switch virt = addSwitch(col, "Virtual speakers in a room", Prefs.VIRT, true);
        LinearLayout vg = group(col);
        TextView ml = new TextView(this);
        ml.setText("Room model");
        ml.setPadding(0, (int) (6 * dp), 0, 0);
        vg.addView(ml);
        radio(vg, Prefs.MODEL, 0, "Modelled: a head model, early reflections and reverb, in a room of the size you choose",
                "Measured: full binaural room impulse responses (BRIR), convolved");
        LinearLayout sz = group(vg);
        TextView rl = new TextView(this);
        rl.setText("Room size");
        rl.setPadding(0, (int) (6 * dp), 0, 0);
        sz.addView(rl);
        radio(sz, Prefs.ROOM, 1, "Small (a study)", "Medium (a living room)", "Large (a hall)");
        sizeGroup = sz;
        LinearLayout bg = group(vg);
        brirInfo = new TextView(this);
        brirInfo.setPadding(0, (int) (6 * dp), 0, 0);
        bg.addView(brirInfo);
        LinearLayout row = new LinearLayout(this);
        Button load = new Button(this), builtIn = new Button(this);
        load.setText("Load a BRIR file…");
        builtIn.setText("Use the built-in set");
        row.addView(load);
        row.addView(builtIn);
        bg.addView(row);
        load.setOnClickListener(x -> {
            Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            try { startActivityForResult(open, REQ_BRIR); } catch (RuntimeException e) { Toast.makeText(this, "No file picker", Toast.LENGTH_LONG).show(); }
        });
        builtIn.setOnClickListener(x -> { prefs.edit().putString(Prefs.BRIR_URI, "").putString(Prefs.BRIR_NAME, "").apply(); showBrir(); });
        addSwitch(bg, "Equalise to flat (so a centred voice sounds neutral)", Prefs.BRIR_EQ, true);
        note(bg, "Every speaker is convolved with what a real room did to it at each ear: the full reflections and reverb, "
                + "the ears' cues included. The built-in set is a living room measured with in-ear microphones (from "
                + "Impulcifer's demo). Your own: a WAV of 14 channels (HeSuVi, or Impulcifer's hesuvi.wav), 16 (Impulcifer's "
                + "hrir.wav) or 4 (a stereo pair: FL-L, FL-R, FR-L, FR-R). Turn \"Equalise to flat\" off for your own Impulcifer "
                + "measurement if it already includes headphone compensation. Room level scales everything after the first "
                + "2.5 ms (the direct sound). Adds about 21 ms of delay.");
        brirGroup = bg;
        showBrir();
        addSlider(vg, "Room level", Prefs.ROOM_PCT, 70, 0, 100, v -> v == 0 ? "none (speakers only)" : v + " %");
        note(vg, "Two speakers 30 degrees either side of you (5.1 and 7.1: each channel its own speaker), with the room's "
                + "reflections and reverb. Room level 0 keeps just the speakers (a natural crossfeed).");
        TextView ul = new TextView(this);
        ul.setText("Stereo upmix");
        ul.setTypeface(Typeface.DEFAULT_BOLD);
        ul.setPadding(0, (int) (10 * dp), 0, 0);
        vg.addView(ul);
        upmixRadio = radio(vg, Prefs.UPMIX, 0, "Off", "Music", "Movies & TV", "Wide");
        upmixNow = new TextView(this);
        upmixNow.setTextSize(13);
        vg.addView(upmixNow);
        note(vg, "Spreads stereo over 5.1 virtual speakers, as Surround Player's upmix does: what is in the middle (voices) "
                + "goes to the centre speaker, the room sound and anything out of phase to the rear pair, and the rest and the "
                + "bass stay in the front pair. Music keeps the centre light and the rears gentle; Movies & TV puts voices "
                + "firmly in the centre; Wide opens everything out. It only acts on stereo: a 5.1 or 7.1 film plays as it is, "
                + "and a 5.1 capture that only carries stereo is upmixed after a second, then handed back as soon as real "
                + "surround sound starts. Adds about 43 ms of delay while it runs.");
        virtGroup = vg;
        virt.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.VIRT, c).apply(); show(); });

        heading(col, "Bass");
        addSlider(col, "Bass (100 Hz)", Prefs.BASS, 0, -12, 12, v -> (v > 0 ? "+" : "") + v + " dB");

        // ---- loudness
        heading(col, "Loudness (ISO 226)");
        Switch loud = addSwitch(col, "Loudness compensation", Prefs.LOUD, false);
        LinearLayout lg = group(col);
        RadioGroup mode = new RadioGroup(this);
        RadioButton rFollow = new RadioButton(this), rFixed = new RadioButton(this);
        rFollow.setText("Follow the phone's volume buttons");
        rFixed.setText("Fixed level (set with the slider)");
        rFollow.setId(View.generateViewId());
        rFixed.setId(View.generateViewId());
        mode.addView(rFollow);
        mode.addView(rFixed);
        lg.addView(mode);
        mode.check(prefs.getBoolean(Prefs.FOLLOW, true) ? rFollow.getId() : rFixed.getId());
        mode.setOnCheckedChangeListener((g, id) -> { prefs.edit().putBoolean(Prefs.FOLLOW, id == rFollow.getId()).apply(); show(); });
        LinearLayout fg = group(lg);
        addSlider(fg, "Level at full volume", Prefs.MAX_SPL, 100, 70, 130, v -> v + " dB SPL");
        followInfo = new TextView(this);
        fg.addView(followInfo);
        followGroup = fg;
        LinearLayout xg = group(lg);
        addSlider(xg, "Listening level", Prefs.LISTEN, 60, 10, 120, v -> v + " dB SPL");
        fixedGroup = xg;
        addSlider(lg, "Reference level", Prefs.REF, 83, 10, 120, v -> v + " dB SPL");
        addSlider(lg, "Strength", Prefs.STRENGTH, 100, 0, 100, v -> v + " %");
        addSlider(lg, "Max boost / cut", Prefs.LIMIT, 15, 3, 30, v -> v + " dB");
        addSwitch(lg, "Extrapolate beyond ISO 226 range (20-90 phon)", Prefs.EXTRAP, true);
        addSwitch(lg, "Keep overall level (no headroom cut; peaks are limited)", Prefs.KEEP, true);
        TextView tl = new TextView(this);
        tl.setText("Treble above 12.5 kHz (ISO 226 has no data there)");
        tl.setPadding(0, (int) (8 * dp), 0, 0);
        lg.addView(tl);
        radio(lg, Prefs.TREBLE, 0, "Fade the boost to flat", "Hold the 12.5 kHz boost up to 20 kHz",
                "Continue the slope, up to the bass boost");
        loudGroup = lg;
        loud.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.LOUD, c).apply(); show(); });

        // ---- vinyl
        heading(col, "Vinyl feel");
        Switch vin = addSwitch(col, "Vinyl feel (before the room: it shapes the record)", Prefs.VINYL, false);
        LinearLayout ng = group(col);
        addSlider(ng, "Vinyl amount", Prefs.V_AMOUNT, 100, 0, 300, v -> v + " %");
        note(ng, "Warmth around 200 Hz, softer mids and top, narrower stereo. 100 % is subtle; the top-end cut and the "
                + "mid dip reach their full depth only at 300 %.");
        addSlider(ng, "Mono bass below", Prefs.V_MONO, 150, 0, 300, v -> v < 40 ? "off" : v + " Hz");
        addSlider(ng, "Warmth", Prefs.V_WARMTH, 30, 0, 300, v -> v + " %");
        addSlider(ng, "Surface noise", Prefs.V_NOISE, 0, 0, 100, v -> v == 0 ? "off" : v + " %");
        addSlider(ng, "Wow & flutter", Prefs.V_WOW, 0, 0, 100, v -> v == 0 ? "off" : v + " %");
        vinylGroup = ng;
        vin.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(Prefs.VINYL, c).apply(); show(); });

        heading(col, "Good to know");
        note(col, "Apps that don't allow their sound to be captured (Spotify and Chrome, for example) keep playing as they "
                + "always do, unprocessed; the status line names them. Processing adds a little delay, so video can "
                + "look slightly out of sync. Phone calls and notifications are never touched. Only one app can use this "
                + "kind of processing at a time: turn off other equaliser apps.");
        show();

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    private ScrollView about(int pad) {
        String version = "?";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException ignored) { }
        LinearLayout a = new LinearLayout(this);
        a.setOrientation(LinearLayout.VERTICAL);
        a.setPadding(pad * 2, pad * 2, pad * 2, pad * 2);
        TextView t = new TextView(this);
        t.setText("Headphone Virtualiser\n\nVersion " + version);
        t.setTextSize(18);
        a.addView(t);
        Button manual = new Button(this);
        manual.setText("Open the user manual");
        manual.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(MANUAL_URL))); } catch (RuntimeException ignored) { }
        });
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = pad * 2;
        a.addView(manual, mp);
        TextView cr = new TextView(this);
        cr.setText("Head model: C. P. Brown and R. O. Duda, \"A structural model for binaural sound synthesis\" (1998). "
                + "Loudness: ISO 226:2003 equal-loudness contours, the same filter as Surround Bridge and the ISO 226 "
                + "Loudness program. Capturing other apps without root works the way RootlessJamesDSP showed it can. The built-in measured room "
                + "(BRIR) comes from the demo recordings of Impulcifer by Jaakko Pasanen (MIT licence).");
        cr.setTextSize(12);
        cr.setAlpha(0.75f);
        cr.setPadding(0, pad * 2, 0, 0);
        a.addView(cr);
        ScrollView s = new ScrollView(this);
        s.addView(a);
        s.setVisibility(View.GONE);
        return s;
    }

    private String adbCommands() {
        return "adb shell pm grant " + getPackageName() + " android.permission.DUMP\n"
             + "adb shell appops set " + getPackageName() + " PROJECT_MEDIA allow";
    }

    // ---------------------------------------------------------------- switching on
    private boolean canRecord() { return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }

    private void askPermissions() {
        requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
    }

    private void startProcessing() {
        if (!canRecord()) {
            askPermissions();
            setSwitch(false);
            return;
        }
        if (!Sessions.hasDump(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("One-time setup needed")
                    .setMessage("Without it, every app would be heard twice (processed and unprocessed). Connect the phone "
                            + "to a computer with USB debugging on and run:\n\n" + adbCommands().split("\n")[0]
                            + "\n\n(The commands are under Setup, with a button to copy them.)")
                    .setPositiveButton("OK", null).show();
            setSwitch(false);
            return;
        }
        MediaProjectionManager pm = getSystemService(MediaProjectionManager.class);
        Intent i = Build.VERSION.SDK_INT >= 34
                ? pm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : pm.createScreenCaptureIntent();
        startingUntil = System.currentTimeMillis() + 8000;
        startActivityForResult(i, REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_BRIR) {
            if (result == RESULT_OK && data != null && data.getData() != null) pickedBrir(data.getData());
            return;
        }
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            startingUntil = 0;
            setSwitch(false);
            Toast.makeText(this, "Not started: the capture wasn't allowed", Toast.LENGTH_LONG).show();
            return;
        }
        Intent s = new Intent(this, VirtService.class).putExtra(VirtService.EXTRA_CODE, result).putExtra(VirtService.EXTRA_DATA, data);
        startForegroundService(s);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        refresh();
    }

    /** A BRIR file the user picked: check it, then use it. */
    private void pickedBrir(android.net.Uri u) {
        String name = u.getLastPathSegment() == null ? "your file" : u.getLastPathSegment();
        try (android.database.Cursor c = getContentResolver().query(u, new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        } catch (RuntimeException ignored) { }
        final String nm = name;
        new Thread(() -> {
            String err = null;
            try { Brir.load(this, u, nm); } catch (java.io.IOException | RuntimeException e) { err = e.getMessage(); }
            String e2 = err;
            handler.post(() -> {
                if (e2 != null) { Toast.makeText(this, "Can't use it: " + e2, Toast.LENGTH_LONG).show(); return; }
                try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (RuntimeException ignored) { }
                prefs.edit().putString(Prefs.BRIR_NAME, nm).putString(Prefs.BRIR_URI, u.toString()).apply();
                Toast.makeText(this, "Using " + nm, Toast.LENGTH_SHORT).show();
                showBrir();
            });
        }).start();
    }

    /** What the BRIR set is (read away from the main thread: a file can take a moment). */
    private void showBrir() {
        brirInfo.setText("Set: …");
        new Thread(() -> {
            Brir.Data d = Brir.current(this);
            String uri = prefs.getString(Prefs.BRIR_URI, "");
            String t = d == null ? "Set: none (couldn't read one)"
                    : "Set: " + d.describe() + (!uri.isEmpty() && d.builtIn ? " (your file couldn't be read)" : "");
            handler.post(() -> brirInfo.setText(t));
        }).start();
    }

    private void setSwitch(boolean on) {
        settingSwitch = true;
        onSwitch.setChecked(on);
        settingSwitch = false;
    }

    // ---------------------------------------------------------------- refreshing
    @Override protected void onResume() { super.onResume(); handler.post(tick); }
    @Override protected void onPause() { super.onPause(); handler.removeCallbacks(tick); }

    private void refresh() {
        if (VirtService.running) startingUntil = 0;
        boolean on = VirtService.running || System.currentTimeMillis() < startingUntil;
        if (onSwitch.isChecked() != on) setSwitch(on);   // it stopped by itself, or was on before the screen opened
        status.setText(VirtService.running || !VirtService.status.equals("Off") ? VirtService.status : "Off");
        boolean rec = canRecord(), dump = Sessions.hasDump(this);
        setupGroup.setVisibility(rec && dump ? View.GONE : View.VISIBLE);
        grantRecord.setVisibility(rec ? View.GONE : View.VISIBLE);
        setupText.setText((rec ? "✓ Audio capture allowed" : "✗ Audio capture not allowed yet") + "\n"
                + (dump ? "✓ Can see which apps are playing" : "✗ Can't see which apps are playing yet (adb, below)"));
        float vol = Prefs.volumeDb(this);
        if (followInfo != null) {
            int[] v = Prefs.volumeSteps(this);
            followInfo.setText(String.format(Locale.UK, "Now: volume %d of %d on %s, %.1f dB below full, so %.0f dB SPL",
                    v[0], v[1], Prefs.outputName(Prefs.outputType(getSystemService(android.media.AudioManager.class))),
                    -vol, Prefs.listenNow(this)));
        }
        graph.update(Prefs.loudness(this), prefs.getInt(Prefs.BASS, 0), vol);
        // the upmix: what it is doing now; while surround content plays there is nothing to upmix
        int um = prefs.getInt(Prefs.UPMIX, 0), us = VirtService.upmixState;
        boolean surround = VirtService.running && um > 0 && us == 2;
        for (int i = 0; i < upmixRadio.getChildCount(); i++) upmixRadio.getChildAt(i).setEnabled(!surround);
        upmixNow.setText(!VirtService.running || um == 0 ? ""
                : us == 1 ? "Now: upmixing stereo to 5.1"
                : surround ? "Now: this is already surround sound, so nothing is upmixed. Your choice comes back with stereo."
                : "Now: waiting for stereo");
        upmixNow.setVisibility(upmixNow.getText().length() > 0 ? View.VISIBLE : View.GONE);
    }

    private void show() {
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
        refresh();
    }

    // ---------------------------------------------------------------- building the screen
    private void heading(LinearLayout parent, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, (int) (18 * dp), 0, (int) (4 * dp));
        parent.addView(t);
    }

    private void note(LinearLayout parent, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        t.setAlpha(0.75f);
        t.setPadding(0, (int) (2 * dp), 0, (int) (6 * dp));
        parent.addView(t);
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
        s.setOnCheckedChangeListener((v, c) -> { prefs.edit().putBoolean(key, c).apply(); refresh(); });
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
            for (int i = 0; i < ids.length; ++i) if (ids[i] == id) prefs.edit().putInt(key, i).apply();
            if (Prefs.MODEL.equals(key)) show(); else refresh();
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
                if (fromUser) { prefs.edit().putInt(key, v).apply(); refresh(); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        t.setPadding(0, (int) (8 * dp), 0, 0);
        parent.addView(t);
        parent.addView(bar);
    }
}
