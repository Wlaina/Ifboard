import AppIntents
import SwiftUI
import WidgetKit

/// 控制中心（以及锁定屏幕、操作按钮）里的三个按钮，iOS 18 起可用
@main
struct IfboardControls: WidgetBundle {
    var body: some Widget {
        SyncClipboardControl()
        UploadClipboardControl()
        DownloadClipboardControl()
    }
}

struct SyncClipboardControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "io.github.wlaina.ifboard.control.sync") {
            ControlWidgetButton(action: SyncClipboardIntent()) {
                Label("同步剪贴板", systemImage: "arrow.triangle.2.circlepath")
            }
        }
        .displayName("同步剪贴板")
        .description("发出刚复制的，取回最新的。")
    }
}

struct UploadClipboardControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "io.github.wlaina.ifboard.control.upload") {
            ControlWidgetButton(action: UploadClipboardIntent()) {
                Label("上传剪贴板", systemImage: "square.and.arrow.up")
            }
        }
        .displayName("上传剪贴板")
        .description("发给其他设备。")
    }
}

struct DownloadClipboardControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "io.github.wlaina.ifboard.control.download") {
            ControlWidgetButton(action: DownloadClipboardIntent()) {
                Label("下载剪贴板", systemImage: "square.and.arrow.down")
            }
        }
        .displayName("下载剪贴板")
        .description("取回其他设备最新的一条。")
    }
}
