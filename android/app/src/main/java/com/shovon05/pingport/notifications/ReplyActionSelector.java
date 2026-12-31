package com.shovon05.pingport.notifications;

/**
 * Pure selection logic for picking a notification's inline reply action
 * (adapted from vmd1/gossip, Apache-2.0).
 */
public final class ReplyActionSelector {
    private ReplyActionSelector() {}

    /**
     * Returns the index of the first action carrying at least one RemoteInput, or -1 if none do.
     */
    public static int findReplyActionIndex(int[] remoteInputCountsByAction) {
        if (remoteInputCountsByAction == null) {
            return -1;
        }
        for (int index = 0; index < remoteInputCountsByAction.length; index++) {
            if (remoteInputCountsByAction[index] > 0) {
                return index;
            }
        }
        return -1;
    }
}
