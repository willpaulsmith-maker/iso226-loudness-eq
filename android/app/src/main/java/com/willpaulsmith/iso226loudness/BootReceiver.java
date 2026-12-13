package com.willpaulsmith.iso226loudness;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Starts the filter after a restart, if it was on and "Start when the phone starts" is ticked. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        SharedPreferences s = Prefs.get(c);
        if (s.getBoolean(Prefs.ENABLED, false) && s.getBoolean(Prefs.BOOT, false)) LoudnessService.start(c);
    }
}
