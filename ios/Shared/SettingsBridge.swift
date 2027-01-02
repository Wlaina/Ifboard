import Foundation
import Security

/// App Group 不可用时（Sideloadly 免费 Apple ID 重签：描述文件里没有任何 App Group），用钥匙串在主 App 与键盘之间同步用户设置。
///
/// 签名诊断显示两个进程的钥匙串默认组相同（`<团队ID>.*`），不指定 access group 写入的条目两边都能读到。
/// 这里把用户偏好（白名单前缀）连同「每个键最后修改时间」打包成一条钥匙串项，双方各自合并：同一个键取较新的一方。
/// App Group 可用时两边本来就共用 UserDefaults，什么都不做。
final class SettingsBridge {
    static let shared = SettingsBridge()

    private let service = "io.github.wlaina.ifboard.settings-bridge"
    private let account = "v1"
    private let snapshotKey = "ifboard.bridge.snapshot"
    private let keyTimesKey = "ifboard.bridge.key_ts"
    private let lock = NSLock()

    /// 只同步用户偏好；运行时状态、去重记录、设备号、词库同步状态等各进程自己的东西不同步
    private static let includedPrefixes = [
        "ifboard.rime.", "ifboard.kb.", "ifboard.adv.", "ifboard.theme.", "ifboard.status_area.",
        "ifboard.emoji.", "ifboard.picker.", "ifboard.translate.", "ifboard.webdav.", "ifboard.feature.",
        "ifboard.ipad.", "ifboard.lang.",
    ]
    private static let includedKeys: Set<String> = [
        "ifboard.perf.logging_enabled",
        // 键盘几何诊断与「键盘弹出过」标记（键盘写、主 App 读，见 KeyboardLayoutDiagnostics）
        "ifboard.diag.layout", "ifboard.kb.seen",
        "ifboard.clip.suggestion_enabled", "ifboard.clip.suggestion_timeout_sec", "ifboard.clip.return_after_paste",
        "ifboard.clip.history_limit", "ifboard.clip.keep", "ifboard.clip.show_link", "ifboard.clip.list_mode",
        "ifboard.clip.screenshot_to_clipboard",
        "ifboard.clip.listening", "ifboard.clip.sync_enabled",
        "ifboard.clip.manual_pc_addr", "ifboard.clip.last_pc_addr", "ifboard.clip.cached_peer_addrs",
        // 中转地址：主 App 里填，键盘要读到；两个进程各自的设备号互相告知，补发时认出「自己另一半」发的内容
        "ifboard.clip.relay_url", "ifboard.clip.self_hosted_url", "ifboard.clip.dev_app", "ifboard.clip.dev_kb",
        "ifboard.od.client_id", "ifboard.od.account",
        // 自动检查到的最新版本号（主 App 查到后桥接给键盘，用于左上角红点与状态面板更新横幅）
        "ifboard_found_version",
        // 第四批三端统一同步键
        "ifb_sync_method", "ifb_sync_backup", "ifb_feature_sync",
        "ifb_auto_sync_daily", "ifb_auto_sync_mode", "ifb_auto_sync_interval_min",
        "ifb_auto_sync_times", "ifb_auto_sync_wifi_only",
    ]
    private static let excludedKeys: Set<String> = [
        "ifboard.rime.reload_token",
    ]

    static func isBridged(_ key: String) -> Bool {
        if excludedKeys.contains(key) { return false }
        if includedKeys.contains(key) { return true }
        return includedPrefixes.contains { key.hasPrefix($0) }
    }

    private init() {}

    /// 合并一次：先记下本进程自上次同步以来改过的键，再与钥匙串里的版本逐键取新，写回两边。
    /// 返回本进程的设置是否被对方的更新改动（调用方据此刷新界面）。
    @discardableResult
    func sync() -> Bool {
        let changed = syncCore()
        if changed {
            SharedSettings.shared.reloadHotCache()
            SharedSettings.shared.reloadPolishHotCache()
        }
        return changed
    }

    private let bgQueue = DispatchQueue(label: "ifboard.settings-bridge", qos: .utility)

    /// 在后台合并（钥匙串读写是跨进程调用，收起键盘时不必卡主线程）；有变化时回主线程刷新缓存
    /// 后台同步；有变化时在主线程刷新缓存后再调用 `onChange`（键盘用它把新设置套到界面上）
    func syncInBackground(onChange: (() -> Void)? = nil) {
        guard !SharedSettings.shared.isAppGroupAvailable else { return }
        bgQueue.async { [self] in
            guard syncCore() else { return }
            DispatchQueue.main.async {
                SharedSettings.shared.reloadHotCache()
                SharedSettings.shared.reloadPolishHotCache()
                onChange?()
            }
        }
    }

    private func syncCore() -> Bool {
        guard !SharedSettings.shared.isAppGroupAvailable else { return false }
        lock.lock()
        defer { lock.unlock() }

        let defaults = UserDefaults.standard
        let nowMs = Date().timeIntervalSince1970 * 1000
        var local: [String: Any] = [:]
        for (k, v) in defaults.dictionaryRepresentation() where Self.isBridged(k) {
            local[k] = v
        }
        let snapshot = defaults.dictionary(forKey: snapshotKey) ?? [:]
        var keyTimes = (defaults.dictionary(forKey: keyTimesKey) as? [String: Double]) ?? [:]

        // 1. 本进程改过（或删掉）的键：记为现在修改。
        //    第一次同步时两边都没有快照，给很小的时间戳，避免某一方的旧值整片覆盖另一方；键盘一方略优先（用户此前只能在键盘里改设置）
        let firstRun = defaults.object(forKey: snapshotKey) == nil
        let isExtension = Bundle.main.bundlePath.hasSuffix(".appex")
        let changeTs = firstRun ? (isExtension ? 2.0 : 1.0) : nowMs
        for k in Set(local.keys).union(snapshot.keys) where !Self.same(local[k], snapshot[k]) {
            keyTimes[k] = changeTs
        }

        // 2. 与钥匙串版本逐键取新
        let remote = readRemote()
        var mergedValues = local
        var mergedTimes = keyTimes
        var changedLocally = false
        for (k, entry) in remote {
            let remoteTs = entry.ts
            let localTs = keyTimes[k] ?? 0
            guard remoteTs > localTs else { continue }
            mergedTimes[k] = remoteTs
            if !Self.same(local[k], entry.value) {
                mergedValues[k] = entry.value
                if let v = entry.value { defaults.set(v, forKey: k) } else { defaults.removeObject(forKey: k) }
                changedLocally = true
            }
            if entry.value == nil { mergedValues.removeValue(forKey: k) }
        }

        // 3. 写回钥匙串（有本进程更新时）和本地快照
        var needsWrite = false
        var out: [String: [String: Any]] = [:]
        for (k, ts) in mergedTimes {
            var e: [String: Any] = ["t": ts]
            if let v = mergedValues[k] { e["v"] = v }
            out[k] = e
            if let r = remote[k] {
                if r.ts < ts || !Self.same(r.value, mergedValues[k]) { needsWrite = true }
            } else {
                needsWrite = true
            }
        }
        if needsWrite { writeRemote(out) }
        defaults.set(mergedValues, forKey: snapshotKey)
        defaults.set(mergedTimes, forKey: keyTimesKey)
        return changedLocally
    }

    /// 另一侧留在钥匙串里的设置，只看不合并
    func sharedValues() -> [String: Any] { readRemote().compactMapValues { $0.value } }

    // MARK: 钥匙串读写

    private struct Entry { let value: Any?; let ts: Double }

    private var baseQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    private func readRemote() -> [String: Entry] {
        var q = baseQuery
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data,
              let plist = try? PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any] else {
            return [:]
        }
        var out: [String: Entry] = [:]
        for (k, raw) in plist {
            guard let e = raw as? [String: Any], let ts = e["t"] as? Double else { continue }
            out[k] = Entry(value: e["v"], ts: ts)
        }
        return out
    }

    private func writeRemote(_ plist: [String: [String: Any]]) {
        guard let data = try? PropertyListSerialization.data(fromPropertyList: plist, format: .binary, options: 0) else { return }
        let update: [String: Any] = [kSecValueData as String: data]
        let status = SecItemUpdate(baseQuery as CFDictionary, update as CFDictionary)
        if status == errSecItemNotFound {
            var add = baseQuery
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
            SecItemAdd(add as CFDictionary, nil)
        }
    }

    private static func same(_ a: Any?, _ b: Any?) -> Bool {
        switch (a, b) {
        case (nil, nil): return true
        case let (x?, y?): return (x as AnyObject).isEqual(y)
        default: return false
        }
    }
}
