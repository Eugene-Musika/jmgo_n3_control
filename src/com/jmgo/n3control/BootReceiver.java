package com.jmgo.n3control;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts ControlService automatically on projector boot, STR wake, or APK update.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        ControlService.ensureStarted(context);
    }
}
