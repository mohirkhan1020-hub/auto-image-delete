package com.example.autodeletecamera;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VaultActivity extends AppCompatActivity {

    private TextView tvVaultHeaderStatus;
    private TextView tvQueueSummary;
    private TextView tvEmptyQueue;
    private TextView tvPermStatus;
    private EditText etTimerMinutes;

    private Button tabQueue, tabFolders, tabSettings;
    private Button btnFixPermissions, btnStartAutoDelete, btnStopAutoDelete, btnLockVault, btnChangePin;

    private LinearLayout layoutTabQueue;
    private ScrollView layoutTabFolders, layoutTabSettings;

    private SwitchCompat swMainCamera, swWaSent, swWaGallery, swScreenshots, swDeleteVideos, swSecureWipe, swFingerprint;

    private PendingMediaAdapter adapter;
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    // Prevent auto-lock while user is granting permissions in Android Settings
    private boolean awaitingSettingsReturn = false;

    private final ActivityResultLauncher<String[]> runtimePermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                awaitingSettingsReturn = false;
                updateSettingsUI();
            });

    private final Runnable queueRefresher = new Runnable() {
        @Override
        public void run() {
            refreshQueueData();
            uiHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vault);

        bindViews();
        setupRecyclerView();
        setupTabListeners();
        setupSwitchListeners();
        setupControlListeners();
        loadSavedValues();
    }

    private void bindViews() {
        tvVaultHeaderStatus = findViewById(R.id.tvVaultHeaderStatus);
        tvQueueSummary = findViewById(R.id.tvQueueSummary);
        tvEmptyQueue = findViewById(R.id.tvEmptyQueue);
        tvPermStatus = findViewById(R.id.tvPermStatus);
        etTimerMinutes = findViewById(R.id.etTimerMinutes);

        tabQueue = findViewById(R.id.tabQueue);
        tabFolders = findViewById(R.id.tabFolders);
        tabSettings = findViewById(R.id.tabSettings);

        btnLockVault = findViewById(R.id.btnLockVault);
        btnFixPermissions = findViewById(R.id.btnFixPermissions);
        btnStartAutoDelete = findViewById(R.id.btnStartAutoDelete);
        btnStopAutoDelete = findViewById(R.id.btnStopAutoDelete);
        btnChangePin = findViewById(R.id.btnChangePin);

        layoutTabQueue = findViewById(R.id.layoutTabQueue);
        layoutTabFolders = findViewById(R.id.layoutTabFolders);
        layoutTabSettings = findViewById(R.id.layoutTabSettings);

        swMainCamera = findViewById(R.id.swMainCamera);
        swWaSent = findViewById(R.id.swWaSent);
        swWaGallery = findViewById(R.id.swWaGallery);
        swScreenshots = findViewById(R.id.swScreenshots);
        swDeleteVideos = findViewById(R.id.swDeleteVideos);
        swSecureWipe = findViewById(R.id.swSecureWipe);
        swFingerprint = findViewById(R.id.swFingerprint);
    }

    private void setupRecyclerView() {
        RecyclerView rv = findViewById(R.id.rvPendingQueue);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new PendingMediaAdapter(new PendingMediaAdapter.ItemActionListener() {
            @Override
            public void onKeepClicked(PendingMediaItem item) {
                AutoDeleteManager.protectFile(VaultActivity.this, item.path);
                Toast.makeText(VaultActivity.this, "Protected! Will not be deleted.", Toast.LENGTH_SHORT).show();
                refreshQueueData();
            }

            @Override
            public void onWipeClicked(PendingMediaItem item) {
                boolean secure = AutoDeleteManager.prefs(VaultActivity.this)
                        .getBoolean(AutoDeleteManager.KEY_SECURE_WIPE, true);
                bgExecutor.execute(() -> {
                    AutoDeleteManager.permanentlyDeleteFile(VaultActivity.this, new File(item.path), secure);
                    uiHandler.post(() -> {
                        Toast.makeText(VaultActivity.this, "Permanently wiped.", Toast.LENGTH_SHORT).show();
                        refreshQueueData();
                    });
                });
            }
        });
        rv.setAdapter(adapter);
    }

    private void setupTabListeners() {
        tabQueue.setOnClickListener(v -> showTab(0));
        tabFolders.setOnClickListener(v -> showTab(1));
        tabSettings.setOnClickListener(v -> showTab(2));
        btnLockVault.setOnClickListener(v -> finish());
    }

    private void showTab(int index) {
        layoutTabQueue.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        layoutTabFolders.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        layoutTabSettings.setVisibility(index == 2 ? View.VISIBLE : View.GONE);

        tabQueue.setBackgroundColor(index == 0 ? 0xFF0284C7 : 0xFF334155);
        tabFolders.setBackgroundColor(index == 1 ? 0xFF0284C7 : 0xFF334155);
        tabSettings.setBackgroundColor(index == 2 ? 0xFF0284C7 : 0xFF334155);
    }

    private void loadSavedValues() {
        SharedPreferences sp = AutoDeleteManager.prefs(this);
        etTimerMinutes.setText(String.valueOf(AutoDeleteManager.getTimerMinutes(this)));

        swMainCamera.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_CAMERA, true));
        swWaSent.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_WA_SENT, true));
        swWaGallery.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_WA_GALLERY, true));
        swScreenshots.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_SCREENSHOTS, false));
        swDeleteVideos.setChecked(sp.getBoolean(AutoDeleteManager.KEY_DELETE_VIDEOS, false));
        swSecureWipe.setChecked(sp.getBoolean(AutoDeleteManager.KEY_SECURE_WIPE, true));
        swFingerprint.setChecked(sp.getBoolean(AutoDeleteManager.KEY_USE_BIOMETRIC, false));
    }

    private void setupSwitchListeners() {
        SharedPreferences sp = AutoDeleteManager.prefs(this);

        swMainCamera.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_CAMERA, c).apply());
        swWaSent.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_WA_SENT, c).apply());
        swWaGallery.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_WA_GALLERY, c).apply());
        swScreenshots.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_SCREENSHOTS, c).apply());
        swDeleteVideos.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_DELETE_VIDEOS, c).apply());
        swSecureWipe.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_SECURE_WIPE, c).apply());
        swFingerprint.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_USE_BIOMETRIC, c).apply());
    }

    private void setupControlListeners() {
        btnFixPermissions.setOnClickListener(v -> requestNextMissingPermission());

        btnStartAutoDelete.setOnClickListener(v -> {
            if (!AutoDeleteManager.hasStoragePermission(this)
                    || !AutoDeleteManager.isBatteryOptimizationIgnored(this)
                    || !AutoDeleteManager.canScheduleExactAlarms(this)) {
                Toast.makeText(this, "Grant all permissions first!", Toast.LENGTH_SHORT).show();
                requestNextMissingPermission();
                return;
            }

            String text = etTimerMinutes.getText().toString().trim();
            if (TextUtils.isEmpty(text)) {
                etTimerMinutes.setError("Enter minutes");
                return;
            }

            long mins;
            try {
                mins = Long.parseLong(text);
            } catch (NumberFormatException e) {
                etTimerMinutes.setError("Invalid number");
                return;
            }

            if (mins <= 0) {
                etTimerMinutes.setError("Must be > 0");
                return;
            }

            AutoDeleteManager.startMonitoring(this, mins);
            updateSettingsUI();
            refreshQueueData();
            Toast.makeText(this, "Silent Auto-Delete active (" + mins + " min).", Toast.LENGTH_SHORT).show();
        });

        btnStopAutoDelete.setOnClickListener(v -> {
            AutoDeleteManager.stopMonitoring(this);
            updateSettingsUI();
            refreshQueueData();
            Toast.makeText(this, "Auto-Delete stopped.", Toast.LENGTH_SHORT).show();
        });

        btnChangePin.setOnClickListener(v -> showChangePinDialog());
    }

    private void requestNextMissingPermission() {
        awaitingSettingsReturn = true;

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
                runtimePermLauncher.launch(new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                });
            }
            return;
        }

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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !AutoDeleteManager.canScheduleExactAlarms(this)) {
            try {
                Intent intent = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception ignored) {
                awaitingSettingsReturn = false;
            }
            return;
        }

        awaitingSettingsReturn = false;
    }

    private void showChangePinDialog() {
        EditText input = new EditText(this);
        input.setHint("New 4-digit PIN");
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
        input.setPadding(48, 32, 48, 32);

        new AlertDialog.Builder(this)
                .setTitle("Change Secret PIN")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String pin = input.getText().toString().trim();
                    if (pin.length() != 4) {
                        Toast.makeText(this, "Must be 4 digits!", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    AutoDeleteManager.prefs(this).edit().putString(AutoDeleteManager.KEY_VAULT_PIN, pin).apply();
                    Toast.makeText(this, "PIN updated.", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void refreshQueueData() {
        bgExecutor.execute(() -> {
            // Also delete any item whose countdown just hit 00:00 while viewing
            AutoDeleteManager.checkAndDeleteExpiredPhotos(VaultActivity.this);
            List<PendingMediaItem> list = AutoDeleteManager.getPendingMediaItems(VaultActivity.this);
            uiHandler.post(() -> {
                adapter.setItems(list);
                tvQueueSummary.setText("Pending items waiting for deletion: " + list.size());
                tvEmptyQueue.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private void updateSettingsUI() {
        boolean storageOk = AutoDeleteManager.hasStoragePermission(this);
        boolean batteryOk = AutoDeleteManager.isBatteryOptimizationIgnored(this);
        boolean exactOk = AutoDeleteManager.canScheduleExactAlarms(this);

        tvPermStatus.setText("Storage Access: " + (storageOk ? "OK" : "MISSING")
                + "\nBackground Battery Unlimited: " + (batteryOk ? "OK" : "MISSING")
                + "\nExact Timer Permission: " + (exactOk ? "OK" : "MISSING"));

        boolean allOk = storageOk && batteryOk && exactOk;
        tvPermStatus.setTextColor(allOk ? 0xFF4ADE80 : 0xFFF87171);
        btnFixPermissions.setEnabled(!allOk);
        btnFixPermissions.setText(allOk ? "All Permissions Granted" : "Grant Missing Permissions");

        if (AutoDeleteManager.isEnabled(this)) {
            tvVaultHeaderStatus.setText("ACTIVE SILENTLY • " + AutoDeleteManager.getTimerMinutes(this) + " min timer");
            tvVaultHeaderStatus.setTextColor(0xFF4ADE80);
        } else {
            tvVaultHeaderStatus.setText("Status: Stopped");
            tvVaultHeaderStatus.setTextColor(0xFF94A3B8);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        awaitingSettingsReturn = false;
        updateSettingsUI();
        uiHandler.post(queueRefresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(queueRefresher);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Auto-lock Vault back to Clock disguise if user leaves the app (unless opening Settings for permission)
        if (!awaitingSettingsReturn && !isFinishing()) {
            finish();
        }
    }
}
