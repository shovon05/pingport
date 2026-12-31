package com.shovon05.pingport.notifications;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Privacy-first in-memory ring buffer of recent notifications relayed to the Mac.
 * Stores metadata only (time, app name, short title, status) — never full message bodies,
 * and never writes to disk/SSD or logcat.
 */
public final class SentNotificationLog {
    public static final int MAX_ENTRIES = 30;
    private static final int MAX_APP_NAME_CHARS = 32;
    private static final int MAX_TITLE_CHARS = 48;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    public static final class Entry {
        public final String time;
        public final String appName;
        public final String title;
        public final String status;

        public Entry(String time, String appName, String title, String status) {
            this.time = time;
            this.appName = appName;
            this.title = title;
            this.status = status;
        }
    }

    public interface ChangeListener {
        void onLogChanged();
    }

    private static final Object LOCK = new Object();
    private static final Deque<Entry> ENTRIES = new ArrayDeque<>(MAX_ENTRIES);
    private static volatile ChangeListener changeListener;

    private SentNotificationLog() {}

    public static void setChangeListener(ChangeListener listener) {
        changeListener = listener;
    }

    public static void record(String appName, String title, String status) {
        String safeApp = clamp(appName, MAX_APP_NAME_CHARS);
        String safeTitle = clamp(title, MAX_TITLE_CHARS);
        String safeStatus = (status == null || status.isEmpty()) ? "Sent" : status;
        String time = LocalTime.now().format(TIME_FORMATTER);
        Entry entry = new Entry(time, safeApp.isEmpty() ? "App" : safeApp, safeTitle, safeStatus);

        synchronized (LOCK) {
            ENTRIES.addFirst(entry);
            while (ENTRIES.size() > MAX_ENTRIES) {
                ENTRIES.removeLast();
            }
        }
        notifyListener();
    }

    public static List<Entry> snapshot() {
        synchronized (LOCK) {
            return new ArrayList<>(ENTRIES);
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            ENTRIES.clear();
        }
        notifyListener();
    }

    private static void notifyListener() {
        ChangeListener listener = changeListener;
        if (listener != null) {
            listener.onLogChanged();
        }
    }

    private static String clamp(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        String singleLine = value.replace('\n', ' ').replace('\r', ' ').replace('\0', ' ').trim();
        if (singleLine.length() <= maxChars) {
            return singleLine;
        }
        return singleLine.substring(0, maxChars - 1) + "…";
    }
}
