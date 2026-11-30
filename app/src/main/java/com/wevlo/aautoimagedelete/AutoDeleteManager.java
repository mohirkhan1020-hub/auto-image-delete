package com.example.autodeletecamera;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;

import androidx.core.content.ContextCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public class AutoDeleteManager {

    public static final String PREFS_NAME = "auto_delete_prefs";
    public static final String KEY_ENABLED = "monitor_enabled";
    public static final String KEY_TIMER_MINUTES = "timer_minutes";
    public static final String KEY_START_TIME_MS = "monitor_start_ms";

    private static final int ALARM_REQUEST_CODE = 2026;
    private static final long CHECK_INTERVAL_MS = 30_000L; // Checks silently every 30 seconds
    private static final String WORK_URI_WATCHER = "media_uri_watcher";
    private static final String WORK_PERIODIC_BACKUP = "periodic_delete_backup";

    public static boolean hasStoragePermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        } else {
            boolean read = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            boolean write = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            return read && write;
        }
    }

    public static boolean isBatteryOptimizationIgnored(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return true;
        return pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    public static boolean canScheduleExactAlarms(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            return am == null || am.canScheduleExactAlarms();
        }
        return true;
    }

    public static boolean isEnabled(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false);
    }

    public static long getTimerMinutes(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_TIMER_MINUTES, 1);
    }

    public static void startMonitoring(Context context, long minutes) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean wasRunning = prefs.getBoolean(KEY_ENABLED, false);

        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean(KEY_ENABLED, true);
        editor.putLong(KEY_TIMER_MINUTES, minutes);
        if (!wasRunning) {
            // Only target photos taken/received AFTER monitoring starts
            editor.putLong(KEY_START_TIME_MS, System.currentTimeMillis());
        }
        editor.apply();

        armAllWatchers(context);
    }

    public static void stopMonitoring(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putBoolean(KEY_ENABLED, false).apply();

        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.cancel(getAlarmPendingIntent(context));
        }

        WorkManager wm = WorkManager.getInstance(context.getApplicationContext());
        wm.cancelUniqueWork(WORK_URI_WATCHER);
        wm.cancelUniqueWork(WORK_PERIODIC_BACKUP);
    }

    public static void armAllWatchers(Context context) {
        if (!isEnabled(context)) return;
        scheduleNextAlarm(context);
        scheduleMediaUriWatcher(context);
        schedulePeriodicBackup(context);
    }

    public static void scheduleNextAlarm(Context context) {
        if (!isEnabled(context)) return;

        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        long triggerAt = System.currentTimeMillis() + CHECK_INTERVAL_MS;
        PendingIntent pi = getAlarmPendingIntent(context);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                }
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
        }
    }

    public static void scheduleMediaUriWatcher(Context context) {
        if (!isEnabled(context)) return;

        Constraints constraints = new Constraints.Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .build();

        OneTimeWorkRequest watcher = new OneTimeWorkRequest.Builder(DeleteWorker.class)
                .setConstraints(constraints)
                .build();

        WorkManager.getInstance(context.getApplicationContext()).enqueueUniqueWork(
                WORK_URI_WATCHER,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                watcher
        );
    }

    private static void schedulePeriodicBackup(Context context) {
        PeriodicWorkRequest periodicWork = new PeriodicWorkRequest.Builder(
                DeleteWorker.class, 15, TimeUnit.MINUTES
        ).build();

        WorkManager.getInstance(context.getApplicationContext()).enqueueUniquePeriodicWork(
                WORK_PERIODIC_BACKUP,
                ExistingPeriodicWorkPolicy.KEEP,
                periodicWork
        );
    }

    private static PendingIntent getAlarmPendingIntent(Context context) {
        Intent intent = new Intent(context, AutoDeleteReceiver.class);
        return PendingIntent.getBroadcast(
                context,
                ALARM_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    public static void checkAndDeleteExpiredPhotos(Context context) {
        if (!isEnabled(context) || !hasStoragePermission(context)) {
            return;
        }

        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long startTimeMs = prefs.getLong(KEY_START_TIME_MS, System.currentTimeMillis());
        long timerMinutes = prefs.getLong(KEY_TIMER_MINUTES, 1);
        long expireMs = timerMinutes * 60_000L;
        long now = System.currentTimeMillis();

        // 1. Direct physical folder scan (catches Camera + ALL WhatsApp folders including Sent)
        for (File dir : getTargetFolders()) {
            if (!dir.exists() || !dir.isDirectory()) continue;

            File[] files = dir.listFiles();
            if (files == null) continue;

            for (File file : files) {
                if (!file.isFile()) continue;

                String name = file.getName().toLowerCase(Locale.US);
                if (name.startsWith(".") || name.startsWith("pending") || !isImageFile(name)) {
                    continue;
                }
                if (file.length() <= 0) continue;

                long modified = file.lastModified();
                if (modified >= startTimeMs && (now - modified) >= expireMs) {
                    deleteFileAndMediaStore(context, file);
                }
            }
        }

        // 2. MediaStore scan (catches any Camera / WhatsApp Gallery photo stored elsewhere)
        long startTimeSec = startTimeMs / 1000L;
        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;

        String[] projection = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                ? new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA,
                MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.IS_PENDING}
                : new String[]{MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA,
                MediaStore.Images.Media.DATE_ADDED};

        try (Cursor cursor = resolver.query(
                collection,
                projection,
                MediaStore.Images.Media.DATE_ADDED + " >= ?",
                new String[]{String.valueOf(startTimeSec)},
                null
        )) {
            if (cursor == null) return;

            int idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
            int dataCol = cursor.getColumnIndex(MediaStore.Images.Media.DATA);
            int dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED);
            int pendingCol = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ? cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING) : -1;

            while (cursor.moveToNext()) {
                if (pendingCol != -1 && cursor.getInt(pendingCol) != 0) continue;

                String path = (dataCol != -1) ? cursor.getString(dataCol) : null;
                if (path == null) continue;

                String lowerPath = path.toLowerCase(Locale.US);
                boolean isCamera = lowerPath.contains("/dcim/") && !lowerPath.contains("screenshot") && !lowerPath.contains(".thumb");
                boolean isWhatsApp = lowerPath.contains("/whatsapp images") || lowerPath.contains("/whatsapp business images");

                if (!isCamera && !isWhatsApp) continue;

                long dateAddedMs = (dateCol != -1) ? cursor.getLong(dateCol) * 1000L : 0L;
                File file = new File(path);
                long fileTimeMs = file.exists() ? Math.max(file.lastModified(), dateAddedMs) : dateAddedMs;

                if (fileTimeMs >= startTimeMs && (now - fileTimeMs) >= expireMs) {
                    if (file.exists()) {
                        file.delete();
                    }
                    long id = cursor.getLong(idCol);
                    try {
                        resolver.delete(ContentUris.withAppendedId(collection, id), null, null);
                    } catch (Exception ignored) {
                    }
                    MediaScannerConnection.scanFile(context, new String[]{path}, null, null);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void deleteFileAndMediaStore(Context context, File file) {
        String path = file.getAbsolutePath();
        if (file.exists()) {
            file.delete();
        }

        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (Cursor cursor = resolver.query(
                collection,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DATA + " = ?",
                new String[]{path},
                null
        )) {
            if (cursor != null) {
                int idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                while (cursor.moveToNext()) {
                    long id = cursor.getLong(idCol);
                    resolver.delete(ContentUris.withAppendedId(collection, id), null, null);
                }
            }
        } catch (Exception ignored) {
        }

        MediaScannerConnection.scanFile(context, new String[]{path}, null, null);
    }

    private static List<File> getTargetFolders() {
        List<File> folders = new ArrayList<>();
        @SuppressWarnings("deprecation")
        File root = Environment.getExternalStorageDirectory();

        // Main Camera folder (and DCIM subfolders except Screenshots)
        File dcim = new File(root, "DCIM");
        folders.add(new File(dcim, "Camera"));
        if (dcim.exists() && dcim.isDirectory()) {
            File[] subDirs = dcim.listFiles();
            if (subDirs != null) {
                for (File sub : subDirs) {
                    String name = sub.getName().toLowerCase(Locale.US);
                    if (sub.isDirectory() && !name.equals("camera") && !name.contains("screenshot") && !name.startsWith(".")) {
                        folders.add(sub);
                    }
                }
            }
        }

        // WhatsApp (Android 11+ paths)
        folders.add(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"));
        folders.add(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent"));
        folders.add(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Private"));

        // WhatsApp (Android 10 & older paths)
        folders.add(new File(root, "WhatsApp/Media/WhatsApp Images"));
        folders.add(new File(root, "WhatsApp/Media/WhatsApp Images/Sent"));
        folders.add(new File(root, "WhatsApp/Media/WhatsApp Images/Private"));

        // WhatsApp Business
        folders.add(new File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"));
        folders.add(new File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images/Sent"));
        folders.add(new File(root, "WhatsApp Business/Media/WhatsApp Business Images"));
        folders.add(new File(root, "WhatsApp Business/Media/WhatsApp Business Images/Sent"));

        return folders;
    }

    private static boolean isImageFile(String lowerName) {
        return lowerName.endsWith(".jpg")
                || lowerName.endsWith(".jpeg")
                || lowerName.endsWith(".png")
                || lowerName.endsWith(".webp")
                || lowerName.endsWith(".heic");
    }
}
