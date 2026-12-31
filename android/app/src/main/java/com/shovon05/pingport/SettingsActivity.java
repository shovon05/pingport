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
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsetsController;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import com.shovon05.pingport.notifications.BackgroundHealth;
import com.shovon05.pingport.notifications.NotificationForwardSettings;
import com.shovon05.pingport.protocol.PairingString;
import com.shovon05.pingport.protocol.ProtocolException;
import com.shovon05.pingport.storage.SyncPreferencesStore;
import com.shovon05.pingport.update.UpdateChecker;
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
 * Calm, wallpaper-adaptive Material You (Material 3) multi-page Android UI with smooth
 * emphasized-decelerate transitions, Android 14+ predictive back support, and subtle haptics.
 * Pure native Views (zero Compose/DI overhead, minimal APK & battery footprint).
 */
public class SettingsActivity extends Activity {
    private static final String LAUNCHER_ALIAS_CLASS = "com.shovon05.pingport.LauncherAlias";
    private static final int MAX_PAIRING_INPUT_LENGTH = 512;
    private static final int REQUEST_POST_NOTIFICATIONS = 401;
    private static final int REQUEST_CAMERA_PERMISSION = 402;
    private static final String CURRENT_VERSION = "1.4.2";

    private static final PathInterpolator EMPHASIZED_DECEL = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    private static final long NAV_ANIM_DURATION_MS = 260L;
    private static final long ENTRY_ANIM_DURATION_MS = 280L;

    private enum Page {
        HOME,
        SETTINGS,
        DEVICES,
        NOTIFICATIONS,
        FORWARDED_APPS,
        FEATURES,
        PERMISSIONS,
        ABOUT
    }

    private static final class AppEntry {
        final String packageName;
        final String label;
        final Drawable icon;
        final boolean isSocialCategory;

        AppEntry(String packageName, String label, Drawable icon, boolean isSocialCategory) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
            this.isSocialCategory = isSocialCategory;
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
    private LinearLayout updateBanner;
    private TextView updateBannerTitle;
    private Button updateBannerButton;
    private LinearLayout warningBanner;
    private TextView warningBannerText;
    private View statusDot;
    private TextView statusHeadline;
    private TextView syncPill;
    private TextView statusTextView;
    private Button pauseToggleButton;
    private LinearLayout homeSummaryCard;
    private TextView homeFooterMeta;

    private final Deque<Page> backStack = new ArrayDeque<>();
    private Page currentPage = Page.HOME;
    private boolean permissionPromptShownThisSession;
    private boolean hasPlayedEntryAnimation;
    private boolean isEditingDeviceName;
    private String expandedAppPackage;
    private final Set<String> showAllTypesPackages = new HashSet<>();
    private List<AppEntry> cachedApps;
    private UpdateChecker.UpdateInfo availableUpdate;
    private OnBackInvokedCallback predictiveBackCallback;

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
        applySystemBarAppearance();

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
        updateBanner = findViewById(R.id.updateBanner);
        updateBannerTitle = findViewById(R.id.updateBannerTitle);
        updateBannerButton = findViewById(R.id.updateBannerButton);
        warningBanner = findViewById(R.id.warningBanner);
        warningBannerText = findViewById(R.id.warningBannerText);
        statusDot = findViewById(R.id.statusDot);
        statusHeadline = findViewById(R.id.statusHeadline);
        syncPill = findViewById(R.id.syncPill);
        statusTextView = findViewById(R.id.statusTextView);
        pauseToggleButton = findViewById(R.id.pauseToggleButton);
        homeSummaryCard = findViewById(R.id.homeSummaryCard);
        homeFooterMeta = findViewById(R.id.homeFooterMeta);

        findViewById(R.id.backButton).setOnClickListener(view -> {
            hapticTick(view);
            navigateBack();
        });
        findViewById(R.id.openSettingsButton).setOnClickListener(view -> {
            hapticTick(view);
            navigateTo(Page.SETTINGS);
        });
        findViewById(R.id.warningBannerButton).setOnClickListener(view -> {
            hapticTick(view);
            navigateTo(Page.PERMISSIONS);
        });
        findViewById(R.id.homeGithubLink).setOnClickListener(view -> {
            hapticTick(view);
            openUrl(UpdateChecker.REPOSITORY_URL);
        });
        findViewById(R.id.homeCheckUpdateLink).setOnClickListener(view -> {
            hapticTick(view);
            checkUpdates(true);
        });
        updateBannerButton.setOnClickListener(view -> {
            hapticTick(view);
            if (availableUpdate != null) {
                openUrl(availableUpdate.downloadUrl);
            }
        });

        pauseToggleButton.setOnClickListener(view -> {
            hapticPress(view);
            boolean nextPaused = !store.isPaused();
            store.setPaused(nextPaused);
            if (!nextPaused) {
                PingPortListenerService.triggerImmediateSync(this, "resume");
                PingPortListenerService.triggerSendActiveSnapshot();
            }
            refreshHome();
        });

        syncPredictiveBackCallback();
        checkUpdates(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        store.registerChangeListener(storeListener);
        renderCurrentPage(NavDirection.NONE);
        if (!hasPlayedEntryAnimation && currentPage == Page.HOME) {
            hasPlayedEntryAnimation = true;
            animateHomeEntry();
        }
        promptForMissingPermissionsOnce();
    }

    @Override
    protected void onPause() {
        store.unregisterChangeListener(storeListener);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterPredictiveBackCallback();
        if (appLoaderExecutor != null) {
            appLoaderExecutor.shutdownNow();
        }
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && Intent.ACTION_MAIN.equals(intent.getAction())) {
            backStack.clear();
            isEditingDeviceName = false;
            currentPage = Page.HOME;
            syncPredictiveBackCallback();
            renderCurrentPage(NavDirection.NONE);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (!backStack.isEmpty()) {
            navigateBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        IntentResult result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (result != null) {
            if (result.getContents() != null) {
                hapticPress(pageScrollView);
                completePairingFromString(result.getContents());
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchInAppQrScanner();
            } else {
                Toast.makeText(
                        this,
                        "Camera permission denied — tap Paste code instead.",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    private enum NavDirection {
        NONE,
        FORWARD,
        BACK
    }

    private void applySystemBarAppearance() {
        int bg = getColor(R.color.pp_background);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        boolean isNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(isNight ? 0 : mask, mask);
            }
        } else if (!isNight) {
            View decor = getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private void syncPredictiveBackCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        boolean needsCallback = !backStack.isEmpty();
        if (needsCallback && predictiveBackCallback == null) {
            predictiveBackCallback = this::navigateBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, predictiveBackCallback);
        } else if (!needsCallback && predictiveBackCallback != null) {
            unregisterPredictiveBackCallback();
        }
    }

    private void unregisterPredictiveBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && predictiveBackCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(predictiveBackCallback);
            predictiveBackCallback = null;
        }
    }

    private void animateHomeEntry() {
        homePage.animate().cancel();
        homePage.setAlpha(0f);
        homePage.setTranslationY(dp(16));
        homePage.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(ENTRY_ANIM_DURATION_MS)
                .setInterpolator(EMPHASIZED_DECEL)
                .withLayer()
                .start();
    }

    private void animateTransition(View target, NavDirection direction) {
        if (direction == NavDirection.NONE) {
            target.setAlpha(1f);
            target.setTranslationX(0f);
            return;
        }
        float offset = direction == NavDirection.FORWARD ? dp(36) : -dp(28);
        target.animate().cancel();
        target.setAlpha(0f);
        target.setTranslationX(offset);
        target.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(NAV_ANIM_DURATION_MS)
                .setInterpolator(EMPHASIZED_DECEL)
                .withLayer()
                .start();
    }

    private void hapticTick(View view) {
        if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    private void hapticPress(View view) {
        if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    private void navigateTo(Page page) {
        if (page == currentPage) return;
        backStack.push(currentPage);
        currentPage = page;
        syncPredictiveBackCallback();
        renderCurrentPage(NavDirection.FORWARD);
    }

    private void navigateBack() {
        isEditingDeviceName = false;
        currentPage = backStack.isEmpty() ? Page.HOME : backStack.pop();
        syncPredictiveBackCallback();
        renderCurrentPage(NavDirection.BACK);
    }

    private void renderCurrentPage(NavDirection direction) {
        pageScrollView.scrollTo(0, 0);
        if (currentPage == Page.HOME) {
            subPageHeader.setVisibility(View.GONE);
            subPageContainer.setVisibility(View.GONE);
            homePage.setVisibility(View.VISIBLE);
            refreshHome();
            animateTransition(homePage, direction);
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
            case ABOUT:
                subPageTitle.setText("About & Updates");
                renderAboutPage();
                break;
            default:
                break;
        }
        animateTransition(subPageContainer, direction);
        animateTransition(subPageHeader, direction);
    }

    // MARK: - Home Page

    private void refreshHome() {
        boolean isPaired = store.isPaired();
        boolean isPaused = store.isPaused();
        boolean hasListener = isNotificationListenerEnabled();
        boolean hasPolicy = notificationManager != null && notificationManager.isNotificationPolicyAccessGranted();
        boolean isWaiting = isPaired && !store.isPairingConfirmed();
        String peerName = store.getPeerName();
        String myName = store.getDeviceName();

        if (isWaiting) {
            headerSubtitle.setText(R.string.pairing_waiting_hint);
        } else if (isPaired && peerName != null && !peerName.isEmpty()) {
            headerSubtitle.setText("Synced with " + peerName);
        } else if (isPaired) {
            headerSubtitle.setText("Synced with Mac");
        } else {
            headerSubtitle.setText(R.string.heading_subtitle);
        }

        if (availableUpdate != null) {
            updateBanner.setVisibility(View.VISIBLE);
            updateBannerTitle.setText("PingPort " + availableUpdate.version + " available");
        } else {
            updateBanner.setVisibility(View.GONE);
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
        if (!isPaired || isWaiting) {
            dotColor = getColor(R.color.pp_warning);
            statusHeadline.setText(isWaiting ? getString(R.string.pairing_waiting) : "Not paired");
        } else if (isPaused) {
            dotColor = getColor(R.color.pp_warning);
            statusHeadline.setText("Sync paused");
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

        statusTextView.setText(
                "This phone: " + myName
                        + "\nNotifications: " + (store.isNotificationsEnabled() ? "On" : "Off")
                        + "  ·  DND: " + (store.isDndSyncEnabled() ? "On" : "Off")
                        + "\nLast sync: " + store.getLastSyncText());

        pauseToggleButton.setText(isPaused ? R.string.button_resume : R.string.button_pause);

        homeSummaryCard.removeAllViews();
        addMenuRow(
                homeSummaryCard,
                isPaired ? "Manage pairing & Mac" : "Pair with your Mac",
                isPaired ? "Rename phone, scan QR, or unpair" : "Scan QR code or paste pairing code",
                () -> navigateTo(Page.DEVICES),
                true);
        int blocked = forwardSettings.getBlockedCount();
        int customTypes = forwardSettings.getCustomizedTypeAppCount();
        String notifSub;
        if (blocked == 0 && customTypes == 0) {
            notifSub = "All apps forwarded · tap to customize";
        } else {
            notifSub = blocked + " muted · " + customTypes + " customized";
        }
        addMenuRow(
                homeSummaryCard,
                "Notifications",
                notifSub,
                () -> navigateTo(Page.NOTIFICATIONS),
                false);

        homeFooterMeta.setText(myName + " · " + getString(R.string.version_label));
    }

    // MARK: - Settings Root Page

    private void renderSettingsRootPage() {
        LinearLayout menuCard = createCard();
        int blocked = forwardSettings.getBlockedCount();
        int customTypes = forwardSettings.getCustomizedTypeAppCount();
        addMenuRow(menuCard, "Devices & pairing",
                "Phone name, scan QR code, paste code, unpair",
                () -> navigateTo(Page.DEVICES), true);
        addMenuRow(menuCard, "Notifications",
                (blocked == 0 && customTypes == 0)
                        ? "Per-app & type filter · test notification"
                        : blocked + " muted · " + customTypes + " custom",
                () -> navigateTo(Page.NOTIFICATIONS), true);
        addMenuRow(menuCard, "Features",
                "Notification mirroring & Do Not Disturb toggles",
                () -> navigateTo(Page.FEATURES), true);
        addMenuRow(menuCard, "Permissions & battery",
                "Access grants, HyperOS tip, app drawer icon",
                () -> navigateTo(Page.PERMISSIONS), true);
        addMenuRow(menuCard, "About & updates",
                "Version " + CURRENT_VERSION + " · GitHub · check updates",
                () -> navigateTo(Page.ABOUT), false);
        subPageContainer.addView(menuCard);
    }

    // MARK: - Devices & Pairing Page

    private void renderDevicesPage() {
        LinearLayout identityCard = createCard();
        identityCard.addView(createSectionTitle("This phone"));

        if (isEditingDeviceName) {
            EditText nameInput = createInput(store.getDeviceName(), getString(R.string.hint_device_name));
            LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
            inputParams.topMargin = dp(10);
            identityCard.addView(nameInput, inputParams);

            // Clean second-row actions: Cancel on left, Save on right.
            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams btnRowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            btnRowParams.topMargin = dp(10);

            Button cancelBtn = createTonalButton(getString(R.string.button_cancel), getColor(R.color.pp_text_primary));
            cancelBtn.setOnClickListener(view -> {
                hapticTick(view);
                isEditingDeviceName = false;
                renderCurrentPage(NavDirection.NONE);
            });
            LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(0, dp(42), 1f);
            cancelParams.rightMargin = dp(6);
            btnRow.addView(cancelBtn, cancelParams);

            Button saveBtn = createPrimaryButton(getString(R.string.button_save));
            saveBtn.setOnClickListener(view -> {
                hapticPress(view);
                String newName = nameInput.getText().toString().trim();
                if (!newName.isEmpty()) {
                    store.saveDeviceName(newName);
                    PingPortListenerService.triggerSendDeviceInfo();
                    Toast.makeText(this, "Device name saved", Toast.LENGTH_SHORT).show();
                }
                isEditingDeviceName = false;
                renderCurrentPage(NavDirection.NONE);
            });
            LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(0, dp(42), 1f);
            saveParams.leftMargin = dp(6);
            btnRow.addView(saveBtn, saveParams);

            identityCard.addView(btnRow, btnRowParams);
        } else {
            LinearLayout displayRow = new LinearLayout(this);
            displayRow.setOrientation(LinearLayout.HORIZONTAL);
            displayRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = dp(8);

            TextView nameView = new TextView(this);
            nameView.setText(store.getDeviceName());
            nameView.setTextColor(getColor(R.color.pp_text_primary));
            nameView.setTextSize(16f);
            nameView.setTypeface(null, Typeface.BOLD);
            displayRow.addView(nameView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView editBtn = new TextView(this);
            editBtn.setText("✎ Edit");
            editBtn.setTextColor(getColor(R.color.pp_accent));
            editBtn.setTextSize(13.5f);
            editBtn.setTypeface(null, Typeface.BOLD);
            editBtn.setBackgroundResource(R.drawable.bg_button_tonal);
            editBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
            editBtn.setOnClickListener(view -> {
                hapticTick(view);
                isEditingDeviceName = true;
                renderCurrentPage(NavDirection.NONE);
            });
            displayRow.addView(editBtn);
            identityCard.addView(displayRow, rowParams);
        }

        View divider = new View(this);
        divider.setBackgroundColor(getColor(R.color.pp_stroke));
        LinearLayout.LayoutParams divParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        divParams.topMargin = dp(14);
        divParams.bottomMargin = dp(12);
        identityCard.addView(divider, divParams);

        String peerName = store.getPeerName();
        String macText = store.isPaired() && !store.isPairingConfirmed()
                ? getString(R.string.pairing_waiting)
                : store.isPaired()
                ? ("Paired Mac: " + (peerName != null && !peerName.isEmpty() ? peerName : "Connected Mac"))
                : "No Mac paired yet.";
        identityCard.addView(createCaption(macText));
        addCardToSubPage(identityCard, 0);

        LinearLayout pairCard = createCard();
        pairCard.addView(createSectionTitle(store.isPaired() ? "Pair a new Mac" : "Pair with Mac"));
        TextView guide = createCaption(
                "1. On your Mac, open PingPort → Status → Pair a new device.\n2. Scan the QR code inside PingPort or paste the pingport1: code.");
        guide.setPadding(0, dp(6), 0, 0);
        pairCard.addView(guide);

        Button scanQrBtn = createPrimaryButton(getString(R.string.button_scan_qr));
        LinearLayout.LayoutParams scanParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        scanParams.topMargin = dp(14);
        scanQrBtn.setOnClickListener(view -> {
            hapticPress(view);
            startQrScan();
        });
        pairCard.addView(scanQrBtn, scanParams);

        EditText codeInput = createInput("", getString(R.string.hint_pairing_code));
        LinearLayout.LayoutParams codeParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        codeParams.topMargin = dp(12);
        pairCard.addView(codeInput, codeParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = dp(10);

        Button pasteBtn = createTonalButton(getString(R.string.button_paste_clipboard), getColor(R.color.pp_text_primary));
        pasteBtn.setOnClickListener(view -> {
            hapticTick(view);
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
        LinearLayout.LayoutParams pasteParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pasteParams.rightMargin = dp(6);
        actions.addView(pasteBtn, pasteParams);

        Button pairBtn = createTonalButton(getString(R.string.button_paste_pair), getColor(R.color.pp_accent));
        pairBtn.setTypeface(null, Typeface.BOLD);
        pairBtn.setOnClickListener(view -> {
            hapticPress(view);
            completePairingFromString(codeInput.getText().toString());
        });
        LinearLayout.LayoutParams pairParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pairParams.leftMargin = dp(6);
        actions.addView(pairBtn, pairParams);
        pairCard.addView(actions, actionsParams);

        if (store.isPaired()) {
            Button unpairBtn = createDangerButton(getString(R.string.button_unpair));
            LinearLayout.LayoutParams unpairParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
            unpairParams.topMargin = dp(12);
            unpairBtn.setOnClickListener(view -> {
                hapticPress(view);
                store.clearPairing();
                Toast.makeText(this, "Unpaired", Toast.LENGTH_SHORT).show();
                renderCurrentPage(NavDirection.NONE);
            });
            pairCard.addView(unpairBtn, unpairParams);
        }

        addCardToSubPage(pairCard, 14);
    }

    // MARK: - Notifications Page (Canonical home for Forwarded Apps + Test Notification)

    private void renderNotificationsPage() {
        LinearLayout card = createCard();
        boolean hasListener = isNotificationListenerEnabled();
        if (!hasListener) {
            card.addView(createCaption(
                    "Grant Notification access so notifications mirror to your Mac with icons, OTP copy, Reply, Mark as read, Mute, and incoming call Hang Up / Silence Ring."));
            Button grantBtn = createPrimaryButton("Enable Notification Mirroring");
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
            p.topMargin = dp(12);
            grantBtn.setOnClickListener(view -> {
                hapticPress(view);
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            });
            card.addView(grantBtn, p);
        } else {
            int blocked = forwardSettings.getBlockedCount();
            int customTypes = forwardSettings.getCustomizedTypeAppCount();
            String sub = (blocked == 0 && customTypes == 0)
                    ? "All apps & types forwarded (tap to filter)"
                    : blocked + " app(s) muted · " + customTypes + " custom type filter(s)";
            addMenuRow(card, "Forwarded apps", sub, () -> navigateTo(Page.FORWARDED_APPS), true);

            Button testBtn = createPrimaryButton(getString(R.string.button_send_test));
            LinearLayout.LayoutParams testParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
            testParams.topMargin = dp(14);
            testBtn.setOnClickListener(view -> {
                hapticPress(view);
                postTestNotification();
            });
            card.addView(testBtn, testParams);

            TextView note = createCaption("Posts a simple local test banner to confirm your Mac receives notifications.");
            note.setPadding(0, dp(8), 0, 0);
            card.addView(note);
        }
        addCardToSubPage(card, 0);
    }

    // MARK: - Forwarded Apps Page (Smart per-app notification type suggestions)

    private void renderForwardedAppsPage() {
        TextView tip = createCaption(
                "Turn off an entire app (e.g. Telegram) or tap any row to customize only the notification types that app uses.");
        tip.setPadding(dp(2), 0, dp(2), dp(10));
        subPageContainer.addView(tip);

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

        Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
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
            boolean anyCustom = !blocked.isEmpty() || forwardSettings.getCustomizedTypeAppCount() > 0;
            allowAllBtn.setEnabled(anyCustom);
            allowAllBtn.setAlpha(anyCustom ? 1f : 0.4f);

            listContainer.removeAllViews();
            int primary = getColor(R.color.pp_text_primary);
            int secondary = getColor(R.color.pp_text_secondary);
            int accent = getColor(R.color.pp_accent);
            int stroke = getColor(R.color.pp_stroke);

            for (int i = 0; i < filtered.size(); i++) {
                AppEntry app = filtered.get(i);
                if (i > 0) {
                    View divider = new View(this);
                    divider.setBackgroundColor(stroke);
                    listContainer.addView(divider, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, 1));
                }

                boolean appAllowed = !blocked.contains(app.packageName);
                Set<String> blockedTypes = forwardSettings.getBlockedTypes(app.packageName);
                boolean isExpanded = app.packageName.equals(expandedAppPackage);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.bg_row_ripple);
                row.setPadding(dp(4), dp(10), dp(4), dp(10));
                row.setOnClickListener(view -> {
                    hapticTick(view);
                    expandedAppPackage = isExpanded ? null : app.packageName;
                    renderRef[0].run();
                });

                ImageView iconView = new ImageView(this);
                if (app.icon != null) {
                    iconView.setImageDrawable(app.icon);
                }
                row.addView(iconView, new LinearLayout.LayoutParams(dp(36), dp(36)));

                LinearLayout textCol = new LinearLayout(this);
                textCol.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                labelParams.leftMargin = dp(12);
                labelParams.rightMargin = dp(8);

                TextView label = new TextView(this);
                label.setText(app.label);
                label.setTextColor(primary);
                label.setTextSize(14.5f);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                textCol.addView(label);

                TextView meta = new TextView(this);
                meta.setText(buildAppFilterSummary(appAllowed, blockedTypes, isExpanded));
                meta.setTextColor(secondary);
                meta.setTextSize(11.5f);
                meta.setSingleLine(true);
                textCol.addView(meta);
                row.addView(textCol, labelParams);

                Switch toggle = new Switch(this);
                toggle.setChecked(appAllowed);
                toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
                    hapticTick(buttonView);
                    forwardSettings.setAllowed(app.packageName, isChecked);
                    PingPortListenerService.triggerSendActiveSnapshot();
                    Toast.makeText(
                            this,
                            isChecked ? (app.label + " forwarded to Mac") : (app.label + " muted on Mac"),
                            Toast.LENGTH_SHORT).show();
                    renderRef[0].run();
                });
                row.addView(toggle);
                listContainer.addView(row);

                if (isExpanded && appAllowed) {
                    LinearLayout typesBox = new LinearLayout(this);
                    typesBox.setOrientation(LinearLayout.VERTICAL);
                    GradientDrawable boxBg = new GradientDrawable();
                    boxBg.setCornerRadius(dp(16));
                    boxBg.setColor(getColor(R.color.pp_surface_subtle));
                    typesBox.setBackground(boxBg);
                    typesBox.setPadding(dp(14), dp(8), dp(14), dp(8));
                    LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    boxParams.bottomMargin = dp(10);

                    Set<String> seenTypes = forwardSettings.getSeenTypes(app.packageName);
                    List<String> suggested = NotificationForwardSettings.suggestTypesForApp(
                            app.packageName, app.label, app.isSocialCategory, seenTypes, blockedTypes);
                    boolean showAll = showAllTypesPackages.contains(app.packageName);
                    String[] displayedTypes = showAll
                            ? NotificationForwardSettings.ALL_TYPES
                            : suggested.toArray(new String[0]);

                    for (String typeKey : displayedTypes) {
                        LinearLayout tRow = new LinearLayout(this);
                        tRow.setOrientation(LinearLayout.HORIZONTAL);
                        tRow.setGravity(Gravity.CENTER_VERTICAL);
                        tRow.setPadding(0, dp(5), 0, dp(5));

                        TextView tLabel = new TextView(this);
                        tLabel.setText(NotificationForwardSettings.typeLabel(typeKey));
                        tLabel.setTextColor(primary);
                        tLabel.setTextSize(13f);
                        tRow.addView(tLabel, new LinearLayout.LayoutParams(
                                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                        Switch tSwitch = new Switch(this);
                        tSwitch.setChecked(!blockedTypes.contains(typeKey));
                        tSwitch.setOnCheckedChangeListener((btn, checked) -> {
                            hapticTick(btn);
                            forwardSettings.setTypeAllowed(app.packageName, typeKey, checked);
                            PingPortListenerService.triggerSendActiveSnapshot();
                            meta.setText(buildAppFilterSummary(
                                    true, forwardSettings.getBlockedTypes(app.packageName), true));
                        });
                        tRow.addView(tSwitch);
                        typesBox.addView(tRow);
                    }

                    if (!showAll && suggested.size() < NotificationForwardSettings.ALL_TYPES.length) {
                        TextView showAllLink = new TextView(this);
                        showAllLink.setText("Show all 4 types");
                        showAllLink.setTextColor(accent);
                        showAllLink.setTextSize(12f);
                        showAllLink.setTypeface(null, Typeface.BOLD);
                        showAllLink.setPadding(0, dp(6), 0, dp(2));
                        showAllLink.setOnClickListener(view -> {
                            hapticTick(view);
                            showAllTypesPackages.add(app.packageName);
                            renderRef[0].run();
                        });
                        typesBox.addView(showAllLink);
                    }

                    listContainer.addView(typesBox, boxParams);
                }
            }
        };

        allowAllBtn.setOnClickListener(view -> {
            hapticPress(view);
            forwardSettings.allowAll();
            PingPortListenerService.triggerSendActiveSnapshot();
            renderRef[0].run();
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderRef[0].run(); }
        });

        if (cachedApps != null) {
            renderRef[0].run();
        } else {
            appLoaderExecutor.execute(() -> {
                List<AppEntry> loaded = loadLaunchableApps();
                runOnUiThread(() -> {
                    cachedApps = loaded;
                    if (currentPage == Page.FORWARDED_APPS) {
                        renderRef[0].run();
                    }
                });
            });
        }
    }

    private String buildAppFilterSummary(boolean appAllowed, Set<String> blockedTypes, boolean isExpanded) {
        if (!appAllowed) {
            return "Muted — won't reach Mac";
        }
        if (blockedTypes.isEmpty()) {
            return isExpanded ? "All shown types allowed" : "Tap to customize";
        }
        StringBuilder sb = new StringBuilder("Muted: ");
        boolean first = true;
        for (String typeKey : NotificationForwardSettings.ALL_TYPES) {
            if (blockedTypes.contains(typeKey)) {
                if (!first) sb.append(", ");
                sb.append(NotificationForwardSettings.shortTypeLabel(typeKey));
                first = false;
            }
        }
        return sb.toString();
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
            boolean isSocial = false;
            if (info.activityInfo.applicationInfo != null) {
                isSocial = info.activityInfo.applicationInfo.category == ApplicationInfo.CATEGORY_SOCIAL;
            }
            Drawable icon;
            try {
                icon = pm.getApplicationIcon(pkg);
            } catch (Exception ignored) {
                icon = null;
            }
            entries.add(new AppEntry(pkg, label, icon, isSocial));
        }
        Collections.sort(entries, Comparator.comparing(a -> a.label.toLowerCase()));
        return entries;
    }

    // MARK: - Features Page

    private void renderFeaturesPage() {
        LinearLayout card = createCard();
        addSwitchRow(card,
                getString(R.string.switch_notifications_sync),
                "Mirrors notifications to your Mac with icons, OTP copy, Reply, Mark as read, Mute, and incoming call Hang Up / Silence Ring.",
                store.isNotificationsEnabled(),
                enabled -> {
                    store.setNotificationsEnabled(enabled);
                    if (enabled) {
                        PingPortListenerService.triggerSendActiveSnapshot();
                    }
                },
                true);

        addSwitchRow(card,
                getString(R.string.switch_dnd_sync),
                "Keeps Do Not Disturb matched both ways using logical versioning (tie = DND on) with echo cooldown so toggles never loop.",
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
                "To mute specific apps or notification types, open Settings → Notifications → Forwarded apps.");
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

        addStatusRow(permCard, "Notification access", hasListener ? "Granted" : "Missing", hasListener, true);
        addStatusRow(permCard, "Do Not Disturb access", hasPolicy ? "Granted" : "Missing", hasPolicy, true);
        addStatusRow(permCard, "Post notifications (test)", hasPostNotif ? "Granted" : "Optional", hasPostNotif, false);

        Button listenerBtn = createTonalButton(getString(R.string.button_grant_listener), getColor(R.color.pp_text_primary));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = dp(12);
        listenerBtn.setOnClickListener(view -> {
            hapticTick(view);
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        });
        permCard.addView(listenerBtn, lp);

        Button dndBtn = createTonalButton(getString(R.string.button_grant_dnd), getColor(R.color.pp_text_primary));
        LinearLayout.LayoutParams dpParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        dpParams.topMargin = dp(8);
        dndBtn.setOnClickListener(view -> {
            hapticTick(view);
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
        });
        permCard.addView(dndBtn, dpParams);

        if (!hasPostNotif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Button postBtn = createTonalButton(getString(R.string.button_grant_post_notif), getColor(R.color.pp_accent));
            LinearLayout.LayoutParams postParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
            postParams.topMargin = dp(8);
            postBtn.setOnClickListener(view -> {
                hapticTick(view);
                requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQUEST_POST_NOTIFICATIONS);
            });
            permCard.addView(postBtn, postParams);
        }
        addCardToSubPage(permCard, 0);

        LinearLayout batteryCard = createCard();
        batteryCard.addView(createSectionTitle("Background Reliability"));
        boolean exempt = BackgroundHealth.isBatteryOptimizationExempt(this);
        StringBuilder healthMsg = new StringBuilder(exempt
                ? "Battery optimisation is unrestricted for PingPort."
                : "Android may pause PingPort in the background. Set battery usage to Unrestricted.");
        if (BackgroundHealth.isXiaomiOrPoco()) {
            healthMsg.append("\n\nHyperOS / POCO (required for screen-off sync):\n1. App info → Battery saver → No restrictions\n2. App info → Autostart → ON\n3. Lock PingPort in Recents if HyperOS kills background sockets");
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
        batteryBtn.setOnClickListener(view -> {
            hapticTick(view);
            BackgroundHealth.openBatterySettings(this);
        });
        batteryCard.addView(batteryBtn, bParams);
        addCardToSubPage(batteryCard, 14);

        LinearLayout displayCard = createCard();
        addSwitchRow(displayCard,
                getString(R.string.switch_app_drawer),
                "Hide to control PingPort from the Quick Settings tile only.",
                isLauncherAliasEnabled(),
                this::setLauncherAliasEnabled,
                false);
        addCardToSubPage(displayCard, 14);
    }

    // MARK: - About & Updates Page

    private void renderAboutPage() {
        LinearLayout card = createCard();
        card.addView(createSectionTitle("PingPort"));
        TextView info = createCaption(
                "Version " + CURRENT_VERSION + " (arm64-v8a)\n"
                        + "Device: " + store.getDeviceName() + "\n"
                        + "Private, end-to-end encrypted Android ↔ macOS notification relay and Do Not Disturb sync over local Wi-Fi.\n"
                        + "Apache-2.0 License · zero cloud, zero tracking.");
        info.setPadding(0, dp(6), 0, 0);
        card.addView(info);

        Button checkBtn = createPrimaryButton("Check for updates");
        LinearLayout.LayoutParams cParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        cParams.topMargin = dp(14);
        checkBtn.setOnClickListener(view -> {
            hapticPress(view);
            checkUpdates(true);
        });
        card.addView(checkBtn, cParams);

        Button githubBtn = createTonalButton("Open GitHub repository", getColor(R.color.pp_accent));
        LinearLayout.LayoutParams gParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        gParams.topMargin = dp(8);
        githubBtn.setOnClickListener(view -> {
            hapticTick(view);
            openUrl(UpdateChecker.REPOSITORY_URL);
        });
        card.addView(githubBtn, gParams);

        if (availableUpdate != null) {
            Button dlBtn = createTonalButton(
                    "Download PingPort " + availableUpdate.version, getColor(R.color.pp_success));
            LinearLayout.LayoutParams dParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
            dParams.topMargin = dp(8);
            dlBtn.setOnClickListener(view -> {
                hapticPress(view);
                openUrl(availableUpdate.downloadUrl);
            });
            card.addView(dlBtn, dParams);
        }
        addCardToSubPage(card, 0);
    }

    // MARK: - Actions

    private void checkUpdates(boolean force) {
        if (force) {
            Toast.makeText(this, "Checking GitHub for updates…", Toast.LENGTH_SHORT).show();
        }
        UpdateChecker.checkAsync(this, CURRENT_VERSION, force, (update, error) -> runOnUiThread(() -> {
            if (error != null) {
                Toast.makeText(this, error, Toast.LENGTH_SHORT).show();
                return;
            }
            availableUpdate = update;
            if (update != null) {
                Toast.makeText(this, "Update available: PingPort " + update.version, Toast.LENGTH_LONG).show();
            } else if (force) {
                Toast.makeText(this, "You are on the latest version (v" + CURRENT_VERSION + ")", Toast.LENGTH_SHORT).show();
            }
            if (currentPage == Page.HOME) {
                refreshHome();
            } else if (currentPage == Page.ABOUT) {
                renderCurrentPage(NavDirection.NONE);
            }
        }));
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (RuntimeException exception) {
            Toast.makeText(this, "Could not open browser", Toast.LENGTH_SHORT).show();
        }
    }

    private void postTestNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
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
                .setContentTitle("PingPort is connected")
                .setContentText("Yes, notification mirroring is working!")
                .setAutoCancel(true)
                .build();
        notificationManager.notify(PingPortListenerService.TEST_NOTIFICATION_ID, notification);
        Toast.makeText(this, "Test notification sent", Toast.LENGTH_SHORT).show();
    }

    private void promptForMissingPermissionsOnce() {
        if (permissionPromptShownThisSession) return;
        boolean hasPolicy = notificationManager != null && notificationManager.isNotificationPolicyAccessGranted();
        boolean hasListener = isNotificationListenerEnabled();
        if (hasListener && hasPolicy) return;
        permissionPromptShownThisSession = true;

        String message = !hasListener
                ? "PingPort needs Notification access to mirror notifications to your Mac and keep Do Not Disturb in sync."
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
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.CAMERA }, REQUEST_CAMERA_PERMISSION);
            return;
        }
        launchInAppQrScanner();
    }

    private void launchInAppQrScanner() {
        try {
            IntentIntegrator integrator = new IntentIntegrator(this);
            integrator.setCaptureActivity(QrScanActivity.class);
            integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE);
            integrator.setPrompt("Point at the QR code shown on your Mac");
            integrator.setBeepEnabled(false);
            integrator.setOrientationLocked(true);
            integrator.initiateScan();
        } catch (RuntimeException exception) {
            Toast.makeText(this, "Scanner unavailable; tap Paste code instead.", Toast.LENGTH_LONG).show();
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
            syncPredictiveBackCallback();
            renderCurrentPage(NavDirection.BACK);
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
        card.setPadding(dp(20), dp(18), dp(20), dp(18));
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
        view.setTextSize(15.5f);
        view.setTypeface(null, Typeface.BOLD);
        return view;
    }

    private TextView createCaption(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(getColor(R.color.pp_text_secondary));
        view.setTextSize(12.5f);
        view.setLineSpacing(0f, 1.35f);
        return view;
    }

    private EditText createInput(String value, String hint) {
        EditText input = new EditText(this);
        input.setBackgroundResource(R.drawable.bg_input);
        input.setText(value);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setPadding(dp(14), 0, dp(14), 0);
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
        button.setMaxLines(1);
        button.setText(text);
        button.setTextColor(getColor(R.color.pp_on_accent));
        button.setTextSize(14f);
        button.setTypeface(null, Typeface.BOLD);
        return button;
    }

    private Button createTonalButton(String text, int textColor) {
        Button button = new Button(this);
        button.setBackgroundResource(R.drawable.bg_button_tonal);
        button.setStateListAnimator(null);
        button.setAllCaps(false);
        button.setMaxLines(1);
        button.setText(text);
        button.setTextColor(textColor);
        button.setTextSize(13.5f);
        return button;
    }

    private Button createDangerButton(String text) {
        Button button = new Button(this);
        button.setBackgroundResource(R.drawable.bg_button_danger);
        button.setStateListAnimator(null);
        button.setAllCaps(false);
        button.setMaxLines(1);
        button.setText(text);
        button.setTextColor(getColor(R.color.pp_danger));
        button.setTextSize(13.5f);
        button.setTypeface(null, Typeface.BOLD);
        return button;
    }

    private void addStatusRow(LinearLayout parent, String label, String badge, boolean ok, boolean showDivider) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextColor(getColor(R.color.pp_text_primary));
        labelView.setTextSize(14f);
        row.addView(labelView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView pill = new TextView(this);
        pill.setText(badge);
        pill.setTextSize(11.5f);
        pill.setTypeface(null, Typeface.BOLD);
        pill.setPadding(dp(10), dp(4), dp(10), dp(4));
        tintPill(
                pill,
                getColor(ok ? R.color.pp_success_soft : R.color.pp_warning_soft),
                getColor(ok ? R.color.pp_success : R.color.pp_warning));
        row.addView(pill);
        parent.addView(row);

        if (showDivider) {
            View divider = new View(this);
            divider.setBackgroundColor(getColor(R.color.pp_stroke));
            parent.addView(divider, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1));
        }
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
        row.setBackgroundResource(R.drawable.bg_row_ripple);
        row.setPadding(dp(4), dp(13), dp(4), dp(13));
        row.setOnClickListener(view -> {
            hapticTick(view);
            onClick.run();
        });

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
        toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            hapticTick(buttonView);
            onChanged.accept(isChecked);
        });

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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
