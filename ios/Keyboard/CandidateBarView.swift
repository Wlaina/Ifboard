import CoreText
import UIKit

enum ToolbarAction: Equatable {
    case translate
    case undo
    case redo
    case clipboard
    case emoji
    case settings
}

/// 候选栏与展开网格统一展示的候选词模型（支持 Rime 原生候选、个人补全词条、中文滑行备选词与邻键纠错词条）
struct CandidateDisplayItem: Equatable {
    enum Source: Equatable {
        case rime(UInt)
        case manualCompletion
        case emailSuffix(replaceLength: Int, replacement: String)
        case glideAlternate(code: String)
        case typoCorrection(code: String)
    }

    let text: String
    let comment: String?
    let source: Source

    init(text: String, comment: String? = nil, source: Source) {
        self.text = text
        self.comment = comment
        self.source = source
    }

    init(rimeItem: RimeCandidateItem) {
        self.text = rimeItem.text
        if let c = rimeItem.comment, !Self.showPinyinComment, Self.looksLikePinyin(c) {
            self.comment = nil
        } else {
            self.comment = rimeItem.comment
        }
        self.source = .rime(rimeItem.index)
    }

    /// 设置「候选词后面显示拼音」，键盘套用设置时更新
    static var showPinyinComment = false

    private static let pinyinChars = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüêńňǹḿ'’ ")

    /// 纯拼音的注释（yi yang、~ang、nǐ hǎo）；错音提示等别的注释不算
    static func looksLikePinyin(_ comment: String) -> Bool {
        var s = Substring(comment.trimmingCharacters(in: .whitespaces))
        if s.hasPrefix("~") { s = s.dropFirst() }
        return !s.isEmpty && s.allSatisfy { pinyinChars.contains($0) }
    }
}

protocol CandidateBarViewDelegate: AnyObject {
    func candidateBar(_ bar: CandidateBarView, didSelectCandidate item: CandidateDisplayItem)
    func candidateBar(_ bar: CandidateBarView, didLongPressCandidate item: CandidateDisplayItem)
    func candidateBar(_ bar: CandidateBarView, didSelectEnglishSuggestion item: EnglishSuggestionItem)
    func candidateBarDidToggleExpand(_ bar: CandidateBarView)
    /// 在候选词那一行上下滑（down 为往下）
    func candidateBar(_ bar: CandidateBarView, didPull down: Bool)
    /// 在空闲工具栏、联想条、面板标题栏上往下滑；只有「往下滑」设为收起键盘时才处理
    func candidateBarDidSwipeDownOnIdleArea(_ bar: CandidateBarView)
    func candidateBarDidTapModeSwitch(_ bar: CandidateBarView)
    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView)
    func candidateBarNeedsMoreCandidates(_ bar: CandidateBarView)
    func candidateBarDidToggleStatusPanel(_ bar: CandidateBarView)
    func candidateBar(_ bar: CandidateBarView, didTapToolbarAction action: ToolbarAction)
    func candidateBar(_ bar: CandidateBarView, undoLongPressGesture gesture: UILongPressGestureRecognizer, anchorFrameInBar: CGRect)
    func candidateBar(_ bar: CandidateBarView, didTapClipboardSuggestion text: String)
    func candidateBarDidLongPressClipboardSuggestion(_ bar: CandidateBarView)
    func candidateBarDidTapDismissKeyboard(_ bar: CandidateBarView)
    func candidateBar(_ bar: CandidateBarView, didTapPasswordDigit digit: String)
    func candidateBarDidCollapsePasswordNumberRow(_ bar: CandidateBarView)
    func candidateBarDidRequestShowPasswordNumberRow(_ bar: CandidateBarView)
    func candidateBarDidTapExtendedBack(_ bar: CandidateBarView)
    func candidateBar(_ bar: CandidateBarView, didSelectPickerTab index: Int)
}

/// 键盘顶部栏（40pt 高，对齐安卓 KawaiiBarComponent / IdleUi / ButtonsBarUi / ClipboardSuggestionUi / NumberRow / TitleUi / PickerTabsUi）：
/// - 扩展面板顶栏态：表情面板显示 `←` + 分类标签（`PickerTabsUi`）；文本编辑面板显示 `← 文本编辑` + 剪贴板快捷按钮（`TitleUi`）；
/// - 候选非空时：横向滚动候选词（带宽度缓存与增量分页插入）+ 右侧 `expand_more` 按钮（150ms 旋转 0°↔180°，支持下滑收起键盘）；
/// - 密码框快捷数字行：显示 `1`~`0` 数字按钮 + 收起按钮，支持右滑收起与收起键左滑唤出；
/// - 剪贴板快捷粘贴条：新复制文本 60 秒内居中显示一键粘贴胶囊，点按粘贴、长按进剪贴板面板；
/// - 空闲工具栏：最左九宫格↔`×`，中间 5 键（翻译 / 撤销[长按弹撤销·重做] / 剪贴板 / 表情 / 设置），最右收起键盘（支持下滑收起与密码框左滑唤出数字行）。
final class CandidateBarView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    enum ExtendedBarMode: Equatable {
        case none
        case pickerTabs([PickerTabDescriptor])
        case titleBar(title: String, showClipboard: Bool)
    }

    /// 候选栏内容（图标、候选文字、底圆）的垂直中线（距栏顶，栏高 40pt）。
    /// 系统通常在键盘视图上方另画约 16pt 玻璃「顶冠」（键盘看不到它）：有顶冠时「顶冠 + 栏 + 留白」共 58pt，
    /// 视觉正中在栏内约 13pt；没有顶冠时正中在约 21pt。取 17pt：两种状态各偏约 4pt，
    /// 没顶冠时图标（约 22pt）顶端仍离玻璃边缘约 6pt（圆角处也不会被切），任何情况下都完整可见。
    static let visualCenterY: CGFloat = 17

    weak var delegate: CandidateBarViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    var isAsciiMode: Bool = false {
        didSet { updateModeButtonTitle() }
    }

    var isExpanded: Bool = false {
        didSet {
            guard oldValue != isExpanded else { return }
            updateExpandButtonRotation(animated: !expandButton.isHidden && !disableAnimation)
        }
    }

    var isStatusPanelOpen: Bool = false {
        didSet {
            guard oldValue != isStatusPanelOpen else { return }
            if isStatusPanelOpen {
                clearClipboardSuggestion()
            }
            updateMenuIcon()
            updateVisibility(animated: !disableAnimation)
        }
    }

    var isClipboardPanelOpen: Bool = false {
        didSet {
            guard oldValue != isClipboardPanelOpen else { return }
            updateMenuIcon()
            updateVisibility(animated: !disableAnimation)
        }
    }

    var isTranslatePanelOpen: Bool = false {
        didSet {
            guard oldValue != isTranslatePanelOpen else { return }
            updateTranslateActiveAppearance()
        }
    }

    private(set) var extendedBarMode: ExtendedBarMode = .none

    private var isAnyOverlayPanelOpen: Bool {
        isStatusPanelOpen || isClipboardPanelOpen || extendedBarMode != .none
    }

    /// 第一排要不要拉宽填满；`fillSpan` 是展开候选时每行放几个，每个词至少占这么一格
    var fill: CandidateFill = .auto {
        didSet { if oldValue != fill { collectionView.collectionViewLayout.invalidateLayout() } }
    }
    var fillSpan = 6 {
        didSet { if oldValue != fillSpan { collectionView.collectionViewLayout.invalidateLayout() } }
    }

    var expandToolbar: Bool = true {
        didSet {
            guard oldValue != expandToolbar else { return }
            updateIdleCenterVisibility()
        }
    }

    /// 剪贴板功能关闭时隐藏工具栏和标题栏上的剪贴板图标
    var showClipboardButton: Bool = true {
        didSet {
            guard oldValue != showClipboardButton else { return }
            clipboardButton.isHidden = !showClipboardButton
            if case .titleBar(_, let showClip) = extendedBarMode {
                titleClipboardButton.isHidden = !(showClip && showClipboardButton)
            }
        }
    }

    var showPasswordNumberRow: Bool = false {
        didSet {
            guard oldValue != showPasswordNumberRow else { return }
            updateVisibility(animated: !disableAnimation)
        }
    }

    var disableAnimation: Bool = false

    /// 发现未跳过的新版本时，在左上角菜单图标右上角显示红点（对齐 #10–#12）
    var hasUpdateBadge: Bool = false {
        didSet {
            guard oldValue != hasUpdateBadge else { return }
            updateMenuBadgeVisibility()
        }
    }

    private var candidates: [CandidateDisplayItem] = []
    private var cachedCandidateWidths: [CGFloat] = []
    private var hasMoreCandidates: Bool = false
    private var pendingMoreRequest: Bool = false
    private var wasShowingCandidates: Bool = false
    private var currentTheme: IfboardTheme = KeyStyle.theme(false)
    private var lastLayoutWidth: CGFloat = 0
    private var toastTimer: Timer?
    private var persistentStatusText: String?

    // 滑行输入实时预览 / 英文滑行备选替换条（对齐安卓 KawaiiBarComponent.glidePreviewBar）
    private let glidePreviewBar = UIScrollView()
    private let glidePreviewStack = UIStackView()
    private var glidePreviewWords: [String] = []
    private var glideAlternateHandler: ((String) -> Void)?
    private var isShowingGlideBar: Bool { !glidePreviewWords.isEmpty }

    // 英文模式 3 槽位原生联想条（左原样词 / 中最可能 / 右次优）
    private let englishSuggestionBar = UIView()
    private let englishSuggestionStack = UIStackView()
    private var englishSuggestionButtons: [EnglishSuggestionSlotButton] = []
    private var englishSuggestions: [EnglishSuggestionItem] = []
    var isShowingEnglishSuggestions: Bool { !englishSuggestions.isEmpty && !englishSuggestionBar.isHidden }

    // 剪贴板快捷粘贴条状态
    private var clipboardSuggestionText: String?
    private var clipboardSuggestionTimer: Timer?

    // 候选态视图
    private let collectionView: CandidateTapCollectionView
    private let expandButton = ToolCircleButton()
    private let modeButton = UIButton(type: .system)

    // 空闲工具栏视图（对齐 IdleUi + ButtonsBarUi + ClipboardSuggestionUi）
    private let idleBarView = UIView()
    private let menuButton = ToolCircleButton()
    private let menuUpdateDot = UIView()
    private let dismissButton = ToolCircleButton()
    private let buttonsStack = UIStackView()
    private let translateButton = ToolCircleButton()
    private let undoButton = ToolCircleButton()
    private let clipboardButton = ToolCircleButton()
    private let emojiButton = ToolCircleButton()
    private let settingsButton = ToolCircleButton()
    private let statusLabel = UILabel()

    // 剪贴板快捷粘贴胶囊
    private let clipSuggestionButton = UIControl()
    private let clipSuggestionIcon = UIImageView()
    private let clipSuggestionLabel = UILabel()

    // 密码框快捷数字行视图（对齐 IdleUi.NumberRow）
    private let passwordNumberRow = UIView()
    private let passwordDigitsStack = UIStackView()
    private let passwordCollapseButton = ToolCircleButton()
    private var passwordDigitButtons: [UIButton] = []

    // 扩展面板顶栏：PickerTabsUi（← + 分类图标/标签）
    private let pickerTabsBar = UIView()
    private let pickerBackButton = ToolCircleButton()
    private let pickerTabsStack = UIStackView()
    private var pickerTabButtons: [PickerTabButton] = []
    private var activePickerTabIndex: Int = 0

    // 扩展面板顶栏：TitleUi（← + 标题 + 右侧剪贴板）
    private let titleBar = UIView()
    private var titleBarLeft: [NSLayoutConstraint] = []
    private var titleBarRight: [NSLayoutConstraint] = []

    /// 面板返回键放在右边
    var backOnRight = false {
        didSet {
            guard oldValue != backOnRight else { return }
            NSLayoutConstraint.deactivate(backOnRight ? titleBarLeft : titleBarRight)
            NSLayoutConstraint.activate(backOnRight ? titleBarRight : titleBarLeft)
        }
    }
    private let titleBackButton = ToolCircleButton()
    private let titleLabel = UILabel()
    private let titleClipboardButton = ToolCircleButton()

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.scrollDirection = .horizontal
        layout.minimumInteritemSpacing = 0
        layout.minimumLineSpacing = 0
        layout.sectionInset = UIEdgeInsets(top: 0, left: 4, bottom: 0, right: 4)
        collectionView = CandidateTapCollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear

        setupCandidateViews()
        setupEnglishSuggestionBar()
        setupIdleBarViews()
        setupPasswordNumberRow()
        setupPickerTabsBar()
        setupTitleBar()
        setupGlidePreviewBar()
        // 候选栏没有候选时，空闲工具栏 / 联想条 / 面板标题栏 / 表情分类顶栏也要能下滑收键盘（「收起键盘」模式）
        for host in [idleBarView, englishSuggestionBar, titleBar, pickerTabsBar] {
            installIdleSwipeDown(on: host)
        }
        applyTheme()
        updateVisibility(animated: false)
    }

    /// 给一块非候选区域挂上「下滑」手势。
    /// 取消保护：手势一旦认出下滑，落在栏里按钮上的那次触摸按取消处理（`cancelsTouchesInView`），
    /// 所以收起键盘的同时不会顺带点中翻译 / 表情 / 联想词等按钮。
    private func installIdleSwipeDown(on host: UIView) {
        let swipe = UISwipeGestureRecognizer(target: self, action: #selector(handleIdleSwipeDown))
        swipe.direction = .down
        swipe.cancelsTouchesInView = true
        swipe.delaysTouchesBegan = false
        swipe.delaysTouchesEnded = false
        host.addGestureRecognizer(swipe)
    }

    @objc private func handleIdleSwipeDown() {
        delegate?.candidateBarDidSwipeDownOnIdleArea(self)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        if abs(bounds.width - lastLayoutWidth) > 0.5 {
            lastLayoutWidth = bounds.width
            collectionView.collectionViewLayout.invalidateLayout()
        }
    }

    private func setupCandidateViews() {
        collectionView.backgroundColor = .clear
        collectionView.showsHorizontalScrollIndicator = false
        collectionView.alwaysBounceHorizontal = false
        collectionView.delaysContentTouches = false
        collectionView.allowsSelection = false
        collectionView.dataSource = self
        collectionView.delegate = self
        collectionView.register(CandidateBarCell.self, forCellWithReuseIdentifier: CandidateBarCell.reuseID)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        collectionView.itemAtIndex = { [weak self] index in
            guard let self, index >= 0, index < self.candidates.count else { return nil }
            return self.candidates[index]
        }
        collectionView.onSelectItem = { [weak self] item in
            guard let self else { return }
            self.delegate?.candidateBar(self, didSelectCandidate: item)
        }
        collectionView.onFlushDeferredRefresh = { [weak self] deferred in
            guard let self else { return }
            self.applyCandidateUpdate(deferred.items, hasMore: deferred.hasMore, resetScroll: deferred.resetScroll)
        }
        let candLongPress = UILongPressGestureRecognizer(target: self, action: #selector(handleCandidateLongPress(_:)))
        candLongPress.minimumPressDuration = 0.42
        candLongPress.delaysTouchesBegan = false
        candLongPress.delaysTouchesEnded = false
        collectionView.addGestureRecognizer(candLongPress)
        addSubview(collectionView)

        expandButton.translatesAutoresizingMaskIntoConstraints = false
        expandButton.addTarget(self, action: #selector(handleExpandTap), for: .touchUpInside)
        for direction in [UISwipeGestureRecognizer.Direction.down, .up] {
            for target in [collectionView, expandButton] as [UIView] {
                let pull = UISwipeGestureRecognizer(target: self, action: #selector(handleCandidatePull(_:)))
                pull.direction = direction
                pull.delaysTouchesBegan = false
                pull.delaysTouchesEnded = false
                target.addGestureRecognizer(pull)
            }
        }
        addSubview(expandButton)

        // 保留隐藏的 modeButton 兼容旧代理签名
        modeButton.translatesAutoresizingMaskIntoConstraints = false
        modeButton.isHidden = true
        modeButton.addTarget(self, action: #selector(handleModeTap), for: .touchUpInside)
        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleModeLongPress(_:)))
        longPress.minimumPressDuration = 0.45
        modeButton.addGestureRecognizer(longPress)
        addSubview(modeButton)

        NSLayoutConstraint.activate([
            expandButton.trailingAnchor.constraint(equalTo: trailingAnchor),
            expandButton.topAnchor.constraint(equalTo: topAnchor),
            expandButton.bottomAnchor.constraint(equalTo: bottomAnchor),
            expandButton.widthAnchor.constraint(equalToConstant: 40),

            collectionView.leadingAnchor.constraint(equalTo: leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: expandButton.leadingAnchor),
            collectionView.topAnchor.constraint(equalTo: topAnchor),
            collectionView.bottomAnchor.constraint(equalTo: bottomAnchor),

            modeButton.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 8),
            modeButton.centerYAnchor.constraint(equalTo: centerYAnchor),
            modeButton.heightAnchor.constraint(equalToConstant: 24),
            modeButton.widthAnchor.constraint(greaterThanOrEqualToConstant: 40),
        ])

        updateModeButtonTitle()
        updateExpandButtonRotation(animated: false)
    }

    private func setupEnglishSuggestionBar() {
        englishSuggestionBar.backgroundColor = .clear
        englishSuggestionBar.isHidden = true
        englishSuggestionBar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(englishSuggestionBar)

        englishSuggestionStack.axis = .horizontal
        englishSuggestionStack.alignment = .fill
        englishSuggestionStack.distribution = .fillEqually
        englishSuggestionStack.spacing = 0
        englishSuggestionStack.translatesAutoresizingMaskIntoConstraints = false
        englishSuggestionBar.addSubview(englishSuggestionStack)

        englishSuggestionButtons = (0..<3).map { idx in
            let btn = EnglishSuggestionSlotButton(showTrailingDivider: idx < 2)
            btn.tag = idx
            btn.addTarget(self, action: #selector(handleEnglishSuggestionTap(_:)), for: .touchUpInside)
            englishSuggestionStack.addArrangedSubview(btn)
            return btn
        }

        NSLayoutConstraint.activate([
            englishSuggestionBar.leadingAnchor.constraint(equalTo: leadingAnchor),
            englishSuggestionBar.trailingAnchor.constraint(equalTo: trailingAnchor),
            englishSuggestionBar.topAnchor.constraint(equalTo: topAnchor),
            englishSuggestionBar.bottomAnchor.constraint(equalTo: bottomAnchor),

            englishSuggestionStack.leadingAnchor.constraint(equalTo: englishSuggestionBar.leadingAnchor, constant: 4),
            englishSuggestionStack.trailingAnchor.constraint(equalTo: englishSuggestionBar.trailingAnchor, constant: -4),
            englishSuggestionStack.topAnchor.constraint(equalTo: englishSuggestionBar.topAnchor),
            englishSuggestionStack.bottomAnchor.constraint(equalTo: englishSuggestionBar.bottomAnchor),
        ])
    }

    /// 更新英文模式 3 栏联想候选（空数组退回空闲快捷栏）
    func updateEnglishSuggestions(_ items: [EnglishSuggestionItem]) {
        if items.isEmpty && englishSuggestions.isEmpty {
            return
        }
        englishSuggestions = Array(items.prefix(3))
        applyEnglishSuggestionItems()
        updateVisibility(animated: false)
    }

    func clearEnglishSuggestions() {
        guard !englishSuggestions.isEmpty || !englishSuggestionBar.isHidden else { return }
        englishSuggestions = []
        applyEnglishSuggestionItems()
        updateVisibility(animated: false)
    }

    private func applyEnglishSuggestionItems() {
        for (idx, btn) in englishSuggestionButtons.enumerated() {
            if idx < englishSuggestions.count {
                let item = englishSuggestions[idx]
                // 仅在相邻右槽存在内容时显示分隔线（2 词时 0-1 显示分隔线，1-2 不显示多余竖线）
                let showDivider = idx < 2 && (idx + 1 < englishSuggestions.count)
                btn.configure(item: item, showDivider: showDivider, theme: currentTheme)
            } else {
                btn.configure(item: nil, showDivider: false, theme: currentTheme)
            }
        }
    }

    @objc private func handleEnglishSuggestionTap(_ sender: UIControl) {
        let idx = sender.tag
        guard idx >= 0 && idx < englishSuggestions.count else { return }
        delegate?.candidateBar(self, didSelectEnglishSuggestion: englishSuggestions[idx])
    }

    private func setupIdleBarViews() {
        idleBarView.backgroundColor = .clear
        idleBarView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(idleBarView)

        menuButton.translatesAutoresizingMaskIntoConstraints = false
        menuButton.accessibilityLabel = "功能面板"
        menuButton.addTarget(self, action: #selector(handleMenuTap), for: .touchUpInside)
        idleBarView.addSubview(menuButton)

        menuUpdateDot.backgroundColor = UIColor.systemRed
        menuUpdateDot.layer.cornerRadius = 3.5
        menuUpdateDot.isUserInteractionEnabled = false
        menuUpdateDot.isHidden = true
        menuUpdateDot.translatesAutoresizingMaskIntoConstraints = false
        menuButton.addSubview(menuUpdateDot)

        dismissButton.translatesAutoresizingMaskIntoConstraints = false
        dismissButton.accessibilityLabel = "收起键盘"
        dismissButton.addTarget(self, action: #selector(handleDismissTap), for: .touchUpInside)
        let dismissSwipeDown = UISwipeGestureRecognizer(target: self, action: #selector(handleDismissSwipeDown))
        dismissSwipeDown.direction = .down
        dismissButton.addGestureRecognizer(dismissSwipeDown)
        let dismissSwipeLeft = UISwipeGestureRecognizer(target: self, action: #selector(handleDismissSwipeLeft))
        dismissSwipeLeft.direction = .left
        dismissButton.addGestureRecognizer(dismissSwipeLeft)
        idleBarView.addSubview(dismissButton)

        buttonsStack.axis = .horizontal
        buttonsStack.alignment = .fill
        buttonsStack.distribution = .fillEqually
        buttonsStack.translatesAutoresizingMaskIntoConstraints = false
        idleBarView.addSubview(buttonsStack)

        let toolPairs: [(ToolCircleButton, String, Selector)] = [
            (translateButton, "翻译", #selector(handleTranslateTap)),
            (undoButton, "撤销", #selector(handleUndoTap)),
            (clipboardButton, "剪贴板", #selector(handleClipboardTap)),
            (emojiButton, "表情", #selector(handleEmojiTap)),
            (settingsButton, "设置", #selector(handleSettingsTap)),
        ]
        for (btn, label, action) in toolPairs {
            btn.accessibilityLabel = label
            btn.addTarget(self, action: action, for: .touchUpInside)
            buttonsStack.addArrangedSubview(btn)
        }

        // 对齐安卓 KawaiiBarComponent.kt:394-452：撤销按钮长按弹出 撤销 / 重做 横向气泡菜单
        let undoLongPress = UILongPressGestureRecognizer(target: self, action: #selector(handleUndoLongPress(_:)))
        undoLongPress.minimumPressDuration = 0.28
        undoButton.addGestureRecognizer(undoLongPress)

        // 剪贴板快捷粘贴胶囊（对齐 ClipboardSuggestionUi）
        clipSuggestionButton.isHidden = true
        clipSuggestionButton.layer.cornerRadius = 11
        clipSuggestionButton.clipsToBounds = true
        clipSuggestionButton.translatesAutoresizingMaskIntoConstraints = false
        clipSuggestionButton.addTarget(self, action: #selector(handleClipboardSuggestionTap), for: .touchUpInside)
        let clipLongPress = UILongPressGestureRecognizer(target: self, action: #selector(handleClipboardSuggestionLongPress(_:)))
        clipLongPress.minimumPressDuration = 0.4
        clipSuggestionButton.addGestureRecognizer(clipLongPress)
        idleBarView.addSubview(clipSuggestionButton)

        clipSuggestionIcon.contentMode = .center
        clipSuggestionIcon.isUserInteractionEnabled = false
        clipSuggestionIcon.translatesAutoresizingMaskIntoConstraints = false
        clipSuggestionButton.addSubview(clipSuggestionIcon)

        clipSuggestionLabel.font = GboardFont.font(ofSize: 13)
        clipSuggestionLabel.lineBreakMode = .byTruncatingTail
        clipSuggestionLabel.isUserInteractionEnabled = false
        clipSuggestionLabel.translatesAutoresizingMaskIntoConstraints = false
        clipSuggestionButton.addSubview(clipSuggestionLabel)

        statusLabel.translatesAutoresizingMaskIntoConstraints = false
        statusLabel.font = GboardFont.font(ofSize: 13)
        statusLabel.textAlignment = .center
        statusLabel.lineBreakMode = .byTruncatingTail
        statusLabel.isHidden = true
        idleBarView.addSubview(statusLabel)

        NSLayoutConstraint.activate([
            idleBarView.leadingAnchor.constraint(equalTo: leadingAnchor),
            idleBarView.trailingAnchor.constraint(equalTo: trailingAnchor),
            idleBarView.topAnchor.constraint(equalTo: topAnchor),
            idleBarView.bottomAnchor.constraint(equalTo: bottomAnchor),

            menuButton.leadingAnchor.constraint(equalTo: idleBarView.leadingAnchor, constant: 4),
            menuButton.topAnchor.constraint(equalTo: idleBarView.topAnchor),
            menuButton.bottomAnchor.constraint(equalTo: idleBarView.bottomAnchor),
            menuButton.widthAnchor.constraint(equalToConstant: 38),

            menuUpdateDot.widthAnchor.constraint(equalToConstant: 7),
            menuUpdateDot.heightAnchor.constraint(equalToConstant: 7),
            menuUpdateDot.trailingAnchor.constraint(equalTo: menuButton.trailingAnchor, constant: -6),
            menuUpdateDot.topAnchor.constraint(equalTo: menuButton.topAnchor, constant: max(4, CandidateBarView.visualCenterY - 12)),

            dismissButton.trailingAnchor.constraint(equalTo: idleBarView.trailingAnchor, constant: -4),
            dismissButton.topAnchor.constraint(equalTo: idleBarView.topAnchor),
            dismissButton.bottomAnchor.constraint(equalTo: idleBarView.bottomAnchor),
            dismissButton.widthAnchor.constraint(equalToConstant: 38),

            buttonsStack.leadingAnchor.constraint(equalTo: menuButton.trailingAnchor, constant: 4),
            buttonsStack.trailingAnchor.constraint(equalTo: dismissButton.leadingAnchor, constant: -4),
            buttonsStack.topAnchor.constraint(equalTo: idleBarView.topAnchor),
            buttonsStack.bottomAnchor.constraint(equalTo: idleBarView.bottomAnchor),

            clipSuggestionButton.centerXAnchor.constraint(equalTo: idleBarView.centerXAnchor),
            clipSuggestionButton.centerYAnchor.constraint(equalTo: idleBarView.topAnchor, constant: CandidateBarView.visualCenterY),
            clipSuggestionButton.heightAnchor.constraint(equalToConstant: 22),
            clipSuggestionButton.leadingAnchor.constraint(greaterThanOrEqualTo: menuButton.trailingAnchor, constant: 8),
            clipSuggestionButton.trailingAnchor.constraint(lessThanOrEqualTo: dismissButton.leadingAnchor, constant: -8),

            clipSuggestionIcon.leadingAnchor.constraint(equalTo: clipSuggestionButton.leadingAnchor, constant: 8),
            clipSuggestionIcon.centerYAnchor.constraint(equalTo: clipSuggestionButton.centerYAnchor),
            clipSuggestionIcon.widthAnchor.constraint(equalToConstant: 16),
            clipSuggestionIcon.heightAnchor.constraint(equalToConstant: 16),

            clipSuggestionLabel.leadingAnchor.constraint(equalTo: clipSuggestionIcon.trailingAnchor, constant: 5),
            clipSuggestionLabel.trailingAnchor.constraint(equalTo: clipSuggestionButton.trailingAnchor, constant: -10),
            clipSuggestionLabel.centerYAnchor.constraint(
                equalTo: clipSuggestionButton.centerYAnchor,
                constant: CandidateTextOpticalMetrics.labelCenterYOffset(for: GboardFont.font(ofSize: 13), isCJK: true)
            ),

            statusLabel.leadingAnchor.constraint(equalTo: menuButton.trailingAnchor, constant: 6),
            statusLabel.trailingAnchor.constraint(equalTo: dismissButton.leadingAnchor, constant: -6),
            statusLabel.centerYAnchor.constraint(
                equalTo: idleBarView.topAnchor,
                constant: CandidateBarView.visualCenterY + CandidateTextOpticalMetrics.labelCenterYOffset(for: GboardFont.font(ofSize: 13), isCJK: true)
            ),
        ])
    }

    private func setupPasswordNumberRow() {
        passwordNumberRow.backgroundColor = .clear
        passwordNumberRow.isHidden = true
        passwordNumberRow.translatesAutoresizingMaskIntoConstraints = false
        let swipeRight = UISwipeGestureRecognizer(target: self, action: #selector(handlePasswordCollapseTap))
        swipeRight.direction = .right
        passwordNumberRow.addGestureRecognizer(swipeRight)
        addSubview(passwordNumberRow)

        passwordDigitsStack.axis = .horizontal
        passwordDigitsStack.alignment = .fill
        passwordDigitsStack.distribution = .fillEqually
        passwordDigitsStack.spacing = 2
        passwordDigitsStack.translatesAutoresizingMaskIntoConstraints = false
        passwordNumberRow.addSubview(passwordDigitsStack)

        let digits = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
        for (idx, d) in digits.enumerated() {
            let btn = UIButton(type: .system)
            btn.setTitle(d, for: .normal)
            btn.titleLabel?.font = GboardFont.font(ofSize: 17)
            btn.layer.cornerRadius = 6
            btn.tag = idx
            btn.addTarget(self, action: #selector(handlePasswordDigitTap(_:)), for: .touchUpInside)
            passwordDigitButtons.append(btn)
            passwordDigitsStack.addArrangedSubview(btn)
        }

        passwordCollapseButton.translatesAutoresizingMaskIntoConstraints = false
        passwordCollapseButton.accessibilityLabel = "收起数字行"
        passwordCollapseButton.addTarget(self, action: #selector(handlePasswordCollapseTap), for: .touchUpInside)
        passwordNumberRow.addSubview(passwordCollapseButton)

        NSLayoutConstraint.activate([
            passwordNumberRow.leadingAnchor.constraint(equalTo: leadingAnchor),
            passwordNumberRow.trailingAnchor.constraint(equalTo: trailingAnchor),
            passwordNumberRow.topAnchor.constraint(equalTo: topAnchor),
            passwordNumberRow.bottomAnchor.constraint(equalTo: bottomAnchor),

            passwordCollapseButton.trailingAnchor.constraint(equalTo: passwordNumberRow.trailingAnchor, constant: -2),
            passwordCollapseButton.topAnchor.constraint(equalTo: passwordNumberRow.topAnchor),
            passwordCollapseButton.bottomAnchor.constraint(equalTo: passwordNumberRow.bottomAnchor),
            passwordCollapseButton.widthAnchor.constraint(equalToConstant: 34),

            passwordDigitsStack.leadingAnchor.constraint(equalTo: passwordNumberRow.leadingAnchor, constant: 6),
            passwordDigitsStack.trailingAnchor.constraint(equalTo: passwordCollapseButton.leadingAnchor, constant: -2),
            passwordDigitsStack.topAnchor.constraint(equalTo: passwordNumberRow.topAnchor),
            passwordDigitsStack.bottomAnchor.constraint(equalTo: passwordNumberRow.bottomAnchor, constant: -8),
        ])
    }

    private func setupPickerTabsBar() {
        pickerTabsBar.backgroundColor = .clear
        pickerTabsBar.isHidden = true
        pickerTabsBar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(pickerTabsBar)

        pickerBackButton.translatesAutoresizingMaskIntoConstraints = false
        pickerBackButton.accessibilityLabel = "返回键盘"
        pickerBackButton.addTarget(self, action: #selector(handleExtendedBackTap), for: .touchUpInside)
        pickerTabsBar.addSubview(pickerBackButton)

        pickerTabsStack.axis = .horizontal
        pickerTabsStack.alignment = .fill
        pickerTabsStack.distribution = .fillEqually
        pickerTabsStack.translatesAutoresizingMaskIntoConstraints = false
        pickerTabsBar.addSubview(pickerTabsStack)

        NSLayoutConstraint.activate([
            pickerTabsBar.leadingAnchor.constraint(equalTo: leadingAnchor),
            pickerTabsBar.trailingAnchor.constraint(equalTo: trailingAnchor),
            pickerTabsBar.topAnchor.constraint(equalTo: topAnchor),
            pickerTabsBar.bottomAnchor.constraint(equalTo: bottomAnchor),

            pickerBackButton.leadingAnchor.constraint(equalTo: pickerTabsBar.leadingAnchor, constant: 2),
            pickerBackButton.topAnchor.constraint(equalTo: pickerTabsBar.topAnchor),
            pickerBackButton.bottomAnchor.constraint(equalTo: pickerTabsBar.bottomAnchor),
            pickerBackButton.widthAnchor.constraint(equalToConstant: 36),

            pickerTabsStack.leadingAnchor.constraint(equalTo: pickerBackButton.trailingAnchor, constant: 2),
            pickerTabsStack.trailingAnchor.constraint(equalTo: pickerTabsBar.trailingAnchor, constant: -4),
            pickerTabsStack.topAnchor.constraint(equalTo: pickerTabsBar.topAnchor),
            pickerTabsStack.bottomAnchor.constraint(equalTo: pickerTabsBar.bottomAnchor),
        ])
    }

    private func setupTitleBar() {
        titleBar.backgroundColor = .clear
        titleBar.isHidden = true
        titleBar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(titleBar)

        titleBackButton.translatesAutoresizingMaskIntoConstraints = false
        titleBackButton.accessibilityLabel = "返回键盘"
        titleBackButton.addTarget(self, action: #selector(handleExtendedBackTap), for: .touchUpInside)
        titleBar.addSubview(titleBackButton)

        titleLabel.font = GboardFont.font(ofSize: 15, weight: .semibold)
        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleBar.addSubview(titleLabel)

        titleClipboardButton.translatesAutoresizingMaskIntoConstraints = false
        titleClipboardButton.accessibilityLabel = "剪贴板"
        titleClipboardButton.addTarget(self, action: #selector(handleClipboardTap), for: .touchUpInside)
        titleBar.addSubview(titleClipboardButton)

        titleBarLeft = [
            titleBackButton.leadingAnchor.constraint(equalTo: titleBar.leadingAnchor, constant: 4),
            titleLabel.leadingAnchor.constraint(equalTo: titleBackButton.trailingAnchor, constant: 6),
            titleClipboardButton.trailingAnchor.constraint(equalTo: titleBar.trailingAnchor, constant: -4),
        ]
        titleBarRight = [
            titleBackButton.trailingAnchor.constraint(equalTo: titleBar.trailingAnchor, constant: -4),
            titleLabel.leadingAnchor.constraint(equalTo: titleBar.leadingAnchor, constant: 14),
            titleClipboardButton.trailingAnchor.constraint(equalTo: titleBackButton.leadingAnchor, constant: -2),
        ]
        NSLayoutConstraint.activate(titleBarLeft)
        NSLayoutConstraint.activate([
            titleBar.leadingAnchor.constraint(equalTo: leadingAnchor),
            titleBar.trailingAnchor.constraint(equalTo: trailingAnchor),
            titleBar.topAnchor.constraint(equalTo: topAnchor),
            titleBar.bottomAnchor.constraint(equalTo: bottomAnchor),

            titleBackButton.topAnchor.constraint(equalTo: titleBar.topAnchor),
            titleBackButton.bottomAnchor.constraint(equalTo: titleBar.bottomAnchor),
            titleBackButton.widthAnchor.constraint(equalToConstant: 38),

            titleLabel.centerYAnchor.constraint(
                equalTo: titleBar.topAnchor,
                constant: CandidateBarView.visualCenterY + CandidateTextOpticalMetrics.labelCenterYOffset(for: GboardFont.font(ofSize: 15, weight: .semibold), isCJK: true)
            ),

            titleClipboardButton.topAnchor.constraint(equalTo: titleBar.topAnchor),
            titleClipboardButton.bottomAnchor.constraint(equalTo: titleBar.bottomAnchor),
            titleClipboardButton.widthAnchor.constraint(equalToConstant: 38),
        ])
    }

    private func setupGlidePreviewBar() {
        glidePreviewBar.backgroundColor = .clear
        glidePreviewBar.showsHorizontalScrollIndicator = false
        glidePreviewBar.showsVerticalScrollIndicator = false
        glidePreviewBar.alwaysBounceHorizontal = false
        glidePreviewBar.delaysContentTouches = false
        glidePreviewBar.isHidden = true
        glidePreviewBar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(glidePreviewBar)

        glidePreviewStack.axis = .horizontal
        glidePreviewStack.alignment = .fill
        glidePreviewStack.distribution = .fill
        glidePreviewStack.spacing = 0
        glidePreviewStack.translatesAutoresizingMaskIntoConstraints = false
        glidePreviewBar.addSubview(glidePreviewStack)

        NSLayoutConstraint.activate([
            glidePreviewBar.leadingAnchor.constraint(equalTo: leadingAnchor),
            glidePreviewBar.trailingAnchor.constraint(equalTo: trailingAnchor),
            glidePreviewBar.topAnchor.constraint(equalTo: topAnchor),
            glidePreviewBar.bottomAnchor.constraint(equalTo: bottomAnchor),

            glidePreviewStack.leadingAnchor.constraint(equalTo: glidePreviewBar.contentLayoutGuide.leadingAnchor, constant: 4),
            glidePreviewStack.trailingAnchor.constraint(equalTo: glidePreviewBar.contentLayoutGuide.trailingAnchor, constant: -4),
            glidePreviewStack.topAnchor.constraint(equalTo: glidePreviewBar.contentLayoutGuide.topAnchor),
            glidePreviewStack.bottomAnchor.constraint(equalTo: glidePreviewBar.contentLayoutGuide.bottomAnchor),
            glidePreviewStack.heightAnchor.constraint(equalTo: glidePreviewBar.frameLayoutGuide.heightAnchor),
        ])
    }

    /// 滑行进行中实时预览候选（对齐安卓 KawaiiBarComponent.showGlideCandidates）
    func showGlideCandidates(_ words: [String]) {
        glideAlternateHandler = nil
        glidePreviewWords = words
        rebuildGlidePreviewRow(interactive: false)
        updateVisibility(animated: false)
    }

    /// 英文滑行结束后展示当前词（高亮）与最多 3 个备选词，点击备选词原地替换（对齐安卓 showGlideAlternates）
    func showGlideAlternates(current: String, alternates: [String], onPick: @escaping (String) -> Void) {
        glideAlternateHandler = onPick
        glidePreviewWords = [current] + alternates
        rebuildGlidePreviewRow(interactive: true)
        updateVisibility(animated: false)
    }

    func clearGlideCandidates() {
        guard !glidePreviewWords.isEmpty || !glidePreviewBar.isHidden else { return }
        glidePreviewWords = []
        glideAlternateHandler = nil
        glidePreviewStack.arrangedSubviews.forEach {
            glidePreviewStack.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }
        glidePreviewBar.isHidden = true
        updateVisibility(animated: false)
    }

    private func rebuildGlidePreviewRow(interactive: Bool) {
        glidePreviewStack.arrangedSubviews.forEach {
            glidePreviewStack.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }
        guard !glidePreviewWords.isEmpty else {
            glidePreviewBar.isHidden = true
            return
        }
        let accentColor = currentTheme.genericActiveBackground.withAlphaComponent(1.0)
        for (i, word) in glidePreviewWords.enumerated() {
            let font = GboardFont.font(ofSize: 18, weight: i == 0 ? .semibold : .regular)
            let color = (i == 0) ? accentColor : currentTheme.candidateText
            let btn = GlidePreviewWordButton(
                word: word,
                font: font,
                color: color,
                highlightColor: currentTheme.keyPressHighlight
            )
            btn.tag = i
            btn.isUserInteractionEnabled = interactive
            if interactive {
                btn.addTarget(self, action: #selector(handleGlideAlternateTap(_:)), for: .touchUpInside)
            }
            glidePreviewStack.addArrangedSubview(btn)
        }
        glidePreviewBar.setContentOffset(.zero, animated: false)
    }

    @objc private func handleGlideAlternateTap(_ sender: UIControl) {
        let idx = sender.tag
        guard idx >= 0 && idx < glidePreviewWords.count else { return }
        if idx == 0 {
            clearGlideCandidates()
        } else {
            let picked = glidePreviewWords[idx]
            let handler = glideAlternateHandler
            clearGlideCandidates()
            handler?(picked)
        }
    }

    // MARK: 公开更新接口

    func setExtendedBarMode(_ mode: ExtendedBarMode) {
        guard extendedBarMode != mode else { return }
        extendedBarMode = mode
        switch mode {
        case .none:
            break
        case .pickerTabs(let tabs):
            rebuildPickerTabs(tabs)
        case .titleBar(let title, let showClipboard):
            titleLabel.text = title
            titleClipboardButton.isHidden = !(showClipboard && showClipboardButton)
        }
        updateMenuIcon()
        updateVisibility(animated: false)
    }

    func setActivePickerTab(_ index: Int) {
        activePickerTabIndex = index
        for (i, btn) in pickerTabButtons.enumerated() {
            btn.setActive(i == index, theme: currentTheme)
        }
    }

    private func rebuildPickerTabs(_ tabs: [PickerTabDescriptor]) {
        pickerTabsStack.arrangedSubviews.forEach {
            pickerTabsStack.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }
        pickerTabButtons.removeAll(keepingCapacity: true)
        for (idx, tab) in tabs.enumerated() {
            let btn = PickerTabButton(descriptor: tab)
            btn.tag = idx
            btn.setActive(idx == activePickerTabIndex, theme: currentTheme)
            btn.addTarget(self, action: #selector(handlePickerTabTap(_:)), for: .touchUpInside)
            pickerTabsStack.addArrangedSubview(btn)
            pickerTabButtons.append(btn)
        }
    }

    func showClipboardSuggestion(_ text: String, timeout: TimeInterval = 60.0) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            clearClipboardSuggestion()
            return
        }
        clipboardSuggestionTimer?.invalidate()
        clipboardSuggestionText = text
        let preview = trimmed.replacingOccurrences(of: "\n", with: " ")
        clipSuggestionLabel.text = String(preview.prefix(40))
        if timeout > 0 {
            clipboardSuggestionTimer = Timer.scheduledTimer(withTimeInterval: timeout, repeats: false) { [weak self] _ in
                self?.clearClipboardSuggestion()
            }
        }
        updateIdleCenterVisibility()
    }

    func clearClipboardSuggestion() {
        clipboardSuggestionTimer?.invalidate()
        clipboardSuggestionTimer = nil
        guard clipboardSuggestionText != nil else { return }
        clipboardSuggestionText = nil
        updateIdleCenterVisibility()
    }

    /// 差量/缓存候选更新：
    /// - 空列表或完全相同的候选重复更新直接跳过；
    /// - `deferIfTouching == true`（后台邻键纠错）时，若手指正按在候选词上则先暂存，避免 `reloadData()` 吃掉点按或移动词位导致点错词；
    /// - 分页加载追加（`!resetScroll`）使用 `insertItems(at:)` 增量插入，不重排已有 cell；
    /// - 候选宽度查缓存数组，避免 `sizeForItemAt` 每次重新走 CoreText 测量。
    func updateCandidates(
        _ items: [CandidateDisplayItem],
        hasMore: Bool,
        resetScroll: Bool,
        deferIfTouching: Bool = false
    ) {
        if !collectionView.shouldApplyRefreshNow(
            items: items,
            hasMore: hasMore,
            resetScroll: resetScroll,
            deferIfTouching: deferIfTouching
        ) {
            return
        }
        applyCandidateUpdate(items, hasMore: hasMore, resetScroll: resetScroll)
    }

    private func applyCandidateUpdate(_ items: [CandidateDisplayItem], hasMore: Bool, resetScroll: Bool) {
        pendingMoreRequest = false
        let oldCount = candidates.count
        if items.isEmpty && oldCount == 0 {
            hasMoreCandidates = false
            return
        }
        if !resetScroll && items == candidates && hasMore == hasMoreCandidates {
            return
        }

        let isAppend = !resetScroll && items.count > oldCount && oldCount > 0 && Array(items.prefix(oldCount)) == candidates
        if isAppend {
            let appended = items[oldCount..<items.count]
            candidates = items
            hasMoreCandidates = hasMore
            cachedCandidateWidths.append(contentsOf: appended.map {
                CandidateBarCell.preferredWidth(text: $0.text, comment: $0.comment)
            })
            let newPaths = (oldCount..<items.count).map { IndexPath(item: $0, section: 0) }
            UIView.performWithoutAnimation {
                collectionView.insertItems(at: newPaths)
            }
            return
        }

        slideIndex = nil
        collectionView.cancelActiveTouch()
        candidates = items
        hasMoreCandidates = hasMore
        cachedCandidateWidths = items.map {
            CandidateBarCell.preferredWidth(text: $0.text, comment: $0.comment)
        }
        updateVisibility(animated: !disableAnimation)
        UIView.performWithoutAnimation {
            collectionView.reloadData()
            if resetScroll && !items.isEmpty {
                collectionView.setContentOffset(.zero, animated: false)
            }
        }
    }

    /// 内存警告时清理候选宽度缓存
    func clearMeasurementCache() {
        CandidateBarCell.clearWidthCache()
    }

    /// 持续性状态文本（例如首次加载词库提示），传 nil 清除
    func setPersistentStatus(_ text: String?) {
        persistentStatusText = text
        if toastTimer == nil {
            updateIdleCenterVisibility()
        }
    }

    /// 短暂 toast 提示（例如切换方案或状态面板开关提示）
    func showToast(_ text: String, duration: TimeInterval = 1.6) {
        toastTimer?.invalidate()
        statusLabel.text = text
        toastTimer = Timer.scheduledTimer(withTimeInterval: duration, repeats: false) { [weak self] _ in
            guard let self else { return }
            self.toastTimer?.invalidate()
            self.toastTimer = nil
            self.updateIdleCenterVisibility()
        }
        updateIdleCenterVisibility()
    }

    private func updateIdleCenterVisibility() {
        let showingToast = (toastTimer != nil && !(statusLabel.text?.isEmpty ?? true))
        let showingPersistent = (!showingToast && !(persistentStatusText?.isEmpty ?? true))
        let showingClipSuggestion = (!showingToast && !showingPersistent && clipboardSuggestionText != nil && !isStatusPanelOpen)

        if showingToast {
            statusLabel.isHidden = false
            clipSuggestionButton.isHidden = true
            buttonsStack.isHidden = true
        } else if showingPersistent {
            statusLabel.text = persistentStatusText
            statusLabel.isHidden = false
            clipSuggestionButton.isHidden = true
            buttonsStack.isHidden = true
        } else if showingClipSuggestion {
            statusLabel.text = nil
            statusLabel.isHidden = true
            clipSuggestionButton.isHidden = false
            buttonsStack.isHidden = true
        } else {
            statusLabel.text = nil
            statusLabel.isHidden = true
            clipSuggestionButton.isHidden = true
            buttonsStack.isHidden = !expandToolbar
        }
    }

    /// 对齐安卓 KawaiiBarComponent ViewAnimator：候选栏淡入 120ms、淡出 90ms
    private func updateVisibility(animated: Bool) {
        if isShowingGlideBar && !isAnyOverlayPanelOpen {
            collectionView.isHidden = true
            expandButton.isHidden = true
            englishSuggestionBar.isHidden = true
            idleBarView.isHidden = true
            passwordNumberRow.isHidden = true
            pickerTabsBar.isHidden = true
            titleBar.isHidden = true
            glidePreviewBar.isHidden = false
            wasShowingCandidates = false
            return
        }
        glidePreviewBar.isHidden = true

        switch extendedBarMode {
        case .pickerTabs:
            collectionView.isHidden = true
            expandButton.isHidden = true
            englishSuggestionBar.isHidden = true
            idleBarView.isHidden = true
            passwordNumberRow.isHidden = true
            titleBar.isHidden = true
            pickerTabsBar.isHidden = false
            wasShowingCandidates = false
            return
        case .titleBar:
            collectionView.isHidden = true
            expandButton.isHidden = true
            englishSuggestionBar.isHidden = true
            idleBarView.isHidden = true
            passwordNumberRow.isHidden = true
            pickerTabsBar.isHidden = true
            titleBar.isHidden = false
            wasShowingCandidates = false
            return
        case .none:
            pickerTabsBar.isHidden = true
            titleBar.isHidden = true
        }

        let hasCandidates = !candidates.isEmpty && !isAnyOverlayPanelOpen
        let hasEnglishSuggestions = !hasCandidates && !englishSuggestions.isEmpty && !isAnyOverlayPanelOpen
        let showNumRow = !hasCandidates && !hasEnglishSuggestions && !isAnyOverlayPanelOpen && showPasswordNumberRow
        let changed = (hasCandidates != wasShowingCandidates)
        wasShowingCandidates = hasCandidates

        modeButton.isHidden = true
        if hasCandidates {
            englishSuggestionBar.isHidden = true
            passwordNumberRow.isHidden = true
            idleBarView.isHidden = true
            if animated && changed {
                collectionView.layer.removeAllAnimations()
                expandButton.layer.removeAllAnimations()
                collectionView.isHidden = false
                expandButton.isHidden = false
                collectionView.alpha = 0.02
                expandButton.alpha = 0.02
                UIView.animate(withDuration: 0.12, delay: 0, options: [.beginFromCurrentState, .curveEaseOut, .allowUserInteraction]) {
                    self.collectionView.alpha = 1
                    self.expandButton.alpha = 1
                }
            } else {
                collectionView.isHidden = false
                expandButton.isHidden = false
                collectionView.alpha = 1
                expandButton.alpha = 1
            }
        } else {
            if animated && changed {
                UIView.animate(withDuration: 0.09, delay: 0, options: [.beginFromCurrentState, .curveEaseIn, .allowUserInteraction]) {
                    self.collectionView.alpha = 0
                    self.expandButton.alpha = 0
                } completion: { _ in
                    if self.candidates.isEmpty || self.isAnyOverlayPanelOpen {
                        self.collectionView.isHidden = true
                        self.expandButton.isHidden = true
                    }
                }
            } else {
                collectionView.isHidden = true
                expandButton.isHidden = true
                collectionView.alpha = 0
                expandButton.alpha = 0
            }

            if hasEnglishSuggestions {
                englishSuggestionBar.isHidden = false
                passwordNumberRow.isHidden = true
                idleBarView.isHidden = true
            } else if showNumRow {
                englishSuggestionBar.isHidden = true
                passwordNumberRow.isHidden = false
                idleBarView.isHidden = true
            } else {
                englishSuggestionBar.isHidden = true
                passwordNumberRow.isHidden = true
                idleBarView.isHidden = false
                updateIdleCenterVisibility()
            }
        }
    }

    private func updateMenuIcon() {
        let icon: MaterialIcon = isAnyOverlayPanelOpen ? .close : .gridView
        menuButton.configure(icon: icon, iconSize: 20, theme: currentTheme)
        menuButton.accessibilityLabel = isAnyOverlayPanelOpen ? "关闭面板" : "打开功能面板"
        updateMenuBadgeVisibility()
    }

    private func updateMenuBadgeVisibility() {
        menuUpdateDot.isHidden = !hasUpdateBadge || isAnyOverlayPanelOpen
    }

    /// 候选字号或字重变化后清理宽度缓存并刷新候选栏
    func refreshCandidateFont() {
        CandidateBarCell.clearWidthCache()
        cachedCandidateWidths = candidates.map { CandidateBarCell.preferredWidth(text: $0.text, comment: $0.comment) }
        collectionView.collectionViewLayout.invalidateLayout()
        if !candidates.isEmpty {
            collectionView.reloadData()
        }
    }

    private func updateTranslateActiveAppearance() {
        translateButton.setPersistentCircle(isTranslatePanelOpen ? currentTheme.keyBackground : nil)
    }

    private func updateModeButtonTitle() {
        modeButton.setTitle(isAsciiMode ? "英" : "中", for: .normal)
    }

    /// 对齐安卓 KawaiiBarComponent.rotateExpandButton：150ms 平滑旋转 0° ↔ 180°
    private func updateExpandButtonRotation(animated: Bool) {
        let target: CGAffineTransform = isExpanded ? CGAffineTransform(rotationAngle: .pi) : .identity
        if animated {
            UIView.animate(withDuration: 0.15, delay: 0, options: [.beginFromCurrentState, .curveEaseInOut]) {
                self.expandButton.iconImageView.transform = target
            }
        } else {
            expandButton.iconImageView.transform = target
        }
    }

    func refreshTheme() {
        applyTheme()
    }

    private func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        currentTheme = theme
        expandButton.configure(icon: .expandMore, iconSize: 22, theme: theme)
        updateMenuIcon()
        dismissButton.configure(icon: .arrowDropDown, iconSize: 22, theme: theme)
        translateButton.configure(icon: .translate, iconSize: 19, theme: theme)
        updateTranslateActiveAppearance()
        undoButton.configure(icon: .undo, iconSize: 19, theme: theme)
        clipboardButton.configure(icon: .contentPaste, iconSize: 19, theme: theme)
        emojiButton.configure(icon: .sentimentSatisfied, iconSize: 19, theme: theme)
        settingsButton.configure(icon: .settings, iconSize: 19, theme: theme)
        passwordCollapseButton.configure(icon: .close, iconSize: 17, theme: theme)
        pickerBackButton.configure(icon: .arrowBack, iconSize: 19, theme: theme)
        titleBackButton.configure(icon: .arrowBack, iconSize: 19, theme: theme)
        titleClipboardButton.configure(icon: .contentPaste, iconSize: 19, theme: theme)
        titleLabel.textColor = theme.altKeyText

        clipSuggestionButton.backgroundColor = theme.keyBackground.withAlphaComponent(isDark ? 0.85 : 0.92)
        clipSuggestionIcon.image = MaterialIcons.image(.contentPaste, size: 15, color: theme.altKeyText, opticallyCentered: true)
        clipSuggestionLabel.textColor = theme.keyText

        for btn in passwordDigitButtons {
            btn.setTitleColor(theme.keyText, for: .normal)
            btn.backgroundColor = theme.keyBackground.withAlphaComponent(isDark ? 0.65 : 0.8)
        }
        for (i, btn) in pickerTabButtons.enumerated() {
            btn.setActive(i == activePickerTabIndex, theme: theme)
        }
        statusLabel.textColor = theme.candidateComment
        if !glidePreviewWords.isEmpty {
            rebuildGlidePreviewRow(interactive: glideAlternateHandler != nil)
        }
        if !englishSuggestions.isEmpty {
            applyEnglishSuggestionItems()
        }
        if !candidates.isEmpty {
            collectionView.reloadData()
        }
    }

    // MARK: 事件转发

    @objc private func handleCandidatePull(_ gesture: UISwipeGestureRecognizer) {
        delegate?.candidateBar(self, didPull: gesture.direction == .down)
    }

    // MARK: 在键盘上左右滑着选候选词

    private var slideIndex: Int?

    var canSlide: Bool { !candidates.isEmpty && !collectionView.isHidden }

    /// 高亮第 index 个；-1 表示什么都不选。返回实际高亮的位置
    func slide(to index: Int) -> Int {
        guard !candidates.isEmpty else { return CandidateSlideTracker.cancel }
        let shown = min(index, candidates.count - 1)
        slideIndex = shown < 0 ? nil : shown
        if shown >= 0 {
            collectionView.scrollToItem(at: IndexPath(item: shown, section: 0), at: .centeredHorizontally, animated: false)
            collectionView.layoutIfNeeded()
        }
        updateSlideHighlight()
        return shown
    }

    func endSlide(commit: Bool) {
        let picked = slideIndex
        slideIndex = nil
        updateSlideHighlight()
        guard commit, let picked, picked < candidates.count else { return }
        delegate?.candidateBar(self, didSelectCandidate: candidates[picked])
    }

    private func updateSlideHighlight() {
        for case let cell as CandidateBarCell in collectionView.visibleCells {
            cell.slideSelected = slideIndex != nil && collectionView.indexPath(for: cell)?.item == slideIndex
        }
    }

    @objc private func handleExpandTap() {
        delegate?.candidateBarDidToggleExpand(self)
    }

    @objc private func handleModeTap() {
        delegate?.candidateBarDidTapModeSwitch(self)
    }

    @objc private func handleModeLongPress(_ gesture: UILongPressGestureRecognizer) {
        if gesture.state == .began {
            delegate?.candidateBarDidLongPressModeSwitch(self)
        }
    }

    @objc private func handleCandidateLongPress(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began else { return }
        let pt = gesture.location(in: collectionView)
        guard let ip = collectionView.indexPathForItem(at: pt),
              ip.item >= 0, ip.item < candidates.count else { return }
        let item = candidates[ip.item]
        if case .rime = item.source {
            delegate?.candidateBar(self, didLongPressCandidate: item)
        }
    }

    @objc private func handleMenuTap() {
        delegate?.candidateBarDidToggleStatusPanel(self)
    }

    @objc private func handleDismissTap() {
        delegate?.candidateBarDidTapDismissKeyboard(self)
    }

    @objc private func handleDismissSwipeDown() {
        delegate?.candidateBarDidTapDismissKeyboard(self)
    }

    @objc private func handleDismissSwipeLeft() {
        delegate?.candidateBarDidRequestShowPasswordNumberRow(self)
    }

    @objc private func handleTranslateTap() {
        delegate?.candidateBar(self, didTapToolbarAction: .translate)
    }

    @objc private func handleUndoTap() {
        delegate?.candidateBar(self, didTapToolbarAction: .undo)
    }

    @objc private func handleUndoLongPress(_ gesture: UILongPressGestureRecognizer) {
        let anchor = undoButton.convert(undoButton.bounds, to: self)
        delegate?.candidateBar(self, undoLongPressGesture: gesture, anchorFrameInBar: anchor)
    }

    @objc private func handleClipboardTap() {
        delegate?.candidateBar(self, didTapToolbarAction: .clipboard)
    }

    @objc private func handleEmojiTap() {
        delegate?.candidateBar(self, didTapToolbarAction: .emoji)
    }

    @objc private func handleSettingsTap() {
        delegate?.candidateBar(self, didTapToolbarAction: .settings)
    }

    @objc private func handleClipboardSuggestionTap() {
        guard let text = clipboardSuggestionText else { return }
        clearClipboardSuggestion()
        delegate?.candidateBar(self, didTapClipboardSuggestion: text)
    }

    @objc private func handleClipboardSuggestionLongPress(_ gesture: UILongPressGestureRecognizer) {
        if gesture.state == .began {
            clearClipboardSuggestion()
            delegate?.candidateBarDidLongPressClipboardSuggestion(self)
        }
    }

    @objc private func handlePasswordDigitTap(_ sender: UIButton) {
        guard let title = sender.title(for: .normal), !title.isEmpty else { return }
        delegate?.candidateBar(self, didTapPasswordDigit: title)
    }

    @objc private func handlePasswordCollapseTap() {
        delegate?.candidateBarDidCollapsePasswordNumberRow(self)
    }

    @objc private func handleExtendedBackTap() {
        delegate?.candidateBarDidTapExtendedBack(self)
    }

    @objc private func handlePickerTabTap(_ sender: UIControl) {
        setActivePickerTab(sender.tag)
        delegate?.candidateBar(self, didSelectPickerTab: sender.tag)
    }

    // MARK: UICollectionViewDataSource & Delegate

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        candidates.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: CandidateBarCell.reuseID, for: indexPath) as! CandidateBarCell
        let item = candidates[indexPath.item]
        let showDivider = indexPath.item < candidates.count - 1
        cell.configure(text: item.text, comment: item.comment, showDivider: showDivider, theme: currentTheme)
        cell.slideSelected = indexPath.item == slideIndex
        cell.onAccessibilityActivate = { [weak self] in
            guard let self else { return }
            self.delegate?.candidateBar(self, didSelectCandidate: item)
        }

        // 接近尾部时异步触发分页加载更多候选，避免在 cellForItemAt 内重入 insertItems
        if hasMoreCandidates && !pendingMoreRequest && indexPath.item >= candidates.count - 4 {
            pendingMoreRequest = true
            DispatchQueue.main.async { [weak self] in
                guard let self, self.pendingMoreRequest else { return }
                self.pendingMoreRequest = false
                self.delegate?.candidateBarNeedsMoreCandidates(self)
            }
        }
        return cell
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.item < candidates.count else { return }
        delegate?.candidateBar(self, didSelectCandidate: candidates[indexPath.item])
    }

    func collectionView(_ collectionView: UICollectionView,
                        layout collectionViewLayout: UICollectionViewLayout,
                        sizeForItemAt indexPath: IndexPath) -> CGSize {
        let rawWidth: CGFloat
        if indexPath.item < cachedCandidateWidths.count {
            rawWidth = cachedCandidateWidths[indexPath.item]
        } else {
            let item = candidates[indexPath.item]
            rawWidth = CandidateBarCell.preferredWidth(text: item.text, comment: item.comment)
        }
        let clamped = KeyboardLayoutMetrics.candidateBarItemWidth(
            rawWidth: rawWidth,
            containerWidth: collectionView.bounds.width
        )
        guard fill != .never, indexPath.item < cachedCandidateWidths.count else {
            return CGSize(width: clamped, height: KeyStyle.candidateBarHeight)
        }
        let whole = collectionView.bounds.width
        let row = whole - 8 // 左右各留 4
        let minWidth = fill == .auto ? floor(row / CGFloat(max(1, fillSpan))) : 0
        // 第一排放得下的词最多十几个，后面的不用算
        let first = cachedCandidateWidths.prefix(24).map {
            KeyboardLayoutMetrics.candidateBarItemWidth(rawWidth: $0, containerWidth: whole)
        }
        let fit = KeyboardLayoutMetrics.candidateRowFill(widths: first, available: row, minWidth: minWidth,
                                                         fillFrom: fill == .auto ? fillSpan : 0,
                                                         hasMore: hasMoreCandidates || cachedCandidateWidths.count > first.count)
        let extra = indexPath.item < fit.count ? fit.extra : 0
        // 往下取到半点，免得加起来超出一点点、最后一个词被挤到后面
        return CGSize(width: floor((max(clamped, minWidth) + extra) * 2) / 2, height: KeyStyle.candidateBarHeight)
    }
}

/// 表情/颜文字/符号顶栏单个分类标签按钮（对齐 PickerTabsUi.TabUi）
private final class PickerTabButton: UIControl {
    private let descriptor: PickerTabDescriptor
    private let iconView = UIImageView()
    private let label = UILabel()
    private let indicator = UIView()

    init(descriptor: PickerTabDescriptor) {
        self.descriptor = descriptor
        super.init(frame: .zero)
        backgroundColor = .clear

        iconView.contentMode = .center
        iconView.isUserInteractionEnabled = false
        iconView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(iconView)

        label.textAlignment = .center
        label.font = GboardFont.font(ofSize: 12, weight: .semibold)
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.65
        label.isUserInteractionEnabled = false
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)

        indicator.layer.cornerRadius = 1
        indicator.isUserInteractionEnabled = false
        indicator.translatesAutoresizingMaskIntoConstraints = false
        addSubview(indicator)

        NSLayoutConstraint.activate([
            iconView.centerXAnchor.constraint(equalTo: centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: topAnchor, constant: CandidateBarView.visualCenterY),
            label.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 2),
            label.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -2),
            label.centerYAnchor.constraint(
                equalTo: topAnchor,
                constant: CandidateBarView.visualCenterY + CandidateTextOpticalMetrics.labelCenterYOffset(for: GboardFont.font(ofSize: 12, weight: .semibold), isCJK: true)
            ),
            indicator.centerXAnchor.constraint(equalTo: centerXAnchor),
            indicator.topAnchor.constraint(equalTo: topAnchor, constant: CandidateBarView.visualCenterY + 11),
            indicator.widthAnchor.constraint(equalToConstant: 16),
            indicator.heightAnchor.constraint(equalToConstant: 2),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    func setActive(_ active: Bool, theme: IfboardTheme) {
        let fg = active ? theme.keyText : theme.keyText.withAlphaComponent(0.45)
        if let icon = descriptor.icon {
            iconView.isHidden = false
            label.isHidden = true
            iconView.image = MaterialIcons.image(icon, size: 17, color: fg, opticallyCentered: true)
        } else {
            iconView.isHidden = true
            label.isHidden = false
            label.text = descriptor.label
            label.textColor = fg
        }
        indicator.backgroundColor = theme.genericActiveBackground
        indicator.isHidden = !active
    }
}

/// 对齐安卓 ToolButton：圆形按下高亮（keyPressHighlightColor）+ 可选常驻底圆 + 可独立旋转的 Material Symbols 图标。
/// 触摸热区覆盖完整 40pt 栏高，图标与底圆按 `CandidateBarView.visualCenterY` 视觉居中（不超出顶缘裁切）。
private final class ToolCircleButton: UIControl {
    let iconImageView = UIImageView()
    var contentCenterY: CGFloat = CandidateBarView.visualCenterY
    private let persistentCircle = UIView()
    private let highlightCircle = UIView()
    private var highlightColor: UIColor = .clear

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear

        persistentCircle.isUserInteractionEnabled = false
        persistentCircle.isHidden = true
        addSubview(persistentCircle)

        highlightCircle.isUserInteractionEnabled = false
        highlightCircle.alpha = 0
        addSubview(highlightCircle)

        iconImageView.isUserInteractionEnabled = false
        iconImageView.contentMode = .center
        addSubview(iconImageView)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        let cy = min(max(contentCenterY, 0), bounds.height)
        let maxVerticalDiameter = max(16, floor(min(cy, bounds.height - cy) * 2))
        let diameter = min(bounds.width - 2, bounds.height - 2, maxVerticalDiameter)
        for circle in [persistentCircle, highlightCircle] {
            circle.bounds = CGRect(x: 0, y: 0, width: diameter, height: diameter)
            circle.center = CGPoint(x: bounds.midX, y: cy)
            circle.layer.cornerRadius = diameter / 2
        }

        let savedTransform = iconImageView.transform
        iconImageView.transform = .identity
        iconImageView.bounds = CGRect(x: 0, y: 0, width: bounds.width, height: maxVerticalDiameter)
        iconImageView.center = CGPoint(x: bounds.midX, y: cy)
        iconImageView.transform = savedTransform
    }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: isHighlighted ? 0.06 : 0.14, delay: 0, options: [.beginFromCurrentState]) {
                self.highlightCircle.alpha = self.isHighlighted ? 1 : 0
            }
        }
    }

    func setPersistentCircle(_ color: UIColor?) {
        if let color {
            persistentCircle.backgroundColor = color
            persistentCircle.isHidden = false
        } else {
            persistentCircle.isHidden = true
        }
    }

    func configure(icon: MaterialIcon, iconSize: CGFloat, theme: IfboardTheme) {
        iconImageView.image = MaterialIcons.image(icon, size: iconSize, color: theme.keyText, opticallyCentered: true)
        highlightColor = theme.keyPressHighlight
        highlightCircle.backgroundColor = highlightColor
    }
}

/// 基于 CoreText 实际字形路径边界（`.useGlyphPathBounds`）与字体度量计算 `UILabel` 垂直居中补偿量。
/// Google Sans 的 ascender/descender 比例与系统字体不同，中文回退 PingFang SC 亦有差异：
/// `UILabel` 默认按 `[0, ascent + descent]` 行盒居中，baseline 位于 `ascent`；
/// 实际字形墨迹（glyph ink）的视觉中心在 baseline 上方 `glyphMidAboveBaseline`；
/// 为使字形中心精确对齐目标中心，label 中心需附加偏移 `glyphMidAboveBaseline - (ascent - descent) / 2`。
enum CandidateTextOpticalMetrics {
    private struct CacheKey: Hashable {
        let fontName: String
        let sizeTenths: Int
        let isCJK: Bool
    }

    private static var offsetCache: [CacheKey: CGFloat] = [:]

    static func labelCenterYOffset(for font: UIFont, text: String) -> CGFloat {
        let isCJK = text.unicodeScalars.contains { !$0.isASCII }
        return labelCenterYOffset(for: font, isCJK: isCJK)
    }

    static func labelCenterYOffset(for font: UIFont, isCJK: Bool) -> CGFloat {
        let key = CacheKey(
            fontName: font.fontName,
            sizeTenths: Int(round(font.pointSize * 10)),
            isCJK: isCJK
        )
        if let cached = offsetCache[key] {
            return cached
        }
        let offset = computeOffset(for: font, isCJK: isCJK)
        if offsetCache.count > 64 {
            offsetCache.removeAll(keepingCapacity: true)
        }
        offsetCache[key] = offset
        return offset
    }

    private static func computeOffset(for font: UIFont, isCJK: Bool) -> CGFloat {
        // 使用稳定代表样本计算同一排候选共享的基线补偿，避免不同字词间基线上下参差跳动
        let sample = isCJK ? "中国永" : "Hx"
        let attr = NSAttributedString(string: sample, attributes: [.font: font])
        let line = CTLineCreateWithAttributedString(attr)

        var ascent: CGFloat = 0
        var descent: CGFloat = 0
        var leading: CGFloat = 0
        CTLineGetTypographicBounds(line, &ascent, &descent, &leading)
        if ascent <= 0 {
            ascent = font.ascender
            descent = -font.descender
        }

        let glyphBounds = CTLineGetBoundsWithOptions(line, .useGlyphPathBounds)
        let glyphMidAboveBaseline: CGFloat
        if !glyphBounds.isEmpty && glyphBounds.height > 0 {
            if isCJK {
                glyphMidAboveBaseline = glyphBounds.midY
            } else {
                // 英文词多为小写或首字母大写，取 capHeight/2 与 xHeight/2 中值兼顾大小写视觉居中
                let capMid = font.capHeight > 0 ? font.capHeight * 0.5 : glyphBounds.midY
                let xMid = font.xHeight > 0 ? font.xHeight * 0.5 : capMid
                glyphMidAboveBaseline = (capMid + xMid) * 0.5
            }
        } else {
            glyphMidAboveBaseline = font.capHeight > 0 ? font.capHeight * 0.5 : (ascent - descent) * 0.5
        }

        let lineBoxMidAboveBaseline = (ascent - descent) * 0.5
        let rawOffset = glyphMidAboveBaseline - lineBoxMidAboveBaseline
        return min(4.0, max(-4.0, rawOffset))
    }
}

/// 英文联想单个等宽槽位按钮（左原词 / 中最可能 / 右次优）：
/// 文字采用与拼音候选一致的 `visualCenterY` 与 `CandidateTextOpticalMetrics` 光学垂直居中。
private final class EnglishSuggestionSlotButton: UIControl {
    private static let slotFont: UIFont = GboardFont.font(ofSize: 18)

    private let backdropView = UIView()
    private let titleLabel = UILabel()
    private let dividerView = UIView()
    private let supportsDivider: Bool
    private var defaultBackdropColor: UIColor = .clear
    private var highlightColor: UIColor = .clear

    init(showTrailingDivider: Bool) {
        self.supportsDivider = showTrailingDivider
        super.init(frame: .zero)
        backgroundColor = .clear

        backdropView.layer.cornerRadius = 6
        backdropView.isUserInteractionEnabled = false
        backdropView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(backdropView)

        titleLabel.font = Self.slotFont
        titleLabel.textAlignment = .center
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.adjustsFontSizeToFitWidth = true
        titleLabel.minimumScaleFactor = 0.72
        titleLabel.isUserInteractionEnabled = false
        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(titleLabel)

        dividerView.isUserInteractionEnabled = false
        dividerView.isHidden = true
        dividerView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(dividerView)

        let opticalOffset = CandidateTextOpticalMetrics.labelCenterYOffset(for: Self.slotFont, isCJK: false)
        NSLayoutConstraint.activate([
            backdropView.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 4),
            backdropView.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            backdropView.centerYAnchor.constraint(equalTo: topAnchor, constant: CandidateBarView.visualCenterY),
            backdropView.heightAnchor.constraint(equalToConstant: 22),

            titleLabel.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 8),
            titleLabel.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -8),
            titleLabel.centerYAnchor.constraint(
                equalTo: topAnchor,
                constant: CandidateBarView.visualCenterY + opticalOffset
            ),

            dividerView.trailingAnchor.constraint(equalTo: trailingAnchor),
            dividerView.centerYAnchor.constraint(equalTo: topAnchor, constant: CandidateBarView.visualCenterY),
            dividerView.heightAnchor.constraint(equalToConstant: 16),
            dividerView.widthAnchor.constraint(equalToConstant: 1),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            guard isEnabled else { return }
            backdropView.backgroundColor = isHighlighted ? highlightColor : defaultBackdropColor
        }
    }

    func configure(item: EnglishSuggestionItem?, showDivider: Bool, theme: IfboardTheme) {
        highlightColor = theme.keyPressHighlight
        dividerView.backgroundColor = theme.divider.withAlphaComponent(theme.isDark ? 0.65 : 0.85)
        dividerView.isHidden = !(supportsDivider && showDivider)

        guard let item else {
            isEnabled = false
            titleLabel.text = nil
            defaultBackdropColor = .clear
            backdropView.backgroundColor = .clear
            accessibilityLabel = nil
            return
        }

        isEnabled = true
        titleLabel.text = item.displayText
        titleLabel.textColor = item.isVerbatim
            ? theme.candidateText.withAlphaComponent(0.76)
            : theme.candidateText
        defaultBackdropColor = item.isPrimary
            ? theme.keyBackground.withAlphaComponent(theme.isDark ? 0.42 : 0.58)
            : .clear
        backdropView.backgroundColor = isHighlighted ? highlightColor : defaultBackdropColor
        accessibilityLabel = item.word
    }
}

/// 滑行预览 / 英文滑行备选词按钮（与候选栏文字共享 `visualCenterY` 与字形光学居中）
private final class GlidePreviewWordButton: UIControl {
    private let wordLabel = UILabel()
    private let highlightColor: UIColor

    init(word: String, font: UIFont, color: UIColor, highlightColor: UIColor) {
        self.highlightColor = highlightColor
        super.init(frame: .zero)
        backgroundColor = .clear

        wordLabel.text = word
        wordLabel.font = font
        wordLabel.textColor = color
        wordLabel.isUserInteractionEnabled = false
        wordLabel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(wordLabel)

        let opticalOffset = CandidateTextOpticalMetrics.labelCenterYOffset(for: font, text: word)
        NSLayoutConstraint.activate([
            wordLabel.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 12),
            wordLabel.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -12),
            wordLabel.centerYAnchor.constraint(equalTo: topAnchor, constant: CandidateBarView.visualCenterY + opticalOffset),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            backgroundColor = isHighlighted ? highlightColor : .clear
        }
    }
}

/// 单个候选词单元：严格对齐安卓 CandidateItemUi.kt + FlexboxVerticalDecoration.kt
private final class CandidateBarCell: UICollectionViewCell {
    static let reuseID = "CandidateBarCell"

    private static var widthCache: [String: CGFloat] = [:]
    private static let maxWidthCacheEntries = 512

    private let stack = UIStackView()
    private let textLabel = UILabel()
    private let commentLabel = UILabel()
    private let dividerView = UIView()
    private var stackCenterYConstraint: NSLayoutConstraint?
    private var pressHighlightColor: UIColor = .clear
    var onAccessibilityActivate: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.backgroundColor = .clear

        stack.axis = .horizontal
        stack.alignment = .firstBaseline
        stack.spacing = 3
        stack.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(stack)

        textLabel.font = KeyStyle.candidateFont
        textLabel.lineBreakMode = .byTruncatingTail
        textLabel.adjustsFontSizeToFitWidth = true
        textLabel.minimumScaleFactor = 0.78
        textLabel.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        commentLabel.font = KeyStyle.candidateCommentFont
        commentLabel.lineBreakMode = .byTruncatingTail
        commentLabel.setContentCompressionResistancePriority(.defaultHigh, for: .horizontal)
        stack.addArrangedSubview(textLabel)
        stack.addArrangedSubview(commentLabel)

        dividerView.translatesAutoresizingMaskIntoConstraints = false
        dividerView.isUserInteractionEnabled = false
        contentView.addSubview(dividerView)

        let centerY = stack.centerYAnchor.constraint(
            equalTo: contentView.topAnchor,
            constant: CandidateBarView.visualCenterY
        )
        stackCenterYConstraint = centerY

        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: contentView.centerXAnchor),
            centerY,
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: contentView.leadingAnchor, constant: 10),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: contentView.trailingAnchor, constant: -10),

            dividerView.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            dividerView.centerYAnchor.constraint(equalTo: contentView.topAnchor, constant: CandidateBarView.visualCenterY),
            dividerView.heightAnchor.constraint(equalToConstant: 16),
            dividerView.widthAnchor.constraint(equalToConstant: 1),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet { applyHighlight() }
    }

    override func accessibilityActivate() -> Bool {
        guard let onAccessibilityActivate else { return super.accessibilityActivate() }
        onAccessibilityActivate()
        return true
    }

    /// 在键盘上左右滑时，滑到的那个词
    var slideSelected = false {
        didSet {
            guard oldValue != slideSelected else { return }
            applyHighlight()
        }
    }

    private func applyHighlight() {
        contentView.backgroundColor = isHighlighted || slideSelected ? pressHighlightColor : .clear
    }

    func configure(text: String, comment: String?, showDivider: Bool, theme: IfboardTheme) {
        pressHighlightColor = theme.keyPressHighlight
        applyHighlight()

        let candFont = KeyStyle.candidateFont
        textLabel.font = candFont
        textLabel.text = text
        textLabel.textColor = theme.candidateText
        let opticalOffset = CandidateTextOpticalMetrics.labelCenterYOffset(for: candFont, text: text)
        stackCenterYConstraint?.constant = CandidateBarView.visualCenterY + opticalOffset

        commentLabel.font = KeyStyle.candidateCommentFont
        if let comment, !comment.isEmpty {
            commentLabel.text = comment
            commentLabel.textColor = theme.candidateComment
            commentLabel.isHidden = false
        } else if !commentLabel.isHidden {
            commentLabel.text = nil
            commentLabel.isHidden = true
        }

        dividerView.backgroundColor = theme.divider.withAlphaComponent(theme.isDark ? 0.65 : 0.85)
        dividerView.isHidden = !showDivider
    }

    static func clearWidthCache() {
        widthCache.removeAll(keepingCapacity: false)
    }

    static func preferredWidth(text: String, comment: String?) -> CGFloat {
        let key: String
        if let comment, !comment.isEmpty {
            key = text + "\u{1F}" + comment
        } else {
            key = text
        }
        if let hit = widthCache[key] {
            return hit
        }
        var width = (text as NSString).size(withAttributes: [.font: KeyStyle.candidateFont]).width
        if let comment, !comment.isEmpty {
            let cw = (comment as NSString).size(withAttributes: [.font: KeyStyle.candidateCommentFont]).width
            width += 3 + min(cw, 72)
        }
        let result = max(40, ceil(width) + 21)
        if widthCache.count >= maxWidthCacheEntries {
            widthCache.removeAll(keepingCapacity: true)
        }
        widthCache[key] = result
        return result
    }
}

/// 候选栏 / 展开网格共用的即时点按集合视图：
/// - 关闭 `delaysContentTouches` 并在 `touchesBegan` 立即高亮与锁定候选词；
/// - 正在惯性减速时首下点按直接停稳并上屏，无需再点第二下；
/// - 手指按在候选词上时暂存后台纠错刷新，松手选中时丢弃旧刷新、取消点按时补刷，避免吃掉点按或点错词。
final class CandidateTapCollectionView: UICollectionView {
    var itemAtIndex: ((Int) -> CandidateDisplayItem?)?
    var onSelectItem: ((CandidateDisplayItem) -> Void)?
    var onFlushDeferredRefresh: ((CandidateTapGuard<CandidateDisplayItem>.DeferredRefresh) -> Void)?

    private var tapGuard = CandidateTapGuard<CandidateDisplayItem>(maxDragDistance: 12)
    private var highlightedIndexPath: IndexPath?

    func shouldApplyRefreshNow(
        items: [CandidateDisplayItem],
        hasMore: Bool,
        resetScroll: Bool,
        deferIfTouching: Bool
    ) -> Bool {
        tapGuard.shouldApplyRefreshNow(
            items: items,
            hasMore: hasMore,
            resetScroll: resetScroll,
            deferIfTouching: deferIfTouching
        )
    }

    func cancelActiveTouch() {
        clearHighlight()
        tapGuard.cancel()
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        if isDecelerating {
            setContentOffset(contentOffset, animated: false)
        }
        super.touchesBegan(touches, with: event)
        guard touches.count == 1, let touch = touches.first else {
            cancelActiveTouch()
            return
        }
        let point = touch.location(in: self)
        guard let ip = indexPathForItem(at: point),
              let item = itemAtIndex?(ip.item) else {
            cancelActiveTouch()
            return
        }
        clearHighlight()
        tapGuard.begin(index: ip.item, item: item, at: point)
        highlightedIndexPath = ip
        cellForItem(at: ip)?.isHighlighted = true
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        super.touchesMoved(touches, with: event)
        guard let touch = touches.first, tapGuard.isTouching else { return }
        let point = touch.location(in: self)
        let rect = highlightedIndexPath.flatMap { layoutAttributesForItem(at: $0)?.frame }
        if !tapGuard.move(to: point, insideBounds: rect) {
            clearHighlight()
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        super.touchesEnded(touches, with: event)
        let rect = highlightedIndexPath.flatMap { layoutAttributesForItem(at: $0)?.frame }
        clearHighlight()
        guard let touch = touches.first else {
            tapGuard.cancel()
            flushDeferredIfAny()
            return
        }
        let point = touch.location(in: self)
        if let picked = tapGuard.end(at: point, insideBounds: rect) {
            onSelectItem?(picked)
        } else {
            flushDeferredIfAny()
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        super.touchesCancelled(touches, with: event)
        clearHighlight()
        tapGuard.cancel()
        flushDeferredIfAny()
    }

    private func clearHighlight() {
        if let ip = highlightedIndexPath {
            cellForItem(at: ip)?.isHighlighted = false
            highlightedIndexPath = nil
        }
    }

    private func flushDeferredIfAny() {
        if let pending = tapGuard.takeDeferredRefresh() {
            onFlushDeferredRefresh?(pending)
        }
    }
}
