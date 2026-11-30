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
import android.os.Environment;
import android.os.FileObserver;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class CameraMonitorService extends Service {

    private static final String CHANNEL_ID = "camera_monitor_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final String KEY_SCHEDULED_IDS = "scheduled_media_ids";
    private static final long WHATSAPP_POLL_INTERVAL_MS = 15000L; // 15 seconds fallback scan

    private HandlerThread handlerThread;
    private Handler backgroundHandler;
    private ContentObserver mediaObserver;
    private final List<FileObserver> whatsappObservers = new ArrayList<>();

    private final Runnable whatsappPollRunnable = new Runnable() {
        @Override
        public void run() {
            checkForNewWhatsAppPhotos();
            if (backgroundHandler != null) {
                backgroundHandler.postDelayed(this, WHATSAPP_POLL_INTERVAL_MS);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();

        handlerThread = new HandlerThread("CameraMonitorThread");
        handlerThread.start();
        backgroundHandler = new Handler(handlerThread.getLooper());

        // 1. Watch main Camera photos via MediaStore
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

        // 2. Watch WhatsApp & WhatsApp Business "Sent" folders directly
        setupWhatsAppObservers();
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

        backgroundHandler.removeCallbacks(whatsappPollRunnable);
        backgroundHandler.post(() -> {
            checkForNewCameraPhotos();
            checkForNewWhatsAppPhotos();
        });
        backgroundHandler.postDelayed(whatsappPollRunnable, WHATSAPP_POLL_INTERVAL_MS);

        return START_STICKY;
    }

    private List<File> getWhatsAppSentFolders() {
        List<File> folders = new ArrayList<>();
        @SuppressWarnings("deprecation")
        File root = Environment.getExternalStorageDirectory();

        // Android 11+ paths & Android 10/older paths for WhatsApp and WhatsApp Business
        folders.add(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent"));
        folders.add(new File(root, "WhatsApp/Media/WhatsApp Images/Sent"));
        folders.add(new File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images/Sent"));
        folders.add(new File(root, "WhatsApp Business/Media/WhatsApp Business Images/Sent"));
        return folders;
    }

    private void setupWhatsAppObservers() {
        int mask = FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO;
        for (File dir : getWhatsAppSentFolders()) {
            if (!dir.exists() || !dir.isDirectory()) {
                continue;
            }
            FileObserver observer;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                observer = new FileObserver(dir, mask) {
                    @Override
                    public void onEvent(int event, @Nullable String path) {
                        if (path != null && backgroundHandler != null) {
                            backgroundHandler.post(() -> checkForNewWhatsAppPhotos());
                        }
                    }
                };
            } else {
                observer = new FileObserver(dir.getAbsolutePath(), mask) {
                    @Override
                    public void onEvent(int event, @Nullable String path) {
                        if (path != null && backgroundHandler != null) {
                            backgroundHandler.post(() -> checkForNewWhatsAppPhotos());
                        }
                    }
                };
            }
            observer.startWatching();
            whatsappObservers.add(observer);
        }
    }

    private void checkForNewCameraPhotos() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_ENABLED, false)) return;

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
                if (pendingCol != -1 && cursor.getInt(pendingCol) != 0) {
                    continue;
                }

                long mediaId = cursor.getLong(idCol);
                String uniqueKey = "media_" + mediaId;
                if (scheduledIds.contains(uniqueKey)) {
                    continue;
                }

                String filePath = (dataCol != -1) ? cursor.getString(dataCol) : null;
                String relPath = (relPathCol != -1) ? cursor.getString(relPathCol) : null;

                boolean isCameraFolder = false;
                if (filePath != null && filePath.toLowerCase(Locale.US).contains("/dcim/camera")) {
                    isCameraFolder = true;
                } else if (relPath != null && relPath.toLowerCase(Locale.US).contains("dcim/camera")) {
                    isCameraFolder = true;
                }

                if (!isCameraFolder || filePath == null) continue;

                File file = new File(filePath);
                if (!file.exists()) continue;

                Uri itemUri = ContentUris.withAppendedId(collection, mediaId);
                schedulePermanentDelete(uniqueKey, filePath, itemUri.toString(), delayMinutes);

                scheduledIds.add(uniqueKey);
                updatedSet = true;
            }
        } catch (Exception ignored) {
        }

        if (updatedSet) {
            saveScheduledIds(prefs, scheduledIds);
        }
    }

    private void checkForNewWhatsAppPhotos() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_ENABLED, false)) return;

        long startTimeMs = prefs.getLong(MainActivity.KEY_START_TIME_SEC, System.currentTimeMillis() / 1000L) * 1000L;
        long delayMinutes = prefs.getLong(MainActivity.KEY_TIMER_MINUTES, 5);
        Set<String> scheduledIds = new HashSet<>(prefs.getStringSet(KEY_SCHEDULED_IDS, new HashSet<>()));

        boolean updatedSet = false;

        for (File dir : getWhatsAppSentFolders()) {
            if (!dir.exists() || !dir.isDirectory()) continue;

            File[] files = dir.listFiles();
            if (files == null) continue;

            for (File file : files) {
                if (!file.isFile()) continue;

                String name = file.getName().toLowerCase(Locale.US);
                if (name.startsWith(".") || !isImageFile(name)) continue;

                // Only delete photos taken/sent AFTER monitoring was turned on
                if (file.lastModified() < startTimeMs || file.length() <= 0) continue;

                String uniqueKey = "wa_" + file.getName() + "_" + file.lastModified();
                if (scheduledIds.contains(uniqueKey)) continue;

                schedulePermanentDelete(uniqueKey, file.getAbsolutePath(), null, delayMinutes);
                scheduledIds.add(uniqueKey);
                updatedSet = true;
            }
        }

        if (updatedSet) {
            saveScheduledIds(prefs, scheduledIds);
        }
    }

    private boolean isImageFile(String lowerName) {
        return lowerName.endsWith(".jpg")
                || lowerName.endsWith(".jpeg")
                || lowerName.endsWith(".png")
                || lowerName.endsWith(".webp")
                || lowerName.endsWith(".heic");
    }

    private void saveScheduledIds(SharedPreferences prefs, Set<String> scheduledIds) {
        if (scheduledIds.size() > 300) {
            scheduledIds.clear();
        }
        prefs.edit().putStringSet(KEY_SCHEDULED_IDS, scheduledIds).apply();
    }

    private void schedulePermanentDelete(String uniqueKey, String filePath, @Nullable String mediaUri, long delayMinutes) {
        Data.Builder dataBuilder = new Data.Builder()
                .putString(DeleteWorker.KEY_FILE_PATH, filePath);

        if (mediaUri != null) {
            dataBuilder.putString(DeleteWorker.KEY_MEDIA_URI, mediaUri);
        }

        OneTimeWorkRequest deleteWork = new OneTimeWorkRequest.Builder(DeleteWorker.class)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setInputData(dataBuilder.build())
                .build();

        WorkManager.getInstance(getApplicationContext()).enqueueUniqueWork(
                "auto_del_" + uniqueKey,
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
                .setContentText("Camera & WhatsApp photos auto-delete in " + minutes + " min(s).")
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
            channel.setDescription("Monitors camera & WhatsApp folders for auto-deletion");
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
        for (FileObserver observer : whatsappObservers) {
            observer.stopWatching();
        }
        whatsappObservers.clear();

        if (backgroundHandler != null) {
            backgroundHandler.removeCallbacksAndMessages(null);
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