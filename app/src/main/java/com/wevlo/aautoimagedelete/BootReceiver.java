package com.example.autodeletecamera;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            Context appContext = context.getApplicationContext();
            if (AutoDeleteManager.isEnabled(appContext)) {
                AutoDeleteManager.armAllWatchers(appContext, true);
            }
        }
    }
}