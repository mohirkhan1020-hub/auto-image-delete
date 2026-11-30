package com.example.autodeletecamera;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public class DeleteWorker extends Worker {

    public DeleteWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        if (AutoDeleteManager.isEnabled(context)) {
            AutoDeleteManager.checkAndDeleteExpiredPhotos(context);
            AutoDeleteManager.armAllWatchers(context);
        }
        return Result.success();
    }
}