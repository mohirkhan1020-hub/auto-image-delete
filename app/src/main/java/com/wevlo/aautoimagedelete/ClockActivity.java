package com.example.autodeletecamera;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ClockActivity extends AppCompatActivity {

    private static final long VAULT_HOLD_DURATION_MS = 3000L; // 3 seconds hold

    private TextView tvClockTime, tvClockSeconds, tvClockDate, tvClockTimezone, tvStopwatch;
    private Button btnStopwatchStart, btnStopwatchReset;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService panicExecutor = Executors.newSingleThreadExecutor();
    private boolean swRunning = false;
    private long swElapsedMs = 0L;
    private long swStartTimestamp = 0L;
    private int wrongPinCount = 0;

    // Secret Panic Gesture: 5 rapid taps on Stopwatch Reset within 3 seconds
    private int resetTapCount = 0;
    private long firstResetTapMs = 0L;

    private final Runnable vaultHoldRunnable = this::handleSecretVaultTrigger;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateClockDisplay();
            updateStopwatchDisplay();
            handler.postDelayed(this, 100);
        }
    };

    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_clock);

        LinearLayout clockTriggerArea = findViewById(R.id.clockTriggerArea);
        tvClockTime = findViewById(R.id.tvClockTime);
        tvClockSeconds = findViewById(R.id.tvClockSeconds);
        tvClockDate = findViewById(R.id.tvClockDate);
        tvClockTimezone = findViewById(R.id.tvClockTimezone);
        tvStopwatch = findViewById(R.id.tvStopwatch);
        btnStopwatchStart = findViewById(R.id.btnStopwatchStart);
        btnStopwatchReset = findViewById(R.id.btnStopwatchReset);

        tvClockTimezone.setText(TimeZone.getDefault().getID());

        clockTriggerArea.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    handler.removeCallbacks(vaultHoldRunnable);
                    handler.postDelayed(vaultHoldRunnable, VAULT_HOLD_DURATION_MS);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(vaultHoldRunnable);
                    return true;
            }
            return false;
        });

        SharedPreferences sp = AutoDeleteManager.prefs(this);
        if (!sp.getBoolean(AutoDeleteManager.KEY_FIRST_TIP_SHOWN, false)) {
            sp.edit().putBoolean(AutoDeleteManager.KEY_FIRST_TIP_SHOWN, true).apply();
            Toast.makeText(this, "Tip: Hold Clock time for 3s to open Vault.", Toast.LENGTH_LONG).show();
        }

        btnStopwatchStart.setOnClickListener(v -> {
            if (!swRunning) {
                swStartTimestamp = System.currentTimeMillis() - swElapsedMs;
                swRunning = true;
                btnStopwatchStart.setText("Pause");
            } else {
                swElapsedMs = System.currentTimeMillis() - swStartTimestamp;
                swRunning = false;
                btnStopwatchStart.setText("Start");
            }
        });

        btnStopwatchReset.setOnClickListener(v -> {
            swRunning = false;
            swElapsedMs = 0L;
            btnStopwatchStart.setText("Start");
            tvStopwatch.setText("00:00.0");

            // Silent Panic Gesture check: 5 rapid taps on Reset within 3 seconds
            long now = System.currentTimeMillis();
            if (now - firstResetTapMs > 3000L) {
                firstResetTapMs = now;
                resetTapCount = 1;
            } else {
                resetTapCount++;
                if (resetTapCount >= 5) {
                    resetTapCount = 0;
                    panicExecutor.execute(() -> AutoDeleteManager.panicWipeAllPending(getApplicationContext()));
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(ticker);
        if (AutoDeleteManager.isEnabled(this)) {
            AutoDeleteManager.armAllWatchers(this, false);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(vaultHoldRunnable);
    }

    private void updateClockDisplay() {
        Date now = new Date();
        tvClockTime.setText(new SimpleDateFormat("hh:mm", Locale.US).format(now));
        tvClockSeconds.setText(new SimpleDateFormat("ss a", Locale.US).format(now));
        tvClockDate.setText(new SimpleDateFormat("EEEE, MMM dd, yyyy", Locale.US).format(now));
    }

    private void updateStopwatchDisplay() {
        long current = swRunning ? (System.currentTimeMillis() - swStartTimestamp) : swElapsedMs;
        long tenths = (current / 100L) % 10L;
        long totalSec = current / 1000L;
        long mins = totalSec / 60L;
        long secs = totalSec % 60L;
        tvStopwatch.setText(String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths));
    }

    private void handleSecretVaultTrigger() {
        SharedPreferences sp = AutoDeleteManager.prefs(this);
        String savedPin = sp.getString(AutoDeleteManager.KEY_VAULT_PIN, "");

        if (savedPin.isEmpty()) {
            showCreatePinDialog();
            return;
        }

        boolean useBio = sp.getBoolean(AutoDeleteManager.KEY_USE_BIOMETRIC, false);
        if (useBio && isBiometricAvailable()) {
            showBiometricPrompt();
        } else {
            showEnterPinDialog(savedPin);
        }
    }

    private boolean isBiometricAvailable() {
        BiometricManager bm = BiometricManager.from(this);
        int res = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG
                | BiometricManager.Authenticators.BIOMETRIC_WEAK);
        return res == BiometricManager.BIOMETRIC_SUCCESS;
    }

    private void showBiometricPrompt() {
        BiometricPrompt prompt = new BiometricPrompt(
                this,
                ContextCompat.getMainExecutor(this),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                        super.onAuthenticationSucceeded(result);
                        wrongPinCount = 0;
                        openVault(false);
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        super.onAuthenticationError(errorCode, errString);
                        String savedPin = AutoDeleteManager.prefs(ClockActivity.this)
                                .getString(AutoDeleteManager.KEY_VAULT_PIN, "");
                        if (!savedPin.isEmpty()) {
                            showEnterPinDialog(savedPin);
                        }
                    }
                }
        );

        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Vault")
                .setSubtitle("Verify your fingerprint")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .setNegativeButtonText("Use PIN")
                .build();

        prompt.authenticate(info);
    }

    private void showCreatePinDialog() {
        EditText input = createPinEditText("Enter 4-digit PIN");
        new AlertDialog.Builder(this)
                .setTitle("Create Secret Vault PIN")
                .setMessage("Set a 4-digit PIN to protect your hidden auto-delete vault.")
                .setView(input)
                .setPositiveButton("Save & Open", (d, w) -> {
                    String pin = input.getText().toString().trim();
                    if (pin.length() != 4) {
                        Toast.makeText(this, "PIN must be 4 digits!", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    AutoDeleteManager.prefs(this).edit()
                            .putString(AutoDeleteManager.KEY_VAULT_PIN, pin)
                            .apply();
                    wrongPinCount = 0;
                    openVault(false);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showEnterPinDialog(String savedPin) {
        EditText input = createPinEditText("4-digit PIN");
        new AlertDialog.Builder(this)
                .setTitle("Enter PIN")
                .setView(input)
                .setPositiveButton("Unlock", (d, w) -> {
                    String entered = input.getText().toString().trim();
                    SharedPreferences sp = AutoDeleteManager.prefs(this);
                    String decoyPin = sp.getString(AutoDeleteManager.KEY_DECOY_PIN, "");

                    if (entered.equals(savedPin)) {
                        wrongPinCount = 0;
                        openVault(false);
                    } else if (!decoyPin.isEmpty() && entered.equals(decoyPin)) {
                        wrongPinCount = 0;
                        openVault(true);
                    } else {
                        wrongPinCount++;
                        Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT).show();

                        if (wrongPinCount >= 3 && sp.getBoolean(AutoDeleteManager.KEY_INTRUDER_SELFIE, false)) {
                            IntruderManager.captureSilentSelfie(this, this);
                        }
                        if (wrongPinCount >= 5 && sp.getBoolean(AutoDeleteManager.KEY_PANIC_ON_5_FAILS, false)) {
                            panicExecutor.execute(() -> AutoDeleteManager.panicWipeAllPending(getApplicationContext()));
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private EditText createPinEditText(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
        et.setPadding(48, 32, 48, 32);
        return et;
    }

    private void openVault(boolean isDecoy) {
        Intent intent = new Intent(this, VaultActivity.class);
        intent.putExtra(VaultActivity.EXTRA_IS_DECOY, isDecoy);
        startActivity(intent);
    }
}