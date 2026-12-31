package com.android.ams;

import android.app.NotificationManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.service.notification.NotificationListenerService;
import com.android.ams.network.NsdMacResolver;
import com.android.ams.network.TcpSyncClient;
import com.android.ams.network.TcpSyncServer;
import com.android.ams.protocol.FrameCodec;
import com.android.ams.protocol.ProtocolException;
import com.android.ams.protocol.ProtocolKeys;
import com.android.ams.protocol.ProtocolMessage;
import com.android.ams.protocol.StateMerger;
import com.android.ams.storage.SyncPreferencesStore;
import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Core Android service: hosts the TCP listener, observes DND changes, and sends updates.
 * Event-driven only: zero polling, zero repeating timers, zero wake locks, zero multicast locks.
 */
public class AMSListenerService extends NotificationListenerService {
    private static volatile AMSListenerService activeInstance;

    private SyncPreferencesStore store;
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

    /** Guards every read-merge-save of the sync state across main, server, and sender threads. */
    private final Object stateLock = new Object();

    public static void triggerImmediateSync(Context context, String reason) {
        AMSListenerService instance = activeInstance;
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
        if (recordLocalDnd()) {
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

            if (incoming.getType() != ProtocolMessage.MessageType.STATE) {
                return null;
            }

            store.saveLastAcceptedCounter(incoming.getMessageCounter());
            if (remoteHostAddress != null && !remoteHostAddress.isEmpty()) {
                store.updateMacHost(remoteHostAddress);
            }

            StateMerger.SyncState incomingState =
                    new StateMerger.SyncState(incoming.isDndOn(), incoming.getStateVersion());
            StateMerger.SyncState replyState;
            synchronized (stateLock) {
                boolean isPaused = store.isPaused();
                if (!isPaused) {
                    mergeAndApply(incomingState);
                }
                replyState = StateMerger.ackState(isPaused, store.getSyncState(), incomingState);
            }
            store.saveLastSyncText(Instant.now().toString() + " (received)");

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
            byte[] ackFrame = TcpSyncClient.exchange(macHost, macPort, buildStateFrame(keys));
            String discoveredHost = null;
            if (ackFrame == null) {
                NsdMacResolver.ResolvedEndpoint resolved = NsdMacResolver.resolveOnce(this);
                if (resolved != null) {
                    discoveredHost = resolved.host;
                    // Fresh frame: the Mac may have accepted the first counter but lost its ack.
                    ackFrame = TcpSyncClient.exchange(resolved.host, resolved.port, buildStateFrame(keys));
                }
            }
            if (ackFrame == null) {
                store.saveLastSyncText("send failed (" + reason + ")");
                scheduleRetry(reason, attempt);
                return;
            }

            ProtocolMessage ack = FrameCodec.decode(
                    ackFrame,
                    ProtocolKeys.SENDER_MAC,
                    keys.getMacToPhoneKey(),
                    store.getLastAcceptedAckCounter());
            if (ack.getType() != ProtocolMessage.MessageType.ACK
                    || !Arrays.equals(secret, store.loadPairingSecret())) {
                return;
            }
            store.saveLastAcceptedAckCounter(ack.getMessageCounter());
            if (discoveredHost != null) {
                // Only remember a discovered host once it proved it is our Mac.
                store.updateMacHost(discoveredHost);
            }

            synchronized (stateLock) {
                if (!store.isPaused()) {
                    mergeAndApply(new StateMerger.SyncState(ack.isDndOn(), ack.getStateVersion()));
                }
            }
            store.saveLastSyncText(Instant.now().toString() + " (" + reason + ")");
        } catch (Exception ignored) {
            store.saveLastSyncText("send error (" + reason + ")");
        }
    }

    private byte[] buildStateFrame(ProtocolKeys keys) throws ProtocolException {
        StateMerger.SyncState state = store.getSyncState();
        ProtocolMessage message = new ProtocolMessage(
                ProtocolMessage.MessageType.STATE,
                state.isDndOn(),
                state.getStateVersion(),
                store.allocateAndPersistNextOutgoingCounter());
        return FrameCodec.encode(message, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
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
