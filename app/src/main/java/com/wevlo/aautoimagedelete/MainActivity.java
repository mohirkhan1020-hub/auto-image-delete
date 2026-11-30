package com.example.autodeletecamera;

import android.Manifest;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private TextView tvPermissionStatus;
    private TextView tvMonitorStatus;
    private EditText etTimerMinutes;
    private Button btnGrantPermissions;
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
        btnGrantPermissions = findViewById(R.id.btnGrantPermissions);
        btnStartMonitor = findViewById(R.id.btnStartMonitor);
        btnStopMonitor = findViewById(R.id.btnStopMonitor);

        long savedMinutes = AutoDeleteManager.getTimerMinutes(this);
        etTimerMinutes.setText(String.valueOf(savedMinutes));

        btnGrantPermissions.setOnClickListener(v -> requestNextMissingPermission());
        btnStartMonitor.setOnClickListener(v -> startMonitor());
        btnStopMonitor.setOnClickListener(v -> stopMonitor());
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateUI();
        // If monitoring is active, keep alarms armed
        if (AutoDeleteManager.isEnabled(this)) {
            AutoDeleteManager.armAllWatchers(this);
        }
    }

    private boolean allPermissionsGranted() {
        return AutoDeleteManager.hasStoragePermission(this)
                && AutoDeleteManager.isBatteryOptimizationIgnored(this)
                && AutoDeleteManager.canScheduleExactAlarms(this);
    }

    private void requestNextMissingPermission() {
        // 1. Storage permission
        if (!AutoDeleteManager.hasStoragePermission(this)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    intent.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            } else {
                List<String> perms = new ArrayList<>();
                perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
                runtimePermissionLauncher.launch(perms.toArray(new String[0]));
            }
            return;
        }

        // 2. Ignore battery optimizations (so it runs silently even when app is closed)
        if (!AutoDeleteManager.isBatteryOptimizationIgnored(this)) {
            try {
                Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
            return;
        }

        // 3. Exact alarm permission (Android 12+) so 1-minute deletion is accurate
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !AutoDeleteManager.canScheduleExactAlarms(this)) {
            try {
                Intent intent = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception ignored) {
            }
        }
    }

    private void startMonitor() {
        if (!AutoDeleteManager.hasStoragePermission(this)) {
            Toast.makeText(this, "Please grant Storage permission first!", Toast.LENGTH_LONG).show();
            requestNextMissingPermission();
            return;
        }

        if (!AutoDeleteManager.isBatteryOptimizationIgnored(this)
                || !AutoDeleteManager.canScheduleExactAlarms(this)) {
            Toast.makeText(this, "Please grant Background & Exact Timer permissions for reliable deletion.", Toast.LENGTH_LONG).show();
            requestNextMissingPermission();
            return;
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

        AutoDeleteManager.startMonitoring(this, minutes);
        updateUI();

        Toast.makeText(
                this,
                "Active silently! New Camera & WhatsApp photos will auto-delete in " + minutes + " min(s).",
                Toast.LENGTH_LONG
        ).show();
    }

    private void stopMonitor() {
        AutoDeleteManager.stopMonitoring(this);
        updateUI();
        Toast.makeText(this, "Auto-Delete stopped.", Toast.LENGTH_SHORT).show();
    }

    private void updateUI() {
        boolean storageOk = AutoDeleteManager.hasStoragePermission(this);
        boolean batteryOk = AutoDeleteManager.isBatteryOptimizationIgnored(this);
        boolean exactOk = AutoDeleteManager.canScheduleExactAlarms(this);

        String statusText = "Storage Access: " + (storageOk ? "OK" : "MISSING")
                + "\nBackground Run (No Battery Limit): " + (batteryOk ? "OK" : "MISSING")
                + "\nExact Timer Permission: " + (exactOk ? "OK" : "MISSING");

        tvPermissionStatus.setText(statusText);

        if (allPermissionsGranted()) {
            tvPermissionStatus.setTextColor(0xFF2E7D32);
            btnGrantPermissions.setEnabled(false);
            btnGrantPermissions.setText("All Permissions Granted");
        } else {
            tvPermissionStatus.setTextColor(0xFFD32F2F);
            btnGrantPermissions.setEnabled(true);
            btnGrantPermissions.setText("Grant Missing Permissions");
        }

        if (AutoDeleteManager.isEnabled(this)) {
            long mins = AutoDeleteManager.getTimerMinutes(this);
            tvMonitorStatus.setText("Status: ACTIVE SILENTLY (" + mins + " min)\nNo notification will show. Works even if you close this app.");
            tvMonitorStatus.setTextColor(0xFF2E7D32);
        } else {
            tvMonitorStatus.setText("Status: STOPPED");
            tvMonitorStatus.setTextColor(0xFF555555);
        }
    }
}