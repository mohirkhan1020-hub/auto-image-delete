package com.example.autodeletecamera;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.provider.MediaStore;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.io.File;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class CameraMonitorService extends Service {

    private static final String CHANNEL_ID = "camera_monitor_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final String KEY_SCHEDULED_IDS = "scheduled_media_ids";

    private HandlerThread handlerThread;
    private Handler backgroundHandler;
    private ContentObserver mediaObserver;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();

        handlerThread = new HandlerThread("CameraMonitorThread");
        handlerThread.start();
        backgroundHandler = new Handler(handlerThread.getLooper());

        // Watches Android's MediaStore for new photos taken by the main Camera app
        mediaObserver = new ContentObserver(backgroundHandler) {
            @Override
            public void onChange(boolean selfChange) {
                super.onChange(selfChange);
                checkForNewCameraPhotos();
            }

            @Override
            public void onChange(boolean selfChange, @Nullable Uri uri) {
                super.onChange(selfChange, uri);
                checkForNewCameraPhotos();
            }
        };

        getContentResolver().registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaObserver
        );
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        long minutes = prefs.getLong(MainActivity.KEY_TIMER_MINUTES, 5);

        Notification notification = buildOngoingNotification(minutes);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            );
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        // Run an initial check in case a photo was just taken
        backgroundHandler.post(this::checkForNewCameraPhotos);

        return START_STICKY;
    }

    private void checkForNewCameraPhotos() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        boolean enabled = prefs.getBoolean(MainActivity.KEY_ENABLED, false);
        if (!enabled) {
            return;
        }

        long startTimeSec = prefs.getLong(MainActivity.KEY_START_TIME_SEC, System.currentTimeMillis() / 1000L);
        long delayMinutes = prefs.getLong(MainActivity.KEY_TIMER_MINUTES, 5);
        Set<String> scheduledIds = new HashSet<>(prefs.getStringSet(KEY_SCHEDULED_IDS, new HashSet<>()));

        ContentResolver resolver = getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;

        String[] projection;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection = new String[]{
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DATA,
                    MediaStore.Images.Media.DATE_ADDED,
                    MediaStore.Images.Media.IS_PENDING,
                    MediaStore.Images.Media.RELATIVE_PATH
            };
        } else {
            projection = new String[]{
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DATA,
                    MediaStore.Images.Media.DATE_ADDED
            };
        }

        String selection = MediaStore.Images.Media.DATE_ADDED + " >= ?";
        String[] selectionArgs = new String[]{String.valueOf(startTimeSec)};
        String sortOrder = MediaStore.Images.Media.DATE_ADDED + " DESC";

        boolean updatedSet = false;

        try (Cursor cursor = resolver.query(collection, projection, selection, selectionArgs, sortOrder)) {
            if (cursor == null) return;

            int idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
            int dataCol = cursor.getColumnIndex(MediaStore.Images.Media.DATA);
            int pendingCol = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ? cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING) : -1;
            int relPathCol = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ? cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH) : -1;

            while (cursor.moveToNext()) {
                // Skip files still being written by the Camera app
                if (pendingCol != -1 && cursor.getInt(pendingCol) != 0) {
                    continue;
                }

                long mediaId = cursor.getLong(idCol);
                String mediaIdStr = String.valueOf(mediaId);
                if (scheduledIds.contains(mediaIdStr)) {
                    continue;
                }

                String filePath = (dataCol != -1) ? cursor.getString(dataCol) : null;
                String relPath = (relPathCol != -1) ? cursor.getString(relPathCol) : null;

                // Only target main Camera photos (DCIM/Camera) so Screenshots/WhatsApp are safe
                boolean isCameraFolder = false;
                if (filePath != null && filePath.toLowerCase(Locale.US).contains("/dcim/camera")) {
                    isCameraFolder = true;
                } else if (relPath != null && relPath.toLowerCase(Locale.US).contains("dcim/camera")) {
                    isCameraFolder = true;
                }

                if (!isCameraFolder || filePath == null) {
                    continue;
                }

                File file = new File(filePath);
                if (!file.exists()) {
                    continue;
                }

                Uri itemUri = ContentUris.withAppendedId(collection, mediaId);
                schedulePermanentDelete(mediaIdStr, filePath, itemUri.toString(), delayMinutes);

                scheduledIds.add(mediaIdStr);
                updatedSet = true;
            }
        } catch (Exception ignored) {
        }

        if (updatedSet) {
            // Keep stored set compact
            if (scheduledIds.size() > 200) {
                scheduledIds.clear();
            }
            prefs.edit().putStringSet(KEY_SCHEDULED_IDS, scheduledIds).apply();
        }
    }

    private void schedulePermanentDelete(String mediaId, String filePath, String mediaUri, long delayMinutes) {
        Data inputData = new Data.Builder()
                .putString(DeleteWorker.KEY_FILE_PATH, filePath)
                .putString(DeleteWorker.KEY_MEDIA_URI, mediaUri)
                .build();

        OneTimeWorkRequest deleteWork = new OneTimeWorkRequest.Builder(DeleteWorker.class)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setInputData(inputData)
                .build();

        WorkManager.getInstance(getApplicationContext()).enqueueUniqueWork(
                "auto_del_" + mediaId,
                ExistingWorkPolicy.KEEP,
                deleteWork
        );
    }

    private Notification buildOngoingNotification(long minutes) {
        Intent openAppIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this,
                0,
                openAppIntent,
                PendingIntent.FLAG_IMMUTABLE
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Auto-Delete Camera Active")
                .setContentText("New camera photos will auto-delete in " + minutes + " min(s).")
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Camera Monitor Service",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Monitors main camera folder for auto-deletion");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (mediaObserver != null) {
            getContentResolver().unregisterContentObserver(mediaObserver);
        }
        if (handlerThread != null) {
            handlerThread.quitSafely();
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
