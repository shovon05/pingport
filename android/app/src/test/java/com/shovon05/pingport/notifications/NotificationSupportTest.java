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

        ProtocolMessage rich = ProtocolMessage.notificationPosted(
                6L,
                "0|com.example.chat|99",
                "Chat",
                "Bob",
                "Your verification code is 482910",
                true,
                1700000000000L,
                "AAAA",
                "BBBB",
                "CCCC",
                java.util.Collections.singletonList(new ProtocolMessage.NotificationActionInfo(1, "Mark read")),
                java.util.Arrays.asList("Thanks!", "On my way"),
                new ProtocolMessage.NotificationLiveInfo("progress", 40, 100, false, null));
        byte[] richFrame = FrameCodec.encode(rich, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
        assertEquals(
                rich,
                FrameCodec.decode(richFrame, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey(), 5L));

        ProtocolMessage action = ProtocolMessage.notificationAction(
                7L, "0|com.example.chat|99", 1, "act-1");
        byte[] actionFrame = FrameCodec.encode(action, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());
        assertEquals(
                action,
                FrameCodec.decode(actionFrame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 4L));

        ProtocolMessage active = ProtocolMessage.notificationActive(
                8L, java.util.Arrays.asList("a", "b"));
        byte[] activeFrame = FrameCodec.encode(active, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey());
        assertEquals(
                active,
                FrameCodec.decode(activeFrame, ProtocolKeys.SENDER_PHONE, keys.getPhoneToMacKey(), 6L));

        ProtocolMessage silence = ProtocolMessage.notificationCallControl(
                9L, "0|com.whatsapp|7", "silence", "call-1");
        byte[] silenceFrame = FrameCodec.encode(silence, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey());
        assertEquals(
                silence,
                FrameCodec.decode(silenceFrame, ProtocolKeys.SENDER_MAC, keys.getMacToPhoneKey(), 5L));

        try {
            ProtocolMessage.notificationCallControl(10L, "0|com.whatsapp|7", "answer", "call-2");
            throw new AssertionError("Expected answer control to be rejected");
        } catch (com.shovon05.pingport.protocol.ProtocolException expected) {
            // Expected: Mac cannot answer calls.
        }
    }

    @Test
    public void oneTimeCodeDetectsOtpAndSkipsCurrencyOrTimes() {
        assertEquals("482910", OneTimeCode.detect("Bank", "Your OTP code is 482910"));
        assertEquals("123456", OneTimeCode.detect("Google", "G-123456 is your verification code"));
        assertEquals("123456", OneTimeCode.detect("Login", "Use 123-456 to sign in"));
        assertEquals("847291", OneTimeCode.detect("Auth", "Your code: 847291"));
        assertEquals("9944", OneTimeCode.detect("2FA", "Use OTP 9944 to verify"));
        assertEquals(null, OneTimeCode.detect("Security", "Paid $1200 for subscription"));
        assertEquals(null, OneTimeCode.detect("Confirm", "Meeting at 1030 AM"));
        assertEquals(null, OneTimeCode.detect("Confirm", "5:30 PM reminder"));
        assertEquals(null, OneTimeCode.detect("Order", "Order #123456 shipped"));
    }

    @Test
    public void suggestTypesFiltersIrrelevantOptionsForMediaAndWeatherApps() {
        java.util.List<String> weather = NotificationForwardSettings.suggestTypesForApp(
                "com.xiaomi.weather", "Weather", false,
                java.util.Collections.emptySet(), java.util.Collections.emptySet());
        assertFalse(weather.contains(NotificationForwardSettings.TYPE_MESSAGES));
        assertFalse(weather.contains(NotificationForwardSettings.TYPE_CALLS));
        assertTrue(weather.contains(NotificationForwardSettings.TYPE_ALERTS));
        assertTrue(weather.contains(NotificationForwardSettings.TYPE_LIVE));

        java.util.List<String> youtube = NotificationForwardSettings.suggestTypesForApp(
                "com.google.android.youtube", "YouTube", false,
                java.util.Collections.emptySet(), java.util.Collections.emptySet());
        assertFalse(youtube.contains(NotificationForwardSettings.TYPE_CALLS));
        assertFalse(youtube.contains(NotificationForwardSettings.TYPE_MESSAGES));

        java.util.List<String> whatsapp = NotificationForwardSettings.suggestTypesForApp(
                "com.whatsapp", "WhatsApp", true,
                java.util.Collections.emptySet(), java.util.Collections.emptySet());
        assertTrue(whatsapp.contains(NotificationForwardSettings.TYPE_MESSAGES));
        assertTrue(whatsapp.contains(NotificationForwardSettings.TYPE_CALLS));

        java.util.Set<String> seenCalls = java.util.Collections.singleton(NotificationForwardSettings.TYPE_CALLS);
        java.util.List<String> customApp = NotificationForwardSettings.suggestTypesForApp(
                "com.example.custom", "Custom", false,
                seenCalls, java.util.Collections.emptySet());
        assertTrue(customApp.contains(NotificationForwardSettings.TYPE_CALLS));
    }
}
