import Foundation

/// 从现有的 `ClipSyncManager` 与 `SharedSettings`（由 `SettingsBridge` 跨进程同步）组装中继文件存储访问凭证，不另存配置。
/// 规格 A3 & B1：中转地址仅在同步总开关开启且主同步是 Cloudflare 或自建中继时生效。
extension ClipSyncManager {
    /// 当前主同步走中继、中转地址已填且已配对时返回可用的 `CloudStoreAccess`，否则返回 `nil`
    func cloudAccess() -> CloudStoreAccess? {
        guard SharedSettings.shared.featureSyncEnabled,
              let wss = relayBase,
              let keys = currentKeys() else {
            return nil
        }
        let https = CloudStoreAccess.httpsBase(fromRelayBase: wss)
        return CloudStoreAccess(
            baseUrl: https,
            room: keys.room,
            store: keys.store,
            token: keys.token,
            dev: deviceId
        )
    }
}
