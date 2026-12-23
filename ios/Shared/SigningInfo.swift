import Foundation
import Security

/// 自签环境（Sideloadly 免费 Apple ID 等）下的签名诊断。
///
/// 重签工具可能改写 Bundle ID 和 App Group 名字，而代码里写死的组名就对不上了。
/// 自签安装的 App 和扩展里都带有 `embedded.mobileprovision`，其中 `Entitlements` 写明了实际授权的
/// `com.apple.security.application-groups`。这里读出它，用来自动选用实际的组名，并生成诊断文本供用户复制。
enum SigningInfo {
    static let defaultAppGroupID = "group.io.github.wlaina.ifboard"

    /// 描述文件里授权的 App Group 列表（没有描述文件，例如 App Store / TestFlight 安装时为空）
    static let profileAppGroups: [String] = {
        guard let ent = profileEntitlements,
              let groups = ent["com.apple.security.application-groups"] as? [String] else { return [] }
        return groups
    }()

    /// 实际使用的 App Group，App 和各个扩展必须选出同一个
    static let resolvedAppGroupID: String = {
        pickAppGroup(profileGroups: profileAppGroups, teamID: profileTeamID) {
            FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) != nil
        }
    }()

    /// 描述文件里有默认组名就用默认的；否则优先选以默认组名开头的（如追加了团队 ID），再退回第一个。
    /// 描述文件没写时，试一试默认组名和「默认组名.团队 ID」哪个真的拿得到目录
    static func pickAppGroup(profileGroups: [String], teamID: String?, hasContainer: (String) -> Bool) -> String {
        if profileGroups.contains(defaultAppGroupID) { return defaultAppGroupID }
        if let similar = profileGroups.first(where: { $0.hasPrefix(defaultAppGroupID) }) { return similar }
        if let first = profileGroups.first { return first }
        if !hasContainer(defaultAppGroupID), let teamID, hasContainer("\(defaultAppGroupID).\(teamID)") {
            return "\(defaultAppGroupID).\(teamID)"
        }
        return defaultAppGroupID
    }

    static var profileTeamID: String? {
        (profilePlist?["TeamIdentifier"] as? [String])?.first
    }

    static var profileApplicationIdentifier: String? {
        profileEntitlements?["application-identifier"] as? String
    }

    static var profileExpiration: Date? {
        profilePlist?["ExpirationDate"] as? Date
    }

    private static var profileEntitlements: [String: Any]? {
        profilePlist?["Entitlements"] as? [String: Any]
    }

    /// `embedded.mobileprovision` 是 CMS 签名包着的 XML plist，直接截取 `<?xml … </plist>` 解析即可
    private static let profilePlist: [String: Any]? = {
        // 有的自签工具只在主 App 里放描述文件：扩展（Ifboard.app/PlugIns/X.appex）里没有时去主 App 里找
        var places = [Bundle.main.bundleURL.appendingPathComponent("embedded.mobileprovision")]
        if Bundle.main.bundlePath.hasSuffix(".appex") {
            places.append(Bundle.main.bundleURL.deletingLastPathComponent().deletingLastPathComponent()
                .appendingPathComponent("embedded.mobileprovision"))
        }
        guard let data = places.lazy.compactMap({ try? Data(contentsOf: $0) }).first,
              let start = data.range(of: Data("<?xml".utf8)),
              let end = data.range(of: Data("</plist>".utf8), in: start.lowerBound..<data.endIndex) else {
            return nil
        }
        let xml = data.subdata(in: start.lowerBound..<end.upperBound)
        return (try? PropertyListSerialization.propertyList(from: xml, format: nil)) as? [String: Any]
    }()

    /// 用一条临时钥匙串项读出本进程默认的 keychain access group，其前缀就是实际签名的团队 ID
    static func keychainAccessGroup() -> String? {
        let service = "io.github.wlaina.ifboard.signing-probe"
        let base: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: "probe",
        ]
        SecItemDelete(base as CFDictionary)
        var add = base
        add[kSecValueData as String] = Data([1])
        add[kSecReturnAttributes as String] = true
        var result: CFTypeRef?
        let status = SecItemAdd(add as CFDictionary, &result)
        defer { SecItemDelete(base as CFDictionary) }
        guard status == errSecSuccess, let attrs = result as? [String: Any] else { return nil }
        return attrs[kSecAttrAccessGroup as String] as? String
    }

    /// 实测某个组能否读写：共享目录写文件再读回，加上 suite UserDefaults 写读
    static func probe(group: String) -> String {
        guard let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) else {
            return "无容器"
        }
        let file = url.appendingPathComponent(".ifboard-probe-\(UUID().uuidString)")
        let token = UUID().uuidString
        var fileOK = false
        if (try? Data(token.utf8).write(to: file)) != nil,
           let back = try? Data(contentsOf: file), String(decoding: back, as: UTF8.self) == token {
            fileOK = true
        }
        try? FileManager.default.removeItem(at: file)
        var defaultsOK = false
        if let suite = UserDefaults(suiteName: group) {
            suite.set(token, forKey: "ifboard.signing_probe")
            defaultsOK = suite.string(forKey: "ifboard.signing_probe") == token
            suite.removeObject(forKey: "ifboard.signing_probe")
        }
        return "文件\(fileOK ? "✓" : "✗") 设置\(defaultsOK ? "✓" : "✗")"
    }

    /// 诊断文本（不含任何密钥、账号或配对码）
    static func report(processName: String) -> String {
        var lines: [String] = []
        lines.append("【Ifboard 签名诊断 · \(processName)】")
        let ver = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
        lines.append("版本：\(ver)")
        lines.append("Bundle ID：\(Bundle.main.bundleIdentifier ?? "?")")
        lines.append("描述文件 application-identifier：\(profileApplicationIdentifier ?? "无描述文件")")
        lines.append("描述文件团队 ID：\(profileTeamID ?? "?")")
        if let exp = profileExpiration {
            let f = DateFormatter()
            f.dateFormat = "yyyy-MM-dd HH:mm"
            lines.append("签名到期：\(f.string(from: exp))")
        }
        lines.append("钥匙串默认组：\(keychainAccessGroup() ?? "读取失败")")
        let groups = profileAppGroups
        lines.append("描述文件授权的 App Group：\(groups.isEmpty ? "（无）" : groups.joined(separator: ", "))")
        lines.append("实际使用：\(resolvedAppGroupID)")
        var candidates = [defaultAppGroupID] + groups
        if let team = profileTeamID { candidates.append("\(defaultAppGroupID).\(team)") }
        var seen = Set<String>()
        for g in candidates where seen.insert(g).inserted {
            lines.append("  · \(g)：\(probe(group: g))")
        }
        return lines.joined(separator: "\n")
    }
}
