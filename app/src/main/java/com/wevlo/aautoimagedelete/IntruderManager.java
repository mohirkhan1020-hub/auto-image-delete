package com.example.autodeletecamera;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleOwner;

import com.google.common.util.concurrent.ListenableFuture;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class IntruderManager {

    private static File getIntruderDir(Context context) {
        // Saved inside private internal app storage (hidden from Gallery)
        File dir = new File(context.getFilesDir(), "intruders");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static void captureSilentSelfie(LifecycleOwner lifecycleOwner, Context context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(context);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                if (!provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                    return;
                }

                ImageCapture imageCapture = new ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build();

                provider.unbindAll();
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, imageCapture);

                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                File outFile = new File(getIntruderDir(context), "INTRUDER_" + ts + ".jpg");
                ImageCapture.OutputFileOptions options =
                        new ImageCapture.OutputFileOptions.Builder(outFile).build();

                // Brief 350ms delay allows front sensor auto-exposure to adjust cleanly
                new Handler(Looper.getMainLooper()).postDelayed(() ->
                        imageCapture.takePicture(options, ContextCompat.getMainExecutor(context),
                                new ImageCapture.OnImageSavedCallback() {
                                    @Override
                                    public void onImageSaved(@NonNull ImageCapture.OutputFileResults results) {
                                        provider.unbindAll();
                                    }

                                    @Override
                                    public void onError(@NonNull ImageCaptureException exception) {
                                        provider.unbindAll();
                                    }
                                }), 350);

            } catch (Exception ignored) {
            }
        }, ContextCompat.getMainExecutor(context));
    }

    public static List<File> getIntruderPhotos(Context context) {
        File dir = getIntruderDir(context);
        File[] files = dir.listFiles();
        List<File> list = new ArrayList<>();
        if (files != null) {
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : files) {
                if (f.isFile() && f.length() > 0) {
                    list.add(f);
                }
            }
        }
        return list;
    }

    public static void clearAll(Context context) {
        File[] files = getIntruderDir(context).listFiles();
        if (files != null) {
            for (File f : files) {
                f.delete();
            }
        }
    }
}