import Foundation
import UserNotifications

/// Mirrors Android notifications onto macOS using UserNotifications with inline Reply and
/// dismiss sync (adapted from vmd1/gossip, Apache-2.0). Event-driven only: zero polling timers.
final class NotificationMirrorManager: NSObject, UNUserNotificationCenterDelegate, @unchecked Sendable {
    private static let replyCategoryIdentifier = "com.shovon05.pingport.notification.reply"
    private static let defaultCategoryIdentifier = "com.shovon05.pingport.notification.default"
    private static let replyActionIdentifier = "com.shovon05.pingport.notification.replyAction"
    private static let identifierPrefix = "com.shovon05.pingport.androidNotification."
    private static let maxReplyLength = 600
    private static let maxTitleLength = 160
    private static let maxBodyLength = 600
    private static let maxAppNameLength = 80

    private let onReply: @Sendable (_ notificationId: String, _ replyText: String) -> Void
    private let onDismiss: @Sendable (_ notificationId: String) -> Void
    let isBundled: Bool

    init(
        onReply: @escaping @Sendable (_ notificationId: String, _ replyText: String) -> Void,
        onDismiss: @escaping @Sendable (_ notificationId: String) -> Void
    ) {
        self.onReply = onReply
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
        let replyCategory = UNNotificationCategory(
            identifier: Self.replyCategoryIdentifier,
            actions: [replyAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        let defaultCategory = UNNotificationCategory(
            identifier: Self.defaultCategoryIdentifier,
            actions: [],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        center.setNotificationCategories([replyCategory, defaultCategory])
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

    func showNotification(
        notificationId: String,
        appName: String,
        title: String,
        text: String,
        hasReplyAction: Bool
    ) {
        guard isBundled else { return }
        let safeApp = Self.sanitize(appName, maxLength: Self.maxAppNameLength)
        let safeTitle = Self.sanitize(title, maxLength: Self.maxTitleLength)
        let safeText = Self.sanitize(text, maxLength: Self.maxBodyLength)

        let content = UNMutableNotificationContent()
        content.title = safeTitle.isEmpty ? safeApp : safeTitle
        if !safeApp.isEmpty && !safeTitle.isEmpty {
            content.subtitle = safeApp
        }
        content.body = safeText
        content.sound = .default
        content.categoryIdentifier = hasReplyAction
            ? Self.replyCategoryIdentifier
            : Self.defaultCategoryIdentifier
        content.userInfo = ["notificationId": notificationId]

        let request = UNNotificationRequest(
            identifier: Self.localIdentifier(for: notificationId),
            content: content,
            trigger: nil
        )
        UNUserNotificationCenter.current().add(request) { error in
            if let error {
                AgentPaths.appendLog("failed to post mirrored notification: \(error.localizedDescription)")
            }
        }
    }

    func removeNotification(notificationId: String) {
        guard isBundled else { return }
        UNUserNotificationCenter.current().removeDeliveredNotifications(
            withIdentifiers: [Self.localIdentifier(for: notificationId)]
        )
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
        guard let notificationId = response.notification.request.content.userInfo["notificationId"] as? String else {
            return
        }
        if response.actionIdentifier == Self.replyActionIdentifier,
           let textResponse = response as? UNTextInputNotificationResponse {
            let replyText = Self.sanitize(
                textResponse.userText.trimmingCharacters(in: .whitespacesAndNewlines),
                maxLength: Self.maxReplyLength
            )
            if !replyText.isEmpty {
                onReply(notificationId, replyText)
            }
        } else if response.actionIdentifier == UNNotificationDismissActionIdentifier {
            onDismiss(notificationId)
        }
    }

    private static func sanitize(_ value: String, maxLength: Int) -> String {
        let cleaned = value.replacingOccurrences(of: "\0", with: "")
        return cleaned.count <= maxLength ? cleaned : String(cleaned.prefix(maxLength))
    }

    private static func localIdentifier(for notificationId: String) -> String {
        identifierPrefix + notificationId
    }
}
