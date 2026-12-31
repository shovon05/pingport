package com.shovon05.pingport.notifications;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded cache ensuring a retried notificationReply attemptId never fires RemoteInput twice
 * (adapted from vmd1/gossip, Apache-2.0).
 */
public final class ReplyGuard {
    private static final int DEFAULT_CAPACITY = 128;

    private final int maxEntries;
    private final LinkedHashMap<String, Boolean> seenAttempts;

    public ReplyGuard() {
        this(DEFAULT_CAPACITY);
    }

    public ReplyGuard(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
        this.seenAttempts = new LinkedHashMap<String, Boolean>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > ReplyGuard.this.maxEntries;
            }
        };
    }

    /**
     * Returns true if this attemptId has not been seen before and should be processed.
     */
    public synchronized boolean shouldProcess(String attemptId) {
        if (attemptId == null || attemptId.isEmpty()) {
            return false;
        }
        if (seenAttempts.containsKey(attemptId)) {
            return false;
        }
        seenAttempts.put(attemptId, Boolean.TRUE);
        return true;
    }
}
