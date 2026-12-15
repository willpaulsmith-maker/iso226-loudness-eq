package com.willpaulsmith.iso226player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Watches the main (screen) thread: if it doesn't answer for 0.7 s, records what it's doing (its stack) while it's
 * stuck, plus how long it stayed stuck. The About tab shows the last few reports, with a Copy button.
 */
final class StallWatch {
    private static final long LATE_MS = 700;
    private static volatile boolean started = false;
    private static volatile long answered = SystemClock.uptimeMillis();

    static void start(Context c) {
        if (started) return;
        started = true;
        Context app = c.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        Thread mainThread = Looper.getMainLooper().getThread();
        Thread t = new Thread(() -> {
            long reported = 0;
            while (true) {
                main.post(() -> answered = SystemClock.uptimeMillis());
                try { Thread.sleep(200); } catch (InterruptedException e) { return; }
                long late = SystemClock.uptimeMillis() - answered;
                if (late > LATE_MS && answered != reported) {
                    reported = answered;
                    StringBuilder sb = new StringBuilder();
                    sb.append(new SimpleDateFormat("dd MMM HH:mm:ss", Locale.UK).format(new Date()))
                      .append(": screen stuck ").append(late).append(" ms so far");
                    for (StackTraceElement e : mainThread.getStackTrace()) sb.append("\n  at ").append(e);
                    // how long it stays stuck
                    long waited = 0;
                    while (SystemClock.uptimeMillis() - answered > 200 && waited < 30000) {
                        try { Thread.sleep(100); } catch (InterruptedException e) { return; }
                        waited += 100;
                    }
                    sb.append("\n  (stuck about ").append(late + waited).append(" ms in all)");
                    add(app, sb.toString());
                }
            }
        }, "stallwatch");
        t.setDaemon(true);
        t.start();
    }

    private static synchronized void add(Context c, String report) {
        android.util.Log.w("ISO226Player", "stall: " + report);
        SharedPreferences p = c.getSharedPreferences("stalls", Context.MODE_PRIVATE);
        String old = p.getString("reports", "");
        String all = report + (old.isEmpty() ? "" : "\n\n" + old);
        if (all.length() > 12000) all = all.substring(0, 12000);
        p.edit().putString("reports", all).apply();
    }

    static String reports(Context c) {
        String r = c.getSharedPreferences("stalls", Context.MODE_PRIVATE).getString("reports", "");
        String head = "ISO 226 Player " + version(c) + ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), "
                + Build.MANUFACTURER + " " + Build.MODEL + "\n";
        PlaybackService s = PlaybackService.get();
        if (s != null) head += "Now: " + s.format() + "\n" + s.diag() + "\n";
        return head + "\n" + (r.isEmpty() ? "No stalls recorded." : r);
    }

    static void clear(Context c) {
        c.getSharedPreferences("stalls", Context.MODE_PRIVATE).edit().clear().apply();
    }

    private static String version(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }
}
