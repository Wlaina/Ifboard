import ObjectiveC
import UIKit

/// 让 UIDevice.playInputClick() 生效：输入视图必须遵守 UIInputViewAudioFeedback
final class KeyboardInputView: UIInputView, UIInputViewAudioFeedback {
    var enableInputClicksWhenVisible: Bool { true }
}

final class KeyboardViewController: UIInputViewController,
                                    KeyboardViewDelegate,
                                    CandidateBarViewDelegate,
                                    CandidateGridViewDelegate,
                                    StatusPanelViewDelegate,
                                    ClipboardPanelViewDelegate {
    private static let rimeQueue = DispatchQueue(label: "io.github.wlaina.ifboard.rime", qos: .userInitiated)
    private static let initialCandidateBatch = 30
    private static let expandCandidateBatch = 60
    private static let pageLoadBatch = 40

    private let backdropHost = UIView()
    private let keyboard = KeyboardView()
    private let candidateBar = CandidateBarView()
    private let candidateGrid = CandidateGridView()
    private let statusPanel = StatusPanelView()
    private let clipboardPanel = ClipboardPanelView()

    override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge {
        [.left, .right, .bottom]
    }

    private var heightConstraint: NSLayoutConstraint?
    private var lastShiftTap = Date.distantPast
    private var shiftStateBeforeLastTap: ShiftState = .off
    private lazy var haptic = UIImpactFeedbackGenerator(style: .light)
    private lazy var selectionHaptic = UISelectionFeedbackGenerator()

    private let rime = RimeBridge.sharedInstance()
    private let autoSpaceEngine = AutoSpaceEngine()
    private let englishAssist = EnglishAssist()

    private var isEngineInitializing = false
    private var engineReady = false
    private var appliedRimeReloadToken: Int = SharedSettings.shared.rimeDataReloadToken
    private var activeSchema: RimeSchema = SharedSettings.shared.selectedSchema
    private var isAsciiMode: Bool = SharedSettings.shared.isAsciiMode
    private var hasMarkedText = false
    private var isUpdatingProxy = false
    private var isGridExpanded = false
    private var isStatusPanelOpen = false
    private var isClipboardPanelOpen = false
    private var passwordNumberRowCollapsed = false

    private struct ThemeSignature: Equatable {
        let isDark: Bool
        let style: KeyboardThemeStyle
        let seedARGB: UInt32
    }
    private var appliedThemeSignature: ThemeSignature?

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

        statusPanel.delegate = self
        statusPanel.isHidden = true
        statusPanel.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(statusPanel)

        clipboardPanel.delegate = self
        clipboardPanel.isHidden = true
        clipboardPanel.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(clipboardPanel)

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

            statusPanel.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            statusPanel.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            statusPanel.topAnchor.constraint(equalTo: candidateBar.bottomAnchor),
            statusPanel.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            clipboardPanel.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            clipboardPanel.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            clipboardPanel.topAnchor.constraint(equalTo: candidateBar.bottomAnchor),
            clipboardPanel.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])

        let h = view.heightAnchor.constraint(equalToConstant: KeyboardLayout.height)
        h.priority = UILayoutPriority(999)
        h.isActive = true
        heightConstraint = h

        applySharedUserSettings()
        bindClipSyncCallbacks()
        initializeRimeIfNeeded()
    }

    private func bindClipSyncCallbacks() {
        ClipSyncManager.shared.onStatusChanged = { [weak self] _ in
            guard let self else { return }
            self.refreshStatusPanelItems()
            self.clipboardPanel.refreshSyncChip()
        }
        ClipSyncManager.shared.onHistoryChanged = { [weak self] in
            guard let self else { return }
            if self.isClipboardPanelOpen {
                self.clipboardPanel.reloadData()
            }
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        keyboard.showGlobe = needsInputModeSwitchKey
        autoSpaceEngine.reset()
        englishAssist.reset()
        passwordNumberRowCollapsed = false
        setStatusPanelOpen(false, animated: false)
        setClipboardPanelOpen(false, animated: false)
        clipboardPanel.hasFullAccess = hasFullAccess
        applySharedUserSettings()
        updateAppearance()
        applyInitialLayerForKeyboardType()
        refreshPasswordNumberRow()
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.prepare()
            selectionHaptic.prepare()
        }

        // 每次弹出键盘时同步主 App 通过 App Group 写入的方案、Rime 开关与最新同步词库
        if engineReady {
            let latestToken = SharedSettings.shared.rimeDataReloadToken
            if latestToken != appliedRimeReloadToken {
                appliedRimeReloadToken = latestToken
                reloadRimeEngineAfterSync()
            } else {
                syncSchemaAndOptionsToEngine()
            }
        }
        updateAutoCaps()

        // 键盘弹出时读一次系统剪贴板并异步执行一次剪贴板同步（严格超时，不卡键盘）
        ClipSyncManager.shared.onKeyboardWillAppear(hasFullAccess: hasFullAccess)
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
        setStatusPanelOpen(false, animated: false)
        setClipboardPanelOpen(false, animated: false)
        autoSpaceEngine.reset()
        englishAssist.reset()
        if engineReady && rime.isComposing() {
            rime.clearComposition()
            loadedCandidates = []
            hasMoreCandidates = false
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
            candidateGrid.updateCandidates([], hasMore: false, resetScroll: true)
            hasMarkedText = false
        }
        if engineReady {
            let sharedPath = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil)?.path
            let userURL = SharedSettings.shared.rimeUserDataDirectory()
            RimeDictSyncManager.shared.onKeyboardWillDisappear(
                rime: rime,
                rimeQueue: Self.rimeQueue,
                sharedDataPath: sharedPath,
                userDataURL: userURL,
                hasFullAccess: hasFullAccess
            )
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
        refreshPasswordNumberRow()
        if !isUpdatingProxy {
            // 宿主主动移动光标或切换输入框：安全清除自动空格与自动更正撤销上下文
            autoSpaceEngine.reset()
            englishAssist.reset()
            updateAutoCaps()
        }
    }

    override func didReceiveMemoryWarning() {
        super.didReceiveMemoryWarning()
        if !isGridExpanded && loadedCandidates.count > Self.initialCandidateBatch {
            loadedCandidates = Array(loadedCandidates.prefix(Self.initialCandidateBatch))
            candidateBar.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: false)
        }
    }

    // MARK: 设置同步与外观刷新

    private func applySharedUserSettings() {
        let s = SharedSettings.shared
        keyboard.keepLettersUppercase = s.keepLettersUppercase
        keyboard.popupOnKeyPress = s.popupOnKeyPress
        keyboard.swipeSymbolDirection = s.swipeSymbolDirection
        keyboard.longPressDelay = TimeInterval(s.longPressDelayMs) / 1000.0
        keyboard.spaceSwipeMoveCursor = s.spaceSwipeMoveCursor
        keyboard.spaceLongPressBehavior = s.spaceLongPressBehavior
        keyboard.showLangSwitchKey = s.showLangSwitchKey
        keyboard.expandKeypressArea = s.expandKeypressArea

        candidateBar.expandToolbar = s.expandToolbarByDefault
        candidateBar.disableAnimation = s.disableAnimation
        refreshStatusPanelItems()
    }

    private func updateAppearance(force: Bool = false) {
        let s = SharedSettings.shared
        let dark: Bool
        switch s.themeAppearance {
        case .light:
            dark = false
        case .dark:
            dark = true
        case .system:
            dark = textDocumentProxy.keyboardAppearance == .dark || traitCollection.userInterfaceStyle == .dark
        }
        let sig = ThemeSignature(isDark: dark, style: s.themeStyle, seedARGB: s.themeCustomSeedARGB)
        let changed = force || (appliedThemeSignature != sig)
        appliedThemeSignature = sig

        if keyboard.isDark != dark { keyboard.isDark = dark }
        if candidateBar.isDark != dark { candidateBar.isDark = dark }
        if candidateGrid.isDark != dark { candidateGrid.isDark = dark }
        if statusPanel.isDark != dark { statusPanel.isDark = dark }
        if clipboardPanel.isDark != dark { clipboardPanel.isDark = dark }

        if changed {
            keyboard.refreshTheme()
            candidateBar.refreshTheme()
            candidateGrid.refreshTheme()
            statusPanel.refreshTheme()
            clipboardPanel.refreshTheme()
        }
    }

    /// 对齐安卓 KeyboardWindow.onStartInput：数字/电话输入框自动进入数字层；普通框遵循 reset_keyboard_on_focus_change
    private func applyInitialLayerForKeyboardType() {
        switch textDocumentProxy.keyboardType ?? .default {
        case .numberPad, .phonePad, .decimalPad, .asciiCapableNumberPad:
            if keyboard.layer_ != .numbers { keyboard.layer_ = .numbers }
        default:
            if SharedSettings.shared.resetKeyboardOnFocusChange, keyboard.layer_ != .letters {
                keyboard.layer_ = .letters
            }
        }
    }

    private func refreshPasswordNumberRow() {
        let isPassword = (textDocumentProxy.isSecureTextEntry == true)
        let shouldShow = SharedSettings.shared.toolbarNumRowOnPassword &&
            isPassword &&
            !passwordNumberRowCollapsed &&
            keyboard.layer_ != .numbers
        candidateBar.showPasswordNumberRow = shouldShow
    }

    private func updateAutoCaps() {
        guard keyboard.layer_ == .letters else { return }
        let shouldCap = englishAssist.shouldAutoCap(proxy: textDocumentProxy, isAsciiMode: isAsciiMode)
        keyboard.setAutoCaps(shouldCap)
    }

    private func refreshStatusPanelItems() {
        let s = SharedSettings.shared
        let sync = ClipSyncManager.shared
        let items = StatusPanelView.buildOrderedItems(
            autoSpace: s.autoSpaceAfterPeriod,
            clipSyncEnabled: sync.isEnabled,
            clipSyncShortState: sync.shortState(),
            traditionalization: s.rimeTraditionalization,
            fullShape: s.rimeFullShape,
            emoji: s.rimeEmoji,
            asciiPunct: s.rimeAsciiPunct,
            searchSingleChar: s.rimeSearchSingleChar,
            schema: activeSchema,
            savedOrder: s.statusAreaOrder
        )
        statusPanel.update(items: items, currentSchema: activeSchema)
    }

    // MARK: Rime 初始化与状态同步

    private func initializeRimeIfNeeded() {
        if rime.isReady {
            engineReady = true
            syncSchemaAndOptionsToEngine()
            return
        }
        guard !isEngineInitializing else { return }
        guard let sharedDir = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil)?.path else {
            candidateBar.showToast("未找到 Rime 词库", duration: 2.5)
            return
        }
        let userDirURL = SharedSettings.shared.rimeUserDataDirectory()
        let userDir = userDirURL.path
        _ = RimeDictSyncManager.shared.ensureInstallationId()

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
                    self.appliedRimeReloadToken = SharedSettings.shared.rimeDataReloadToken
                    self.syncSchemaAndOptionsToEngine()
                    self.replayPendingKeys()
                } else {
                    self.pendingKeyEvents.removeAll()
                    self.candidateBar.showToast("词库初始化失败", duration: 2.5)
                }
            }
        }
    }

    private func reloadRimeEngineAfterSync() {
        guard !isEngineInitializing else { return }
        guard let sharedDir = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil)?.path else { return }
        let userDir = SharedSettings.shared.rimeUserDataDirectory().path
        isEngineInitializing = true
        Self.rimeQueue.async { [weak self] in
            let ok = RimeBridge.sharedInstance().restart(withSharedDataDir: sharedDir, userDataDir: userDir)
            DispatchQueue.main.async {
                guard let self else { return }
                self.isEngineInitializing = false
                self.engineReady = ok
                if ok {
                    self.syncSchemaAndOptionsToEngine()
                }
            }
        }
    }

    private func syncSchemaAndOptionsToEngine() {
        let s = SharedSettings.shared
        let desired = s.selectedSchema
        let schemaChanged = (activeSchema != desired)
        activeSchema = desired
        if rime.currentSchemaId() != desired.rawValue {
            rime.clearComposition()
            _ = rime.selectSchema(desired.rawValue)
        }
        applyAllRimeOptions()
        candidateBar.isAsciiMode = isAsciiMode
        keyboard.isAsciiMode = isAsciiMode
        refreshStatusPanelItems()
        if schemaChanged {
            syncRimeState()
        }
    }

    private func applyAllRimeOptions() {
        let s = SharedSettings.shared
        rime.setOption("ascii_mode", value: isAsciiMode)
        rime.setOption("ascii_punct", value: s.rimeAsciiPunct)
        rime.setOption("full_shape", value: s.rimeFullShape)
        rime.setOption("traditionalization", value: s.rimeTraditionalization)
        rime.setOption("emoji", value: s.rimeEmoji)
        rime.setOption("search_single_char", value: s.rimeSearchSingleChar)
    }

    private func replayPendingKeys() {
        guard !pendingKeyEvents.isEmpty else { return }
        let queued = pendingKeyEvents
        pendingKeyEvents.removeAll()
        for ch in queued {
            if isAsciiMode {
                insertProcessedText(ch, allowAutoSpace: true)
            } else if let scalar = ch.unicodeScalars.first, scalar.isASCII {
                _ = rime.processKey(Int32(scalar.value), mask: 0)
            }
        }
        syncRimeState()
    }

    /// 统一文本上屏入口：经过「. ,」后自动加空格引擎处理后再写入 `textDocumentProxy`
    private func insertProcessedText(_ raw: String, allowAutoSpace: Bool) {
        guard !raw.isEmpty else { return }
        let proxy = textDocumentProxy
        let prevUpdating = isUpdatingProxy
        isUpdatingProxy = true
        defer { isUpdatingProxy = prevUpdating }

        if allowAutoSpace {
            let final = autoSpaceEngine.processCommit(
                raw,
                proxy: proxy,
                enabled: SharedSettings.shared.autoSpaceAfterPeriod,
                isAsciiMode: isAsciiMode
            )
            if let textToInsert = final, !textToInsert.isEmpty {
                proxy.insertText(textToInsert)
            }
        } else {
            autoSpaceEngine.reset()
            proxy.insertText(raw)
        }
    }

    private func syncRimeState() {
        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            updateAutoCaps()
        }

        if let commit = rime.consumeCommitText(), !commit.isEmpty {
            hasMarkedText = false
            // Rime 上屏同样经过自动空格处理（如英文标点模式下的「你好.」或直接放行的半角「.」「,」）
            insertProcessedText(commit, allowAutoSpace: true)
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
            if isStatusPanelOpen {
                setStatusPanelOpen(false, animated: !SharedSettings.shared.disableAnimation)
            }
            if isClipboardPanelOpen {
                setClipboardPanelOpen(false, animated: !SharedSettings.shared.disableAnimation)
            }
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

    // MARK: 面板切换（展开候选网格 / 状态面板）

    /// 对齐安卓 InputWindowManager 面板过渡动画：
    /// 旧面板 90ms 淡出；新面板 260ms 上升淡入（translationY +28pt -> 0, alpha 0 -> 1, PathInterpolator(0.05, 0.7, 0.1, 1.0)）。
    private func setGridExpanded(_ expanded: Bool, animated: Bool = true) {
        let target = expanded && !loadedCandidates.isEmpty
        guard isGridExpanded != target else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        if target && isStatusPanelOpen {
            setStatusPanelOpen(false, animated: false)
        }
        if target && isClipboardPanelOpen {
            setClipboardPanelOpen(false, animated: false)
        }
        isGridExpanded = target
        candidateBar.isExpanded = target

        if target {
            keyboard.cancelAllInteractions()
            if loadedCandidates.count < Self.expandCandidateBatch && hasMoreCandidates {
                loadMoreCandidates(batchSize: Self.expandCandidateBatch - loadedCandidates.count)
            }
            candidateGrid.updateCandidates(loadedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
            transitionPanels(from: keyboard, to: candidateGrid, animated: useAnim)
        } else {
            transitionPanels(from: candidateGrid, to: keyboard, animated: useAnim)
        }
    }

    private func setStatusPanelOpen(_ open: Bool, animated: Bool = true) {
        guard isStatusPanelOpen != open else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        if open && isGridExpanded {
            setGridExpanded(false, animated: false)
        }
        if open && isClipboardPanelOpen {
            setClipboardPanelOpen(false, animated: false)
        }
        isStatusPanelOpen = open
        candidateBar.isStatusPanelOpen = open
        statusPanel.hideOverlays()

        if open {
            keyboard.cancelAllInteractions()
            refreshStatusPanelItems()
            transitionPanels(from: keyboard, to: statusPanel, animated: useAnim)
        } else {
            transitionPanels(from: statusPanel, to: keyboard, animated: useAnim)
        }
    }

    private func setClipboardPanelOpen(_ open: Bool, animated: Bool = true) {
        guard isClipboardPanelOpen != open else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        if open && isGridExpanded {
            setGridExpanded(false, animated: false)
        }
        if open && isStatusPanelOpen {
            setStatusPanelOpen(false, animated: false)
        }
        isClipboardPanelOpen = open
        candidateBar.isClipboardPanelOpen = open
        clipboardPanel.hideOverlays()

        if open {
            keyboard.cancelAllInteractions()
            clipboardPanel.hasFullAccess = hasFullAccess
            ClipSyncManager.shared.refreshLocalClipboard(hasFullAccess: hasFullAccess)
            clipboardPanel.reloadData()
            transitionPanels(from: keyboard, to: clipboardPanel, animated: useAnim)
        } else {
            transitionPanels(from: clipboardPanel, to: keyboard, animated: useAnim)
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
            let shouldHide: Bool
            if outgoing === self.keyboard {
                shouldHide = self.isGridExpanded || self.isStatusPanelOpen || self.isClipboardPanelOpen
            } else if outgoing === self.candidateGrid {
                shouldHide = !self.isGridExpanded
            } else if outgoing === self.statusPanel {
                shouldHide = !self.isStatusPanelOpen
            } else if outgoing === self.clipboardPanel {
                shouldHide = !self.isClipboardPanelOpen
            } else {
                shouldHide = true
            }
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
        englishAssist.onOtherKeyInput()
        if isAsciiMode {
            insertProcessedText(text, allowAutoSpace: true)
        } else if !engineReady {
            if isEngineInitializing, text.unicodeScalars.count == 1, let s = text.unicodeScalars.first, s.isASCII {
                pendingKeyEvents.append(text)
            } else {
                insertProcessedText(text, allowAutoSpace: true)
            }
        } else if text.unicodeScalars.count == 1, let scalar = text.unicodeScalars.first, scalar.isASCII {
            let handled = rime.processKey(Int32(scalar.value), mask: 0)
            syncRimeState()
            if !handled {
                if rime.isComposing() {
                    commitCurrentCompositionIfNeeded()
                }
                insertProcessedText(text, allowAutoSpace: true)
            }
        } else {
            commitCurrentCompositionIfNeeded()
            insertProcessedText(text, allowAutoSpace: true)
        }

        if resetSingleShift && keyboard.shift == .once {
            keyboard.setManualShift(.off)
        }
        updateAutoCaps()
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
        englishAssist.reset()
        SharedSettings.shared.isAsciiMode = isAsciiMode
        candidateBar.isAsciiMode = isAsciiMode
        keyboard.isAsciiMode = isAsciiMode
        if keyboard.shift != .off { keyboard.setManualShift(.off) }
        if engineReady {
            rime.setOption("ascii_mode", value: isAsciiMode)
            syncRimeState()
        }
        updateAutoCaps()
    }

    /// 切换到指定输入模式/方案（空格或语言键长按气泡 / 状态面板方案切换）
    private func applyInputModeChoice(_ choice: InputModeChoice) {
        switch choice {
        case .rimeIce, .flypy:
            let targetSchema: RimeSchema = (choice == .rimeIce) ? .rimeIce : .doublePinyinFlypy
            let schemaChanged = (activeSchema != targetSchema)
            activeSchema = targetSchema
            isAsciiMode = false
            englishAssist.reset()
            SharedSettings.shared.selectedSchema = targetSchema
            SharedSettings.shared.isAsciiMode = false
            candidateBar.isAsciiMode = false
            keyboard.isAsciiMode = false
            if keyboard.shift != .off { keyboard.setManualShift(.off) }
            if engineReady {
                if schemaChanged {
                    rime.clearComposition()
                    _ = rime.selectSchema(targetSchema.rawValue)
                }
                applyAllRimeOptions()
                syncRimeState()
            }
            refreshStatusPanelItems()
            candidateBar.showToast("已切换：\(targetSchema.shortName)")

        case .english:
            if !isAsciiMode {
                toggleAsciiMode()
            }
            candidateBar.showToast("已切换：英文")
        }
    }

    /// 通过 Responder Chain 尝试打开主 App（严格遵守 `APPLICATION_EXTENSION_API_ONLY: YES`，不引用 UIApplication.shared）
    @discardableResult
    private func openHostApp(route: String) -> Bool {
        guard hasFullAccess, let url = URL(string: "ifboard://\(route)") else { return false }
        let openOptionsSelector = NSSelectorFromString("openURL:options:completionHandler:")
        let openSelector = NSSelectorFromString("openURL:")
        var responder: UIResponder? = self
        while let current = responder {
            if current.responds(to: openOptionsSelector),
               let method = class_getInstanceMethod(type(of: current), openOptionsSelector) {
                typealias OpenWithOptionsIMP = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, Any?) -> Void
                let fn = unsafeBitCast(method_getImplementation(method), to: OpenWithOptionsIMP.self)
                fn(current, openOptionsSelector, url as NSURL, [:], nil)
                return true
            }
            if current.responds(to: openSelector) {
                _ = current.perform(openSelector, with: url)
                return true
            }
            responder = current.next
        }
        return false
    }

    private func triggerKeyPressFeedback() {
        let s = SharedSettings.shared
        if hasFullAccess && s.hapticOnKeyPress {
            haptic.impactOccurred()
        }
        if s.soundOnKeyPress {
            UIDevice.current.playInputClick()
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
        triggerKeyPressFeedback()
        if case .layer = kind {
            DispatchQueue.main.async { [weak self] in
                self?.refreshPasswordNumberRow()
            }
        }
    }

    func keyboardViewDidTriggerSelectionHaptic(_ view: KeyboardView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            selectionHaptic.selectionChanged()
        }
    }

    func keyboardViewDidTriggerRepeatHaptic(_ view: KeyboardView) {
        if hasFullAccess && SharedSettings.shared.hapticOnRepeat {
            selectionHaptic.selectionChanged()
        }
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
            englishAssist.onOtherKeyInput()
            commitCurrentCompositionIfNeeded()
            insertProcessedText(text, allowAutoSpace: true)
            if keyboard.shift == .once { keyboard.setManualShift(.off) }
            updateAutoCaps()
        } else {
            sendCharacterThroughRime(text, resetSingleShift: true)
        }
    }

    func keyboardView(_ view: KeyboardView, didSelectCommaMenu action: CommaMenuAction) {
        switch action {
        case .emoji:
            candidateBar.showToast("表情面板暂未实现")
        case .clipboard:
            setClipboardPanelOpen(!isClipboardPanelOpen)
        case .settings:
            if !openHostApp(route: "settings") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开设置")
            }
        }
    }

    func keyboardView(_ view: KeyboardView, didCommitDirect text: String) {
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(text, allowAutoSpace: true)
        updateAutoCaps()
    }

    func keyboardViewDidTapShift(_ view: KeyboardView) {
        let now = Date()
        let isDoubleTap = now.timeIntervalSince(lastShiftTap) <= 0.30
        if isDoubleTap {
            // 对齐安卓 CapsKey DoubleTap -> switchCapsState(lock = true)
            view.setManualShift((shiftStateBeforeLastTap == .locked) ? .off : .locked)
            lastShiftTap = .distantPast
        } else {
            shiftStateBeforeLastTap = view.shift
            view.setManualShift((view.shift == .off) ? .once : .off)
            lastShiftTap = now
        }
    }

    func keyboardViewDidLongPressShift(_ view: KeyboardView) {
        // 对齐安卓 CapsKey LongPress -> switchCapsState(lock = true)
        lastShiftTap = .distantPast
        view.setManualShift((view.shift == .locked) ? .off : .locked)
    }

    func keyboardViewDidTapBackspace(_ view: KeyboardView) {
        if engineReady && rime.isComposing() {
            _ = rime.processKey(0xff08, mask: 0)
            syncRimeState()
            return
        }

        autoSpaceEngine.onBackspaceOrCursorMove()
        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            updateAutoCaps()
        }
        if englishAssist.handleBackspace(proxy: textDocumentProxy, isAsciiMode: isAsciiMode) {
            return
        }
        textDocumentProxy.deleteBackward()
    }

    func keyboardViewDidTapSpace(_ view: KeyboardView) {
        if engineReady && rime.isComposing() {
            let handled = rime.processKey(0x0020, mask: 0)
            if !handled {
                _ = rime.selectCandidate(at: 0)
            }
            syncRimeState()
            return
        }

        // 紧跟自动空格后再按空格：直接吞掉，不产生双空格也不触发双击空格转句号
        if autoSpaceEngine.shouldSwallowFollowingSpace(
            proxy: textDocumentProxy,
            enabled: SharedSettings.shared.autoSpaceAfterPeriod
        ) {
            englishAssist.onOtherKeyInput()
            updateAutoCaps()
            return
        }

        if isAsciiMode {
            isUpdatingProxy = true
            let result = englishAssist.handleSpace(proxy: textDocumentProxy, isAsciiMode: true)
            isUpdatingProxy = false
            switch result {
            case .handledDoubleSpacePeriod:
                autoSpaceEngine.resetDomainTracking()
                updateAutoCaps()
                return
            case .handledAutoCorrect:
                autoSpaceEngine.reset()
                updateAutoCaps()
                return
            case .passThrough:
                break
            }
        } else {
            englishAssist.onOtherKeyInput()
        }

        insertProcessedText(" ", allowAutoSpace: true)
        updateAutoCaps()
    }

    func keyboardViewDidTapReturn(_ view: KeyboardView) {
        autoSpaceEngine.reset()
        englishAssist.onOtherKeyInput()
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
            isUpdatingProxy = true
            textDocumentProxy.insertText("\n")
            isUpdatingProxy = false
            updateAutoCaps()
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
        autoSpaceEngine.onBackspaceOrCursorMove()
        englishAssist.reset()
        if engineReady && rime.isComposing() {
            let sym: Int32 = delta < 0 ? 0xff51 : 0xff53 // Left / Right
            for _ in 0..<abs(delta) {
                _ = rime.processKey(sym, mask: 0)
            }
            syncRimeState()
        } else {
            isUpdatingProxy = true
            textDocumentProxy.adjustTextPosition(byCharacterOffset: delta)
            isUpdatingProxy = false
            updateAutoCaps()
        }
    }

    func keyboardViewDidBeginBackspaceSwipe(_ view: KeyboardView) {
        backspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = engineReady && rime.isComposing()
        autoSpaceEngine.reset()
        englishAssist.reset()
    }

    func keyboardView(_ view: KeyboardView, didStepBackspaceSwipe delta: Int) {
        // 组字中左滑不动输入框，等松手确认后再清空整串编码（对齐安卓 Reset 状态）
        if backspaceSwipeComposingOnly { return }

        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer { isUpdatingProxy = false }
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
            isUpdatingProxy = true
            while let restored = backspaceDeletedStack.popLast() {
                textDocumentProxy.insertText(restored)
            }
            isUpdatingProxy = false
        }
        backspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = false
        updateAutoCaps()
    }

    func keyboardViewDidSwipeUpBackspaceToClearAll(_ view: KeyboardView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress { haptic.impactOccurred() }
        // 若此前误触发过左滑，先丢弃暂存栈
        backspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = false
        autoSpaceEngine.reset()
        englishAssist.reset()

        if engineReady && rime.isComposing() {
            rime.clearComposition()
            syncRimeState()
        }

        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            updateAutoCaps()
        }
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
        triggerKeyPressFeedback()
        toggleAsciiMode()
    }

    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        let next = activeSchema.toggled
        applyInputModeChoice(next == .rimeIce ? .rimeIce : .flypy)
    }

    func candidateBarNeedsMoreCandidates(_ bar: CandidateBarView) {
        loadMoreCandidates(batchSize: Self.pageLoadBatch)
    }

    func candidateBarDidToggleStatusPanel(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        if isClipboardPanelOpen {
            setClipboardPanelOpen(false)
            return
        }
        setStatusPanelOpen(!isStatusPanelOpen)
    }

    func candidateBar(_ bar: CandidateBarView, didTapToolbarAction action: ToolbarAction) {
        triggerKeyPressFeedback()
        switch action {
        case .translate:
            candidateBar.showToast("翻译面板暂未实现")
        case .undo:
            // iOS 键盘扩展不支持向宿主 App 发送 Ctrl+Z；若刚触发过英文自动纠错则顺手撤销它
            if englishAssist.handleBackspace(proxy: textDocumentProxy, isAsciiMode: isAsciiMode) {
                candidateBar.showToast("已撤销刚才的自动更正")
                updateAutoCaps()
            } else {
                candidateBar.showToast("iOS 键盘不支持向应用发送撤销快捷键")
            }
        case .clipboard:
            setClipboardPanelOpen(!isClipboardPanelOpen)
        case .emoji:
            candidateBar.showToast("表情面板暂未实现")
        case .settings:
            if !openHostApp(route: "settings") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开设置")
            }
        }
    }

    func candidateBarDidTapDismissKeyboard(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        dismissKeyboard()
    }

    func candidateBar(_ bar: CandidateBarView, didTapPasswordDigit digit: String) {
        triggerKeyPressFeedback()
        isUpdatingProxy = true
        textDocumentProxy.insertText(digit)
        isUpdatingProxy = false
    }

    func candidateBarDidCollapsePasswordNumberRow(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        passwordNumberRowCollapsed = true
        refreshPasswordNumberRow()
    }

    // MARK: StatusPanelViewDelegate

    func statusPanel(_ panel: StatusPanelView, didSelectTile kind: StatusTileItem.Kind) {
        triggerKeyPressFeedback()
        let s = SharedSettings.shared
        switch kind {
        case .autoSpace:
            let on = !s.autoSpaceAfterPeriod
            s.autoSpaceAfterPeriod = on
            if !on { autoSpaceEngine.reset() }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已开启：输入「.」「,」后自动加空格" : "已关闭：输入「.」「,」后自动加空格")

        case .clipSync:
            let sync = ClipSyncManager.shared
            let next = !sync.isEnabled
            sync.setEnabled(next)
            refreshStatusPanelItems()
            if !next {
                candidateBar.showToast("已关闭剪贴板同步")
            } else if !sync.isPaired {
                setClipboardPanelOpen(true)
                clipboardPanel.presentPairingOverlay()
                candidateBar.showToast("请先输入或生成 24 位配对码")
            } else if !hasFullAccess {
                candidateBar.showToast("请开启「允许完全访问」以使用剪贴板同步")
            } else {
                candidateBar.showToast("正在同步剪贴板…")
                Task.detached(priority: .utility) { [weak self] in
                    let result = await ClipSyncManager.shared.syncNow(readPasteboard: true, timeout: 3.0)
                    await MainActor.run {
                        self?.refreshStatusPanelItems()
                        self?.candidateBar.showToast("剪贴板同步：\(result)")
                    }
                }
            }

        case .transfer:
            candidateBar.showToast("传输文件：未实现（后续任务）")

        case .traditionalization:
            let on = !s.rimeTraditionalization
            s.rimeTraditionalization = on
            if engineReady { rime.setOption("traditionalization", value: on) }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已切换为繁体" : "已切换为简体")

        case .fullShape:
            let on = !s.rimeFullShape
            s.rimeFullShape = on
            if engineReady { rime.setOption("full_shape", value: on) }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已切换为全角" : "已切换为半角")

        case .emoji:
            let on = !s.rimeEmoji
            s.rimeEmoji = on
            if engineReady { rime.setOption("emoji", value: on) }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已开启 Emoji 候选" : "已关闭 Emoji 候选")

        case .asciiPunct:
            let on = !s.rimeAsciiPunct
            s.rimeAsciiPunct = on
            if engineReady { rime.setOption("ascii_punct", value: on) }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已切换为英文半角标点（$）" : "已切换为中文标点（¥）")

        case .searchSingleChar:
            let on = !s.rimeSearchSingleChar
            s.rimeSearchSingleChar = on
            if engineReady { rime.setOption("search_single_char", value: on) }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已开启：单字优先" : "已恢复：正常排序")

        case .theme:
            statusPanel.presentThemePicker()

        case .inputMethod:
            if !openHostApp(route: "settings") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开输入法设置")
            }

        case .reloadConfig:
            applySharedUserSettings()
            updateAppearance(force: true)
            if engineReady {
                rime.clearComposition()
                syncSchemaAndOptionsToEngine()
                syncRimeState()
            }
            candidateBar.showToast("配置已重载")

        case .virtualKeyboard:
            if !openHostApp(route: "keyboard") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开虚拟键盘设置")
            }

        case .schema:
            statusPanel.presentSchemaPicker()
        }
    }

    func statusPanel(_ panel: StatusPanelView, didSelectSchema schema: RimeSchema) {
        triggerKeyPressFeedback()
        applyInputModeChoice(schema == .rimeIce ? .rimeIce : .flypy)
    }

    func statusPanel(_ panel: StatusPanelView, didSelectThemeStyle style: KeyboardThemeStyle) {
        triggerKeyPressFeedback()
        SharedSettings.shared.themeStyle = style
        updateAppearance(force: true)
        candidateBar.showToast("主题配色：\(style.displayName)")
    }

    func statusPanel(_ panel: StatusPanelView, didSelectCustomSeedARGB argb: UInt32) {
        triggerKeyPressFeedback()
        let s = SharedSettings.shared
        s.themeCustomSeedARGB = argb
        s.themeStyle = .custom
        updateAppearance(force: true)
        let hex = SharedSettings.formatHexRGB(argb)
        if let preset = ThemeColorPreset.presets.first(where: { ($0.argb & 0x00FFFFFF) == (argb & 0x00FFFFFF) }) {
            candidateBar.showToast("主题配色：自定义·\(preset.name)（\(hex)）")
        } else {
            candidateBar.showToast("主题配色：自定义（\(hex)）")
        }
    }

    func statusPanelDidCycleThemeAppearance(_ panel: StatusPanelView) {
        triggerKeyPressFeedback()
        let s = SharedSettings.shared
        let next = s.themeAppearance.next
        s.themeAppearance = next
        updateAppearance(force: true)
        candidateBar.showToast("主题外观：\(next.displayName)")
    }

    func statusPanel(_ panel: StatusPanelView, didReorderKeys keys: [String]) {
        SharedSettings.shared.statusAreaOrder = keys
    }

    func statusPanelDidTriggerHaptic(_ panel: StatusPanelView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.impactOccurred()
        }
    }

    // MARK: ClipboardPanelViewDelegate

    func clipboardPanel(_ panel: ClipboardPanelView, didPasteText text: String) {
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(text, allowAutoSpace: false)
        setClipboardPanelOpen(false)
        updateAutoCaps()
    }

    func clipboardPanel(_ panel: ClipboardPanelView, didCopyImageData data: Data) {
        guard hasFullAccess, let img = UIImage(data: data) else {
            candidateBar.showToast("请先开启「允许完全访问」")
            return
        }
        UIPasteboard.general.image = img
        candidateBar.showToast("图片已放入剪贴板，长按输入框可粘贴")
    }

    func clipboardPanel(_ panel: ClipboardPanelView, showToast message: String) {
        candidateBar.showToast(message)
    }

    func clipboardPanelDidRequestSync(_ panel: ClipboardPanelView) {
        guard hasFullAccess else {
            candidateBar.showToast("请先开启「允许完全访问」以同步")
            return
        }
        candidateBar.showToast("正在同步剪贴板…")
        Task.detached(priority: .utility) { [weak self] in
            let result = await ClipSyncManager.shared.syncNow(readPasteboard: true, timeout: 3.0)
            await MainActor.run {
                self?.refreshStatusPanelItems()
                self?.clipboardPanel.reloadData()
                self?.candidateBar.showToast("剪贴板同步：\(result)")
            }
        }
    }

    func clipboardPanelDidUpdatePairing(_ panel: ClipboardPanelView) {
        refreshStatusPanelItems()
    }

    func clipboardPanelDidTriggerHaptic(_ panel: ClipboardPanelView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.impactOccurred()
        }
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
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress { haptic.impactOccurred() }
        if rime.selectCandidate(at: index) {
            syncRimeState()
        }
    }
}
