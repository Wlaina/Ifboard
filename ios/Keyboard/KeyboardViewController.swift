import UIKit

/// 让 UIDevice.playInputClick() 生效：输入视图必须遵守 UIInputViewAudioFeedback
final class KeyboardInputView: UIInputView, UIInputViewAudioFeedback {
    var enableInputClicksWhenVisible: Bool { true }
}

final class KeyboardViewController: UIInputViewController,
                                    KeyboardViewDelegate,
                                    CandidateBarViewDelegate,
                                    CandidateGridViewDelegate {
    private static let rimeQueue = DispatchQueue(label: "io.github.wlaina.ifboard.rime", qos: .userInitiated)
    private static let initialCandidateBatch = 30
    private static let expandCandidateBatch = 60
    private static let pageLoadBatch = 40

    private let keyboard = KeyboardView()
    private let candidateBar = CandidateBarView()
    private let candidateGrid = CandidateGridView()

    private var heightConstraint: NSLayoutConstraint?
    private var lastShiftTap = Date.distantPast
    private lazy var haptic = UIImpactFeedbackGenerator(style: .light)

    private let rime = RimeBridge.sharedInstance()
    private var isEngineInitializing = false
    private var engineReady = false
    private var activeSchema: RimeSchema = SharedSettings.shared.selectedSchema
    private var isAsciiMode: Bool = SharedSettings.shared.isAsciiMode
    private var hasMarkedText = false
    private var isUpdatingProxy = false
    private var isGridExpanded = false

    private var loadedCandidates: [RimeCandidateItem] = []
    private var hasMoreCandidates = false
    private var pendingKeyEvents: [String] = []

    override func loadView() {
        inputView = KeyboardInputView(frame: .zero, inputViewStyle: .keyboard)
    }

    override func viewDidLoad() {
        super.viewDidLoad()

        keyboard.delegate = self
        keyboard.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(keyboard)

        candidateBar.delegate = self
        candidateBar.isAsciiMode = isAsciiMode
        candidateBar.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(candidateBar)

        candidateGrid.delegate = self
        candidateGrid.isHidden = true
        candidateGrid.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(candidateGrid)

        NSLayoutConstraint.activate([
            keyboard.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            keyboard.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            keyboard.topAnchor.constraint(equalTo: view.topAnchor),
            keyboard.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            candidateBar.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            candidateBar.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            candidateBar.topAnchor.constraint(equalTo: view.topAnchor),
            candidateBar.heightAnchor.constraint(equalToConstant: KeyStyle.candidateBarHeight),

            candidateGrid.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            candidateGrid.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            candidateGrid.topAnchor.constraint(equalTo: candidateBar.bottomAnchor),
            candidateGrid.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])

        let h = view.heightAnchor.constraint(equalToConstant: KeyboardLayout.height)
        h.priority = UILayoutPriority(999)
        h.isActive = true
        heightConstraint = h

        initializeRimeIfNeeded()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        keyboard.showGlobe = needsInputModeSwitchKey
        updateAppearance()
        if hasFullAccess { haptic.prepare() }

        // 每次弹出键盘时同步主 App 通过 App Group 写入的方案选择
        let latestSchema = SharedSettings.shared.selectedSchema
        if latestSchema != activeSchema {
            activeSchema = latestSchema
            if engineReady {
                rime.clearComposition()
                rime.selectSchema(latestSchema.rawValue)
                syncRimeState()
            }
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        setGridExpanded(false)
        if engineReady && rime.isComposing() {
            rime.clearComposition()
            loadedCandidates = []
            hasMoreCandidates = false
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
            candidateGrid.updateCandidates([], hasMore: false, resetScroll: true)
            hasMarkedText = false
        }
    }

    override func traitCollectionDidChange(_ previous: UITraitCollection?) {
        super.traitCollectionDidChange(previous)
        updateAppearance()
    }

    override func textDidChange(_ textInput: UITextInput?) {
        updateAppearance()
        keyboard.refreshReturnKey()
    }

    override func didReceiveMemoryWarning() {
        super.didReceiveMemoryWarning()
        if !isGridExpanded && loadedCandidates.count > Self.initialCandidateBatch {
            loadedCandidates = Array(loadedCandidates.prefix(Self.initialCandidateBatch))
            candidateBar.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: false)
        }
    }

    private func updateAppearance() {
        let dark = textDocumentProxy.keyboardAppearance == .dark || traitCollection.userInterfaceStyle == .dark
        if keyboard.isDark != dark { keyboard.isDark = dark }
        if candidateBar.isDark != dark { candidateBar.isDark = dark }
        if candidateGrid.isDark != dark { candidateGrid.isDark = dark }
    }

    // MARK: Rime 初始化与状态同步

    private func initializeRimeIfNeeded() {
        if rime.isReady {
            engineReady = true
            applyCurrentEngineSettings()
            return
        }
        guard !isEngineInitializing else { return }
        guard let sharedDir = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil)?.path else {
            candidateBar.showToast("未找到 Rime 词库", duration: 2.5)
            return
        }
        let userDir = SharedSettings.shared.rimeUserDataDirectory().path

        isEngineInitializing = true
        candidateBar.setPersistentStatus("词库加载中…")

        Self.rimeQueue.async { [weak self] in
            let ok = RimeBridge.sharedInstance().start(withSharedDataDir: sharedDir, userDataDir: userDir)
            DispatchQueue.main.async {
                guard let self else { return }
                self.isEngineInitializing = false
                self.candidateBar.setPersistentStatus(nil)
                self.engineReady = ok
                if ok {
                    self.applyCurrentEngineSettings()
                    self.replayPendingKeys()
                } else {
                    self.pendingKeyEvents.removeAll()
                    self.candidateBar.showToast("词库初始化失败", duration: 2.5)
                }
            }
        }
    }

    private func applyCurrentEngineSettings() {
        let desired = SharedSettings.shared.selectedSchema
        activeSchema = desired
        if rime.currentSchemaId() != desired.rawValue {
            rime.selectSchema(desired.rawValue)
        }
        rime.setOption("ascii_mode", value: isAsciiMode)
        candidateBar.isAsciiMode = isAsciiMode
    }

    private func replayPendingKeys() {
        guard !pendingKeyEvents.isEmpty else { return }
        let queued = pendingKeyEvents
        pendingKeyEvents.removeAll()
        for ch in queued {
            if isAsciiMode {
                textDocumentProxy.insertText(ch)
            } else if let scalar = ch.unicodeScalars.first, scalar.isASCII {
                _ = rime.processKey(Int32(scalar.value), mask: 0)
            }
        }
        syncRimeState()
    }

    private func syncRimeState() {
        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer { isUpdatingProxy = false }

        if let commit = rime.consumeCommitText(), !commit.isEmpty {
            proxy.insertText(commit)
            hasMarkedText = false
        }

        let composing = rime.isComposing()
        let preedit = composing ? (rime.preedit() ?? rime.rawInput()) : nil

        if let preedit, !preedit.isEmpty {
            let utf16Len = (preedit as NSString).length
            proxy.setMarkedText(preedit, selectedRange: NSRange(location: utf16Len, length: 0))
            hasMarkedText = true
        } else if hasMarkedText {
            proxy.setMarkedText("", selectedRange: NSRange(location: 0, length: 0))
            proxy.unmarkText()
            hasMarkedText = false
        }

        if composing {
            var more: ObjCBool = false
            let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
            loadedCandidates = rime.candidates(from: 0, limit: UInt(batch), hasMore: &more)
            hasMoreCandidates = more.boolValue
            candidateBar.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
            if isGridExpanded {
                candidateGrid.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
            }
        } else {
            loadedCandidates = []
            hasMoreCandidates = false
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
            if isGridExpanded {
                setGridExpanded(false)
            }
        }

        keyboard.refreshReturnKey()
    }

    private func loadMoreCandidates(batchSize: Int) {
        guard engineReady && hasMoreCandidates && rime.isComposing() else { return }
        var more: ObjCBool = false
        let next = rime.candidates(from: UInt(loadedCandidates.count), limit: UInt(batchSize), hasMore: &more)
        hasMoreCandidates = more.boolValue
        guard !next.isEmpty else { return }
        loadedCandidates.append(contentsOf: next)
        candidateBar.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: false)
        if isGridExpanded {
            candidateGrid.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: false)
        }
    }

    private func setGridExpanded(_ expanded: Bool) {
        let target = expanded && !loadedCandidates.isEmpty
        guard isGridExpanded != target else { return }
        isGridExpanded = target
        candidateBar.isExpanded = target
        candidateGrid.isHidden = !target
        if target {
            if loadedCandidates.count < Self.expandCandidateBatch && hasMoreCandidates {
                loadMoreCandidates(batchSize: Self.expandCandidateBatch - loadedCandidates.count)
            }
            candidateGrid.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
        }
    }

    /// 将当前组字按首选候选中途上屏（用于输入非 ASCII 标点前）
    private func commitCurrentCompositionIfNeeded() {
        guard engineReady && rime.isComposing() else { return }
        if !rime.commitComposition() {
            if let fallback = rime.commitTextPreview() ?? rime.rawInput() ?? rime.preedit() {
                rime.clearComposition()
                isUpdatingProxy = true
                textDocumentProxy.insertText(fallback)
                hasMarkedText = false
                isUpdatingProxy = false
            }
        }
        syncRimeState()
    }

    // MARK: KeyboardViewDelegate

    var returnKeyLabel: ReturnLabel {
        if engineReady && rime.isComposing() {
            return .text("确认")
        }
        switch textDocumentProxy.returnKeyType ?? .default {
        case .google, .yahoo, .search: return .symbol("magnifyingglass")
        case .go: return .text("前往")
        case .join: return .text("加入")
        case .next: return .text("下一项")
        case .route: return .text("路线")
        case .send: return .text("发送")
        case .done: return .text("完成")
        case .emergencyCall: return .text("紧急呼叫")
        case .continue: return .text("继续")
        default: return .symbol("return.left")
        }
    }

    /// 输入框要求"有内容才能回车"而当前为空时，回车键显示为灰色；正在组字时始终可用
    var returnKeyEnabled: Bool {
        if engineReady && rime.isComposing() { return true }
        return textDocumentProxy.enablesReturnKeyAutomatically != true || textDocumentProxy.hasText
    }

    func keyboardViewDidPressDown(_ view: KeyboardView, kind: KeyKind) {
        if hasFullAccess { haptic.impactOccurred() }
        UIDevice.current.playInputClick()
    }

    func keyboardView(_ view: KeyboardView, didTap kind: KeyKind) {
        let proxy = textDocumentProxy
        switch kind {
        case .char(let c):
            let out = view.displayText(c)
            if view.layer_ == .letters {
                if isAsciiMode {
                    proxy.insertText(out)
                } else if !engineReady {
                    if isEngineInitializing {
                        pendingKeyEvents.append(out)
                    } else {
                        proxy.insertText(out)
                    }
                } else if let scalar = out.unicodeScalars.first, scalar.isASCII {
                    let handled = rime.processKey(Int32(scalar.value), mask: 0)
                    syncRimeState()
                    if !handled && !rime.isComposing() {
                        proxy.insertText(out)
                    }
                } else {
                    proxy.insertText(out)
                }
                if view.shift == .once { view.shift = .off }
            } else {
                // 数字层 / 符号层
                if engineReady && rime.isComposing() {
                    if out.unicodeScalars.count == 1, let scalar = out.unicodeScalars.first, scalar.isASCII {
                        let handled = rime.processKey(Int32(scalar.value), mask: 0)
                        syncRimeState()
                        if !handled {
                            commitCurrentCompositionIfNeeded()
                            proxy.insertText(out)
                        }
                    } else {
                        commitCurrentCompositionIfNeeded()
                        proxy.insertText(out)
                    }
                } else {
                    proxy.insertText(out)
                }
            }

        case .space:
            if engineReady && rime.isComposing() {
                // 空格上屏第一个候选
                let handled = rime.processKey(0x0020, mask: 0)
                if !handled {
                    _ = rime.selectCandidate(at: 0)
                }
                syncRimeState()
            } else {
                proxy.insertText(" ")
                if view.layer_ != .letters { view.layer_ = .letters }
            }

        case .ret:
            if engineReady && rime.isComposing() {
                // 回车上屏原始字母串
                let raw = rime.rawInput() ?? rime.preedit() ?? ""
                _ = rime.processKey(0xff0d, mask: 0)
                let commit = rime.consumeCommitText()
                isUpdatingProxy = true
                if let commit, !commit.isEmpty {
                    proxy.insertText(commit)
                    hasMarkedText = false
                } else if !raw.isEmpty {
                    rime.clearComposition()
                    proxy.insertText(raw)
                    hasMarkedText = false
                }
                isUpdatingProxy = false
                syncRimeState()
            } else {
                proxy.insertText("\n")
            }

        case .backspace:
            if engineReady && rime.isComposing() {
                // 退格先删拼写串，拼写串删空后下次才删输入框里的字
                _ = rime.processKey(0xff08, mask: 0)
                syncRimeState()
            } else {
                proxy.deleteBackward()
            }

        case .shift:
            let now = Date()
            if now.timeIntervalSince(lastShiftTap) < 0.3 {
                view.shift = .locked
            } else {
                view.shift = view.shift == .off ? .once : .off
            }
            lastShiftTap = now

        case .layer(let l):
            view.layer_ = l

        case .globe:
            advanceToNextInputMode()

        case .emoji:
            break   // TODO: 表情面板
        }
    }

    // MARK: CandidateBarViewDelegate

    func candidateBar(_ bar: CandidateBarView, didSelectCandidateAt index: UInt) {
        selectCandidate(at: index)
    }

    func candidateBarDidToggleExpand(_ bar: CandidateBarView) {
        setGridExpanded(!isGridExpanded)
    }

    func candidateBarDidTapModeSwitch(_ bar: CandidateBarView) {
        if hasFullAccess { haptic.impactOccurred() }
        // 切到英文模式前，如果正在组字，先把原始编码上屏
        if !isAsciiMode && engineReady && rime.isComposing() {
            let raw = rime.rawInput() ?? rime.preedit() ?? ""
            rime.clearComposition()
            if !raw.isEmpty {
                isUpdatingProxy = true
                textDocumentProxy.insertText(raw)
                hasMarkedText = false
                isUpdatingProxy = false
            }
        }
        isAsciiMode.toggle()
        SharedSettings.shared.isAsciiMode = isAsciiMode
        candidateBar.isAsciiMode = isAsciiMode
        if engineReady {
            rime.setOption("ascii_mode", value: isAsciiMode)
            syncRimeState()
        }
    }

    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView) {
        if hasFullAccess { haptic.impactOccurred() }
        let next = activeSchema.toggled
        activeSchema = next
        SharedSettings.shared.selectedSchema = next
        if engineReady {
            rime.clearComposition()
            _ = rime.selectSchema(next.rawValue)
            rime.setOption("ascii_mode", value: isAsciiMode)
            syncRimeState()
        }
        candidateBar.showToast("已切换：\(next.shortName)")
    }

    func candidateBarNeedsMoreCandidates(_ bar: CandidateBarView) {
        loadMoreCandidates(batchSize: Self.pageLoadBatch)
    }

    // MARK: CandidateGridViewDelegate

    func candidateGrid(_ grid: CandidateGridView, didSelectCandidateAt index: UInt) {
        selectCandidate(at: index)
    }

    func candidateGridNeedsMoreCandidates(_ grid: CandidateGridView) {
        loadMoreCandidates(batchSize: Self.expandCandidateBatch)
    }

    private func selectCandidate(at index: UInt) {
        guard engineReady else { return }
        if hasFullAccess { haptic.impactOccurred() }
        if rime.selectCandidate(at: index) {
            syncRimeState()
        }
    }
}
