import Foundation
#if canImport(Security)
import Security
#endif

/// iOS Keychain 凭据存储：保存配对码（15 字节）、WebDAV 密码、OneDrive 刷新令牌。
/// 有 App Group 时优先使用共享的 Keychain access group（`group.io.github.wlaina.ifboard`），
/// 若当前签名未启用或返回 `errSecMissingEntitlement`，自动降级为本进程私有 Keychain，绝不崩溃。
final class PairingKeychain {
    static let shared = PairingKeychain()

    private let service = "io.github.wlaina.ifboard.clipsync"

    enum Account: String {
        case pairingSecret = "pairing_secret_v3"
        case webDavPassword = "webdav_password"
        case oneDriveRefreshToken = "onedrive_refresh_token"
        case aiKey = "ai_key"
        case translateDeepL = "translate_deepl"
        case translateAzure = "translate_azure"
        case translateBaidu = "translate_baidu"
    }

    private init() {}

    private var sharedAccessGroup: String? {
        SharedSettings.shared.isAppGroupAvailable ? SharedSettings.appGroupID : nil
    }

    // MARK: 配对码 (15 字节)

    func loadPairingSecret() -> Data? {
        guard let data = loadData(for: .pairingSecret), data.count == ClipSyncKeys.secretLen else {
            return nil
        }
        return data
    }

    @discardableResult
    func savePairingSecret(_ secret: Data) -> Bool {
        guard secret.count == ClipSyncKeys.secretLen else { return false }
        return saveData(secret, for: .pairingSecret)
    }

    func deletePairingSecret() {
        deleteData(for: .pairingSecret)
    }

    // MARK: 字符串凭据（WebDAV 密码 / OneDrive Refresh Token）

    func loadString(for account: Account) -> String? {
        guard let data = loadData(for: account) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    @discardableResult
    func saveString(_ value: String, for account: Account) -> Bool {
        if value.isEmpty {
            deleteData(for: account)
            return true
        }
        return saveData(Data(value.utf8), for: account)
    }

    func deleteString(for account: Account) {
        deleteData(for: account)
    }

    // MARK: 底层 Keychain 读写（带自动回退）

    private func baseQuery(account: Account, accessGroup: String?) -> [String: Any] {
        var q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account.rawValue,
        ]
        if let accessGroup {
            q[kSecAttrAccessGroup as String] = accessGroup
        }
        return q
    }

    private func loadData(for account: Account) -> Data? {
        #if canImport(Security)
        if let group = sharedAccessGroup {
            if let data = queryOnce(account: account, accessGroup: group) {
                return data
            }
        }
        return queryOnce(account: account, accessGroup: nil)
        #else
        return nil
        #endif
    }

    @discardableResult
    private func saveData(_ data: Data, for account: Account) -> Bool {
        #if canImport(Security)
        if let group = sharedAccessGroup {
            let status = upsertOnce(data, account: account, accessGroup: group)
            if status == errSecSuccess {
                return true
            }
            if status != errSecMissingEntitlement {
                return false
            }
            // 无共享 Keychain 权限时静默退回本进程私有 Keychain
        }
        return upsertOnce(data, account: account, accessGroup: nil) == errSecSuccess
        #else
        return false
        #endif
    }

    private func deleteData(for account: Account) {
        #if canImport(Security)
        if let group = sharedAccessGroup {
            SecItemDelete(baseQuery(account: account, accessGroup: group) as CFDictionary)
        }
        SecItemDelete(baseQuery(account: account, accessGroup: nil) as CFDictionary)
        #endif
    }

    #if canImport(Security)
    private func queryOnce(account: Account, accessGroup: String?) -> Data? {
        var q = baseQuery(account: account, accessGroup: accessGroup)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        let status = SecItemCopyMatching(q as CFDictionary, &result)
        guard status == errSecSuccess, let data = result as? Data else {
            return nil
        }
        return data
    }

    private func upsertOnce(_ data: Data, account: Account, accessGroup: String?) -> OSStatus {
        let query = baseQuery(account: account, accessGroup: accessGroup)
        let attrs: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let updateStatus = SecItemUpdate(query as CFDictionary, attrs as CFDictionary)
        if updateStatus == errSecSuccess {
            return errSecSuccess
        }
        if updateStatus == errSecItemNotFound {
            var addQuery = query
            addQuery[kSecValueData as String] = data
            addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            return SecItemAdd(addQuery as CFDictionary, nil)
        }
        return updateStatus
    }
    #endif
}
