package com.shovon05.pingport.gate;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Throwaway Phase 1 UI for verifying Notification Policy access and setInterruptionFilter on a device.
 */
public class GateMainActivity extends Activity {
    private TextView statusTextView;
    private NotificationManager notificationManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        notificationManager = getSystemService(NotificationManager.class);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        root.setPadding(padding, padding * 2, padding, padding);

        TextView titleView = new TextView(this);
        titleView.setText("PingPort Phase 1 Gate (targetSdk 34)");
        titleView.setTextSize(18f);
        root.addView(titleView);

        statusTextView = new TextView(this);
        statusTextView.setPadding(0, padding, 0, padding);
        root.addView(statusTextView);

        Button openListenerSettingsButton = new Button(this);
        openListenerSettingsButton.setText("Open Notification Listener Settings");
        openListenerSettingsButton.setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        root.addView(openListenerSettingsButton);

        Button openDndAccessButton = new Button(this);
        openDndAccessButton.setText("Open Do Not Disturb Access");
        openDndAccessButton.setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
        root.addView(openDndAccessButton);

        Button turnDndOffButton = new Button(this);
        turnDndOffButton.setText("Turn DND Off (setInterruptionFilter ALL)");
        turnDndOffButton.setOnClickListener(view -> setFilter(NotificationManager.INTERRUPTION_FILTER_ALL));
        root.addView(turnDndOffButton);

        Button turnDndOnButton = new Button(this);
        turnDndOnButton.setText("Turn DND On (setInterruptionFilter PRIORITY)");
        turnDndOnButton.setOnClickListener(view -> setFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY));
        root.addView(turnDndOnButton);

        Button refreshButton = new Button(this);
        refreshButton.setText("Refresh Status");
        refreshButton.setOnClickListener(view -> refreshStatus());
        root.addView(refreshButton);

        setContentView(
                root,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private void setFilter(int filter) {
        if (!notificationManager.isNotificationPolicyAccessGranted()) {
            Log.w(GateNotificationListenerService.LOG_TAG, "Cannot set filter: policy access not granted");
            refreshStatus();
            return;
        }
        try {
            notificationManager.setInterruptionFilter(filter);
            Log.i(GateNotificationListenerService.LOG_TAG, "setInterruptionFilter(" + filter + ") returned");
        } catch (RuntimeException exception) {
            Log.e(GateNotificationListenerService.LOG_TAG, "setInterruptionFilter failed", exception);
        }
        refreshStatus();
    }

    private void refreshStatus() {
        boolean hasPolicy = notificationManager.isNotificationPolicyAccessGranted();
        int currentFilter = notificationManager.getCurrentInterruptionFilter();
        statusTextView.setText(
                "Policy access granted: " + hasPolicy
                        + "\nCurrent interruption filter: " + currentFilter
                        + "\nCheck logcat tag: " + GateNotificationListenerService.LOG_TAG);
    }
}
