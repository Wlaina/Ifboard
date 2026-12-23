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
/// - 9 种语言（中/英/日/韩/法/德/西/俄/匈），点击语言胶囊轮切，长按弹出竖向语言选择栏并支持不抬指上下滑选或抬手点选，点 `⇄` 互换；
/// - 拦截键入的原文，350ms 防抖异步请求 Google Translate 公共接口，实时以 `markedText` 写入宿主输入框，回车或关闭时定稿；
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

    struct Lang: Equatable {
        let code: String
        let name: String
    }

    static let languages: [Lang] = [
        Lang(code: "zh-CN", name: "中文"),
        Lang(code: "en", name: "英语"),
        Lang(code: "ja", name: "日语"),
        Lang(code: "ko", name: "韩语"),
        Lang(code: "fr", name: "法语"),
        Lang(code: "de", name: "德语"),
        Lang(code: "es", name: "西班牙语"),
        Lang(code: "ru", name: "俄语"),
        Lang(code: "hu", name: "匈牙利语"),
    ]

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
    private var currentTask: URLSessionDataTask?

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
    private var lastUsedMicrosoft: Bool?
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

        let width = schemeLabel.widthAnchor.constraint(equalToConstant: 60)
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
        lastUsedMicrosoft = nil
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
        debounceTimer = Timer.scheduledTimer(withTimeInterval: 0.35, repeats: false) { [weak self] _ in
            self?.requestTranslation(query: q, sl: sl, tl: tl, commitImmediately: false)
        }
    }

    /// 谷歌连不上时先歇几分钟，直接用微软，免得每句话都白等
    private static var googleRetryAt = Date.distantPast
    private static let googlePause: TimeInterval = 5 * 60
    private static let googlePatience: TimeInterval = 1.8

    private func requestTranslation(query: String, sl: String, tl: String, commitImmediately: Bool) {
        if Date() >= Self.googleRetryAt, let req = Self.googleRequest(query, sl: sl, tl: tl) {
            send(req, parse: Self.parseGoogleTranslateJSON) { [weak self] text in
                guard let self else { return }
                if let text {
                    self.lastUsedMicrosoft = false
                    self.showTranslation(text, for: query, commitImmediately: commitImmediately)
                } else {
                    Self.googleRetryAt = Date().addingTimeInterval(Self.googlePause)
                    self.requestMicrosoft(query, sl: sl, tl: tl, commitImmediately: commitImmediately)
                }
            }
        } else {
            requestMicrosoft(query, sl: sl, tl: tl, commitImmediately: commitImmediately)
        }
    }

    private func requestMicrosoft(_ query: String, sl: String, tl: String, commitImmediately: Bool) {
        guard stillWanted(query, commitImmediately), let req = Self.microsoftRequest(query, sl: sl, tl: tl) else { return }
        send(req, parse: Self.parseMicrosoftTranslateJSON) { [weak self] text in
            guard let self else { return }
            if let text {
                self.lastUsedMicrosoft = true
                self.showTranslation(text, for: query, commitImmediately: commitImmediately)
            } else {
                Self.googleRetryAt = .distantPast // 多半是整个断网了，网一好就该马上能用
                guard self.stillWanted(query, commitImmediately) else { return }
                self.statusHint = "翻译请求失败，请检查网络"
                self.updateInputDisplay()
            }
        }
    }

    /// 完成回调在主线程；被新的输入取消时不回调
    private func send(_ req: URLRequest, parse: @escaping (Data) -> String?, done: @escaping (String?) -> Void) {
        let task = URLSession.shared.dataTask(with: req) { data, _, error in
            if (error as NSError?)?.code == NSURLErrorCancelled { return }
            let text = data.flatMap(parse)
            DispatchQueue.main.async { done(text) }
        }
        currentTask = task
        task.resume()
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

    private static func googleRequest(_ query: String, sl: String, tl: String) -> URLRequest? {
        var comps = URLComponents(string: "https://translate.googleapis.com/translate_a/single")
        comps?.queryItems = [
            URLQueryItem(name: "client", value: "gtx"),
            URLQueryItem(name: "dt", value: "t"),
            URLQueryItem(name: "sl", value: sl),
            URLQueryItem(name: "tl", value: tl),
            URLQueryItem(name: "q", value: query),
        ]
        guard let url = comps?.url else { return nil }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: googlePatience)
        req.setValue("Mozilla/5.0", forHTTPHeaderField: "User-Agent")
        return req
    }

    /// 微软网页翻译的公开接口，不用密钥
    private static func microsoftRequest(_ query: String, sl: String, tl: String) -> URLRequest? {
        func code(_ c: String) -> String { c == "zh-CN" ? "zh-Hans" : c == "zh-TW" ? "zh-Hant" : c }
        var comps = URLComponents(string: "https://edge.microsoft.com/translate/translatetext")
        comps?.queryItems = [
            URLQueryItem(name: "from", value: code(sl)),
            URLQueryItem(name: "to", value: code(tl)),
            URLQueryItem(name: "isEnterpriseClient", value: "false"),
        ]
        guard let url = comps?.url, let body = try? JSONSerialization.data(withJSONObject: [query]) else { return nil }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 6.0)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = body
        return req
    }

    static func parseMicrosoftTranslateJSON(_ data: Data) -> String? {
        let root = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]]
        let text = (root?.first?["translations"] as? [[String: Any]])?.first?["text"] as? String
        return text?.isEmpty == false ? text : nil
    }

    static func parseGoogleTranslateJSON(_ data: Data) -> String? {
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [Any],
              let segments = root.first as? [Any] else {
            return nil
        }
        var out = ""
        for seg in segments {
            if let arr = seg as? [Any], let piece = arr.first as? String {
                out.append(piece)
            }
        }
        return out.isEmpty ? nil : out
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
        Self.languages.first(where: { $0.code == code })?.name ?? code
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
        let microsoft = lastUsedMicrosoft ?? (Date() < Self.googleRetryAt)
        // 设置里可以关掉；关掉后不留空位
        let showScheme = SharedSettings.shared.translateShowScheme
        schemeLabel.isHidden = !showScheme
        schemeWidth?.constant = showScheme ? 60 : 0
        schemeLabel.text = !hasFullAccess ? "未联网" : microsoft ? "微软翻译" : "谷歌翻译"
        schemeLabel.accessibilityLabel = "现在用的方案：\(schemeLabel.text ?? "")"
        schemeLabel.textColor = theme.candidateComment
        schemeLabel.backgroundColor = theme.candidateComment.withAlphaComponent(0.12)
        let combined = sourceBuffer + composingText
        let showClear = !combined.isEmpty
        clearButton.isHidden = !showClear
        inputLabelTrailingToBox?.isActive = !showClear
        inputLabelTrailingToClear?.isActive = showClear

        if !combined.isEmpty {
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
