import UIKit

protocol TranslatePanelViewDelegate: AnyObject {
    func translatePanelDidRequestClose(_ panel: TranslatePanelView)
    func translatePanel(_ panel: TranslatePanelView, didUpdateTranslationMarkedText text: String)
    func translatePanelDidCommitTranslation(_ panel: TranslatePanelView)
    func translatePanelDidTriggerHaptic(_ panel: TranslatePanelView)
    func translatePanel(
        _ panel: TranslatePanelView,
        langButtonLongPressGesture gesture: UILongPressGestureRecognizer,
        isSource: Bool,
        anchorFrameInPanel: CGRect
    )
}

/// 照安卓 `input/inline/InlineTools.kt`（`TranslatePanel`）与 `PopupChoiceMenuUi.kt` 实现的内联实时翻译条：
/// - 在键盘内部顶端展开（高 72pt，键盘总高不变，按键临时压矮），下方按键与候选栏保持完全可打字；
/// - 语言在设置里挑，点击语言胶囊轮切，长按弹出竖向语言选择栏并支持不抬指上下滑选或抬手点选，点 `⇄` 互换；
/// - 拦截键入的原文，350ms 防抖按设置里选的翻译方式去翻，实时以 `markedText` 写入宿主输入框，回车或关闭时定稿；
/// - 未开启「允许完全访问」时在输入框内明确提示，绝不崩溃或阻塞主线程。
final class TranslatePanelView: UIView {
    /// 展开时从键盘内部让出的高度（键盘总高不变，按键临时压矮）：竖屏两行 72pt；
    /// 横屏键区本来就矮，改成「语言栏 + 输入框」并排的单行 40pt
    static let panelHeight: CGFloat = 72
    static let compactPanelHeight: CGFloat = 40

    static func height(compact: Bool) -> CGFloat {
        compact ? compactPanelHeight : panelHeight
    }

    /// 横屏单行布局
    var isCompact: Bool = false {
        didSet {
            guard oldValue != isCompact else { return }
            applyLayoutMode()
        }
    }
    private var regularConstraints: [NSLayoutConstraint] = []
    private var compactConstraints: [NSLayoutConstraint] = []

    /// 能切换到的语言，在设置里挑
    private static var languages: [TranslateLang] {
        TranslateLang.shown(saved: SharedSettings.shared.translateLangs)
    }

    static var languageNames: [String] {
        languages.map(\.name)
    }

    weak var delegate: TranslatePanelViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    var hasFullAccess: Bool = false {
        didSet { updateInputDisplay() }
    }

    private(set) var isActive: Bool = false

    private var srcCode: String = SharedSettings.shared.translateSourceLang
    private var dstCode: String = SharedSettings.shared.translateTargetLang
    private var sourceBuffer: String = ""
    private var composingText: String = ""
    private var lastInsertedTranslation: String = ""
    private var translatedForSource: String = ""
    private var statusHint: String?

    private var debounceTimer: Timer?
    private var currentTask: Task<Void, Never>?

    private let backButton = UIButton(type: .system)
    private let srcButton = UIButton(type: .system)
    private let swapButton = UIButton(type: .system)
    private let dstButton = UIButton(type: .system)
    private let inputBox = UIView()
    private let inputLabel = UILabel()
    private let clearButton = UIButton(type: .system)
    /// 写着「现在用的是哪家翻译」的小标签
    private let schemeLabel = UILabel()
    private var schemeWidth: NSLayoutConstraint?
    /// 上一句是谁翻的
    private var lastVia: String?
    private var inputLabelTrailingToBox: NSLayoutConstraint?
    private var inputLabelTrailingToClear: NSLayoutConstraint?
    private let langRow = UIView()

    private lazy var srcLongPress = UILongPressGestureRecognizer(target: self, action: #selector(handleSrcLongPress(_:)))
    private lazy var dstLongPress = UILongPressGestureRecognizer(target: self, action: #selector(handleDstLongPress(_:)))

    var currentSourceIndex: Int {
        Self.languages.firstIndex(where: { $0.code == srcCode }) ?? 0
    }

    var currentTargetIndex: Int {
        Self.languages.firstIndex(where: { $0.code == dstCode }) ?? 1
    }

    var hasSourceText: Bool {
        !sourceBuffer.isEmpty
    }

    var hasAnyContent: Bool {
        !sourceBuffer.isEmpty || !composingText.isEmpty || !lastInsertedTranslation.isEmpty
    }

    var currentPendingTranslation: String {
        lastInsertedTranslation
    }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false
        setupUI()
        refreshSettings()
        applyTheme()
        refreshLangLabels()
        updateInputDisplay()
    }

    required init?(coder: NSCoder) { fatalError() }

    private func setupUI() {
        langRow.translatesAutoresizingMaskIntoConstraints = false
        addSubview(langRow)

        backButton.accessibilityLabel = "关闭翻译"
        backButton.translatesAutoresizingMaskIntoConstraints = false
        backButton.addTarget(self, action: #selector(handleCloseTap), for: .touchUpInside)
        langRow.addSubview(backButton)

        for (btn, sel, lp) in [
            (srcButton, #selector(handleSrcTap), srcLongPress),
            (dstButton, #selector(handleDstTap), dstLongPress),
        ] {
            var cfg = UIButton.Configuration.plain()
            cfg.contentInsets = NSDirectionalEdgeInsets(top: 4, leading: 14, bottom: 4, trailing: 14)
            btn.configuration = cfg
            btn.layer.cornerRadius = 15
            btn.clipsToBounds = true
            btn.translatesAutoresizingMaskIntoConstraints = false
            btn.addTarget(self, action: sel, for: .touchUpInside)
            lp.allowableMovement = 20
            btn.addGestureRecognizer(lp)
            langRow.addSubview(btn)
        }

        swapButton.accessibilityLabel = "交换语言"
        swapButton.translatesAutoresizingMaskIntoConstraints = false
        swapButton.addTarget(self, action: #selector(handleSwapTap), for: .touchUpInside)
        langRow.addSubview(swapButton)

        inputBox.layer.cornerRadius = 19
        inputBox.layer.borderWidth = 1
        inputBox.translatesAutoresizingMaskIntoConstraints = false
        addSubview(inputBox)

        inputLabel.font = GboardFont.font(ofSize: 15)
        inputLabel.lineBreakMode = .byTruncatingHead
        inputLabel.numberOfLines = 2
        inputLabel.translatesAutoresizingMaskIntoConstraints = false
        inputBox.addSubview(inputLabel)

        clearButton.accessibilityLabel = "清空翻译内容"
        clearButton.isHidden = true
        clearButton.translatesAutoresizingMaskIntoConstraints = false
        clearButton.addTarget(self, action: #selector(handleClearTap), for: .touchUpInside)
        inputBox.addSubview(clearButton)

        schemeLabel.font = GboardFont.font(ofSize: 11)
        schemeLabel.textAlignment = .center
        schemeLabel.adjustsFontSizeToFitWidth = true
        schemeLabel.minimumScaleFactor = 0.75
        schemeLabel.layer.cornerRadius = 11
        schemeLabel.clipsToBounds = true
        schemeLabel.translatesAutoresizingMaskIntoConstraints = false
        schemeLabel.setContentCompressionResistancePriority(.required, for: .horizontal)
        inputBox.addSubview(schemeLabel)
        NSLayoutConstraint.activate([
            schemeLabel.centerYAnchor.constraint(equalTo: inputBox.centerYAnchor),
            schemeLabel.heightAnchor.constraint(equalToConstant: 22),
            inputLabel.trailingAnchor.constraint(equalTo: schemeLabel.leadingAnchor, constant: -6),
        ])

        let width = schemeLabel.widthAnchor.constraint(equalToConstant: 74)
        width.isActive = true
        schemeWidth = width

        let trailToBox = schemeLabel.trailingAnchor.constraint(equalTo: inputBox.trailingAnchor, constant: -10)
        let trailToClear = schemeLabel.trailingAnchor.constraint(equalTo: clearButton.leadingAnchor, constant: -4)
        inputLabelTrailingToBox = trailToBox
        inputLabelTrailingToClear = trailToClear

        // 收起时面板高 0：输入框底边约束用 999，避免和固定的语言栏高度互相顶
        let regularBottom = inputBox.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4)
        regularBottom.priority = UILayoutPriority(999)
        regularConstraints = [
            langRow.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -8),
            inputBox.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 8),
            inputBox.topAnchor.constraint(equalTo: langRow.bottomAnchor, constant: 4),
            regularBottom,
        ]
        let compactBottom = inputBox.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4)
        compactBottom.priority = UILayoutPriority(999)
        compactConstraints = [
            langRow.widthAnchor.constraint(equalToConstant: 300),
            inputBox.leadingAnchor.constraint(equalTo: langRow.trailingAnchor, constant: 8),
            inputBox.topAnchor.constraint(equalTo: topAnchor, constant: 4),
            compactBottom,
        ]
        NSLayoutConstraint.activate(regularConstraints)

        NSLayoutConstraint.activate([
            langRow.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 8),
            langRow.topAnchor.constraint(equalTo: topAnchor, constant: 4),
            langRow.heightAnchor.constraint(equalToConstant: 30),

            backButton.leadingAnchor.constraint(equalTo: langRow.leadingAnchor),
            backButton.centerYAnchor.constraint(equalTo: langRow.centerYAnchor),
            backButton.widthAnchor.constraint(equalToConstant: 36),
            backButton.heightAnchor.constraint(equalToConstant: 30),

            swapButton.centerXAnchor.constraint(equalTo: langRow.centerXAnchor),
            swapButton.centerYAnchor.constraint(equalTo: langRow.centerYAnchor),
            swapButton.widthAnchor.constraint(equalToConstant: 40),
            swapButton.heightAnchor.constraint(equalToConstant: 30),

            srcButton.trailingAnchor.constraint(equalTo: swapButton.leadingAnchor, constant: -4),
            srcButton.centerYAnchor.constraint(equalTo: langRow.centerYAnchor),
            srcButton.heightAnchor.constraint(equalToConstant: 28),

            dstButton.leadingAnchor.constraint(equalTo: swapButton.trailingAnchor, constant: 4),
            dstButton.centerYAnchor.constraint(equalTo: langRow.centerYAnchor),
            dstButton.heightAnchor.constraint(equalToConstant: 28),

            inputBox.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -8),

            clearButton.trailingAnchor.constraint(equalTo: inputBox.trailingAnchor, constant: -6),
            clearButton.centerYAnchor.constraint(equalTo: inputBox.centerYAnchor),
            clearButton.widthAnchor.constraint(equalToConstant: 24),
            clearButton.heightAnchor.constraint(equalToConstant: 24),

            inputLabel.leadingAnchor.constraint(equalTo: inputBox.leadingAnchor, constant: 14),
            trailToBox,
            inputLabel.centerYAnchor.constraint(equalTo: inputBox.centerYAnchor),
        ])
    }

    private func applyLayoutMode() {
        if isCompact {
            NSLayoutConstraint.deactivate(regularConstraints)
            NSLayoutConstraint.activate(compactConstraints)
        } else {
            NSLayoutConstraint.deactivate(compactConstraints)
            NSLayoutConstraint.activate(regularConstraints)
        }
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        // 输入框随可用高度收放：圆角不超过半高，矮时只显示一行
        let h = inputBox.bounds.height
        if h > 0 {
            inputBox.layer.cornerRadius = min(19, h / 2)
            let lines = h >= 40 ? 2 : 1
            if inputLabel.numberOfLines != lines { inputLabel.numberOfLines = lines }
        }
    }

    func refreshSettings() {
        let delay = TimeInterval(SharedSettings.shared.longPressDelayMs) / 1000.0
        srcLongPress.minimumPressDuration = delay
        dstLongPress.minimumPressDuration = delay
    }

    // MARK: 开关与文本拦截（对齐安卓 TextInterceptor）

    func activate() {
        isActive = true
        refreshSettings()
        srcCode = SharedSettings.shared.translateSourceLang
        dstCode = SharedSettings.shared.translateTargetLang
        lastVia = nil
        // 设置里去掉了正在用的语言：换成列表里的另一种
        let codes = Self.languages.map(\.code)
        if !codes.contains(srcCode), let c = codes.first(where: { $0 != dstCode }) { srcCode = c }
        if !codes.contains(dstCode), let c = codes.first(where: { $0 != srcCode }) { dstCode = c }
        resetBuffer(commitExisting: false)
        refreshLangLabels()
        updateInputDisplay()
    }

    func deactivate(commitExisting: Bool) {
        isActive = false
        debounceTimer?.invalidate()
        debounceTimer = nil
        currentTask?.cancel()
        currentTask = nil
        if commitExisting && !lastInsertedTranslation.isEmpty {
            delegate?.translatePanelDidCommitTranslation(self)
        }
        sourceBuffer = ""
        composingText = ""
        lastInsertedTranslation = ""
        translatedForSource = ""
        statusHint = nil
        updateInputDisplay()
    }

    func onCommitText(_ text: String) {
        guard isActive, !text.isEmpty else { return }
        sourceBuffer.append(text)
        composingText = ""
        statusHint = nil
        updateInputDisplay()
        scheduleTranslate()
    }

    func onComposingText(_ preedit: String) {
        guard isActive else { return }
        composingText = preedit
        updateInputDisplay()
    }

    /// 返回 true 表示本次退格已被翻译框消费
    func onBackspace() -> Bool {
        guard isActive else { return false }
        if sourceBuffer.isEmpty {
            if !lastInsertedTranslation.isEmpty {
                debounceTimer?.invalidate()
                currentTask?.cancel()
                lastInsertedTranslation = ""
                translatedForSource = ""
                delegate?.translatePanel(self, didUpdateTranslationMarkedText: "")
                return true
            }
            return false
        }
        sourceBuffer.removeLast()
        statusHint = nil
        updateInputDisplay()
        scheduleTranslate()
        return true
    }

    /// 退格左滑期间逐步删字（暂缓网络请求，松手时由 `finishBackspaceSwipe` 触发重译或清空）
    func popLastSourceCharacter() -> Character? {
        guard isActive, !sourceBuffer.isEmpty else { return nil }
        let ch = sourceBuffer.removeLast()
        statusHint = nil
        updateInputDisplay()
        return ch
    }

    /// 退格左滑未松手右滑还原字符
    func appendRestoredSourceCharacter(_ ch: Character) {
        guard isActive else { return }
        sourceBuffer.append(ch)
        statusHint = nil
        updateInputDisplay()
    }

    /// 退格左滑结束后触发重新翻译或移除空译文
    func finishBackspaceSwipe() {
        guard isActive else { return }
        scheduleTranslate()
    }

    /// 清空当前翻译原文与宿主中尚未定稿的译文（对应退格上滑与输入框清空按钮）
    func clearAllContent() {
        guard isActive else { return }
        debounceTimer?.invalidate()
        debounceTimer = nil
        currentTask?.cancel()
        currentTask = nil
        let hadTranslation = !lastInsertedTranslation.isEmpty
        sourceBuffer = ""
        composingText = ""
        lastInsertedTranslation = ""
        translatedForSource = ""
        statusHint = nil
        updateInputDisplay()
        if hadTranslation {
            delegate?.translatePanel(self, didUpdateTranslationMarkedText: "")
        }
    }

    /// 宿主应用或用户外部结束了未定稿译文（发送消息、点击别处等），重置当前句状态准备下一句
    func handleExternalEditorChange() {
        guard isActive else { return }
        debounceTimer?.invalidate()
        debounceTimer = nil
        currentTask?.cancel()
        currentTask = nil
        sourceBuffer = ""
        composingText = ""
        lastInsertedTranslation = ""
        translatedForSource = ""
        statusHint = nil
        updateInputDisplay()
    }

    /// 返回 true 表示本次回车已被翻译框消费（定稿译文并开始新一句）
    func onReturn() -> Bool {
        guard isActive, !sourceBuffer.isEmpty else { return false }
        let query = sourceBuffer
        sourceBuffer = ""
        composingText = ""
        statusHint = nil
        updateInputDisplay()
        debounceTimer?.invalidate()
        currentTask?.cancel()

        if query == translatedForSource && !lastInsertedTranslation.isEmpty {
            lastInsertedTranslation = ""
            translatedForSource = ""
            delegate?.translatePanelDidCommitTranslation(self)
        } else if hasFullAccess {
            requestTranslation(query: query, sl: srcCode, tl: dstCode, commitImmediately: true)
        } else {
            delegate?.translatePanel(self, didUpdateTranslationMarkedText: query)
            delegate?.translatePanelDidCommitTranslation(self)
        }
        return true
    }

    func resetBuffer(commitExisting: Bool) {
        debounceTimer?.invalidate()
        currentTask?.cancel()
        if commitExisting && !lastInsertedTranslation.isEmpty {
            delegate?.translatePanelDidCommitTranslation(self)
        }
        sourceBuffer = ""
        composingText = ""
        lastInsertedTranslation = ""
        translatedForSource = ""
        statusHint = nil
        updateInputDisplay()
    }

    /// 从竖向语言选择栏选中某项（若与对侧语言相同则自动互换，对齐安卓 `InlineTools.kt:179-184`）
    func selectLanguage(at index: Int, isSource: Bool) {
        guard index >= 0 && index < Self.languages.count else { return }
        let picked = Self.languages[index].code
        if isSource {
            if picked == dstCode {
                swap(&srcCode, &dstCode)
            } else {
                srcCode = picked
            }
        } else {
            if picked == srcCode {
                swap(&srcCode, &dstCode)
            } else {
                dstCode = picked
            }
        }
        saveLangsAndRetranslate()
    }

    // MARK: 翻译请求

    private func scheduleTranslate() {
        debounceTimer?.invalidate()
        currentTask?.cancel()
        if statusHint != nil {
            statusHint = nil
            updateInputDisplay()
        }
        let q = sourceBuffer
        if q.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            if !lastInsertedTranslation.isEmpty {
                lastInsertedTranslation = ""
                translatedForSource = ""
                delegate?.translatePanel(self, didUpdateTranslationMarkedText: "")
            }
            return
        }
        guard hasFullAccess else {
            statusHint = "需开启「允许完全访问」以使用在线翻译"
            updateInputDisplay()
            return
        }
        let sl = srcCode
        let tl = dstCode
        debounceTimer = Timer.scheduledTimer(withTimeInterval: Translator.shared.pause, repeats: false) { [weak self] _ in
            self?.requestTranslation(query: q, sl: sl, tl: tl, commitImmediately: false)
        }
    }

    private func requestTranslation(query: String, sl: String, tl: String, commitImmediately: Bool) {
        currentTask = Task { @MainActor [weak self] in
            let result = await Translator.shared.run(query, from: sl, to: tl)
            guard !Task.isCancelled, let self else { return }
            switch result {
            case .ok(let text, let via):
                self.lastVia = via
                self.showTranslation(text, for: query, commitImmediately: commitImmediately)
            case .failed(let error):
                guard self.stillWanted(query, commitImmediately) else { return }
                self.statusHint = error.needsSetup ? error.message + "，去 Ifboard 设置的「翻译」里填" : error.message
                self.updateInputDisplay()
            case nil:
                break
            }
        }
    }

    /// 等结果的时候又接着打了字，旧的那句就不要了
    private func stillWanted(_ query: String, _ commitImmediately: Bool) -> Bool {
        commitImmediately || (isActive && sourceBuffer == query)
    }

    private func showTranslation(_ text: String, for query: String, commitImmediately: Bool) {
        guard stillWanted(query, commitImmediately) else { return }
        lastInsertedTranslation = text
        translatedForSource = query
        statusHint = nil
        updateInputDisplay()
        delegate?.translatePanel(self, didUpdateTranslationMarkedText: text)
        if commitImmediately {
            lastInsertedTranslation = ""
            translatedForSource = ""
            delegate?.translatePanelDidCommitTranslation(self)
        }
    }

    // MARK: 按钮动作与主题

    @objc private func handleCloseTap() {
        delegate?.translatePanelDidTriggerHaptic(self)
        delegate?.translatePanelDidRequestClose(self)
    }

    @objc private func handleSrcTap() {
        delegate?.translatePanelDidTriggerHaptic(self)
        srcCode = nextLang(after: srcCode, avoid: dstCode)
        saveLangsAndRetranslate()
    }

    @objc private func handleDstTap() {
        delegate?.translatePanelDidTriggerHaptic(self)
        dstCode = nextLang(after: dstCode, avoid: srcCode)
        saveLangsAndRetranslate()
    }

    @objc private func handleSwapTap() {
        delegate?.translatePanelDidTriggerHaptic(self)
        swap(&srcCode, &dstCode)
        saveLangsAndRetranslate()
    }

    @objc private func handleClearTap() {
        delegate?.translatePanelDidTriggerHaptic(self)
        clearAllContent()
    }

    @objc private func handleSrcLongPress(_ gesture: UILongPressGestureRecognizer) {
        let frameInPanel = srcButton.superview?.convert(srcButton.frame, to: self) ?? srcButton.frame
        delegate?.translatePanel(self, langButtonLongPressGesture: gesture, isSource: true, anchorFrameInPanel: frameInPanel)
    }

    @objc private func handleDstLongPress(_ gesture: UILongPressGestureRecognizer) {
        let frameInPanel = dstButton.superview?.convert(dstButton.frame, to: self) ?? dstButton.frame
        delegate?.translatePanel(self, langButtonLongPressGesture: gesture, isSource: false, anchorFrameInPanel: frameInPanel)
    }

    private func nextLang(after current: String, avoid other: String) -> String {
        let langs = Self.languages
        let idx = langs.firstIndex(where: { $0.code == current }) ?? 0
        var next = langs[(idx + 1) % langs.count].code
        if next == other {
            let idx2 = langs.firstIndex(where: { $0.code == next }) ?? 0
            next = langs[(idx2 + 1) % langs.count].code
        }
        return next
    }

    private func saveLangsAndRetranslate() {
        SharedSettings.shared.translateSourceLang = srcCode
        SharedSettings.shared.translateTargetLang = dstCode
        refreshLangLabels()
        scheduleTranslate()
    }

    private func langName(_ code: String) -> String {
        TranslateLang.all.first(where: { $0.code == code })?.name ?? code
    }

    private func refreshLangLabels() {
        let theme = KeyStyle.theme(isDark)
        for (btn, title) in [(srcButton, langName(srcCode)), (dstButton, langName(dstCode))] {
            var cfg = btn.configuration ?? UIButton.Configuration.plain()
            var attrs = AttributeContainer()
            attrs.uiKit.font = GboardFont.font(ofSize: 14, weight: .medium)
            attrs.uiKit.foregroundColor = theme.genericActiveForeground
            cfg.attributedTitle = AttributedString(title, attributes: attrs)
            btn.configuration = cfg
        }
    }

    private func updateInputDisplay() {
        let theme = KeyStyle.theme(isDark)
        // 设置里可以关掉；关掉后不留空位
        let showScheme = SharedSettings.shared.translateShowScheme
        schemeLabel.isHidden = !showScheme
        schemeWidth?.constant = showScheme ? 74 : 0
        schemeLabel.text = hasFullAccess ? (lastVia ?? Translator.shared.plan) : "未联网"
        schemeLabel.accessibilityLabel = "现在用的方案：\(schemeLabel.text ?? "")"
        schemeLabel.textColor = theme.candidateComment
        schemeLabel.backgroundColor = theme.candidateComment.withAlphaComponent(0.12)
        let combined = sourceBuffer + composingText
        let showClear = !combined.isEmpty
        clearButton.isHidden = !showClear
        inputLabelTrailingToBox?.isActive = !showClear
        inputLabelTrailingToClear?.isActive = showClear

        if !combined.isEmpty, let statusHint, composingText.isEmpty {
            // 没翻出来：在原文后面写上原因。标签从开头省略，原因总能看见
            let t = NSMutableAttributedString(string: combined + "　", attributes: [.foregroundColor: theme.keyText])
            t.append(NSAttributedString(string: statusHint, attributes: [.foregroundColor: theme.candidateComment]))
            inputLabel.attributedText = t
        } else if !combined.isEmpty {
            inputLabel.text = combined
            inputLabel.textColor = theme.keyText
        } else if let statusHint {
            inputLabel.text = statusHint
            inputLabel.textColor = theme.candidateComment
        } else if !hasFullAccess {
            inputLabel.text = "需开启「允许完全访问」以使用在线翻译"
            inputLabel.textColor = theme.candidateComment
        } else {
            inputLabel.text = "在这里输入要翻译的内容"
            inputLabel.textColor = theme.candidateComment
        }
    }

    func refreshTheme() {
        applyTheme()
    }

    private func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        backButton.setImage(MaterialIcons.image(.arrowBack, size: 20, color: theme.keyText), for: .normal)
        swapButton.setImage(MaterialIcons.image(.swapHoriz, size: 20, color: theme.keyText), for: .normal)
        clearButton.setImage(MaterialIcons.image(.close, size: 16, color: theme.candidateComment), for: .normal)
        srcButton.backgroundColor = theme.genericActiveBackground
        dstButton.backgroundColor = theme.genericActiveBackground
        inputBox.backgroundColor = theme.keyBackground
        inputBox.layer.borderColor = theme.genericActiveBackground.withAlphaComponent(0.75).cgColor
        refreshLangLabels()
        updateInputDisplay()
    }
}
