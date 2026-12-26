#if DEBUG
import SwiftUI
import UIKit
import WebKit

/// 只给云端自动测试用：干净的输入框，弹出键盘后由测试点按键、读内容。正式版不编译这个文件。
/// - IFB_TYPING：输入框类型，text / password / url / search / send / web（网页里的输入框，光标变化比原生的慢半拍，和聊天软件更像）
/// - IFB_SET：先改好的设置，写成 `键=值`，用 | 隔开；true/false 当开关，整数当数字，其余当文字
enum DebugTyping {
    static let kind = ProcessInfo.processInfo.environment["IFB_TYPING"]

    static func applySettings() {
        // IFB_KEEP：上一个版本留下的设置原样用，看更新后变没变
        guard kind != nil, ProcessInfo.processInfo.environment["IFB_KEEP"] == nil else { return }
        // 上一项用例改过的设置、切到的英文都不能带到这一项
        SharedSettings.shared.debugReset()
        for pair in (ProcessInfo.processInfo.environment["IFB_SET"] ?? "").split(separator: "|") {
            guard let eq = pair.firstIndex(of: "=") else { continue }
            let key = String(pair[..<eq]), raw = String(pair[pair.index(after: eq)...])
            let value: Any
            switch raw {
            case "true": value = true
            case "false": value = false
            default: value = Int(raw) ?? raw
            }
            SharedSettings.shared.debugSet(key, value)
        }
        SharedSettings.shared.reloadHotCache()
        SharedSettings.shared.reloadPolishHotCache()
        if let rawCompletions = ProcessInfo.processInfo.environment["IFB_COMPLETIONS"] {
            let text = rawCompletions.replacingOccurrences(of: "\\n", with: "\n")
            let dir = SharedSettings.shared.rimeUserDataDirectory()
            try? WordLearner.shared.writeManualText(text, in: dir)
            if !SharedSettings.shared.isAppGroupAvailable {
                SharedSettings.shared.personalCompletionsBridgeText = text
                SettingsBridge.shared.sync()
            }
        }
    }
}

struct DebugTypingView: View {
    let kind: String

    var body: some View {
        VStack(spacing: 12) {
            Text(SharedSettings.shared.isAppGroupAvailable ? "group ok" : "group missing")
                .font(.caption2)
            Field(kind: kind)
                .frame(height: 130)
                .overlay(RoundedRectangle(cornerRadius: 8).stroke(Color.gray))
                .padding(.horizontal, 12)
            Spacer()
        }
        .padding(.top, 8)
    }

    private struct Field: UIViewRepresentable {
        let kind: String

        func makeUIView(context: Context) -> UIView {
            let focus: UIView
            if kind == "web" {
                let v = WKWebView()
                v.loadHTMLString("""
                <meta name=viewport content="width=device-width,initial-scale=1"><textarea aria-label=typing autocapitalize=off autocorrect=off \
                style="width:100%;height:100px;font-size:20px;border:0"></textarea>
                """, baseURL: nil)
                return v
            }
            if kind == "text" {
                let v = UITextView()
                v.font = .systemFont(ofSize: 20)
                v.autocorrectionType = .no
                focus = v
            } else {
                let v = UITextField()
                v.font = .systemFont(ofSize: 20)
                v.autocorrectionType = .no
                v.isSecureTextEntry = kind == "password"
                if kind == "url" { v.keyboardType = .URL }
                if kind == "search" { v.returnKeyType = .search }
                if kind == "send" { v.returnKeyType = .send }
                focus = v
            }
            focus.accessibilityIdentifier = "typing"
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { focus.becomeFirstResponder() }
            return focus
        }

        func updateUIView(_ uiView: UIView, context: Context) {}
    }
}
#endif
