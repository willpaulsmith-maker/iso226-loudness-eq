package com.willpaulsmith.iso226loudness;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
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
 * Per-app mode (the car edition): the loudness filter on each playing app's own audio session rather than on
 * the output mix. An effect on a session goes wherever Android sends that app's sound, Android Auto included.
 * Sessions come from the audio services' dumps (DUMP permission, granted once with adb), and from the
 * announcements music players send for equaliser apps (no permission needed).
 */
final class AppSessions {
    private static final String TAG = "ISO226.Sessions";

    interface Factory { DynamicsProcessing make(int sid); }

    private final Context ctx;
    private final Factory factory;
    private final Map<Integer, DynamicsProcessing> fx = new HashMap<>();
    private final Map<Integer, String> fxPkg = new HashMap<>();
    private final Map<Integer, String> announced = new HashMap<>();   // from OPEN_AUDIO_EFFECT_CONTROL_SESSION
    private boolean closed = false;

    AppSessions(Context c, Factory f) { ctx = c.getApplicationContext(); factory = f; }

    static boolean hasDump(Context c) {
        return c.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED;
    }

    synchronized void announce(int sid, String pkg, boolean open) {
        if (sid <= 0) return;
        if (open) announced.put(sid, pkg == null ? "?" : pkg); else announced.remove(sid);
    }

    /** Sessions now, with an effect on each new one; effects on sessions that have gone are released. */
    synchronized void poll() {
        if (closed) return;
        Map<Integer, String> now = new HashMap<>(announced);
        if (hasDump(ctx)) now.putAll(find());
        for (Map.Entry<Integer, String> e : now.entrySet()) {
            int sid = e.getKey();
            if (fx.containsKey(sid) || e.getValue().equals(ctx.getPackageName())) continue;
            try {
                DynamicsProcessing d = factory.make(sid);
                if (d != null) { fx.put(sid, d); fxPkg.put(sid, e.getValue()); }
            } catch (RuntimeException ex) {
                Log.w(TAG, "session " + sid + ": " + ex.getMessage());
            }
        }
        for (Iterator<Map.Entry<Integer, DynamicsProcessing>> it = fx.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, DynamicsProcessing> m = it.next();
            if (!now.containsKey(m.getKey())) {
                release(m.getValue());
                fxPkg.remove(m.getKey());
                it.remove();
            }
        }
    }

    synchronized List<DynamicsProcessing> effects() { return new ArrayList<>(fx.values()); }

    synchronized List<String> apps() { return new ArrayList<>(new HashSet<>(fxPkg.values())); }

    synchronized void releaseAll() {
        closed = true;
        for (DynamicsProcessing d : fx.values()) release(d);
        fx.clear();
        fxPkg.clear();
    }

    private static void release(DynamicsProcessing d) {
        try { d.setEnabled(false); } catch (RuntimeException ignored) { }
        try { d.release(); } catch (RuntimeException ignored) { }
    }

    // ---------------------------------------------------------------- the dumps
    private static final Pattern PLAYER31 = Pattern.compile(
        "AudioPlaybackConfiguration.*?u/pid:(\\d+)/(\\d+).*?usage=(\\w+).*?sessionId:(\\d+)");
    private static final Pattern POLICY29 = Pattern.compile(
        "Session Id:\\s*(\\d+)\\s+UID:\\s*(\\d+)[\\s\\S]*?Attributes:[\\s\\S]*?Content type:\\s*(\\w+)\\s*Usage:\\s*(\\w+)");
    private static final Pattern POLICY33 = Pattern.compile(
        "Session ID:\\s*(\\d+);\\s*uid\\s*(\\d+);[\\s\\S]*?Attributes:[\\s\\S]*?Content type:\\s*(\\w+)\\s*Usage:\\s*(\\w+)");

    private static boolean music(String usage) {
        return usage.equals("USAGE_MEDIA") || usage.equals("USAGE_GAME") || usage.equals("USAGE_UNKNOWN");
    }

    private Map<Integer, String> find() {
        Map<Integer, String> out = new HashMap<>();
        int me = Process.myUid();
        if (Build.VERSION.SDK_INT >= 31) {
            String audio = dump("audio");
            if (audio != null)
                for (String line : audio.split("\n")) {
                    Matcher m = PLAYER31.matcher(line);
                    if (!m.find()) continue;
                    int uid = Integer.parseInt(m.group(1)), sid = Integer.parseInt(m.group(4));
                    if (sid > 0 && uid != me && music(m.group(3))) out.put(sid, pkg(uid));
                }
        }
        if (out.isEmpty()) {
            String policy = dump("media.audio_policy");
            if (policy != null) {
                Matcher m = POLICY29.matcher(policy);
                if (!m.find()) m = POLICY33.matcher(policy); else m.reset();
                while (m.find()) {
                    int sid = Integer.parseInt(m.group(1)), uid = Integer.parseInt(m.group(2));
                    if (sid > 0 && uid != me && music(m.group(4))) out.put(sid, pkg(uid));
                }
            }
        }
        return out;
    }

    private String pkg(int uid) {
        String[] p = ctx.getPackageManager().getPackagesForUid(uid);
        return p != null && p.length > 0 ? p[0] : String.valueOf(uid);
    }

    private static String dump(String service) {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, service);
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
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[] {"dumpsys", service});
            String s = readAll(p.getInputStream());
            p.waitFor();
            return s;
        } catch (Throwable t) {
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
}
