package com.example.autodeletecamera;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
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
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VaultActivity extends AppCompatActivity {

    public static final String EXTRA_IS_DECOY = "is_decoy_mode";

    private boolean isDecoyMode = false;

    private TextView tvVaultTitle, tvVaultHeaderStatus, tvQueueSummary, tvEmptyQueue, tvEmptyIntruders, tvPermStatus;
    private EditText etTimerMinutes;

    private Button tabQueue, tabFolders, tabIntruders, tabSettings;
    private Button btnFixPermissions, btnOemBackgroundFix, btnStartAutoDelete, btnStopAutoDelete;
    private Button btnLockVault, btnChangePin, btnSetDecoyPin, btnClearIntruders, btnCleanAnyPhotoExif, btnPanicWipeNow;

    private LinearLayout layoutTabQueue, layoutTabIntruders;
    private ScrollView layoutTabFolders, layoutTabSettings;

    private SwitchCompat swMainCamera, swWaSent, swWaGallery, swScreenshots, swDeleteVideos;
    private SwitchCompat swSecureWipe, swAutoCleanExif, swFingerprint, swIntruderSelfie, swPanicOnWrongPin;

    private PendingMediaAdapter adapter;
    private IntruderAdapter intruderAdapter;
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private boolean awaitingSettingsReturn = false;

    private final ActivityResultLauncher<String[]> runtimePermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                awaitingSettingsReturn = false;
                updateSettingsUI();
            });

    private final ActivityResultLauncher<String> cameraPermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                awaitingSettingsReturn = false;
                if (granted) {
                    AutoDeleteManager.prefs(this).edit()
                            .putBoolean(AutoDeleteManager.KEY_INTRUDER_SELFIE, true).apply();
                    Toast.makeText(this, "Intruder Selfie enabled!", Toast.LENGTH_SHORT).show();
                } else {
                    swIntruderSelfie.setChecked(false);
                    Toast.makeText(this, "Camera permission is needed for Intruder Selfie.", Toast.LENGTH_SHORT).show();
                }
            });

    private final ActivityResultLauncher<String> pickImageForExifLauncher =
            registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                awaitingSettingsReturn = false;
                if (uri != null) {
                    bgExecutor.execute(() -> {
                        String msg = ExifCleanerHelper.cleanUriToPictures(VaultActivity.this, uri);
                        uiHandler.post(() -> Toast.makeText(
                                VaultActivity.this,
                                msg != null ? msg : "Failed to clean photo metadata.",
                                Toast.LENGTH_LONG
                        ).show());
                    });
                }
            });

    private final Runnable queueRefresher = new Runnable() {
        @Override
        public void run() {
            if (!isDecoyMode) {
                refreshQueueData();
            }
            uiHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vault);

        isDecoyMode = getIntent().getBooleanExtra(EXTRA_IS_DECOY, false);

        bindViews();
        setupRecyclerViews();
        setupTabListeners();
        loadSavedValues();
        setupSwitchListeners();
        setupControlListeners();
    }

    private void bindViews() {
        tvVaultTitle = findViewById(R.id.tvVaultTitle);
        tvVaultHeaderStatus = findViewById(R.id.tvVaultHeaderStatus);
        tvQueueSummary = findViewById(R.id.tvQueueSummary);
        tvEmptyQueue = findViewById(R.id.tvEmptyQueue);
        tvEmptyIntruders = findViewById(R.id.tvEmptyIntruders);
        tvPermStatus = findViewById(R.id.tvPermStatus);
        etTimerMinutes = findViewById(R.id.etTimerMinutes);

        tabQueue = findViewById(R.id.tabQueue);
        tabFolders = findViewById(R.id.tabFolders);
        tabIntruders = findViewById(R.id.tabIntruders);
        tabSettings = findViewById(R.id.tabSettings);

        btnLockVault = findViewById(R.id.btnLockVault);
        btnFixPermissions = findViewById(R.id.btnFixPermissions);
        btnOemBackgroundFix = findViewById(R.id.btnOemBackgroundFix);
        btnStartAutoDelete = findViewById(R.id.btnStartAutoDelete);
        btnStopAutoDelete = findViewById(R.id.btnStopAutoDelete);
        btnChangePin = findViewById(R.id.btnChangePin);
        btnSetDecoyPin = findViewById(R.id.btnSetDecoyPin);
        btnClearIntruders = findViewById(R.id.btnClearIntruders);
        btnCleanAnyPhotoExif = findViewById(R.id.btnCleanAnyPhotoExif);
        btnPanicWipeNow = findViewById(R.id.btnPanicWipeNow);

        layoutTabQueue = findViewById(R.id.layoutTabQueue);
        layoutTabFolders = findViewById(R.id.layoutTabFolders);
        layoutTabIntruders = findViewById(R.id.layoutTabIntruders);
        layoutTabSettings = findViewById(R.id.layoutTabSettings);

        swMainCamera = findViewById(R.id.swMainCamera);
        swWaSent = findViewById(R.id.swWaSent);
        swWaGallery = findViewById(R.id.swWaGallery);
        swScreenshots = findViewById(R.id.swScreenshots);
        swDeleteVideos = findViewById(R.id.swDeleteVideos);
        swSecureWipe = findViewById(R.id.swSecureWipe);
        swAutoCleanExif = findViewById(R.id.swAutoCleanExif);
        swFingerprint = findViewById(R.id.swFingerprint);
        swIntruderSelfie = findViewById(R.id.swIntruderSelfie);
        swPanicOnWrongPin = findViewById(R.id.swPanicOnWrongPin);

        if (isDecoyMode) {
            tvVaultTitle.setText("Storage Manager");
            tvVaultHeaderStatus.setText("Status: Inactive");
        }
    }

    private void setupRecyclerViews() {
        RecyclerView rv = findViewById(R.id.rvPendingQueue);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new PendingMediaAdapter(new PendingMediaAdapter.ItemActionListener() {
            @Override
            public void onKeepClicked(PendingMediaItem item) {
                AutoDeleteManager.protectFile(VaultActivity.this, item.path);
                boolean cleanExif = AutoDeleteManager.prefs(VaultActivity.this)
                        .getBoolean(AutoDeleteManager.KEY_AUTO_CLEAN_EXIF, true);

                if (cleanExif && !item.isVideo) {
                    bgExecutor.execute(() -> {
                        int removed = ExifCleanerHelper.stripMetadata(new File(item.path));
                        uiHandler.post(() -> {
                            Toast.makeText(VaultActivity.this,
                                    "Protected & wiped " + removed + " EXIF/GPS tags.",
                                    Toast.LENGTH_SHORT).show();
                            refreshQueueData();
                        });
                    });
                } else {
                    Toast.makeText(VaultActivity.this, "Protected! Will not be deleted.", Toast.LENGTH_SHORT).show();
                    refreshQueueData();
                }
            }

            @Override
            public void onWipeClicked(PendingMediaItem item) {
                boolean secure = AutoDeleteManager.prefs(VaultActivity.this)
                        .getBoolean(AutoDeleteManager.KEY_SECURE_WIPE, true);
                bgExecutor.execute(() -> {
                    AutoDeleteManager.permanentlyDeleteFile(VaultActivity.this, new File(item.path), secure);
                    uiHandler.post(() -> {
                        Toast.makeText(VaultActivity.this, "3-Pass Permanently Wiped.", Toast.LENGTH_SHORT).show();
                        refreshQueueData();
                    });
                });
            }
        });
        rv.setAdapter(adapter);

        RecyclerView rvIntruders = findViewById(R.id.rvIntruders);
        rvIntruders.setLayoutManager(new LinearLayoutManager(this));
        intruderAdapter = new IntruderAdapter(file -> {
            file.delete();
            refreshIntruders();
        });
        rvIntruders.setAdapter(intruderAdapter);
    }

    private void setupTabListeners() {
        tabQueue.setOnClickListener(v -> showTab(0));
        tabFolders.setOnClickListener(v -> showTab(1));
        tabIntruders.setOnClickListener(v -> {
            showTab(2);
            refreshIntruders();
        });
        tabSettings.setOnClickListener(v -> showTab(3));
        btnLockVault.setOnClickListener(v -> finish());
    }

    private void showTab(int index) {
        layoutTabQueue.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        layoutTabFolders.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        layoutTabIntruders.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        layoutTabSettings.setVisibility(index == 3 ? View.VISIBLE : View.GONE);

        tabQueue.setBackgroundColor(index == 0 ? 0xFF0284C7 : 0xFF334155);
        tabFolders.setBackgroundColor(index == 1 ? 0xFF0284C7 : 0xFF334155);
        tabIntruders.setBackgroundColor(index == 2 ? 0xFF0284C7 : 0xFF334155);
        tabSettings.setBackgroundColor(index == 3 ? 0xFF0284C7 : 0xFF334155);
    }

    private void loadSavedValues() {
        if (isDecoyMode) {
            etTimerMinutes.setText("5");
            swMainCamera.setChecked(false);
            swWaSent.setChecked(false);
            swWaGallery.setChecked(false);
            swScreenshots.setChecked(false);
            swDeleteVideos.setChecked(false);
            swSecureWipe.setChecked(false);
            swAutoCleanExif.setChecked(false);
            swFingerprint.setChecked(false);
            swIntruderSelfie.setChecked(false);
            swPanicOnWrongPin.setChecked(false);
            return;
        }

        SharedPreferences sp = AutoDeleteManager.prefs(this);
        etTimerMinutes.setText(String.valueOf(AutoDeleteManager.getTimerMinutes(this)));

        swMainCamera.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_CAMERA, true));
        swWaSent.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_WA_SENT, true));
        swWaGallery.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_WA_GALLERY, true));
        swScreenshots.setChecked(sp.getBoolean(AutoDeleteManager.KEY_FOLDER_SCREENSHOTS, false));
        swDeleteVideos.setChecked(sp.getBoolean(AutoDeleteManager.KEY_DELETE_VIDEOS, false));
        swSecureWipe.setChecked(sp.getBoolean(AutoDeleteManager.KEY_SECURE_WIPE, true));
        swAutoCleanExif.setChecked(sp.getBoolean(AutoDeleteManager.KEY_AUTO_CLEAN_EXIF, true));
        swFingerprint.setChecked(sp.getBoolean(AutoDeleteManager.KEY_USE_BIOMETRIC, false));
        swIntruderSelfie.setChecked(sp.getBoolean(AutoDeleteManager.KEY_INTRUDER_SELFIE, false));
        swPanicOnWrongPin.setChecked(sp.getBoolean(AutoDeleteManager.KEY_PANIC_ON_5_FAILS, false));
    }

    private void setupSwitchListeners() {
        if (isDecoyMode) return;

        SharedPreferences sp = AutoDeleteManager.prefs(this);
        swMainCamera.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_CAMERA, c).apply());
        swWaSent.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_WA_SENT, c).apply());
        swWaGallery.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_WA_GALLERY, c).apply());
        swScreenshots.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_FOLDER_SCREENSHOTS, c).apply());
        swDeleteVideos.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_DELETE_VIDEOS, c).apply());
        swSecureWipe.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_SECURE_WIPE, c).apply());
        swAutoCleanExif.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_AUTO_CLEAN_EXIF, c).apply());
        swFingerprint.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_USE_BIOMETRIC, c).apply());
        swPanicOnWrongPin.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(AutoDeleteManager.KEY_PANIC_ON_5_FAILS, c).apply());

        swIntruderSelfie.setOnCheckedChangeListener((btn, checked) -> {
            if (checked) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED) {
                    sp.edit().putBoolean(AutoDeleteManager.KEY_INTRUDER_SELFIE, true).apply();
                } else {
                    awaitingSettingsReturn = true;
                    cameraPermLauncher.launch(Manifest.permission.CAMERA);
                }
            } else {
                sp.edit().putBoolean(AutoDeleteManager.KEY_INTRUDER_SELFIE, false).apply();
            }
        });
    }

    private void setupControlListeners() {
        if (isDecoyMode) {
            btnPanicWipeNow.setOnClickListener(v -> Toast.makeText(this, "Queue is empty.", Toast.LENGTH_SHORT).show());
            btnFixPermissions.setOnClickListener(v -> Toast.makeText(this, "No actions available.", Toast.LENGTH_SHORT).show());
            btnOemBackgroundFix.setOnClickListener(v -> Toast.makeText(this, "No actions available.", Toast.LENGTH_SHORT).show());
            btnStartAutoDelete.setOnClickListener(v -> Toast.makeText(this, "Enabled.", Toast.LENGTH_SHORT).show());
            btnStopAutoDelete.setOnClickListener(v -> Toast.makeText(this, "Stopped.", Toast.LENGTH_SHORT).show());
            btnChangePin.setOnClickListener(v -> Toast.makeText(this, "Not available.", Toast.LENGTH_SHORT).show());
            btnSetDecoyPin.setOnClickListener(v -> Toast.makeText(this, "Not available.", Toast.LENGTH_SHORT).show());
            btnClearIntruders.setOnClickListener(v -> refreshIntruders());
            btnCleanAnyPhotoExif.setOnClickListener(v -> Toast.makeText(this, "Not available.", Toast.LENGTH_SHORT).show());
            return;
        }

        btnPanicWipeNow.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Panic Wipe All Pending?")
                .setMessage("This will immediately 3-pass overwrite & permanently destroy all pending items and thumbnail caches.")
                .setPositiveButton("Wipe All", (d, w) -> bgExecutor.execute(() -> {
                    AutoDeleteManager.panicWipeAllPending(VaultActivity.this);
                    uiHandler.post(() -> {
                        Toast.makeText(VaultActivity.this, "All pending items wiped!", Toast.LENGTH_SHORT).show();
                        refreshQueueData();
                    });
                }))
                .setNegativeButton("Cancel", null)
                .show());

        btnFixPermissions.setOnClickListener(v -> requestNextMissingPermission());
        btnOemBackgroundFix.setOnClickListener(v -> openOemBackgroundSettings());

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

        btnClearIntruders.setOnClickListener(v -> {
            IntruderManager.clearAll(this);
            refreshIntruders();
            Toast.makeText(this, "Intruder log cleared.", Toast.LENGTH_SHORT).show();
        });

        btnCleanAnyPhotoExif.setOnClickListener(v -> {
            if (!AutoDeleteManager.hasStoragePermission(this)) {
                Toast.makeText(this, "Grant Storage permission first!", Toast.LENGTH_SHORT).show();
                return;
            }
            awaitingSettingsReturn = true;
            pickImageForExifLauncher.launch("image/*");
        });

        btnChangePin.setOnClickListener(v -> showPinUpdateDialog(
                "Change Real 4-Digit PIN",
                AutoDeleteManager.KEY_VAULT_PIN,
                "Real PIN updated."
        ));

        btnSetDecoyPin.setOnClickListener(v -> showPinUpdateDialog(
                "Set Fake / Decoy 4-Digit PIN",
                AutoDeleteManager.KEY_DECOY_PIN,
                "Decoy PIN saved! Entering this PIN opens an empty fake vault."
        ));
    }

    private void openOemBackgroundSettings() {
        awaitingSettingsReturn = true;
        Intent[] oemIntents = new Intent[]{
                new Intent().setComponent(new ComponentName("com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
                new Intent().setComponent(new ComponentName("com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
                new Intent().setComponent(new ComponentName("com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"))
        };

        for (Intent intent : oemIntents) {
            try {
                if (getPackageManager().resolveActivity(intent, 0) != null) {
                    startActivity(intent);
                    return;
                }
            } catch (Exception ignored) {
            }
        }

        try {
            Intent appDetails = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            appDetails.setData(Uri.parse("package:" + getPackageName()));
            startActivity(appDetails);
        } catch (Exception e) {
            awaitingSettingsReturn = false;
        }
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

    private void showPinUpdateDialog(String title, String prefKey, String successMsg) {
        EditText input = new EditText(this);
        input.setHint("4-digit PIN");
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
        input.setPadding(48, 32, 48, 32);

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String pin = input.getText().toString().trim();
                    if (pin.length() != 4) {
                        Toast.makeText(this, "Must be 4 digits!", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String otherKey = prefKey.equals(AutoDeleteManager.KEY_VAULT_PIN)
                            ? AutoDeleteManager.KEY_DECOY_PIN : AutoDeleteManager.KEY_VAULT_PIN;
                    String otherPin = AutoDeleteManager.prefs(this).getString(otherKey, "");
                    if (pin.equals(otherPin)) {
                        Toast.makeText(this, "Real PIN and Decoy PIN cannot be the same!", Toast.LENGTH_LONG).show();
                        return;
                    }
                    AutoDeleteManager.prefs(this).edit().putString(prefKey, pin).apply();
                    Toast.makeText(this, successMsg, Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void refreshQueueData() {
        if (isDecoyMode) {
            adapter.setItems(Collections.emptyList());
            tvQueueSummary.setText("Pending items: 0");
            tvEmptyQueue.setVisibility(View.VISIBLE);
            return;
        }

        bgExecutor.execute(() -> {
            AutoDeleteManager.checkAndDeleteExpiredPhotos(VaultActivity.this);
            List<PendingMediaItem> list = AutoDeleteManager.getPendingMediaItems(VaultActivity.this);
            uiHandler.post(() -> {
                adapter.setItems(list);
                tvQueueSummary.setText("Pending items: " + list.size());
                tvEmptyQueue.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private void refreshIntruders() {
        if (isDecoyMode) {
            intruderAdapter.setFiles(Collections.emptyList());
            tvEmptyIntruders.setVisibility(View.VISIBLE);
            return;
        }
        List<File> list = IntruderManager.getIntruderPhotos(this);
        intruderAdapter.setFiles(list);
        tvEmptyIntruders.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void updateSettingsUI() {
        if (isDecoyMode) {
            tvPermStatus.setText("All systems normal.");
            tvPermStatus.setTextColor(0xFF4ADE80);
            return;
        }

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
        refreshIntruders();
        if (isDecoyMode) {
            refreshQueueData();
        } else {
            uiHandler.post(queueRefresher);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(queueRefresher);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!awaitingSettingsReturn && !isFinishing()) {
            finish();
        }
    }
}