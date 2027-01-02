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
                                    ClipboardPanelViewDelegate,
                                    QuickPhrasePanelViewDelegate,
                                    EmojiPickerPanelViewDelegate,
                                    TextEditingPanelViewDelegate,
                                    TranslatePanelViewDelegate,
                                    OneHandedSideRailViewDelegate {
    private static let rimeQueue = DispatchQueue(label: "io.github.wlaina.ifboard.rime", qos: .userInitiated)
    private static let glideDecodeQueue = DispatchQueue(label: "io.github.wlaina.ifboard.glide.decode", qos: .userInitiated)
    private static let typoSuggestQueue = DispatchQueue(label: "io.github.wlaina.ifboard.typo.suggest", qos: .userInitiated)
    /// 首批仅拉取 12 条候选（约 1.5~2 屏），大幅减少每键 Lua 滤镜开销；右滑自动增量分页加载更多
    private static let initialCandidateBatch = 12
    private static let expandCandidateBatch = 48
    private static let pageLoadBatch = 32

    private let translatePanel = TranslatePanelView()
    private let backdropHost = UIView()
    private let contentContainer = UIView()
    private let oneHandedSideRail = OneHandedSideRailView()
    private let keyboard = KeyboardView()
    private let candidateBar = CandidateBarView()
    private let candidateGrid = CandidateGridView()
    // 系统几乎每次弹出键盘都会新建一个控制器：这四个面板平时藏着，第一次打开时才创建，
    // 免得每次弹出都白搭几百个视图。「IfLoaded」用来访问已经建好的，不会触发创建
    private var statusPanelIfLoaded: StatusPanelView?
    private var clipboardPanelIfLoaded: ClipboardPanelView?
    private var quickPhrasePanelIfLoaded: QuickPhrasePanelView?
    private var emojiPickerPanelIfLoaded: EmojiPickerPanelView?
    private var textEditingPanelIfLoaded: TextEditingPanelView?
    private var statusPanel: StatusPanelView {
        if let p = statusPanelIfLoaded { return p }
        let p = StatusPanelView()
        statusPanelIfLoaded = p
        p.delegate = self
        p.isDark = keyboard.isDark
        installOverlayPanel(p)
        return p
    }
    private var clipboardPanel: ClipboardPanelView {
        if let p = clipboardPanelIfLoaded { return p }
        let p = ClipboardPanelView()
        clipboardPanelIfLoaded = p
        p.delegate = self
        p.isDark = keyboard.isDark
        p.hasFullAccess = hasFullAccess
        installOverlayPanel(p)
        return p
    }
    private var quickPhrasePanel: QuickPhrasePanelView {
        if let p = quickPhrasePanelIfLoaded { return p }
        let p = QuickPhrasePanelView()
        quickPhrasePanelIfLoaded = p
        p.delegate = self
        p.isDark = keyboard.isDark
        installOverlayPanel(p)
        return p
    }
    private var emojiPickerPanel: EmojiPickerPanelView {
        if let p = emojiPickerPanelIfLoaded { return p }
        let p = EmojiPickerPanelView()
        emojiPickerPanelIfLoaded = p
        p.delegate = self
        p.isDark = keyboard.isDark
        installOverlayPanel(p)
        return p
    }
    private var textEditingPanel: TextEditingPanelView {
        if let p = textEditingPanelIfLoaded { return p }
        let p = TextEditingPanelView()
        textEditingPanelIfLoaded = p
        p.delegate = self
        p.isDark = keyboard.isDark
        installOverlayPanel(p)
        return p
    }

    /// 把面板铺在候选栏下方，先藏着，由 transitionPanels 显示
    private func installOverlayPanel(_ panel: UIView) {
        panel.isHidden = true
        panel.translatesAutoresizingMaskIntoConstraints = false
        contentContainer.addSubview(panel)
        NSLayoutConstraint.activate([
            panel.leadingAnchor.constraint(equalTo: contentContainer.leadingAnchor),
            panel.trailingAnchor.constraint(equalTo: contentContainer.trailingAnchor),
            panel.topAnchor.constraint(equalTo: candidateBar.bottomAnchor),
            panel.bottomAnchor.constraint(equalTo: contentContainer.bottomAnchor),
        ])
        contentContainer.layoutIfNeeded()
    }
    private let undoMenuPopup = PopupCandidatesView()
    private let langChoiceDismissBackdrop = UIControl()
    private let langChoicePopup = PopupChoiceMenuView()
    private var langChoiceIsSource = false
    private var langChoiceDismissedDuringSlide = false
    private var backspaceSwipeInTranslate = false
    private var translateBackspaceDeletedStack: [Character] = []

    // 长按候选词删词确认弹层（对齐安卓 showCandidateActionMenu）
    private let candidateForgetBackdrop = UIControl()
    private let candidateForgetCard = UIView()
    private let candidateForgetTitleLabel = UILabel()
    private let candidateForgetDeleteButton = UIButton(type: .system)
    private let candidateForgetCancelButton = UIButton(type: .system)
    private var pendingForgetCandidate: (text: String, rimeIndex: UInt)?

    override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge {
        [.left, .right, .bottom]
    }

    private var heightConstraint: NSLayoutConstraint?
    private var translateHeightConstraint: NSLayoutConstraint?
    private var lastAppliedMetrics: KeyboardMetrics = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 100)
    /// 本次弹出期间使用的高度缩放：只在弹出前读取一次。主 App 改了缩放后，后台设置同步不会让已弹出的键盘中途改高度，
    /// 下次弹出时才生效（中途改高度会让系统重排键盘容器、丢掉顶部玻璃顶冠）
    private var sessionHeightScalePercent: Int = 100
    private var contentFullConstraints: [NSLayoutConstraint] = []
    private var contentLeftConstraints: [NSLayoutConstraint] = []
    private var contentRightConstraints: [NSLayoutConstraint] = []
    private var appliedOneHandedMode: OneHandedMode?
    private var lastShiftTap = Date.distantPast
    private var shiftStateBeforeLastTap: ShiftState = .off
    private lazy var haptic = UIImpactFeedbackGenerator(style: .light)
    private var appliedHapticStyle = HapticStyle.light
    private lazy var selectionHaptic = UISelectionFeedbackGenerator()

    private let rime = RimeBridge.sharedInstance()
    private let autoSpaceEngine = AutoSpaceEngine()
    private let englishAssist = EnglishAssist()
    private let englishSuggestionProvider = EnglishSuggestionProvider()
    private let inputUndoManager = InputUndoManager()
    private var activeEnglishSuggestionPrefix: String?
    private var cachedEditorAllowsEnglishSuggestions = true
    private var cachedEditorIsSecurePassword = false
    /// 触控板连续上下移动光标时记忆的期望视觉列（字符簇索引）；左右移动或离开触控板时清零
    private var cursorPad: CursorPadSession?
    private var cursorPadEnded = true
    private var hasRequestedSupplementaryLexicon = false

    private var isEngineInitializing = false
    private var engineReady = false
    private var isComposingCached = false
    private var activeSchema: RimeSchema = SharedSettings.shared.selectedSchema
    private var isAsciiMode: Bool = SharedSettings.shared.isAsciiMode
    private var hasMarkedText = false
    private var isUpdatingProxy = false
    private var isGridExpanded = false
    private var isStatusPanelOpen = false
    private var isClipboardPanelOpen = false
    private var isQuickPhrasePanelOpen = false
    private var isEmojiPanelOpen = false
    private var isTextEditingPanelOpen = false
    private var isTranslatePanelOpen = false
    private var isShowingEmailSuffixCandidates = false
    private var currentMarkedPreedit = ""
    private var passwordNumberRowCollapsed = false

    private struct ThemeSignature: Equatable {
        let isDark: Bool
        let style: KeyboardThemeStyle
        let seedARGB: UInt32
    }
    private var appliedThemeSignature: ThemeSignature?

    private struct RimeOptionsSignature: Equatable {
        let schema: RimeSchema
        let resolvedSchemaId: String
        let asciiMode: Bool
        let asciiPunct: Bool
        let fullShape: Bool
        let traditionalization: Bool
        let emoji: Bool
        let searchSingleChar: Bool
        let fuzzyExactFirst: Bool
        let engineData: String
    }
    private var lastSyncedRimeOptions: RimeOptionsSignature?

    private var loadedCandidates: [RimeCandidateItem] = []
    private var displayedCandidates: [CandidateDisplayItem] = []
    private var currentComposingRawInput: String = ""
    private var autoPair = AutoPair()
    private var hasMoreCandidates = false
    /// 引擎就绪前按下的键，就绪后按顺序补上（空格、回车也要排队，否则会抢到字母前面去）
    private enum PendingKey {
        case text(String)
        case space
        case enter
    }
    private var pendingKeyEvents: [PendingKey] = []

    // 滑行输入与邻键纠错状态
    private let glideSeqLock = NSLock()
    private var glidePreviewSeq: Int = 0
    private var glideAltWord: String?
    private var isGlidePreviewMarked: Bool = false
    /// 刚滑出来的词，紧接着按退格就整个删掉
    private var glideUndo = GlideUndo()
    /// 英文键盘上一个字母一个字母点出来的词，用来学滑行
    private var englishTapped = ""
    private var primaryCorrectionWord: String?
    private var primaryCorrectionCode: String?
    private var typoSuggestSeq: Int = 0
    private var typoCompletedSeq: Int = 0
    private var coldStartBeginTime: CFTimeInterval = 0
    private var hasRecordedColdStartFrame: Bool = false

    // 退格左滑批量删字状态
    private var backspaceSwipeComposingOnly = false
    private var backspaceDeletedStack: [String] = []

    override func loadView() {
        inputView = KeyboardInputView(frame: .zero, inputViewStyle: .keyboard)
    }

    override func viewDidLoad() {
        coldStartBeginTime = CACurrentMediaTime()
        KeyboardLaunchTrace.mark("load")
        let loadSp = KeyboardPerfMonitor.shared.beginInterval("ViewDidLoad")
        super.viewDidLoad()
        // 引擎在后台启动，与下面搭界面同时进行；首帧不等它
        prepareEngine()
        GboardFont.registerIfNeeded()

        translatePanel.delegate = self
        translatePanel.isHidden = true
        translatePanel.clipsToBounds = true
        translatePanel.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(translatePanel)

        // 键盘扩展里完全透明的地方收不到触摸：剪贴板、表情这些面板的空白处会滑不动，按键缝隙也点不到。
        // 铺一层看不出来的底色就行
        backdropHost.backgroundColor = UIColor(white: 1, alpha: 0.01)
        backdropHost.isOpaque = false
        backdropHost.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(backdropHost)

        contentContainer.backgroundColor = .clear
        contentContainer.isOpaque = false
        contentContainer.translatesAutoresizingMaskIntoConstraints = false
        backdropHost.addSubview(contentContainer)

        oneHandedSideRail.delegate = self
        oneHandedSideRail.isHidden = true
        oneHandedSideRail.translatesAutoresizingMaskIntoConstraints = false
        backdropHost.addSubview(oneHandedSideRail)

        keyboard.delegate = self
        // 地球键（needsInputModeSwitchKey 为真时才有）：点按切下一个键盘，长按弹出系统键盘列表
        keyboard.globeControl.addTarget(self, action: #selector(handleInputModeList(from:with:)), for: .allTouchEvents)
        keyboard.isAsciiMode = isAsciiMode
        keyboard.activeSchema = activeSchema
        keyboard.frostSourceView = backdropHost
        keyboard.translatesAutoresizingMaskIntoConstraints = false
        contentContainer.addSubview(keyboard)

        candidateBar.delegate = self
        candidateBar.isAsciiMode = isAsciiMode
        candidateBar.translatesAutoresizingMaskIntoConstraints = false
        contentContainer.addSubview(candidateBar)

        candidateGrid.delegate = self
        candidateGrid.isHidden = true
        candidateGrid.translatesAutoresizingMaskIntoConstraints = false
        contentContainer.addSubview(candidateGrid)

        // 把磨砂遮罩、按键预览气泡与长按弹窗层提到整个键盘上方，防止第一排、工具栏或单手模式边缘弹窗被裁切
        keyboard.overlayView.removeFromSuperview()
        keyboard.overlayView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(keyboard.overlayView)
        borderBeam.frame = view.bounds
        borderBeam.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(borderBeam)

        undoMenuPopup.isHidden = true
        keyboard.overlayView.addSubview(undoMenuPopup)

        langChoiceDismissBackdrop.backgroundColor = .clear
        langChoiceDismissBackdrop.isHidden = true
        langChoiceDismissBackdrop.translatesAutoresizingMaskIntoConstraints = false
        langChoiceDismissBackdrop.addTarget(self, action: #selector(handleLangChoiceBackdropTap), for: .touchUpInside)
        view.addSubview(langChoiceDismissBackdrop)

        langChoicePopup.isHidden = true
        view.addSubview(langChoicePopup)

        setupCandidateForgetOverlay()

        let translateH = translatePanel.heightAnchor.constraint(equalToConstant: 0)
        translateHeightConstraint = translateH
        let contentTop = translatePanel.topAnchor.constraint(equalTo: view.topAnchor)

        contentFullConstraints = [
            contentContainer.leadingAnchor.constraint(equalTo: backdropHost.leadingAnchor),
            contentContainer.trailingAnchor.constraint(equalTo: backdropHost.trailingAnchor),
        ]
        contentLeftConstraints = [
            contentContainer.leadingAnchor.constraint(equalTo: backdropHost.leadingAnchor),
            contentContainer.widthAnchor.constraint(equalTo: backdropHost.widthAnchor, multiplier: OneHandedSideRailView.keyboardWidthRatio),
            oneHandedSideRail.leadingAnchor.constraint(equalTo: contentContainer.trailingAnchor),
            oneHandedSideRail.trailingAnchor.constraint(equalTo: backdropHost.trailingAnchor),
        ]
        contentRightConstraints = [
            contentContainer.trailingAnchor.constraint(equalTo: backdropHost.trailingAnchor),
            contentContainer.widthAnchor.constraint(equalTo: backdropHost.widthAnchor, multiplier: OneHandedSideRailView.keyboardWidthRatio),
            oneHandedSideRail.leadingAnchor.constraint(equalTo: backdropHost.leadingAnchor),
            oneHandedSideRail.trailingAnchor.constraint(equalTo: contentContainer.leadingAnchor),
        ]

        NSLayoutConstraint.activate([
            translatePanel.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            translatePanel.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            contentTop,
            translateH,

            backdropHost.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            backdropHost.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            backdropHost.topAnchor.constraint(equalTo: translatePanel.bottomAnchor),
            backdropHost.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            contentContainer.topAnchor.constraint(equalTo: backdropHost.topAnchor),
            contentContainer.bottomAnchor.constraint(equalTo: backdropHost.bottomAnchor),

            oneHandedSideRail.topAnchor.constraint(equalTo: backdropHost.topAnchor),
            oneHandedSideRail.bottomAnchor.constraint(equalTo: backdropHost.bottomAnchor),

            keyboard.leadingAnchor.constraint(equalTo: contentContainer.leadingAnchor),
            keyboard.trailingAnchor.constraint(equalTo: contentContainer.trailingAnchor),
            keyboard.topAnchor.constraint(equalTo: contentContainer.topAnchor),
            keyboard.bottomAnchor.constraint(equalTo: contentContainer.bottomAnchor),

            candidateBar.leadingAnchor.constraint(equalTo: contentContainer.leadingAnchor),
            candidateBar.trailingAnchor.constraint(equalTo: contentContainer.trailingAnchor),
            candidateBar.topAnchor.constraint(equalTo: contentContainer.topAnchor),
            candidateBar.heightAnchor.constraint(equalToConstant: KeyStyle.candidateBarHeight),

            keyboard.overlayView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            keyboard.overlayView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            keyboard.overlayView.topAnchor.constraint(equalTo: view.topAnchor),
            keyboard.overlayView.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            langChoiceDismissBackdrop.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            langChoiceDismissBackdrop.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            langChoiceDismissBackdrop.topAnchor.constraint(equalTo: view.topAnchor),
            langChoiceDismissBackdrop.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            candidateGrid.leadingAnchor.constraint(equalTo: contentContainer.leadingAnchor),
            candidateGrid.trailingAnchor.constraint(equalTo: contentContainer.trailingAnchor),
            candidateGrid.topAnchor.constraint(equalTo: candidateBar.bottomAnchor),
            candidateGrid.bottomAnchor.constraint(equalTo: contentContainer.bottomAnchor),

        ])

        applyOneHandedLayout(SharedSettings.shared.oneHandedMode, animated: false)

        // 第一帧之前就把最终高度定好（横竖屏、用户缩放都算进去）：键盘弹出后改高度会让系统在该 App 里重排键盘容器，
        // 重排后系统常常不再画顶部那条玻璃「顶冠」，直到 App 重进（用户看到的「菜单栏顶部缺一截」）。
        sessionHeightScalePercent = SharedSettings.shared.keyboardHeightScalePercent
        let initialForm = metricsForm()
        let initialMetrics = KeyboardLayoutMetrics.metrics(
            isLandscape: initialForm.landscape,
            heightScalePercent: sessionHeightScalePercent,
            isPad: initialForm.pad,
            sidePadding: SharedSettings.shared.keyboardSidePadding,
            horizontalMargin: SharedSettings.shared.keyHorizontalMargin,
            verticalMargin: SharedSettings.shared.keyVerticalMargin
        )
        lastAppliedMetrics = initialMetrics
        keyboard.layoutMetrics = initialMetrics
        let h = view.heightAnchor.constraint(equalToConstant: initialMetrics.totalHeight)
        h.priority = UILayoutPriority(999)
        h.isActive = true
        heightConstraint = h

        applySharedUserSettings()
        bindClipSyncCallbacks()
        WordLearner.shared.prepare(rimeDir: SharedSettings.shared.rimeUserDataDirectory())
        KeyboardPerfMonitor.shared.endInterval("ViewDidLoad", loadSp)
        KeyboardLaunchTrace.mark("ui")
        let loadMs = (CACurrentMediaTime() - coldStartBeginTime) * 1000.0
        KeyboardPerfMonitor.shared.record(
            event: "viewDidLoad",
            durationMs: loadMs,
            detail: "cold",
            enabled: SharedSettings.shared.perfLoggingEnabled
        )
    }

    private func bindClipSyncCallbacks() {
        ClipSyncManager.shared.onStatusChanged = { [weak self] _ in
            guard let self else { return }
            self.refreshStatusPanelItems()
            self.clipboardPanelIfLoaded?.refreshSyncChip()
        }
        PinSyncManager.shared.start()
        PinSyncManager.shared.onChanged = { [weak self] in
            guard let self, self.isClipboardPanelOpen else { return }
            self.clipboardPanel.reloadData()
        }
        ClipSyncManager.shared.onHistoryChanged = { [weak self] in
            guard let self else { return }
            if self.isClipboardPanelOpen {
                self.clipboardPanel.reloadData()
            }
            self.checkAndShowFreshClipboardSuggestion()
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        let start = CACurrentMediaTime()
        let wasReady = engineReady
        let sp = KeyboardPerfMonitor.shared.beginInterval("FirstAppear")
        super.viewWillAppear(animated)
        KeyboardLaunchTrace.mark("appear")
        KeyboardPresence.show(self)

        // 弹出速度：钥匙串同步（跨进程读写，10~50ms）不再挡在首帧前面。首帧用本地缓存的设置
        // （上次收起键盘时已在后台同步过），后台同步完若主 App 改过设置再套用一次。
        SharedSettings.shared.reloadHotCache()
        SharedSettings.shared.reloadPolishHotCache()
        refreshPersonalCompletionsFromStorage()
        sessionHeightScalePercent = SharedSettings.shared.keyboardHeightScalePercent
        SettingsBridge.shared.syncInBackground { [weak self] in
            // 主 App 改过设置：和弹出时一样把新设置完整套用一遍（键位、外观、Rime 方案与开关、密码数字行、回车键、快捷短语）
            guard let self, self.isViewLoaded else { return }
            self.applySharedUserSettings()
            let completionsChanged = self.refreshPersonalCompletionsFromStorage()
            self.updateAppearance()
            // 正在组字时不切方案（会清掉组字），下次弹出再套用
            if self.engineReady && !self.isComposingCached {
                self.syncSchemaAndOptionsToEngine(force: false)
            }
            if completionsChanged {
                if self.isComposingCached {
                    self.displayedCandidates = self.buildImmediateDisplayedCandidates(from: self.loadedCandidates)
                    self.candidateBar.updateCandidates(self.displayedCandidates, hasMore: self.hasMoreCandidates, resetScroll: false, deferIfTouching: true)
                    if self.isGridExpanded {
                        self.candidateGrid.updateCandidates(self.displayedCandidates, hasMore: self.hasMoreCandidates, resetScroll: false, deferIfTouching: true)
                    }
                } else {
                    self.refreshEnglishSuggestions()
                }
            }
            self.refreshPasswordNumberRow()
            self.keyboard.refreshReturnKey()
            self.updateGrammarModel()
        }
        keyboard.showGlobe = needsInputModeSwitchKey
        autoSpaceEngine.reset()
        englishAssist.reset()
        clearEnglishSuggestions()
        cachedEditorAllowsEnglishSuggestions = englishAssist.editorAllowsCorrection(textDocumentProxy)
        cachedEditorIsSecurePassword = englishAssist.isSecurePasswordEditor(textDocumentProxy)
        inputUndoManager.reset()
        passwordNumberRowCollapsed = false
        closeAllOverlayPanels(animated: false)
        setTranslatePanelOpen(false, commitExisting: false, animated: false)
        clipboardPanelIfLoaded?.hasFullAccess = hasFullAccess
        translatePanel.hasFullAccess = hasFullAccess
        applySharedUserSettings()
        updateAppearance()
        updateKeyboardMetricsIfNeeded()
        applyInitialLayerForKeyboardType()
        refreshPasswordNumberRow()
        keyboard.refreshReturnKey()
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.prepare()
            selectionHaptic.prepare()
        }

        // 上一个 App 被直接划掉时系统不通知键盘收起，没打完的拼音还留在引擎里，会接到这次的前面
        dropsStaleComposition = true
        // 每次弹出键盘时同步主 App 通过 App Group 写入的方案、Rime 开关与最新同步词库（引擎部分在后台完成）
        syncSchemaAndOptionsToEngine(force: true)
        updateAutoCaps()
        // 首帧前就把键面画好（否则首帧可能是空白玻璃，下一帧才出现按键）；视图还没有宽度时（首次弹出）跳过
        if view.bounds.width > 0 {
            view.layoutIfNeeded()
        }

        // 流畅度关键优化：将读取 UIPasteboard 与剪贴板同步推迟到首帧提交后的下一个 runloop，
        // 避免 viewWillAppear 在主线程同步等待系统剪贴板 IPC 或磁盘读写导致弹起掉帧。
        let allowFullAccess = hasFullAccess
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            ClipSyncManager.shared.onKeyboardWillAppear(hasFullAccess: allowFullAccess)
            self.checkAndShowFreshClipboardSuggestion()
            if self.isEngineInitializing {
                self.glidePreparationPending = true
            } else {
                self.prepareGlideAndTypo()
            }
            self.requestSupplementaryLexiconIfNeeded()
        }

        KeyboardPerfMonitor.shared.endInterval("FirstAppear", sp)
        let elapsedMs = (CACurrentMediaTime() - start) * 1000.0
        KeyboardPerfMonitor.shared.record(
            event: "viewWillAppear",
            durationMs: elapsedMs,
            detail: wasReady ? "warm" : "cold",
            enabled: SharedSettings.shared.perfLoggingEnabled
        )
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        KeyboardLaunchTrace.mark("shown")
        KeyboardLayoutDiagnostics.record(controller: self, reason: "appear")
        // 系统有时在出现动画结束后才按最终尺寸摆一次：稍后再记录一遍
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { [weak self] in
            guard let self, self.view.window != nil else { return }
            KeyboardLayoutDiagnostics.record(controller: self, reason: "appear+0.6")
        }
        startPasteboardPoll()
        updateGrammarModel()
        borderBeam.play(dark: keyboard.isDark)
        disableSystemEdgeTouchDelay()
        setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
        if !hasRecordedColdStartFrame && coldStartBeginTime > 0 {
            hasRecordedColdStartFrame = true
            let totalMs = (CACurrentMediaTime() - coldStartBeginTime) * 1000.0
            KeyboardPerfMonitor.shared.record(
                event: "ColdStartToFirstFrame",
                durationMs: totalMs,
                detail: engineReady ? "rime_ready" : "rime_async",
                enabled: SharedSettings.shared.perfLoggingEnabled
            )
        }
    }

    /// 键盘开着时每秒看一眼系统剪贴板的 changeCount（不读内容，不弹「允许粘贴」）：
    /// 用户在键盘开着时复制，也能马上同步出去，而不必收起再弹出键盘
    private var pasteboardPollTimer: Timer?

    private func startPasteboardPoll() {
        pasteboardPollTimer?.invalidate()
        guard hasFullAccess else { return }
        let t = Timer(timeInterval: 1.0, repeats: true) { [weak self] _ in
            guard let self else { return }
            ClipSyncManager.shared.pollLocalPasteboard(hasFullAccess: self.hasFullAccess)
        }
        t.tolerance = 0.3
        RunLoop.main.add(t, forMode: .common)
        pasteboardPollTimer = t
    }

    private func stopPasteboardPoll() {
        pasteboardPollTimer?.invalidate()
        pasteboardPollTimer = nil
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        disableSystemEdgeTouchDelay()
        updateKeyboardMetricsIfNeeded()
    }

    /// 第一帧前估计是否用横屏度量（此时视图还没有宽度）：规则与 isLandscapeLayout 一致（宽 > 520 或横屏）
    private static func screenLooksLandscape() -> Bool {
        let b = UIScreen.main.bounds
        return b.width > 520 || b.width > b.height
    }

    override func viewWillTransition(to size: CGSize, with coordinator: UIViewControllerTransitionCoordinator) {
        super.viewWillTransition(to: size, with: coordinator)
        keyboard.cancelAllInteractions()
        coordinator.animate(alongsideTransition: { [weak self] _ in
            self?.updateKeyboardMetricsIfNeeded(explicitWidth: size.width)
        }, completion: { [weak self] _ in
            self?.updateKeyboardMetricsIfNeeded()
            self?.keyboard.relayout()
        })
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        KeyboardLaunchTrace.mark("hidden")
        KeyboardPresence.hide(self)
        GrammarModelKeeper.engineIsFine()
        SettingsBridge.shared.syncInBackground()
        stopPasteboardPoll()
        borderBeam.stop()
        ClipSyncManager.shared.onKeyboardWillDisappear()
        keyboard.cancelAllInteractions()
        quickPhrasePanelIfLoaded?.hideOverlays()
        emojiPickerPanelIfLoaded?.cancelInteractions()
        textEditingPanelIfLoaded?.cancelInteractions()
        undoMenuPopup.dismiss(animated: false)
        dismissLangChoicePopup(animated: false)
        dismissCandidateForgetOverlay(animated: false)
        setTranslatePanelOpen(false, commitExisting: true, animated: false)
        closeAllOverlayPanels(animated: false)
        autoSpaceEngine.reset()
        englishAssist.reset()
        clearEnglishSuggestions()
        inputUndoManager.reset()
        clearEnglishGlideAlternatesIfNeeded()
        GlideAlternates.shared.clear()
        TypoCorrector.shared.clear()
        resetGlideLearning()
        GlideTyping.shared.learned.flush()
        primaryCorrectionWord = nil
        primaryCorrectionCode = nil
        pendingKeyEvents.removeAll()
        glidePreparationPending = false
        if isComposingCached {
            isComposingCached = false
            currentComposingRawInput = ""
            loadedCandidates = []
            displayedCandidates = []
            hasMoreCandidates = false
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
            candidateGrid.updateCandidates([], hasMore: false, resetScroll: true)
        }
        hasMarkedText = false
        KeyboardPerfMonitor.shared.flushNow()
        if engineReady {
            // 清组字与落盘都在后台；下次弹出会重新走 prepareEngine，期间主线程不碰引擎
            engineReady = false
            Self.rimeQueue.async { RimeBridge.sharedInstance().settleUserWords() }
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
        updateKeyboardMetricsIfNeeded()
    }

    override func textDidChange(_ textInput: UITextInput?) {
        // 自身写入 textDocumentProxy 引发的回调只检查回车键可用态，避免每键重复查询外观与安全框 IPC
        if isUpdatingProxy {
            keyboard.refreshReturnKey()
            return
        }
        updateAppearance()
        keyboard.refreshReturnKey()
        refreshPasswordNumberRow()
        // 宿主清空输入框（发送消息、点清除）后，联想条不能还留着旧词；
        // 有的宿主回调时前文还没更新，稍后再核对一次
        collapseSuggestionsIfFieldEmpty()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { [weak self] in
            self?.collapseSuggestionsIfFieldEmpty()
        }
        autoSpaceEngine.reset()
        englishAssist.reset()
        cachedEditorAllowsEnglishSuggestions = englishAssist.editorAllowsCorrection(textDocumentProxy)
        cachedEditorIsSecurePassword = englishAssist.isSecurePasswordEditor(textDocumentProxy)
        updateGlideLearningAllowed()
        updateAutoCaps()
        refreshEnglishSuggestions()
        if isTextEditingPanelOpen {
            let hasSel = !(textDocumentProxy.selectedText?.isEmpty ?? true)
            textEditingPanel.updateSelectionState(hasSelection: hasSel)
        }
        if isTranslatePanelOpen {
            let pending = translatePanel.currentPendingTranslation
            if !pending.isEmpty {
                let before = textDocumentProxy.documentContextBeforeInput ?? ""
                if !before.hasSuffix(pending) {
                    hasMarkedText = false
                    translatePanel.handleExternalEditorChange()
                }
            }
        }
    }

    override func selectionDidChange(_ textInput: UITextInput?) {
        super.selectionDidChange(textInput)
        if isUpdatingProxy { return }
        collapseSuggestionsIfFieldEmpty()
    }

    /// 输入框前后文都空、也没有选中内容、键盘自己没在组字：联想条立刻收起
    private func isHostFieldEmpty() -> Bool {
        guard !isComposingCached, !hasMarkedText else { return false }
        let proxy = textDocumentProxy
        return (proxy.documentContextBeforeInput ?? "").isEmpty
            && (proxy.documentContextAfterInput ?? "").isEmpty
            && (proxy.selectedText ?? "").isEmpty
    }

    private func collapseSuggestionsIfFieldEmpty() {
        guard isHostFieldEmpty() else { return }
        clearEnglishGlideAlternatesIfNeeded()
        if activeEnglishSuggestionPrefix != nil || candidateBar.isShowingEnglishSuggestions {
            clearEnglishSuggestions()
        }
    }

    override func didReceiveMemoryWarning() {
        super.didReceiveMemoryWarning()
        KeyboardPerfMonitor.shared.record(
            event: "memoryWarning",
            durationMs: 0,
            detail: String(format: "%.1f MB, left %.1f MB", KeyboardLaunchTrace.footprintMB(), KeyboardLaunchTrace.availableMB()),
            enabled: SharedSettings.shared.perfLoggingEnabled
        )
        TypoCorrector.shared.clear()
        TypoCorrector.shared.releaseCaches()
        candidateBar.clearMeasurementCache()
        englishSuggestionProvider.clearLexiconCache()
        hasRequestedSupplementaryLexicon = false
        keyboard.clearGlideGeometryCache()
        GlideTyping.shared.evictInactiveDictionaries(keeping: currentGlideMode)
        SmartTarget.releaseCache()
        LanguageDictManager.shared.releaseExcept(nil)
        ClipboardPanelView.purgeThumbnailCache()
        if !isGridExpanded && loadedCandidates.count > Self.initialCandidateBatch {
            loadedCandidates = Array(loadedCandidates.prefix(Self.initialCandidateBatch))
            displayedCandidates = buildImmediateDisplayedCandidates(from: loadedCandidates)
            candidateBar.updateCandidates(displayedCandidates, hasMore: hasMoreCandidates, resetScroll: false)
        }
    }

    // MARK: 剪贴板快捷粘贴条检查

    private func checkAndShowFreshClipboardSuggestion() {
        guard hasFullAccess,
              FeatureAvailability.clipboardAvailable,
              SharedSettings.shared.clipboardSuggestionEnabled,
              !isStatusPanelOpen,
              !isClipboardPanelOpen,
              !isQuickPhrasePanelOpen,
              !isEmojiPanelOpen,
              !isTextEditingPanelOpen,
              !isComposingCached else {
            return
        }
        guard let latest = ClipboardStore.shared.recentItems().first,
              !latest.isImage,
              latest.id != SharedSettings.shared.clipLastSuggestedClipId else {
            return
        }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
        let ageMs = nowMs - latest.timestampMs
        let timeoutSec = SharedSettings.shared.clipboardItemTimeoutSec
        if timeoutSec < 0 {
            // 永不自动隐藏
            SharedSettings.shared.clipLastSuggestedClipId = latest.id
            candidateBar.showClipboardSuggestion(latest.text, timeout: 0)
            return
        }
        let timeoutMs = Int64(timeoutSec) * 1000
        guard ageMs >= 0, ageMs < timeoutMs else { return }
        // 同一条只提示一次（跨键盘进程记住），倒计时从复制时刻算起，对齐安卓 ClipboardSuggestion
        SharedSettings.shared.clipLastSuggestedClipId = latest.id
        candidateBar.showClipboardSuggestion(latest.text, timeout: max(1.0, Double(timeoutMs - ageMs) / 1000.0))
    }

    // MARK: 设置同步与外观刷新

    private func applySharedUserSettings() {
        let s = SharedSettings.shared
        keyboard.keepLettersUppercase = s.keepLettersUppercase
        keyboard.popupOnKeyPress = s.popupOnKeyPress
        keyboard.swipeSymbolDirection = s.swipeSymbolDirection
        keyboard.longPressDelay = TimeInterval(s.longPressDelayMs) / 1000.0
        keyboard.spaceSwipeMoveCursor = s.spaceSwipeMoveCursor
        keyboard.candidateSlideArea = s.candidateSlideArea
        keyboard.rememberNumberPad = s.rememberNumberPad
        keyboard.smartTargetLevel = s.smartTarget
        TypoCorrector.shared.fastTypingTuning = s.fastTypingCorrection ? .default : .conservative
        if appliedHapticStyle != s.hapticStyle {
            appliedHapticStyle = s.hapticStyle
            haptic = UIImpactFeedbackGenerator(style: s.hapticStyle.impact)
        }
        keyboard.spaceLongPressBehavior = s.spaceLongPressBehavior
        keyboard.showLangSwitchKey = s.showLangSwitchKey
        keyboard.expandKeypressArea = s.expandKeypressArea
        keyboard.glideTypingEnabled = s.glideTyping
        keyboard.glideTypingAllowed = (currentGlideMode != nil)
        keyboard.glideTypingTrail = s.glideTypingTrail
        applyActiveKeyboardLayout()
        keyboard.keySwipeEnabled = s.keySwipeEnabled
        keyboard.keySwipeRestSilent = s.keySwipeRestSilent
        keyboard.keySwipeBindings = s.keySwipeBindings
        keyboard.punctuationPosition = s.punctuationPosition
        keyboard.keyCornerRadiusOverride = s.effectiveKeyRadius
        keyboard.keyPillShape = s.effectiveKeyPill
        keyboard.gridCornerRadius = s.gridKeyShape.radius
        keyboard.numberPadWidePunct = s.numberPadWidePunct
        keyboard.t9ReturnPosition = s.t9ReturnPosition
        keyboard.splitSymbolNumber = s.splitSymbolNumberKey
        keyboard.swapSymbolNumber = s.swapSymbolNumberKey
        keyboard.splitKeyShape = s.splitKeyShape
        keyboard.symbolKeyOpensPicker = s.symbolKeyOpensPicker
        keyboard.symbolChinesePunctuation = s.symbolChinesePunctuation
        keyboard.rimeAsciiPunct = s.rimeAsciiPunct
        keyboard.splitTwins = s.splitTwins
        if GboardFont.use(s.keyFont) { keyboard.fontDidChange() }
        if KeyStyle.applyCandidateFont(size: s.candidateFontSize, weight: s.candidateFontWeight) {
            candidateBar.refreshCandidateFont()
            candidateGrid.refreshCandidateFont()
        }
        candidateGrid.style = s.expandedCandidateStyle
        candidateBar.fill = s.candidateFill
        candidateBar.fillSpan = keyboard.layoutMetrics.isLandscape ? s.expandedCandidateGridSpanLandscape : s.expandedCandidateGridSpanPortrait
        keyboard.letterScalePercent = s.letterScalePercent
        keyboard.landscapeSplitGapPercent = s.landscapeSplit ? s.landscapeSplitGap : 0
        keyboard.keyBorder = s.keyBorder
        keyboard.keyBorderStroke = s.keyBorderStroke
        keyboard.keyRippleEffect = s.keyRippleEffect
        keyboard.swipeTriggerDistance = s.swipeTriggerDistance
        keyboard.glideStartSensitivity = s.glideStartSensitivity
        if traitCollection.userInterfaceIdiom == .pad {
            keyboard.ipadTwoFingerCursorEnabled = s.ipadTwoFingerCursorEnabled
            keyboard.ipadNativeLayout = s.ipadNativeLayout
            keyboard.ipadSplitKeyboardEnabled = s.ipadSplitKeyboardEnabled
            keyboard.ipadSplitGapPercent = s.ipadSplitGapPercent
            keyboard.ipadGestureSensitivity = s.ipadGestureSensitivity
        }

        candidateBar.expandToolbar = s.expandToolbarByDefault
        candidateBar.backOnRight = s.panelBackRight
        candidateBar.showClipboardButton = FeatureAvailability.clipboardAvailable
        if !FeatureAvailability.clipboardAvailable {
            candidateBar.clearClipboardSuggestion()
            if isClipboardPanelOpen {
                setClipboardPanelOpen(false, animated: false)
            }
        }
        candidateBar.disableAnimation = s.disableAnimation
        refreshUpdateReminderBadgeAndBanner()
        ClipboardStore.shared.setMaxUnpinnedLimit(s.clipboardHistoryLimit)
        ClipboardStore.shared.setKeep(s.clipboardKeep)
        CandidateDisplayItem.showPinyinComment = s.candidateShowPinyin
        translatePanel.refreshSettings()
        updateKeyboardMetricsIfNeeded()
        applyOneHandedLayout(s.oneHandedMode, animated: false)
        refreshStatusPanelItems()
    }

    private func isLandscapeLayout(explicitWidth: CGFloat? = nil) -> Bool {
        if traitCollection.verticalSizeClass == .compact {
            return true
        }
        let w = explicitWidth ?? view.bounds.width
        // 视图还没有宽度（首帧前）时按屏幕判断，避免先按竖屏定高、拿到宽度后又改高度
        guard w > 0 else { return Self.screenLooksLandscape() }
        return w > 520
    }

    /// 选哪套尺寸：iPad 上键盘够宽时用 iPad 尺寸（横竖屏看整块屏幕的方向），
    /// 侧拉 / 窄分屏下的窄键盘按 iPhone 竖屏；iPhone 维持原来的判断。
    private func metricsForm(explicitWidth: CGFloat? = nil) -> (pad: Bool, landscape: Bool) {
        if traitCollection.userInterfaceIdiom == .pad || (!isViewLoaded && UIDevice.current.userInterfaceIdiom == .pad) {
            let screen = UIScreen.main.bounds
            var w = explicitWidth ?? (isViewLoaded ? view.bounds.width : 0)
            if w <= 0 { w = screen.width }
            if w >= KeyboardLayoutMetrics.padMinimumWidth {
                return (true, screen.width > screen.height)
            }
            return (false, false)
        }
        return (false, isLandscapeLayout(explicitWidth: explicitWidth))
    }

    private func updateKeyboardMetricsIfNeeded(explicitWidth: CGFloat? = nil) {
        let landscape = isLandscapeLayout(explicitWidth: explicitWidth)
        let s = SharedSettings.shared
        let scalePct = sessionHeightScalePercent
        candidateGrid.spanCount = landscape
            ? s.expandedCandidateGridSpanLandscape
            : s.expandedCandidateGridSpanPortrait
        // 翻译栏展开时从键盘内部让出空间：总高不变，只压矮按键
        if translatePanel.isCompact != landscape { translatePanel.isCompact = landscape }
        let form = metricsForm(explicitWidth: explicitWidth)
        let metrics = KeyboardLayoutMetrics.metrics(
            isLandscape: form.landscape,
            heightScalePercent: scalePct,
            reservedTop: isTranslatePanelOpen ? TranslatePanelView.height(compact: landscape) : 0,
            isPad: form.pad,
            sidePadding: s.keyboardSidePadding,
            horizontalMargin: s.keyHorizontalMargin,
            verticalMargin: s.keyVerticalMargin
        )
        if lastAppliedMetrics != metrics {
            lastAppliedMetrics = metrics
            keyboard.layoutMetrics = metrics
        }
        let panelH = isTranslatePanelOpen ? metrics.reservedTop : 0
        if let tc = translateHeightConstraint, abs(tc.constant - panelH) > 0.5 {
            tc.constant = panelH
        }
        // 只有横竖屏或用户改了键盘高度缩放时总高才会变（这两种情况系统本来就会重排）
        if let hc = heightConstraint, abs(hc.constant - metrics.totalHeight) > 0.5 {
            hc.constant = metrics.totalHeight
        }
    }

    private func applyOneHandedLayout(_ mode: OneHandedMode, animated: Bool) {
        guard appliedOneHandedMode != mode else { return }
        appliedOneHandedMode = mode
        keyboard.cancelAllInteractions()

        NSLayoutConstraint.deactivate(contentFullConstraints)
        NSLayoutConstraint.deactivate(contentLeftConstraints)
        NSLayoutConstraint.deactivate(contentRightConstraints)

        switch mode {
        case .off:
            oneHandedSideRail.isHidden = true
            NSLayoutConstraint.activate(contentFullConstraints)
        case .left:
            oneHandedSideRail.isHidden = false
            oneHandedSideRail.isKeyboardRightAligned = false
            NSLayoutConstraint.activate(contentLeftConstraints)
        case .right:
            oneHandedSideRail.isHidden = false
            oneHandedSideRail.isKeyboardRightAligned = true
            NSLayoutConstraint.activate(contentRightConstraints)
        }

        let useAnim = animated && !SharedSettings.shared.disableAnimation
        if useAnim {
            UIView.animate(withDuration: 0.18, delay: 0, options: [.beginFromCurrentState, .curveEaseOut], animations: {
                self.backdropHost.layoutIfNeeded()
            }) { _ in
                self.keyboard.relayout()
            }
        } else {
            backdropHost.layoutIfNeeded()
            keyboard.relayout()
        }
    }

    private var activeLayoutSpec: KeyboardLayoutSpec {
        let s = SharedSettings.shared
        let id = s.activeKeyboardLayoutId
        if let spec = KeyboardCatalog.findLayout(id) {
            return spec
        }
        if let first = s.enabledKeyboardLayouts.first, let spec = KeyboardCatalog.findLayout(first) {
            return spec
        }
        return KeyboardCatalog.defaultEnglish
    }

    private func applyActiveKeyboardLayout() {
        let spec = activeLayoutSpec
        if spec.compactGlide, let legacy = spec.legacyEnglishLayout {
            keyboard.englishLayout = legacy
            keyboard.customLetterRows = nil
            keyboard.compactEnglish = false
        } else if spec.id == "en_qwerty" || spec.isCompact {
            keyboard.englishLayout = .qwerty
            keyboard.customLetterRows = nil
            keyboard.compactEnglish = spec.isCompact
        } else {
            keyboard.englishLayout = .qwerty
            keyboard.customLetterRows = KeyboardCatalog.swipeRows(for: spec)
            keyboard.compactEnglish = false
        }
        keyboard.customLongPressMap = spec.longPress
        keyboard.activeSpaceLabel = spec.spaceLabel
        let lang = KeyboardCatalog.findLanguage(code: spec.languageCode)
        keyboard.activeLocale = lang?.locale ?? Locale(identifier: "en_US")
        if isAsciiMode, let dictCode = lang?.dictCode, let dir = SharedSettings.shared.sharedLanguageDictDirectory() {
            LanguageDictManager.shared.prepareDict(dictCode: dictCode, in: dir)
        } else {
            LanguageDictManager.shared.releaseExcept(nil)
        }
    }

    private static func extractLetterPrefix(before: String, after: String?, selected: String?) -> String? {
        guard (selected?.isEmpty ?? true) else { return nil }
        if let firstAfter = after?.first, firstAfter.isLetter { return nil }
        let scan = String(before.suffix(32))
        var chars: [Character] = []
        for ch in scan.reversed() {
            if ch.isLetter || ch == "'" || ch == "-" {
                chars.append(ch)
            } else {
                break
            }
        }
        guard !chars.isEmpty else { return nil }
        let prefix = String(chars.reversed())
        guard prefix.first?.isLetter == true else { return nil }
        return prefix
    }

    private var currentGlideMode: GlideTyping.Mode? {
        if isAsciiMode {
            let spec = activeLayoutSpec
            guard KeyboardCatalog.isEnglishLayout(spec.id) else { return nil }
            return .english
        }
        switch activeSchema {
        case .rimeIce:
            return .pinyin
        case .doublePinyinFlypy:
            return .flypy
        default:
            return nil
        }
    }

    /// 仅全拼与小鹤双拼具备对应的邻键纠错字典，其余双拼方案绝不误用小鹤规则
    private var supportsChineseTypoCorrection: Bool {
        !isAsciiMode && activeSchema.supportsChineseGlideAndTypo
    }

    private func prepareGlideAndTypo() {
        let mode = currentGlideMode
        keyboard.glideTypingAllowed = (mode != nil)
        guard let mode else {
            TypoCorrector.shared.clear()
            GlideAlternates.shared.clear()
            return
        }
        guard let sharedDirURL = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil) else { return }
        let userDirURL = SharedSettings.shared.rimeUserDataDirectory()
        TypoCorrector.shared.fastTypingTuning = SharedSettings.shared.fastTypingCorrection ? .default : .conservative
        TypoCorrector.shared.configureStorageAsync(baseDirectory: userDirURL)
        if mode == .pinyin || mode == .flypy {
            GlideTyping.shared.evictOtherChineseDictionary(keeping: mode)
            TypoCorrector.shared.prepare(mode: mode, sharedDataDir: sharedDirURL, storageBaseDir: userDirURL)
        }
        if SharedSettings.shared.glideTyping {
            GlideTyping.shared.prepare(mode: mode, sharedDataDir: sharedDirURL)
            GlideTyping.shared.learned.configure(baseDirectory: userDirURL)
        }
        resetGlideLearning()
    }

    // MARK: 从滑错的词里学习

    private func resetGlideLearning() {
        glideUndo.clear()
        englishTapped = ""
        GlideLearner.shared.reset()
        updateGlideLearningAllowed()
    }

    /// 密码、网址、邮箱这类输入框里不学
    private func updateGlideLearningAllowed() {
        let s = SharedSettings.shared
        GlideLearner.shared.allowed = s.glideTyping && s.glideLearn && cachedEditorAllowsEnglishSuggestions
    }

    /// 按了字母以外的键：上一次滑行算是对的；一直点着打出来的英文词也学一下
    private func glideWordEnded() {
        glideUndo.clear()
        GlideLearner.shared.settle()
        if englishTapped.count >= 2, currentGlideMode == .english {
            GlideLearner.shared.onTyped(mode: .english, code: GlideTyping.englishCode(englishTapped), word: englishTapped)
        }
        englishTapped = ""
    }

    /// 滑行后第一下退格：删掉整个滑出来的词。英文前面自动补的空格留着，接着打正好用得上
    private func deleteGlided(_ last: GlideUndo.Last) -> Bool {
        guard SharedSettings.shared.glideDeleteWord else { return false }
        switch last {
        case .code(let code):
            guard engineReady, isComposingCached else { return false }
            let keys = GlideUndo.keysToErase(code: code, composing: rime.rawInput() ?? "")
            guard keys > 0 else { return false }
            for _ in 0..<keys { _ = rime.processKey(0xff08, mask: 0) }
            syncRimeState()
            return true
        case .word(let word):
            guard !isComposingCached, !isTranslatePanelOpen,
                  let before = textDocumentProxy.documentContextBeforeInput, before.hasSuffix(word) else { return false }
            isUpdatingProxy = true
            for _ in 0..<word.count { textDocumentProxy.deleteBackward() }
            isUpdatingProxy = false
            inputUndoManager.recordDelete(word)
            autoSpaceEngine.onBackspaceOrCursorMove()
            englishAssist.onOtherKeyInput()
            updateAutoCaps()
            refreshEnglishSuggestions()
            return true
        }
    }

    private func nextGlideSeq() -> Int {
        glideSeqLock.lock()
        glidePreviewSeq &+= 1
        let v = glidePreviewSeq
        glideSeqLock.unlock()
        return v
    }

    private func isCurrentGlideSeq(_ seq: Int) -> Bool {
        glideSeqLock.lock()
        let ok = (glidePreviewSeq == seq)
        glideSeqLock.unlock()
        return ok
    }

    private func clearEnglishGlideAlternatesIfNeeded() {
        if glideAltWord != nil {
            glideAltWord = nil
            candidateBar.clearGlideCandidates()
        }
    }

    // MARK: 英文模式单词补全与联想

    private var isEffectiveEnglishMode: Bool {
        if isAsciiMode { return true }
        return engineReady && !isComposingCached && rime.getOption("ascii_mode")
    }

    private func requestSupplementaryLexiconIfNeeded() {
        guard !hasRequestedSupplementaryLexicon else { return }
        hasRequestedSupplementaryLexicon = true
        requestSupplementaryLexicon { [weak self] lexicon in
            self?.englishSuggestionProvider.updateSupplementaryLexicon(lexicon)
        }
    }

    private func clearEnglishSuggestions() {
        englishSuggestionProvider.cancelPending()
        activeEnglishSuggestionPrefix = nil
        candidateBar.clearEnglishSuggestions()
        clearEmailSuffixCandidatesIfNeeded()
    }

    private func clearEmailSuffixCandidatesIfNeeded() {
        guard isShowingEmailSuffixCandidates else { return }
        isShowingEmailSuffixCandidates = false
        if !isComposingCached {
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
        }
    }

    /// 无 App Group 时把钥匙串桥接过来的常用语落盘，再刷新本地存储
    private func refreshQuickPhrasesFromStorage() {
        if !SharedSettings.shared.isAppGroupAvailable,
           let bridged = SharedSettings.shared.quickPhrasesBridgeJSON,
           let data = bridged.data(using: .utf8) {
            QuickPhraseStore.shared.importJSONData(data)
        } else {
            QuickPhraseStore.shared.reloadIfChanged()
        }
    }

    /// 同步并重载个人补全词条（无 App Group 时先从钥匙串桥落盘，再立即检查文件变化，不受 30 秒冷却限制）
    @discardableResult
    private func refreshPersonalCompletionsFromStorage() -> Bool {
        let rimeDir = SharedSettings.shared.rimeUserDataDirectory()
        var changed = false
        if !SharedSettings.shared.isAppGroupAvailable,
           let bridged = SharedSettings.shared.personalCompletionsBridgeText {
            let current = WordLearner.readManualText(in: rimeDir)
            if current != bridged {
                do {
                    try WordLearner.shared.writeManualText(bridged, in: rimeDir)
                    changed = true
                } catch {
                    // 写入失败时仍继续尝试读取本地已有文件
                }
            }
        }
        if WordLearner.shared.reloadManualIfChanged(in: rimeDir) {
            changed = true
        }
        return changed
    }

    private func refreshEnglishSuggestions() {
        guard !isComposingCached,
              !isTranslatePanelOpen,
              !isStatusPanelOpen,
              !isClipboardPanelOpen,
              !isQuickPhrasePanelOpen,
              !isEmojiPanelOpen,
              !isTextEditingPanelOpen,
              glideAltWord == nil,
              !cachedEditorIsSecurePassword else {
            clearEnglishSuggestions()
            return
        }

        let proxy = textDocumentProxy
        let before = proxy.documentContextBeforeInput ?? ""
        let after = proxy.documentContextAfterInput
        let selected = proxy.selectedText

        // 邮箱后缀补全（中英文模式与邮箱框通用）：刚输入 `@` 或 `@域名前缀` 时在候选栏展示可滚动常用后缀
        let afterIsEmailTailChar: Bool = {
            guard let ch = after?.first else { return false }
            return ch.isLetter || ch.isNumber || ch == "." || ch == "-"
        }()
        if SharedSettings.shared.emailSuffixEnabled,
           (selected?.isEmpty ?? true),
           !afterIsEmailTailChar,
           let emailMatch = EmailSuffixPolicy.match(
               beforeCursor: before,
               customText: SharedSettings.shared.customEmailSuffixes,
               limit: 8
           ) {
            englishSuggestionProvider.cancelPending()
            activeEnglishSuggestionPrefix = nil
            candidateBar.clearEnglishSuggestions()
            let items = emailMatch.suggestions.map {
                CandidateDisplayItem(
                    text: $0.displayText,
                    source: .emailSuffix(replaceLength: $0.replaceLength, replacement: $0.replacement)
                )
            }
            isShowingEmailSuffixCandidates = true
            candidateBar.updateCandidates(items, hasMore: false, resetScroll: true)
            return
        }
        clearEmailSuffixCandidatesIfNeeded()

        // 0. 邮箱/网址/搜索框或关闭自动更正的输入框：不跑系统拼写纠错，但仍提示个人补全词条（快捷短语）
        if !cachedEditorAllowsEnglishSuggestions {
            if let manualMatch = WordLearner.shared.completeManualBeforeCursor(
                before: before,
                after: after,
                selected: selected,
                limit: 3
            ) {
                englishSuggestionProvider.cancelPending()
                activeEnglishSuggestionPrefix = manualMatch.prefix
                var items: [EnglishSuggestionItem] = [
                    EnglishSuggestionItem(
                        word: manualMatch.prefix,
                        displayText: "\"\(manualMatch.prefix)\"",
                        isVerbatim: true,
                        isPrimary: false,
                        appendSpaceOnCommit: false
                    ),
                ]
                for (idx, word) in manualMatch.completions.prefix(2).enumerated() {
                    items.append(EnglishSuggestionItem(
                        word: word,
                        displayText: word,
                        isVerbatim: false,
                        isPrimary: idx == 0,
                        appendSpaceOnCommit: false
                    ))
                }
                candidateBar.updateEnglishSuggestions(items)
            } else {
                clearEnglishSuggestions()
            }
            return
        }

        // 1. 含数字或符号的半个词（如个人词条 abc123 打到 abc1、m1、或邮箱打到 someone@ex）：
        //    引擎不会为它组字，靠个人补全词条与 WordLearner.completeToken 在中英文模式下持续补全，候选不消失
        let hasSelection = !(selected?.isEmpty ?? true)
        let afterIsTokenChar: Bool = {
            guard let ch = after?.first else { return false }
            return ch.isLetter || ch.isNumber
        }()
        if !hasSelection && !afterIsTokenChar {
            if let manualToken = WordLearner.shared.completeManualBeforeCursor(
                before: before,
                after: after,
                selected: selected,
                limit: 3
            ), (!isEffectiveEnglishMode || manualToken.prefix.contains(where: { !$0.isLetter })) {
                englishSuggestionProvider.cancelPending()
                activeEnglishSuggestionPrefix = manualToken.prefix
                var items: [EnglishSuggestionItem] = [
                    EnglishSuggestionItem(
                        word: manualToken.prefix,
                        displayText: "\"\(manualToken.prefix)\"",
                        isVerbatim: true,
                        isPrimary: false,
                        appendSpaceOnCommit: false
                    ),
                ]
                for (idx, word) in manualToken.completions.prefix(2).enumerated() {
                    items.append(EnglishSuggestionItem(
                        word: word,
                        displayText: word,
                        isVerbatim: false,
                        isPrimary: idx == 0,
                        appendSpaceOnCommit: false
                    ))
                }
                candidateBar.updateEnglishSuggestions(items)
                return
            }

            if let tokenMatch = WordLearner.shared.completeToken(before: before, limit: 3) {
                englishSuggestionProvider.cancelPending()
                activeEnglishSuggestionPrefix = tokenMatch.token
                var items: [EnglishSuggestionItem] = [
                    EnglishSuggestionItem(
                        word: tokenMatch.token,
                        displayText: "\"\(tokenMatch.token)\"",
                        isVerbatim: true,
                        isPrimary: false,
                        appendSpaceOnCommit: false
                    ),
                ]
                for (idx, word) in tokenMatch.completions.prefix(2).enumerated() {
                    items.append(EnglishSuggestionItem(
                        word: word,
                        displayText: word,
                        isVerbatim: false,
                        isPrimary: idx == 0,
                        appendSpaceOnCommit: false
                    ))
                }
                candidateBar.updateEnglishSuggestions(items)
                return
            }
        }

        // 2. 非英语外语布局：若已下载该语言词典，优先用忽略变音前缀补全（与学词合并）
        if isEffectiveEnglishMode {
            let spec = activeLayoutSpec
            if let lang = KeyboardCatalog.findLanguage(code: spec.languageCode),
               let dictCode = lang.dictCode {
                if let foreignPrefix = Self.extractLetterPrefix(before: before, after: after, selected: selected) {
                    activeEnglishSuggestionPrefix = foreignPrefix
                    let manual = WordLearner.shared.completeManual(code: foreignPrefix, isT9: false, limit: 2)
                    let learned = WordLearner.shared.completeLearned(prefix: foreignPrefix, limit: 3)
                    let dictWords = LanguageDictManager.shared.complete(
                        dictCode: dictCode,
                        prefix: foreignPrefix,
                        limit: 3,
                        locale: lang.locale,
                        learnedWords: learned
                    )
                    let manualSet = Set(manual)
                    let words = manual + dictWords.filter { !manualSet.contains($0) }
                    if !words.isEmpty {
                        var items: [EnglishSuggestionItem] = [
                            EnglishSuggestionItem(
                                word: foreignPrefix,
                                displayText: "\"\(foreignPrefix)\"",
                                isVerbatim: true,
                                isPrimary: false
                            ),
                        ]
                        for (idx, w) in words.prefix(2).enumerated() {
                            items.append(EnglishSuggestionItem(
                                word: w,
                                displayText: w,
                                isVerbatim: false,
                                isPrimary: idx == 0,
                                appendSpaceOnCommit: !manualSet.contains(w)
                            ))
                        }
                        candidateBar.updateEnglishSuggestions(items)
                    }
                    // 西班牙语尚未下载 50k 词典且本地核心词典候选不足 2 条时，异步补充系统西语 UITextChecker 候选
                    if dictCode == SpanishDictionaryCore.dictCode,
                       words.count < 2,
                       !LanguageDictManager.isInstalled(dictCode: dictCode, in: SharedSettings.shared.sharedLanguageDictDirectory()),
                       let esCheckerLang = EnglishAssist.resolveSpellCheckLanguage(forLanguageCode: spec.languageCode) {
                        englishSuggestionProvider.requestForeignSupplement(
                            prefix: foreignPrefix,
                            language: esCheckerLang,
                            existingWords: words,
                            manualSet: manualSet
                        ) { [weak self] result in
                            guard let self else { return }
                            guard self.isEffectiveEnglishMode,
                                  !self.isComposingCached,
                                  !self.isTranslatePanelOpen,
                                  !self.isStatusPanelOpen,
                                  !self.isClipboardPanelOpen,
                                  !self.isQuickPhrasePanelOpen,
                                  !self.isEmojiPanelOpen,
                                  !self.isTextEditingPanelOpen,
                                  self.glideAltWord == nil,
                                  self.activeEnglishSuggestionPrefix == result.prefix else {
                                return
                            }
                            self.candidateBar.updateEnglishSuggestions(result.items)
                        }
                        return
                    }
                    if !words.isEmpty {
                        return
                    }
                }
                clearEnglishSuggestions()
                return
            }
        }

        // 3. 英文模式纯字母前缀：合并个人补全词条（原样大小写）、自学习词与系统 UITextChecker
        guard isEffectiveEnglishMode,
              let prefix = EnglishAssist.extractActiveEnglishPrefix(
                before: before,
                after: after,
                selected: selected
              ) else {
            clearEnglishSuggestions()
            return
        }

        let manualCompletions = WordLearner.shared.completeManual(code: prefix, isT9: false, limit: 2)
        if prefix == activeEnglishSuggestionPrefix && candidateBar.isShowingEnglishSuggestions && manualCompletions.isEmpty {
            return
        }

        activeEnglishSuggestionPrefix = prefix
        let learnedCompletions = WordLearner.shared.completeLearned(prefix: prefix, limit: 3)
        let language = EnglishAssist.resolveEnglishLanguage(from: textInputMode?.primaryLanguage)
        englishSuggestionProvider.requestSuggestions(
            prefix: prefix,
            language: language,
            learnedCompletions: learnedCompletions,
            manualCompletions: manualCompletions
        ) { [weak self] result in
            guard let self else { return }
            guard self.isEffectiveEnglishMode,
                  !self.isComposingCached,
                  !self.isTranslatePanelOpen,
                  !self.isStatusPanelOpen,
                  !self.isClipboardPanelOpen,
                  !self.isQuickPhrasePanelOpen,
                  !self.isEmojiPanelOpen,
                  !self.isTextEditingPanelOpen,
                  self.glideAltWord == nil,
                  self.activeEnglishSuggestionPrefix == result.prefix else {
                return
            }
            // 异步结果回来时输入框已被宿主清空：不再显示旧联想
            if self.isHostFieldEmpty() {
                self.clearEnglishSuggestions()
                return
            }
            if result.items.isEmpty {
                self.candidateBar.clearEnglishSuggestions()
            } else {
                self.candidateBar.updateEnglishSuggestions(result.items)
            }
        }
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
        let sig = ThemeSignature(isDark: dark, style: s.effectiveThemeStyle, seedARGB: s.effectiveSeedARGB)
        let changed = force || (appliedThemeSignature != sig)
        appliedThemeSignature = sig

        if keyboard.isDark != dark { keyboard.isDark = dark }
        if candidateBar.isDark != dark { candidateBar.isDark = dark }
        if candidateGrid.isDark != dark { candidateGrid.isDark = dark }
        if let p = statusPanelIfLoaded, p.isDark != dark { p.isDark = dark }
        if let p = clipboardPanelIfLoaded, p.isDark != dark { p.isDark = dark }
        if let p = quickPhrasePanelIfLoaded, p.isDark != dark { p.isDark = dark }
        if let p = emojiPickerPanelIfLoaded, p.isDark != dark { p.isDark = dark }
        if let p = textEditingPanelIfLoaded, p.isDark != dark { p.isDark = dark }
        if translatePanel.isDark != dark { translatePanel.isDark = dark }
        if oneHandedSideRail.isDark != dark { oneHandedSideRail.isDark = dark }

        if changed {
            keyboard.refreshTheme()
            candidateBar.refreshTheme()
            candidateGrid.refreshTheme()
            statusPanelIfLoaded?.refreshTheme()
            clipboardPanelIfLoaded?.refreshTheme()
            quickPhrasePanelIfLoaded?.refreshTheme()
            emojiPickerPanelIfLoaded?.refreshTheme()
            textEditingPanelIfLoaded?.refreshTheme()
            translatePanel.refreshTheme()
            oneHandedSideRail.refreshTheme()
        }
    }

    /// 对齐安卓 KeyboardWindow.onStartInput：数字/电话输入框自动进入数字层；普通框遵循 reset_keyboard_on_focus_change
    private func applyInitialLayerForKeyboardType() {
        autoPair.reset()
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
        // 中文模式或未开启英文句首自动大写时直接 O(1) 返回，消除每次敲键无谓的 textDocumentProxy IPC
        guard isAsciiMode && SharedSettings.shared.englishAutoCapitalize else {
            keyboard.setAutoCaps(false)
            return
        }
        let shouldCap = englishAssist.shouldAutoCap(proxy: textDocumentProxy, isAsciiMode: isAsciiMode)
        keyboard.setAutoCaps(shouldCap)
    }

    private func refreshStatusPanelItems() {
        // 没打开时不必刷新：打开那一刻会再刷一次
        guard isStatusPanelOpen, let statusPanel = statusPanelIfLoaded else { return }
        let s = SharedSettings.shared
        let sync = ClipSyncManager.shared
        let items = StatusPanelView.buildOrderedItems(
            autoSpace: s.autoSpaceAfterPeriod,
            oneHandedMode: s.oneHandedMode,
            clipSyncEnabled: sync.isEnabled,
            clipSyncShortState: sync.shortState(),
            transferAvailable: FeatureAvailability.transferAvailable,
            clipSyncAvailable: FeatureAvailability.clipSyncAvailable,
            dictSyncAvailable: FeatureAvailability.dictSyncAvailable,
            traditionalization: s.outputsTraditional(s.selectedSchema),
            fullShape: s.rimeFullShape,
            emoji: s.rimeEmoji,
            asciiPunct: s.rimeAsciiPunct,
            searchSingleChar: s.rimeSearchSingleChar,
            schema: activeSchema,
            savedOrder: s.statusAreaOrder
        ).filter { !s.hiddenStatusTiles.contains($0.orderKey) }
        statusPanel.update(items: items, currentSchema: activeSchema)
        statusPanel.updateBannerVersion = currentVisibleUpdateVersion()
    }

    private func currentVisibleUpdateVersion() -> String? {
        let s = SharedSettings.shared
        let current = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
        return UpdateReminderPolicy.visibleVersion(
            foundVersion: s.foundVersion,
            currentVersion: current,
            skippedVersion: s.skippedUpdateVersion,
            autoCheckEnabled: s.autoCheckUpdate
        )
    }

    private func refreshUpdateReminderBadgeAndBanner() {
        let ver = currentVisibleUpdateVersion()
        candidateBar.hasUpdateBadge = (ver != nil)
        statusPanelIfLoaded?.updateBannerVersion = ver
    }

    // MARK: Rime 初始化与状态同步

    /// 引擎当前装载的是哪份数据。整个进程共用一个引擎，所以是静态的；只在 rimeQueue 上读写
    private static var loadedEngineData: String?

    /// 同步过词库、换了雾凇或万象、装了或删了语法模型，都要重启引擎才生效
    private static func engineDataStamp(_ s: SharedSettings) -> String {
        "\(s.rimeDataReloadToken)|\(s.pinyinDict.rawValue)|\(GrammarModel.stamp(in: s.rimeUserDataDirectory()))"
    }

    /// 免费签名：App 里点了下载语法模型，由键盘自己下；进度短暂显示在候选栏，正在打字就不打扰
    private func updateGrammarModel() {
        GrammarModelKeeper.update(
            hasFullAccess: hasFullAccess,
            onText: { [weak self] text in
                guard let self, !self.isComposingCached else { return }
                self.candidateBar.showToast(text, duration: 2)
            },
            onChange: { [weak self] in
                guard let self, self.isViewLoaded, !self.isComposingCached else { return }
                self.syncSchemaAndOptionsToEngine(force: false)
            }
        )
    }

    private static func optionMap(_ o: RimeOptionsSignature) -> [String: NSNumber] {
        var map: [String: NSNumber] = [
            "ascii_mode": NSNumber(value: o.asciiMode),
            "ascii_punct": NSNumber(value: o.asciiPunct),
            "full_shape": NSNumber(value: o.fullShape),
            "traditionalization": NSNumber(value: o.traditionalization && o.schema.simplifyOption == nil),
            "emoji": NSNumber(value: o.emoji),
            "search_single_char": NSNumber(value: o.searchSingleChar),
            "fuzzy_exact_first": NSNumber(value: o.fuzzyExactFirst),
        ]
        // 注音、仓颉这类本来就出繁体，要简体时打开它们自己的开关
        if let simplify = o.schema.simplifyOption {
            map[simplify] = NSNumber(value: !o.traditionalization)
        }
        return map
    }

    /// 让引擎就绪并套上当前方案与开关：启动、重载词库、切换方案全在后台队列做，主线程绝不等引擎的锁。
    /// 以前每次弹出键盘都在主线程重新加载一遍方案，还可能撞上正在导出的词库，键盘就会卡住一两秒。
    /// 完成之前按下的键先排队（见 pendingKeyEvents），就绪后按顺序补上。
    private var dropsStaleComposition = false
    private let borderBeam = BorderBeamView()

    private func prepareEngine() {
        guard !isEngineInitializing else { return }
        guard let sharedDir = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil)?.path else {
            candidateBar.showToast("未找到 Rime 词库", duration: 2.5)
            return
        }
        let desired = currentDesiredRimeOptions()
        let overlay = SharedSettings.shared.pinyinDict.overlay
        isEngineInitializing = true
        engineReady = false
        let dropsStale = dropsStaleComposition
        dropsStaleComposition = false
        // 只有真的慢时才显示「词库加载中…」，避免一闪而过的提示条
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
            guard let self, self.isEngineInitializing, !self.engineReady else { return }
            self.candidateBar.setPersistentStatus("词库加载中…")
        }

        let begin = CACurrentMediaTime()
        let sp = KeyboardPerfMonitor.shared.beginInterval("RimeStartup")
        Self.rimeQueue.async { [weak self] in
            let queuedMs = (CACurrentMediaTime() - begin) * 1000.0
            let bridge = RimeBridge.sharedInstance()
            let warm = bridge.isReady && Self.loadedEngineData == desired.engineData
            if !warm { bridge.shutdown() } else if dropsStale { bridge.clearComposition() }
            bridge.configureSchema(desired.resolvedSchemaId, options: Self.optionMap(desired))
            var ok = true
            if !warm {
                _ = RimeDictSyncManager.shared.ensureInstallationId()
                let userDir = SharedSettings.shared.rimeUserDataDirectory()
                GrammarModelKeeper.engineWillStart()
                bridge.overlayDirName = overlay
                ok = bridge.start(
                    withSharedDataDir: sharedDir,
                    userDataDir: userDir.path
                )
                Self.loadedEngineData = ok ? desired.engineData : nil
            }
            let elapsedMs = (CACurrentMediaTime() - begin) * 1000.0
            DispatchQueue.main.async {
                KeyboardPerfMonitor.shared.endInterval("RimeStartup", sp)
                KeyboardPerfMonitor.shared.record(
                    event: "RimeStartup",
                    durationMs: elapsedMs,
                    detail: (ok ? (warm ? "warm" : "cold") : "fail") + String(format: " wait=%.0f", queuedMs),
                    enabled: SharedSettings.shared.perfLoggingEnabled
                )
                self?.engineDidPrepare(ok: ok, applied: desired)
            }
        }
    }

    private func engineDidPrepare(ok: Bool, applied: RimeOptionsSignature) {
        isEngineInitializing = false
        guard ok else {
            candidateBar.setPersistentStatus(nil)
            engineReady = false
            // 引擎起不来也别吞掉已经按下的字母
            let typed = pendingKeyText
            pendingKeyEvents.removeAll()
            if !typed.isEmpty { insertProcessedText(typed, allowAutoSpace: false) }
            candidateBar.showToast("词库初始化失败", duration: 2.5)
            startDeferredGlidePreparation()
            return
        }
        if currentDesiredRimeOptions() != applied {
            // 准备期间用户又换了方案或开关：再套一次，排队的键继续等
            prepareEngine()
            return
        }
        candidateBar.setPersistentStatus(nil)
        engineReady = true
        lastSyncedRimeOptions = applied
        if isComposingCached { syncRimeState() }
        replayPendingKeys()
        startDeferredGlidePreparation()
    }

    /// 滑行词典与纠错模型等引擎就绪后再加载，弹出键盘时不和它抢处理器与磁盘
    private var glidePreparationPending = false

    private func startDeferredGlidePreparation() {
        guard glidePreparationPending else { return }
        glidePreparationPending = false
        prepareGlideAndTypo()
    }

    private func currentDesiredRimeOptions() -> RimeOptionsSignature {
        let s = SharedSettings.shared
        return RimeOptionsSignature(
            schema: s.selectedSchema,
            resolvedSchemaId: s.resolvedRimeSchemaId,
            asciiMode: isAsciiMode,
            asciiPunct: s.rimeAsciiPunct,
            fullShape: s.rimeFullShape,
            traditionalization: s.outputsTraditional(s.selectedSchema),
            emoji: s.rimeEmoji,
            searchSingleChar: s.rimeSearchSingleChar,
            fuzzyExactFirst: s.fuzzyExactFirst,
            engineData: Self.engineDataStamp(s)
        )
    }

    /// 把当前方案与开关套到界面上；和引擎里的不同（或 force）时再交给后台套到引擎上
    private func syncSchemaAndOptionsToEngine(force: Bool) {
        let desired = currentDesiredRimeOptions()
        let logicalSchemaChanged = (activeSchema != desired.schema)
        activeSchema = desired.schema
        candidateBar.isAsciiMode = isAsciiMode
        keyboard.isAsciiMode = isAsciiMode
        keyboard.activeSchema = activeSchema
        keyboard.glideTypingAllowed = (currentGlideMode != nil)

        guard force || lastSyncedRimeOptions != desired else {
            return
        }
        refreshStatusPanelItems()
        if logicalSchemaChanged {
            prepareGlideAndTypo()
        }
        prepareEngine()
    }

    // MARK: 引擎就绪前按下的键

    /// 中文模式下引擎还没就绪：按键先排队
    private var shouldQueueKeys: Bool {
        isEngineInitializing && !engineReady && !isAsciiMode
    }

    private var pendingKeyText: String {
        pendingKeyEvents.map { key -> String in
            switch key {
            case .text(let s): return s
            case .space: return " "
            case .enter: return "\n"
            }
        }.joined()
    }

    /// 排队的字母先显示在输入框里，免得看起来像没按到
    private func queueKey(_ key: PendingKey) {
        pendingKeyEvents.append(key)
        showPendingKeys()
    }

    private func showPendingKeys() {
        let text = pendingKeyText.trimmingCharacters(in: .newlines)
        if isTranslatePanelOpen {
            translatePanel.onComposingText(text)
            return
        }
        let prev = isUpdatingProxy
        isUpdatingProxy = true
        defer { isUpdatingProxy = prev }
        if text.isEmpty {
            clearHostMarkedText()
        } else {
            let len = (text as NSString).length
            textDocumentProxy.setMarkedText(text, selectedRange: NSRange(location: len, length: 0))
            hasMarkedText = true
        }
    }

    private func replayPendingKeys() {
        guard !pendingKeyEvents.isEmpty else { return }
        let queued = pendingKeyEvents
        pendingKeyEvents.removeAll()
        for key in queued {
            switch key {
            case .text(let s): sendCharacterThroughRime(s, resetSingleShift: false)
            case .space: performSpace()
            case .enter: keyboardViewDidTapReturn(keyboard)
            }
        }
    }

    /// 统一文本上屏入口：翻译条开启时拦截到翻译原文区；否则经「. ,」后自动加空格引擎写入 `textDocumentProxy` 并记入内部撤销栈
    /// - Parameter typed: 用户自己打出来的字，结尾是括号、引号时按需要成对补全；粘贴、滑行等整段的文字不算
    private func insertProcessedText(_ raw: String, allowAutoSpace: Bool, typed: Bool = false) {
        guard !raw.isEmpty else { return }
        if isTranslatePanelOpen {
            translatePanel.onCommitText(raw)
            return
        }
        let proxy = textDocumentProxy
        let prevUpdating = isUpdatingProxy
        isUpdatingProxy = true
        defer { isUpdatingProxy = prevUpdating }
        if typed, insertPaired(raw) { return }

        if allowAutoSpace {
            let final = autoSpaceEngine.processCommit(
                raw,
                proxy: proxy,
                enabled: SharedSettings.shared.autoSpaceAfterPeriod,
                isAsciiMode: isAsciiMode
            )
            if let textToInsert = final, !textToInsert.isEmpty {
                writeCommitToHost(textToInsert)
                inputUndoManager.recordInsert(textToInsert)
            } else if hasMarkedText {
                clearHostMarkedText()
            }
        } else {
            autoSpaceEngine.reset()
            writeCommitToHost(raw)
            inputUndoManager.recordInsert(raw)
        }
    }

    /// 结尾是括号、引号：补上另一半或跳过已经补好的。返回 false 表示照常输入
    private func insertPaired(_ text: String) -> Bool {
        let proxy = textDocumentProxy
        guard SharedSettings.shared.autoPairSymbols, let mark = text.last, AutoPair.concerns(mark),
              proxy.isSecureTextEntry != true, (proxy.selectedText ?? "").isEmpty else { return false }
        switch proxy.keyboardType ?? .default {
        case .URL, .emailAddress, .numberPad, .phonePad, .decimalPad, .asciiCapableNumberPad: return false
        default: break
        }
        let body = String(text.dropLast())
        let before = (proxy.documentContextBeforeInput ?? "") + body
        switch autoPair.onType(mark, before: before, next: proxy.documentContextAfterInput?.first) {
        case .plain:
            return false
        case .open(let open, let close):
            let typedText = body + String(open)
            autoSpaceEngine.reset()
            writeCommitToHost(typedText)
            inputUndoManager.recordInsert(typedText)
            proxy.insertText(String(close))
            proxy.adjustTextPosition(byCharacterOffset: -1)
        case .close:
            autoSpaceEngine.reset()
            if !body.isEmpty {
                writeCommitToHost(body)
                inputUndoManager.recordInsert(body)
            } else {
                clearHostMarkedText()
            }
            proxy.adjustTextPosition(byCharacterOffset: 1)
        }
        return true
    }

    /// 光标夹在刚补好的一对中间：退格前先去掉右半边，左半边照常删
    private func removeEmptyPairTail() {
        guard !autoPair.idle else { return }
        let proxy = textDocumentProxy
        guard (proxy.selectedText ?? "").isEmpty,
              autoPair.onBackspace(before: proxy.documentContextBeforeInput?.last, after: proxy.documentContextAfterInput?.first)
        else { return }
        proxy.adjustTextPosition(byCharacterOffset: 1)
        proxy.deleteBackward()
    }

    /// 真正写入宿主。宿主里还挂着 marked text（拼音预编辑）时，用「setMarkedText(上屏文本) + unmarkText」原地替换，
    /// 不依赖宿主在 insertText 时自动替换 marked text——小黑盒等自绘输入框不会替换，导致拼音字母残留、候选词插在后面。
    /// 系统原生 UITextView 对两种写法表现一致。
    private func writeCommitToHost(_ text: String) {
        let proxy = textDocumentProxy
        if hasMarkedText {
            let utf16Len = (text as NSString).length
            proxy.setMarkedText(text, selectedRange: NSRange(location: utf16Len, length: 0))
            proxy.unmarkText()
            hasMarkedText = false
            isGlidePreviewMarked = false
        } else {
            proxy.insertText(text)
        }
    }

    /// 撤掉宿主里的 marked text（不上屏任何内容）
    private func clearHostMarkedText() {
        guard hasMarkedText else { return }
        let proxy = textDocumentProxy
        proxy.setMarkedText("", selectedRange: NSRange(location: 0, length: 0))
        proxy.unmarkText()
        hasMarkedText = false
        currentMarkedPreedit = ""
        isGlidePreviewMarked = false
    }

    private func syncRimeState() {
        let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
        let snapshot = rime.stateSnapshot(withCandidateLimit: UInt(batch))
        applyRimeSnapshot(snapshot)
    }

    /// 立即融合 Rime 原生候选 + 中文滑行备选词（零耗时，保证每次按键 0ms 首帧上屏）
    /// 藏起「已忘记」的中文词（与安卓共用的屏蔽表）；全被藏掉时原样返回，不让候选栏空着
    private func visibleRimeItems(_ items: [RimeCandidateItem]) -> [RimeCandidateItem] {
        guard !items.isEmpty else { return items }
        let kept = items.filter { !WordLearner.shared.isForgottenChinese($0.text) }
        return kept.isEmpty ? items : kept
    }

    private func injectPersonalCompletions(into base: [CandidateDisplayItem]) -> [CandidateDisplayItem] {
        guard !currentComposingRawInput.isEmpty, !cachedEditorIsSecurePassword else { return base }
        let hits = WordLearner.shared.completeManual(
            code: currentComposingRawInput,
            isT9: keyboard.board == .t9,
            limit: 3
        )
        let withManual = WordLearner.mergeManualCompletions(
            hits,
            into: base,
            textOf: { $0.text },
            makeManual: { CandidateDisplayItem(text: $0, source: .manualCompletion) }
        )
        // 中文模式下刚打出 `name@` 再继续打字母（触发 Rime 组字）时，优先在候选首位提示匹配的邮箱后缀
        if SharedSettings.shared.emailSuffixEnabled,
           let rawBefore = textDocumentProxy.documentContextBeforeInput {
            let committedBefore: String
            if hasMarkedText, !currentMarkedPreedit.isEmpty, rawBefore.hasSuffix(currentMarkedPreedit) {
                committedBefore = String(rawBefore.dropLast(currentMarkedPreedit.count))
            } else {
                committedBefore = rawBefore
            }
            if let emailMatch = EmailSuffixPolicy.match(
                beforeCursor: committedBefore,
                composingRaw: currentComposingRawInput,
                customText: SharedSettings.shared.customEmailSuffixes,
                limit: 4
            ) {
                let emailItems = emailMatch.suggestions.map {
                    CandidateDisplayItem(
                        text: $0.displayText,
                        source: .emailSuffix(replaceLength: $0.replaceLength, replacement: $0.replacement)
                    )
                }
                return emailItems + withManual
            }
        }
        return withManual
    }

    private func buildImmediateDisplayedCandidates(from allRimeItems: [RimeCandidateItem]) -> [CandidateDisplayItem] {
        let rimeItems = visibleRimeItems(allRimeItems)
        primaryCorrectionWord = nil
        primaryCorrectionCode = nil

        let alts = GlideAlternates.shared.current
        if !alts.isEmpty && !rimeItems.isEmpty {
            let first = rimeItems[0]
            var merged: [CandidateDisplayItem] = []
            merged.reserveCapacity(rimeItems.count + alts.count)
            merged.append(CandidateDisplayItem(rimeItem: first))
            var altWords = Set<String>()
            for alt in alts {
                if alt.word != first.text && altWords.insert(alt.word).inserted {
                    merged.append(CandidateDisplayItem(text: alt.word, source: .glideAlternate(code: alt.code)))
                }
            }
            for item in rimeItems.dropFirst() {
                if !altWords.contains(item.text) {
                    merged.append(CandidateDisplayItem(rimeItem: item))
                }
            }
            return injectPersonalCompletions(into: merged)
        }
        return injectPersonalCompletions(into: rimeItems.map { CandidateDisplayItem(rimeItem: $0) })
    }

    /// 合并后台邻键纠错结果到当前 Rime 候选（对齐安卓 HorizontalCandidateComponent.onCandidateUpdate）
    private func mergeTypoSuggestions(
        _ sugs: [TypoCorrector.Suggestion],
        into allRimeItems: [RimeCandidateItem]
    ) -> [CandidateDisplayItem] {
        let rimeItems = visibleRimeItems(allRimeItems)
        guard !sugs.isEmpty else {
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
            return injectPersonalCompletions(into: rimeItems.map { CandidateDisplayItem(rimeItem: $0) })
        }
        let sugWords = Set(sugs.map { $0.word })
        let promote = sugs[0].promotePrimary
        var merged: [CandidateDisplayItem] = []
        merged.reserveCapacity(rimeItems.count + sugs.count)
        if promote {
            for s in sugs {
                merged.append(CandidateDisplayItem(text: s.word, source: .typoCorrection(code: s.code)))
            }
            for item in rimeItems where !sugWords.contains(item.text) {
                merged.append(CandidateDisplayItem(rimeItem: item))
            }
            primaryCorrectionWord = sugs[0].word
            primaryCorrectionCode = sugs[0].code
        } else {
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
            if let first = rimeItems.first {
                merged.append(CandidateDisplayItem(rimeItem: first))
            }
            for s in sugs {
                merged.append(CandidateDisplayItem(text: s.word, source: .typoCorrection(code: s.code)))
            }
            for item in rimeItems.dropFirst() where !sugWords.contains(item.text) {
                merged.append(CandidateDisplayItem(rimeItem: item))
            }
        }
        return injectPersonalCompletions(into: merged)
    }

    /// 将较重的邻键纠错 Beam Search 移至后台串行队列，避免阻塞 120Hz 主线程打字帧率
    /// 最新一次纠错请求的序号（后台队列读，所以用锁）
    private static let typoLatestSeq = LockedValue<Int>(0)

    private func scheduleAsyncTypoSuggestions(for rimeItems: [RimeCandidateItem]) {
        typoSuggestSeq &+= 1
        let seq = typoSuggestSeq
        guard supportsChineseTypoCorrection,
              GlideAlternates.shared.current.isEmpty,
              TypoCorrector.shared.hasPendingTaps else {
            return
        }
        let texts = rimeItems.map { $0.text }
        let geom = keyboard.currentGlideGeometry()
        let perfEnabled = SharedSettings.shared.perfLoggingEnabled
        let delaySec = Double(TypoCorrector.shared.recommendedDebounceMs(rimeCandidateTexts: texts)) / 1000.0
        Self.typoLatestSeq.withLock { $0 = seq }
        // 自适应防抖：音节已非法或候选不完整时 15ms 快速出纠错，正常连打保持 45ms 避免无谓搜索。
        Self.typoSuggestQueue.asyncAfter(deadline: .now() + delaySec) { [weak self] in
            guard KeyboardViewController.typoLatestSeq.withLock({ $0 }) == seq else { return }
            let t0 = CACurrentMediaTime()
            let sugs = TypoCorrector.shared.suggest(rimeCandidateTexts: texts, geometry: geom)
            let elapsedMs = (CACurrentMediaTime() - t0) * 1000.0
            DispatchQueue.main.async {
                guard let self, self.typoSuggestSeq == seq, self.isComposingCached else { return }
                self.typoCompletedSeq = seq
                if perfEnabled && elapsedMs >= 0.5 {
                    KeyboardPerfMonitor.shared.record(
                        event: "TypoSuggestBg",
                        durationMs: elapsedMs,
                        detail: sugs.isEmpty ? "empty" : "hits=\(sugs.count)",
                        enabled: true
                    )
                }
                guard !sugs.isEmpty else { return }
                self.displayedCandidates = self.mergeTypoSuggestions(sugs, into: self.loadedCandidates)
                self.candidateBar.updateCandidates(self.displayedCandidates, hasMore: self.hasMoreCandidates, resetScroll: false, deferIfTouching: true)
                if self.isGridExpanded {
                    self.candidateGrid.updateCandidates(self.displayedCandidates, hasMore: self.hasMoreCandidates, resetScroll: false, deferIfTouching: true)
                }
            }
        }
    }

    private func applyRimeSnapshot(_ snapshot: RimeStateSnapshot) {
        let candSp = KeyboardPerfMonitor.shared.beginInterval("CandidateUpdate")
        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            updateAutoCaps()
            KeyboardPerfMonitor.shared.endInterval("CandidateUpdate", candSp)
        }

        if let commit = snapshot.commitText, !commit.isEmpty {
            // hasMarkedText 由 writeCommitToHost 负责清掉：它需要知道宿主里还有 marked text 才能原地替换
            insertProcessedText(commit, allowAutoSpace: true, typed: true)
            if !isTranslatePanelOpen {
                hasMarkedText = false
                isGlidePreviewMarked = false
            }
        }

        let composing = snapshot.isComposing
        isComposingCached = composing
        currentComposingRawInput = composing ? (rime.rawInput() ?? "") : ""
        GlideAlternates.shared.composing = composing
        let board = keyboard.board
        let preedit = composing
            ? (board.mergesLetters
                ? MergedKeyPreedit.display(preedit: snapshot.preedit, comment: snapshot.candidates.first?.comment)
                : snapshot.preedit)
            : nil
        keyboard.separating = composing && !isAsciiMode && SharedSettings.shared.capsSeparator
            && (activeSchema == .rimeIce || activeSchema == .lunaPinyin)
        if board == .t9 {
            keyboard.syllables = composing ? T9Syllables.sideList(forPending: T9Syllables.pendingDigits(in: currentComposingRawInput)) : []
        }

        if isTranslatePanelOpen {
            translatePanel.onComposingText(preedit ?? "")
        } else {
            if let preedit, !preedit.isEmpty {
                let utf16Len = (preedit as NSString).length
                let atEnd = snapshot.caret >= UInt((snapshot.preedit ?? "").utf16.count)
                proxy.setMarkedText(preedit, selectedRange: NSRange(location: atEnd ? utf16Len : min(Int(snapshot.caret), utf16Len), length: 0))
                hasMarkedText = true
                currentMarkedPreedit = preedit
                isGlidePreviewMarked = false
            } else if hasMarkedText {
                proxy.setMarkedText("", selectedRange: NSRange(location: 0, length: 0))
                proxy.unmarkText()
                hasMarkedText = false
                currentMarkedPreedit = ""
                isGlidePreviewMarked = false
            }
        }

        if composing {
            isShowingEmailSuffixCandidates = false
            closeNonCandidateOverlayPanels(animated: !SharedSettings.shared.disableAnimation)
            loadedCandidates = snapshot.candidates
            hasMoreCandidates = snapshot.hasMoreCandidates
            displayedCandidates = buildImmediateDisplayedCandidates(from: loadedCandidates)
            candidateBar.updateCandidates(displayedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
            if isGridExpanded {
                candidateGrid.updateCandidates(displayedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
            }
            scheduleAsyncTypoSuggestions(for: loadedCandidates)
        } else {
            typoSuggestSeq &+= 1
            GlideAlternates.shared.clear()
            TypoCorrector.shared.clear()
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
            loadedCandidates = []
            displayedCandidates = []
            hasMoreCandidates = false
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
            if isGridExpanded {
                setGridExpanded(false)
            }
        }

        keyboard.refreshReturnKey()
    }

    private func loadMoreCandidates(batchSize: Int) {
        guard engineReady && hasMoreCandidates && isComposingCached else { return }
        var more: ObjCBool = false
        let next = rime.candidates(from: UInt(loadedCandidates.count), limit: UInt(batchSize), hasMore: &more)
        hasMoreCandidates = more.boolValue
        guard !next.isEmpty else { return }
        loadedCandidates.append(contentsOf: next)
        let injectedWords = Set(displayedCandidates.compactMap { item -> String? in
            switch item.source {
            case .rime: return nil
            case .manualCompletion, .emailSuffix, .glideAlternate, .typoCorrection: return item.text
            }
        })
        let appended = next.compactMap { item -> CandidateDisplayItem? in
            if injectedWords.contains(item.text) { return nil }
            return CandidateDisplayItem(rimeItem: item)
        }
        guard !appended.isEmpty else { return }
        displayedCandidates.append(contentsOf: appended)
        candidateBar.updateCandidates(displayedCandidates, hasMore: hasMoreCandidates, resetScroll: false)
        if isGridExpanded {
            candidateGrid.updateCandidates(displayedCandidates, hasMore: hasMoreCandidates, resetScroll: false)
        }
    }

    // MARK: 面板切换（候选网格 / 状态面板 / 剪贴板 / 表情 / 文本编辑 / 内联翻译）

    private var activeOverlayView: UIView? {
        if isGridExpanded { return candidateGrid }
        if isStatusPanelOpen { return statusPanel }
        if isClipboardPanelOpen { return clipboardPanel }
        if isQuickPhrasePanelOpen { return quickPhrasePanel }
        if isEmojiPanelOpen { return emojiPickerPanel }
        if isTextEditingPanelOpen { return textEditingPanel }
        return nil
    }

    private func closeAllOverlayPanels(animated: Bool) {
        setGridExpanded(false, animated: animated)
        setStatusPanelOpen(false, animated: animated)
        setClipboardPanelOpen(false, animated: animated)
        setQuickPhrasePanelOpen(false, animated: animated)
        setEmojiPanelOpen(false, animated: animated)
        setTextEditingPanelOpen(false, animated: animated)
    }

    private func closeNonCandidateOverlayPanels(animated: Bool) {
        if isStatusPanelOpen { setStatusPanelOpen(false, animated: animated) }
        if isClipboardPanelOpen { setClipboardPanelOpen(false, animated: animated) }
        if isQuickPhrasePanelOpen { setQuickPhrasePanelOpen(false, animated: animated) }
        if isEmojiPanelOpen { setEmojiPanelOpen(false, animated: animated) }
        if isTextEditingPanelOpen { setTextEditingPanelOpen(false, animated: animated) }
    }

    private func setTranslatePanelOpen(_ open: Bool, commitExisting: Bool = true, animated: Bool = true) {
        guard isTranslatePanelOpen != open else { return }
        isTranslatePanelOpen = open
        candidateBar.isTranslatePanelOpen = open
        dismissLangChoicePopup(animated: false)

        let useAnim = animated && !SharedSettings.shared.disableAnimation
        if open {
            clearEnglishSuggestions()
            commitCurrentCompositionIfNeeded()
            closeAllOverlayPanels(animated: false)
            translatePanel.hasFullAccess = hasFullAccess
            translatePanel.activate()
            translatePanel.layer.removeAllAnimations()
            translatePanel.isHidden = false
            updateKeyboardMetricsIfNeeded()
            if useAnim {
                // 对齐安卓 TranslatePanel.animateExpand：alpha 0->1 + scaleY 0.86->1 + translationY 10->0，190ms Decelerate(2)
                translatePanel.alpha = 0
                translatePanel.transform = CGAffineTransform(translationX: 0, y: 10).scaledBy(x: 1, y: 0.86)
                UIView.animate(withDuration: 0.19, delay: 0, options: [.beginFromCurrentState, .curveEaseOut]) {
                    self.view.layoutIfNeeded()
                    self.translatePanel.alpha = 1
                    self.translatePanel.transform = .identity
                }
            } else {
                translatePanel.alpha = 1
                translatePanel.transform = .identity
                view.layoutIfNeeded()
            }
        } else {
            translatePanel.deactivate(commitExisting: commitExisting)
            updateKeyboardMetricsIfNeeded()
            if useAnim {
                UIView.animate(withDuration: 0.15, delay: 0, options: [.beginFromCurrentState, .curveEaseIn]) {
                    self.view.layoutIfNeeded()
                    self.translatePanel.alpha = 0
                    self.translatePanel.transform = CGAffineTransform(translationX: 0, y: 10).scaledBy(x: 1, y: 0.86)
                } completion: { [weak self] _ in
                    guard let self, !self.isTranslatePanelOpen else { return }
                    self.translatePanel.isHidden = true
                    self.translatePanel.alpha = 1
                    self.translatePanel.transform = .identity
                }
            } else {
                translatePanel.isHidden = true
                translatePanel.alpha = 1
                translatePanel.transform = .identity
                view.layoutIfNeeded()
            }
        }
    }

    /// 切换到一个新的覆盖面板前，静默关闭其他覆盖面板的状态与视图，避免中途把 `keyboard` 显露出来造成重叠闪烁
    private func deactivateOtherOverlayPanels(except target: UIView) {
        if target !== candidateGrid && isGridExpanded {
            isGridExpanded = false
            candidateBar.isExpanded = false
            candidateGrid.layer.removeAllAnimations()
            candidateGrid.isHidden = true
            candidateGrid.alpha = 1
        }
        if isStatusPanelOpen && target !== statusPanel {
            isStatusPanelOpen = false
            candidateBar.isStatusPanelOpen = false
            statusPanel.hideOverlays()
            statusPanel.layer.removeAllAnimations()
            statusPanel.isHidden = true
            statusPanel.alpha = 1
        }
        if isClipboardPanelOpen && target !== clipboardPanel {
            isClipboardPanelOpen = false
            candidateBar.isClipboardPanelOpen = false
            clipboardPanel.hideOverlays()
            clipboardPanel.layer.removeAllAnimations()
            clipboardPanel.isHidden = true
            clipboardPanel.alpha = 1
        }
        if isQuickPhrasePanelOpen && target !== quickPhrasePanel {
            isQuickPhrasePanelOpen = false
            quickPhrasePanel.hideOverlays()
            if emojiPickerPanelIfLoaded == nil || target !== emojiPickerPanelIfLoaded,
               textEditingPanelIfLoaded == nil || target !== textEditingPanelIfLoaded {
                candidateBar.setExtendedBarMode(.none)
            }
            quickPhrasePanel.layer.removeAllAnimations()
            quickPhrasePanel.isHidden = true
            quickPhrasePanel.alpha = 1
        }
        if isEmojiPanelOpen && target !== emojiPickerPanel {
            isEmojiPanelOpen = false
            emojiPickerPanel.cancelInteractions()
            if (textEditingPanelIfLoaded == nil || target !== textEditingPanelIfLoaded) &&
               (quickPhrasePanelIfLoaded == nil || target !== quickPhrasePanelIfLoaded) {
                candidateBar.setExtendedBarMode(.none)
            }
            emojiPickerPanel.layer.removeAllAnimations()
            emojiPickerPanel.isHidden = true
            emojiPickerPanel.alpha = 1
        }
        if isTextEditingPanelOpen && target !== textEditingPanel {
            isTextEditingPanelOpen = false
            textEditingPanel.cancelInteractions()
            if (emojiPickerPanelIfLoaded == nil || target !== emojiPickerPanelIfLoaded) &&
               (quickPhrasePanelIfLoaded == nil || target !== quickPhrasePanelIfLoaded) {
                candidateBar.setExtendedBarMode(.none)
            }
            textEditingPanel.layer.removeAllAnimations()
            textEditingPanel.isHidden = true
            textEditingPanel.alpha = 1
        }
    }

    /// 对齐安卓 InputWindowManager 面板过渡动画：
    /// 旧面板 90ms 淡出；新面板 260ms 上升淡入（translationY +28pt -> 0, alpha 0 -> 1, PathInterpolator(0.05, 0.7, 0.1, 1.0)）。
    private func setGridExpanded(_ expanded: Bool, animated: Bool = true) {
        let target = expanded && !loadedCandidates.isEmpty
        guard isGridExpanded != target else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        let outgoing = activeOverlayView ?? keyboard
        if target {
            deactivateOtherOverlayPanels(except: candidateGrid)
        }
        isGridExpanded = target
        candidateBar.isExpanded = target

        if target {
            keyboard.cancelAllInteractions()
            if loadedCandidates.count < Self.expandCandidateBatch && hasMoreCandidates {
                loadMoreCandidates(batchSize: Self.expandCandidateBatch - loadedCandidates.count)
            }
            candidateGrid.updateCandidates(displayedCandidates, hasMore: hasMoreCandidates, resetScroll: true)
            transitionPanels(from: outgoing, to: candidateGrid, animated: useAnim)
        } else {
            transitionPanels(from: candidateGrid, to: keyboard, animated: useAnim)
        }
    }

    private func setStatusPanelOpen(_ open: Bool, animated: Bool = true) {
        guard isStatusPanelOpen != open else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        let outgoing = activeOverlayView ?? keyboard
        if open {
            deactivateOtherOverlayPanels(except: statusPanel)
        }
        isStatusPanelOpen = open
        candidateBar.isStatusPanelOpen = open
        statusPanel.hideOverlays()

        if open {
            clearEnglishSuggestions()
            keyboard.cancelAllInteractions()
            refreshStatusPanelItems()
            transitionPanels(from: outgoing, to: statusPanel, animated: useAnim)
        } else {
            transitionPanels(from: statusPanel, to: keyboard, animated: useAnim)
        }
    }

    private func setClipboardPanelOpen(_ open: Bool, animated: Bool = true) {
        guard isClipboardPanelOpen != open else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        let outgoing = activeOverlayView ?? keyboard
        if open {
            deactivateOtherOverlayPanels(except: clipboardPanel)
        }
        isClipboardPanelOpen = open
        candidateBar.isClipboardPanelOpen = open
        clipboardPanel.hideOverlays()

        if open {
            clearEnglishSuggestions()
            keyboard.cancelAllInteractions()
            clipboardPanel.hasFullAccess = hasFullAccess
            ClipSyncManager.shared.refreshLocalClipboard(hasFullAccess: hasFullAccess)
            if hasFullAccess { PinSyncManager.shared.sync(minGapMs: 20_000) }
            clipboardPanel.reloadData()
            transitionPanels(from: outgoing, to: clipboardPanel, animated: useAnim)
        } else {
            transitionPanels(from: clipboardPanel, to: keyboard, animated: useAnim)
        }
    }

    private func setQuickPhrasePanelOpen(_ open: Bool, animated: Bool = true) {
        guard isQuickPhrasePanelOpen != open else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        let outgoing = activeOverlayView ?? keyboard
        if open {
            commitCurrentCompositionIfNeeded()
            deactivateOtherOverlayPanels(except: quickPhrasePanel)
        }
        isQuickPhrasePanelOpen = open
        quickPhrasePanel.hideOverlays()

        if open {
            clearEnglishSuggestions()
            keyboard.cancelAllInteractions()
            refreshQuickPhrasesFromStorage()
            quickPhrasePanel.reloadData()
            candidateBar.setExtendedBarMode(.titleBar(title: "常用语", showClipboard: true))
            transitionPanels(from: outgoing, to: quickPhrasePanel, animated: useAnim)
        } else {
            candidateBar.setExtendedBarMode(.none)
            transitionPanels(from: quickPhrasePanel, to: keyboard, animated: useAnim)
        }
    }

    private func setEmojiPanelOpen(_ open: Bool, mode: EmojiPickerMode? = nil, animated: Bool = true) {
        guard isEmojiPanelOpen != open || (open && mode != nil && mode != emojiPickerPanel.mode) else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        if open && isEmojiPanelOpen {
            if let mode { emojiPickerPanel.switchMode(mode) }
            return
        }
        let outgoing = activeOverlayView ?? keyboard
        if open {
            commitCurrentCompositionIfNeeded()
            deactivateOtherOverlayPanels(except: emojiPickerPanel)
        }
        isEmojiPanelOpen = open

        if open {
            clearEnglishSuggestions()
            keyboard.cancelAllInteractions()
            emojiPickerPanel.prepareForDisplay(mode: mode)
            transitionPanels(from: outgoing, to: emojiPickerPanel, animated: useAnim)
        } else {
            emojiPickerPanel.cancelInteractions()
            candidateBar.setExtendedBarMode(.none)
            transitionPanels(from: emojiPickerPanel, to: keyboard, animated: useAnim)
        }
    }

    private func setTextEditingPanelOpen(_ open: Bool, animated: Bool = true) {
        guard isTextEditingPanelOpen != open else { return }
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        let outgoing = activeOverlayView ?? keyboard
        if open {
            commitCurrentCompositionIfNeeded()
            deactivateOtherOverlayPanels(except: textEditingPanel)
        }
        isTextEditingPanelOpen = open

        if open {
            clearEnglishSuggestions()
            keyboard.cancelAllInteractions()
            let hasSel = !(textDocumentProxy.selectedText?.isEmpty ?? true)
            textEditingPanel.updateSelectionState(hasSelection: hasSel)
            candidateBar.setExtendedBarMode(.titleBar(title: "文本编辑", showClipboard: true))
            transitionPanels(from: outgoing, to: textEditingPanel, animated: useAnim)
        } else {
            textEditingPanel.cancelInteractions()
            candidateBar.setExtendedBarMode(.none)
            transitionPanels(from: textEditingPanel, to: keyboard, animated: useAnim)
        }
    }

    private func transitionPanels(from outgoing: UIView, to incoming: UIView, animated: Bool) {
        if incoming !== keyboard {
            keyboard.isHidden = true
            keyboard.alpha = 1
        }
        if outgoing === incoming {
            incoming.isHidden = false
            incoming.alpha = 1
            return
        }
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
            options: [.beginFromCurrentState, .curveEaseIn, .allowUserInteraction]
        ) {
            outgoing.alpha = 0
        } completion: { _ in
            let shouldHide: Bool
            if outgoing === self.keyboard {
                shouldHide = self.isGridExpanded || self.isStatusPanelOpen || self.isClipboardPanelOpen || self.isQuickPhrasePanelOpen || self.isEmojiPanelOpen || self.isTextEditingPanelOpen
            } else if outgoing === self.candidateGrid {
                shouldHide = !self.isGridExpanded
            } else if outgoing === self.statusPanelIfLoaded {
                shouldHide = !self.isStatusPanelOpen
            } else if outgoing === self.clipboardPanelIfLoaded {
                shouldHide = !self.isClipboardPanelOpen
            } else if outgoing === self.quickPhrasePanelIfLoaded {
                shouldHide = !self.isQuickPhrasePanelOpen
            } else if outgoing === self.emojiPickerPanelIfLoaded {
                shouldHide = !self.isEmojiPanelOpen
            } else if outgoing === self.textEditingPanelIfLoaded {
                shouldHide = !self.isTextEditingPanelOpen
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
        guard engineReady && isComposingCached else { return }
        if !rime.commitComposition() {
            if let fallback = rime.commitTextPreview() ?? rime.rawInput() ?? rime.preedit() {
                rime.clearComposition()
                isComposingCached = false
                insertProcessedText(fallback, allowAutoSpace: false)
                hasMarkedText = false
            }
        }
        syncRimeState()
    }

    /// 经由 Rime 处理单字符输入（单锁原子快照 + 性能埋点）
    private func sendCharacterThroughRime(_ text: String, resetSingleShift: Bool) {
        let start = CACurrentMediaTime()
        let sp = KeyboardPerfMonitor.shared.beginInterval("KeyPress")

        englishAssist.onOtherKeyInput()
        if isAsciiMode {
            insertProcessedText(text, allowAutoSpace: true, typed: true)
        } else if !engineReady {
            let single = text.unicodeScalars.count == 1 && text.unicodeScalars.first?.isASCII == true
            if shouldQueueKeys, single || !pendingKeyEvents.isEmpty {
                queueKey(.text(text))
            } else {
                insertProcessedText(text, allowAutoSpace: true, typed: true)
            }
        } else if text.unicodeScalars.count == 1, let scalar = text.unicodeScalars.first, scalar.isASCII {
            let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
            let snapshot = rime.processKey(Int32(scalar.value), mask: 0, candidateLimit: UInt(batch))
            applyRimeSnapshot(snapshot)
            if !snapshot.handled {
                if isComposingCached {
                    commitCurrentCompositionIfNeeded()
                }
                insertProcessedText(text, allowAutoSpace: true, typed: true)
            }
        } else {
            commitCurrentCompositionIfNeeded()
            insertProcessedText(text, allowAutoSpace: true, typed: true)
        }

        if resetSingleShift && keyboard.shift == .once {
            keyboard.setManualShift(.off)
        }
        if isAsciiMode {
            updateAutoCaps()
        }
        if !isComposingCached {
            refreshEnglishSuggestions()
        } else {
            clearEnglishSuggestions()
        }

        KeyboardPerfMonitor.shared.endInterval("KeyPress", sp)
        if SharedSettings.shared.perfLoggingEnabled {
            let ms = (CACurrentMediaTime() - start) * 1000.0
            KeyboardPerfMonitor.shared.record(
                event: "KeyPress",
                durationMs: ms,
                detail: isAsciiMode ? "en" : "rime",
                enabled: true
            )
        }
    }

    /// 内部撤销 / 重做执行（近似替代安卓 Ctrl+Z / Ctrl+Shift+Z）
    private func performUndo() {
        commitCurrentCompositionIfNeeded()
        if englishAssist.handleBackspace(proxy: textDocumentProxy, isAsciiMode: isAsciiMode) {
            candidateBar.showToast("已撤销刚才的自动更正")
            updateAutoCaps()
            return
        }
        let proxy = textDocumentProxy
        guard let action = inputUndoManager.popUndo(documentBeforeCursor: proxy.documentContextBeforeInput) else {
            candidateBar.showToast("无可撤销的本次输入（iOS 限制无法撤销外部操作）")
            return
        }
        applyUndoRedoAction(action)
        candidateBar.showToast("已撤销")
    }

    private func performRedo() {
        commitCurrentCompositionIfNeeded()
        let proxy = textDocumentProxy
        guard let action = inputUndoManager.popRedo(documentBeforeCursor: proxy.documentContextBeforeInput) else {
            candidateBar.showToast("无可重做的操作")
            return
        }
        applyUndoRedoAction(action)
        candidateBar.showToast("已重做")
    }

    private func applyUndoRedoAction(_ action: InputUndoManager.Action) {
        let proxy = textDocumentProxy
        autoSpaceEngine.reset()
        englishAssist.reset()
        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            updateAutoCaps()
            refreshEnglishSuggestions()
        }
        for _ in 0..<action.deleteCount {
            proxy.deleteBackward()
        }
        if !action.insertText.isEmpty {
            proxy.insertText(action.insertText)
        }
    }

    /// 切换中/英及已启用的多语言/多英文键盘布局（中文 → 布局 1 → 布局 2 → … → 中文）
    private func toggleAsciiMode() {
        if !isAsciiMode && engineReady && isComposingCached {
            let raw = rime.rawInput() ?? rime.preedit() ?? ""
            rime.clearComposition()
            isComposingCached = false
            if !raw.isEmpty {
                insertProcessedText(raw, allowAutoSpace: false)
                hasMarkedText = false
            }
        }
        let s = SharedSettings.shared
        let enabled = s.enabledKeyboardLayouts
        let next = KeyboardCatalog.cycleNextInputMode(
            isAscii: isAsciiMode,
            currentLayoutId: s.activeKeyboardLayoutId,
            enabledLayoutIds: enabled
        )
        isAsciiMode = next.isAscii
        s.activeKeyboardLayoutId = next.layoutId
        if let legacy = KeyboardCatalog.findLayout(next.layoutId)?.legacyEnglishLayout {
            s.englishLayout = legacy
        }
        englishAssist.reset()
        clearEnglishSuggestions()
        clearEnglishGlideAlternatesIfNeeded()
        GlideAlternates.shared.clear()
        TypoCorrector.shared.clear()
        primaryCorrectionWord = nil
        primaryCorrectionCode = nil
        s.isAsciiMode = isAsciiMode
        candidateBar.isAsciiMode = isAsciiMode
        keyboard.isAsciiMode = isAsciiMode
        applyActiveKeyboardLayout()
        if keyboard.shift != .off { keyboard.setManualShift(.off) }
        if engineReady {
            rime.setOption("ascii_mode", value: isAsciiMode)
            lastSyncedRimeOptions = currentDesiredRimeOptions()
            syncRimeState()
        }
        prepareGlideAndTypo()
        updateAutoCaps()
        if enabled.count > 1 {
            let toastLabel = isAsciiMode ? activeLayoutSpec.displayName : activeSchema.shortName
            candidateBar.showToast(toastLabel)
        }
    }

    /// 切换到指定中文 Rime 方案（全拼或任意双拼）
    /// 轮到下一个「长按时可选的方案」（用户关掉的方案不会被切到）；只勾了一个时就是它自己
    private func nextPickerSchema() -> RimeSchema {
        let list = SharedSettings.shared.pickerSchemas
        guard !list.isEmpty else { return activeSchema }
        guard let idx = list.firstIndex(of: activeSchema) else { return list[0] }
        return list[(idx + 1) % list.count]
    }

    private func applySchema(_ targetSchema: RimeSchema) {
        clearEnglishSuggestions()
        clearEnglishGlideAlternatesIfNeeded()
        GlideAlternates.shared.clear()
        TypoCorrector.shared.clear()
        primaryCorrectionWord = nil
        primaryCorrectionCode = nil

        activeSchema = targetSchema
        isAsciiMode = false
        LanguageDictManager.shared.releaseExcept(nil)
        englishAssist.reset()
        SharedSettings.shared.selectedSchema = targetSchema
        SharedSettings.shared.isAsciiMode = false
        candidateBar.isAsciiMode = false
        keyboard.isAsciiMode = false
        keyboard.activeSchema = targetSchema
        keyboard.glideTypingAllowed = (currentGlideMode != nil)
        if keyboard.shift != .off { keyboard.setManualShift(.off) }
        if engineReady && isComposingCached {
            rime.clearComposition()
            syncRimeState()
        }
        prepareEngine()
        prepareGlideAndTypo()
        refreshStatusPanelItems()
        candidateBar.showToast("已切换：\(targetSchema.shortName)")
    }

    /// 切换到指定输入模式/方案（空格或语言键长按气泡）
    private func applyInputModeChoice(_ choice: InputModeChoice) {
        switch choice {
        case .schema(let schema):
            applySchema(schema)
        case .english:
            clearEnglishSuggestions()
            clearEnglishGlideAlternatesIfNeeded()
            GlideAlternates.shared.clear()
            TypoCorrector.shared.clear()
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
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
        // 只对响应链上的 UIApplication 调 openURL:options:completionHandler:。
        // 旧写法把 Swift 的 `Any?`（多字长的存在容器）当成 C 指针参数传给 IMP，ABI 不符会让键盘扩展崩溃，
        // 系统随即切到别的键盘（用户看到的「点传输文件直接换了键盘」）。iOS 18 起 openURL: 单参数版本在扩展里是空操作，不再兜底调用。
        guard let appClass = NSClassFromString("UIApplication") else { return false }
        let openOptionsSelector = NSSelectorFromString("openURL:options:completionHandler:")
        var responder: UIResponder? = self
        while let current = responder {
            if current.isKind(of: appClass),
               current.responds(to: openOptionsSelector),
               let method = class_getInstanceMethod(type(of: current), openOptionsSelector) {
                typealias Completion = @convention(block) (Bool) -> Void
                typealias OpenWithOptionsIMP = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, Completion?) -> Void
                let fn = unsafeBitCast(method_getImplementation(method), to: OpenWithOptionsIMP.self)
                fn(current, openOptionsSelector, url as NSURL, NSDictionary(), nil)
                return true
            }
            responder = current.next
        }
        return false
    }

    /// 触感反馈与按键音（复用单一实例 + 每次触发后立即 prepare() 保持 Taptic Engine 预热；热路径全读内存缓存）
    private func triggerKeyPressFeedback() {
        let s = SharedSettings.shared
        if hasFullAccess && s.hapticOnKeyPress {
            haptic.impactOccurred(intensity: CGFloat(s.hapticIntensity))
            haptic.prepare()
        }
        if s.soundOnKeyPress {
            UIDevice.current.playInputClick()
        }
    }

    private func triggerKeyReleaseFeedback() {
        let s = SharedSettings.shared
        if hasFullAccess && s.hapticOnKeyPress && s.hapticOnKeyUp {
            let releaseIntensity = CGFloat(max(0.18, s.hapticIntensity * 0.65))
            haptic.impactOccurred(intensity: releaseIntensity)
            haptic.prepare()
        }
    }

    // MARK: KeyboardViewDelegate

    var returnKeyLabel: ReturnLabel {
        if engineReady && isComposingCached {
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
        if engineReady && isComposingCached { return true }
        return textDocumentProxy.enablesReturnKeyAutomatically != true || textDocumentProxy.hasText
    }

    var currentInputModeChoice: InputModeChoice {
        if isAsciiMode { return .english }
        return .schema(activeSchema)
    }

    var lastDoublePinyinSchema: RimeSchema {
        activeSchema.isDoublePinyin ? activeSchema : SharedSettings.shared.lastDoublePinyinSchema
    }

    func keyboardViewDidPressDown(_ view: KeyboardView, kind: KeyKind) {
        triggerKeyPressFeedback()
        if case .layer = kind {
            DispatchQueue.main.async { [weak self] in
                self?.refreshPasswordNumberRow()
            }
        }
    }

    func keyboardViewDidReleaseKey(_ view: KeyboardView) {
        triggerKeyReleaseFeedback()
    }

    func keyboardViewDidTriggerSelectionHaptic(_ view: KeyboardView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            selectionHaptic.selectionChanged()
            selectionHaptic.prepare()
        }
    }

    func keyboardViewDidTriggerRepeatHaptic(_ view: KeyboardView) {
        if hasFullAccess && SharedSettings.shared.hapticOnRepeat {
            selectionHaptic.selectionChanged()
            selectionHaptic.prepare()
        }
    }

    func keyboardView(_ view: KeyboardView, didTapLetter text: String, rawPoint: CGPoint, geometry: GlideTyping.Geometry?, hit: Character?) {
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        glideUndo.clear()
        GlideLearner.shared.settle()
        englishTapped = currentGlideMode == .english && text.count == 1 ? englishTapped + text : ""
        if supportsChineseTypoCorrection {
            if text.count == 1, let ch = text.first, ch >= "a" && ch <= "z" {
                TypoCorrector.shared.recordTap(
                    ch: ch,
                    rawX: Float(rawPoint.x),
                    rawY: Float(rawPoint.y),
                    geometry: geometry,
                    hit: hit,
                    timestampMs: TypoCorrector.monotonicTimeMillis()
                )
            } else {
                TypoCorrector.shared.clear()
            }
        } else {
            TypoCorrector.shared.clear()
        }
        sendCharacterThroughRime(text, resetSingleShift: true)
    }

    func keyboardView(_ view: KeyboardView, didTapCode key: String) {
        GlideAlternates.shared.clear()
        TypoCorrector.shared.clear()
        glideUndo.clear()
        // 九键的「分词」只在有编码时有用；空着的时候按下去不该打出一个引号
        if key == "'" && !isComposingCached && pendingKeyEvents.isEmpty { return }
        sendCharacterThroughRime(key, resetSingleShift: true)
    }

    func keyboardViewDidTapReset(_ view: KeyboardView) {
        guard engineReady && isComposingCached else { return }
        rime.clearComposition()
        syncRimeState()
    }

    /// 退掉还没锁定的数字，换成选中的音节，后面的数字原样接回去
    func keyboardView(_ view: KeyboardView, didPickSyllable syllable: String) {
        guard engineReady && isComposingCached else { return }
        let digits = T9Syllables.pendingDigits(in: rime.rawInput() ?? "")
        guard !digits.isEmpty, syllable.count <= digits.count else { return }
        let rest = String(digits.dropFirst(syllable.count))
        for _ in digits {
            _ = rime.processKey(0xff08, mask: 0) // XK_BackSpace
        }
        for scalar in (rest.isEmpty ? syllable : syllable + "'" + rest).unicodeScalars {
            _ = rime.processKey(Int32(scalar.value), mask: 0)
        }
        syncRimeState()
    }

    private func applyShiftToEnglishWord(_ word: String, shift: ShiftState) -> String {
        switch shift {
        case .off: return word
        case .once:
            guard let first = word.first else { return word }
            return first.uppercased() + word.dropFirst()
        case .locked:
            return word.uppercased()
        }
    }

    func keyboardView(_ view: KeyboardView, didProgressGlide xy: [Float], count: Int, geometry: GlideTyping.Geometry) {
        guard let mode = currentGlideMode, GlideTyping.shared.isReady(mode) else { return }
        let seq = nextGlideSeq()
        let shiftSnapshot = keyboard.shift
        let flypyShowRawCode = SharedSettings.shared.flypyShowRawCode
        Self.glideDecodeQueue.async { [weak self] in
            guard let self, self.isCurrentGlideSeq(seq) else { return }
            let results = GlideTyping.shared.decode(xy: xy, count: count, geometry: geometry, mode: mode, limit: 5)
            guard let best = results.first, self.isCurrentGlideSeq(seq) else { return }
            let codeText: String
            switch mode {
            case .pinyin:
                codeText = best.code
            case .flypy:
                codeText = FlypyPreeditFormatter.formatGlidePreview(code: best.code, showRawCode: flypyShowRawCode)
            case .english:
                codeText = self.applyShiftToEnglishWord(best.output, shift: shiftSnapshot)
            }
            var seen = Set<String>()
            var cands: [String] = []
            for r in results {
                let w = (mode == .english) ? self.applyShiftToEnglishWord(r.output, shift: shiftSnapshot) : r.output
                if w.isEmpty { continue } // 只有编码、字要等 Rime 给
                if seen.insert(w).inserted {
                    cands.append(w)
                }
            }
            DispatchQueue.main.async {
                guard self.isCurrentGlideSeq(seq) else { return }
                self.candidateBar.showGlideCandidates(cands)
                if !self.isComposingCached && !self.isTranslatePanelOpen && !codeText.isEmpty {
                    self.isUpdatingProxy = true
                    let utf16Len = (codeText as NSString).length
                    self.textDocumentProxy.setMarkedText(codeText, selectedRange: NSRange(location: utf16Len, length: 0))
                    self.hasMarkedText = true
                    self.isGlidePreviewMarked = true
                    self.isUpdatingProxy = false
                }
            }
        }
    }

    func keyboardViewDidCancelGlide(_ view: KeyboardView) {
        _ = nextGlideSeq()
        if glideAltWord == nil {
            candidateBar.clearGlideCandidates()
        }
        if isGlidePreviewMarked && !isComposingCached {
            isUpdatingProxy = true
            textDocumentProxy.setMarkedText("", selectedRange: NSRange(location: 0, length: 0))
            textDocumentProxy.unmarkText()
            hasMarkedText = false
            isGlidePreviewMarked = false
            isUpdatingProxy = false
        }
    }

    func keyboardView(_ view: KeyboardView, didFinishGlide xy: [Float], count: Int, geometry: GlideTyping.Geometry) {
        guard let mode = currentGlideMode else { return }
        let shiftSnapshot = keyboard.shift
        let runDecode: () -> Void = { [weak self] in
            guard let self else { return }
            let results = GlideTyping.shared.decode(xy: xy, count: count, geometry: geometry, mode: mode, limit: 6)
            DispatchQueue.main.async {
                guard self.currentGlideMode == mode else { return }
                self.englishTapped = ""
                if let best = results.first {
                    GlideLearner.shared.onGlide(mode: mode, xy: xy, count: count, geometry: geometry, best: best.code)
                }
                self.commitGlideResults(results, mode: mode, shift: shiftSnapshot)
            }
        }
        if !GlideTyping.shared.isReady(mode),
           let sharedDirURL = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil) {
            GlideTyping.shared.whenReady(mode: mode, sharedDataDir: sharedDirURL) {
                Self.glideDecodeQueue.async(execute: runDecode)
            }
            return
        }
        Self.glideDecodeQueue.async(execute: runDecode)
    }

    private func commitGlideResults(_ results: [GlideTyping.Result], mode: GlideTyping.Mode, shift: ShiftState) {
        TypoCorrector.shared.clear()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        glideUndo.clear()
        guard let best = results.first else { return }

        switch mode {
        case .pinyin, .flypy:
            guard engineReady else {
                if shouldQueueKeys {
                    for ch in best.code where ch.isASCII { queueKey(.text(String(ch))) }
                }
                return
            }
            // 先写入次优备选词（仅当当前无既有组字时生效），再批量送入 Rime
            GlideAlternates.shared.set(best: best, results: results, max: 3)
            for scalar in best.code.unicodeScalars where scalar.isASCII {
                _ = rime.processKey(Int32(scalar.value), mask: 0)
            }
            syncRimeState()
            glideUndo.glided(.code(best.code))
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                haptic.impactOccurred()
                haptic.prepare()
            }

        case .english:
            clearEnglishSuggestions()
            let word = applyShiftToEnglishWord(best.output, shift: shift)
            var alts: [String] = []
            var seenLower = Set<String>([word.lowercased()])
            for r in results.dropFirst() {
                let cand = applyShiftToEnglishWord(r.output, shift: shift)
                if seenLower.insert(cand.lowercased()).inserted {
                    alts.append(cand)
                    if alts.count >= 3 { break }
                }
            }
            if keyboard.shift == .once {
                keyboard.setManualShift(.off)
            }
            // 对齐安卓 KeyboardWindow.kt:114-118：前一字符为字母/数字/常见标点时自动前插空格
            let beforeChar = textDocumentProxy.documentContextBeforeInput?.last
            let needLeadingSpace: Bool
            if let before = beforeChar {
                needLeadingSpace = before.isLetter || before.isNumber || ".,!?;:".contains(before)
            } else {
                needLeadingSpace = false
            }
            englishAssist.onOtherKeyInput()
            insertProcessedText(needLeadingSpace ? " \(word)" : word, allowAutoSpace: false)
            glideUndo.glided(.word(word))
            if !alts.isEmpty {
                glideAltWord = word
                candidateBar.showGlideAlternates(current: word, alternates: alts) { [weak self] picked in
                    self?.replaceGlidedEnglishWord(with: picked)
                }
            }
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                haptic.impactOccurred()
                haptic.prepare()
            }
            updateAutoCaps()
        }
    }

    private func replaceGlidedEnglishWord(with alt: String) {
        guard let old = glideAltWord else { return }
        glideAltWord = nil
        glideUndo.clear()
        candidateBar.clearGlideCandidates()
        let proxy = textDocumentProxy
        guard let before = proxy.documentContextBeforeInput, before.hasSuffix(old) else { return }
        isUpdatingProxy = true
        for _ in 0..<old.count {
            proxy.deleteBackward()
        }
        proxy.insertText(alt)
        inputUndoManager.recordReplace(old: old, new: alt)
        isUpdatingProxy = false
        updateAutoCaps()
        GlideLearner.shared.onPicked(mode: .english, code: GlideTyping.englishCode(alt), word: alt)
    }

    func keyboardView(_ view: KeyboardView, didSwipeSymbol symbol: String) {
        glideWordEnded()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        TypoCorrector.shared.clear()
        sendCharacterThroughRime(symbol, resetSingleShift: false)
    }

    func keyboardView(_ view: KeyboardView, didTriggerKeySwipe binding: KeySwipeBinding) {
        if binding == .command(.none) { return }
        glideWordEnded()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        TypoCorrector.shared.clear()
        switch binding {
        case .text(let text):
            englishAssist.onOtherKeyInput()
            commitCurrentCompositionIfNeeded()
            insertProcessedText(text, allowAutoSpace: false)
            updateAutoCaps()
            refreshEnglishSuggestions()
        case .command(let command):
            executeKeySwipeCommand(command)
        }
    }

    private func executeKeySwipeCommand(_ command: KeySwipeCommand) {
        switch command {
        case .copy:
            commitCurrentCompositionIfNeeded()
            performTextEditingAction(.copy, closeEditingPanelOnToast: false)
        case .cut:
            commitCurrentCompositionIfNeeded()
            performTextEditingAction(.cut, closeEditingPanelOnToast: false)
        case .paste:
            commitCurrentCompositionIfNeeded()
            performTextEditingAction(.paste, closeEditingPanelOnToast: false)
        case .undo:
            performUndo()
        case .redo:
            performRedo()
        case .lineStart:
            commitCurrentCompositionIfNeeded()
            performTextEditingAction(.moveHome, closeEditingPanelOnToast: false)
        case .lineEnd:
            commitCurrentCompositionIfNeeded()
            performTextEditingAction(.moveEnd, closeEditingPanelOnToast: false)
        case .deleteAll:
            keyboardViewDidSwipeUpBackspaceToClearAll(keyboard)
        case .toggleAscii:
            toggleAsciiMode()
        case .clipboard:
            setClipboardPanelOpen(!isClipboardPanelOpen)
        case .emoji:
            let savedMode = EmojiPickerMode(rawValue: SharedSettings.shared.lastPickerModeRaw) ?? .emoji
            setEmojiPanelOpen(!isEmojiPanelOpen, mode: savedMode)
        case .textEditing:
            setTextEditingPanelOpen(!isTextEditingPanelOpen)
        case .translate:
            setTranslatePanelOpen(!isTranslatePanelOpen)
        case .oneHanded:
            let s = SharedSettings.shared
            let nextMode: OneHandedMode = s.oneHandedMode.isEnabled ? .off : s.oneHandedPreferredSide
            s.oneHandedMode = nextMode
            applyOneHandedLayout(nextMode, animated: true)
            refreshStatusPanelItems()
            candidateBar.showToast(nextMode.isEnabled ? "已开启单手模式（\(nextMode.displayName)）" : "已恢复全宽键盘")
        case .switchInputMethod:
            advanceToNextInputMode()
        case .hideKeyboard:
            dismissKeyboard()
        case .settings:
            if !openHostApp(route: "settings") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开设置")
            }
        case .none:
            break
        }
    }

    func keyboardView(_ view: KeyboardView, didTapPunctuation raw: String) {
        glideWordEnded()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        TypoCorrector.shared.clear()
        englishAssist.learnTrailingWordBeforePunctuation(proxy: textDocumentProxy, isAsciiMode: isAsciiMode)
        sendCharacterThroughRime(raw, resetSingleShift: false)
    }

    func keyboardView(_ view: KeyboardView, didSelectPopupText text: String, directCommit: Bool) {
        glideWordEnded()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        TypoCorrector.shared.clear()
        if directCommit {
            englishAssist.onOtherKeyInput()
            commitCurrentCompositionIfNeeded()
            insertProcessedText(text, allowAutoSpace: true, typed: true)
            if keyboard.shift == .once { keyboard.setManualShift(.off) }
            updateAutoCaps()
            refreshEnglishSuggestions()
        } else {
            sendCharacterThroughRime(text, resetSingleShift: true)
        }
    }

    func keyboardView(_ view: KeyboardView, didSelectCommaMenu action: CommaMenuAction) {
        switch action {
        case .emoji:
            let savedMode = EmojiPickerMode(rawValue: SharedSettings.shared.lastPickerModeRaw) ?? .emoji
            setEmojiPanelOpen(true, mode: savedMode)
        case .clipboard:
            setClipboardPanelOpen(!isClipboardPanelOpen)
        case .settings:
            if !openHostApp(route: "settings") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开设置")
            }
        }
    }

    func keyboardView(_ view: KeyboardView, didCommitDirect text: String) {
        glideWordEnded()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        TypoCorrector.shared.clear()
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(text, allowAutoSpace: true, typed: true)
        updateAutoCaps()
        refreshEnglishSuggestions()
    }

    func keyboardViewSmartTargetContext(_ view: KeyboardView) -> (mode: GlideTyping.Mode, typed: String)? {
        guard let mode = currentGlideMode, view.shift != .locked, textDocumentProxy.isSecureTextEntry != true else { return nil }
        switch textDocumentProxy.keyboardType ?? .default {
        case .URL, .emailAddress: return nil // 网址、邮箱里按什么就是什么
        default: break
        }
        return (mode, mode == .english ? englishTapped.lowercased() : TypoCorrector.shared.typedString())
    }

    func keyboardViewCanSlideCandidates(_ view: KeyboardView) -> Bool {
        isComposingCached && !isGridExpanded && candidateBar.canSlide
    }

    func keyboardView(_ view: KeyboardView, didSlideToCandidate index: Int) -> Int {
        candidateBar.slide(to: index)
    }

    func keyboardView(_ view: KeyboardView, didEndCandidateSlide commit: Bool) {
        candidateBar.endSlide(commit: commit)
    }

    func keyboardViewDidTapShift(_ view: KeyboardView) {
        let now = Date()
        let isDoubleTap = now.timeIntervalSince(lastShiftTap) <= 0.30
        if isDoubleTap {
            view.setManualShift((shiftStateBeforeLastTap == .locked) ? .off : .locked)
            lastShiftTap = .distantPast
        } else {
            shiftStateBeforeLastTap = view.shift
            view.setManualShift((view.shift == .off) ? .once : .off)
            lastShiftTap = now
        }
    }

    func keyboardViewDidLongPressShift(_ view: KeyboardView) {
        lastShiftTap = .distantPast
        view.setManualShift((view.shift == .locked) ? .off : .locked)
    }

    func keyboardViewDidTapBackspace(_ view: KeyboardView) {
        performBackspace()
    }

    private func performBackspace() {
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        GlideLearner.shared.onDeleted()
        if !englishTapped.isEmpty { englishTapped.removeLast() }
        if let glided = glideUndo.take(), deleteGlided(glided) { return }
        if shouldQueueKeys && !pendingKeyEvents.isEmpty {
            pendingKeyEvents.removeLast()
            TypoCorrector.shared.popLast()
            showPendingKeys()
            return
        }
        if engineReady && isComposingCached {
            if supportsChineseTypoCorrection {
                TypoCorrector.shared.popLast()
            }
            let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
            let snapshot = rime.processKey(0xff08, mask: 0, candidateLimit: UInt(batch))
            applyRimeSnapshot(snapshot)
            return
        }

        if isTranslatePanelOpen && translatePanel.onBackspace() {
            return
        }

        autoSpaceEngine.onBackspaceOrCursorMove()
        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            updateAutoCaps()
            refreshEnglishSuggestions()
        }
        if englishAssist.handleBackspace(proxy: textDocumentProxy, isAsciiMode: isAsciiMode) {
            return
        }
        removeEmptyPairTail()
        if let selected = textDocumentProxy.selectedText, !selected.isEmpty {
            inputUndoManager.recordDelete(selected)
        } else if let before = textDocumentProxy.documentContextBeforeInput, let last = before.last {
            inputUndoManager.recordDelete(String(last))
        }
        textDocumentProxy.deleteBackward()
    }

    func keyboardViewDidTapSpace(_ view: KeyboardView) {
        performSpace()
    }

    private func performSpace() {
        glideWordEnded()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        clearEnglishSuggestions()
        if shouldQueueKeys && !pendingKeyEvents.isEmpty {
            queueKey(.space)
            return
        }
        if engineReady && isComposingCached {
            // 快打按空格防竞态：若后台纠错防抖尚未完成且当前存在非法音节/不完整候选/猜键，即时补算一次避免漏纠
            if supportsChineseTypoCorrection,
               primaryCorrectionWord == nil,
               SharedSettings.shared.fastTypingCorrection,
               typoCompletedSeq != typoSuggestSeq,
               GlideAlternates.shared.current.isEmpty,
               TypoCorrector.shared.hasPendingTaps {
                let rimeTexts = loadedCandidates.map { $0.text }
                if TypoCorrector.shared.shouldRunImmediateCommitCorrection(rimeCandidateTexts: rimeTexts) {
                    let immediate = TypoCorrector.shared.suggest(
                        rimeCandidateTexts: rimeTexts,
                        geometry: keyboard.currentGlideGeometry()
                    )
                    typoCompletedSeq = typoSuggestSeq
                    if let first = immediate.first, first.promotePrimary {
                        primaryCorrectionWord = first.word
                        primaryCorrectionCode = first.code
                    }
                }
            }
            if let word = primaryCorrectionWord {
                let code = primaryCorrectionCode ?? ""
                primaryCorrectionWord = nil
                primaryCorrectionCode = nil
                TypoCorrector.shared.onCorrectionSelected(code: code)
                commitCustomWordAndResetRime(word)
                return
            }
            if supportsChineseTypoCorrection {
                if let top = loadedCandidates.first?.text, !top.isEmpty {
                    TypoCorrector.shared.onEngineCandidateSelectedAsync(word: top)
                } else {
                    TypoCorrector.shared.onLiteralCommitted()
                }
            }
            // 首选被「已忘记」藏起来时，空格上屏的是显示出来的第一个词，而不是 Rime 里排第一的那个
            if let firstShown = displayedCandidates.first, case .rime(let idx) = firstShown.source, idx != 0 {
                selectDisplayCandidate(firstShown)
                return
            }
            let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
            var snapshot = rime.processKey(0x0020, mask: 0, candidateLimit: UInt(batch))
            // 注音的空格先补一声；音节已经完整时引擎只是收起候选，这里直接上屏
            if keyboard.board == .zhuyin, snapshot.isComposing, snapshot.candidates.isEmpty {
                snapshot = rime.processKey(0xff0d, mask: 0, candidateLimit: UInt(batch))
            }
            if snapshot.handled {
                applyRimeSnapshot(snapshot)
            } else {
                let selSnap = rime.selectCandidate(at: 0, candidateLimit: UInt(batch))
                applyRimeSnapshot(selSnap)
            }
            return
        }

        if isTranslatePanelOpen {
            translatePanel.onCommitText(" ")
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
            let result = englishAssist.handleSpace(
                proxy: textDocumentProxy,
                isAsciiMode: true,
                languageCode: activeLayoutSpec.languageCode
            )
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
        glideWordEnded()
        GlideAlternates.shared.clear()
        clearEnglishGlideAlternatesIfNeeded()
        clearEnglishSuggestions()
        TypoCorrector.shared.clear()
        autoSpaceEngine.reset()
        englishAssist.onOtherKeyInput()
        if shouldQueueKeys && !pendingKeyEvents.isEmpty {
            queueKey(.enter)
            return
        }
        if engineReady && isComposingCached {
            let raw = rime.rawInput() ?? rime.preedit() ?? ""
            let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
            let snapshot = rime.processKey(0xff0d, mask: 0, candidateLimit: UInt(batch))
            if let commit = snapshot.commitText, !commit.isEmpty {
                applyRimeSnapshot(snapshot)
            } else {
                rime.clearComposition()
                isComposingCached = false
                if !raw.isEmpty {
                    insertProcessedText(raw, allowAutoSpace: false)
                    hasMarkedText = false
                }
                syncRimeState()
            }
        } else if isTranslatePanelOpen && translatePanel.onReturn() {
            return
        } else {
            isUpdatingProxy = true
            textDocumentProxy.insertText("\n")
            inputUndoManager.recordInsert("\n")
            isUpdatingProxy = false
            updateAutoCaps()
        }
    }

    func keyboardViewDidTapLangSwitch(_ view: KeyboardView) {
        switch SharedSettings.shared.langSwitchKeyBehavior {
        case .toggleAscii:
            toggleAsciiMode()
        case .toggleSchema:
            let next = nextPickerSchema()
            applySchema(next)
        case .nextInputMethod:
            advanceToNextInputMode()
        }
    }

    func keyboardViewDidTapGlobe(_ view: KeyboardView) {
        advanceToNextInputMode()
    }

    func keyboardViewDidRequestSymbolPanel(_ view: KeyboardView) {
        setEmojiPanelOpen(true, mode: .symbol)
    }

    func keyboardViewDidTapDismiss(_ view: KeyboardView) {
        dismissKeyboard()
    }

    func keyboardView(_ view: KeyboardView, didSelectInputMode choice: InputModeChoice) {
        applyInputModeChoice(choice)
    }

    func keyboardViewDidBeginCursorPad(_ view: KeyboardView) {
        cursorPad = newCursorPad()
        cursorPadEnded = false
    }

    func keyboardViewDidEndCursorPad(_ view: KeyboardView) {
        cursorPadEnded = true
        // 刚跨到另一段就松手的，等对齐到那一列再收
        if cursorPad?.landing == 0 { cursorPad = nil }
    }

    private func newCursorPad() -> CursorPadSession {
        CursorPadSession(lineUnits: CursorPadSession.lineUnits(forWidth: Double(view.bounds.width)))
    }

    func keyboardView(_ view: KeyboardView, didMoveCursorX dx: Int, y dy: Int) {
        guard dx != 0 || dy != 0 else { return }
        autoSpaceEngine.onBackspaceOrCursorMove()
        englishAssist.reset()

        if engineReady && isComposingCached {
            // 组字态仅响应横向移动，避免纵向误操作打断组字
            guard dx != 0 else { return }
            rime.moveCaret(by: dx)
            syncRimeState()
            return
        }

        // 没按住、直接在空格上划的，每次都按当时的内容算
        var pad = cursorPad ?? newCursorPad()
        let offset = pad.move(dx: dx, dy: dy, context: hostContext)
        if cursorPad != nil { cursorPad = pad }
        // 跨到另一段：先到这一段的头（尾），再多挪一个。有的输入框一次挪过了头就干脆不动
        if pad.landing != 0 {
            moveHostCursor(offset - pad.landing)
            moveHostCursor(pad.landing)
            settleCursorPad(after: 0.05)
        } else {
            moveHostCursor(offset)
        }
        updateAutoCaps()
        refreshEnglishSuggestions()
    }

    private func hostContext() -> (before: String?, after: String?) {
        (textDocumentProxy.documentContextBeforeInput, textDocumentProxy.documentContextAfterInput)
    }

    private func moveHostCursor(_ offset: Int) {
        guard offset != 0 else { return }
        isUpdatingProxy = true
        textDocumentProxy.adjustTextPosition(byCharacterOffset: offset)
        isUpdatingProxy = false
    }

    /// 跨段后等系统把那一段的内容告诉键盘，再对齐到原来那一列
    private func settleCursorPad(after delay: TimeInterval) {
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self, var pad = self.cursorPad, pad.landing != 0 else { return }
            // 已经接着打字了，别再动光标
            if self.isComposingCached { self.cursorPad = nil; return }
            let offset = pad.settle(context: self.hostContext)
            self.cursorPad = pad
            guard let offset else { return self.settleCursorPad(after: 0.05) }
            self.moveHostCursor(offset)
            if self.cursorPadEnded { self.cursorPad = nil }
        }
    }

    func keyboardView(_ view: KeyboardView, didRequestSplitKeyboard split: Bool) {
        guard traitCollection.userInterfaceIdiom == .pad else { return }
        SharedSettings.shared.ipadSplitKeyboardEnabled = split
        if split && SharedSettings.shared.oneHandedMode.isEnabled {
            SharedSettings.shared.oneHandedMode = .off
            applyOneHandedLayout(.off, animated: false)
        }
        keyboard.ipadSplitKeyboardEnabled = split
        candidateBar.showToast(split ? "已切换为分体键盘" : "已合并键盘")
    }

    func keyboardViewDidBeginBackspaceSwipe(_ view: KeyboardView) {
        glideUndo.clear()
        englishTapped = ""
        backspaceDeletedStack.removeAll()
        translateBackspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = engineReady && isComposingCached
        backspaceSwipeInTranslate = !backspaceSwipeComposingOnly && isTranslatePanelOpen && translatePanel.hasSourceText
        autoSpaceEngine.reset()
        englishAssist.reset()
        clearEnglishSuggestions()
    }

    func keyboardView(_ view: KeyboardView, didStepBackspaceSwipe delta: Int) {
        if backspaceSwipeComposingOnly { return }

        if backspaceSwipeInTranslate {
            if delta < 0 {
                for _ in 0..<abs(delta) {
                    guard let ch = translatePanel.popLastSourceCharacter() else { break }
                    translateBackspaceDeletedStack.append(ch)
                }
            } else if delta > 0 {
                for _ in 0..<delta {
                    guard let restored = translateBackspaceDeletedStack.popLast() else { break }
                    translatePanel.appendRestoredSourceCharacter(restored)
                }
            }
            return
        }

        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer { isUpdatingProxy = false }
        if delta < 0 {
            GlideLearner.shared.onDeleted()
            for _ in 0..<abs(delta) {
                guard let before = proxy.documentContextBeforeInput, let last = before.last else { break }
                backspaceDeletedStack.append(String(last))
                proxy.deleteBackward()
            }
        } else if delta > 0 {
            for _ in 0..<delta {
                guard let restored = backspaceDeletedStack.popLast() else { break }
                proxy.insertText(restored)
            }
        }
    }

    func keyboardView(_ view: KeyboardView, didEndBackspaceSwipe cancelled: Bool, totalSteps: Int) {
        if backspaceSwipeComposingOnly {
            if !cancelled && totalSteps < 0 && engineReady && isComposingCached {
                GlideLearner.shared.onDeleted()
                GlideAlternates.shared.clear()
                TypoCorrector.shared.clear()
                rime.clearComposition()
                syncRimeState()
            }
        } else if backspaceSwipeInTranslate {
            if cancelled {
                while let restored = translateBackspaceDeletedStack.popLast() {
                    translatePanel.appendRestoredSourceCharacter(restored)
                }
            } else {
                translatePanel.finishBackspaceSwipe()
            }
        } else if cancelled {
            isUpdatingProxy = true
            while let restored = backspaceDeletedStack.popLast() {
                textDocumentProxy.insertText(restored)
            }
            isUpdatingProxy = false
        } else if !backspaceDeletedStack.isEmpty {
            let deletedInOrder = backspaceDeletedStack.reversed().joined()
            inputUndoManager.recordDelete(deletedInOrder)
        }
        backspaceDeletedStack.removeAll()
        translateBackspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = false
        backspaceSwipeInTranslate = false
        updateAutoCaps()
        refreshEnglishSuggestions()
    }

    func keyboardViewDidSwipeUpBackspaceToClearAll(_ view: KeyboardView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.impactOccurred()
            haptic.prepare()
        }
        GlideLearner.shared.onDeleted()
        glideUndo.clear()
        englishTapped = ""
        backspaceDeletedStack.removeAll()
        translateBackspaceDeletedStack.removeAll()
        backspaceSwipeComposingOnly = false
        backspaceSwipeInTranslate = false
        autoSpaceEngine.reset()
        englishAssist.reset()
        clearEnglishSuggestions()

        // 1.7.6：正在打拼音时上滑退格只清未上屏拼音，不误删输入框里已上屏的文字
        let action = BackspaceSwipeUpAction.decide(
            hasPendingKeys: !pendingKeyEvents.isEmpty,
            isComposing: engineReady && isComposingCached,
            hasTranslateContent: isTranslatePanelOpen && translatePanel.hasAnyContent
        )
        switch action {
        case .clearPendingKeys:
            pendingKeyEvents.removeAll()
            showPendingKeys()
            return
        case .clearComposing:
            GlideAlternates.shared.clear()
            TypoCorrector.shared.clear()
            rime.clearComposition()
            syncRimeState()
            return
        case .clearTranslate:
            translatePanel.clearAllContent()
            return
        case .clearField:
            break
        }

        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            updateAutoCaps()
        }
        if let after = proxy.documentContextAfterInput, !after.isEmpty {
            proxy.adjustTextPosition(byCharacterOffset: after.count)
        }
        var deletedChars: [Character] = []
        var deleted = 0
        while deleted < 500, let before = proxy.documentContextBeforeInput, let last = before.last {
            deletedChars.append(last)
            proxy.deleteBackward()
            deleted += 1
        }
        if !deletedChars.isEmpty {
            inputUndoManager.recordDelete(String(deletedChars.reversed()))
        }
    }

    // MARK: CandidateBarViewDelegate

    func candidateBar(_ bar: CandidateBarView, didSelectCandidate item: CandidateDisplayItem) {
        selectDisplayCandidate(item)
    }

    func candidateBar(_ bar: CandidateBarView, didLongPressCandidate item: CandidateDisplayItem) {
        presentCandidateForgetConfirmation(for: item)
    }

    func candidateBar(_ bar: CandidateBarView, didSelectEnglishSuggestion item: EnglishSuggestionItem) {
        triggerKeyPressFeedback()
        let expectedPrefix = activeEnglishSuggestionPrefix
        clearEnglishSuggestions()
        guard !isTranslatePanelOpen else { return }

        let proxy = textDocumentProxy
        let before = proxy.documentContextBeforeInput ?? ""
        let manualBefore = WordLearner.manualTriggerBeforeCursor(before)
        let tokenBefore = WordLearner.tokenBeforeCursor(before)
        let currentPrefix = EnglishAssist.extractActiveEnglishPrefix(
            before: before,
            after: proxy.documentContextAfterInput,
            selected: proxy.selectedText
        )
        let prefixToReplace: String
        let matchedToken: Bool
        if let tok = tokenBefore, expectedPrefix == nil || tok == expectedPrefix {
            prefixToReplace = tok
            matchedToken = true
        } else if let cur = currentPrefix, expectedPrefix == nil || cur == expectedPrefix {
            prefixToReplace = cur
            matchedToken = false
        } else if let man = manualBefore, expectedPrefix == nil || man == expectedPrefix {
            prefixToReplace = man
            matchedToken = man.contains(where: { !$0.isLetter })
        } else if let exp = expectedPrefix, before.hasSuffix(exp) {
            prefixToReplace = exp
            matchedToken = exp.contains(where: { !$0.isLetter })
        } else {
            return
        }

        // 重置 EnglishAssist 与 AutoSpaceEngine，避免与后续空格双击转句号或域名追踪打架
        englishAssist.onOtherKeyInput()
        autoSpaceEngine.reset()

        isUpdatingProxy = true
        defer {
            isUpdatingProxy = false
            keyboard.refreshReturnKey()
            updateAutoCaps()
        }

        let appendSpace = isEffectiveEnglishMode && !matchedToken && item.appendSpaceOnCommit
        if item.word == prefixToReplace {
            if appendSpace {
                proxy.insertText(" ")
                inputUndoManager.recordInsert(" ")
            }
        } else {
            for _ in 0..<prefixToReplace.count {
                proxy.deleteBackward()
            }
            let inserted = appendSpace ? (item.word + " ") : item.word
            proxy.insertText(inserted)
            inputUndoManager.recordReplace(old: prefixToReplace, new: inserted)
        }
    }

    func candidateBarDidToggleExpand(_ bar: CandidateBarView) {
        setGridExpanded(!isGridExpanded)
    }

    func candidateBar(_ bar: CandidateBarView, didPull down: Bool) {
        switch SharedSettings.shared.candidatePullAction.result(down: down, expanded: isGridExpanded) {
        case .toggleExpand: setGridExpanded(!isGridExpanded)
        case .hideKeyboard: dismissKeyboard()
        case nil: break
        }
    }

    func candidateBarDidSwipeDownOnIdleArea(_ bar: CandidateBarView) {
        // 这几块区域没有候选可展开，只有设成「收起键盘」时才响应；正在组字时交给候选行自己处理
        guard SharedSettings.shared.candidatePullAction.hidesKeyboardOnIdleSwipeDown, !isComposingCached else { return }
        dismissKeyboard()
    }

    func candidateBarDidTapModeSwitch(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        toggleAsciiMode()
    }

    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        let next = nextPickerSchema()
        applySchema(next)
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
        if isQuickPhrasePanelOpen {
            setQuickPhrasePanelOpen(false)
            return
        }
        if isEmojiPanelOpen {
            setEmojiPanelOpen(false)
            return
        }
        if isTextEditingPanelOpen {
            setTextEditingPanelOpen(false)
            return
        }
        setStatusPanelOpen(!isStatusPanelOpen)
    }

    func candidateBar(_ bar: CandidateBarView, didTapToolbarAction action: ToolbarAction) {
        triggerKeyPressFeedback()
        switch action {
        case .translate:
            setTranslatePanelOpen(!isTranslatePanelOpen)
        case .undo:
            performUndo()
        case .redo:
            performRedo()
        case .clipboard:
            setClipboardPanelOpen(!isClipboardPanelOpen)
        case .emoji:
            let savedMode = EmojiPickerMode(rawValue: SharedSettings.shared.lastPickerModeRaw) ?? .emoji
            setEmojiPanelOpen(!isEmojiPanelOpen, mode: savedMode)
        case .settings:
            if !openHostApp(route: "settings") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开设置")
            }
        }
    }

    func candidateBar(_ bar: CandidateBarView, undoLongPressGesture gesture: UILongPressGestureRecognizer, anchorFrameInBar: CGRect) {
        let anchorInOverlay = bar.convert(anchorFrameInBar, to: keyboard.overlayView)
        let pointInOverlay = gesture.location(in: keyboard.overlayView)

        switch gesture.state {
        case .began:
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                selectionHaptic.selectionChanged()
                selectionHaptic.prepare()
            }
            keyboard.showPopupScrim()
            undoMenuPopup.show(
                items: [.icon(.undo), .icon(.redo)],
                style: .iconMenu(initialFocus: 0),
                triggerFrame: anchorInOverlay,
                dark: keyboard.isDark,
                in: keyboard.overlayView.bounds
            )
        case .changed:
            let (_, changed) = undoMenuPopup.updateSelection(at: pointInOverlay)
            if changed && hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                selectionHaptic.selectionChanged()
                selectionHaptic.prepare()
            }
        case .ended:
            let picked = undoMenuPopup.selectedIndex
            keyboard.hidePopupScrim()
            undoMenuPopup.dismiss(animated: true)
            if picked == 0 {
                triggerKeyPressFeedback()
                performUndo()
            } else if picked == 1 {
                triggerKeyPressFeedback()
                performRedo()
            }
        default:
            keyboard.hidePopupScrim()
            undoMenuPopup.dismiss(animated: true)
        }
    }

    func candidateBar(_ bar: CandidateBarView, didTapClipboardSuggestion text: String) {
        triggerKeyPressFeedback()
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(text, allowAutoSpace: false)
        updateAutoCaps()
    }

    func candidateBarDidLongPressClipboardSuggestion(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        setClipboardPanelOpen(true)
    }

    func candidateBarDidTapDismissKeyboard(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        dismissKeyboard()
    }

    func candidateBar(_ bar: CandidateBarView, didTapPasswordDigit digit: String) {
        triggerKeyPressFeedback()
        isUpdatingProxy = true
        textDocumentProxy.insertText(digit)
        inputUndoManager.recordInsert(digit)
        isUpdatingProxy = false
    }

    func candidateBarDidCollapsePasswordNumberRow(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        passwordNumberRowCollapsed = true
        refreshPasswordNumberRow()
    }

    func candidateBarDidRequestShowPasswordNumberRow(_ bar: CandidateBarView) {
        guard textDocumentProxy.isSecureTextEntry == true,
              SharedSettings.shared.toolbarNumRowOnPassword else { return }
        triggerKeyPressFeedback()
        passwordNumberRowCollapsed = false
        refreshPasswordNumberRow()
    }

    func candidateBarDidTapExtendedBack(_ bar: CandidateBarView) {
        triggerKeyPressFeedback()
        if isQuickPhrasePanelOpen { setQuickPhrasePanelOpen(false) }
        if isEmojiPanelOpen { setEmojiPanelOpen(false) }
        if isTextEditingPanelOpen { setTextEditingPanelOpen(false) }
    }

    func candidateBar(_ bar: CandidateBarView, didSelectPickerTab index: Int) {
        triggerKeyPressFeedback()
        emojiPickerPanel.scrollToTab(index)
    }

    // MARK: EmojiPickerPanelViewDelegate

    func emojiPicker(_ panel: EmojiPickerPanelView, didCommit text: String) {
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(text, allowAutoSpace: false)
        updateAutoCaps()
    }

    func emojiPickerDidTapBack(_ panel: EmojiPickerPanelView) {
        setEmojiPanelOpen(false)
    }

    func emojiPickerDidTapNumbers(_ panel: EmojiPickerPanelView) {
        setEmojiPanelOpen(false, animated: false)
        keyboard.layer_ = .numbers
        refreshPasswordNumberRow()
    }

    func emojiPickerDidTapSpace(_ panel: EmojiPickerPanelView) {
        performSpace()
    }

    func emojiPickerDidTapBackspace(_ panel: EmojiPickerPanelView, isRepeat: Bool) {
        if isRepeat {
            keyboardViewDidTriggerRepeatHaptic(keyboard)
        }
        performBackspace()
    }

    func emojiPicker(_ panel: EmojiPickerPanelView, didUpdateTabs tabs: [PickerTabDescriptor], activeIndex: Int) {
        guard isEmojiPanelOpen else { return }
        candidateBar.setExtendedBarMode(.pickerTabs(tabs))
        candidateBar.setActivePickerTab(activeIndex)
    }

    func emojiPicker(_ panel: EmojiPickerPanelView, didChangeActiveTab index: Int) {
        guard isEmojiPanelOpen else { return }
        candidateBar.setActivePickerTab(index)
    }

    func emojiPickerDidTriggerHaptic(_ panel: EmojiPickerPanelView) {
        triggerKeyPressFeedback()
    }

    func emojiPickerDidTriggerSelectionHaptic(_ panel: EmojiPickerPanelView) {
        keyboardViewDidTriggerSelectionHaptic(keyboard)
    }

    // MARK: TextEditingPanelViewDelegate

    func textEditingPanel(_ panel: TextEditingPanelView, didTrigger action: TextEditingAction, isRepeat: Bool) {
        performTextEditingAction(action, closeEditingPanelOnToast: true)
    }

    private func performTextEditingAction(_ action: TextEditingAction, closeEditingPanelOnToast: Bool) {
        let proxy = textDocumentProxy
        let dismissIfNeeded = { [weak self] in
            if closeEditingPanelOnToast {
                self?.setTextEditingPanelOpen(false)
            }
        }
        switch action {
        case .moveLeft:
            moveCursorInEditor(by: -1)
        case .moveRight:
            moveCursorInEditor(by: 1)
        case .moveUp:
            moveCursorVertically(up: true)
        case .moveDown:
            moveCursorVertically(up: false)
        case .moveHome:
            if let before = proxy.documentContextBeforeInput, !before.isEmpty {
                let offset: Int
                if let nl = before.lastIndex(of: "\n") {
                    offset = before.distance(from: before.index(after: nl), to: before.endIndex)
                } else {
                    offset = before.count
                }
                if offset > 0 { moveCursorInEditor(by: -offset) }
            }
        case .moveEnd:
            if let after = proxy.documentContextAfterInput, !after.isEmpty {
                let offset: Int
                if let nl = after.firstIndex(of: "\n") {
                    offset = after.distance(from: after.startIndex, to: nl)
                } else {
                    offset = after.count
                }
                if offset > 0 { moveCursorInEditor(by: offset) }
            }
        case .copy:
            guard hasFullAccess else {
                dismissIfNeeded()
                candidateBar.showToast("需开启「允许完全访问」以写入系统剪贴板")
                return
            }
            if let sel = proxy.selectedText, !sel.isEmpty {
                UIPasteboard.general.string = sel
                ClipboardStore.shared.addText(sel)
                dismissIfNeeded()
                candidateBar.showToast("已复制选中文本")
            } else {
                let line = currentLineText(from: proxy)
                if !line.isEmpty {
                    UIPasteboard.general.string = line
                    ClipboardStore.shared.addText(line)
                    dismissIfNeeded()
                    candidateBar.showToast("已复制当前行（未选中文本）")
                } else {
                    dismissIfNeeded()
                    candidateBar.showToast("当前行无可复制内容")
                }
            }
        case .cut:
            guard let sel = proxy.selectedText, !sel.isEmpty else {
                dismissIfNeeded()
                candidateBar.showToast("请先在输入框中选中文本再剪切")
                return
            }
            if hasFullAccess {
                UIPasteboard.general.string = sel
            }
            ClipboardStore.shared.addText(sel)
            inputUndoManager.recordDelete(sel)
            isUpdatingProxy = true
            proxy.deleteBackward()
            isUpdatingProxy = false
            textEditingPanelIfLoaded?.updateSelectionState(hasSelection: false)
        case .paste:
            var textToPaste: String?
            if hasFullAccess {
                textToPaste = UIPasteboard.general.string
            }
            if textToPaste == nil || textToPaste?.isEmpty == true {
                textToPaste = ClipboardStore.shared.recentItems().first?.text
            }
            if let text = textToPaste, !text.isEmpty {
                insertProcessedText(text, allowAutoSpace: false)
            } else {
                dismissIfNeeded()
                candidateBar.showToast("剪贴板为空")
            }
        case .undo:
            performUndo()
        case .redo:
            performRedo()
        case .selectNote:
            dismissIfNeeded()
            candidateBar.showToast("iOS 键盘接口不支持程序跨行选区，请在输入框长按选词")
        case .backspace:
            performBackspace()
        }
    }

    func textEditingPanelDidTriggerHaptic(_ panel: TextEditingPanelView, isRepeat: Bool) {
        if isRepeat {
            keyboardViewDidTriggerRepeatHaptic(keyboard)
        } else {
            triggerKeyPressFeedback()
        }
    }

    private func moveCursorInEditor(by delta: Int) {
        guard delta != 0 else { return }
        autoSpaceEngine.onBackspaceOrCursorMove()
        englishAssist.reset()
        isUpdatingProxy = true
        textDocumentProxy.adjustTextPosition(byCharacterOffset: delta)
        isUpdatingProxy = false
        updateAutoCaps()
        refreshEnglishSuggestions()
    }

    private func moveCursorVertically(up: Bool) {
        let proxy = textDocumentProxy
        let before = proxy.documentContextBeforeInput ?? ""
        let after = proxy.documentContextAfterInput ?? ""
        if up {
            guard !before.isEmpty else { return }
            if let curLineBreak = before.lastIndex(of: "\n") {
                let col = before.distance(from: before.index(after: curLineBreak), to: before.endIndex)
                let upToPrevEnd = before[..<curLineBreak]
                let prevLineStart = upToPrevEnd.lastIndex(of: "\n").map { upToPrevEnd.index(after: $0) } ?? upToPrevEnd.startIndex
                let prevLineLen = upToPrevEnd.distance(from: prevLineStart, to: upToPrevEnd.endIndex)
                let targetCol = min(col, prevLineLen)
                let delta = -(col + 1 + (prevLineLen - targetCol))
                moveCursorInEditor(by: delta)
            } else {
                moveCursorInEditor(by: -before.count)
            }
        } else {
            guard !after.isEmpty else { return }
            if let nextLineBreak = after.firstIndex(of: "\n") {
                let col: Int
                if let prevBreak = before.lastIndex(of: "\n") {
                    col = before.distance(from: before.index(after: prevBreak), to: before.endIndex)
                } else {
                    col = before.count
                }
                let toEndOfCurLine = after.distance(from: after.startIndex, to: nextLineBreak)
                let rest = after[after.index(after: nextLineBreak)...]
                let nextLineEnd = rest.firstIndex(of: "\n") ?? rest.endIndex
                let nextLineLen = rest.distance(from: rest.startIndex, to: nextLineEnd)
                let targetCol = min(col, nextLineLen)
                let delta = toEndOfCurLine + 1 + targetCol
                moveCursorInEditor(by: delta)
            } else {
                moveCursorInEditor(by: after.count)
            }
        }
    }

    private func currentLineText(from proxy: UITextDocumentProxy) -> String {
        let before = proxy.documentContextBeforeInput ?? ""
        let after = proxy.documentContextAfterInput ?? ""
        let left: Substring
        if let nl = before.lastIndex(of: "\n") {
            left = before[before.index(after: nl)...]
        } else {
            left = before[...]
        }
        let right: Substring
        if let nl = after.firstIndex(of: "\n") {
            right = after[..<nl]
        } else {
            right = after[...]
        }
        return String(left) + String(right)
    }

    // MARK: TranslatePanelViewDelegate

    func translatePanelDidRequestClose(_ panel: TranslatePanelView) {
        setTranslatePanelOpen(false, commitExisting: true)
    }

    func translatePanel(_ panel: TranslatePanelView, didUpdateTranslationMarkedText text: String) {
        let proxy = textDocumentProxy
        isUpdatingProxy = true
        defer { isUpdatingProxy = false }
        if text.isEmpty {
            if hasMarkedText {
                proxy.setMarkedText("", selectedRange: NSRange(location: 0, length: 0))
                proxy.unmarkText()
                hasMarkedText = false
            }
        } else {
            let utf16Len = (text as NSString).length
            proxy.setMarkedText(text, selectedRange: NSRange(location: utf16Len, length: 0))
            hasMarkedText = true
        }
    }

    func translatePanelDidCommitTranslation(_ panel: TranslatePanelView) {
        let proxy = textDocumentProxy
        isUpdatingProxy = true
        if hasMarkedText {
            proxy.unmarkText()
            hasMarkedText = false
        }
        isUpdatingProxy = false
    }

    func translatePanelDidTriggerHaptic(_ panel: TranslatePanelView) {
        triggerKeyPressFeedback()
    }

    func translatePanel(
        _ panel: TranslatePanelView,
        langButtonLongPressGesture gesture: UILongPressGestureRecognizer,
        isSource: Bool,
        anchorFrameInPanel: CGRect
    ) {
        let anchorInView = panel.convert(anchorFrameInPanel, to: view)
        let pointInView = gesture.location(in: view)
        let useAnim = !SharedSettings.shared.disableAnimation

        switch gesture.state {
        case .began:
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                selectionHaptic.selectionChanged()
                selectionHaptic.prepare()
            }
            langChoiceIsSource = isSource
            langChoiceDismissedDuringSlide = false
            langChoiceDismissBackdrop.isHidden = true
            keyboard.showPopupScrim()
            langChoicePopup.show(
                items: TranslatePanelView.languageNames,
                initialIndex: isSource ? panel.currentSourceIndex : panel.currentTargetIndex,
                triggerFrame: anchorInView,
                dark: keyboard.isDark,
                in: view.bounds,
                animated: useAnim
            )
        case .changed:
            guard !langChoiceDismissedDuringSlide else { return }
            let result = langChoicePopup.updateSelection(at: pointInView, animated: useAnim)
            if result.dismissed {
                langChoiceDismissedDuringSlide = true
                dismissLangChoicePopup(animated: useAnim)
            } else if result.changed && hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                selectionHaptic.selectionChanged()
                selectionHaptic.prepare()
            }
        case .ended:
            guard !langChoiceDismissedDuringSlide else { return }
            if langChoicePopup.hasEnteredList {
                // 手指已滑入语言列表：松手即选中并关闭（完全对齐安卓 PopupChoiceMenuUi）
                let picked = langChoicePopup.focusedIndex
                dismissLangChoicePopup(animated: useAnim)
                triggerKeyPressFeedback()
                translatePanel.selectLanguage(at: picked, isSource: langChoiceIsSource)
            } else {
                // 长按后原地抬手未滑入列表：保留竖向语言选择栏进入点选态，可点选任意语言或点外部收起
                langChoiceDismissBackdrop.isHidden = false
                let targetIsSource = langChoiceIsSource
                langChoicePopup.enableTapSelection { [weak self] picked in
                    guard let self else { return }
                    self.dismissLangChoicePopup(animated: !SharedSettings.shared.disableAnimation)
                    self.triggerKeyPressFeedback()
                    self.translatePanel.selectLanguage(at: picked, isSource: targetIsSource)
                }
            }
        default:
            dismissLangChoicePopup(animated: useAnim)
        }
    }

    @objc private func handleLangChoiceBackdropTap() {
        dismissLangChoicePopup(animated: !SharedSettings.shared.disableAnimation)
    }

    private func dismissLangChoicePopup(animated: Bool) {
        langChoiceDismissBackdrop.isHidden = true
        keyboard.hidePopupScrim()
        langChoicePopup.dismiss(animated: animated)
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

        case .oneHanded:
            let nextMode: OneHandedMode = s.oneHandedMode.isEnabled ? .off : s.oneHandedPreferredSide
            s.oneHandedMode = nextMode
            applyOneHandedLayout(nextMode, animated: true)
            refreshStatusPanelItems()
            candidateBar.showToast(nextMode.isEnabled ? "已开启单手模式（\(nextMode.displayName)）" : "已恢复全宽键盘")

        case .textEditing:
            setTextEditingPanelOpen(true)

        case .quickPhrase:
            setQuickPhrasePanelOpen(true)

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
            if !FeatureAvailability.transferEnabled {
                candidateBar.showToast("文件传输已关闭，请在主 App 中开启")
            } else if !hasFullAccess {
                candidateBar.showToast("请开启「允许完全访问」以打开传输文件")
            } else if openHostApp(route: "transfer") {
                candidateBar.showToast("正在打开 Ifboard 传输文件…")
            } else {
                candidateBar.showToast("无法直接跳转，请手动打开 Ifboard 主 App → 传输文件")
            }

        case .traditionalization:
            let on = !s.outputsTraditional(activeSchema)
            s.setOutputsTraditional(on, for: activeSchema)
            if engineReady {
                if let simplify = activeSchema.simplifyOption {
                    rime.setOption(simplify, value: !on)
                } else {
                    rime.setOption("traditionalization", value: on)
                }
                lastSyncedRimeOptions = currentDesiredRimeOptions()
            }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已切换为繁体" : "已切换为简体")

        case .fullShape:
            let on = !s.rimeFullShape
            s.rimeFullShape = on
            if engineReady {
                rime.setOption("full_shape", value: on)
                lastSyncedRimeOptions = currentDesiredRimeOptions()
            }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已切换为全角" : "已切换为半角")

        case .emoji:
            let on = !s.rimeEmoji
            s.rimeEmoji = on
            if engineReady {
                rime.setOption("emoji", value: on)
                lastSyncedRimeOptions = currentDesiredRimeOptions()
            }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已开启 Emoji 候选" : "已关闭 Emoji 候选")

        case .asciiPunct:
            let on = !s.rimeAsciiPunct
            s.rimeAsciiPunct = on
            keyboard.rimeAsciiPunct = on
            if engineReady {
                rime.setOption("ascii_punct", value: on)
                lastSyncedRimeOptions = currentDesiredRimeOptions()
            }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已切换为英文半角标点（$）" : "已切换为中文标点（¥）")

        case .searchSingleChar:
            let on = !s.rimeSearchSingleChar
            s.rimeSearchSingleChar = on
            if engineReady {
                rime.setOption("search_single_char", value: on)
                lastSyncedRimeOptions = currentDesiredRimeOptions()
            }
            refreshStatusPanelItems()
            candidateBar.showToast(on ? "已开启：单字优先" : "已恢复：正常排序")

        case .theme:
            statusPanel.presentThemePicker()

        case .inputMethod:
            if !openHostApp(route: "settings") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开输入法设置")
            }

        case .reloadConfig:
            SharedSettings.shared.reloadHotCache()
            SharedSettings.shared.reloadPolishHotCache()
            refreshPersonalCompletionsFromStorage()
            refreshQuickPhrasesFromStorage()
            applySharedUserSettings()
            updateAppearance(force: true)
            if engineReady {
                rime.clearComposition()
                syncRimeState()
                syncSchemaAndOptionsToEngine(force: true)
            }
            // 以前这里会把签名诊断写进系统剪贴板，悄悄冲掉用户刚复制的内容；签名诊断在主 App「高级」里复制
            candidateBar.showToast("配置已重载")

        case .virtualKeyboard:
            if !openHostApp(route: "keyboard") {
                candidateBar.showToast("请在 Ifboard 主 App 中打开虚拟键盘设置")
            }

        case .schema:
            statusPanel.presentSchemaPicker()

        case .dictSync:
            let snap = RimeDictSyncManager.shared.currentStatusSnapshot(hasFullAccess: hasFullAccess)
            statusPanel.presentDictSyncOverlay(snapshot: snap)
        }
    }

    func statusPanel(_ panel: StatusPanelView, didSelectSchema schema: RimeSchema) {
        triggerKeyPressFeedback()
        applySchema(schema)
    }

    func statusPanelDidRequestDictSyncNow(_ panel: StatusPanelView) {
        triggerKeyPressFeedback()
        let sharedDir = Bundle.main.url(forResource: "RimeSharedData", withExtension: nil)?.path
        let userDirURL = SharedSettings.shared.rimeUserDataDirectory()
        let allowFullAccess = hasFullAccess

        candidateBar.showToast("正在同步词库…")
        Task.detached(priority: .userInitiated) { [weak self] in
            guard let self else { return }
            await MainActor.run {
                let loadingSnap = RimeDictSyncManager.shared.currentStatusSnapshot(hasFullAccess: allowFullAccess)
                self.statusPanel.updateDictSyncOverlay(snapshot: loadingSnap)
            }
            do {
                let res = try await RimeDictSyncManager.shared.syncFromKeyboardManually(
                    rime: self.rime,
                    sharedDataPath: sharedDir,
                    userDataURL: userDirURL,
                    hasFullAccess: allowFullAccess
                )
                await MainActor.run {
                    if self.engineReady {
                        self.syncSchemaAndOptionsToEngine(force: true)
                    }
                    let snap = RimeDictSyncManager.shared.currentStatusSnapshot(hasFullAccess: self.hasFullAccess)
                    self.statusPanel.updateDictSyncOverlay(snapshot: snap)
                    self.candidateBar.showToast("词库同步成功：\(res.summaryText)")
                }
            } catch {
                await MainActor.run {
                    let snap = RimeDictSyncManager.shared.currentStatusSnapshot(hasFullAccess: self.hasFullAccess)
                    self.statusPanel.updateDictSyncOverlay(snapshot: snap)
                    self.candidateBar.showToast("词库同步失败：\(error.localizedDescription)")
                }
            }
        }
    }

    func statusPanel(_ panel: StatusPanelView, didSelectThemeStyle style: KeyboardThemeStyle) {
        triggerKeyPressFeedback()
        let followed = SharedSettings.shared.unifiedColor
        SharedSettings.shared.themeStyle = style
        SharedSettings.shared.unifiedColor = false // 自己挑了键盘颜色，就是要和软件分开
        updateAppearance(force: true)
        candidateBar.showToast("主题配色：\(style.displayName)" + (followed ? "，不再跟着主色" : ""))
    }

    func statusPanel(_ panel: StatusPanelView, didSelectCustomSeedARGB argb: UInt32, silent: Bool) {
        if !silent {
            triggerKeyPressFeedback()
        }
        let s = SharedSettings.shared
        s.themeCustomSeedARGB = argb
        s.themeStyle = .custom
        s.unifiedColor = false
        updateAppearance(force: true)
        if !silent {
            let hex = SharedSettings.formatHexRGB(argb)
            if let preset = ThemeColorPreset.presets.first(where: { ($0.argb & 0x00FFFFFF) == (argb & 0x00FFFFFF) }) {
                candidateBar.showToast("主题配色：自定义·\(preset.name)（\(hex)）")
            } else {
                candidateBar.showToast("主题配色：自定义（\(hex)）")
            }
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
        // 藏起来的磁贴不在面板上，留住它们原来的先后
        let saved = SharedSettings.shared
        saved.statusAreaOrder = keys + saved.hiddenStatusTiles.filter { !keys.contains($0) }
    }

    func statusPanelDidTriggerHaptic(_ panel: StatusPanelView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.impactOccurred()
            haptic.prepare()
        }
    }

    func statusPanel(_ panel: StatusPanelView, didTapUpdateBanner version: String) {
        setStatusPanelOpen(false)
        if !openHostApp(route: "update") {
            candidateBar.showToast("发现新版本 v\(version)，请在 Ifboard 主 App 检查更新")
        }
    }

    func statusPanel(_ panel: StatusPanelView, didSkipUpdateVersion version: String) {
        SharedSettings.shared.skippedUpdateVersion = version
        SettingsBridge.shared.syncInBackground()
        refreshUpdateReminderBadgeAndBanner()
        candidateBar.showToast("已跳过 v\(version)")
    }

    // MARK: ClipboardPanelViewDelegate

    func clipboardPanel(_ panel: ClipboardPanelView, didPasteText text: String) {
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(text, allowAutoSpace: false)
        if SharedSettings.shared.clipboardReturnAfterPaste {
            setClipboardPanelOpen(false)
        }
        updateAutoCaps()
    }

    func clipboardPanel(_ panel: ClipboardPanelView, didPasteAndDeleteText text: String, id: String) {
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(text, allowAutoSpace: false)
        if SharedSettings.shared.clipboardReturnAfterPaste {
            setClipboardPanelOpen(false)
        }
        updateAutoCaps()
        candidateBar.showToast("已粘贴并删除")
    }

    func clipboardPanel(_ panel: ClipboardPanelView, didCopyImageData data: Data) {
        guard hasFullAccess, let img = UIImage(data: data) else {
            candidateBar.showToast("请先开启「允许完全访问」")
            return
        }
        UIPasteboard.general.image = img
        candidateBar.showToast("图片已放入剪贴板，长按输入框可粘贴")
    }

    func clipboardPanel(_ panel: ClipboardPanelView, didCopyAndDeleteImageData data: Data, id: String) {
        guard hasFullAccess, let img = UIImage(data: data) else {
            candidateBar.showToast("请先开启「允许完全访问」")
            return
        }
        UIPasteboard.general.image = img
        candidateBar.showToast("图片已复制并删除")
    }

    func clipboardPanelDidTapQuickPhrases(_ panel: ClipboardPanelView) {
        setQuickPhrasePanelOpen(true)
    }

    // MARK: QuickPhrasePanelViewDelegate

    func quickPhrasePanel(_ panel: QuickPhrasePanelView, didCommit content: String) {
        englishAssist.onOtherKeyInput()
        commitCurrentCompositionIfNeeded()
        insertProcessedText(content, allowAutoSpace: false)
        if SharedSettings.shared.clipboardReturnAfterPaste {
            setQuickPhrasePanelOpen(false)
        }
        updateAutoCaps()
    }

    func quickPhrasePanelDidTapManage(_ panel: QuickPhrasePanelView) {
        if !openHostApp(route: "quickphrase") {
            candidateBar.showToast("请在 Ifboard 主 App「词库与短语 → 常用语」中管理")
        }
    }

    func quickPhrasePanel(_ panel: QuickPhrasePanelView, showToast message: String) {
        candidateBar.showToast(message)
    }

    func quickPhrasePanelDidTriggerHaptic(_ panel: QuickPhrasePanelView) {
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.impactOccurred()
            haptic.prepare()
        }
    }

    func quickPhrasePanelDidMutateStore(_ panel: QuickPhrasePanelView) {
        if !SharedSettings.shared.isAppGroupAvailable,
           let json = QuickPhraseStore.shared.exportJSONString() {
            SharedSettings.shared.quickPhrasesBridgeJSON = json
            SettingsBridge.shared.syncInBackground()
        }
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
                self?.clipboardPanelIfLoaded?.reloadData()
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
            haptic.prepare()
        }
    }

    // MARK: OneHandedSideRailViewDelegate

    func oneHandedSideRailDidTapSwapSide(_ view: OneHandedSideRailView) {
        triggerKeyPressFeedback()
        let s = SharedSettings.shared
        let next: OneHandedMode = (s.oneHandedMode == .left) ? .right : .left
        s.oneHandedMode = next
        applyOneHandedLayout(next, animated: true)
        refreshStatusPanelItems()
    }

    func oneHandedSideRailDidTapRestore(_ view: OneHandedSideRailView) {
        triggerKeyPressFeedback()
        SharedSettings.shared.oneHandedMode = .off
        applyOneHandedLayout(.off, animated: true)
        refreshStatusPanelItems()
        candidateBar.showToast("已恢复全宽键盘")
    }

    // MARK: CandidateGridViewDelegate

    func candidateGrid(_ grid: CandidateGridView, didSelectCandidate item: CandidateDisplayItem) {
        selectDisplayCandidate(item)
    }

    func candidateGrid(_ grid: CandidateGridView, didLongPressCandidate item: CandidateDisplayItem) {
        presentCandidateForgetConfirmation(for: item)
    }

    func candidateGridNeedsMoreCandidates(_ grid: CandidateGridView) {
        loadMoreCandidates(batchSize: Self.expandCandidateBatch)
    }

    // MARK: 长按候选词删词确认弹层（对齐安卓 showCandidateActionMenu）

    private func setupCandidateForgetOverlay() {
        candidateForgetBackdrop.isHidden = true
        candidateForgetBackdrop.alpha = 0
        candidateForgetBackdrop.backgroundColor = UIColor(white: 0, alpha: 0.24)
        candidateForgetBackdrop.translatesAutoresizingMaskIntoConstraints = false
        candidateForgetBackdrop.addTarget(self, action: #selector(handleCandidateForgetCancel), for: .touchUpInside)
        view.addSubview(candidateForgetBackdrop)

        candidateForgetCard.layer.cornerRadius = 18
        candidateForgetCard.layer.borderWidth = 1.0
        candidateForgetCard.layer.shadowColor = UIColor.black.cgColor
        candidateForgetCard.layer.shadowOpacity = 0.25
        candidateForgetCard.layer.shadowRadius = 10
        candidateForgetCard.layer.shadowOffset = CGSize(width: 0, height: 3)
        candidateForgetCard.translatesAutoresizingMaskIntoConstraints = false
        candidateForgetBackdrop.addSubview(candidateForgetCard)

        candidateForgetTitleLabel.font = GboardFont.font(ofSize: 14, weight: .semibold)
        candidateForgetTitleLabel.textAlignment = .center
        candidateForgetTitleLabel.numberOfLines = 2
        candidateForgetTitleLabel.translatesAutoresizingMaskIntoConstraints = false

        candidateForgetDeleteButton.setTitle("忘记", for: .normal)
        candidateForgetDeleteButton.titleLabel?.font = GboardFont.font(ofSize: 14, weight: .semibold)
        candidateForgetDeleteButton.layer.cornerRadius = 12
        candidateForgetDeleteButton.translatesAutoresizingMaskIntoConstraints = false
        candidateForgetDeleteButton.addTarget(self, action: #selector(handleCandidateForgetConfirm), for: .touchUpInside)

        candidateForgetCancelButton.setTitle("取消", for: .normal)
        candidateForgetCancelButton.titleLabel?.font = GboardFont.font(ofSize: 14, weight: .medium)
        candidateForgetCancelButton.layer.cornerRadius = 12
        candidateForgetCancelButton.translatesAutoresizingMaskIntoConstraints = false
        candidateForgetCancelButton.addTarget(self, action: #selector(handleCandidateForgetCancel), for: .touchUpInside)

        let btnRow = UIStackView(arrangedSubviews: [candidateForgetCancelButton, candidateForgetDeleteButton])
        btnRow.axis = .horizontal
        btnRow.distribution = .fillEqually
        btnRow.spacing = 8
        btnRow.translatesAutoresizingMaskIntoConstraints = false

        let stack = UIStackView(arrangedSubviews: [candidateForgetTitleLabel, btnRow])
        stack.axis = .vertical
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        candidateForgetCard.addSubview(stack)

        NSLayoutConstraint.activate([
            candidateForgetBackdrop.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            candidateForgetBackdrop.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            candidateForgetBackdrop.topAnchor.constraint(equalTo: view.topAnchor),
            candidateForgetBackdrop.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            candidateForgetCard.centerXAnchor.constraint(equalTo: candidateForgetBackdrop.centerXAnchor),
            candidateForgetCard.centerYAnchor.constraint(equalTo: candidateForgetBackdrop.centerYAnchor),
            candidateForgetCard.widthAnchor.constraint(lessThanOrEqualTo: candidateForgetBackdrop.widthAnchor, constant: -36),
            candidateForgetCard.widthAnchor.constraint(greaterThanOrEqualToConstant: 230),

            stack.leadingAnchor.constraint(equalTo: candidateForgetCard.leadingAnchor, constant: 14),
            stack.trailingAnchor.constraint(equalTo: candidateForgetCard.trailingAnchor, constant: -14),
            stack.topAnchor.constraint(equalTo: candidateForgetCard.topAnchor, constant: 14),
            stack.bottomAnchor.constraint(equalTo: candidateForgetCard.bottomAnchor, constant: -14),

            candidateForgetDeleteButton.heightAnchor.constraint(equalToConstant: 36),
            candidateForgetCancelButton.heightAnchor.constraint(equalToConstant: 36),
        ])
    }

    private func presentCandidateForgetConfirmation(for item: CandidateDisplayItem) {
        guard engineReady, isComposingCached, case .rime(let rimeIndex) = item.source else { return }
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            selectionHaptic.selectionChanged()
            selectionHaptic.prepare()
        }
        pendingForgetCandidate = (text: item.text, rimeIndex: rimeIndex)
        let theme = KeyStyle.theme(keyboard.isDark)
        candidateForgetCard.backgroundColor = theme.popupGlassBackground
        candidateForgetCard.layer.borderColor = theme.popupGlassStroke.cgColor
        candidateForgetTitleLabel.text = "忘记「\(item.text)」？"
        candidateForgetTitleLabel.textColor = theme.keyText
        candidateForgetDeleteButton.backgroundColor = theme.genericActiveBackground
        candidateForgetDeleteButton.setTitleColor(theme.genericActiveForeground, for: .normal)
        candidateForgetCancelButton.backgroundColor = theme.surfaceContainerHigh
        candidateForgetCancelButton.setTitleColor(theme.keyText, for: .normal)

        view.bringSubviewToFront(candidateForgetBackdrop)
        candidateForgetBackdrop.isHidden = false
        let useAnim = !SharedSettings.shared.disableAnimation
        if useAnim {
            candidateForgetBackdrop.alpha = 0
            candidateForgetCard.transform = CGAffineTransform(scaleX: 0.92, y: 0.92)
            UIView.animate(withDuration: 0.16, delay: 0, options: [.beginFromCurrentState, .curveEaseOut]) {
                self.candidateForgetBackdrop.alpha = 1
                self.candidateForgetCard.transform = .identity
            }
        } else {
            candidateForgetBackdrop.alpha = 1
            candidateForgetCard.transform = .identity
        }
    }

    @objc private func handleCandidateForgetConfirm() {
        guard let target = pendingForgetCandidate else {
            dismissCandidateForgetOverlay(animated: true)
            return
        }
        triggerKeyPressFeedback()
        dismissCandidateForgetOverlay(animated: !SharedSettings.shared.disableAnimation)
        guard engineReady && isComposingCached else { return }
        let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
        let snapshot = rime.deleteCandidate(at: target.rimeIndex, candidateLimit: UInt(batch))
        if snapshot.handled {
            applyRimeSnapshot(snapshot)
            candidateBar.showToast("已删除用户词「\(target.text)」")
            return
        }
        // 内置词典里的词删不掉：和安卓一样记进共用的「已忘记」表，候选里不再出现，可在「学到的词 → 已忘记」恢复。
        // 单个汉字不让忘（故意的，免得以后这个字打不出来）
        let isSingle = target.text.count <= 1
        guard !isSingle else {
            applyRimeSnapshot(snapshot)
            candidateBar.showToast(isSingle ? "单个字不能忘记，免得以后打不出来" : "「\(target.text)」为内置词典词条，无法删除")
            return
        }
        let rimeDir = SharedSettings.shared.rimeUserDataDirectory()
        let word = target.text
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let ok = (try? WordLearner.shared.blockAndDelete(words: [word], in: rimeDir)) ?? 0 > 0
            DispatchQueue.main.async {
                guard let self else { return }
                if ok {
                    self.candidateBar.showToast("已忘记「\(word)」，可在「学到的词 → 已忘记」恢复")
                    if self.engineReady && self.isComposingCached { self.syncRimeState() }
                } else {
                    self.applyRimeSnapshot(snapshot)
                    self.candidateBar.showToast("「\(word)」暂时没能忘记，请稍后再试")
                }
            }
        }
    }

    @objc private func handleCandidateForgetCancel() {
        dismissCandidateForgetOverlay(animated: !SharedSettings.shared.disableAnimation)
    }

    private func dismissCandidateForgetOverlay(animated: Bool) {
        pendingForgetCandidate = nil
        guard !candidateForgetBackdrop.isHidden else { return }
        if animated {
            UIView.animate(withDuration: 0.12, delay: 0, options: [.beginFromCurrentState, .curveEaseIn]) {
                self.candidateForgetBackdrop.alpha = 0
            } completion: { [weak self] _ in
                guard let self, self.pendingForgetCandidate == nil else { return }
                self.candidateForgetBackdrop.isHidden = true
            }
        } else {
            candidateForgetBackdrop.alpha = 0
            candidateForgetBackdrop.isHidden = true
        }
    }

    private func commitCustomWordAndResetRime(_ word: String) {
        // 宿主里的 marked text 留给 insertProcessedText 原地替换成 word（见 writeCommitToHost）；
        // 翻译条开着时上屏走翻译原文区，这里先撤掉 marked text
        if isTranslatePanelOpen || word.isEmpty {
            isUpdatingProxy = true
            clearHostMarkedText()
            isUpdatingProxy = false
        }
        if engineReady {
            rime.clearComposition()
        }
        isComposingCached = false
        currentComposingRawInput = ""
        loadedCandidates = []
        displayedCandidates = []
        hasMoreCandidates = false
        candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
        if isGridExpanded {
            setGridExpanded(false)
        }
        insertProcessedText(word, allowAutoSpace: false)
        keyboard.refreshReturnKey()
        updateAutoCaps()
    }

    private func selectDisplayCandidate(_ item: CandidateDisplayItem) {
        glideUndo.clear()
        switch item.source {
        case .rime(let index):
            GlideAlternates.shared.clear()
            if supportsChineseTypoCorrection {
                TypoCorrector.shared.onEngineCandidateSelectedAsync(word: item.text)
            }
            selectCandidate(at: index)

        case .manualCompletion:
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                haptic.impactOccurred()
                haptic.prepare()
            }
            GlideAlternates.shared.clear()
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
            TypoCorrector.shared.clear()
            currentComposingRawInput = ""
            commitCustomWordAndResetRime(item.text)

        case .emailSuffix(let replaceLength, let replacement):
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                haptic.impactOccurred()
                haptic.prepare()
            }
            GlideAlternates.shared.clear()
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
            TypoCorrector.shared.clear()
            isShowingEmailSuffixCandidates = false
            autoSpaceEngine.reset()
            englishAssist.onOtherKeyInput()
            isUpdatingProxy = true
            if hasMarkedText {
                clearHostMarkedText()
            }
            if engineReady && isComposingCached {
                rime.clearComposition()
            }
            isComposingCached = false
            currentComposingRawInput = ""
            loadedCandidates = []
            displayedCandidates = []
            hasMoreCandidates = false
            if isGridExpanded {
                setGridExpanded(false, animated: false)
            }
            let proxy = textDocumentProxy
            var removedChars: [Character] = []
            if replaceLength > 0 {
                for _ in 0..<replaceLength {
                    if let last = proxy.documentContextBeforeInput?.last {
                        removedChars.append(last)
                    }
                    proxy.deleteBackward()
                }
            }
            proxy.insertText(replacement)
            if removedChars.isEmpty {
                inputUndoManager.recordInsert(replacement)
            } else {
                inputUndoManager.recordReplace(old: String(removedChars.reversed()), new: replacement)
            }
            isUpdatingProxy = false
            candidateBar.updateCandidates([], hasMore: false, resetScroll: true)
            keyboard.refreshReturnKey()
            updateAutoCaps()

        case .glideAlternate(let code):
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                haptic.impactOccurred()
                haptic.prepare()
            }
            GlideAlternates.shared.clear()
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
            TypoCorrector.shared.clear()
            if let mode = currentGlideMode {
                GlideLearner.shared.onPicked(mode: mode, code: code, word: item.text)
            }
            commitCustomWordAndResetRime(item.text)

        case .typoCorrection(let code):
            if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
                haptic.impactOccurred()
                haptic.prepare()
            }
            GlideAlternates.shared.clear()
            primaryCorrectionWord = nil
            primaryCorrectionCode = nil
            TypoCorrector.shared.onCorrectionSelected(code: code)
            commitCustomWordAndResetRime(item.text)
        }
    }

    private func selectCandidate(at index: UInt) {
        guard engineReady else { return }
        let start = CACurrentMediaTime()
        if hasFullAccess && SharedSettings.shared.hapticOnKeyPress {
            haptic.impactOccurred()
            haptic.prepare()
        }
        let batch = isGridExpanded ? Self.expandCandidateBatch : Self.initialCandidateBatch
        let snapshot = rime.selectCandidate(at: index, candidateLimit: UInt(batch))
        if snapshot.handled {
            applyRimeSnapshot(snapshot)
        }
        if SharedSettings.shared.perfLoggingEnabled {
            let ms = (CACurrentMediaTime() - start) * 1000.0
            KeyboardPerfMonitor.shared.record(
                event: "SelectCandidate",
                durationMs: ms,
                detail: "idx=\(index)",
                enabled: true
            )
        }
    }
}

/// 简单的加锁值容器（后台队列与主线程共享一个小状态）
final class LockedValue<T> {
    private var value: T
    private let lock = NSLock()
    init(_ v: T) { value = v }
    @discardableResult
    func withLock<R>(_ body: (inout T) -> R) -> R {
        lock.lock()
        defer { lock.unlock() }
        return body(&value)
    }
}
