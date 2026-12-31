package com.shovon05.pingport.gate;

import android.service.notification.NotificationListenerService;
import android.util.Log;

/**
 * Throwaway Phase 1 listener that disables all notification types and logs DND filter transitions.
 */
public class GateNotificationListenerService extends NotificationListenerService {
    public static final String LOG_TAG = "PingPortGate";

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(LOG_TAG, "Listener connected; current filter=" + getCurrentInterruptionFilter());
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        Log.i(LOG_TAG, "Listener disconnected");
    }

    @Override
    public void onInterruptionFilterChanged(int interruptionFilter) {
        super.onInterruptionFilterChanged(interruptionFilter);
        boolean isDndOn = interruptionFilter != INTERRUPTION_FILTER_ALL;
        Log.i(LOG_TAG, "onInterruptionFilterChanged filter=" + interruptionFilter + " isDndOn=" + isDndOn);
    }
}
