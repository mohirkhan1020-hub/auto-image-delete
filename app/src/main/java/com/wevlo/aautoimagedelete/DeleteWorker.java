package com.example.autodeletecamera;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.File;

public class DeleteWorker extends Worker {

    public static final String KEY_FILE_PATH = "file_path";
    private static final String CHANNEL_ID = "auto_delete_channel";

    public DeleteWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        String filePath = getInputData().getString(KEY_FILE_PATH);
        if (filePath == null || filePath.trim().isEmpty()) {
            return Result.failure();
        }

        File targetFile = new File(filePath);
        boolean deleted = true;

        // 1. Permanently unlink the file from the file system (bypasses Trash/Recycle Bin)
        if (targetFile.exists()) {
            deleted = targetFile.delete();
        }

        if (!deleted && targetFile.exists()) {
            // Retry later if file was temporarily locked
            return Result.retry();
        }

        // 2. Remove any MediaStore entry (Android 10+ / Q and above, plus fallback scan)
        removeMediaStoreEntry(getApplicationContext(), filePath);

        // 3. Notify user that the photo was permanently deleted
        showDeletionNotification(targetFile.getName());

        return Result.success();
    }

    private void removeMediaStoreEntry(Context context, String filePath) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String selection = MediaStore.MediaColumns.DATA + " = ?";
            String[] selectionArgs = new String[]{filePath};

            try (Cursor cursor = resolver.query(
                    collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    selection,
                    selectionArgs,
                    null
            )) {
                if (cursor != null) {
                    int idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                    while (cursor.moveToNext()) {
                        long id = cursor.getLong(idColumn);
                        Uri itemUri = ContentUris.withAppendedId(collection, id);
                        resolver.delete(itemUri, null, null);
                    }
                }
            } catch (Exception ignored) {
                // App-private files in getExternalFilesDir() usually do not have MediaStore entries;
                // ignore safely if none exist or cannot be queried.
            }
        }

        // Trigger MediaScanner on the deleted path so any cached entry is purged immediately
        MediaScannerConnection.scanFile(context, new String[]{filePath}, null, null);
    }

    private void showDeletionNotification(String fileName) {
        Context context = getApplicationContext();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Auto Delete Notifications",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription("Notifies when a temporary photo is permanently deleted");
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }

        // Check POST_NOTIFICATIONS permission on Android 13+ (API 33+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_delete)
                .setContentTitle("Photo Permanently Deleted")
                .setContentText(fileName + " has been erased from storage.")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true);

        NotificationManagerCompat.from(context)
                .notify((int) (System.currentTimeMillis() & 0x7FFFFFFF), builder.build());
    }
}
