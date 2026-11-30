package com.example.autodeletecamera;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AutoDeleteReceiver extends BroadcastReceiver {

    private static final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        final Context appContext = context.getApplicationContext();
        final PendingResult pendingResult = goAsync();

        executor.execute(() -> {
            try {
                if (AutoDeleteManager.isEnabled(appContext)) {
                    AutoDeleteManager.checkAndDeleteExpiredPhotos(appContext);
                }
            } finally {
                // Bug fix: ALWAYS chain next alarm in finally so exceptions never break the loop
                if (AutoDeleteManager.isEnabled(appContext)) {
                    AutoDeleteManager.scheduleNextAlarm(appContext);
                }
                pendingResult.finish();
            }
        });
    }
}