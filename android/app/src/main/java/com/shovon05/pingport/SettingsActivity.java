package com.shovon05.pingport;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;
import com.shovon05.pingport.notifications.SentNotificationLog;
import com.shovon05.pingport.protocol.PairingString;
import com.shovon05.pingport.protocol.ProtocolException;
import com.shovon05.pingport.storage.SyncPreferencesStore;
import java.util.List;

/**
 * Calm, native Day/Night settings screen with guided permission popups, device naming,
 * native QR scanner + clipboard paste, in-memory Sent-to-Mac log, and app drawer toggle.
 */
public class SettingsActivity extends Activity {
    private static final String LAUNCHER_ALIAS_CLASS = "com.shovon05.pingport.LauncherAlias";
    private static final int MAX_PAIRING_INPUT_LENGTH = 512;

    private SyncPreferencesStore store;
    private NotificationManager notificationManager;
    private TextView headerSubtitle;
    private TextView pairingPill;
    private TextView syncPill;
    private TextView statusTextView;
    private Button pauseToggleButton;
    private EditText deviceNameInput;
    private EditText pairingCodeInput;
    private LinearLayout sentLogContainer;
    private Switch showInDrawerSwitch;
    private boolean permissionPromptShownThisSession;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        store = new SyncPreferencesStore(this);
        notificationManager = getSystemService(NotificationManager.class);

        headerSubtitle = findViewById(R.id.headerSubtitle);
        pairingPill = findViewById(R.id.pairingPill);
        syncPill = findViewById(R.id.syncPill);
        statusTextView = findViewById(R.id.statusTextView);
        pauseToggleButton = findViewById(R.id.pauseToggleButton);
        deviceNameInput = findViewById(R.id.deviceNameInput);
        pairingCodeInput = findViewById(R.id.pairingCodeInput);
        sentLogContainer = findViewById(R.id.sentLogContainer);
        showInDrawerSwitch = findViewById(R.id.showInDrawerSwitch);

        deviceNameInput.setText(store.getDeviceName());

        findViewById(R.id.saveDeviceNameButton).setOnClickListener(view -> {
            String newName = deviceNameInput.getText().toString().trim();
            if (!newName.isEmpty()) {
                store.saveDeviceName(newName);
                PingPortListenerService.triggerSendDeviceInfo();
                Toast.makeText(this, "Device name saved", Toast.LENGTH_SHORT).show();
                refreshUi();
            }
        });

        findViewById(R.id.grantListenerButton).setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        findViewById(R.id.grantDndButton).setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));

        pauseToggleButton.setOnClickListener(view -> {
            boolean nextPaused = !store.isPaused();
            store.setPaused(nextPaused);
            if (!nextPaused) {
                PingPortListenerService.triggerImmediateSync(this, "resume");
            }
            refreshUi();
        });

        findViewById(R.id.clearLogButton).setOnClickListener(view -> SentNotificationLog.clear());
        findViewById(R.id.scanQrButton).setOnClickListener(view -> startQrScan());

        findViewById(R.id.pasteClipboardButton).setOnClickListener(view -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard != null && clipboard.hasPrimaryClip()) {
                ClipData clip = clipboard.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                    String text = clip.getItemAt(0).getText().toString().trim();
                    pairingCodeInput.setText(text);
                    if (text.startsWith("pingport1:") || text.startsWith("ams1:")) {
                        completePairingFromString(text);
                    }
                    return;
                }
            }
            Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
        });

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
        SentNotificationLog.setChangeListener(() -> runOnUiThread(this::renderSentLog));
        refreshUi();
        promptForMissingPermissionsOnce();
    }

    @Override
    protected void onPause() {
        SentNotificationLog.setChangeListener(null);
        super.onPause();
    }

    private void promptForMissingPermissionsOnce() {
        if (permissionPromptShownThisSession) {
            return;
        }
        boolean hasPolicyAccess = notificationManager != null
                && notificationManager.isNotificationPolicyAccessGranted();
        boolean hasListenerAccess = isNotificationListenerEnabled();
        if (hasListenerAccess && hasPolicyAccess) {
            return;
        }
        permissionPromptShownThisSession = true;

        String message = !hasListenerAccess
                ? "PingPort needs Notification access to mirror notifications to your Mac and keep Do Not Disturb in sync. (On Android 14+/HyperOS this also enables Modes/DND access automatically.)"
                : "PingPort needs Do Not Disturb access to switch DND when your Mac changes Focus.";

        Intent targetIntent = !hasListenerAccess
                ? new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                : new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);

        new AlertDialog.Builder(this)
                .setTitle("Enable PingPort Access")
                .setMessage(message)
                .setPositiveButton("Open Settings", (dialog, which) -> startActivity(targetIntent))
                .setNegativeButton("Later", null)
                .show();
    }

    private boolean isNotificationListenerEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (enabled == null || enabled.isEmpty()) {
            return false;
        }
        return enabled.contains(getPackageName() + "/");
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
                            "QR scanner unavailable; tap Paste code instead.",
                            Toast.LENGTH_LONG).show());
        } catch (RuntimeException exception) {
            Toast.makeText(
                    this,
                    "QR scanner unavailable; tap Paste code instead.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void completePairingFromString(String rawCode) {
        if (rawCode == null || rawCode.length() > MAX_PAIRING_INPUT_LENGTH) {
            Toast.makeText(this, "Invalid pairing code", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            PairingString pairing = PairingString.parse(rawCode);
            store.savePairing(pairing.getSecret(), pairing.getHost(), pairing.getPort());
            pairingCodeInput.setText("");
            PingPortListenerService.triggerImmediateSync(this, "pair");
            PingPortListenerService.triggerSendDeviceInfo();
            Toast.makeText(this, "Pairing saved; connecting to Mac", Toast.LENGTH_SHORT).show();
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
        boolean isPaired = store.isPaired();
        boolean isPaused = store.isPaused();
        boolean hasPolicyAccess = notificationManager != null
                && notificationManager.isNotificationPolicyAccessGranted();
        boolean hasListenerAccess = isNotificationListenerEnabled();
        String peerName = store.getPeerName();

        if (isPaired && peerName != null && !peerName.isEmpty()) {
            headerSubtitle.setText("Synced with " + peerName);
        } else if (isPaired) {
            headerSubtitle.setText("Synced with Mac");
        } else {
            headerSubtitle.setText(R.string.heading_subtitle);
        }

        pairingPill.setText(isPaired ? "Paired" : "Not paired");
        tintPill(
                pairingPill,
                getColor(isPaired ? R.color.pp_success_soft : R.color.pp_warning_soft),
                getColor(isPaired ? R.color.pp_success : R.color.pp_warning));

        syncPill.setText(isPaused ? "Paused" : "Active");
        tintPill(
                syncPill,
                getColor(isPaused ? R.color.pp_warning_soft : R.color.pp_accent_soft),
                getColor(isPaused ? R.color.pp_warning : R.color.pp_accent));

        statusTextView.setText(
                "This phone: " + store.getDeviceName()
                        + "\nNotifications: " + (hasListenerAccess ? "granted" : "missing")
                        + "  ·  DND: " + (hasPolicyAccess ? "granted" : "missing")
                        + "\nLast sync: " + store.getLastSyncText());

        pauseToggleButton.setText(isPaused ? R.string.button_resume : R.string.button_pause);
        renderSentLog();
    }

    private void tintPill(TextView pill, int backgroundColor, int textColor) {
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(999f);
        background.setColor(backgroundColor);
        pill.setBackground(background);
        pill.setTextColor(textColor);
    }

    private void renderSentLog() {
        sentLogContainer.removeAllViews();
        List<SentNotificationLog.Entry> entries = SentNotificationLog.snapshot();
        if (entries.isEmpty()) {
            TextView emptyView = new TextView(this);
            emptyView.setText(R.string.sent_log_empty);
            emptyView.setTextColor(getColor(R.color.pp_text_secondary));
            emptyView.setTextSize(13f);
            emptyView.setPadding(0, dp(4), 0, dp(4));
            sentLogContainer.addView(emptyView);
            return;
        }

        int primaryText = getColor(R.color.pp_text_primary);
        int secondaryText = getColor(R.color.pp_text_secondary);
        int strokeColor = getColor(R.color.pp_stroke);
        int successColor = getColor(R.color.pp_success);
        int warningColor = getColor(R.color.pp_warning);

        for (int i = 0; i < entries.size(); i++) {
            SentNotificationLog.Entry entry = entries.get(i);
            if (i > 0) {
                View divider = new View(this);
                divider.setBackgroundColor(strokeColor);
                LinearLayout.LayoutParams dividerParams =
                        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
                dividerParams.setMargins(0, dp(6), 0, dp(6));
                sentLogContainer.addView(divider, dividerParams);
            }

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout leftColumn = new LinearLayout(this);
            leftColumn.setOrientation(LinearLayout.VERTICAL);
            leftColumn.setLayoutParams(
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView appLine = new TextView(this);
            appLine.setText(entry.appName);
            appLine.setTextColor(primaryText);
            appLine.setTextSize(13f);
            appLine.setSingleLine(true);
            leftColumn.addView(appLine);

            if (!entry.title.isEmpty()) {
                TextView titleLine = new TextView(this);
                titleLine.setText(entry.title);
                titleLine.setTextColor(secondaryText);
                titleLine.setTextSize(12f);
                titleLine.setSingleLine(true);
                leftColumn.addView(titleLine);
            }

            TextView metaView = new TextView(this);
            metaView.setText(entry.status + " · " + entry.time);
            metaView.setTextColor("Sent".equals(entry.status) ? successColor : warningColor);
            metaView.setTextSize(11f);
            metaView.setPadding(dp(10), 0, 0, 0);

            row.addView(leftColumn);
            row.addView(metaView);
            sentLogContainer.addView(row);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
