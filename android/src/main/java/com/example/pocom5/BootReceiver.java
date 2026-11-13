package com.example.pocom5;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restore the monitor after boot or an application update, only when configured. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ParentGuard.hasPassword(context)) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            MonitorService.start(context);
        }
    }
}
