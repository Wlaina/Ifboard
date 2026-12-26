import SwiftUI

/// 「词库与联想」里的万象语法模型：下载、进度、删除。
/// 有共享空间时 App 自己下；免费签名时记下选择，由键盘去下（两边的文件夹不通）
struct GrammarModelRow: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var installed = false
    @State private var wanted = false
    @State private var progress = ""
    @State private var task: Task<Void, Never>?
    @State private var asksDownload = false
    @State private var asksDelete = false

    private var shared: Bool { SharedSettings.shared.isAppGroupAvailable }
    private var dir: URL { SharedSettings.shared.rimeUserDataDirectory() }

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text("万象语法模型")
                Text(note)
                    .font(.footnote)
                    .foregroundColor(AppTheme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer()
            button
        }
        .onAppear(perform: reload)
        .onChange(of: scenePhase) { phase in
            if phase == .active { reload() }
        }
        .alert("下载语法模型？", isPresented: $asksDownload) {
            Button("下载") { start() }
            Button("取消", role: .cancel) {}
        } message: {
            Text(shared
                ? "约 \(GrammarModel.approximateSize)，建议连 Wi-Fi。下载时停在这一页，中断了会从断的地方接着下。"
                : "约 \(GrammarModel.approximateSize)。免费签名时由键盘自己下载：连着 Wi-Fi 打开 Ifboard 键盘，它就会开始；收起键盘会暂停，下次打开接着下。")
        }
        .alert("删除语法模型？", isPresented: $asksDelete) {
            Button("删除", role: .destructive) { remove() }
            Button("取消", role: .cancel) {}
        } message: {
            Text("打字照常，只是长句没那么准。")
        }
    }

    private var note: String {
        if installed { return progress.isEmpty ? "已装好，打长句更准" : progress }
        if !progress.isEmpty { return progress }
        if wanted { return "等键盘下载：连着 Wi-Fi 打开 Ifboard 键盘就会开始" }
        return "让长句更准，约 \(GrammarModel.approximateSize)。不下载也能打字"
    }

    @ViewBuilder private var button: some View {
        if task != nil || (wanted && !installed) {
            Button("取消") { cancel() }
                .font(.caption)
                .buttonStyle(.bordered)
        } else if installed {
            Menu {
                if shared { Button("检查更新") { start() } }
                Button("删除", role: .destructive) { asksDelete = true }
            } label: {
                Image(systemName: "ellipsis.circle")
            }
            .accessibilityLabel("语法模型选项")
        } else {
            Button("下载") { asksDownload = true }
                .font(.caption)
                .buttonStyle(.borderedProminent)
        }
    }

    private func reload() {
        let s = SharedSettings.shared
        if shared {
            installed = GrammarModel.isInstalled(in: dir)
            if !installed, task == nil, progress.isEmpty { progress = s.grammarProgress }
            return
        }
        SettingsBridge.shared.sync()
        wanted = s.grammarWanted
        installed = wanted && s.grammarProgress == "done"
        progress = s.grammarProgress == "done" ? "" : s.grammarProgress
    }

    private func start() {
        guard shared else {
            SharedSettings.shared.grammarProgress = ""
            SharedSettings.shared.grammarWanted = true
            reload()
            return
        }
        SharedSettings.shared.grammarProgress = ""
        progress = "正在连接…"
        task = Task { @MainActor in
            do {
                let updated = try await GrammarModel.shared.download(into: dir, wifiOnly: false) { state in
                    let text: String
                    switch state {
                    case .checking: text = "正在连接…"
                    case .downloading(let done, let total):
                        text = "正在下载 \(GrammarModel.megabytes(done)) / \(GrammarModel.megabytes(total))"
                    case .verifying: text = "正在核对文件…"
                    }
                    DispatchQueue.main.async { if task != nil { progress = text } }
                }
                progress = updated ? "" : "已是最新"
            } catch is CancellationError {
                progress = ""
            } catch {
                progress = error.localizedDescription
            }
            task = nil
            reload()
        }
    }

    /// 只停下载；更新到一半取消，原来那份还在
    private func cancel() {
        guard shared else { return remove() }
        task?.cancel()
        task = nil
        progress = ""
    }

    private func remove() {
        task?.cancel()
        task = nil
        progress = ""
        if shared {
            if installed { GrammarModel.delete(in: dir) }
        } else {
            SharedSettings.shared.grammarWanted = false
        }
        SharedSettings.shared.grammarProgress = ""
        reload()
    }
}
