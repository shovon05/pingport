import Foundation

/// Finds a one-time login code (SMS/app 2FA) in a mirrored notification so the Mac can offer
/// a "Copy code" button (adapted from vmd1/gossip, Apache-2.0). Never auto-pastes.
public enum OneTimeCode {
    private static let keywordRegex = try! NSRegularExpression(
        pattern: #"(?i)\b(code|otp|passcode|password|verification|verify|2fa|two[- ]factor|one[- ]time|security|authenticat\w*|confirm\w*|login|log in|sign[- ]?in|pin)\b"#
    )
    private static let candidateRegex = try! NSRegularExpression(
        pattern: #"(?<![\w.,:/+-])(?:G-)?(\d{3,4}[ -]?\d{2,4}|\d{4,8})(?![\w]|[.,:/%]\d)"#
    )

    public static func detect(title: String, body: String) -> String? {
        let text = "\(title)\n\(body)"
        let wholeRange = NSRange(text.startIndex..., in: text)
        guard keywordRegex.firstMatch(in: text, range: wholeRange) != nil else {
            return nil
        }
        for match in candidateRegex.matches(in: text, range: wholeRange) {
            guard let digitRange = Range(match.range(at: 1), in: text) else { continue }
            let digits = String(text[digitRange].filter(\.isNumber))
            guard (4...8).contains(digits.count) else { continue }
            if looksLikeNonCode(in: text, around: match.range) { continue }
            return digits
        }
        return nil
    }

    private static func looksLikeNonCode(in text: String, around range: NSRange) -> Bool {
        let nsText = text as NSString
        let beforeStart = max(0, range.location - 3)
        let before = nsText.substring(with: NSRange(location: beforeStart, length: range.location - beforeStart))
        if before.contains("$") || before.contains("€") || before.contains("£") {
            return true
        }
        let afterStart = range.location + range.length
        let after = nsText.substring(with: NSRange(location: afterStart, length: min(4, nsText.length - afterStart))).lowercased()
        return after.hasPrefix(" am")
            || after.hasPrefix(" pm")
            || after.hasPrefix("am")
            || after.hasPrefix("pm")
            || after.hasPrefix(" usd")
            || after.hasPrefix(" eur")
            || after.hasPrefix(" gbp")
    }
}
