package com.willpaulsmith.hpvirt;

import android.Manifest;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds other apps' audio sessions and mutes their own (unprocessed) output, so only our processed copy
 * (captured with Android's playback capture) is heard. The same approach as RootlessJamesDSP:
 *   * the sessions come from the system's audio service dumps, which need the DUMP permission
 *     (granted once with adb: see the setup notes in the app);
 *   * each session gets a DynamicsProcessing effect at the highest priority with its input gain at -200 dB.
 * Only sessions that playback capture really picks up are muted: usage media, game or unknown, from apps that
 * allow capture (the policy service's log, the track's own flags, and apps targeting Android 9 or older
 * don't allow it by default), and not this app. Everything else plays as it always did, unprocessed.
 */
final class Sessions {
    private static final String TAG = "HPV.Sessions";

    /** Apps never processed: Google's assistant and similar (their audio behaves oddly when captured). */
    static final String[] EXCLUDED = {
        "com.google.android.googlequicksearchbox", "com.google.android.as", "com.kieronquinn.app.pixelambientmusic"};

    static final class Info {
        final int sid, uid;
        final String pkg, usage;
        final int flags;
        Info(int sid, int uid, String pkg, String usage, int flags) {
            this.sid = sid; this.uid = uid; this.pkg = pkg; this.usage = usage; this.flags = flags;
        }
    }

    private final Context ctx;
    private final Map<Integer, AudioEffect> muted = new HashMap<>();
    private final Map<Integer, String> mutedPkg = new HashMap<>();
    private final Map<String, Boolean> captureAllowed = new HashMap<>();
    private final Set<String> blocked = new HashSet<>();   // apps that play but can't be captured
    private volatile String lastError = null;
    private boolean closed = false;   // after releaseAll: never mute again
    /** When the capture last carried sound (VirtService's audio thread sets it). */
    static volatile long heardAt = 0;
    /**
     * Apps the capture was heard to pick up although Android's records said they don't allow it (seen on real
     * phones: the app played twice, captured and unmuted). Kept in the settings, so it's right from the start next time.
     */
    private final Set<String> proven = new HashSet<>();
    private static final String PROVEN_KEY = "capture_proven";

    Sessions(Context c) {
        ctx = c.getApplicationContext();
        proven.addAll(Prefs.get(ctx).getStringSet(PROVEN_KEY, new HashSet<>()));
    }

    static boolean hasDump(Context c) {
        return c.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED;
    }

    synchronized List<String> processedApps() {
        return new ArrayList<>(new HashSet<>(mutedPkg.values()));
    }

    synchronized List<String> blockedApps() { return new ArrayList<>(blocked); }

    String error() { return lastError; }

    /** Look at what's playing and mute what we capture; release sessions that are gone. */
    synchronized void poll() {
        if (closed) return;
        Map<Integer, Info> now = find();
        if (now == null) return;
        blocked.clear();
        // Is an app we took for uncapturable really captured? Yes if the capture carries sound while nothing is muted
        // and every app playing captured usages is one of those.
        if (muted.isEmpty() && System.currentTimeMillis() - heardAt < 1500) {
            Set<String> playing = new HashSet<>();
            boolean onlyBlocked = true;
            for (Info i : now.values()) {
                if (!usageCaptured(i) || i.uid == Process.myUid() || java.util.Arrays.asList(EXCLUDED).contains(i.pkg)) continue;
                playing.add(i.pkg);
                if (allowedByRecords(i)) onlyBlocked = false;
            }
            if (onlyBlocked && !playing.isEmpty()) {
                boolean added = false;
                for (String p : playing) if (proven.add(p)) { added = true; Log.i(TAG, p + " is captured after all: muting its own output"); }
                if (added) Prefs.get(ctx).edit().putStringSet(PROVEN_KEY, new HashSet<>(proven)).apply();
            }
        }
        for (Info i : now.values()) {
            if (muted.containsKey(i.sid)) continue;
            if (!eligible(i)) continue;
            AudioEffect e = mute(i.sid);
            if (e != null) {
                muted.put(i.sid, e);
                mutedPkg.put(i.sid, i.pkg);
                Log.i(TAG, "muted session " + i.sid + " (" + i.pkg + ", " + i.usage + ")");
            }
        }
        for (Iterator<Map.Entry<Integer, AudioEffect>> it = muted.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, AudioEffect> m = it.next();
            if (!now.containsKey(m.getKey())) {
                release(m.getValue());
                mutedPkg.remove(m.getKey());
                it.remove();
            }
        }
    }

    /** Unmute everything (when processing stops). */
    synchronized void releaseAll() {
        closed = true;
        for (AudioEffect e : muted.values()) release(e);
        muted.clear();
        mutedPkg.clear();
    }

    private static boolean usageCaptured(Info i) {
        return i.usage.equals("USAGE_MEDIA") || i.usage.equals("USAGE_GAME") || i.usage.equals("USAGE_UNKNOWN");
    }

    private boolean eligible(Info i) {
        if (i.uid == Process.myUid() || i.pkg.equals(ctx.getPackageName())) return false;
        for (String x : EXCLUDED) if (x.equals(i.pkg)) return false;
        if (!usageCaptured(i)) return false;
        if (proven.contains(i.pkg)) return true;   // heard in the capture: whatever the records say
        if (!allowedByRecords(i)) { blocked.add(i.pkg); return false; }
        return true;
    }

    /** What Android's records say: the track's flags, the policy service's list, else the app's target SDK. */
    private boolean allowedByRecords(Info i) {
        // AudioAttributes.FLAG_NO_MEDIA_PROJECTION: this track refuses capture
        if ((i.flags & 0x400) != 0) return false;
        Boolean allowed = captureAllowed.get(i.pkg);
        if (allowed == null) {
            // not in the policy log: the manifest default (allowed from Android 10's target SDK on)
            try {
                ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(i.pkg, 0);
                allowed = ai.targetSdkVersion >= 29;
            } catch (PackageManager.NameNotFoundException e) {
                allowed = false;
            }
        }
        return allowed;
    }

    private AudioEffect mute(int sid) {
        try {
            DynamicsProcessing dp = new DynamicsProcessing(Integer.MAX_VALUE, sid, null);
            dp.setInputGainAllChannelsTo(-200f);
            dp.setEnabled(true);
            // another app may take the effect over: take it back when we can
            dp.setEnableStatusListener((effect, enabled) -> {
                if (!enabled) {
                    try { dp.setInputGainAllChannelsTo(-200f); effect.setEnabled(true); } catch (RuntimeException ignored) { }
                }
            });
            dp.setControlStatusListener((effect, granted) -> {
                if (granted) {
                    try { dp.setInputGainAllChannelsTo(-200f); effect.setEnabled(true); } catch (RuntimeException ignored) { }
                }
            });
            return dp;
        } catch (RuntimeException e) {
            lastError = "Couldn't mute session " + sid + ": " + e.getMessage();
            Log.w(TAG, lastError);
            return null;
        }
    }

    private static void release(AudioEffect e) {
        try { e.setEnabled(false); } catch (RuntimeException ignored) { }
        try { e.release(); } catch (RuntimeException ignored) { }
    }

    // ---------------------------------------------------------------- the dumps
    // Android 12+: the audio service lists each player with its session.
    private static final Pattern PLAYER31 = Pattern.compile(
        "AudioPlaybackConfiguration.*?u/pid:(\\d+)/(\\d+).*?usage=(\\w+).*?content=(\\w+)(.*?)sessionId:(\\d+)");
    // Android 10/11 (and a fallback): the policy service lists sessions.
    private static final Pattern POLICY29 = Pattern.compile(
        "Session Id:\\s*(\\d+)\\s+UID:\\s*(\\d+)[\\s\\S]*?Attributes:[\\s\\S]*?Content type:\\s*(\\w+)\\s*Usage:\\s*(\\w+)");
    private static final Pattern POLICY33 = Pattern.compile(
        "Session ID:\\s*(\\d+);\\s*uid\\s*(\\d+);[\\s\\S]*?Attributes:[\\s\\S]*?Content type:\\s*(\\w+)\\s*Usage:\\s*(\\w+)");
    private static final Pattern CAPTURE = Pattern.compile("allowPlaybackCapture=(\\S+?)\\s*,.*?packageName=(\\S+)");
    private static final Pattern FLAGS = Pattern.compile("flags=0x([0-9A-Fa-f]+)");

    private Map<Integer, Info> find() {
        if (!hasDump(ctx)) { lastError = "The DUMP permission isn't granted (see Setup)."; return null; }
        String policy = dump("media.audio_policy");
        if (policy != null) {
            Matcher m = CAPTURE.matcher(policy);
            while (m.find()) captureAllowed.put(m.group(2).replace("shared:", ""), "true".equalsIgnoreCase(m.group(1).trim()));
        }
        Map<Integer, Info> out = new HashMap<>();
        if (Build.VERSION.SDK_INT >= 31) {
            String audio = dump("audio");
            if (audio != null) {
                for (String line : audio.split("\n")) {
                    Matcher m = PLAYER31.matcher(line);
                    if (!m.find()) continue;
                    int uid = Integer.parseInt(m.group(1)), sid = Integer.parseInt(m.group(6));
                    if (sid <= 0) continue;
                    Matcher f = FLAGS.matcher(line);
                    int flags = 0;
                    if (f.find()) { try { flags = (int) Long.parseLong(f.group(1), 16); } catch (NumberFormatException ignored) { } }
                    out.put(sid, new Info(sid, uid, pkg(uid), m.group(3), flags));
                }
            }
        }
        if (out.isEmpty() && policy != null) {
            Matcher m = POLICY29.matcher(policy);
            if (!m.find()) m = POLICY33.matcher(policy); else m.reset();
            while (m.find()) {
                int sid = Integer.parseInt(m.group(1)), uid = Integer.parseInt(m.group(2));
                out.put(sid, new Info(sid, uid, pkg(uid), m.group(4), 0));
            }
        }
        lastError = null;
        return out;
    }

    private String pkg(int uid) {
        String[] p = ctx.getPackageManager().getPackagesForUid(uid);
        return p != null && p.length > 0 ? p[0] : String.valueOf(uid);
    }

    /** A system service's dump (what `dumpsys <service>` prints); needs the DUMP permission. */
    private String dump(String service) {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, service);
            if (b != null) {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                b.dumpAsync(pipe[1].getFileDescriptor(), new String[0]);
                pipe[1].close();
                try (InputStream in = new FileInputStream(pipe[0].getFileDescriptor())) {
                    String s = readAll(in);
                    pipe[0].close();
                    return s;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "binder dump of " + service + " failed: " + t);
        }
        try {   // fallback: the dumpsys tool, which runs as this app (so with its DUMP permission)
            java.lang.Process p = Runtime.getRuntime().exec(new String[] {"dumpsys", service});
            String s = readAll(p.getInputStream());
            p.waitFor();
            return s;
        } catch (Throwable t) {
            lastError = "Couldn't read the audio sessions: " + t.getMessage();
            return null;
        }
    }

    private static String readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toString(StandardCharsets.UTF_8.name());
    }

    /** uids of the excluded apps that are installed (so capture leaves them alone too). */
    static List<Integer> excludedUids(Context c) {
        List<Integer> u = new ArrayList<>();
        u.add(Process.myUid());
        for (String p : EXCLUDED) {
            try { u.add(c.getPackageManager().getApplicationInfo(p, 0).uid); } catch (PackageManager.NameNotFoundException ignored) { }
        }
        return u;
    }
}
