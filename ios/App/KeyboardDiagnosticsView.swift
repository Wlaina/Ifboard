import SwiftUI
import UIKit

/// 「键盘几何诊断」：显示键盘每次弹出时记录的系统尺寸（见 Keyboard/KeyboardLayoutDiagnostics.swift），
/// 用来对比键盘上方「有玻璃顶冠 / 没有顶冠」两种状态。只含尺寸数字，不含任何输入内容。
struct KeyboardDiagnosticsView: View {
    @State private var records: [String] = []
    @State private var copied = false

    private static let key = "ifboard.diag.layout"

    var body: some View {
        List {
            Section {
                Text("在出现问题的 App 里弹出一次键盘，再在正常的 App 里弹出一次，然后回到这里点「复制全部」发给开发者。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button {
                    UIPasteboard.general.string = records.joined(separator: "\n\n")
                    copied = true
                } label: {
                    Label(copied ? "已复制" : "复制全部", systemImage: copied ? "checkmark" : "doc.on.doc")
                }
                .disabled(records.isEmpty)
                Button(role: .destructive) {
                    UserDefaults.standard.removeObject(forKey: Self.key)
                    SettingsBridge.shared.sync()
                    reload()
                } label: {
                    Label("清空记录", systemImage: "trash")
                }
                .disabled(records.isEmpty)
            }
            Section("最近 \(records.count) 条（新的在下面）") {
                if records.isEmpty {
                    Text("还没有记录：先切到 Ifboard 键盘弹出一次").foregroundStyle(.secondary)
                }
                ForEach(Array(records.enumerated()), id: \.offset) { _, r in
                    Text(r)
                        .font(.system(size: 11, design: .monospaced))
                        .textSelection(.enabled)
                }
            }
        }
        .navigationTitle("键盘几何诊断")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear(perform: reload)
        .refreshable { reload() }
    }

    private func reload() {
        _ = SettingsBridge.shared.sync()
        records = UserDefaults.standard.stringArray(forKey: Self.key) ?? []
        copied = false
    }
}
