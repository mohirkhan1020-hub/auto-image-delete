package com.example.autodeletecamera;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.File;

public class DeleteWorker extends Worker {

    public static final String KEY_FILE_PATH = "file_path";
    public static final String KEY_MEDIA_URI = "media_uri";
    private static final String CHANNEL_ID = "auto_delete_channel";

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
        boolean deleted = false;

        // 1. Permanently delete physical file from DCIM/Camera (bypasses Trash/Recycle Bin)
        if (targetFile.exists()) {
            deleted = targetFile.delete();
        } else {
            deleted = true;
        }

        // 2. Remove MediaStore entry so Gallery updates immediately without Trash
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

        // 3. Force MediaScanner refresh so no stale thumbnail remains in Gallery
        MediaScannerConnection.scanFile(context, new String[]{filePath}, null, null);

        // 4. Notify user
        showDeletionNotification(targetFile.getName());

        return Result.success();
    }

    private void showDeletionNotification(String fileName) {
        Context context = getApplicationContext();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Auto Delete Notifications",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription("Notifies when a camera photo is permanently deleted");
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_delete)
                .setContentTitle("Gallery Photo Permanently Deleted")
                .setContentText(fileName + " has been removed from DCIM/Camera.")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true);

        NotificationManagerCompat.from(context)
                .notify((int) (System.currentTimeMillis() & 0x7FFFFFFF), builder.build());
    }
}