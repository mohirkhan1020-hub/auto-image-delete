package com.example.autodeletecamera;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public class DeleteWorker extends Worker {

    public static final String KEY_SOURCE = "work_source";
    public static final String SOURCE_URI_WATCHER = "uri_watcher";

    public DeleteWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        if (AutoDeleteManager.isEnabled(context)) {
            AutoDeleteManager.checkAndDeleteExpiredPhotos(context);

            String source = getInputData().getString(KEY_SOURCE);
            boolean isUriWatcher = SOURCE_URI_WATCHER.equals(source);
            AutoDeleteManager.armAllWatchers(context, isUriWatcher);
        }
        return Result.success();
    }
}