package com.shovon05.pingport.notifications;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Local per-app and per-notification-type filter controlling which Android notifications
 * forward to the Mac (adapted from vmd1/gossip, Apache-2.0). Everything defaults to allowed;
 * only muted packages, muted types, and locally observed type capabilities are stored on device.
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
    private static final String KEY_SEEN_TYPES_PREFIX = "seen_types_";

    private static final String[] MESSAGE_HINTS = new String[] {
            "whatsapp", "telegram", "messenger", "signal", "discord", "slack", "teams",
            "sms", "mms", "messaging", "message", "chat", "mail", "gmail", "outlook",
            "inbox", "viber", "wechat", "instagram", "snapchat", "threads",
            "twitter", "threema", "element"
    };

    private static final String[] CALL_HINTS = new String[] {
            "dialer", "phone", "telecom", "whatsapp", "telegram", "messenger",
            "signal", "discord", "teams", "zoom", "viber", "skype", "facetime",
            "voip", "wechat"
    };

    private static final String[] EXACT_SHORT_MESSAGE_TOKENS = new String[] {
            "imo", "kik", "line", "x"
    };

    private static final String[] EXACT_SHORT_CALL_TOKENS = new String[] {
            "call", "calls", "meet", "duo", "imo", "line"
    };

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

    public synchronized void recordSeenType(String packageName, String typeKey) {
        if (packageName == null || packageName.isEmpty() || typeKey == null || typeKey.isEmpty()) {
            return;
        }
        // Alerts & live are always shown, so we only need to persist observed message/call capability.
        if (!TYPE_MESSAGES.equals(typeKey) && !TYPE_CALLS.equals(typeKey)) {
            return;
        }
        String key = KEY_SEEN_TYPES_PREFIX + packageName;
        Set<String> existing = preferences.getStringSet(key, Collections.emptySet());
        if (existing != null && existing.contains(typeKey)) {
            return;
        }
        Set<String> next = existing == null ? new HashSet<>() : new HashSet<>(existing);
        next.add(typeKey);
        preferences.edit().putStringSet(key, next).apply();
    }

    public Set<String> getSeenTypes(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> stored = preferences.getStringSet(
                KEY_SEEN_TYPES_PREFIX + packageName, Collections.emptySet());
        return stored == null ? Collections.emptySet() : Collections.unmodifiableSet(new HashSet<>(stored));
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

    /**
     * Pure helper returning only the notification types relevant to an app (so apps like Weather
     * or YouTube don't clutter the UI with irrelevant Calls/Messages toggles by default).
     */
    public static List<String> suggestTypesForApp(
            String packageName,
            String appLabel,
            boolean isSocialCategory,
            Set<String> seenTypes,
            Set<String> blockedTypes) {
        String haystack = ((packageName == null ? "" : packageName)
                + " " + (appLabel == null ? "" : appLabel)).toLowerCase(Locale.ROOT);
        boolean includeMessages = isSocialCategory
                || (seenTypes != null && seenTypes.contains(TYPE_MESSAGES))
                || (blockedTypes != null && blockedTypes.contains(TYPE_MESSAGES))
                || matchesAnyHint(haystack, MESSAGE_HINTS)
                || matchesExactToken(haystack, EXACT_SHORT_MESSAGE_TOKENS);
        boolean includeCalls = (seenTypes != null && seenTypes.contains(TYPE_CALLS))
                || (blockedTypes != null && blockedTypes.contains(TYPE_CALLS))
                || matchesAnyHint(haystack, CALL_HINTS)
                || matchesExactToken(haystack, EXACT_SHORT_CALL_TOKENS);

        List<String> result = new ArrayList<>(4);
        if (includeMessages) result.add(TYPE_MESSAGES);
        if (includeCalls) result.add(TYPE_CALLS);
        result.add(TYPE_ALERTS);
        result.add(TYPE_LIVE);
        return result;
    }

    private static boolean matchesExactToken(String haystack, String[] tokens) {
        String[] parts = haystack.split("[^a-z0-9]+");
        for (String part : parts) {
            for (String token : tokens) {
                if (token.equals(part)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesAnyHint(String haystack, String[] hints) {
        for (String hint : hints) {
            if (haystack.contains(hint)) {
                return true;
            }
        }
        return false;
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
