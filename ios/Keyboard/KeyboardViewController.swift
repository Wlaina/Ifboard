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

    private let backdropHost = UIView()
    private let keyboard = KeyboardView()
    private let candidateBar = CandidateBarView()
    private let candidateGrid = CandidateGridView()

    override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge {
        [.left, .right, .bottom]
    }

    private var heightConstraint: NSLayoutConstraint?
    private var lastShiftTap = Date.distantPast
    private var shiftStateBeforeLastTap: ShiftState = .off
    private lazy var haptic = UIImpactFeedbackGenerator(style: .light)
    private lazy var selectionHaptic = UISelectionFeedbackGenerator()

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

    // 退格左滑批量删字状态
    private var backspaceSwipeComposingOnly = false
    private var backspaceDeletedStack: [String] = []

    override func loadView() {
        inputView = KeyboardInputView(frame: .zero, inputViewStyle: .keyboard)
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        GboardFont.registerIfNeeded()

        backdropHost.backgroundColor = .clear
        backdropHost.isOpaque = false
        backdropHost.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(backdropHost)

        keyboard.delegate = self
        keyboard.isAsciiMode = isAsciiMode
        keyboard.frostSourceView = backdropHost
        keyboard.translatesAutoresizingMaskIntoConstraints = false
        backdropHost.addSubview(keyboard)

        candidateBar.delegate = self
        candidateBar.isAsciiMode = isAsciiMode
        candidateBar.translatesAutoresizingMaskIntoConstraints = false
        backdropHost.addSubview(candidateBar)

        // 把磨砂遮罩、按键预览气泡与长按弹窗层提到候选栏上方，防止第一排（Q~P）弹出气泡被候选栏遮挡
        keyboard.overlayView.removeFromSuperview()
        keyboard.overlayView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(keyboard.overlayView)

        candidateGrid.delegate = self
        candidateGrid.isHidden = true
        candidateGrid.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(candidateGrid)

        NSLayoutConstraint.activate([
            backdropHost.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            backdropHost.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            backdropHost.topAnchor.constraint(equalTo: view.topAnchor),
            backdropHost.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            keyboard.leadingAnchor.constraint(equalTo: backdropHost.leadingAnchor),
            keyboard.trailingAnchor.constraint(equalTo: backdropHost.trailingAnchor),
            keyboard.topAnchor.constraint(equalTo: backdropHost.topAnchor),
            keyboard.bottomAnchor.constraint(equalTo: backdropHost.bottomAnchor),

            candidateBar.leadingAnchor.constraint(equalTo: backdropHost.leadingAnchor),
            candidateBar.trailingAnchor.constraint(equalTo: backdropHost.trailingAnchor),
            candidateBar.topAnchor.constraint(equalTo: backdropHost.topAnchor),
            candidateBar.heightAnchor.constraint(equalToConstant: KeyStyle.candidateBarHeight),

            keyboard.overlayView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            keyboard.overlayView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            keyboard.overlayView.topAnchor.constraint(equalTo: view.topAnchor),
            keyboard.overlayView.bottomAnchor.constraint(equalTo: view.bottomAnchor),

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
        applyInitialLayerForKeyboardType()
        if hasFullAccess {
            haptic.prepare()
            selectionHaptic.prepare()
        }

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

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        disableSystemEdgeTouchDelay()
        setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        disableSystemEdgeTouchDelay()
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        keyboard.cancelAllInteractions()
        setGridExpanded(false, animated: false)
        if engineReady && rime.isComposing() {
            rime.clearComposition()
            loadedCandidates = []
            hasMoreCandidates = false
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
            candidateGrid.updateCandidates([], hasMore: false, resetScroll: true)
            hasMarkedText = false
        }
    }

    /// 消除 iOS 系统屏幕边缘手势（如 `_UISystemGestureGateGestureRecognizer`）导致的左下角 `?123` 按住延迟：
    /// 关闭窗口与祖先视图手势识别器的 `delaysTouchesBegan`，使按住 `?123` 时 `touchesBegan` 立即送达。
    private func disableSystemEdgeTouchDelay() {
        var current: UIView? = view
        while let v = current {
            v.gestureRecognizers?.forEach { gr in
                if gr.delaysTouchesBegan {
                    gr.delaysTouchesBegan = false
                }
            }
            current = v.superview
        }
        view.window?.gestureRecognizers?.forEach { gr in
            if gr.delaysTouchesBegan {
                gr.delaysTouchesBegan = false
            }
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

    /// 对齐安卓 KeyboardWindow.onStartInput：数字/电话输入框自动进入数字层
    private func applyInitialLayerForKeyboardType() {
        switch textDocumentProxy.keyboardType ?? .default {
        case .numberPad, .phonePad, .decimalPad, .asciiCapableNumberPad:
            if keyboard.layer_ != .numbers { keyboard.layer_ = .numbers }
        default:
            if keyboard.layer_ != .letters { keyboard.layer_ = .letters }
        }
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
        keyboard.isAsciiMode = isAsciiMode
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

    /// 对齐安卓 InputWindowManager 面板过渡动画：
    /// 旧面板 90ms 淡出；新面板 260ms 上升淡入（translationY +28pt -> 0, alpha 0 -> 1, PathInterpolator(0.05, 0.7, 0.1, 1.0)）。
    private func setGridExpanded(_ expanded: Bool, animated: Bool = true) {
        let target = expanded && !loadedCandidates.isEmpty
        guard isGridExpanded != target else { return }
        isGridExpanded = target
        candidateBar.isExpanded = target

        if target {
            keyboard.cancelAllInteractions()
            if loadedCandidates.count < Self.expandCandidateBatch && hasMoreCandidates {
                loadMoreCandidates(batchSize: Self.expandCandidateBatch - loadedCandidates.count)
            }
            candidateGrid.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
            transitionPanels(from: keyboard, to: candidateGrid, animated: animated)
        } else {
            transitionPanels(from: candidateGrid, to: keyboard, animated: animated)
        }
    }

    private func transitionPanels(from outgoing: UIView, to incoming: UIView, animated: Bool) {
        outgoing.layer.removeAllAnimations()
        incoming.layer.removeAllAnimations()
        incoming.transform = .identity
        incoming.alpha = 1
        incoming.isHidden = false

        guard animated else {
            outgoing.transform = .identity
            outgoing.alpha = 1
            outgoing.isHidden = true
            return
        }

        // 旧面板 90ms 淡出（对齐 InputWindow.exitAnimation Fade duration = 90）
        UIView.animate(
            withDuration: 0.09,
            delay: 0,
            options: [.beginFromCurrentState, .curveEaseIn]
        ) {
            outgoing.alpha = 0
        } completion: { _ in
            // 仅在仍为非激活态时隐藏，避免快速连点导致误隐藏
            let shouldHide = (outgoing === self.keyboard && self.isGridExpanded) ||
                             (outgoing === self.candidateGrid && !self.isGridExpanded)
            if shouldHide {
                outgoing.isHidden = true
                outgoing.alpha = 1
            }
        }

        // 新面板 260ms 上升淡入（对齐 InputWindowManager riseIn：28dp -> 0, PathInterpolator(0.05, 0.7, 0.1, 1.0)）
        let duration: CFTimeInterval = 0.26
        let timing = AndroidMotion.emphasizedDecelerate

        let fade = CABasicAnimation(keyPath: "opacity")
        fade.fromValue = 0.0
        fade.toValue = 1.0
        fade.duration = duration
        fade.timingFunction = timing

        let slide = CABasicAnimation(keyPath: "transform.translation.y")
        slide.fromValue = 28.0
        slide.toValue = 0.0
        slide.duration = duration
        slide.timingFunction = timing

        let group = CAAnimationGroup()
        group.duration = duration
        group.animations = [fade, slide]
        group.isRemovedOnCompletion = true
        incoming.layer.add(group, forKey: "panelRiseIn")
    }

    /// 将当前组字按首选候选中途上屏（对齐安卓 CommonKeyActionListener.commitAndReset）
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

    /// 经由 Rime 处理单字符输入（对齐安卓 KeyAction.FcitxKeyAction）
    private func sendCharacterThroughRime(_ text: String, resetSingleShift: Bool) {
        let proxy = textDocumentProxy
        if isAsciiMode {
            proxy.insertText(text)
        } else if !engineReady {
            if isEngineInitializing, text.unicodeScalars.count == 1, let s = text.unicodeScalars.first, s.isASCII {
                pendingKeyEvents.append(text)
            } else {
                proxy.insertText(text)
            }
        } else if text.unicodeScalars.count == 1, let scalar = text.unicodeScalars.first, scalar.isASCII {
            let handled = rime.processKey(Int32(scalar.value), mask: 0)
            syncRimeState()
            if !handled {
                if rime.isComposing() {
                    commitCurrentCompositionIfNeeded()
                }
                proxy.insertText(text)
            }
        } else {
            commitCurrentCompositionIfNeeded()
            proxy.insertText(text)
        }

        if resetSingleShift && keyboard.shift == .once {
            keyboard.shift = .off
        }
    }

    /// 切换中/英（对齐安卓 LangSwitchBehavior.Enumerate 在雾凇拼音与英文间轮切）
    private func toggleAsciiMode() {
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
        keyboard.isAsciiMode = isAsciiMode
        if keyboard.shift != .off { keyboard.shift = .off }
        if engineReady {
            rime.setOption("ascii_mode", value: isAsciiMode)
            syncRimeState()
        }
    }

    /// 切换到指定输入模式/方案（空格或语言键长按气泡）
    private func applyInputModeChoice(_ choice: InputModeChoice) {
        switch choice {
        case .rimeIce, .flypy:
            let targetSchema: RimeSchema = (choice == .rimeIce) ? .rimeIce : .doublePinyinFlypy
            let schemaChanged = (activeSchema != targetSchema)
            activeSchema = targetSchema
            isAsciiMode = false
            SharedSettings.shared.selectedSchema = targetSchema
            SharedSettings.shared.isAsciiMode = false
            candidateBar.isAsciiMode = false
            keyboard.isAsciiMode = false
            if keyboard.shift != .off { keyboard.shift = .off }
            if engineReady {
                if schemaChanged {
                    rime.clearComposition()
                    _ = rime.selectSchema(targetSchema.rawValue)
                }
                rime.setOption("ascii_mode", value: false)
                syncRimeState()
            }
            candidateBar.showToast("已切换：\(targetSchema.shortName)")

        case .english:
            if !isAsciiMode {
                toggleAsciiMode()
            }
            candidateBar.showToast("已切换：英文")
        }
    }

    // MARK: KeyboardViewDelegate

    var returnKeyLabel: ReturnLabel {
        // 对齐安卓 ReturnKeyDrawableComponent.kt：组字中与默认均显示 Material keyboard_return 图标
        if engineReady && rime.isComposing() {
            return .icon(.keyboardReturn)
        }
        switch textDocumentProxy.returnKeyType ?? .default {
        case .google, .yahoo, .search: return .icon(.search)
        case .go, .join, .route, .continue: return .icon(.arrowForward)
        case .next: return .icon(.keyboardTab)
        case .send: return .icon(.send)
        case .done: return .icon(.done)
        default: return .icon(.keyboardReturn)
        }
    }

    /// 输入框要求"有内容才能回车"而当前为空时，回车键显示为灰色；正在组字时始终可用
    var returnKeyEnabled: Bool {
        if engineReady && rime.isComposing() { return true }
        return textDocumentProxy.enablesReturnKeyAutomatically != true || textDocumentProxy.hasText
    }

    var currentInputModeChoice: InputModeChoice {
        if isAsciiMode { return .english }
        return activeSchema == .doublePinyinFlypy ? .flypy : .rimeIce
    }

    func keyboardViewDidPressDown(_ view: KeyboardView, kind: KeyKind) {
        if hasFullAccess { haptic.impactOccurred() }
        UIDevice.current.playInputClick()
    }

    func keyboardViewDidTriggerSelectionHaptic(_ view: KeyboardView) {
        if hasFullAccess { selectionHaptic.selectionChanged() }
    }

    func keyboardView(_ view: KeyboardView, didTapLetter text: String) {
        sendCharacterThroughRime(text, resetSingleShift: true)
    }

    func keyboardView(_ view: KeyboardView, didSwipeSymbol symbol: String) {
        sendCharacterThroughRime(symbol, resetSingleShift: false)
    }

    func keyboardView(_ view: KeyboardView, didTapPunctuation raw: String) {
        sendCharacterThroughRime(raw, resetSingleShift: false)
    }

    func keyboardView(_ view: KeyboardView, didSelectPopupText text: String, directCommit: Bool) {
        if directCommit {
            commitCurrentCompositionIfNeeded()
            textDocumentProxy.insertText(text)
            if keyboard.shift == .once { keyboard.shift = .off }
        } else {
            sendCharacterThroughRime(text, resetSingleShift: true)
        }
    }

    func keyboardView(_ view: KeyboardView, didSelectCommaMenu action: CommaMenuAction) {
        switch action {
        case .emoji:
            candidateBar.showToast("表情面板暂未实现")
        case .clipboard:
            candidateBar.showToast("剪贴板面板暂未实现")
        case .settings:
            candidateBar.showToast("请在 Ifboard 主 App 中打开设置")
        }
    }

    func keyboardView(_ view: KeyboardView, didCommitDirect text: String) {
        commitCurrentCompositionIfNeeded()
        textDocumentProxy.insertText(text)
    }

    func keyboardViewDidTapShift(_ view: KeyboardView) {
        let now = Date()
        let isDoubleTap = now.timeIntervalSince(lastShiftTap) <= 0.30
        if isDoubleTap {
            // 对齐安卓 CapsKey DoubleTap -> switchCapsState(lock = true)
            view.shift = (shiftStateBeforeLastTap == .locked) ? .off : .locked
            lastShiftTap = .distantPast
        } else {
            shiftStateBeforeLastTap = view.shift
            view.shift = (view.shift == .off) ? .once : .off
            lastShiftTap = now
        }
    }

    func keyboardViewDidLongPressShift(_ view: KeyboardView) {
        // 对齐安卓 CapsKey LongPress -> switchCapsState(lock = true)
        lastShiftTap = .distantPast
        view.shift = (view.shift == .locked) ? .off : .locked
    }

    func keyboardViewDidTapBackspace(_ view: KeyboardView) {
        if engineReady && rime.isComposing() {
            _ = rime.processKey(0xff08, mask: 0)
            syncRimeState()
        } else {
            textDocumentProxy.deleteBackward()
        }
    }

    func keyboardViewDidTapSpace(_ view: KeyboardView) {
        if engineReady && rime.isComposing() {
            let handled = rime.processKey(0x0020, mask: 0)
            if !handled {
                _ = rime.selectCandidate(at: 0)
            }
            syncRimeState()
        } else {
            textDocumentProxy.insertText(" ")
        }
    }

    func keyboardViewDidTapReturn(_ view: KeyboardView) {
        if engineReady && rime.isComposing() {
            let raw = rime.rawInput() ?? rime.preedit() ?? ""
            _ = rime.processKey(0xff0d, mask: 0)
            let commit = rime.consumeCommitText()
            isUpdatingProxy = true
            if let commit, !commit.isEmpty {
                textDocumentProxy.insertText(commit)
                hasMarkedText = false
            } else if !raw.isEmpty {
                rime.clearComposition()
                textDocumentProxy.insertText(raw)
                hasMarkedText = false
            }
            isUpdatingProxy = false
            syncRimeState()
        } else {
            textDocumentProxy.insertText("\n")
        }
    }

    func keyboardViewDidTapLangSwitch(_ view: KeyboardView) {
        toggleAsciiMode()
    }

    func keyboardViewDidTapGlobe(_ view: KeyboardView) {
        advanceToNextInputMode()
    }

    func keyboardView(_ view: KeyboardView, didSelectInputMode choice: InputModeChoice) {
        applyInputModeChoice(choice)
    }

    func keyboardView(_ view: KeyboardView, didMoveCursorBy delta: Int) {
        guard delta != 0 else { return }
        if engineReady && rime.isComposing() {
            let sym: Int32 = delta < 0 ? 0xff51 : 0xff53 // Left / Right
            for _ in 0..<abs(delta) {
                _ = rime.processKey(sym, mask: 0)
            }
            syncRimeState()
        } else {
            textDocumentProxy.adjustTextPosition(byCharacterOffset: delta)
        }
    }

    func keyboardViewDidBeginBackspaceSwipe(_ view: KeyboardView) {
        backspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = engineReady && rime.isComposing()
    }

    func keyboardView(_ view: KeyboardView, didStepBackspaceSwipe delta: Int) {
        // 组字中左滑不动输入框，等松手确认后再清空整串编码（对齐安卓 Reset 状态）
        if backspaceSwipeComposingOnly { return }

        let proxy = textDocumentProxy
        if delta < 0 {
            for _ in 0..<abs(delta) {
                guard let before = proxy.documentContextBeforeInput, let last = before.last else { break }
                backspaceDeletedStack.append(String(last))
                proxy.deleteBackward()
            }
        } else if delta > 0 {
            // 未松手向右滑回：还原刚刚删掉的字符
            for _ in 0..<delta {
                guard let restored = backspaceDeletedStack.popLast() else { break }
                proxy.insertText(restored)
            }
        }
    }

    func keyboardView(_ view: KeyboardView, didEndBackspaceSwipe cancelled: Bool, totalSteps: Int) {
        if backspaceSwipeComposingOnly {
            if !cancelled && totalSteps < 0 && engineReady && rime.isComposing() {
                rime.clearComposition()
                syncRimeState()
            }
        } else if cancelled {
            while let restored = backspaceDeletedStack.popLast() {
                textDocumentProxy.insertText(restored)
            }
        }
        backspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = false
    }

    func keyboardViewDidSwipeUpBackspaceToClearAll(_ view: KeyboardView) {
        if hasFullAccess { haptic.impactOccurred() }
        // 若此前误触发过左滑，先丢弃暂存栈
        backspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = false

        if engineReady && rime.isComposing() {
            rime.clearComposition()
            syncRimeState()
        }

        let proxy = textDocumentProxy
        // 若光标后还有可见文本，先移到末尾再统一退格删除
        if let after = proxy.documentContextAfterInput, !after.isEmpty {
            proxy.adjustTextPosition(byCharacterOffset: after.count)
        }
        var deleted = 0
        while deleted < 500, let before = proxy.documentContextBeforeInput, !before.isEmpty {
            proxy.deleteBackward()
            deleted += 1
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
        toggleAsciiMode()
    }

    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView) {
        if hasFullAccess { haptic.impactOccurred() }
        let next = activeSchema.toggled
        applyInputModeChoice(next == .rimeIce ? .rimeIce : .flypy)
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
