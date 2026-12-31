package com.shovon05.pingport.notifications;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Local per-app filter controlling which Android apps forward notifications to the Mac
 * (adapted from vmd1/gossip, Apache-2.0). All apps are allowed by default; only disabled
 * package names are stored locally and never transmitted over the network.
 */
public final class NotificationForwardSettings {
    private static final String PREFERENCES_NAME = "pingport_forward_settings";
    private static final String KEY_BLOCKED_PACKAGES = "blocked_packages";

    private static volatile NotificationForwardSettings sharedInstance;

    private final SharedPreferences preferences;
    private volatile Set<String> blockedPackages;

    private NotificationForwardSettings(Context context) {
        this.preferences = context.getApplicationContext()
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        Set<String> stored = preferences.getStringSet(KEY_BLOCKED_PACKAGES, Collections.emptySet());
        this.blockedPackages = stored == null ? Collections.emptySet() : new HashSet<>(stored);
    }

    public static NotificationForwardSettings getInstance(Context context) {
        if (sharedInstance == null) {
            synchronized (NotificationForwardSettings.class) {
                if (sharedInstance == null) {
                    sharedInstance = new NotificationForwardSettings(context);
                }
            }
        }
        return sharedInstance;
    }

    public boolean isAllowed(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        return !blockedPackages.contains(packageName);
    }

    public synchronized void setAllowed(String packageName, boolean allowed) {
        if (packageName == null || packageName.isEmpty()) {
            return;
        }
        Set<String> next = new HashSet<>(blockedPackages);
        boolean changed = allowed ? next.remove(packageName) : next.add(packageName);
        if (!changed) {
            return;
        }
        blockedPackages = next;
        preferences.edit().putStringSet(KEY_BLOCKED_PACKAGES, next).apply();
    }

    public synchronized void allowAll() {
        if (blockedPackages.isEmpty()) {
            return;
        }
        blockedPackages = Collections.emptySet();
        preferences.edit().remove(KEY_BLOCKED_PACKAGES).apply();
    }

    public int getBlockedCount() {
        return blockedPackages.size();
    }

    public Set<String> getBlockedSnapshot() {
        return Collections.unmodifiableSet(new HashSet<>(blockedPackages));
    }
}
