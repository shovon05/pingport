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
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import com.shovon05.pingport.network.NsdMacResolver;
import com.shovon05.pingport.network.TcpSyncClient;
import com.shovon05.pingport.network.TcpSyncServer;
import com.shovon05.pingport.notifications.NotificationForwardSettings;
import com.shovon05.pingport.notifications.ReplyActionSelector;
import com.shovon05.pingport.notifications.ReplyGuard;
import com.shovon05.pingport.notifications.SentNotificationLog;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    private TcpSyncServer tcpServer;
    private ExecutorService senderExecutor;
    private ConnectivityManager.NetworkCallback networkCallback;

    private final ConcurrentHashMap<String, ReplyTarget> replyTargets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<Integer, PendingIntent>> actionTargets = new ConcurrentHashMap<>();
    private final ReplyGuard replyGuard = new ReplyGuard();
    private final ReplyGuard actionGuard = new ReplyGuard();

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

    private final Object echoLock = new Object();
    private Boolean applyingTargetIsDndOn;
    private long lastAppliedElapsedMs;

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
        senderExecutor = Executors.newSingleThreadExecutor();
        activeInstance = this;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        startTcpServer();
        registerNetworkCallback();
        seedInitialLocalStateIfNeeded();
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
    }

    @Override
    public void onDestroy() {
        unregisterNetworkCallback();
        stopTcpServer();
        replyTargets.clear();
        actionTargets.clear();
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
        boolean isDndOn = interruptionFilter != INTERRUPTION_FILTER_ALL;
        long nowElapsed = SystemClock.elapsedRealtime();
        synchronized (echoLock) {
            if (applyingTargetIsDndOn != null) {
                boolean withinCooldown = (nowElapsed - lastAppliedElapsedMs)
                        < ProtocolKeys.RECONCILE_COOLDOWN_MILLISECONDS;
                if (withinCooldown && applyingTargetIsDndOn == isDndOn) {
                    return;
                }
                applyingTargetIsDndOn = null;
            }
        }

        StateMerger.SyncState current = store.getSyncState();
        StateMerger.SyncState next = StateMerger.nextUserState(isDndOn, current.getStateVersion());
        store.saveSyncState(next);
        if (store.isDndSyncEnabled()) {
            sendCurrentStateAsync("user-change");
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
        String text = readExtraString(extras, Notification.EXTRA_TEXT);
        if (text.isEmpty()) {
            text = readExtraString(extras, Notification.EXTRA_BIG_TEXT);
        }

        String notificationId = truncate(statusBarNotification.getKey(), MAX_ID_LENGTH);
        String packageName = statusBarNotification.getPackageName();
        String appName = truncate(resolveAppLabel(packageName), MAX_APP_NAME_LENGTH);
        String safeTitle = truncate(title, MAX_TITLE_LENGTH);
        String safeText = truncate(text, MAX_TEXT_LENGTH);

        Notification.Action replyAction = findAndCacheReplyAction(notificationId, notification.actions);
        boolean hasReplyAction = replyAction != null;
        List<ProtocolMessage.NotificationActionInfo> buttons = extractAndCacheOtherActions(
                notificationId, notification.actions);
        List<String> smartReplies = hasReplyAction ? extractSmartReplies(replyAction) : null;
        ProtocolMessage.NotificationLiveInfo liveInfo = extractLiveInfo(notification);
        long postedAtMs = statusBarNotification.getPostTime();

        String iconBase64 = resolveAppIconBase64(packageName);
        String avatarBase64 = extractAvatarBase64(notification);
        String pictureBase64 = extractPictureBase64(extras);

        sendNotificationMessageAsync(
                () -> {
                    long counter = store.allocateAndPersistNextOutgoingCounter();
                    return buildBoundedPostedMessage(
                            counter, notificationId, appName, safeTitle, safeText, hasReplyAction,
                            postedAtMs, iconBase64, avatarBase64, pictureBase64, buttons, smartReplies, liveInfo);
                },
                appName,
                safeTitle,
                "Sent");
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

        if (store.isPaused() || !store.isPaired() || !store.isNotificationsEnabled()) {
            return;
        }
        String packageName = statusBarNotification.getPackageName();
        if (!isOwnTestNotification(statusBarNotification) && !forwardSettings.isAllowed(packageName)) {
            return;
        }
        long removedAtMs = System.currentTimeMillis();
        sendNotificationMessageAsync(
                () -> {
                    long counter = store.allocateAndPersistNextOutgoingCounter();
                    return ProtocolMessage.notificationRemoved(counter, notificationId, removedAtMs);
                },
                null,
                null,
                null);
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
        String text = readExtraString(extras, Notification.EXTRA_TEXT);
        if (text.isEmpty()) {
            text = readExtraString(extras, Notification.EXTRA_BIG_TEXT);
        }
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
                byte[] secret = store.loadPairingSecret();
                String macHost = store.getMacHost();
                if (secret == null || macHost == null || macHost.isEmpty()) {
                    return;
                }
                ProtocolKeys keys = new ProtocolKeys(secret);
                long counter = store.allocateAndPersistNextOutgoingCounter();
                ProtocolMessage snapshot = ProtocolMessage.notificationActive(counter, ids);
                byte[] frame = FrameCodec.encode(snapshot, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
                byte[] ackFrame = exchangeWithNsdFallback(macHost, store.getMacPort(), frame);
                if (ackFrame == null) {
                    return;
                }
                ProtocolMessage ack = FrameCodec.decode(
                        ackFrame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), store.getLastAcceptedCounter());
                store.saveLastAcceptedCounter(ack.getMessageCounter());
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
        List<ProtocolMessage.NotificationActionInfo> infoList = new ArrayList<>();
        Map<Integer, PendingIntent> intentMap = new ConcurrentHashMap<>();
        for (int i = 0; i < actions.length && infoList.size() < ProtocolMessage.MAX_ACTIONS; i++) {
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
            infoList.add(new ProtocolMessage.NotificationActionInfo(i, truncate(label, 40)));
            intentMap.put(i, action.actionIntent);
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
            Bitmap original = extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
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

    private void seedInitialLocalStateIfNeeded() {
        if (notificationManager == null) {
            return;
        }
        boolean isDndOn = notificationManager.getCurrentInterruptionFilter()
                != NotificationManager.INTERRUPTION_FILTER_ALL;
        StateMerger.SyncState current = store.getSyncState();
        if (current.getStateVersion() == 0 && current.isDndOn() != isDndOn) {
            store.saveSyncState(new StateMerger.SyncState(isDndOn, 1L));
        }
    }

    private void startTcpServer() {
        if (tcpServer != null) {
            return;
        }
        tcpServer = new TcpSyncServer(store.getListenPort(), this::handleIncomingFrame);
        try {
            tcpServer.start();
        } catch (IOException exception) {
            store.saveLastSyncText("listener bind failed");
        }
    }

    private void stopTcpServer() {
        if (tcpServer != null) {
            tcpServer.stop();
            tcpServer = null;
        }
    }

    private void registerNetworkCallback() {
        if (connectivityManager == null || networkCallback != null) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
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

            store.saveLastAcceptedCounter(incoming.getMessageCounter());
            if (remoteHostAddress != null && !remoteHostAddress.isEmpty()) {
                store.updateMacHost(remoteHostAddress);
            }

            if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_REPLY) {
                if (!store.isPaused() && store.isNotificationsEnabled()) {
                    handleNotificationReply(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_ACTION) {
                if (!store.isPaused() && store.isNotificationsEnabled()) {
                    handleNotificationAction(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_DISMISS) {
                if (!store.isPaused() && store.isNotificationsEnabled()) {
                    handleNotificationDismiss(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.DEVICE_INFO) {
                store.savePeerName(incoming.getDeviceName());
            } else if (incoming.getType() == ProtocolMessage.MessageType.STATE
                    || incoming.getType() == ProtocolMessage.MessageType.ACK) {
                StateMerger.SyncState current = store.getSyncState();
                StateMerger.MergeResult merge = StateMerger.merge(
                        current,
                        new StateMerger.SyncState(incoming.isDndOn(), incoming.getStateVersion()));
                if (!store.isPaused() && store.isDndSyncEnabled()) {
                    store.saveSyncState(merge.getState());
                    if (merge.didChangeLocalState()) {
                        applyLocalDnd(merge.getState().isDndOn());
                    }
                }
                store.saveLastSyncText(Instant.now().toString() + " (received)");
            } else {
                return null;
            }

            StateMerger.SyncState replyState = store.getSyncState();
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

    @FunctionalInterface
    private interface MessageSupplier {
        ProtocolMessage create() throws Exception;
    }

    private void sendNotificationMessageAsync(
            MessageSupplier messageSupplier,
            String logAppName,
            String logTitle,
            String successStatus) {
        if (senderExecutor == null || senderExecutor.isShutdown()) {
            return;
        }
        senderExecutor.execute(() -> {
            try {
                if (store.isPaused() || !store.isNotificationsEnabled()) {
                    return;
                }
                byte[] secret = store.loadPairingSecret();
                String macHost = store.getMacHost();
                if (secret == null || macHost == null || macHost.isEmpty()) {
                    return;
                }
                ProtocolKeys keys = new ProtocolKeys(secret);
                ProtocolMessage message = messageSupplier.create();
                byte[] frame = FrameCodec.encode(message, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
                byte[] ackFrame = exchangeWithNsdFallback(macHost, store.getMacPort(), frame);
                if (ackFrame == null) {
                    if (logAppName != null) {
                        SentNotificationLog.record(logAppName, logTitle, "Unreachable");
                    }
                    return;
                }
                ProtocolMessage ack = FrameCodec.decode(
                        ackFrame,
                        ProtocolKeys.SENDER_MAC,
                        keys.getMacToPhoneKey(),
                        store.getLastAcceptedCounter());
                store.saveLastAcceptedCounter(ack.getMessageCounter());
                if (logAppName != null) {
                    SentNotificationLog.record(logAppName, logTitle, successStatus);
                }
            } catch (Exception ignored) {
                if (logAppName != null) {
                    SentNotificationLog.record(logAppName, logTitle, "Failed");
                }
            }
        });
    }

    private void sendDeviceInfoAsync() {
        String myName = store.getDeviceName();
        sendNotificationMessageAsync(
                () -> {
                    long counter = store.allocateAndPersistNextOutgoingCounter();
                    return ProtocolMessage.deviceInfo(counter, myName);
                },
                null,
                null,
                null);
    }

    private void sendCurrentStateAsync(String reason) {
        if (senderExecutor == null || senderExecutor.isShutdown()) {
            return;
        }
        senderExecutor.execute(() -> sendCurrentStateBlocking(reason));
    }

    private void sendCurrentStateBlocking(String reason) {
        try {
            if (store.isPaused() || !store.isDndSyncEnabled()) {
                return;
            }
            byte[] secret = store.loadPairingSecret();
            String macHost = store.getMacHost();
            int macPort = store.getMacPort();
            if (secret == null || macHost == null || macHost.isEmpty()) {
                return;
            }

            ProtocolKeys keys = new ProtocolKeys(secret);
            StateMerger.SyncState currentState = store.getSyncState();
            long outgoingCounter = store.allocateAndPersistNextOutgoingCounter();
            ProtocolMessage message = new ProtocolMessage(
                    ProtocolMessage.MessageType.STATE,
                    currentState.isDndOn(),
                    currentState.getStateVersion(),
                    outgoingCounter);
            byte[] frame = FrameCodec.encode(message, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());

            byte[] ackFrame = exchangeWithNsdFallback(macHost, macPort, frame);
            if (ackFrame == null) {
                store.saveLastSyncText("send failed (" + reason + ")");
                return;
            }

            ProtocolMessage ack = FrameCodec.decode(
                    ackFrame,
                    ProtocolKeys.SENDER_MAC,
                    keys.getMacToPhoneKey(),
                    store.getLastAcceptedCounter());
            store.saveLastAcceptedCounter(ack.getMessageCounter());

            StateMerger.MergeResult merge = StateMerger.merge(
                    store.getSyncState(),
                    new StateMerger.SyncState(ack.isDndOn(), ack.getStateVersion()));
            store.saveSyncState(merge.getState());
            if (merge.didChangeLocalState()) {
                applyLocalDnd(merge.getState().isDndOn());
            }
            store.saveLastSyncText(Instant.now().toString() + " (" + reason + ")");
        } catch (Exception ignored) {
            store.saveLastSyncText("send error (" + reason + ")");
        }
    }

    private byte[] exchangeWithNsdFallback(String macHost, int macPort, byte[] frame) {
        byte[] ackFrame = TcpSyncClient.exchange(macHost, macPort, frame);
        if (ackFrame == null) {
            NsdMacResolver.ResolvedEndpoint resolved = NsdMacResolver.resolveOnce(this);
            if (resolved != null) {
                store.updateMacHost(resolved.host);
                ackFrame = TcpSyncClient.exchange(resolved.host, resolved.port, frame);
            }
        }
        return ackFrame;
    }

    private void applyLocalDnd(boolean turnOn) {
        if (notificationManager == null || !notificationManager.isNotificationPolicyAccessGranted()) {
            return;
        }
        synchronized (echoLock) {
            applyingTargetIsDndOn = turnOn;
            lastAppliedElapsedMs = SystemClock.elapsedRealtime();
        }
        try {
            int filter = turnOn
                    ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    : NotificationManager.INTERRUPTION_FILTER_ALL;
            notificationManager.setInterruptionFilter(filter);
        } catch (RuntimeException exception) {
            synchronized (echoLock) {
                applyingTargetIsDndOn = null;
            }
            store.saveLastSyncText("apply DND failed");
        }
    }
}
