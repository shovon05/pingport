package com.shovon05.pingport.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StateMergerTest {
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
