package com.android.ams;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.android.ams.protocol.PairingString;
import com.android.ams.protocol.ProtocolException;
import com.android.ams.storage.SyncPreferencesStore;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;

/**
 * Single plain-Views settings screen for pairing, permissions, pause, unpair, and drawer visibility.
 */
public class SettingsActivity extends Activity {
    private static final String LAUNCHER_ALIAS_CLASS = "com.android.ams.LauncherAlias";

    private SyncPreferencesStore store;
    private NotificationManager notificationManager;
    private TextView statusTextView;
    private Button pauseToggleButton;
    private EditText pairingCodeInput;
    private Switch showInDrawerSwitch;
    /** Field, not a lambda argument: SharedPreferences only keeps a weak reference. */
    private final SharedPreferences.OnSharedPreferenceChangeListener storeListener =
            (preferences, key) -> refreshUi();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        store = new SyncPreferencesStore(this);
        notificationManager = getSystemService(NotificationManager.class);

        statusTextView = findViewById(R.id.statusTextView);
        pauseToggleButton = findViewById(R.id.pauseToggleButton);
        pairingCodeInput = findViewById(R.id.pairingCodeInput);
        showInDrawerSwitch = findViewById(R.id.showInDrawerSwitch);

        findViewById(R.id.grantListenerButton).setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        findViewById(R.id.grantDndButton).setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));

        pauseToggleButton.setOnClickListener(view -> {
            boolean nextPaused = !store.isPaused();
            store.setPaused(nextPaused);
            if (!nextPaused) {
                AMSListenerService.triggerImmediateSync(this, "resume");
            }
            refreshUi();
        });

        findViewById(R.id.scanQrButton).setOnClickListener(view -> startQrScan());

        findViewById(R.id.pastePairButton).setOnClickListener(view -> {
            String rawCode = pairingCodeInput.getText().toString();
            completePairingFromString(rawCode);
        });

        findViewById(R.id.unpairButton).setOnClickListener(view -> {
            store.clearPairing();
            Toast.makeText(this, "Unpaired", Toast.LENGTH_SHORT).show();
            refreshUi();
        });

        showInDrawerSwitch.setChecked(isLauncherAliasEnabled());
        showInDrawerSwitch.setOnCheckedChangeListener(
                (buttonView, isChecked) -> setLauncherAliasEnabled(isChecked));
    }

    @Override
    protected void onResume() {
        super.onResume();
        store.registerChangeListener(storeListener);
        refreshUi();
    }

    @Override
    protected void onPause() {
        store.unregisterChangeListener(storeListener);
        super.onPause();
    }

    private void startQrScan() {
        try {
            GmsBarcodeScannerOptions options = new GmsBarcodeScannerOptions.Builder()
                    .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                    .enableAutoZoom()
                    .build();
            GmsBarcodeScanner scanner = GmsBarcodeScanning.getClient(this, options);
            scanner.startScan()
                    .addOnSuccessListener(barcode -> {
                        String value = barcode.getRawValue();
                        if (value != null) {
                            completePairingFromString(value);
                        }
                    })
                    .addOnFailureListener(exception -> Toast.makeText(
                            this,
                            "QR scanner unavailable; paste the pairing code instead.",
                            Toast.LENGTH_LONG).show());
        } catch (RuntimeException exception) {
            Toast.makeText(
                    this,
                    "QR scanner unavailable; paste the pairing code instead.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void completePairingFromString(String rawCode) {
        try {
            PairingString pairing = PairingString.parse(rawCode);
            store.savePairing(pairing.getSecret(), pairing.getHost(), pairing.getPort());
            pairingCodeInput.setText("");
            AMSListenerService.triggerImmediateSync(this, "pair");
            Toast.makeText(this, "Pairing saved; contacting Mac", Toast.LENGTH_SHORT).show();
            refreshUi();
        } catch (ProtocolException exception) {
            Toast.makeText(this, "Invalid pairing code", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isLauncherAliasEnabled() {
        ComponentName alias = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
        int state = getPackageManager().getComponentEnabledSetting(alias);
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private void setLauncherAliasEnabled(boolean enabled) {
        ComponentName alias = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
        int newState = enabled
                ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        getPackageManager().setComponentEnabledSetting(
                alias,
                newState,
                PackageManager.DONT_KILL_APP);
    }

    private void refreshUi() {
        int pairingText = !store.isPaired()
                ? R.string.pairing_none
                : store.isPairingConfirmed() ? R.string.pairing_confirmed : R.string.pairing_waiting;
        boolean isPaused = store.isPaused();
        boolean hasPolicyAccess = notificationManager != null
                && notificationManager.isNotificationPolicyAccessGranted();

        statusTextView.setText(
                "Pairing: " + getString(pairingText)
                        + "\nSync: " + (isPaused ? "paused" : "active")
                        + "\nDND policy access: " + (hasPolicyAccess ? "granted" : "missing")
                        + "\nLast sync: " + store.getLastSyncText());

        pauseToggleButton.setText(isPaused ? R.string.button_resume : R.string.button_pause);
    }
}
