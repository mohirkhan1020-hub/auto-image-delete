package com.example.autodeletecamera;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    public static final String PREFS_NAME = "auto_delete_prefs";
    public static final String KEY_ENABLED = "monitor_enabled";
    public static final String KEY_TIMER_MINUTES = "timer_minutes";
    public static final String KEY_START_TIME_SEC = "monitor_start_sec";

    private TextView tvPermissionStatus;
    private TextView tvMonitorStatus;
    private EditText etTimerMinutes;
    private Button btnGrantPermission;
    private Button btnStartMonitor;
    private Button btnStopMonitor;

    private final ActivityResultLauncher<String[]> runtimePermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> updateUI());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvPermissionStatus = findViewById(R.id.tvPermissionStatus);
        tvMonitorStatus = findViewById(R.id.tvMonitorStatus);
        etTimerMinutes = findViewById(R.id.etTimerMinutes);
        btnGrantPermission = findViewById(R.id.btnGrantPermission);
        btnStartMonitor = findViewById(R.id.btnStartMonitor);
        btnStopMonitor = findViewById(R.id.btnStopMonitor);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        long savedMinutes = prefs.getLong(KEY_TIMER_MINUTES, 5);
        etTimerMinutes.setText(String.valueOf(savedMinutes));

        btnGrantPermission.setOnClickListener(v -> requestAllPermissions());
        btnStartMonitor.setOnClickListener(v -> startMonitor());
        btnStopMonitor.setOnClickListener(v -> stopMonitor());
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateUI();
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Required on Android 11+ to silently delete photos taken by the main Camera app
            return Environment.isExternalStorageManager();
        } else {
            boolean readGranted = ContextCompat.checkSelfPermission(
                    this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            boolean writeGranted = ContextCompat.checkSelfPermission(
                    this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            return readGranted && writeGranted;
        }
    }

    private void requestAllPermissions() {
        List<String> perms = new ArrayList<>();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES)
                    != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.READ_MEDIA_IMAGES);
            }
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }

        if (!perms.isEmpty()) {
            runtimePermissionLauncher.launch(perms.toArray(new String[0]));
        }

        // On Android 11+, open Settings to grant "All files access"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                startActivity(intent);
            }
        }
    }

    private void startMonitor() {
        if (!hasStoragePermission()) {
            Toast.makeText(this, "Please grant Storage / All Files permission first!", Toast.LENGTH_LONG).show();
            requestAllPermissions();
            return;
        }

        // Also request notification permission on Android 13+ if not yet granted
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            runtimePermissionLauncher.launch(new String[]{Manifest.permission.POST_NOTIFICATIONS});
        }

        String text = etTimerMinutes.getText().toString().trim();
        if (TextUtils.isEmpty(text)) {
            etTimerMinutes.setError("Enter minutes");
            return;
        }

        long minutes;
        try {
            minutes = Long.parseLong(text);
        } catch (NumberFormatException e) {
            etTimerMinutes.setError("Invalid number");
            return;
        }

        if (minutes <= 0) {
            etTimerMinutes.setError("Must be greater than 0");
            return;
        }

        // Save config & current timestamp so ONLY new photos taken from now on are deleted
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        boolean wasAlreadyRunning = prefs.getBoolean(KEY_ENABLED, false);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean(KEY_ENABLED, true);
        editor.putLong(KEY_TIMER_MINUTES, minutes);
        if (!wasAlreadyRunning) {
            editor.putLong(KEY_START_TIME_SEC, System.currentTimeMillis() / 1000L);
        }
        editor.apply();

        Intent serviceIntent = new Intent(this, CameraMonitorService.class);
        ContextCompat.startForegroundService(this, serviceIntent);

        updateUI();
        Toast.makeText(
                this,
                "Auto-Delete ON! Main camera photos will delete after " + minutes + " min(s).",
                Toast.LENGTH_LONG
        ).show();
    }

    private void stopMonitor() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putBoolean(KEY_ENABLED, false).apply();

        Intent serviceIntent = new Intent(this, CameraMonitorService.class);
        stopService(serviceIntent);

        updateUI();
        Toast.makeText(this, "Auto-Delete Monitor stopped.", Toast.LENGTH_SHORT).show();
    }

    private void updateUI() {
        if (hasStoragePermission()) {
            tvPermissionStatus.setText("Storage Permission: GRANTED (Ready)");
            tvPermissionStatus.setTextColor(0xFF2E7D32);
            btnGrantPermission.setEnabled(false);
        } else {
            tvPermissionStatus.setText("Storage Permission: NOT GRANTED (Tap below to allow)");
            tvPermissionStatus.setTextColor(0xFFD32F2F);
            btnGrantPermission.setEnabled(true);
        }

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        boolean enabled = prefs.getBoolean(KEY_ENABLED, false);
        long minutes = prefs.getLong(KEY_TIMER_MINUTES, 5);

        if (enabled) {
            tvMonitorStatus.setText("Status: ACTIVE (" + minutes + " min auto-delete)\nYou can close this app and use your normal Camera.");
            tvMonitorStatus.setTextColor(0xFF2E7D32);
        } else {
            tvMonitorStatus.setText("Status: STOPPED");
            tvMonitorStatus.setTextColor(0xFF555555);
        }
    }
}