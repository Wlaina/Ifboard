import Foundation

/// 键盘这边管语法模型：免费签名时照 App 里的选择自己下载或删除；万一模型让键盘反复中断，自动关掉
enum GrammarModelKeeper {
    private static var task: Task<Void, Never>?
    private static var onText: ((String) -> Void)?
    private static var onChange: (() -> Void)?
    /// 这次启动里失败过就不再反复试，下次键盘重新启动再说
    private static var gaveUp = false

    private static var dir: URL { SharedSettings.shared.rimeUserDataDirectory() }

    /// 每次弹出键盘、或 App 改了设置后叫一次（主线程）
    static func update(hasFullAccess: Bool, onText: @escaping (String) -> Void, onChange: @escaping () -> Void) {
        self.onText = onText
        self.onChange = onChange
        let s = SharedSettings.shared
        // 有共享空间时 App 直接下到同一个文件夹，键盘不用管
        guard !s.isAppGroupAvailable else { return }
        if !s.grammarWanted {
            task?.cancel()
            gaveUp = false
            if GrammarModel.isInstalled(in: dir) {
                GrammarModel.delete(in: dir)
                onChange()
            }
            if !s.grammarProgress.isEmpty, !s.grammarProgress.hasPrefix("已自动关掉") { report("") }
            return
        }
        if GrammarModel.isInstalled(in: dir) {
            if s.grammarProgress != "done" { report("done") }
            return
        }
        guard hasFullAccess else {
            report("键盘需要打开「允许完全访问」才能下载")
            return
        }
        guard task == nil, !gaveUp else { return }
        task = Task.detached(priority: .utility) {
            var shown: Int64 = -1
            var result = "done"
            do {
                try await GrammarModel.shared.download(into: dir, wifiOnly: true) { state in
                    guard case .downloading(let done, let total) = state, total > 0 else { return }
                    // 每一成说一次，免得一直占着候选栏
                    let tenth = done * 10 / total
                    guard tenth != shown else { return }
                    shown = tenth
                    let text = "正在下载语法模型 \(tenth * 10)%"
                    DispatchQueue.main.async {
                        report(text)
                        Self.onText?(text)
                    }
                }
            } catch is CancellationError {
                result = ""
            } catch {
                result = error.localizedDescription
            }
            let outcome = result
            await MainActor.run {
                task = nil
                guard SharedSettings.shared.grammarWanted else { return }
                gaveUp = outcome != "done"
                report(outcome)
                Self.onText?(outcome == "done" ? "语法模型已就绪" : "语法模型：\(outcome)")
                if outcome == "done" { Self.onChange?() }
            }
        }
    }

    private static func report(_ text: String) {
        guard SharedSettings.shared.grammarProgress != text else { return }
        SharedSettings.shared.grammarProgress = text
        SettingsBridge.shared.syncInBackground()
    }

    // MARK: 保险

    private static let trialKey = "ifboard.local.grammar_trial"

    /// 启动引擎前记一笔，键盘好好收起或用了一会儿就划掉。连着三次没划掉，说明键盘一开就断，把模型去掉
    static func engineWillStart() {
        guard GrammarModel.isInstalled(in: dir) else { return }
        let d = UserDefaults.standard
        let n = d.integer(forKey: trialKey)
        if n >= 3 {
            GrammarModel.delete(in: dir)
            d.removeObject(forKey: trialKey)
            DispatchQueue.main.async {
                SharedSettings.shared.grammarWanted = false
                report("已自动关掉：这台手机带着它时键盘会中断")
            }
            return
        }
        d.set(n + 1, forKey: trialKey)
        DispatchQueue.main.asyncAfter(deadline: .now() + 8) { engineIsFine() }
    }

    static func engineIsFine() {
        if UserDefaults.standard.object(forKey: trialKey) != nil {
            UserDefaults.standard.removeObject(forKey: trialKey)
        }
    }
}
