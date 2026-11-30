package com.example.autodeletecamera;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import com.google.common.util.concurrent.ListenableFuture;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public class MainActivity extends AppCompatActivity {

    private PreviewView previewView;
    private EditText etTimerMinutes;
    private Button btnCapture;
    private Button btnSetTimer;
    private TextView tvStatus;

    private ImageCapture imageCapture;

    // Tracks the most recently captured photo so user can also set/update timer after capture
    private String lastCapturedFilePath = null;
    private String lastWorkUniqueName = null;

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                Boolean cameraGranted = result.get(Manifest.permission.CAMERA);
                if (Boolean.TRUE.equals(cameraGranted)) {
                    startCamera();
                } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED) {
                    startCamera();
                } else {
                    Toast.makeText(this, "Camera permission is required to use this app.", Toast.LENGTH_LONG).show();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        previewView = findViewById(R.id.previewView);
        etTimerMinutes = findViewById(R.id.etTimerMinutes);
        btnCapture = findViewById(R.id.btnCapture);
        btnSetTimer = findViewById(R.id.btnSetTimer);
        tvStatus = findViewById(R.id.tvStatus);

        requestRequiredPermissions();

        btnCapture.setOnClickListener(v -> capturePhoto());

        // Allows setting or updating the deletion timer AFTER capturing a photo
        btnSetTimer.setOnClickListener(v -> updateTimerAfterCapture());
    }

    private void requestRequiredPermissions() {
        List<String> permissionsToRequest = new ArrayList<>();

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.CAMERA);
        }

        // Request POST_NOTIFICATIONS on Android 13+ (API 33+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }

        if (permissionsToRequest.isEmpty()) {
            startCamera();
        } else {
            // If CAMERA is already granted, start camera immediately while requesting notification permission
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED) {
                startCamera();
            }
            permissionLauncher.launch(permissionsToRequest.toArray(new String[0]));
        }
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);

        cameraProviderFuture.addListener(() -> {
            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                imageCapture = new ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build();

                CameraSelector cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA;

                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture);

            } catch (ExecutionException | InterruptedException e) {
                Toast.makeText(this, "Failed to start camera: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void capturePhoto() {
        if (imageCapture == null) {
            Toast.makeText(this, "Camera is not ready yet.", Toast.LENGTH_SHORT).show();
            return;
        }

        // Save to app-specific external storage (no WRITE_EXTERNAL_STORAGE permission needed)
        File storageDir = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (storageDir != null && !storageDir.exists()) {
            storageDir.mkdirs();
        }

        String timeStamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        File photoFile = new File(storageDir, "AUTO_DEL_" + timeStamp + ".jpg");

        ImageCapture.OutputFileOptions outputOptions =
                new ImageCapture.OutputFileOptions.Builder(photoFile).build();

        btnCapture.setEnabled(false);

        imageCapture.takePicture(
                outputOptions,
                ContextCompat.getMainExecutor(this),
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(@NonNull ImageCapture.OutputFileResults outputFileResults) {
                        btnCapture.setEnabled(true);

                        lastCapturedFilePath = photoFile.getAbsolutePath();
                        lastWorkUniqueName = "delete_" + photoFile.getName();

                        long minutes = parseTimerMinutes();
                        if (minutes > 0) {
                            // Timer was already entered before capture -> schedule immediately
                            scheduleDeletionWork(lastCapturedFilePath, lastWorkUniqueName, minutes);

                            String msg = "Photo captured! Permanent deletion scheduled in " + minutes + " min(s).";
                            tvStatus.setText(msg);
                            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                        } else {
                            // Timer was empty/0 -> user can enter minutes and tap "Set Timer" after capture
                            String msg = "Photo captured! Enter minutes and tap 'Set Timer' to schedule deletion.";
                            tvStatus.setText(msg);
                            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                        }
                    }

                    @Override
                    public void onError(@NonNull ImageCaptureException exception) {
                        btnCapture.setEnabled(true);
                        Toast.makeText(
                                MainActivity.this,
                                "Capture failed: " + exception.getMessage(),
                                Toast.LENGTH_SHORT
                        ).show();
                    }
                }
        );
    }

    private void updateTimerAfterCapture() {
        if (lastCapturedFilePath == null || lastWorkUniqueName == null) {
            Toast.makeText(this, "Take a photo first, or enter minutes before capturing.", Toast.LENGTH_SHORT).show();
            return;
        }

        File photoFile = new File(lastCapturedFilePath);
        if (!photoFile.exists()) {
            Toast.makeText(this, "Last photo has already been deleted.", Toast.LENGTH_SHORT).show();
            lastCapturedFilePath = null;
            return;
        }

        long minutes = parseTimerMinutes();
        if (minutes <= 0) {
            etTimerMinutes.setError("Enter a valid number greater than 0");
            return;
        }

        scheduleDeletionWork(lastCapturedFilePath, lastWorkUniqueName, minutes);

        String msg = "Timer set! Photo will be permanently deleted in " + minutes + " min(s).";
        tvStatus.setText(msg);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private void scheduleDeletionWork(String filePath, String uniqueWorkName, long delayMinutes) {
        Data inputData = new Data.Builder()
                .putString(DeleteWorker.KEY_FILE_PATH, filePath)
                .build();

        OneTimeWorkRequest deleteWorkRequest = new OneTimeWorkRequest.Builder(DeleteWorker.class)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setInputData(inputData)
                .build();

        // REPLACE ensures changing the timer after capture overwrites the previous schedule for this photo
        WorkManager.getInstance(getApplicationContext()).enqueueUniqueWork(
                uniqueWorkName,
                ExistingWorkPolicy.REPLACE,
                deleteWorkRequest
        );
    }

    private long parseTimerMinutes() {
        String text = etTimerMinutes.getText().toString().trim();
        if (TextUtils.isEmpty(text)) {
            return -1;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}