package com.shovon05.pingport.notifications;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Local per-app and per-notification-type filter controlling which Android notifications
 * forward to the Mac (adapted from vmd1/gossip, Apache-2.0). Everything defaults to allowed;
 * only muted packages and muted types are stored locally and never sent over the wire.
 */
public final class NotificationForwardSettings {
    public static final String TYPE_MESSAGES = "messages";
    public static final String TYPE_CALLS = "calls";
    public static final String TYPE_ALERTS = "alerts";
    public static final String TYPE_LIVE = "live";

    public static final String[] ALL_TYPES = new String[] {
            TYPE_MESSAGES, TYPE_CALLS, TYPE_ALERTS, TYPE_LIVE
    };

    private static final String PREFERENCES_NAME = "pingport_forward_settings";
    private static final String KEY_BLOCKED_PACKAGES = "blocked_packages";
    private static final String KEY_BLOCKED_TYPES_PREFIX = "blocked_types_";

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

    public boolean isTypeAllowed(String packageName, String typeKey) {
        if (!isAllowed(packageName)) {
            return false;
        }
        if (typeKey == null || typeKey.isEmpty()) {
            return true;
        }
        Set<String> blockedTypes = preferences.getStringSet(
                KEY_BLOCKED_TYPES_PREFIX + packageName, Collections.emptySet());
        return blockedTypes == null || !blockedTypes.contains(typeKey);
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

    public synchronized void setTypeAllowed(String packageName, String typeKey, boolean allowed) {
        if (packageName == null || packageName.isEmpty() || typeKey == null || typeKey.isEmpty()) {
            return;
        }
        String key = KEY_BLOCKED_TYPES_PREFIX + packageName;
        Set<String> existing = preferences.getStringSet(key, Collections.emptySet());
        Set<String> next = existing == null ? new HashSet<>() : new HashSet<>(existing);
        boolean changed = allowed ? next.remove(typeKey) : next.add(typeKey);
        if (!changed) {
            return;
        }
        if (next.isEmpty()) {
            preferences.edit().remove(key).apply();
        } else {
            preferences.edit().putStringSet(key, next).apply();
        }
    }

    public Set<String> getBlockedTypes(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> stored = preferences.getStringSet(
                KEY_BLOCKED_TYPES_PREFIX + packageName, Collections.emptySet());
        return stored == null ? Collections.emptySet() : Collections.unmodifiableSet(new HashSet<>(stored));
    }

    public synchronized void allowAll() {
        SharedPreferences.Editor editor = preferences.edit();
        editor.remove(KEY_BLOCKED_PACKAGES);
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(KEY_BLOCKED_TYPES_PREFIX)) {
                editor.remove(key);
            }
        }
        editor.apply();
        blockedPackages = Collections.emptySet();
    }

    public int getBlockedCount() {
        return blockedPackages.size();
    }

    public int getCustomizedTypeAppCount() {
        int count = 0;
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(KEY_BLOCKED_TYPES_PREFIX)) {
                String pkg = key.substring(KEY_BLOCKED_TYPES_PREFIX.length());
                if (!blockedPackages.contains(pkg)) {
                    count++;
                }
            }
        }
        return count;
    }

    public Set<String> getBlockedSnapshot() {
        return Collections.unmodifiableSet(new HashSet<>(blockedPackages));
    }

    public static String typeLabel(String typeKey) {
        switch (typeKey) {
            case TYPE_MESSAGES: return "Messages & chats";
            case TYPE_CALLS: return "Calls";
            case TYPE_ALERTS: return "Alerts & other";
            case TYPE_LIVE: return "Progress & timers";
            default: return typeKey;
        }
    }

    public static String shortTypeLabel(String typeKey) {
        switch (typeKey) {
            case TYPE_MESSAGES: return "Messages";
            case TYPE_CALLS: return "Calls";
            case TYPE_ALERTS: return "Alerts";
            case TYPE_LIVE: return "Live";
            default: return typeKey;
        }
    }
}
