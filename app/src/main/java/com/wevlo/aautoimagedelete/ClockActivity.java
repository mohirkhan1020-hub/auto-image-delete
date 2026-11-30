package com.example.autodeletecamera;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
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

public class ClockActivity extends AppCompatActivity {

    private TextView tvClockTime;
    private TextView tvClockSeconds;
    private TextView tvClockDate;
    private TextView tvClockTimezone;
    private TextView tvStopwatch;
    private Button btnStopwatchStart;
    private Button btnStopwatchReset;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean swRunning = false;
    private long swElapsedMs = 0L;
    private long swStartTimestamp = 0L;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateClockDisplay();
            updateStopwatchDisplay();
            handler.postDelayed(this, 100);
        }
    };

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

        // Secret Vault Gesture: Long-press on the digital clock card
        clockTriggerArea.setOnLongClickListener(v -> {
            handleSecretVaultTrigger();
            return true;
        });

        // Show one-time setup tip on very first app launch only
        SharedPreferences sp = AutoDeleteManager.prefs(this);
        if (!sp.getBoolean(AutoDeleteManager.KEY_FIRST_TIP_SHOWN, false)) {
            sp.edit().putBoolean(AutoDeleteManager.KEY_FIRST_TIP_SHOWN, true).apply();
            Toast.makeText(this, "Tip: Long-press the Clock time to set up & open your Vault.", Toast.LENGTH_LONG).show();
        }

        // Functional Stopwatch so the Clock disguise is convincing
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
                        openVault();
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
                    openVault();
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
                    if (entered.equals(savedPin)) {
                        openVault();
                    } else {
                        Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT).show();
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

    private void openVault() {
        startActivity(new Intent(this, VaultActivity.class));
    }
}
