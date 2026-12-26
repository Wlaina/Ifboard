import Foundation

/// 功能是否可用（对齐三端共同规格 B 及安卓 `Features.kt`）。
/// 关闭或尚未配置的功能，状态面板磁贴、菜单、工具栏与分享入口里都不出现。
/// 注意：本文件同时编译进 `Ifboard`、`IfboardKeyboard`、`IfboardShare` 三个 target，
/// 因此不直接引用 `RimeDictSyncManager`（其被 `IfboardShare` 排除）。
enum FeatureAvailability {
    /// 「同步」总开关（规格 B1，存储键 `ifb_feature_sync`，默认开）
    static var syncEnabled: Bool {
        SharedSettings.shared.featureSyncEnabled
    }

    /// 文件传输总开关（规格 B3，从属于同步总开关）
    static var transferEnabled: Bool {
        syncEnabled && SharedSettings.shared.featureTransferEnabled
    }

    /// 文件传输是否可用：同步总开关与文件传输开关均开，并且已和其他设备配对
    static var transferAvailable: Bool {
        transferEnabled && ClipSyncManager.shared.isPaired
    }

    /// 本地剪贴板总开关（规格 B2，沿用 `clipboardListening`）
    static var clipboardAvailable: Bool {
        SharedSettings.shared.clipboardListening
    }

    /// 跨设备剪贴板同步磁贴/入口是否可用：同步总开关开、剪贴板总开关开，且已配对
    static var clipSyncAvailable: Bool {
        syncEnabled && clipboardAvailable && ClipSyncManager.shared.isPaired
    }

    /// 词库同步是否可用：同步总开关开，且当前主同步或备用同步具备可用后端
    static var dictSyncAvailable: Bool {
        guard syncEnabled else { return false }
        let s = SharedSettings.shared
        switch s.syncMethod {
        case .cloudflare, .selfhosted:
            if ClipSyncManager.shared.cloudAccess() != nil { return true }
        case .webdav:
            if ClipSyncManager.shared.webDavCredentials != nil { return true }
        case .onedrive:
            if OneDriveClient.shared.isLoggedIn { return true }
        case .lan:
            break
        }
        switch s.syncBackup {
        case .webdav:
            return ClipSyncManager.shared.webDavCredentials != nil
        case .onedrive:
            return OneDriveClient.shared.isLoggedIn
        case .none:
            return false
        }
    }
}
