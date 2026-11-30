package com.example.autodeletecamera;

import android.content.ContentResolver;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.File;

public class DeleteWorker extends Worker {

    public static final String KEY_FILE_PATH = "file_path";
    public static final String KEY_MEDIA_URI = "media_uri";

    public DeleteWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        String filePath = getInputData().getString(KEY_FILE_PATH);
        String mediaUriStr = getInputData().getString(KEY_MEDIA_URI);

        if (filePath == null || filePath.trim().isEmpty()) {
            return Result.failure();
        }

        Context context = getApplicationContext();
        File targetFile = new File(filePath);
        boolean deleted;

        // 1. Permanently delete physical file (bypasses Trash/Recycle Bin)
        if (targetFile.exists()) {
            deleted = targetFile.delete();
        } else {
            deleted = true;
        }

        // 2. Remove MediaStore entry if applicable (main Camera photos)
        if (mediaUriStr != null && !mediaUriStr.isEmpty()) {
            try {
                ContentResolver resolver = context.getContentResolver();
                int rows = resolver.delete(Uri.parse(mediaUriStr), null, null);
                if (rows > 0) {
                    deleted = true;
                }
            } catch (Exception ignored) {
            }
        }

        if (!deleted && targetFile.exists()) {
            return Result.retry();
        }

        // 3. Refresh MediaScanner silently (no notification shown)
        MediaScannerConnection.scanFile(context, new String[]{filePath}, null, null);

        return Result.success();
    }
}