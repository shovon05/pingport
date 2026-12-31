import Foundation
import Security

/// Stores the 32-byte pairing secret in macOS Keychain with an in-memory cache
/// to avoid redundant securityd IPC on every incoming or outgoing frame.
enum KeychainSecretStore {
    private static let serviceName = "com.shovon05.pingport"
    private static let accountName = "pairing-secret"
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
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: accountName
        ]
        SecItemDelete(query as CFDictionary)

        var attributes = query
        attributes[kSecValueData as String] = secret
        // Readable under LaunchAgent without interactive prompts after first unlock.
        attributes[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock

        let status = SecItemAdd(attributes as CFDictionary, nil)
        guard status == errSecSuccess else {
            throw NSError(
                domain: NSOSStatusErrorDomain,
                code: Int(status),
                userInfo: [NSLocalizedDescriptionKey: "Failed to save pairing secret to Keychain (OSStatus \(status))"]
            )
        }
        cache.set(secret)
    }

    static func loadSecret(serviceName: String = KeychainSecretStore.serviceName) -> Data? {
        let isActiveService = (serviceName == KeychainSecretStore.serviceName)
        if isActiveService {
            let cached = cache.get()
            if cached.isLoaded {
                return cached.value
            }
        }

        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: accountName,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        let secret = (status == errSecSuccess) ? (result as? Data) : nil

        if isActiveService {
            cache.set(secret)
        }
        return secret
    }

    static func deleteSecret() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: accountName
        ]
        SecItemDelete(query as CFDictionary)
        cache.set(nil)
    }
}
