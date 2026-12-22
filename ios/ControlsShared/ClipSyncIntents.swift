import AppIntents
import Foundation

/// 控制中心按钮、快捷指令、操作按钮都用这三个动作。
/// iOS 只让前台的程序读写剪贴板，所以动作都会先打开 Ifboard，再在里面完成。
/// 主 App 和控制中心扩展都编译这个文件：系统打开主 App 后，`perform` 在主 App 里运行。
enum ClipActionInbox {
    static let notification = Notification.Name("ifboard.clip.action")

    /// 程序刚启动、界面还没出来时先存着
    @MainActor static var pending: String?

    @MainActor static func post(_ action: String) {
        pending = action
        NotificationCenter.default.post(name: notification, object: nil)
    }

    @MainActor static func take() -> String? {
        defer { pending = nil }
        return pending
    }
}

@available(iOS 16.0, *)
struct SyncClipboardIntent: AppIntent {
    static var title: LocalizedStringResource = "同步剪贴板"
    static var description = IntentDescription("发出这台设备刚复制的内容，再取回其他设备最新的一条。")
    static var openAppWhenRun: Bool = true

    @MainActor
    func perform() async throws -> some IntentResult {
        ClipActionInbox.post("sync")
        return .result()
    }
}

@available(iOS 16.0, *)
struct UploadClipboardIntent: AppIntent {
    static var title: LocalizedStringResource = "上传剪贴板"
    static var description = IntentDescription("把这台设备的剪贴板发给其他设备。")
    static var openAppWhenRun: Bool = true

    @MainActor
    func perform() async throws -> some IntentResult {
        ClipActionInbox.post("upload")
        return .result()
    }
}

@available(iOS 16.0, *)
struct DownloadClipboardIntent: AppIntent {
    static var title: LocalizedStringResource = "下载剪贴板"
    static var description = IntentDescription("取回其他设备最新复制的内容，放进这台设备的剪贴板。")
    static var openAppWhenRun: Bool = true

    @MainActor
    func perform() async throws -> some IntentResult {
        ClipActionInbox.post("download")
        return .result()
    }
}
