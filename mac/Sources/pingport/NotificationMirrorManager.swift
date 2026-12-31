import AppKit
import Foundation
import ImageIO
import PingPortProtocol
@preconcurrency import UserNotifications

/// Mirrors Android notifications onto macOS using UserNotifications with rich content
/// (icon, avatar, picture, live progress/timer/call, action buttons, smart replies,
/// one-time code Copy button, inline Reply, dismiss sync, active snapshot reconciliation,
/// and incoming call Hang Up / Silence Ring controls — never answers calls on Mac).
/// Adapted from vmd1/gossip (Apache-2.0). Zero polling timers: reconciliation runs on real events.
final class NotificationMirrorManager: NSObject, UNUserNotificationCenterDelegate, @unchecked Sendable {
    static let replyCategoryIdentifier = "com.shovon05.pingport.notification.reply"
    static let codeCategoryIdentifier = "com.shovon05.pingport.notification.code"
    static let replyCodeCategoryIdentifier = "com.shovon05.pingport.notification.replyCode"
    static let callCategoryIdentifier = "com.shovon05.pingport.notification.call"
    static let defaultCategoryIdentifier = "com.shovon05.pingport.notification.default"
    static let replyActionIdentifier = "com.shovon05.pingport.notification.replyAction"
    static let copyCodeActionIdentifier = "com.shovon05.pingport.notification.copyCode"
    static let callHangUpActionIdentifier = "com.shovon05.pingport.notification.callHangUp"
    static let callSilenceActionIdentifier = "com.shovon05.pingport.notification.callSilence"
    static let callPickUpOnPhoneActionIdentifier = "com.shovon05.pingport.notification.callPickUpOnPhone"
    static let buttonActionPrefix = "com.shovon05.pingport.notification.button."
    static let smartReplyActionPrefix = "com.shovon05.pingport.notification.smart."
    private static let identifierPrefix = "com.shovon05.pingport.androidNotification."

    private static let maxReplyLength = 600
    private static let maxTitleLength = 160
    private static let maxBodyLength = 600
    private static let maxAppNameLength = 80
    private static let maxImageBytes = 64 * 1024
    private static let maxImagePixels = 1_000_000

    private let onReply: @Sendable (_ notificationId: String, _ replyText: String) -> Void
    private let onAction: @Sendable (_ notificationId: String, _ actionIndex: Int) -> Void
    private let onCallControl: @Sendable (_ notificationId: String, _ control: String) -> Void
    private let onDismiss: @Sendable (_ notificationId: String) -> Void
    private let book = NotificationMirrorBook()
    let isBundled: Bool

    init(
        onReply: @escaping @Sendable (_ notificationId: String, _ replyText: String) -> Void,
        onAction: @escaping @Sendable (_ notificationId: String, _ actionIndex: Int) -> Void,
        onCallControl: @escaping @Sendable (_ notificationId: String, _ control: String) -> Void,
        onDismiss: @escaping @Sendable (_ notificationId: String) -> Void
    ) {
        self.onReply = onReply
        self.onAction = onAction
        self.onCallControl = onCallControl
        self.onDismiss = onDismiss
        self.isBundled = (Bundle.main.bundleIdentifier != nil)
        super.init()
    }

    func start() {
        guard isBundled else {
            AgentPaths.appendLog("notification mirroring inactive: run inside PingPort.app bundle for UserNotifications")
            return
        }
        let center = UNUserNotificationCenter.current()
        center.delegate = self

        let replyAction = UNTextInputNotificationAction(
            identifier: Self.replyActionIdentifier,
            title: "Reply",
            options: [],
            textInputButtonTitle: "Send",
            textInputPlaceholder: "Message"
        )
        let copyCodeAction = UNNotificationAction(
            identifier: Self.copyCodeActionIdentifier,
            title: "Copy code",
            options: []
        )
        let hangUpAction = UNNotificationAction(
            identifier: Self.callHangUpActionIdentifier,
            title: "Hang Up",
            options: [.destructive]
        )
        let silenceAction = UNNotificationAction(
            identifier: Self.callSilenceActionIdentifier,
            title: "Silence Ring",
            options: []
        )
        let pickUpOnPhoneAction = UNNotificationAction(
            identifier: Self.callPickUpOnPhoneActionIdentifier,
            title: "Pick up on phone",
            options: []
        )
        let baseCategories: Set<UNNotificationCategory> = [
            UNNotificationCategory(
                identifier: Self.callCategoryIdentifier,
                actions: [hangUpAction, silenceAction, pickUpOnPhoneAction],
                intentIdentifiers: [],
                options: [.customDismissAction]
            ),
            UNNotificationCategory(
                identifier: Self.replyCategoryIdentifier,
                actions: [replyAction],
                intentIdentifiers: [],
                options: [.customDismissAction]
            ),
            UNNotificationCategory(
                identifier: Self.codeCategoryIdentifier,
                actions: [copyCodeAction],
                intentIdentifiers: [],
                options: [.customDismissAction]
            ),
            UNNotificationCategory(
                identifier: Self.replyCodeCategoryIdentifier,
                actions: [copyCodeAction, replyAction],
                intentIdentifiers: [],
                options: [.customDismissAction]
            ),
            UNNotificationCategory(
                identifier: Self.defaultCategoryIdentifier,
                actions: [],
                intentIdentifiers: [],
                options: [.customDismissAction]
            )
        ]
        center.getNotificationCategories { existing in
            UNUserNotificationCenter.current().setNotificationCategories(existing.union(baseCategories))
        }
        requestAuthorizationIfNeeded()
    }

    func requestAuthorizationIfNeeded(completion: (@Sendable (Bool) -> Void)? = nil) {
        guard isBundled else {
            completion?(false)
            return
        }
        UNUserNotificationCenter.current().getNotificationSettings { settings in
            switch settings.authorizationStatus {
            case .authorized, .provisional:
                completion?(true)
            case .notDetermined:
                UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { granted, error in
                    if let error {
                        AgentPaths.appendLog("notification authorization failed: \(error.localizedDescription)")
                    } else {
                        AgentPaths.appendLog("notification authorization granted=\(granted)")
                    }
                    completion?(granted)
                }
            default:
                completion?(false)
            }
        }
    }

    func checkAuthorizationStatus(completion: @escaping @Sendable (UNAuthorizationStatus) -> Void) {
        guard isBundled else {
            completion(.denied)
            return
        }
        UNUserNotificationCenter.current().getNotificationSettings { settings in
            completion(settings.authorizationStatus)
        }
    }

    func showNotification(message: ProtocolMessage) {
        guard isBundled, let notificationId = message.notificationId else { return }
        let localId = Self.localIdentifier(for: notificationId)
        if book.isStale(localId, postedAt: message.timestamp) {
            return
        }

        let safeApp = Self.sanitize(message.appName ?? "", maxLength: Self.maxAppNameLength)
        let safeTitle = Self.sanitize(message.title ?? "", maxLength: Self.maxTitleLength)
        var safeBody = Self.sanitize(message.text ?? "", maxLength: Self.maxBodyLength)
        let isIncomingCall = (message.live?.kind == "call")

        let content = UNMutableNotificationContent()
        content.title = safeApp.isEmpty ? safeTitle : safeApp
        if !safeApp.isEmpty && !safeTitle.isEmpty {
            content.subtitle = safeTitle
        }

        var isPassiveLiveUpdate = false
        if isIncomingCall {
            let hint = "Pick up on your phone to answer."
            safeBody = safeBody.isEmpty ? hint : "\(safeBody)\n\(hint)"
        } else if let liveLine = Self.liveStatusLine(message.live) {
            safeBody = safeBody.isEmpty ? liveLine : "\(safeBody)\n\(liveLine)"
            isPassiveLiveUpdate = (message.live?.kind == "progress")
        }
        content.body = safeBody
        if isPassiveLiveUpdate {
            content.interruptionLevel = .passive
        } else {
            content.sound = .default
        }

        var userInfo: [String: Any] = ["notificationId": notificationId]
        var dynamicCategory: UNNotificationCategory?

        if isIncomingCall {
            // Strict call handling: only Hang Up, Silence Ring, and informational Pick up on phone.
            content.categoryIdentifier = Self.callCategoryIdentifier
        } else {
            let detectedCode = OneTimeCode.detect(title: safeTitle, body: safeBody)
            if let detectedCode {
                userInfo["oneTimeCode"] = detectedCode
            }

            let hasReply = message.hasReplyAction ?? false
            let actionButtons = Array((message.actions ?? []).prefix(ProtocolMessage.maxActions))
            let smartReplies = hasReply ? Array((message.smartReplies ?? []).prefix(ProtocolMessage.maxSmartReplies)) : []
            if !smartReplies.isEmpty {
                userInfo["smartReplies"] = smartReplies
            }

            dynamicCategory = Self.buildDynamicCategory(
                hasReply: hasReply,
                hasCode: detectedCode != nil,
                actions: actionButtons,
                smartReplies: smartReplies
            )
            if let dynamicCategory {
                content.categoryIdentifier = dynamicCategory.identifier
            } else {
                switch (hasReply, detectedCode != nil) {
                case (true, true): content.categoryIdentifier = Self.replyCodeCategoryIdentifier
                case (true, false): content.categoryIdentifier = Self.replyCategoryIdentifier
                case (false, true): content.categoryIdentifier = Self.codeCategoryIdentifier
                case (false, false): content.categoryIdentifier = Self.defaultCategoryIdentifier
                }
            }
        }
        content.userInfo = userInfo

        let mediaPairs: [(String?, String)] = [
            (message.avatarBase64 ?? message.iconBase64, "png"),
            (message.pictureBase64, "jpg")
        ]
        attachImages(mediaPairs, to: content)

        if book.isStale(localId, postedAt: message.timestamp) {
            return
        }

        let request = UNNotificationRequest(identifier: localId, content: content, trigger: nil)
        let bookRef = self.book
        let postAction: @Sendable () -> Void = {
            UNUserNotificationCenter.current().add(request) { error in
                if let error {
                    AgentPaths.appendLog("failed to post mirrored notification: \(error.localizedDescription)")
                } else {
                    bookRef.recordShown(localId)
                }
            }
        }

        if let dynamicCategory {
            UNUserNotificationCenter.current().getNotificationCategories { existing in
                UNUserNotificationCenter.current().setNotificationCategories(existing.union([dynamicCategory]))
                postAction()
            }
        } else {
            postAction()
        }
    }

    func removeNotification(notificationId: String, timestamp: Int64?) {
        guard isBundled else { return }
        let localId = Self.localIdentifier(for: notificationId)
        book.recordRemoval(localId, at: timestamp ?? Int64(Date().timeIntervalSince1970 * 1000))
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [localId])
    }

    func applyActiveSnapshot(ids: [String]) {
        guard isBundled else { return }
        let liveIdentifiers = Set(ids.map { Self.localIdentifier(for: $0) })
        let outcome = book.applyActiveSnapshot(liveIdentifiers: liveIdentifiers)
        if !outcome.remove.isEmpty {
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: outcome.remove)
        }
        for identifier in outcome.redismiss {
            if let originalId = Self.extractNotificationId(from: identifier) {
                onDismiss(originalId)
            }
        }
    }

    /// Event-driven check (called on wake, menu open, window open, and new posts; zero repeating timer).
    func reconcileDismissedNotifications() {
        guard isBundled, !book.isEmpty else { return }
        let bookRef = self.book
        let dismissCallback = self.onDismiss
        UNUserNotificationCenter.current().getDeliveredNotifications { delivered in
            let stillShowing = Set(delivered.map { $0.request.identifier })
            let dismissed = bookRef.shownIdentifiers.subtracting(stillShowing)
            for identifier in dismissed {
                bookRef.recordDismissedHere(identifier)
                if let originalId = Self.extractNotificationId(from: identifier) {
                    dismissCallback(originalId)
                }
            }
        }
    }

    static func liveStatusLine(_ live: NotificationLiveInfo?) -> String? {
        guard let live else { return nil }
        switch live.kind {
        case "progress":
            if live.indeterminate == true || (live.max ?? 0) <= 0 {
                return "In progress…"
            }
            let pct = min(100, max(0, (live.progress ?? 0) * 100 / (live.max ?? 1)))
            return "Progress: \(pct)%"
        case "call":
            return "Incoming call · Pick up on your phone"
        case "timer":
            return "Timer running"
        default:
            return nil
        }
    }

    private static func buildDynamicCategory(
        hasReply: Bool,
        hasCode: Bool,
        actions: [NotificationActionInfo],
        smartReplies: [String]
    ) -> UNNotificationCategory? {
        if actions.isEmpty && smartReplies.isEmpty {
            return nil
        }
        var items: [UNNotificationAction] = []
        if hasCode {
            items.append(UNNotificationAction(identifier: copyCodeActionIdentifier, title: "Copy code", options: []))
        }
        // Keep inline Reply and WhatsApp-style actions (Mark as read, Mute) right at the top.
        if hasReply {
            items.append(
                UNTextInputNotificationAction(
                    identifier: replyActionIdentifier,
                    title: "Reply",
                    options: [],
                    textInputButtonTitle: "Send",
                    textInputPlaceholder: "Message"
                )
            )
        }
        for action in actions {
            items.append(
                UNNotificationAction(
                    identifier: "\(buttonActionPrefix)\(action.index)",
                    title: String(action.title.prefix(40)),
                    options: []
                )
            )
        }
        for (index, replyText) in smartReplies.enumerated() {
            items.append(
                UNNotificationAction(
                    identifier: "\(smartReplyActionPrefix)\(index)",
                    title: String(replyText.prefix(30)),
                    options: []
                )
            )
        }
        var hashInput = "\(hasReply)|\(hasCode)"
        for item in items {
            hashInput += "|\(item.identifier)=\(item.title)"
        }
        var hash: UInt64 = 5381
        for byte in hashInput.utf8 {
            hash = (hash &* 33) &+ UInt64(byte)
        }
        return UNNotificationCategory(
            identifier: "com.shovon05.pingport.notification.dyn.\(String(hash, radix: 16))",
            actions: items,
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
    }

    private func attachImages(_ pairs: [(String?, String)], to content: UNMutableNotificationContent) {
        var attachments: [UNNotificationAttachment] = []
        for (base64, ext) in pairs {
            guard let base64,
                  base64.utf8.count <= ProtocolMessage.maxMediaBase64Length,
                  let data = Data(base64Encoded: base64),
                  Self.isSafeImage(data) else {
                continue
            }
            let tempUrl = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).\(ext)")
            do {
                try data.write(to: tempUrl, options: [.atomic])
                attachments.append(try UNNotificationAttachment(identifier: UUID().uuidString, url: tempUrl, options: nil))
            } catch {
                try? FileManager.default.removeItem(at: tempUrl)
            }
        }
        if !attachments.isEmpty {
            content.attachments = attachments
        }
    }

    private static func isSafeImage(_ data: Data) -> Bool {
        guard data.count > 0,
              data.count <= maxImageBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int,
              let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0,
              height > 0 else {
            return false
        }
        return width * height <= maxImagePixels
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .list, .sound])
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        defer { completionHandler() }
        let userInfo = response.notification.request.content.userInfo
        guard let notificationId = userInfo["notificationId"] as? String else {
            return
        }
        let localId = response.notification.request.identifier

        switch response.actionIdentifier {
        case Self.callHangUpActionIdentifier:
            book.forget(localId)
            onCallControl(notificationId, "hangup")

        case Self.callSilenceActionIdentifier:
            onCallControl(notificationId, "silence")

        case Self.callPickUpOnPhoneActionIdentifier:
            // Pure acknowledgement on Mac: leave the phone ringing so the user answers on their phone.
            book.forget(localId)
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [localId])

        case Self.copyCodeActionIdentifier:
            if let code = userInfo["oneTimeCode"] as? String {
                let pasteboard = NSPasteboard.general
                pasteboard.clearContents()
                pasteboard.setString(code, forType: .string)
                pasteboard.setString("", forType: NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType"))
            }

        case let actionId where actionId.hasPrefix(Self.buttonActionPrefix):
            if let index = Int(actionId.dropFirst(Self.buttonActionPrefix.count)) {
                onAction(notificationId, index)
            }

        case let actionId where actionId.hasPrefix(Self.smartReplyActionPrefix):
            let replies = userInfo["smartReplies"] as? [String] ?? []
            if let index = Int(actionId.dropFirst(Self.smartReplyActionPrefix.count)),
               replies.indices.contains(index) {
                onReply(notificationId, replies[index])
            }

        case Self.replyActionIdentifier:
            if let textResponse = response as? UNTextInputNotificationResponse {
                let replyText = Self.sanitize(
                    textResponse.userText.trimmingCharacters(in: .whitespacesAndNewlines),
                    maxLength: Self.maxReplyLength
                )
                if !replyText.isEmpty {
                    onReply(notificationId, replyText)
                }
            }

        case UNNotificationDismissActionIdentifier:
            book.forget(localId)
            onDismiss(notificationId)

        default:
            break
        }
    }

    private static func sanitize(_ value: String, maxLength: Int) -> String {
        let cleaned = value.replacingOccurrences(of: "\0", with: "")
        return cleaned.count <= maxLength ? cleaned : String(cleaned.prefix(maxLength))
    }

    private static func localIdentifier(for notificationId: String) -> String {
        identifierPrefix + notificationId
    }

    private static func extractNotificationId(from localIdentifier: String) -> String? {
        guard localIdentifier.hasPrefix(identifierPrefix) else { return nil }
        return String(localIdentifier.dropFirst(identifierPrefix.count))
    }
}
