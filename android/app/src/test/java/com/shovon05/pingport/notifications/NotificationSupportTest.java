package com.shovon05.pingport.notifications;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.shovon05.pingport.protocol.FrameCodec;
import com.shovon05.pingport.protocol.ProtocolKeys;
import com.shovon05.pingport.protocol.ProtocolMessage;
import org.junit.Test;

public class NotificationSupportTest {
    @Test
    public void replyActionSelectorPicksFirstActionWithRemoteInput() {
        assertEquals(-1, ReplyActionSelector.findReplyActionIndex(null));
        assertEquals(-1, ReplyActionSelector.findReplyActionIndex(new int[] {}));
        assertEquals(-1, ReplyActionSelector.findReplyActionIndex(new int[] { 0, 0 }));
        assertEquals(1, ReplyActionSelector.findReplyActionIndex(new int[] { 0, 1, 2 }));
    }

    @Test
    public void replyGuardRejectsDuplicatesAndEvictsOldestWhenFull() {
        ReplyGuard guard = new ReplyGuard(2);
        assertFalse(guard.shouldProcess(null));
        assertFalse(guard.shouldProcess(""));
        assertTrue(guard.shouldProcess("a1"));
        assertFalse(guard.shouldProcess("a1"));
        assertTrue(guard.shouldProcess("a2"));
        assertTrue(guard.shouldProcess("a3"));
        // a1 was evicted when a3 was inserted at capacity 2.
        assertTrue(guard.shouldProcess("a1"));
    }

    @Test
    public void notificationMessagesRoundTripWithEscaping() throws Exception {
        byte[] secret = new byte[32];
        for (int i = 0; i < 32; i++) {
            secret[i] = (byte) i;
        }
        ProtocolKeys keys = new ProtocolKeys(secret);

        ProtocolMessage posted = ProtocolMessage.notificationPosted(
                1L, "0|com.example.chat|42", "Messages", "Alice", "Hello \"world\"\nline 2", true);
        byte[] frame = FrameCodec.encode(posted, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
        assertEquals(
                posted,
                FrameCodec.decode(frame, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey(), 0L));

        ProtocolMessage reply = ProtocolMessage.notificationReply(
                2L, "0|com.example.chat|42", "On my way!", "attempt-123");
        byte[] replyFrame = FrameCodec.encode(reply, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());
        assertEquals(
                reply,
                FrameCodec.decode(replyFrame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 0L));

        ProtocolMessage removed = ProtocolMessage.notificationRemoved(3L, "0|com.example.chat|42");
        byte[] removedFrame = FrameCodec.encode(removed, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
        assertEquals(
                removed,
                FrameCodec.decode(removedFrame, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey(), 1L));

        ProtocolMessage dismiss = ProtocolMessage.notificationDismiss(4L, "0|com.example.chat|42");
        byte[] dismissFrame = FrameCodec.encode(dismiss, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());
        assertEquals(
                dismiss,
                FrameCodec.decode(dismissFrame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 2L));

        ProtocolMessage info = ProtocolMessage.deviceInfo(5L, "POCO F6");
        byte[] infoFrame = FrameCodec.encode(info, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
        assertEquals(
                info,
                FrameCodec.decode(infoFrame, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey(), 3L));
    }

    @Test
    public void sentNotificationLogCapsEntriesAndClampsTitle() {
        SentNotificationLog.clear();
        for (int i = 0; i < SentNotificationLog.MAX_ENTRIES + 5; i++) {
            SentNotificationLog.record("ChatApp", "Title " + i + "\nline2", "Sent");
        }
        assertEquals(SentNotificationLog.MAX_ENTRIES, SentNotificationLog.snapshot().size());
        assertFalse(SentNotificationLog.snapshot().get(0).title.contains("\n"));
        SentNotificationLog.clear();
        assertTrue(SentNotificationLog.snapshot().isEmpty());
    }
}
