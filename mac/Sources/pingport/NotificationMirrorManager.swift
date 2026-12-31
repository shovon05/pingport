import Foundation
import UserNotifications

/// Mirrors Android notifications onto macOS using UserNotifications with inline Reply and
/// dismiss sync (adapted from vmd1/gossip, Apache-2.0). Event-driven only: zero polling timers.
final class NotificationMirrorManager: NSObject, UNUserNotificationCenterDelegate, @unchecked Sendable {
    private static let replyCategoryIdentifier = "com.shovon05.pingport.notification.reply"
    private static let defaultCategoryIdentifier = "com.shovon05.pingport.notification.default"
    private static let replyActionIdentifier = "com.shovon05.pingport.notification.replyAction"
    private static let identifierPrefix = "com.shovon05.pingport.androidNotification."

    private let onReply: @Sendable (_ notificationId: String, _ replyText: String) -> Void
    private let onDismiss: @Sendable (_ notificationId: String) -> Void
    private let isBundled: Bool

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

        center.getNotificationSettings { settings in
            guard settings.authorizationStatus == .notDetermined else { return }
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { granted, error in
                if let error {
                    AgentPaths.appendLog("notification authorization failed: \(error.localizedDescription)")
                } else {
                    AgentPaths.appendLog("notification authorization granted=\(granted)")
                }
            }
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
        let content = UNMutableNotificationContent()
        content.title = title.isEmpty ? appName : title
        if !appName.isEmpty && !title.isEmpty {
            content.subtitle = appName
        }
        content.body = text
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
            let replyText = textResponse.userText.trimmingCharacters(in: .whitespacesAndNewlines)
            if !replyText.isEmpty {
                onReply(notificationId, replyText)
            }
        } else if response.actionIdentifier == UNNotificationDismissActionIdentifier {
            onDismiss(notificationId)
        }
    }

    private static func localIdentifier(for notificationId: String) -> String {
        identifierPrefix + notificationId
    }
}
