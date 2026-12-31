package com.shovon05.pingport.notifications;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a one-time login code (SMS/app 2FA) in notification text (adapted from vmd1/gossip,
 * Apache-2.0). Pure local helper; never auto-pastes or sends anything new over the network.
 */
public final class OneTimeCode {
    private static final Pattern KEYWORD_PATTERN = Pattern.compile(
            "\\b(code|otp|passcode|password|verification|verify|2fa|two[- ]factor|one[- ]time|security|authenticat\\w*|confirm\\w*|login|log in|sign[- ]?in|pin)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CANDIDATE_PATTERN = Pattern.compile(
            "(?<![\\w.,:/+-])(?:G-)?(\\d{3,4}[ -]?\\d{2,4}|\\d{4,8})(?!\\w|[.,:/%]\\d)");

    private OneTimeCode() {}

    public static String detect(String title, String body) {
        String safeTitle = title == null ? "" : title;
        String safeBody = body == null ? "" : body;
        String combined = safeTitle + "\n" + safeBody;
        if (!KEYWORD_PATTERN.matcher(combined).find()) {
            return null;
        }
        Matcher matcher = CANDIDATE_PATTERN.matcher(combined);
        while (matcher.find()) {
            String raw = matcher.group(1);
            if (raw == null) {
                continue;
            }
            StringBuilder digits = new StringBuilder();
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c >= '0' && c <= '9') {
                    digits.append(c);
                }
            }
            if (digits.length() < 4 || digits.length() > 8) {
                continue;
            }
            if (looksLikeNonCode(combined, matcher.start(), matcher.end())) {
                continue;
            }
            return digits.toString();
        }
        return null;
    }

    private static boolean looksLikeNonCode(String text, int start, int end) {
        String before = text.substring(Math.max(0, start - 3), start);
        if (before.indexOf('$') >= 0 || before.indexOf('\u20ac') >= 0 || before.indexOf('\u00a3') >= 0) {
            return true;
        }
        String after = text.substring(end, Math.min(text.length(), end + 5)).toLowerCase();
        return after.startsWith(" am")
                || after.startsWith(" pm")
                || after.startsWith("am")
                || after.startsWith("pm")
                || after.startsWith(" usd")
                || after.startsWith(" eur")
                || after.startsWith(" gbp");
    }
}
