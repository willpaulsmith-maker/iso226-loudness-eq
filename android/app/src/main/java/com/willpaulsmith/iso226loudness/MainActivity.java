package com.willpaulsmith.iso226loudness;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

/** The settings screen. Everything is saved at once; the service picks changes up by itself. */
public class MainActivity extends Activity {

    private SharedPreferences prefs;
    private LinearLayout col;
    private GraphView graph;
    private TextView status, followInfo, carInfo, dumpInfo;
    private View followGroup, fixedGroup;
    private View vinylGroup, vocalGroup;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private float dp;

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

        // two tabs: Settings (everything below) and About (name and version)
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        Button tSettings = new Button(this, null, android.R.attr.borderlessButtonStyle);
        Button tAbout = new Button(this, null, android.R.attr.borderlessButtonStyle);
        tSettings.setText("Settings");
        tAbout.setText("About");
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tabs.addView(tSettings, half);
        tabs.addView(tAbout, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(tabs);

        ScrollView scroll = new ScrollView(this);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * dp);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView about = new TextView(this);
        String version = "?";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) { }
        about.setText(getString(R.string.app_name) + "\n\nVersion " + version);
        about.setTextSize(18);
        Button manual = new Button(this);
        manual.setText("Open the user manual");
        manual.setOnClickListener(v -> {
            try {
                startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(
                        "https://github.com/willpaulsmith-maker/iso226-loudness-eq/blob/android/docs/ISO226_Loudness_Android_Manual.md")));
            } catch (RuntimeException ignored) { }
        });
        LinearLayout aboutPage = new LinearLayout(this);
        aboutPage.setOrientation(LinearLayout.VERTICAL);
        aboutPage.setPadding(pad * 2, pad * 2, pad * 2, pad * 2);
        aboutPage.addView(about);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = pad * 2;
        aboutPage.addView(manual, mp);
        ScrollView aboutScroll = new ScrollView(this);
        aboutScroll.addView(aboutPage);
        aboutScroll.setVisibility(View.GONE);
        root.addView(aboutScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        View.OnClickListener pick = v -> {
            boolean showAbout = v == tAbout;
            scroll.setVisibility(showAbout ? View.GONE : View.VISIBLE);
            aboutScroll.setVisibility(showAbout ? View.VISIBLE : View.GONE);
            tSettings.setAlpha(showAbout ? 0.55f : 1f);
            tAbout.setAlpha(showAbout ? 1f : 0.55f);
        };
        tSettings.setOnClickListener(pick);
        tAbout.setOnClickListener(pick);
        tAbout.setAlpha(0.55f);

        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        Switch on = addSwitch("Loudness filter on", Prefs.ENABLED, false);
        on.setOnCheckedChangeListener((v, c) -> {
            prefs.edit().putBoolean(Prefs.ENABLED, c).apply();
            if (c) LoudnessService.start(this); else LoudnessService.stop(this);
            refresh();
        });

        status = new TextView(this);
        status.setPadding(0, (int) (4 * dp), 0, (int) (8 * dp));
        col.addView(status);

        graph = new GraphView(this, status.getCurrentTextColor());
        col.addView(graph);

        // ---- listening level
        heading("Listening level");
        RadioGroup mode = new RadioGroup(this);
        RadioButton rFollow = new RadioButton(this), rFixed = new RadioButton(this);
        rFollow.setText("Follow the phone's volume buttons");
        rFixed.setText("Fixed level (set with the slider)");
        rFollow.setId(View.generateViewId());
        rFixed.setId(View.generateViewId());
        mode.addView(rFollow);
        mode.addView(rFixed);
        col.addView(mode);
        boolean follow = prefs.getBoolean(Prefs.FOLLOW, true);
        mode.check(follow ? rFollow.getId() : rFixed.getId());
        mode.setOnCheckedChangeListener((g, id) -> {
            prefs.edit().putBoolean(Prefs.FOLLOW, id == rFollow.getId()).apply();
            showModeGroups();
            refresh();
        });

        LinearLayout fg = group();
        addSlider(fg, "Level at full volume", "%d dB SPL", Prefs.MAX_SPL, 100, 70, 130);
        followInfo = new TextView(this);
        fg.addView(followInfo);
        note(fg, "How loud your usual headphones or speaker play at full volume. About 100 dB SPL is typical for "
                + "headphones; lower it if quiet listening sounds too bass-heavy.");
        followGroup = fg;

        LinearLayout xg = group();
        addSlider(xg, "Listening level", "%d dB SPL", Prefs.LISTEN, 60, 10, 120);
        fixedGroup = xg;
        showModeGroups();

        // ---- the curve
        heading("Curve");
        addSlider(col, "Reference level", "%d dB SPL", Prefs.REF, 83, 10, 120);
        addSlider(col, "Strength", "%d %%", Prefs.STRENGTH, 100, 0, 100);
        addSlider(col, "Max boost / cut", "%d dB", Prefs.LIMIT, 15, 3, 30);
        addSwitch("Extrapolate beyond ISO 226 range (20-90 phon)", Prefs.EXTRAP, true);
        addSwitch("Keep overall level (no headroom cut; peaks are limited)", Prefs.KEEP, true);
        addSlider(col, "Pre-gain (headroom)", "%d dB", Prefs.PRE, 0, -12, 0);
        note(col, "Turns the sound down before the filter, so its boosts have room and the limiter rarely has to squeeze "
                + "loud passages. Make up the level with the volume. (Keep overall level off cuts by the largest boost on "
                + "top of this.)");
        // above 12.5 kHz, where ISO 226 has no data
        TextView tl = new TextView(this);
        tl.setText("Treble above 12.5 kHz (ISO 226 has no data there)");
        tl.setPadding(0, (int) (8 * dp), 0, 0);
        col.addView(tl);
        RadioGroup treble = new RadioGroup(this);
        String[] tNames = {"Fade the boost to flat", "Hold the 12.5 kHz boost up to 20 kHz", "Continue the slope, up to the bass boost"};
        int[] tIds = new int[3];
        for (int i = 0; i < 3; ++i) {
            RadioButton r = new RadioButton(this);
            r.setText(tNames[i]);
            r.setId(View.generateViewId());
            tIds[i] = r.getId();
            treble.addView(r);
        }
        treble.check(tIds[Prefs.trebleMode(this)]);
        treble.setOnCheckedChangeListener((g, id) -> {
            for (int i = 0; i < 3; ++i)
                if (tIds[i] == id) prefs.edit().putInt(Prefs.TREBLE, i).apply();
            refresh();
        });
        col.addView(treble);

        // ---- vinyl
        heading("Vinyl");
        Switch vin = addSwitch("Vinyl tone (rumble filter, a little low-mid body, softer top)", Prefs.VINYL, false);
        LinearLayout vg = group();
        addSlider(vg, "Vinyl amount", "%d %%", Prefs.VINYL_AMT, 100, 0, 300);
        note(vg, "100 % is subtle: the 200 Hz body grows with the amount, while the softer top and the 3.2 kHz dip "
                + "reach their full depth only at 300 %.");
        vinylGroup = vg;
        vin.setOnCheckedChangeListener((v, c) -> {
            prefs.edit().putBoolean(Prefs.VINYL, c).apply();
            vinylGroup.setVisibility(c ? View.VISIBLE : View.GONE);
            refresh();
        });
        vinylGroup.setVisibility(vin.isChecked() ? View.VISIBLE : View.GONE);

        // ---- vocal presence
        heading("Vocals");
        Switch voc = addSwitch("Vocal presence (voices clearer)", Prefs.VOCAL, false);
        LinearLayout vcg = group();
        addSlider(vcg, "Amount", "%d %%", Prefs.VOCAL_PCT, 50, 0, 100);
        note(vcg, "Lifts the range where voices are clearest (about +7 dB at 3 kHz at 100 %) and takes a little mud out of the "
                + "low mids: the green line on the graph. Through Android's equaliser it can't tell a voice from the instruments "
                + "around it, so it can't turn those down while someone speaks as the Windows version and the Headphone "
                + "Virtualiser do; start around 50 %.");
        vocalGroup = vcg;
        voc.setOnCheckedChangeListener((v, c) -> {
            prefs.edit().putBoolean(Prefs.VOCAL, c).apply();
            vocalGroup.setVisibility(c ? View.VISIBLE : View.GONE);
            refresh();
        });
        vocalGroup.setVisibility(voc.isChecked() ? View.VISIBLE : View.GONE);
        note(col, "The mono bass, crosstalk, warmth, surface noise and wow & flutter of the Windows version need to "
                + "mix the channels, add harmonics or noise, or delay the sound, which Android's system-wide equaliser "
                + "can't do without a rooted phone.");

        // ---- car edition: Android Auto
        if (BuildConfig.CAR) {
            heading("Android Auto");
            Switch carAuto = addSwitch("Use a fixed listening level in the car", Prefs.CAR_AUTO, true);
            LinearLayout cg = group();
            addSlider(cg, "Listening level in the car", "%d dB SPL", Prefs.CAR_LISTEN, 75, 40, 110);
            carInfo = new TextView(this);
            cg.addView(carInfo);
            note(cg, "Used while Android Auto is connected (Android is then in car mode), in place of the phone's volume: "
                    + "the car's own volume knob can't be seen from the phone. Set it to how loud you usually listen when driving.");
            carAuto.setOnCheckedChangeListener((v, c) -> {
                prefs.edit().putBoolean(Prefs.CAR_AUTO, c).apply();
                cg.setVisibility(c ? View.VISIBLE : View.GONE);
                refresh();
            });
            cg.setVisibility(carAuto.isChecked() ? View.VISIBLE : View.GONE);

            addSwitch("Per-app mode (the filter follows the music to Android Auto)", Prefs.PER_APP, true);
            note(col, "Puts the filter on each music app's own sound rather than on the phone's output, so it goes with the "
                    + "music wherever Android sends it, Android Auto included. Apps that announce themselves to equalisers "
                    + "(many music players do) work straight away; for every app, run this once from a computer with adb "
                    + "(USB debugging on):");
            String cmd = "adb shell pm grant " + getPackageName() + " android.permission.DUMP";
            TextView ct = new TextView(this);
            ct.setText(cmd);
            ct.setTypeface(Typeface.MONOSPACE);
            ct.setTextSize(12);
            ct.setTextIsSelectable(true);
            col.addView(ct);
            Button copy = new Button(this);
            copy.setText("Copy the command");
            copy.setOnClickListener(v -> {
                getSystemService(android.content.ClipboardManager.class)
                        .setPrimaryClip(android.content.ClipData.newPlainText("adb", cmd));
                android.widget.Toast.makeText(this, "Copied", android.widget.Toast.LENGTH_SHORT).show();
            });
            col.addView(copy);
            dumpInfo = new TextView(this);
            col.addView(dumpInfo);
        }

        // ---- other
        heading("Other");
        addSwitch("Start when the phone starts", Prefs.BOOT, false);
        note(col, "Only one app can use Android's system-wide audio effect at a time: turn off other equaliser "
                + "apps (and your phone's own sound effects, if it has an option for them) if this has no effect.");

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);

        // was on when the app was last closed (or the service was stopped by the system): start it again
        if (prefs.getBoolean(Prefs.ENABLED, false) && !LoudnessService.running) LoudnessService.start(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    private void refresh() {
        boolean on = prefs.getBoolean(Prefs.ENABLED, false);
        status.setText(on ? LoudnessService.status : "Off");
        Dsp.Params p = Prefs.params(this);
        if (followInfo != null) {
            int[] v = Prefs.volumeSteps(this);
            followInfo.setText(String.format(Locale.UK, "Now: volume %d of %d on %s, %.1f dB below full, so %.0f dB SPL",
                    v[0], v[1], Prefs.outputName(Prefs.outputType(getSystemService(android.media.AudioManager.class))),
                    -Prefs.volumeDb(this), p.listen));
        }
        graph.set(p, true);
        if (carInfo != null) carInfo.setText(Prefs.inCar(this) ? "Now: in the car (Android Auto), using this level" : "Now: not in the car");
        if (dumpInfo != null) dumpInfo.setText(AppSessions.hasDump(this)
                ? "\u2713 Granted: every music app is processed" : "\u2717 Not granted yet: only apps that announce themselves");
    }

    private void showModeGroups() {
        boolean follow = prefs.getBoolean(Prefs.FOLLOW, true);
        followGroup.setVisibility(follow ? View.VISIBLE : View.GONE);
        fixedGroup.setVisibility(follow ? View.GONE : View.VISIBLE);
    }

    // ---------------------------------------------------------------- building the screen
    private void heading(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, (int) (18 * dp), 0, (int) (4 * dp));
        col.addView(t);
    }

    private void note(LinearLayout parent, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        t.setAlpha(0.75f);
        t.setPadding(0, (int) (2 * dp), 0, (int) (6 * dp));
        parent.addView(t);
    }

    private LinearLayout group() {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        col.addView(g, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return g;
    }

    private Switch addSwitch(String label, String key, boolean def) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setChecked(prefs.getBoolean(key, def));
        s.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
        s.setOnCheckedChangeListener((CompoundButton v, boolean c) -> {
            prefs.edit().putBoolean(key, c).apply();
            refresh();
        });
        col.addView(s);
        return s;
    }

    private void addSlider(LinearLayout parent, String label, String fmt, String key, int def, int min, int max) {
        TextView t = new TextView(this);
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(Math.min(max, Math.max(min, prefs.getInt(key, def))));
        Runnable show = () -> t.setText(label + ": " + String.format(Locale.UK, fmt, bar.getProgress()));
        show.run();
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean fromUser) {
                show.run();
                if (fromUser) {
                    prefs.edit().putInt(key, v).apply();
                    refresh();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        t.setPadding(0, (int) (8 * dp), 0, 0);
        parent.addView(t);
        parent.addView(bar);
    }
}
