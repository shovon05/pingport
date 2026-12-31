package com.shovon05.pingport;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;
import com.shovon05.pingport.notifications.BackgroundHealth;
import com.shovon05.pingport.notifications.NotificationForwardSettings;
import com.shovon05.pingport.notifications.SentNotificationLog;
import com.shovon05.pingport.protocol.PairingString;
import com.shovon05.pingport.protocol.ProtocolException;
import com.shovon05.pingport.storage.SyncPreferencesStore;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Calm Day/Night multi-page Android UI modeled after vmd1/gossip's Home -> Settings structure:
 * Home (status dot, paired Mac, quick links, Sent-to-Mac in-memory log) -> Settings ->
 * Devices & Pairing, Notifications (Forwarded Apps + Send Test Notification), Features,
 * and Permissions & Battery Health (including POCO F6 / HyperOS guidance).
 * Built with pure native Views (zero Compose/DI overhead, minimal APK and battery footprint).
 */
public class SettingsActivity extends Activity {
    private static final String LAUNCHER_ALIAS_CLASS = "com.shovon05.pingport.LauncherAlias";
    private static final int MAX_PAIRING_INPUT_LENGTH = 512;
    private static final int REQUEST_POST_NOTIFICATIONS = 401;

    private enum Page {
        HOME,
        SETTINGS,
        DEVICES,
        NOTIFICATIONS,
        FORWARDED_APPS,
        FEATURES,
        PERMISSIONS
    }

    private static final class AppEntry {
        final String packageName;
        final String label;
        final Drawable icon;

        AppEntry(String packageName, String label, Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }
    }

    private SyncPreferencesStore store;
    private NotificationForwardSettings forwardSettings;
    private NotificationManager notificationManager;
    private ExecutorService appLoaderExecutor;

    private ScrollView pageScrollView;
    private LinearLayout subPageHeader;
    private TextView subPageTitle;
    private LinearLayout homePage;
    private LinearLayout subPageContainer;

    private TextView headerSubtitle;
    private LinearLayout warningBanner;
    private TextView warningBannerText;
    private View statusDot;
    private TextView statusHeadline;
    private TextView syncPill;
    private TextView statusTextView;
    private Button pauseToggleButton;
    private LinearLayout homeShortcutsCard;
    private LinearLayout sentLogContainer;

    private final Deque<Page> backStack = new ArrayDeque<>();
    private Page currentPage = Page.HOME;
    private boolean permissionPromptShownThisSession;
    private List<AppEntry> cachedApps;
    /** Field, not a lambda argument: SharedPreferences only keeps a weak reference. */
    private final SharedPreferences.OnSharedPreferenceChangeListener storeListener =
            (preferences, key) -> runOnUiThread(() -> {
                if (currentPage == Page.HOME) {
                    refreshHome();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        store = new SyncPreferencesStore(this);
        forwardSettings = NotificationForwardSettings.getInstance(this);
        notificationManager = getSystemService(NotificationManager.class);
        appLoaderExecutor = Executors.newSingleThreadExecutor();

        pageScrollView = findViewById(R.id.pageScrollView);
        subPageHeader = findViewById(R.id.subPageHeader);
        subPageTitle = findViewById(R.id.subPageTitle);
        homePage = findViewById(R.id.homePage);
        subPageContainer = findViewById(R.id.subPageContainer);

        headerSubtitle = findViewById(R.id.headerSubtitle);
        warningBanner = findViewById(R.id.warningBanner);
        warningBannerText = findViewById(R.id.warningBannerText);
        statusDot = findViewById(R.id.statusDot);
        statusHeadline = findViewById(R.id.statusHeadline);
        syncPill = findViewById(R.id.syncPill);
        statusTextView = findViewById(R.id.statusTextView);
        pauseToggleButton = findViewById(R.id.pauseToggleButton);
        homeShortcutsCard = findViewById(R.id.homeShortcutsCard);
        sentLogContainer = findViewById(R.id.sentLogContainer);

        findViewById(R.id.backButton).setOnClickListener(view -> navigateBack());
        findViewById(R.id.openSettingsButton).setOnClickListener(view -> navigateTo(Page.SETTINGS));
        findViewById(R.id.warningBannerButton).setOnClickListener(view -> navigateTo(Page.PERMISSIONS));
        findViewById(R.id.homePairButton).setOnClickListener(view -> navigateTo(Page.DEVICES));
        findViewById(R.id.clearLogButton).setOnClickListener(view -> SentNotificationLog.clear());

        pauseToggleButton.setOnClickListener(view -> {
            boolean nextPaused = !store.isPaused();
            store.setPaused(nextPaused);
            if (!nextPaused) {
                PingPortListenerService.triggerImmediateSync(this, "resume");
                PingPortListenerService.triggerSendActiveSnapshot();
            }
            refreshHome();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        SentNotificationLog.setChangeListener(() -> runOnUiThread(this::renderSentLog));
        store.registerChangeListener(storeListener);
        renderCurrentPage();
        promptForMissingPermissionsOnce();
    }

    @Override
    protected void onPause() {
        SentNotificationLog.setChangeListener(null);
        store.unregisterChangeListener(storeListener);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (appLoaderExecutor != null) {
            appLoaderExecutor.shutdownNow();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (!backStack.isEmpty()) {
            navigateBack();
        } else {
            super.onBackPressed();
        }
    }

    private void navigateTo(Page page) {
        if (page == currentPage) return;
        backStack.push(currentPage);
        currentPage = page;
        renderCurrentPage();
    }

    private void navigateBack() {
        if (backStack.isEmpty()) {
            currentPage = Page.HOME;
        } else {
            currentPage = backStack.pop();
        }
        renderCurrentPage();
    }

    private void renderCurrentPage() {
        pageScrollView.scrollTo(0, 0);
        if (currentPage == Page.HOME) {
            subPageHeader.setVisibility(View.GONE);
            subPageContainer.setVisibility(View.GONE);
            homePage.setVisibility(View.VISIBLE);
            refreshHome();
            return;
        }

        homePage.setVisibility(View.GONE);
        subPageHeader.setVisibility(View.VISIBLE);
        subPageContainer.setVisibility(View.VISIBLE);
        subPageContainer.removeAllViews();

        switch (currentPage) {
            case SETTINGS:
                subPageTitle.setText("Settings");
                renderSettingsRootPage();
                break;
            case DEVICES:
                subPageTitle.setText("Devices & Pairing");
                renderDevicesPage();
                break;
            case NOTIFICATIONS:
                subPageTitle.setText("Notifications");
                renderNotificationsPage();
                break;
            case FORWARDED_APPS:
                subPageTitle.setText("Forwarded Apps");
                renderForwardedAppsPage();
                break;
            case FEATURES:
                subPageTitle.setText("Features");
                renderFeaturesPage();
                break;
            case PERMISSIONS:
                subPageTitle.setText("Permissions & Battery");
                renderPermissionsPage();
                break;
            default:
                break;
        }
    }

    // MARK: - Home Page

    private void refreshHome() {
        boolean isPaired = store.isPaired();
        boolean isPaused = store.isPaused();
        boolean hasListener = isNotificationListenerEnabled();
        boolean hasPolicy = notificationManager != null && notificationManager.isNotificationPolicyAccessGranted();
        boolean isWaiting = isPaired && !store.isPairingConfirmed();
        String peerName = store.getPeerName();

        if (isWaiting) {
            headerSubtitle.setText(R.string.pairing_waiting_hint);
        } else if (isPaired && peerName != null && !peerName.isEmpty()) {
            headerSubtitle.setText("Synced with " + peerName);
        } else if (isPaired) {
            headerSubtitle.setText("Synced with Mac");
        } else {
            headerSubtitle.setText(R.string.heading_subtitle);
        }

        if (!hasListener || !hasPolicy) {
            warningBanner.setVisibility(View.VISIBLE);
            warningBannerText.setText(!hasListener
                    ? "Notification access is off — notifications won't mirror to your Mac."
                    : "Do Not Disturb access is off — DND changes from your Mac won't apply.");
        } else {
            warningBanner.setVisibility(View.GONE);
        }

        int dotColor;
        if (!isPaired) {
            dotColor = getColor(R.color.pp_warning);
            statusHeadline.setText("Not paired");
        } else if (isPaused) {
            dotColor = getColor(R.color.pp_warning);
            statusHeadline.setText("Sync paused");
        } else if (isWaiting) {
            dotColor = getColor(R.color.pp_warning);
            statusHeadline.setText(R.string.pairing_waiting);
        } else {
            dotColor = getColor(R.color.pp_success);
            statusHeadline.setText(peerName != null && !peerName.isEmpty() ? peerName : "Paired Mac");
        }
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(dotColor);
        statusDot.setBackground(dot);

        syncPill.setText(isPaused ? "Paused" : "Active");
        tintPill(
                syncPill,
                getColor(isPaused ? R.color.pp_warning_soft : R.color.pp_accent_soft),
                getColor(isPaused ? R.color.pp_warning : R.color.pp_accent));

        String notifMode = store.isNotificationsEnabled() ? "on" : "off";
        String dndMode = store.isDndSyncEnabled() ? "on" : "off";
        int blocked = forwardSettings.getBlockedCount();
        String appsSummary = blocked == 0 ? "all apps" : (blocked + " blocked");
        statusTextView.setText(
                "This phone: " + store.getDeviceName()
                        + "\nNotifications: " + notifMode + " (" + appsSummary + ")  ·  DND: " + dndMode
                        + "\nLast sync: " + store.getLastSyncText());

        pauseToggleButton.setText(isPaused ? R.string.button_resume : R.string.button_pause);

        homeShortcutsCard.removeAllViews();
        addMenuRow(homeShortcutsCard, "Forwarded apps",
                blocked == 0 ? "All apps are forwarded to Mac" : blocked + " apps muted",
                () -> navigateTo(Page.FORWARDED_APPS), true);
        addMenuRow(homeShortcutsCard, "Send test notification",
                "Verify end-to-end mirroring to your Mac",
                this::postTestNotification, true);
        addMenuRow(homeShortcutsCard, "Features & toggles",
                "Switch notification or DND sync on/off",
                () -> navigateTo(Page.FEATURES), false);

        renderSentLog();
    }

    // MARK: - Settings Root Page

    private void renderSettingsRootPage() {
        LinearLayout menuCard = createCard();
        int blocked = forwardSettings.getBlockedCount();
        addMenuRow(menuCard, "Devices & pairing",
                "Phone name, scan QR code, paste code, unpair",
                () -> navigateTo(Page.DEVICES), true);
        addMenuRow(menuCard, "Notifications",
                blocked == 0 ? "All apps forwarded · test notification" : blocked + " apps muted · test notification",
                () -> navigateTo(Page.NOTIFICATIONS), true);
        addMenuRow(menuCard, "Features",
                "Turn notification mirroring or DND sync on/off",
                () -> navigateTo(Page.FEATURES), true);
        addMenuRow(menuCard, "Permissions & battery",
                "Access grants, HyperOS battery tip, app drawer",
                () -> navigateTo(Page.PERMISSIONS), false);
        subPageContainer.addView(menuCard);

        TextView version = createCaption(getString(R.string.version_label));
        version.setGravity(Gravity.CENTER);
        version.setPadding(0, dp(20), 0, 0);
        subPageContainer.addView(version);
    }

    // MARK: - Devices & Pairing Page

    private void renderDevicesPage() {
        LinearLayout identityCard = createCard();
        identityCard.addView(createSectionTitle("This phone"));

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(10);

        EditText nameInput = createInput(store.getDeviceName(), getString(R.string.hint_device_name));
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        nameRow.addView(nameInput, inputParams);

        Button saveBtn = createTonalButton(getString(R.string.button_save), getColor(R.color.pp_accent));
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44));
        saveParams.leftMargin = dp(8);
        saveBtn.setPadding(dp(16), 0, dp(16), 0);
        saveBtn.setOnClickListener(view -> {
            String newName = nameInput.getText().toString().trim();
            if (!newName.isEmpty()) {
                store.saveDeviceName(newName);
                PingPortListenerService.triggerSendDeviceInfo();
                Toast.makeText(this, "Device name saved", Toast.LENGTH_SHORT).show();
            }
        });
        nameRow.addView(saveBtn, saveParams);
        identityCard.addView(nameRow, rowParams);

        String peerName = store.getPeerName();
        String macText = store.isPaired() && !store.isPairingConfirmed()
                ? getString(R.string.pairing_waiting)
                : store.isPaired()
                ? ("Paired Mac: " + (peerName != null && !peerName.isEmpty() ? peerName : "Connected Mac"))
                : "No Mac paired yet.";
        TextView peerInfo = createCaption(macText);
        peerInfo.setPadding(0, dp(10), 0, 0);
        identityCard.addView(peerInfo);
        addCardToSubPage(identityCard, 0);

        LinearLayout pairCard = createCard();
        pairCard.addView(createSectionTitle("Pair with Mac"));

        Button scanQrBtn = createPrimaryButton(getString(R.string.button_scan_qr));
        LinearLayout.LayoutParams scanParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        scanParams.topMargin = dp(12);
        scanQrBtn.setOnClickListener(view -> startQrScan());
        pairCard.addView(scanQrBtn, scanParams);

        EditText codeInput = createInput("", getString(R.string.hint_pairing_code));
        LinearLayout.LayoutParams codeParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        codeParams.topMargin = dp(10);
        pairCard.addView(codeInput, codeParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = dp(10);

        Button pasteBtn = createTonalButton(getString(R.string.button_paste_clipboard), getColor(R.color.pp_text_primary));
        pasteBtn.setOnClickListener(view -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard != null && clipboard.hasPrimaryClip()) {
                ClipData clip = clipboard.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                    String text = clip.getItemAt(0).getText().toString().trim();
                    codeInput.setText(text);
                    if (text.startsWith("pingport1:") || text.startsWith("ams1:")) {
                        completePairingFromString(text);
                    }
                    return;
                }
            }
            Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
        });
        actions.addView(pasteBtn, new LinearLayout.LayoutParams(0, dp(42), 1f));

        Button pairBtn = createTonalButton(getString(R.string.button_paste_pair), getColor(R.color.pp_accent));
        LinearLayout.LayoutParams pairParams = new LinearLayout.LayoutParams(0, dp(42), 1f);
        pairParams.leftMargin = dp(8);
        pairBtn.setOnClickListener(view -> completePairingFromString(codeInput.getText().toString()));
        actions.addView(pairBtn, pairParams);

        Button unpairBtn = createTonalButton(getString(R.string.button_unpair), getColor(R.color.pp_danger));
        LinearLayout.LayoutParams unpairParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(42));
        unpairParams.leftMargin = dp(8);
        unpairBtn.setPadding(dp(14), 0, dp(14), 0);
        unpairBtn.setOnClickListener(view -> {
            store.clearPairing();
            Toast.makeText(this, "Unpaired", Toast.LENGTH_SHORT).show();
            renderCurrentPage();
        });
        actions.addView(unpairBtn, unpairParams);

        pairCard.addView(actions, actionsParams);
        addCardToSubPage(pairCard, 14);
    }

    // MARK: - Notifications Page

    private void renderNotificationsPage() {
        LinearLayout card = createCard();
        boolean hasListener = isNotificationListenerEnabled();
        if (!hasListener) {
            card.addView(createCaption(
                    "Grant Notification access so Android notifications mirror to your Mac with icons, OTP copy, actions, and inline reply."));
            Button grantBtn = createPrimaryButton("Enable Notification Mirroring");
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
            p.topMargin = dp(12);
            grantBtn.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
            card.addView(grantBtn, p);
        } else {
            int blocked = forwardSettings.getBlockedCount();
            addMenuRow(card, "Forwarded apps",
                    blocked == 0 ? "All apps are forwarded" : blocked + " apps are not forwarded",
                    () -> navigateTo(Page.FORWARDED_APPS), true);

            Button testBtn = createPrimaryButton(getString(R.string.button_send_test));
            LinearLayout.LayoutParams testParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
            testParams.topMargin = dp(12);
            testBtn.setOnClickListener(view -> postTestNotification());
            card.addView(testBtn, testParams);

            TextView note = createCaption(
                    "Posts a local test notification (with a sample OTP code) to confirm mirroring reaches your Mac.");
            note.setPadding(0, dp(8), 0, 0);
            card.addView(note);
        }
        addCardToSubPage(card, 0);
    }

    // MARK: - Forwarded Apps Page (modeled after vmd1/gossip NotificationAppsContent)

    private void renderForwardedAppsPage() {
        LinearLayout card = createCard();
        EditText searchInput = createInput("", getString(R.string.hint_search_apps));
        card.addView(searchInput, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));

        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sumParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sumParams.topMargin = dp(10);

        TextView summaryText = createCaption("Loading apps…");
        summaryRow.addView(summaryText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView allowAllBtn = new TextView(this);
        allowAllBtn.setText(R.string.button_allow_all);
        allowAllBtn.setTextColor(getColor(R.color.pp_accent));
        allowAllBtn.setTextSize(13f);
        allowAllBtn.setTypeface(null, Typeface.BOLD);
        allowAllBtn.setPadding(dp(8), dp(6), dp(4), dp(6));
        summaryRow.addView(allowAllBtn);
        card.addView(summaryRow, sumParams);

        LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        listParams.topMargin = dp(8);
        card.addView(listContainer, listParams);
        addCardToSubPage(card, 0);

        Runnable renderList = () -> {
            if (cachedApps == null) return;
            String query = searchInput.getText().toString().trim().toLowerCase();
            Set<String> blocked = forwardSettings.getBlockedSnapshot();
            int allowedCount = 0;
            List<AppEntry> filtered = new ArrayList<>();
            for (AppEntry entry : cachedApps) {
                if (!blocked.contains(entry.packageName)) {
                    allowedCount++;
                }
                if (query.isEmpty() || entry.label.toLowerCase().contains(query)) {
                    filtered.add(entry);
                }
            }
            summaryText.setText(allowedCount + " of " + cachedApps.size() + " apps forwarded");
            allowAllBtn.setEnabled(!blocked.isEmpty());
            allowAllBtn.setAlpha(blocked.isEmpty() ? 0.4f : 1f);

            listContainer.removeAllViews();
            int primary = getColor(R.color.pp_text_primary);
            int stroke = getColor(R.color.pp_stroke);
            for (int i = 0; i < filtered.size(); i++) {
                AppEntry app = filtered.get(i);
                if (i > 0) {
                    View divider = new View(this);
                    divider.setBackgroundColor(stroke);
                    listContainer.addView(divider, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, 1));
                }
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(8), 0, dp(8));

                ImageView iconView = new ImageView(this);
                if (app.icon != null) {
                    iconView.setImageDrawable(app.icon);
                }
                row.addView(iconView, new LinearLayout.LayoutParams(dp(34), dp(34)));

                TextView label = new TextView(this);
                label.setText(app.label);
                label.setTextColor(primary);
                label.setTextSize(14f);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                labelParams.leftMargin = dp(12);
                labelParams.rightMargin = dp(8);
                row.addView(label, labelParams);

                Switch toggle = new Switch(this);
                toggle.setChecked(!blocked.contains(app.packageName));
                toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
                    forwardSettings.setAllowed(app.packageName, isChecked);
                    PingPortListenerService.triggerSendActiveSnapshot();
                    int remainingBlocked = forwardSettings.getBlockedCount();
                    summaryText.setText((cachedApps.size() - remainingBlocked) + " of " + cachedApps.size() + " apps forwarded");
                    allowAllBtn.setEnabled(remainingBlocked > 0);
                    allowAllBtn.setAlpha(remainingBlocked == 0 ? 0.4f : 1f);
                    Toast.makeText(
                            this,
                            isChecked ? (app.label + " forwarded to Mac") : (app.label + " muted on Mac"),
                            Toast.LENGTH_SHORT).show();
                });
                row.addView(toggle);
                listContainer.addView(row);
            }
        };

        allowAllBtn.setOnClickListener(view -> {
            forwardSettings.allowAll();
            PingPortListenerService.triggerSendActiveSnapshot();
            renderList.run();
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderList.run(); }
        });

        if (cachedApps != null) {
            renderList.run();
        } else {
            appLoaderExecutor.execute(() -> {
                List<AppEntry> loaded = loadLaunchableApps();
                runOnUiThread(() -> {
                    cachedApps = loaded;
                    if (currentPage == Page.FORWARDED_APPS) {
                        renderList.run();
                    }
                });
            });
        }
    }

    private List<AppEntry> loadLaunchableApps() {
        PackageManager pm = getPackageManager();
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(launcherIntent, 0);
        Set<String> seen = new HashSet<>();
        List<AppEntry> entries = new ArrayList<>();
        for (ResolveInfo info : resolved) {
            String pkg = info.activityInfo.packageName;
            if (getPackageName().equals(pkg) || !seen.add(pkg)) {
                continue;
            }
            String label = info.loadLabel(pm).toString();
            Drawable icon;
            try {
                icon = pm.getApplicationIcon(pkg);
            } catch (Exception ignored) {
                icon = null;
            }
            entries.add(new AppEntry(pkg, label, icon));
        }
        Collections.sort(entries, Comparator.comparing(a -> a.label.toLowerCase()));
        return entries;
    }

    // MARK: - Features Page

    private void renderFeaturesPage() {
        LinearLayout card = createCard();
        addSwitchRow(card,
                getString(R.string.switch_notifications_sync),
                "Mirror notifications from this phone to your Mac with icons, OTP copy, actions, and inline reply.",
                store.isNotificationsEnabled(),
                enabled -> {
                    store.setNotificationsEnabled(enabled);
                    if (enabled) {
                        PingPortListenerService.triggerSendActiveSnapshot();
                    }
                    renderCurrentPage();
                },
                true);

        int blocked = forwardSettings.getBlockedCount();
        addMenuRow(card,
                "Choose forwarded apps",
                blocked == 0
                        ? "All apps are forwarded (tap to mute Telegram, WhatsApp, etc.)"
                        : blocked + " app(s) muted on Mac — tap to change",
                () -> navigateTo(Page.FORWARDED_APPS),
                true);

        addSwitchRow(card,
                getString(R.string.switch_dnd_sync),
                "Keep Do Not Disturb matched between this phone and your Mac.",
                store.isDndSyncEnabled(),
                enabled -> {
                    store.setDndSyncEnabled(enabled);
                    if (enabled) {
                        PingPortListenerService.triggerImmediateSync(this, "dnd-enabled");
                    }
                },
                false);
        addCardToSubPage(card, 0);

        TextView note = createCaption(
                "Changes here apply only to this phone. Turning an app off stops its notifications from reaching your Mac immediately — useful for apps you already use on Mac (like Telegram).");
        note.setPadding(dp(4), dp(10), dp(4), 0);
        subPageContainer.addView(note);
    }

    // MARK: - Permissions & Battery Health Page

    private void renderPermissionsPage() {
        LinearLayout permCard = createCard();
        permCard.addView(createSectionTitle("System Access"));

        boolean hasListener = isNotificationListenerEnabled();
        boolean hasPolicy = notificationManager != null && notificationManager.isNotificationPolicyAccessGranted();
        boolean hasPostNotif = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;

        permCard.addView(createCaption(
                "Notification access: " + (hasListener ? "granted" : "missing")
                        + "\nDo Not Disturb access: " + (hasPolicy ? "granted" : "missing")
                        + "\nPost notifications (test button): " + (hasPostNotif ? "granted" : "optional")));

        Button listenerBtn = createTonalButton(getString(R.string.button_grant_listener), getColor(R.color.pp_text_primary));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = dp(12);
        listenerBtn.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        permCard.addView(listenerBtn, lp);

        Button dndBtn = createTonalButton(getString(R.string.button_grant_dnd), getColor(R.color.pp_text_primary));
        LinearLayout.LayoutParams dpParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        dpParams.topMargin = dp(8);
        dndBtn.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
        permCard.addView(dndBtn, dpParams);

        if (!hasPostNotif) {
            Button postBtn = createTonalButton(getString(R.string.button_grant_post_notif), getColor(R.color.pp_accent));
            LinearLayout.LayoutParams postParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
            postParams.topMargin = dp(8);
            postBtn.setOnClickListener(view ->
                    requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQUEST_POST_NOTIFICATIONS));
            permCard.addView(postBtn, postParams);
        }
        addCardToSubPage(permCard, 0);

        LinearLayout batteryCard = createCard();
        batteryCard.addView(createSectionTitle("Keeping PingPort Running"));
        boolean exempt = BackgroundHealth.isBatteryOptimizationExempt(this);
        StringBuilder healthMsg = new StringBuilder(exempt
                ? "Battery optimisation is unrestricted for PingPort, so Android won't put it to sleep."
                : "Android may pause PingPort in the background. Set battery usage to Unrestricted.");
        if (BackgroundHealth.isXiaomiOrPoco()) {
            healthMsg.append("\n\nHyperOS / POCO tip: App info → Battery saver → No restrictions, and enable Autostart so sync stays live after screen-off and reboot.");
        } else if (BackgroundHealth.isSamsung()) {
            healthMsg.append("\n\nSamsung tip: Exclude PingPort from Sleeping apps / Deep sleeping apps.");
        }
        TextView healthText = createCaption(healthMsg.toString());
        healthText.setPadding(0, dp(8), 0, 0);
        batteryCard.addView(healthText);

        Button batteryBtn = createTonalButton(getString(R.string.button_open_battery), getColor(R.color.pp_accent));
        LinearLayout.LayoutParams bParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        bParams.topMargin = dp(12);
        batteryBtn.setOnClickListener(view -> BackgroundHealth.openBatterySettings(this));
        batteryCard.addView(batteryBtn, bParams);
        addCardToSubPage(batteryCard, 14);

        LinearLayout displayCard = createCard();
        addSwitchRow(displayCard,
                getString(R.string.switch_app_drawer),
                "Hide to use PingPort only from the Quick Settings tile.",
                isLauncherAliasEnabled(),
                this::setLauncherAliasEnabled,
                false);
        addCardToSubPage(displayCard, 14);
    }

    // MARK: - Actions

    private void postTestNotification() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQUEST_POST_NOTIFICATIONS);
            Toast.makeText(this, "Allow notifications, then tap Send Test Notification again.", Toast.LENGTH_LONG).show();
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                PingPortListenerService.TEST_CHANNEL_ID,
                "Test notifications",
                NotificationManager.IMPORTANCE_DEFAULT);
        notificationManager.createNotificationChannel(channel);
        android.app.Notification notification = new android.app.Notification.Builder(
                this, PingPortListenerService.TEST_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("PingPort test notification")
                .setContentText("Your verification code is 482910 — mirroring works!")
                .setAutoCancel(true)
                .build();
        notificationManager.notify(PingPortListenerService.TEST_NOTIFICATION_ID, notification);
        Toast.makeText(this, "Test notification posted", Toast.LENGTH_SHORT).show();
    }

    private void promptForMissingPermissionsOnce() {
        if (permissionPromptShownThisSession) return;
        boolean hasPolicy = notificationManager != null && notificationManager.isNotificationPolicyAccessGranted();
        boolean hasListener = isNotificationListenerEnabled();
        if (hasListener && hasPolicy) return;
        permissionPromptShownThisSession = true;

        String message = !hasListener
                ? "PingPort needs Notification access to mirror notifications to your Mac and keep Do Not Disturb in sync. (On Android 14+/HyperOS this also enables Modes/DND access automatically.)"
                : "PingPort needs Do Not Disturb access to switch DND when your Mac changes Focus.";
        Intent targetIntent = !hasListener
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
        return enabled != null && enabled.contains(getPackageName() + "/");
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
                        if (value != null) completePairingFromString(value);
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
            PingPortListenerService.triggerImmediateSync(this, "pair");
            PingPortListenerService.triggerSendDeviceInfo();
            PingPortListenerService.triggerSendActiveSnapshot();
            Toast.makeText(this, "Pairing saved; connecting to Mac", Toast.LENGTH_SHORT).show();
            backStack.clear();
            currentPage = Page.HOME;
            renderCurrentPage();
        } catch (ProtocolException exception) {
            Toast.makeText(this, "Invalid pairing code", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isLauncherAliasEnabled() {
        ComponentName alias = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
        return getPackageManager().getComponentEnabledSetting(alias)
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private void setLauncherAliasEnabled(boolean enabled) {
        ComponentName alias = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
        getPackageManager().setComponentEnabledSetting(
                alias,
                enabled
                        ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }

    // MARK: - View Builders

    private LinearLayout createCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        return card;
    }

    private void addCardToSubPage(LinearLayout card, int topMarginDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(topMarginDp);
        subPageContainer.addView(card, params);
    }

    private TextView createSectionTitle(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(getColor(R.color.pp_text_primary));
        view.setTextSize(15f);
        view.setTypeface(null, Typeface.BOLD);
        return view;
    }

    private TextView createCaption(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(getColor(R.color.pp_text_secondary));
        view.setTextSize(12.5f);
        view.setLineSpacing(0f, 1.3f);
        return view;
    }

    private EditText createInput(String value, String hint) {
        EditText input = new EditText(this);
        input.setBackgroundResource(R.drawable.bg_input);
        input.setText(value);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setPadding(dp(12), 0, dp(12), 0);
        input.setTextColor(getColor(R.color.pp_text_primary));
        input.setHintTextColor(getColor(R.color.pp_text_secondary));
        input.setTextSize(14f);
        return input;
    }

    private Button createPrimaryButton(String text) {
        Button button = new Button(this);
        button.setBackgroundResource(R.drawable.bg_button_primary);
        button.setStateListAnimator(null);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextColor(0xFFFFFFFF);
        button.setTextSize(14f);
        button.setTypeface(null, Typeface.BOLD);
        return button;
    }

    private Button createTonalButton(String text, int textColor) {
        Button button = new Button(this);
        button.setBackgroundResource(R.drawable.bg_button_tonal);
        button.setStateListAnimator(null);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextColor(textColor);
        button.setTextSize(13.5f);
        return button;
    }

    private void addMenuRow(
            LinearLayout parent,
            String title,
            String subtitle,
            Runnable onClick,
            boolean showDivider) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));
        row.setOnClickListener(view -> onClick.run());

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(getColor(R.color.pp_text_primary));
        titleView.setTextSize(14.5f);
        titleView.setTypeface(null, Typeface.BOLD);
        textCol.addView(titleView);

        TextView subView = new TextView(this);
        subView.setText(subtitle);
        subView.setTextColor(getColor(R.color.pp_text_secondary));
        subView.setTextSize(12f);
        subView.setPadding(0, dp(2), 0, 0);
        textCol.addView(subView);

        TextView chevron = new TextView(this);
        chevron.setText("›");
        chevron.setTextColor(getColor(R.color.pp_text_secondary));
        chevron.setTextSize(22f);
        chevron.setPadding(dp(10), 0, dp(2), 0);

        row.addView(textCol);
        row.addView(chevron);
        parent.addView(row);

        if (showDivider) {
            View divider = new View(this);
            divider.setBackgroundColor(getColor(R.color.pp_stroke));
            parent.addView(divider, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1));
        }
    }

    private interface BoolConsumer {
        void accept(boolean value);
    }

    private void addSwitchRow(
            LinearLayout parent,
            String title,
            String subtitle,
            boolean checked,
            BoolConsumer onChanged,
            boolean showDivider) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        colParams.rightMargin = dp(10);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(getColor(R.color.pp_text_primary));
        titleView.setTextSize(14.5f);
        titleView.setTypeface(null, Typeface.BOLD);
        textCol.addView(titleView);

        TextView subView = new TextView(this);
        subView.setText(subtitle);
        subView.setTextColor(getColor(R.color.pp_text_secondary));
        subView.setTextSize(12f);
        subView.setPadding(0, dp(2), 0, 0);
        textCol.addView(subView);

        Switch toggle = new Switch(this);
        toggle.setChecked(checked);
        toggle.setOnCheckedChangeListener((buttonView, isChecked) -> onChanged.accept(isChecked));

        row.addView(textCol, colParams);
        row.addView(toggle);
        parent.addView(row);

        if (showDivider) {
            View divider = new View(this);
            divider.setBackgroundColor(getColor(R.color.pp_stroke));
            parent.addView(divider, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1));
        }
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
