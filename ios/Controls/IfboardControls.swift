import AppIntents
import SwiftUI
import WidgetKit

/// 控制中心（以及锁定屏幕、操作按钮）里的「同步剪贴板」按钮，iOS 18 起可用
@main
struct IfboardControls: WidgetBundle {
    var body: some Widget {
        SyncClipboardControl()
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
