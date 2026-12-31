package com.shovon05.pingport.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StateMergerTest {
    @Test
    public void localChangeOnlyBumpsVersionWhenValueDiffers() {
        StateMerger.SyncState stored = new StateMerger.SyncState(true, 5);
        assertEquals(null, StateMerger.localChange(stored, true));
        assertEquals(new StateMerger.SyncState(false, 6), StateMerger.localChange(stored, false));
    }

    @Test
    public void pausedAckNeverChangesPeer() {
        StateMerger.SyncState pausedLocal = new StateMerger.SyncState(true, 9);
        StateMerger.SyncState peer = new StateMerger.SyncState(false, 5);
        StateMerger.SyncState reply = StateMerger.ackState(true, pausedLocal, peer);
        StateMerger.MergeResult merged = StateMerger.merge(peer, reply);
        assertEquals(peer, merged.getState());
        assertFalse(merged.didChangeLocalState());
        assertEquals(pausedLocal, StateMerger.ackState(false, pausedLocal, peer));
    }

    @Test
    public void higherVersionWins() {
        StateMerger.SyncState current = new StateMerger.SyncState(true, 5);
        StateMerger.SyncState incoming = new StateMerger.SyncState(false, 6);
        StateMerger.MergeResult result = StateMerger.merge(current, incoming);
        assertEquals(new StateMerger.SyncState(false, 6), result.getState());
        assertTrue(result.didChangeLocalState());
    }

    @Test
    public void lowerVersionIsIgnored() {
        StateMerger.SyncState current = new StateMerger.SyncState(false, 6);
        StateMerger.SyncState incoming = new StateMerger.SyncState(true, 5);
        StateMerger.MergeResult result = StateMerger.merge(current, incoming);
        assertEquals(current, result.getState());
        assertFalse(result.didChangeLocalState());
    }

    @Test
    public void tieResolvesToDndOn() {
        StateMerger.SyncState currentOff = new StateMerger.SyncState(false, 10);
        StateMerger.SyncState incomingOn = new StateMerger.SyncState(true, 10);
        StateMerger.MergeResult first = StateMerger.merge(currentOff, incomingOn);
        assertEquals(new StateMerger.SyncState(true, 10), first.getState());
        assertTrue(first.didChangeLocalState());

        StateMerger.SyncState currentOn = new StateMerger.SyncState(true, 10);
        StateMerger.SyncState incomingOff = new StateMerger.SyncState(false, 10);
        StateMerger.MergeResult second = StateMerger.merge(currentOn, incomingOff);
        assertEquals(new StateMerger.SyncState(true, 10), second.getState());
        assertFalse(second.didChangeLocalState());
    }
}
