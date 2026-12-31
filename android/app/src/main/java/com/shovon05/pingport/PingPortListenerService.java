package com.shovon05.pingport;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import com.shovon05.pingport.network.NsdMacResolver;
import com.shovon05.pingport.network.TcpSyncClient;
import com.shovon05.pingport.network.TcpSyncServer;
import com.shovon05.pingport.notifications.ReplyActionSelector;
import com.shovon05.pingport.notifications.ReplyGuard;
import com.shovon05.pingport.notifications.SentNotificationLog;
import com.shovon05.pingport.protocol.FrameCodec;
import com.shovon05.pingport.protocol.ProtocolKeys;
import com.shovon05.pingport.protocol.ProtocolMessage;
import com.shovon05.pingport.protocol.StateMerger;
import com.shovon05.pingport.storage.SyncPreferencesStore;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Core Android service: hosts the TCP listener, syncs DND, mirrors Android -> Mac notifications,
 * and handles inline replies and dismissals.
 * Event-driven only: zero polling, zero repeating timers, zero wake locks, zero multicast locks.
 */
public class PingPortListenerService extends NotificationListenerService {
    private static final int MAX_APP_NAME_LENGTH = 80;
    private static final int MAX_TITLE_LENGTH = 160;
    private static final int MAX_TEXT_LENGTH = 600;
    private static final int MAX_ID_LENGTH = 240;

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
    private NotificationManager notificationManager;
    private ConnectivityManager connectivityManager;
    private TcpSyncServer tcpServer;
    private ExecutorService senderExecutor;
    private ConnectivityManager.NetworkCallback networkCallback;

    private final ConcurrentHashMap<String, ReplyTarget> replyTargets = new ConcurrentHashMap<>();
    private final ReplyGuard replyGuard = new ReplyGuard();
    private final Map<String, String> appLabelCache = new LinkedHashMap<String, String>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > 128;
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

    @Override
    public void onCreate() {
        super.onCreate();
        store = new SyncPreferencesStore(this);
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
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        unregisterNetworkCallback();
        stopTcpServer();
        replyTargets.clear();
    }

    @Override
    public void onDestroy() {
        unregisterNetworkCallback();
        stopTcpServer();
        replyTargets.clear();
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
        sendCurrentStateAsync("user-change");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification statusBarNotification) {
        super.onNotificationPosted(statusBarNotification);
        if (statusBarNotification == null || store.isPaused() || !store.isPaired()) {
            return;
        }
        if (getPackageName().equals(statusBarNotification.getPackageName())) {
            return;
        }
        Notification notification = statusBarNotification.getNotification();
        if (notification == null) {
            return;
        }
        if (statusBarNotification.isOngoing()
                || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || Notification.CATEGORY_SERVICE.equals(notification.category)) {
            return;
        }

        Bundle extras = notification.extras;
        if (extras != null && extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0) {
            // Skip download/upload progress spam to save Wi-Fi, CPU, and Mac banners.
            return;
        }
        String title = readExtraString(extras, Notification.EXTRA_TITLE);
        String text = readExtraString(extras, Notification.EXTRA_TEXT);
        if (text.isEmpty()) {
            text = readExtraString(extras, Notification.EXTRA_BIG_TEXT);
        }
        if (title.isEmpty() && text.isEmpty()) {
            return;
        }

        String notificationId = truncate(statusBarNotification.getKey(), MAX_ID_LENGTH);
        String appName = truncate(resolveAppLabel(statusBarNotification.getPackageName()), MAX_APP_NAME_LENGTH);
        String safeTitle = truncate(title, MAX_TITLE_LENGTH);
        String safeText = truncate(text, MAX_TEXT_LENGTH);

        boolean hasReplyAction = cacheReplyTarget(notificationId, notification.actions);
        sendNotificationMessageAsync(
                () -> {
                    long counter = store.allocateAndPersistNextOutgoingCounter();
                    return ProtocolMessage.notificationPosted(
                            counter, notificationId, appName, safeTitle, safeText, hasReplyAction);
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
        if (store.isPaused() || !store.isPaired()) {
            return;
        }
        sendNotificationMessageAsync(
                () -> {
                    long counter = store.allocateAndPersistNextOutgoingCounter();
                    return ProtocolMessage.notificationRemoved(counter, notificationId);
                },
                null,
                null,
                null);
    }

    private boolean cacheReplyTarget(String notificationId, Notification.Action[] actions) {
        if (actions == null || actions.length == 0) {
            replyTargets.remove(notificationId);
            return false;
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
            return false;
        }
        Notification.Action replyAction = actions[replyIndex];
        if (replyAction.actionIntent == null || replyAction.getRemoteInputs() == null) {
            replyTargets.remove(notificationId);
            return false;
        }
        replyTargets.put(notificationId, new ReplyTarget(replyAction.actionIntent, replyAction.getRemoteInputs()));
        return true;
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

    private void handleNotificationDismiss(ProtocolMessage incoming) {
        String notificationId = incoming.getNotificationId();
        replyTargets.remove(notificationId);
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
                if (!store.isPaused()) {
                    handleNotificationReply(incoming);
                }
            } else if (incoming.getType() == ProtocolMessage.MessageType.NOTIFICATION_DISMISS) {
                if (!store.isPaused()) {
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
                if (!store.isPaused()) {
                    store.saveSyncState(merge.getState());
                    if (merge.didChangeLocalState()) {
                        applyLocalDnd(merge.getState().isDndOn());
                    }
                }
                store.saveLastSyncText(Instant.now().toString() + " (received)");
            } else {
                // Unexpected message direction for Android receiver; drop silently.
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
                if (store.isPaused()) {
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
            if (store.isPaused()) {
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
