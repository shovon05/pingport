import Foundation
import Security

/// Stores the 32-byte pairing secret in a 0600 file inside `~/.local/share/pingport/` (0700)
/// with an in-memory cache. Avoiding macOS Keychain ACLs prevents repeated password prompts
/// every time an ad-hoc signed update replaces PingPort.app.
enum KeychainSecretStore {
    private static let serviceName = "com.shovon05.pingport"
    private static let accountName = "pairing-secret"
    private static let expectedSecretLength = 32
    private static let cache = SecretCache()

    private final class SecretCache: @unchecked Sendable {
        private let lock = NSLock()
        private var isLoaded = false
        private var value: Data?

        func get() -> (isLoaded: Bool, value: Data?) {
            lock.lock()
            defer { lock.unlock() }
            return (isLoaded, value)
        }

        func set(_ newValue: Data?) {
            lock.lock()
            defer { lock.unlock() }
            if var old = value {
                old.resetBytes(in: 0..<old.count)
            }
            value = newValue
            isLoaded = true
        }
    }

    static func saveSecret(_ secret: Data) throws {
        try AgentPaths.ensurePrivateDirectories()
        let url = AgentPaths.secretFileUrl
        try secret.write(to: url, options: [.atomic])
        try FileManager.default.setAttributes(
            [.posixPermissions: NSNumber(value: 0o600)],
            ofItemAtPath: url.path
        )
        // Clean up any legacy Keychain entry so no stale secret remains.
        deleteLegacyKeychainItem(serviceName: serviceName)
        cache.set(secret)
    }

    static func loadSecret(serviceName: String = KeychainSecretStore.serviceName) -> Data? {
        if serviceName != KeychainSecretStore.serviceName {
            return readLegacyKeychainItem(serviceName: serviceName)
        }
        let cached = cache.get()
        if cached.isLoaded {
            return cached.value
        }

        let url = AgentPaths.secretFileUrl
        if FileManager.default.fileExists(atPath: url.path),
           let data = try? Data(contentsOf: url),
           data.count == expectedSecretLength {
            try? FileManager.default.setAttributes(
                [.posixPermissions: NSNumber(value: 0o600)],
                ofItemAtPath: url.path
            )
            cache.set(data)
            return data
        }

        // One-time silent check only when migrating an existing paired state from <= v1.4.1.
        let state = AgentStateStore().snapshot()
        if state.peerHost != nil, let migrated = readLegacyKeychainItem(serviceName: serviceName),
           migrated.count == expectedSecretLength {
            try? saveSecret(migrated)
            return migrated
        }

        cache.set(nil)
        return nil
    }

    static func deleteSecret() {
        let url = AgentPaths.secretFileUrl
        if let existing = try? Data(contentsOf: url), !existing.isEmpty {
            let zeros = Data(repeating: 0, count: existing.count)
            try? zeros.write(to: url, options: [.atomic])
        }
        try? FileManager.default.removeItem(at: url)
        deleteLegacyKeychainItem(serviceName: serviceName)
        cache.set(nil)
    }

    private static func readLegacyKeychainItem(serviceName: String) -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: accountName,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        return (status == errSecSuccess) ? (result as? Data) : nil
    }

    private static func deleteLegacyKeychainItem(serviceName: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: accountName
        ]
        SecItemDelete(query as CFDictionary)
    }
}
