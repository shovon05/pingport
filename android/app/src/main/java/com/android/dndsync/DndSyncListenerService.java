package com.android.dndsync;

import android.app.NotificationManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.service.notification.NotificationListenerService;
import com.android.dndsync.network.NsdMacResolver;
import com.android.dndsync.network.TcpSyncClient;
import com.android.dndsync.network.TcpSyncServer;
import com.android.dndsync.protocol.FrameCodec;
import com.android.dndsync.protocol.ProtocolKeys;
import com.android.dndsync.protocol.ProtocolMessage;
import com.android.dndsync.protocol.StateMerger;
import com.android.dndsync.storage.SyncPreferencesStore;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Core Android service: hosts the TCP listener, observes DND changes, and sends updates.
 * Event-driven only: zero polling, zero repeating timers, zero wake locks, zero multicast locks.
 */
public class DndSyncListenerService extends NotificationListenerService {
    private static volatile DndSyncListenerService activeInstance;

    private SyncPreferencesStore store;
    private NotificationManager notificationManager;
    private ConnectivityManager connectivityManager;
    private TcpSyncServer tcpServer;
    private ExecutorService senderExecutor;
    private ConnectivityManager.NetworkCallback networkCallback;

    private final Object echoLock = new Object();
    private Boolean applyingTargetIsDndOn;

    public static void triggerImmediateSync(Context context, String reason) {
        DndSyncListenerService instance = activeInstance;
        if (instance != null) {
            instance.sendCurrentStateAsync(reason);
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
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        unregisterNetworkCallback();
        stopTcpServer();
    }

    @Override
    public void onDestroy() {
        unregisterNetworkCallback();
        stopTcpServer();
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
        synchronized (echoLock) {
            if (applyingTargetIsDndOn != null) {
                if (applyingTargetIsDndOn == isDndOn) {
                    applyingTargetIsDndOn = null;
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

            byte[] ackFrame = TcpSyncClient.exchange(macHost, macPort, frame);
            if (ackFrame == null) {
                NsdMacResolver.ResolvedEndpoint resolved = NsdMacResolver.resolveOnce(this);
                if (resolved != null) {
                    store.updateMacHost(resolved.host);
                    ackFrame = TcpSyncClient.exchange(resolved.host, resolved.port, frame);
                }
            }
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

    private void applyLocalDnd(boolean turnOn) {
        if (notificationManager == null || !notificationManager.isNotificationPolicyAccessGranted()) {
            return;
        }
        synchronized (echoLock) {
            applyingTargetIsDndOn = turnOn;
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
