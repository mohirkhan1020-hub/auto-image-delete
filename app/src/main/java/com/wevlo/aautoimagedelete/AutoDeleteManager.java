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
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.io.File;
import java.io.RandomAccessFile;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public class AutoDeleteManager {

    public static final String PREFS_NAME = "clock_vault_prefs";
    public static final String KEY_ENABLED = "monitor_enabled";
    public static final String KEY_TIMER_MINUTES = "timer_minutes";
    public static final String KEY_START_TIME_MS = "monitor_start_ms";

    // Folder & rule toggles
    public static final String KEY_FOLDER_CAMERA = "folder_camera";
    public static final String KEY_FOLDER_WA_SENT = "folder_wa_sent";
    public static final String KEY_FOLDER_WA_GALLERY = "folder_wa_gallery";
    public static final String KEY_FOLDER_SCREENSHOTS = "folder_screenshots";
    public static final String KEY_DELETE_VIDEOS = "delete_videos";
    public static final String KEY_SECURE_WIPE = "secure_wipe";
    public static final String KEY_AUTO_CLEAN_EXIF = "auto_clean_exif";

    // Security prefs
    public static final String KEY_VAULT_PIN = "vault_pin";
    public static final String KEY_DECOY_PIN = "decoy_pin";
    public static final String KEY_USE_BIOMETRIC = "use_biometric";
    public static final String KEY_INTRUDER_SELFIE = "intruder_selfie";
    public static final String KEY_PANIC_ON_5_FAILS = "panic_on_5_fails";
    public static final String KEY_FIRST_TIP_SHOWN = "first_tip_shown";

    private static final String KEY_PROTECTED_PATHS = "protected_paths";

    private static final int ALARM_REQUEST_CODE = 2026;
    private static final long CHECK_INTERVAL_MS = 60_000L;
    private static final String WORK_URI_WATCHER = "media_uri_watcher";
    private static final String WORK_PERIODIC_BACKUP = "periodic_delete_backup";
    private static final String WORK_PENDING_TIMER = "pending_photo_timer";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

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
        return pm == null || pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    public static boolean canScheduleExactAlarms(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            return am == null || am.canScheduleExactAlarms();
        }
        return true;
    }

    public static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, false);
    }

    public static long getTimerMinutes(Context context) {
        return prefs(context).getLong(KEY_TIMER_MINUTES, 1);
    }

    public static void startMonitoring(Context context, long minutes) {
        SharedPreferences sp = prefs(context);
        boolean wasRunning = sp.getBoolean(KEY_ENABLED, false);

        SharedPreferences.Editor editor = sp.edit();
        editor.putBoolean(KEY_ENABLED, true);
        editor.putLong(KEY_TIMER_MINUTES, minutes);
        if (!wasRunning) {
            long flooredSecMs = (System.currentTimeMillis() / 1000L) * 1000L - 2000L;
            editor.putLong(KEY_START_TIME_MS, flooredSecMs);
        }
        editor.apply();

        armAllWatchers(context, true);
    }

    public static void stopMonitoring(Context context) {
        prefs(context).edit().putBoolean(KEY_ENABLED, false).apply();

        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.cancel(getAlarmPendingIntent(context));
        }

        WorkManager wm = WorkManager.getInstance(context.getApplicationContext());
        wm.cancelUniqueWork(WORK_URI_WATCHER);
        wm.cancelUniqueWork(WORK_PERIODIC_BACKUP);
        wm.cancelUniqueWork(WORK_PENDING_TIMER);
    }

    public static void armAllWatchers(Context context, boolean replaceUriWatcher) {
        if (!isEnabled(context)) return;
        scheduleNextAlarm(context);
        scheduleMediaUriWatcher(context, replaceUriWatcher);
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

    public static void scheduleMediaUriWatcher(Context context, boolean replace) {
        if (!isEnabled(context)) return;

        Constraints.Builder cb = new Constraints.Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true);

        if (prefs(context).getBoolean(KEY_DELETE_VIDEOS, false)) {
            cb.addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
        }

        Data input = new Data.Builder()
                .putString(DeleteWorker.KEY_SOURCE, DeleteWorker.SOURCE_URI_WATCHER)
                .build();

        OneTimeWorkRequest watcher = new OneTimeWorkRequest.Builder(DeleteWorker.class)
                .setConstraints(cb.build())
                .setInputData(input)
                .build();

        WorkManager.getInstance(context.getApplicationContext()).enqueueUniqueWork(
                WORK_URI_WATCHER,
                replace ? ExistingWorkPolicy.APPEND_OR_REPLACE : ExistingWorkPolicy.KEEP,
                watcher
        );
    }

    private static void scheduleTargetedPendingTimer(Context context, long delayMs) {
        if (!isEnabled(context)) return;

        long safeDelay = Math.max(5_000L, delayMs + 2_000L);
        OneTimeWorkRequest timerWork = new OneTimeWorkRequest.Builder(DeleteWorker.class)
                .setInitialDelay(safeDelay, TimeUnit.MILLISECONDS)
                .build();

        WorkManager.getInstance(context.getApplicationContext()).enqueueUniqueWork(
                WORK_PENDING_TIMER,
                ExistingWorkPolicy.REPLACE,
                timerWork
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

    public static void protectFile(Context context, String filePath) {
        SharedPreferences sp = prefs(context);
        Set<String> set = new HashSet<>(sp.getStringSet(KEY_PROTECTED_PATHS, new HashSet<>()));
        if (set.size() > 500) {
            set.clear();
        }
        set.add(filePath);
        sp.edit().putStringSet(KEY_PROTECTED_PATHS, set).apply();
    }

    public static Set<String> getProtectedPaths(Context context) {
        return new HashSet<>(prefs(context).getStringSet(KEY_PROTECTED_PATHS, new HashSet<>()));
    }

    // Immediate Panic Wipe: destroys ALL pending items + new thumbnails immediately
    public static synchronized void panicWipeAllPending(Context context) {
        if (!isEnabled(context) || !hasStoragePermission(context)) {
            return;
        }
        SharedPreferences sp = prefs(context);
        long startTimeMs = sp.getLong(KEY_START_TIME_MS, System.currentTimeMillis());
        boolean includeVideos = sp.getBoolean(KEY_DELETE_VIDEOS, false);
        Set<String> protectedSet = getProtectedPaths(context);

        for (FolderTarget target : getEnabledFolderTargets(context)) {
            if (!target.dir.exists() || !target.dir.isDirectory()) continue;
            File[] files = target.dir.listFiles();
            if (files == null) continue;

            for (File file : files) {
                if (!file.isFile() || file.length() <= 0) continue;
                String name = file.getName().toLowerCase(Locale.US);
                if (name.startsWith(".") || name.startsWith("pending") || name.endsWith(".tmp")) continue;
                boolean isImg = isImageFile(name);
                boolean isVid = includeVideos && isVideoFile(name);
                if (!isImg && !isVid) continue;
                if (protectedSet.contains(file.getAbsolutePath())) continue;

                if (file.lastModified() >= startTimeMs) {
                    permanentlyDeleteFile(context, file, true);
                }
            }
        }
        cleanThumbnailCaches(context, startTimeMs, true);
    }

    public static synchronized List<PendingMediaItem> getPendingMediaItems(Context context) {
        List<PendingMediaItem> items = new ArrayList<>();
        if (!isEnabled(context) || !hasStoragePermission(context)) {
            return items;
        }

        SharedPreferences sp = prefs(context);
        long startTimeMs = sp.getLong(KEY_START_TIME_MS, System.currentTimeMillis());
        long timerMinutes = sp.getLong(KEY_TIMER_MINUTES, 1);
        long expireMs = timerMinutes * 60_000L;
        boolean includeVideos = sp.getBoolean(KEY_DELETE_VIDEOS, false);
        Set<String> protectedSet = getProtectedPaths(context);

        for (FolderTarget target : getEnabledFolderTargets(context)) {
            if (!target.dir.exists() || !target.dir.isDirectory()) continue;
            File[] files = target.dir.listFiles();
            if (files == null) continue;

            for (File file : files) {
                if (!file.isFile() || file.length() <= 0) continue;

                String name = file.getName().toLowerCase(Locale.US);
                if (name.startsWith(".") || name.startsWith("pending") || name.endsWith(".tmp")) continue;

                boolean isImg = isImageFile(name);
                boolean isVid = includeVideos && isVideoFile(name);
                if (!isImg && !isVid) continue;

                if (protectedSet.contains(file.getAbsolutePath())) continue;

                long modified = file.lastModified();
                if (modified < startTimeMs) continue;

                long deleteAtMs = modified + expireMs;
                items.add(new PendingMediaItem(
                        file.getAbsolutePath(),
                        file.getName(),
                        target.label,
                        isVid,
                        modified,
                        deleteAtMs
                ));
            }
        }

        Collections.sort(items, (a, b) -> Long.compare(a.deleteAtMs, b.deleteAtMs));
        return items;
    }

    public static synchronized void checkAndDeleteExpiredPhotos(Context context) {
        if (!isEnabled(context) || !hasStoragePermission(context)) {
            return;
        }

        SharedPreferences sp = prefs(context);
        long startTimeMs = sp.getLong(KEY_START_TIME_MS, System.currentTimeMillis());
        long timerMinutes = sp.getLong(KEY_TIMER_MINUTES, 1);
        long expireMs = timerMinutes * 60_000L;
        long now = System.currentTimeMillis();
        boolean includeVideos = sp.getBoolean(KEY_DELETE_VIDEOS, false);
        boolean secureWipe = sp.getBoolean(KEY_SECURE_WIPE, true);
        Set<String> protectedSet = getProtectedPaths(context);

        long minRemainingMs = Long.MAX_VALUE;
        boolean deletedAny = false;

        for (FolderTarget target : getEnabledFolderTargets(context)) {
            if (!target.dir.exists() || !target.dir.isDirectory()) continue;

            File[] files = target.dir.listFiles();
            if (files == null) continue;

            for (File file : files) {
                if (!file.isFile() || file.length() <= 0) continue;

                String name = file.getName().toLowerCase(Locale.US);
                if (name.startsWith(".") || name.startsWith("pending") || name.endsWith(".tmp")) continue;

                boolean isImg = isImageFile(name);
                boolean isVid = includeVideos && isVideoFile(name);
                if (!isImg && !isVid) continue;

                if (protectedSet.contains(file.getAbsolutePath())) continue;

                long modified = file.lastModified();
                if (modified >= startTimeMs) {
                    long age = now - modified;
                    if (age >= expireMs) {
                        permanentlyDeleteFile(context, file, secureWipe);
                        deletedAny = true;
                    } else {
                        long remaining = expireMs - age;
                        if (remaining < minRemainingMs) {
                            minRemainingMs = remaining;
                        }
                    }
                }
            }
        }

        long msMin = scanMediaStoreForExpired(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                false, startTimeMs, expireMs, now, secureWipe, protectedSet);
        if (msMin < minRemainingMs) minRemainingMs = msMin;

        if (includeVideos) {
            long vidMin = scanMediaStoreForExpired(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    true, startTimeMs, expireMs, now, secureWipe, protectedSet);
            if (vidMin < minRemainingMs) minRemainingMs = vidMin;
        }

        // Clean hidden thumbnail caches whenever photos are wiped
        if (deletedAny && secureWipe) {
            cleanThumbnailCaches(context, startTimeMs, true);
        }

        if (minRemainingMs < Long.MAX_VALUE) {
            scheduleTargetedPendingTimer(context, minRemainingMs);
        }
    }

    // Scrubs DCIM/.thumbnails and Pictures/.thumbnails so hackers cannot extract cached miniatures
    private static void cleanThumbnailCaches(Context context, long startTimeMs, boolean secureWipe) {
        @SuppressWarnings("deprecation")
        File root = Environment.getExternalStorageDirectory();
        File[] thumbDirs = new File[]{
                new File(root, "DCIM/.thumbnails"),
                new File(root, "Pictures/.thumbnails")
        };

        for (File dir : thumbDirs) {
            if (!dir.exists() || !dir.isDirectory()) continue;
            File[] files = dir.listFiles();
            if (files == null) continue;

            for (File f : files) {
                if (!f.isFile()) continue;
                String name = f.getName().toLowerCase(Locale.US);
                // Skip huge sparse .thumbdata index files; wipe small thumbnail image files <= 5MB
                if (name.startsWith(".thumbdata")) continue;
                if (f.length() > 0 && f.length() <= 5L * 1024L * 1024L && f.lastModified() >= startTimeMs) {
                    if (secureWipe) {
                        secureWipeOnly(f);
                    } else {
                        f.delete();
                    }
                }
            }
        }
    }

    private static long scanMediaStoreForExpired(
            Context context,
            Uri collection,
            boolean isVideo,
            long startTimeMs,
            long expireMs,
            long now,
            boolean secureWipe,
            Set<String> protectedSet
    ) {
        long minRemainingMs = Long.MAX_VALUE;
        SharedPreferences sp = prefs(context);
        boolean camEnabled = sp.getBoolean(KEY_FOLDER_CAMERA, true);
        boolean waGalEnabled = sp.getBoolean(KEY_FOLDER_WA_GALLERY, true);
        boolean ssEnabled = sp.getBoolean(KEY_FOLDER_SCREENSHOTS, false);

        long startTimeSec = startTimeMs / 1000L;
        ContentResolver resolver = context.getContentResolver();

        String[] projection = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                ? new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.IS_PENDING}
                : new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DATE_ADDED};

        try (Cursor cursor = resolver.query(
                collection,
                projection,
                MediaStore.MediaColumns.DATE_ADDED + " >= ?",
                new String[]{String.valueOf(startTimeSec)},
                null
        )) {
            if (cursor == null) return minRemainingMs;

            int idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA);
            int dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED);
            int pendingCol = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ? cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING) : -1;

            while (cursor.moveToNext()) {
                if (pendingCol != -1 && cursor.getInt(pendingCol) != 0) continue;

                String path = (dataCol != -1) ? cursor.getString(dataCol) : null;
                if (path == null || protectedSet.contains(path)) continue;

                String lower = path.toLowerCase(Locale.US);
                boolean isScreenshot = lower.contains("screenshot");
                boolean isCamera = lower.contains("/dcim/") && !isScreenshot && !lower.contains(".thumb");
                boolean isWa = lower.contains("/whatsapp images") || lower.contains("/whatsapp business images")
                        || (isVideo && (lower.contains("/whatsapp video") || lower.contains("/whatsapp business video")));

                boolean allowed = (isCamera && camEnabled)
                        || (isWa && waGalEnabled)
                        || (isScreenshot && ssEnabled);
                if (!allowed) continue;

                long dateAddedMs = (dateCol != -1) ? cursor.getLong(dateCol) * 1000L : 0L;
                File file = new File(path);
                long fileTimeMs = file.exists() ? Math.max(file.lastModified(), dateAddedMs) : dateAddedMs;

                if (fileTimeMs >= startTimeMs) {
                    long age = now - fileTimeMs;
                    if (age >= expireMs) {
                        if (file.exists()) {
                            if (secureWipe) {
                                secureWipeOnly(file);
                            } else {
                                file.delete();
                            }
                        }
                        long id = cursor.getLong(idCol);
                        try {
                            resolver.delete(ContentUris.withAppendedId(collection, id), null, null);
                        } catch (Exception ignored) {
                        }
                        MediaScannerConnection.scanFile(context, new String[]{path}, null, null);
                    } else {
                        long remaining = expireMs - age;
                        if (remaining < minRemainingMs) {
                            minRemainingMs = remaining;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return minRemainingMs;
    }

    public static void permanentlyDeleteFile(Context context, File file, boolean secureWipe) {
        String originalPath = file.getAbsolutePath();
        if (file.exists()) {
            if (secureWipe) {
                secureWipeOnly(file);
            } else {
                file.delete();
            }
        }

        deleteMediaStoreEntry(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, originalPath);
        deleteMediaStoreEntry(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, originalPath);

        MediaScannerConnection.scanFile(context, new String[]{originalPath}, null, null);
    }

    private static void deleteMediaStoreEntry(Context context, Uri collection, String path) {
        ContentResolver resolver = context.getContentResolver();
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
    }

    // 3-Pass DoD-Style Secure Wipe: Pass 1 (0x00) -> Pass 2 (0xFF) -> Pass 3 (Random) + Scrub Filename
    private static void secureWipeOnly(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "rws")) {
            long length = raf.length();
            if (length > 0) {
                long wipeLimit = Math.min(length, 50L * 1024L * 1024L);
                byte[] buf = new byte[65536];

                // Pass 1: 0x00
                Arrays.fill(buf, (byte) 0x00);
                overwriteRegion(raf, 0, wipeLimit, buf, false);
                raf.getFD().sync();

                // Pass 2: 0xFF
                Arrays.fill(buf, (byte) 0xFF);
                overwriteRegion(raf, 0, wipeLimit, buf, false);
                raf.getFD().sync();

                // Pass 3: Cryptographic Random
                overwriteRegion(raf, 0, wipeLimit, buf, true);

                // For files >50MB, also wipe the last 5MB tail
                if (length > wipeLimit) {
                    long tailSize = Math.min(5L * 1024L * 1024L, length - wipeLimit);
                    overwriteRegion(raf, length - tailSize, tailSize, buf, true);
                }
                raf.getFD().sync();
            }
            raf.setLength(0);
        } catch (Exception ignored) {
        }

        // Scrub directory filename entry twice before unlinking
        File current = file;
        File parent = file.getParentFile();
        if (parent != null) {
            for (int i = 0; i < 2; i++) {
                File renamed = new File(parent, "." + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
                if (current.renameTo(renamed)) {
                    current = renamed;
                }
            }
        }
        current.delete();
    }

    private static void overwriteRegion(RandomAccessFile raf, long offset, long totalBytes, byte[] buf, boolean random) throws Exception {
        raf.seek(offset);
        long written = 0;
        while (written < totalBytes) {
            if (random) {
                SECURE_RANDOM.nextBytes(buf);
            }
            int chunk = (int) Math.min(buf.length, totalBytes - written);
            raf.write(buf, 0, chunk);
            written += chunk;
        }
    }

    private static class FolderTarget {
        final File dir;
        final String label;

        FolderTarget(File dir, String label) {
            this.dir = dir;
            this.label = label;
        }
    }

    private static List<FolderTarget> getEnabledFolderTargets(Context context) {
        SharedPreferences sp = prefs(context);
        boolean cam = sp.getBoolean(KEY_FOLDER_CAMERA, true);
        boolean waSent = sp.getBoolean(KEY_FOLDER_WA_SENT, true);
        boolean waGal = sp.getBoolean(KEY_FOLDER_WA_GALLERY, true);
        boolean ss = sp.getBoolean(KEY_FOLDER_SCREENSHOTS, false);
        boolean vids = sp.getBoolean(KEY_DELETE_VIDEOS, false);

        List<FolderTarget> list = new ArrayList<>();
        @SuppressWarnings("deprecation")
        File root = Environment.getExternalStorageDirectory();

        if (cam) {
            File dcim = new File(root, "DCIM");
            list.add(new FolderTarget(new File(dcim, "Camera"), "Camera"));
            if (dcim.exists() && dcim.isDirectory()) {
                File[] subs = dcim.listFiles();
                if (subs != null) {
                    for (File sub : subs) {
                        String n = sub.getName().toLowerCase(Locale.US);
                        if (sub.isDirectory() && !n.equals("camera") && !n.contains("screenshot") && !n.startsWith(".")) {
                            list.add(new FolderTarget(sub, "Camera"));
                        }
                    }
                }
            }
        }

        if (waSent) {
            list.add(new FolderTarget(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent"), "WA Sent"));
            list.add(new FolderTarget(new File(root, "WhatsApp/Media/WhatsApp Images/Sent"), "WA Sent"));
            list.add(new FolderTarget(new File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images/Sent"), "WA Biz Sent"));
            list.add(new FolderTarget(new File(root, "WhatsApp Business/Media/WhatsApp Business Images/Sent"), "WA Biz Sent"));
            if (vids) {
                list.add(new FolderTarget(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/Sent"), "WA Sent"));
                list.add(new FolderTarget(new File(root, "WhatsApp/Media/WhatsApp Video/Sent"), "WA Sent"));
            }
        }

        if (waGal) {
            list.add(new FolderTarget(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"), "WA Gallery"));
            list.add(new FolderTarget(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Private"), "WA Private"));
            list.add(new FolderTarget(new File(root, "WhatsApp/Media/WhatsApp Images"), "WA Gallery"));
            list.add(new FolderTarget(new File(root, "WhatsApp/Media/WhatsApp Images/Private"), "WA Private"));
            list.add(new FolderTarget(new File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"), "WA Biz"));
            list.add(new FolderTarget(new File(root, "WhatsApp Business/Media/WhatsApp Business Images"), "WA Biz"));
            if (vids) {
                list.add(new FolderTarget(new File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video"), "WA Gallery"));
                list.add(new FolderTarget(new File(root, "WhatsApp/Media/WhatsApp Video"), "WA Gallery"));
            }
        }

        if (ss) {
            list.add(new FolderTarget(new File(root, "DCIM/Screenshots"), "Screenshots"));
            list.add(new FolderTarget(new File(root, "Pictures/Screenshots"), "Screenshots"));
        }

        return list;
    }

    private static boolean isImageFile(String lower) {
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".webp") || lower.endsWith(".heic");
    }

    private static boolean isVideoFile(String lower) {
        return lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".3gp")
                || lower.endsWith(".mov") || lower.endsWith(".webm");
    }
}