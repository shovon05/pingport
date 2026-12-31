package com.shovon05.pingport.protocol;

import java.util.Objects;

/**
 * Deterministic DND state merge: higher stateVersion wins; on a tie, DND on wins.
 */
public final class StateMerger {
    public static final class SyncState {
        private final boolean isDndOn;
        private final long stateVersion;

        public SyncState(boolean isDndOn, long stateVersion) {
            this.isDndOn = isDndOn;
            this.stateVersion = Math.max(0L, stateVersion);
        }

        public boolean isDndOn() {
            return isDndOn;
        }

        public long getStateVersion() {
            return stateVersion;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof SyncState)) {
                return false;
            }
            SyncState that = (SyncState) other;
            return isDndOn == that.isDndOn && stateVersion == that.stateVersion;
        }

        @Override
        public int hashCode() {
            return Objects.hash(isDndOn, stateVersion);
        }
    }

    public static final class MergeResult {
        private final SyncState state;
        private final boolean didChangeLocalState;

        public MergeResult(SyncState state, boolean didChangeLocalState) {
            this.state = state;
            this.didChangeLocalState = didChangeLocalState;
        }

        public SyncState getState() {
            return state;
        }

        public boolean didChangeLocalState() {
            return didChangeLocalState;
        }
    }

    private StateMerger() {}

    public static MergeResult merge(SyncState current, SyncState incoming) {
        if (incoming.getStateVersion() > current.getStateVersion()) {
            return new MergeResult(incoming, incoming.isDndOn() != current.isDndOn());
        }
        if (incoming.getStateVersion() < current.getStateVersion()) {
            return new MergeResult(current, false);
        }
        boolean resolvedIsDndOn = current.isDndOn() || incoming.isDndOn();
        SyncState resolved = new SyncState(resolvedIsDndOn, current.getStateVersion());
        return new MergeResult(resolved, resolvedIsDndOn != current.isDndOn());
    }

    public static SyncState nextUserState(boolean isDndOn, long highestSeenVersion) {
        return new SyncState(isDndOn, Math.max(0L, highestSeenVersion) + 1L);
    }

    /**
     * New state for an observed local DND value, or null when it matches what is already stored
     * (echoes of our own changes must not bump the version).
     */
    public static SyncState localChange(SyncState current, boolean observedIsDndOn) {
        return observedIsDndOn == current.isDndOn()
                ? null
                : nextUserState(observedIsDndOn, current.getStateVersion());
    }

    /** State carried by an ack. A paused receiver echoes the sender's state so it never drives the peer. */
    public static SyncState ackState(boolean isPaused, SyncState current, SyncState incoming) {
        return isPaused ? incoming : current;
    }
}
