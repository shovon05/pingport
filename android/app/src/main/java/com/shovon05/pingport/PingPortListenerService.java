package com.shovon05.pingport;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import com.shovon05.pingport.network.NsdMacResolver;
import com.shovon05.pingport.network.TcpSyncClient;
import com.shovon05.pingport.network.TcpSyncServer;
import com.shovon05.pingport.notifications.NotificationForwardSettings;
import com.shovon05.pingport.notifications.ReplyActionSelector;
import com.shovon05.pingport.notifications.ReplyGuard;
import com.shovon05.pingport.protocol.FrameCodec;
import com.shovon05.pingport.protocol.ProtocolException;
import com.shovon05.pingport.protocol.ProtocolKeys;
import com.shovon05.pingport.protocol.ProtocolMessage;
import com.shovon05.pingport.protocol.StateMerger;
import com.shovon05.pingport.storage.SyncPreferencesStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Core Android service: hosts the encrypted TCP listener, syncs DND, mirrors rich Android -> Mac
 * notifications (icons, avatar, picture, live status, action buttons, smart replies, inline reply,
 * dismiss sync, active snapshot reconciliation, and per-app filtering; adapted from vmd1/gossip,
 * Apache-2.0). Event-driven only: zero polling, zero repeating timers, zero wake locks.
 */
public class PingPortListenerService extends NotificationListenerService {
    public static final int TEST_NOTIFICATION_ID = 2001;
    public static final String TEST_CHANNEL_ID = "pingport_test";

    private static final int MAX_APP_NAME_LENGTH = 80;
    private static final int MAX_TITLE_LENGTH = 160;
    private static final int MAX_TEXT_LENGTH = 600;
    private static final int MAX_ID_LENGTH = 240;
    private static final int MAX_SAFE_JSON_BYTES = 65_300;
    private static final int ICON_SIZE_PX = 64;
    private static final int PICTURE_MAX_EDGE_PX = 384;
    private static final int MAX_RAW_ICON_BYTES = 12 * 1024;
    private static final int MAX_RAW_PICTURE_BYTES = 18 * 1024;
    private static final int APP_CACHE_LIMIT = 128;

    private static volatile PingPortListenerService activeInstance;

    private static final class ReplyTarget {
        final PendingIntent pendingIntent;
        final RemoteInput[] remoteInputs;

        ReplyTarget(PendingIntent pendingIntent, RemoteInput[] remoteInputs) {
            this.pendingIntent = pendingIntent;
            this.remoteInputs = remoteInputs;
        }
    }

    private SyncPreferencesStore store;
    private NotificationForwardSettings forwardSettings;
    private NotificationManager notificationManager;
    private ConnectivityManager connectivityManager;
    /** Both guarded by serverLock. */
    private TcpSyncServer tcpServer;
    private boolean shouldListen;
    private final Object serverLock = new Object();
    private ScheduledExecutorService senderExecutor;
    /** Only touched on senderExecutor. */
    private Future<?> pendingRetry;
    private ConnectivityManager.NetworkCallback networkCallback;

    private final ConcurrentHashMap<String, ReplyTarget> replyTargets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<Integer, PendingIntent>> actionTargets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PendingIntent> callDeclineTargets = new ConcurrentHashMap<>();
    private final ReplyGuard replyGuard = new ReplyGuard();
    private final ReplyGuard actionGuard = new ReplyGuard();
    private final ReplyGuard callControlGuard = new ReplyGuard();

    private final Map<String, String> appLabelCache = new LinkedHashMap<String, String>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > APP_CACHE_LIMIT;
        }
    };
    private final Map<String, String> appIconCache = new LinkedHashMap<String, String>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > APP_CACHE_LIMIT;
        }
    };

    /** Guards every read-merge-save of the sync state across main, server, and sender threads. */
    private final Object stateLock = new Object();

    public static void triggerImmediateSync(Context context, String reason) {
        PingPortListenerService instance = activeInstance;
        if (instance != null) {
            instance.sendCurrentStateAsync(reason);
        }
    }

    public static void triggerSendDeviceInfo() {
        PingPortListenerService instance = activeInstance;
        if (instance != null) {
            instance.sendDeviceInfoAsync();
        }
    }

    public static void triggerSendActiveSnapshot() {
        PingPortListenerService instance = activeInstance;
        if (instance != null) {
            instance.publishActiveSnapshotAsync();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        store = new SyncPreferencesStore(this);
        forwardSettings = NotificationForwardSettings.getInstance(this);
        notificationManager = getSystemService(NotificationManager.class);
        connectivityManager = getSystemService(ConnectivityManager.class);
        senderExecutor = Executors.newSingleThreadScheduledExecutor();
        activeInstance = this;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        reconcileLocalState();
        synchronized (serverLock) {
            shouldListen = true;
        }
        startTcpServer(0);
        registerNetworkCallback();
        sendCurrentStateAsync("listener-connected");
        sendDeviceInfoAsync();
        publishActiveSnapshotAsync();
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        unregisterNetworkCallback();
        stopTcpServer();
        replyTargets.clear();
        actionTargets.clear();
        callDeclineTargets.clear();
    }

    @Override
    public void onDestroy() {
        unregisterNetworkCallback();
        stopTcpServer();
        replyTargets.clear();
        actionTargets.clear();
        callDeclineTargets.clear();
        if (senderExecutor != null) {
            senderExecutor.shutdownNow();
        }
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onDestroy();
    }

    @Override
    public void onInterruptionFilterChanged(int interruptionFilter) {
        super.onInterruptionFilterChanged(interruptionFilter);
        if (recordLocalDnd() && store.isDndSyncEnabled()) {
            sendCurrentStateAsync("user-change");
        }
    }

    /**
     * Stores the phone's actual DND value if it differs from the stored one. Reading the current
     * filter instead of the callback argument makes echoes of applyLocalDnd match and be ignored.
     */
    private boolean recordLocalDnd() {
        if (notificationManager == null) {
            return false;
        }
        synchronized (stateLock) {
            boolean isDndOn = notificationManager.getCurrentInterruptionFilter()
                    != NotificationManager.INTERRUPTION_FILTER_ALL;
            StateMerger.SyncState next = StateMerger.localChange(store.getSyncState(), isDndOn);
            store.setApplyPending(false);
            if (next == null) {
                return false;
            }
            store.saveSyncState(next);
            return true;
        }
    }

    /** Catches DND changes made while the listener was not connected. */
    private void reconcileLocalState() {
        synchronized (stateLock) {
            if (store.isApplyPending()) {
                // The mismatch is ours (a Mac change we could not apply), not a user change.
                applyLocalDnd(store.getSyncState().isDndOn());
                return;
            }
            recordLocalDnd();
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification statusBarNotification) {
        super.onNotificationPosted(statusBarNotification);
        if (statusBarNotification == null
                || store.isPaused()
                || !store.isPaired()
                || !store.isNotificationsEnabled()) {
            return;
        }
        if (!shouldMirror(statusBarNotification)) {
            return;
        }

        Notification notification = statusBarNotification.getNotification();
        Bundle extras = notification.extras;
        String title = readExtraString(extras, Notification.EXTRA_TITLE);
        String text = readNotificationBodyText(extras);

        String notificationId = truncate(statusBarNotification.getKey(), MAX_ID_LENGTH);
        String packageName = statusBarNotification.getPackageName();
        String appName = truncate(resolveAppLabel(packageName), MAX_APP_NAME_LENGTH);
        String safeTitle = truncate(title, MAX_TITLE_LENGTH);
        String safeText = truncate(text, MAX_TEXT_LENGTH);

        Notification.Action replyAction = findAndCacheReplyAction(notificationId, notification.actions);
        boolean isIncomingCall = Notification.CATEGORY_CALL.equals(notification.category);
        if (isIncomingCall) {
            cacheCallDeclineTarget(notificationId, notification.actions);
        } else {
            callDeclineTargets.remove(notificationId);
        }
        boolean hasReplyAction = !isIncomingCall && replyAction != null;
        List<ProtocolMessage.NotificationActionInfo> buttons = isIncomingCall
                ? null
                : extractAndCacheOtherActions(notificationId, notification.actions);
        List<String> smartReplies = hasReplyAction ? extractSmartReplies(replyAction) : null;
        ProtocolMessage.NotificationLiveInfo liveInfo = extractLiveInfo(notification);
        long postedAtMs = statusBarNotification.getPostTime();

        String iconBase64 = resolveAppIconBase64(packageName);
        String avatarBase64 = extractAvatarBase64(notification);
        String pictureBase64 = extractPictureBase64(extras);

        sendNotificationMessageAsync(() -> {
            long counter = store.allocateAndPersistNextOutgoingCounter();
            return buildBoundedPostedMessage(
                    counter, notificationId, appName, safeTitle, safeText, hasReplyAction,
                    postedAtMs, iconBase64, avatarBase64, pictureBase64, buttons, smartReplies, liveInfo);
        });
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification statusBarNotification) {
        super.onNotificationRemoved(statusBarNotification);
        if (statusBarNotification == null) {
            return;
        }
        String notificationId = truncate(statusBarNotification.getKey(), MAX_ID_LENGTH);
        replyTargets.remove(notificationId);
        actionTargets.remove(notificationId);
        callDeclineTargets.remove(notificationId);

        if (store.isPaused() || !store.isPaired() || !store.isNotificationsEnabled()) {
            return;
        }
        String packageName = statusBarNotification.getPackageName();
        if (!isOwnTestNotification(statusBarNotification) && !forwardSettings.isAllowed(packageName)) {
            return;
        }
        long removedAtMs = System.currentTimeMillis();
        sendNotificationMessageAsync(() -> {
            long counter = store.allocateAndPersistNextOutgoingCounter();
            return ProtocolMessage.notificationRemoved(counter, notificationId, removedAtMs);
        });
        publishActiveSnapshotAsync();
    }

    private boolean isOwnTestNotification(StatusBarNotification sbn) {
        return getPackageName().equals(sbn.getPackageName()) && sbn.getId() == TEST_NOTIFICATION_ID;
    }

    private boolean shouldMirror(StatusBarNotification sbn) {
        String packageName = sbn.getPackageName();
        boolean isTest = isOwnTestNotification(sbn);
        if (getPackageName().equals(packageName) && !isTest) {
            return false;
        }
        if (!isTest && !forwardSettings.isAllowed(packageName)) {
            return false;
        }
        Notification notification = sbn.getNotification();
        if (notification == null) {
            return false;
        }
        String notificationType = classifyNotificationType(notification);
        if (!isTest) {
            forwardSettings.recordSeenType(packageName, notificationType);
        }
        if (!isTest && !forwardSettings.isTypeAllowed(packageName, notificationType)) {
            return false;
        }
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return false;
        }
        Bundle extras = notification.extras;
        if (extras != null && extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
            return false;
        }
        ProtocolMessage.NotificationLiveInfo live = extractLiveInfo(notification);
        if ((!sbn.isClearable() || sbn.isOngoing()) && live == null) {
            return false;
        }
        if (Notification.CATEGORY_SERVICE.equals(notification.category) && live == null) {
            return false;
        }
        String title = readExtraString(extras, Notification.EXTRA_TITLE);
        String text = readNotificationBodyText(extras);
        return !title.isEmpty() || !text.isEmpty() || live != null;
    }

    private ProtocolMessage buildBoundedPostedMessage(
            long counter,
            String id,
            String appName,
            String title,
            String text,
            boolean hasReply,
            long timestamp,
            String icon,
            String avatar,
            String picture,
            List<ProtocolMessage.NotificationActionInfo> buttons,
            List<String> smartReplies,
            ProtocolMessage.NotificationLiveInfo live) throws ProtocolException {
        String curIcon = icon;
        String curAvatar = avatar;
        String curPicture = picture;
        for (int attempt = 0; attempt < 4; attempt++) {
            ProtocolMessage message = ProtocolMessage.notificationPosted(
                    counter, id, appName, title, text, hasReply,
                    timestamp, curIcon, curAvatar, curPicture, buttons, smartReplies, live);
            if (message.encodeJson().length <= MAX_SAFE_JSON_BYTES) {
                return message;
            }
            if (curPicture != null) {
                curPicture = null;
            } else if (curAvatar != null) {
                curAvatar = null;
            } else {
                curIcon = null;
            }
        }
        return ProtocolMessage.notificationPosted(
                counter, id, appName, title, text, hasReply,
                timestamp, null, null, null, buttons, smartReplies, live);
    }

    private void publishActiveSnapshotAsync() {
        if (senderExecutor == null || senderExecutor.isShutdown()) {
            return;
        }
        senderExecutor.execute(() -> {
            try {
                if (store.isPaused() || !store.isPaired() || !store.isNotificationsEnabled()) {
                    return;
                }
                StatusBarNotification[] active = getActiveNotifications();
                if (active == null) {
                    return;
                }
                List<String> ids = new ArrayList<>();
                for (StatusBarNotification sbn : active) {
                    if (shouldMirror(sbn)) {
                        ids.add(truncate(sbn.getKey(), MAX_ID_LENGTH));
                        if (ids.size() > ProtocolMessage.MAX_ACTIVE_IDS) {
                            return; // Skip huge snapshot rather than sending partial data.
                        }
                    }
                }
                exchangeAndVerify(() -> ProtocolMessage.notificationActive(
                        store.allocateAndPersistNextOutgoingCounter(), ids));
            } catch (Exception ignored) {
                // Best-effort snapshot reconciliation.
            }
        });
    }

    private Notification.Action findAndCacheReplyAction(String notificationId, Notification.Action[] actions) {
        if (actions == null || actions.length == 0) {
            replyTargets.remove(notificationId);
            return null;
        }
        int[] remoteInputCounts = new int[actions.length];
        for (int i = 0; i < actions.length; i++) {
            Notification.Action action = actions[i];
            remoteInputCounts[i] = (action != null && action.getRemoteInputs() != null)
                    ? action.getRemoteInputs().length
                    : 0;
        }
        int replyIndex = ReplyActionSelector.findReplyActionIndex(remoteInputCounts);
        if (replyIndex < 0) {
            replyTargets.remove(notificationId);
            return null;
        }
        Notification.Action replyAction = actions[replyIndex];
        if (replyAction.actionIntent == null || replyAction.getRemoteInputs() == null) {
            replyTargets.remove(notificationId);
            return null;
        }
        replyTargets.put(notificationId, new ReplyTarget(replyAction.actionIntent, replyAction.getRemoteInputs()));
        return replyAction;
    }

    private List<ProtocolMessage.NotificationActionInfo> extractAndCacheOtherActions(
            String notificationId, Notification.Action[] actions) {
        if (actions == null || actions.length == 0) {
            actionTargets.remove(notificationId);
            return null;
        }
        // Prioritize WhatsApp-style "Mark as read" and "Mute" actions ahead of obscure extras.
        List<ProtocolMessage.NotificationActionInfo> prioritized = new ArrayList<>();
        List<ProtocolMessage.NotificationActionInfo> others = new ArrayList<>();
        Map<Integer, PendingIntent> intentMap = new ConcurrentHashMap<>();
        for (int i = 0; i < actions.length; i++) {
            Notification.Action action = actions[i];
            if (action == null || action.actionIntent == null) {
                continue;
            }
            if (action.getRemoteInputs() != null && action.getRemoteInputs().length > 0) {
                continue;
            }
            String label = action.title == null ? "" : action.title.toString().trim();
            if (label.isEmpty()) {
                continue;
            }
            String lower = label.toLowerCase();
            ProtocolMessage.NotificationActionInfo info =
                    new ProtocolMessage.NotificationActionInfo(i, truncate(label, 40));
            intentMap.put(i, action.actionIntent);
            if (lower.contains("read") || lower.contains("mute") || lower.contains("silence")) {
                prioritized.add(info);
            } else {
                others.add(info);
            }
        }
        List<ProtocolMessage.NotificationActionInfo> infoList = new ArrayList<>();
        for (ProtocolMessage.NotificationActionInfo item : prioritized) {
            if (infoList.size() >= ProtocolMessage.MAX_ACTIONS) break;
            infoList.add(item);
        }
        for (ProtocolMessage.NotificationActionInfo item : others) {
            if (infoList.size() >= ProtocolMessage.MAX_ACTIONS) break;
            infoList.add(item);
        }
        if (infoList.isEmpty()) {
            actionTargets.remove(notificationId);
            return null;
        }
        actionTargets.put(notificationId, intentMap);
        return infoList;
    }

    private List<String> extractSmartReplies(Notification.Action replyAction) {
        RemoteInput[] inputs = replyAction.getRemoteInputs();
        if (inputs == null) {
            return null;
        }
        Set<String> unique = new LinkedHashSet<>();
        for (RemoteInput input : inputs) {
            CharSequence[] choices = input.getChoices();
            if (choices == null) continue;
            for (CharSequence choice : choices) {
                String text = choice == null ? "" : choice.toString().trim();
                if (!text.isEmpty()) {
                    unique.add(truncate(text, 60));
                    if (unique.size() >= ProtocolMessage.MAX_SMART_REPLIES) {
                        return new ArrayList<>(unique);
                    }
                }
            }
        }
        return unique.isEmpty() ? null : new ArrayList<>(unique);
    }

    private ProtocolMessage.NotificationLiveInfo extractLiveInfo(Notification notification) {
        Bundle extras = notification.extras;
        if (Notification.CATEGORY_CALL.equals(notification.category)) {
            boolean showChrono = extras != null && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false);
            return new ProtocolMessage.NotificationLiveInfo(
                    "call", null, null, null, showChrono ? notification.when : null);
        }
        if (extras != null) {
            int max = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
            boolean indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
            if (max > 0 || indeterminate) {
                int progress = extras.getInt(Notification.EXTRA_PROGRESS, 0);
                return new ProtocolMessage.NotificationLiveInfo("progress", progress, max, indeterminate, null);
            }
            if (extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)) {
                return new ProtocolMessage.NotificationLiveInfo("timer", null, null, null, notification.when);
            }
        }
        return null;
    }

    private void handleNotificationReply(ProtocolMessage incoming) {
        if (!replyGuard.shouldProcess(incoming.getAttemptId())) {
            return;
        }
        ReplyTarget target = replyTargets.get(incoming.getNotificationId());
        if (target == null || target.remoteInputs.length == 0) {
            return;
        }
        Intent fillInIntent = new Intent();
        Bundle resultsBundle = new Bundle();
        for (RemoteInput remoteInput : target.remoteInputs) {
            resultsBundle.putCharSequence(remoteInput.getResultKey(), incoming.getReplyText());
        }
        RemoteInput.addResultsToIntent(target.remoteInputs, fillInIntent, resultsBundle);
        try {
            target.pendingIntent.send(this, 0, fillInIntent);
            store.saveLastSyncText(Instant.now().toString() + " (replied)");
        } catch (PendingIntent.CanceledException ignored) {
            replyTargets.remove(incoming.getNotificationId());
        }
    }

    private void handleNotificationAction(ProtocolMessage incoming) {
        if (!actionGuard.shouldProcess(incoming.getAttemptId())) {
            return;
        }
        Integer index = incoming.getActionIndex();
        Map<Integer, PendingIntent> map = actionTargets.get(incoming.getNotificationId());
        PendingIntent pending = (map == null || index == null) ? null : map.get(index);
        if (pending == null) {
            return;
        }
        try {
            pending.send();
            store.saveLastSyncText(Instant.now().toString() + " (action)");
        } catch (PendingIntent.CanceledException ignored) {
            map.remove(index);
        }
    }

    private String classifyNotificationType(Notification notification) {
        if (Notification.CATEGORY_CALL.equals(notification.category)) {
            return NotificationForwardSettings.TYPE_CALLS;
        }
        if (Notification.CATEGORY_MESSAGE.equals(notification.category) || hasReplyRemoteInput(notification.actions)) {
            return NotificationForwardSettings.TYPE_MESSAGES;
        }
        if (extractLiveInfo(notification) != null) {
            return NotificationForwardSettings.TYPE_LIVE;
        }
        return NotificationForwardSettings.TYPE_ALERTS;
    }

    private static boolean hasReplyRemoteInput(Notification.Action[] actions) {
        if (actions == null) return false;
        for (Notification.Action action : actions) {
            if (action != null && action.getRemoteInputs() != null && action.getRemoteInputs().length > 0) {
                return true;
            }
        }
        return false;
    }

    private void cacheCallDeclineTarget(String notificationId, Notification.Action[] actions) {
        callDeclineTargets.remove(notificationId);
        if (actions == null) return;
        for (Notification.Action action : actions) {
            if (action == null || action.actionIntent == null || action.title == null) {
                continue;
            }
            String label = action.title.toString().trim().toLowerCase();
            if (label.contains("decline")
                    || label.contains("reject")
                    || label.contains("hang up")
                    || label.contains("hangup")
                    || label.contains("end")
                    || label.contains("dismiss")
                    || label.contains("cancel")) {
                callDeclineTargets.put(notificationId, action.actionIntent);
                return;
            }
        }
    }

    private void handleCallControl(ProtocolMessage incoming) {
        if (!callControlGuard.shouldProcess(incoming.getAttemptId())) {
            return;
        }
        String notificationId = incoming.getNotificationId();
        String control = incoming.getCallControl();
        if ("silence".equals(control)) {
            silenceRingVolume();
            store.saveLastSyncText(Instant.now().toString() + " (call silenced)");
        } else if ("hangup".equals(control)) {
            PendingIntent decline = callDeclineTargets.remove(notificationId);
            if (decline != null) {
                try {
                    decline.send();
                    store.saveLastSyncText(Instant.now().toString() + " (call declined)");
                    return;
                } catch (PendingIntent.CanceledException ignored) {
                    // Fall through to silence + dismiss below.
                }
            }
            silenceRingVolume();
            try {
                cancelNotification(notificationId);
            } catch (SecurityException ignored) {
                // Notification access may have been revoked.
            }
            store.saveLastSyncText(Instant.now().toString() + " (call silenced/dismissed)");
        }
    }

    private void silenceRingVolume() {
        try {
            AudioManager audioManager = getSystemService(AudioManager.class);
            if (audioManager != null) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0);
            }
        } catch (SecurityException ignored) {
            // Some OEM builds restrict muting when Do Not Disturb policies lock ring volume.
        }
    }

    private void handleNotificationDismiss(ProtocolMessage incoming) {
        String notificationId = incoming.getNotificationId();
        replyTargets.remove(notificationId);
        actionTargets.remove(notificationId);
        try {
            cancelNotification(notificationId);
        } catch (SecurityException ignored) {
            // Notification access may have been revoked.
        }
    }

    private String resolveAppLabel(String packageName) {
        synchronized (appLabelCache) {
            String cached = appLabelCache.get(packageName);
            if (cached != null) {
                return cached;
            }
        }
        String resolved;
        try {
            PackageManager packageManager = getPackageManager();
            ApplicationInfo info = packageManager.getApplicationInfo(packageName, 0);
            CharSequence label = packageManager.getApplicationLabel(info);
            resolved = label != null ? label.toString() : packageName;
        } catch (PackageManager.NameNotFoundException ignored) {
            resolved = packageName;
        }
        synchronized (appLabelCache) {
            appLabelCache.put(packageName, resolved);
        }
        return resolved;
    }

    private String resolveAppIconBase64(String packageName) {
        synchronized (appIconCache) {
            if (appIconCache.containsKey(packageName)) {
                return appIconCache.get(packageName);
            }
        }
        String encoded = null;
        try {
            Drawable drawable = getPackageManager().getApplicationIcon(packageName);
            encoded = encodeDrawablePngBase64(drawable, ICON_SIZE_PX, MAX_RAW_ICON_BYTES);
        } catch (Exception ignored) {
            encoded = null;
        }
        synchronized (appIconCache) {
            appIconCache.put(packageName, encoded);
        }
        return encoded;
    }

    private String extractAvatarBase64(Notification notification) {
        try {
            Icon largeIcon = notification.getLargeIcon();
            if (largeIcon == null) return null;
            Drawable drawable = largeIcon.loadDrawable(this);
            if (drawable == null) return null;
            return encodeDrawablePngBase64(drawable, ICON_SIZE_PX, MAX_RAW_ICON_BYTES);
        } catch (Exception ignored) {
            return null;
        }
    }

    private String extractPictureBase64(Bundle extras) {
        if (extras == null) return null;
        try {
            Bitmap original = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class)
                    : extras.getParcelable(Notification.EXTRA_PICTURE);
            if (original == null || original.getWidth() <= 0 || original.getHeight() <= 0) {
                return null;
            }
            float scale = (float) PICTURE_MAX_EDGE_PX / Math.max(original.getWidth(), original.getHeight());
            Bitmap bitmapToCompress = original;
            boolean createdScaled = false;
            if (scale < 1f) {
                int w = Math.max(1, Math.round(original.getWidth() * scale));
                int h = Math.max(1, Math.round(original.getHeight() * scale));
                bitmapToCompress = Bitmap.createScaledBitmap(original, w, h, true);
                createdScaled = (bitmapToCompress != original);
            }
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                bitmapToCompress.compress(Bitmap.CompressFormat.JPEG, 60, output);
                byte[] bytes = output.toByteArray();
                if (bytes.length > MAX_RAW_PICTURE_BYTES) {
                    return null;
                }
                return Base64.encodeToString(bytes, Base64.NO_WRAP);
            } finally {
                if (createdScaled) {
                    bitmapToCompress.recycle();
                }
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String encodeDrawablePngBase64(Drawable drawable, int sizePx, int maxBytes) {
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            drawable.setBounds(0, 0, sizePx, sizePx);
            drawable.draw(canvas);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.PNG, 90, output);
            byte[] bytes = output.toByteArray();
            if (bytes.length > maxBytes) {
                return null;
            }
            return Base64.encodeToString(bytes, Base64.NO_WRAP);
        } finally {
            bitmap.recycle();
        }
    }

    private static String readNotificationBodyText(Bundle extras) {
        String text = readExtraString(extras, Notification.EXTRA_TEXT);
        if (!text.isEmpty()) {
            return text;
        }
        text = readExtraString(extras, Notification.EXTRA_BIG_TEXT);
        if (!text.isEmpty()) {
            return text;
        }
        if (extras == null) {
            return "";
        }
        // Messenger / WhatsApp MessagingStyle sometimes store message body only in EXTRA_MESSAGES.
        try {
            android.os.Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (messages != null && messages.length > 0) {
                android.os.Parcelable last = messages[messages.length - 1];
                if (last instanceof Bundle) {
                    CharSequence msgText = ((Bundle) last).getCharSequence("text");
                    if (msgText != null) {
                        return msgText.toString().trim();
                    }
                }
            }
        } catch (Exception ignored) {
            // Best-effort fallback.
        }
        return "";
    }

    private static String readExtraString(Bundle extras, String key) {
        if (extras == null) {
            return "";
        }
        CharSequence value = extras.getCharSequence(key);
        return value != null ? value.toString().trim() : "";
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /** Starts listening, retrying a bounded number of times if the port is busy. */
    private void startTcpServer(int attempt) {
        synchronized (serverLock) {
            if (!shouldListen || tcpServer != null) {
                return;
            }
            TcpSyncServer server = new TcpSyncServer(store.getListenPort(), this::handleIncomingFrame);
            try {
                server.start();
                tcpServer = server;
            } catch (IOException exception) {
                store.saveLastSyncText("port " + store.getListenPort() + " is busy; cannot receive from Mac");
                int[] delays = ProtocolKeys.SEND_RETRY_DELAYS_SECONDS;
                if (attempt < delays.length && !senderExecutor.isShutdown()) {
                    senderExecutor.schedule(
                            () -> startTcpServer(attempt + 1), delays[attempt], TimeUnit.SECONDS);
                }
            }
        }
    }

    private void stopTcpServer() {
        synchronized (serverLock) {
            shouldListen = false;
            if (tcpServer != null) {
                tcpServer.stop();
                tcpServer = null;
            }
        }
    }

    private void registerNetworkCallback() {
        if (connectivityManager == null || networkCallback != null) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                // One extra try, no new retry chain, in case the port was busy for longer.
                startTcpServer(ProtocolKeys.SEND_RETRY_DELAYS_SECONDS.length);
                sendCurrentStateAsync("network-available");
                publishActiveSnapshotAsync();
            }
        };
        connectivityManager.registerDefaultNetworkCallback(networkCallback);
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
                // Already unregistered.
            }
            networkCallback = null;
        }
    }

    private byte[] handleIncomingFrame(byte[] frameData, String remoteHostAddress) {
        try {
            byte[] secret = store.loadPairingSecret();
            if (secret == null) {
                return null;
            }
            ProtocolKeys keys = new ProtocolKeys(secret);
            ProtocolMessage incoming = FrameCodec.decode(
                    frameData,
                    ProtocolKeys.SENDER_MAC,
                    keys.getMacToPhoneKey(),
                    store.getLastAcceptedCounter());

            // The listener accepts requests only; acks are read by the side that dialed.
            if (incoming.getType() == ProtocolMessage.MessageType.ACK) {
                return null;
            }

            store.saveLastAcceptedCounter(incoming.getMessageCounter());
            if (remoteHostAddress != null && !remoteHostAddress.isEmpty()) {
                store.updateMacHost(remoteHostAddress);
            }

            StateMerger.SyncState replyState = null;
            if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_REPLY) {
                if (!store.isPaused() && store.isNotificationsEnabled()) {
                    handleNotificationReply(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_ACTION) {
                if (!store.isPaused() && store.isNotificationsEnabled()) {
                    handleNotificationAction(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_CALL_CONTROL) {
                if (!store.isPaused() && store.isNotificationsEnabled()) {
                    handleCallControl(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_DISMISS) {
                if (!store.isPaused() && store.isNotificationsEnabled()) {
                    handleNotificationDismiss(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.DEVICE_INFO) {
                store.savePeerName(incoming.getDeviceName());
            } else if (incoming.getType() == ProtocolMessage.MessageType.STATE) {
                StateMerger.SyncState incomingState =
                        new StateMerger.SyncState(incoming.isDndOn(), incoming.getStateVersion());
                synchronized (stateLock) {
                    boolean isActive = !store.isPaused() && store.isDndSyncEnabled();
                    if (isActive) {
                        mergeAndApply(incomingState);
                    }
                    replyState = StateMerger.ackState(!isActive, store.getSyncState(), incomingState);
                }
                store.saveLastSyncText(Instant.now().toString() + " (received)");
            } else {
                return null;
            }

            if (replyState == null) {
                replyState = store.getSyncState();
            }
            long ackCounter = store.allocateAndPersistNextOutgoingCounter();
            ProtocolMessage ack = new ProtocolMessage(
                    ProtocolMessage.MessageType.ACK,
                    replyState.isDndOn(),
                    replyState.getStateVersion(),
                    ackCounter);
            return FrameCodec.encode(ack, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Caller must hold stateLock. */
    private void mergeAndApply(StateMerger.SyncState incoming) {
        StateMerger.MergeResult merge = StateMerger.merge(store.getSyncState(), incoming);
        store.saveSyncState(merge.getState());
        if (merge.didChangeLocalState()) {
            applyLocalDnd(merge.getState().isDndOn());
        }
    }

    @FunctionalInterface
    private interface MessageSupplier {
        ProtocolMessage create() throws Exception;
    }

    private static final int[] NOTIFICATION_RETRY_DELAYS_SECONDS = new int[] { 2, 6 };

    private void sendNotificationMessageAsync(MessageSupplier messageSupplier) {
        sendNotificationMessageAsync(messageSupplier, 0);
    }

    private void sendNotificationMessageAsync(MessageSupplier messageSupplier, int attempt) {
        if (senderExecutor == null || senderExecutor.isShutdown()) {
            return;
        }
        senderExecutor.execute(() -> {
            try {
                if (store.isPaused() || !store.isNotificationsEnabled() || !store.isPaired()) {
                    return;
                }
                if (exchangeAndVerify(messageSupplier) == null
                        && attempt < NOTIFICATION_RETRY_DELAYS_SECONDS.length
                        && !senderExecutor.isShutdown()) {
                    senderExecutor.schedule(
                            () -> sendNotificationMessageAsync(messageSupplier, attempt + 1),
                            NOTIFICATION_RETRY_DELAYS_SECONDS[attempt],
                            TimeUnit.SECONDS);
                }
            } catch (Exception ignored) {
                // Best-effort notification relay; next event reconciles state.
            }
        });
    }

    private void sendDeviceInfoAsync() {
        String myName = store.getDeviceName();
        sendNotificationMessageAsync(() -> {
            long counter = store.allocateAndPersistNextOutgoingCounter();
            return ProtocolMessage.deviceInfo(counter, myName);
        });
    }

    private void sendCurrentStateAsync(String reason) {
        if (senderExecutor == null || senderExecutor.isShutdown()) {
            return;
        }
        senderExecutor.execute(() -> sendCurrentStateBlocking(reason, 0));
    }

    private void scheduleRetry(String reason, int failedAttempt) {
        int[] delays = ProtocolKeys.SEND_RETRY_DELAYS_SECONDS;
        if (failedAttempt >= delays.length || senderExecutor.isShutdown()) {
            return;
        }
        pendingRetry = senderExecutor.schedule(
                () -> sendCurrentStateBlocking(reason, failedAttempt + 1),
                delays[failedAttempt],
                TimeUnit.SECONDS);
    }

    private void sendCurrentStateBlocking(String reason, int attempt) {
        if (pendingRetry != null) {
            pendingRetry.cancel(false);
            pendingRetry = null;
        }
        try {
            if (store.isPaused() || !store.isDndSyncEnabled() || !store.isPaired()) {
                return;
            }
            ProtocolMessage ack = exchangeAndVerify(() -> {
                StateMerger.SyncState state = store.getSyncState();
                return new ProtocolMessage(
                        ProtocolMessage.MessageType.STATE,
                        state.isDndOn(),
                        state.getStateVersion(),
                        store.allocateAndPersistNextOutgoingCounter());
            });
            if (ack == null) {
                store.saveLastSyncText("send failed (" + reason + ")");
                scheduleRetry(reason, attempt);
                return;
            }

            synchronized (stateLock) {
                if (!store.isPaused() && store.isDndSyncEnabled()) {
                    mergeAndApply(new StateMerger.SyncState(ack.isDndOn(), ack.getStateVersion()));
                }
            }
            store.saveLastSyncText(Instant.now().toString() + " (" + reason + ")");
        } catch (Exception ignored) {
            store.saveLastSyncText("send error (" + reason + ")");
        }
    }

    /**
     * Runs on senderExecutor. Sends one request and authenticates its ack; returns null if the Mac
     * is unreachable. The supplier runs once per attempt so a retry never reuses a counter.
     */
    private ProtocolMessage exchangeAndVerify(MessageSupplier supplier) throws Exception {
        byte[] secret = store.loadPairingSecret();
        String macHost = store.getMacHost();
        if (secret == null || macHost == null || macHost.isEmpty()) {
            return null;
        }
        ProtocolKeys keys = new ProtocolKeys(secret);
        byte[] ackFrame = TcpSyncClient.exchange(macHost, store.getMacPort(), encodeRequest(supplier, keys));
        String discoveredHost = null;
        if (ackFrame == null) {
            NsdMacResolver.ResolvedEndpoint resolved = NsdMacResolver.resolveOnce(this);
            if (resolved != null) {
                discoveredHost = resolved.host;
                ackFrame = TcpSyncClient.exchange(resolved.host, resolved.port, encodeRequest(supplier, keys));
            }
        }
        if (ackFrame == null) {
            return null;
        }

        ProtocolMessage ack = FrameCodec.decode(
                ackFrame,
                ProtocolKeys.SENDER_MAC,
                keys.getMacToPhoneKey(),
                store.getLastAcceptedAckCounter());
        if (ack.getType() != ProtocolMessage.MessageType.ACK
                || !Arrays.equals(secret, store.loadPairingSecret())) {
            throw new ProtocolException("Unexpected reply from Mac");
        }
        store.saveLastAcceptedAckCounter(ack.getMessageCounter());
        if (discoveredHost != null) {
            // Only remember a discovered host once it proved it is our Mac.
            store.updateMacHost(discoveredHost);
        }
        return ack;
    }

    private static byte[] encodeRequest(MessageSupplier supplier, ProtocolKeys keys) throws Exception {
        return FrameCodec.encode(supplier.create(), ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
    }

    private void applyLocalDnd(boolean turnOn) {
        store.setApplyPending(true);
        if (notificationManager == null || !notificationManager.isNotificationPolicyAccessGranted()) {
            return;
        }
        try {
            int filter = turnOn
                    ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    : NotificationManager.INTERRUPTION_FILTER_ALL;
            notificationManager.setInterruptionFilter(filter);
            store.setApplyPending(false);
        } catch (RuntimeException exception) {
            store.saveLastSyncText("apply DND failed");
        }
    }
}
