import UIKit

enum ToolbarAction: Equatable {
    case translate
    case undo
    case clipboard
    case emoji
    case settings
}

protocol CandidateBarViewDelegate: AnyObject {
    func candidateBar(_ bar: CandidateBarView, didSelectCandidateAt index: UInt)
    func candidateBarDidToggleExpand(_ bar: CandidateBarView)
    func candidateBarDidTapModeSwitch(_ bar: CandidateBarView)
    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView)
    func candidateBarNeedsMoreCandidates(_ bar: CandidateBarView)
    func candidateBarDidToggleStatusPanel(_ bar: CandidateBarView)
    func candidateBar(_ bar: CandidateBarView, didTapToolbarAction action: ToolbarAction)
    func candidateBarDidTapDismissKeyboard(_ bar: CandidateBarView)
    func candidateBar(_ bar: CandidateBarView, didTapPasswordDigit digit: String)
    func candidateBarDidCollapsePasswordNumberRow(_ bar: CandidateBarView)
}

/// 键盘顶部栏（保持 32pt 高度不变，对齐安卓 KawaiiBarComponent / IdleUi / ButtonsBarUi / NumberRow）：
/// - 候选非空时：横向滚动候选词 + 右侧 Material Symbols `expand_more` 按钮（150ms 旋转 0°↔180°）；
/// - 候选为空且处于密码框（开启快捷数字行）时：显示 `1`~`0` 快捷数字行 + 右侧收起按钮；
/// - 候选为空时：最左九宫格菜单（打开状态面板时变为 `×`）、中间 5 个工具按钮（翻译/撤销/剪贴板/表情/设置，受 `expandToolbar` 控制；有 Toast 时临时替换为居中提示文字）、最右收起键盘按钮。
final class CandidateBarView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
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

    private var isAnyOverlayPanelOpen: Bool {
        isStatusPanelOpen || isClipboardPanelOpen
    }

    var expandToolbar: Bool = true {
        didSet {
            guard oldValue != expandToolbar else { return }
            updateIdleCenterVisibility()
        }
    }

    var showPasswordNumberRow: Bool = false {
        didSet {
            guard oldValue != showPasswordNumberRow else { return }
            updateVisibility(animated: !disableAnimation)
        }
    }

    var disableAnimation: Bool = false

    private var candidates: [RimeCandidateItem] = []
    private var hasMoreCandidates: Bool = false
    private var wasShowingCandidates: Bool = false
    private var toastTimer: Timer?
    private var persistentStatusText: String?

    // 候选态视图
    private let collectionView: UICollectionView
    private let expandButton = ToolCircleButton()
    private let modeButton = UIButton(type: .system)

    // 空闲工具栏视图（对齐 IdleUi + ButtonsBarUi）
    private let idleBarView = UIView()
    private let menuButton = ToolCircleButton()
    private let dismissButton = ToolCircleButton()
    private let buttonsStack = UIStackView()
    private let translateButton = ToolCircleButton()
    private let undoButton = ToolCircleButton()
    private let clipboardButton = ToolCircleButton()
    private let emojiButton = ToolCircleButton()
    private let settingsButton = ToolCircleButton()
    private let statusLabel = UILabel()

    // 密码框快捷数字行视图（对齐 IdleUi.NumberRow）
    private let passwordNumberRow = UIView()
    private let passwordDigitsStack = UIStackView()
    private let passwordCollapseButton = ToolCircleButton()
    private var passwordDigitButtons: [UIButton] = []

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.scrollDirection = .horizontal
        layout.minimumInteritemSpacing = 0
        layout.minimumLineSpacing = 0
        layout.sectionInset = UIEdgeInsets(top: 0, left: 4, bottom: 0, right: 4)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear

        setupCandidateViews()
        setupIdleBarViews()
        setupPasswordNumberRow()
        applyTheme()
        updateVisibility(animated: false)
    }

    required init?(coder: NSCoder) { fatalError() }

    private func setupCandidateViews() {
        collectionView.backgroundColor = .clear
        collectionView.showsHorizontalScrollIndicator = false
        collectionView.alwaysBounceHorizontal = true
        collectionView.dataSource = self
        collectionView.delegate = self
        collectionView.register(CandidateBarCell.self, forCellWithReuseIdentifier: CandidateBarCell.reuseID)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(collectionView)

        expandButton.translatesAutoresizingMaskIntoConstraints = false
        expandButton.addTarget(self, action: #selector(handleExpandTap), for: .touchUpInside)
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

    private func setupIdleBarViews() {
        idleBarView.backgroundColor = .clear
        idleBarView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(idleBarView)

        menuButton.translatesAutoresizingMaskIntoConstraints = false
        menuButton.accessibilityLabel = "功能面板"
        menuButton.addTarget(self, action: #selector(handleMenuTap), for: .touchUpInside)
        idleBarView.addSubview(menuButton)

        dismissButton.translatesAutoresizingMaskIntoConstraints = false
        dismissButton.accessibilityLabel = "收起键盘"
        dismissButton.addTarget(self, action: #selector(handleDismissTap), for: .touchUpInside)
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

            dismissButton.trailingAnchor.constraint(equalTo: idleBarView.trailingAnchor, constant: -4),
            dismissButton.topAnchor.constraint(equalTo: idleBarView.topAnchor),
            dismissButton.bottomAnchor.constraint(equalTo: idleBarView.bottomAnchor),
            dismissButton.widthAnchor.constraint(equalToConstant: 38),

            buttonsStack.leadingAnchor.constraint(equalTo: menuButton.trailingAnchor, constant: 4),
            buttonsStack.trailingAnchor.constraint(equalTo: dismissButton.leadingAnchor, constant: -4),
            buttonsStack.topAnchor.constraint(equalTo: idleBarView.topAnchor),
            buttonsStack.bottomAnchor.constraint(equalTo: idleBarView.bottomAnchor),

            statusLabel.leadingAnchor.constraint(equalTo: menuButton.trailingAnchor, constant: 6),
            statusLabel.trailingAnchor.constraint(equalTo: dismissButton.leadingAnchor, constant: -6),
            statusLabel.centerYAnchor.constraint(equalTo: idleBarView.centerYAnchor),
        ])
    }

    private func setupPasswordNumberRow() {
        passwordNumberRow.backgroundColor = .clear
        passwordNumberRow.isHidden = true
        passwordNumberRow.translatesAutoresizingMaskIntoConstraints = false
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
            passwordDigitsStack.topAnchor.constraint(equalTo: passwordNumberRow.topAnchor, constant: 2),
            passwordDigitsStack.bottomAnchor.constraint(equalTo: passwordNumberRow.bottomAnchor, constant: -2),
        ])
    }

    func updateCandidates(_ items: [RimeCandidateItem], hasMore: Bool, resetScroll: Bool) {
        candidates = items
        hasMoreCandidates = hasMore
        updateVisibility(animated: !disableAnimation)
        collectionView.reloadData()
        if resetScroll && !items.isEmpty {
            collectionView.setContentOffset(.zero, animated: false)
        }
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
        if showingToast {
            statusLabel.isHidden = false
            buttonsStack.isHidden = true
        } else if showingPersistent {
            statusLabel.text = persistentStatusText
            statusLabel.isHidden = false
            buttonsStack.isHidden = true
        } else {
            statusLabel.text = nil
            statusLabel.isHidden = true
            buttonsStack.isHidden = !expandToolbar
        }
    }

    /// 对齐安卓 KawaiiBarComponent ViewAnimator：候选栏淡入 120ms、淡出 90ms
    private func updateVisibility(animated: Bool) {
        let hasCandidates = !candidates.isEmpty && !isAnyOverlayPanelOpen
        let showNumRow = !hasCandidates && !isAnyOverlayPanelOpen && showPasswordNumberRow
        let changed = (hasCandidates != wasShowingCandidates)
        wasShowingCandidates = hasCandidates

        modeButton.isHidden = true
        if hasCandidates {
            passwordNumberRow.isHidden = true
            idleBarView.isHidden = true
            if animated && changed {
                collectionView.layer.removeAllAnimations()
                expandButton.layer.removeAllAnimations()
                collectionView.isHidden = false
                expandButton.isHidden = false
                collectionView.alpha = 0
                expandButton.alpha = 0
                UIView.animate(withDuration: 0.12, delay: 0, options: [.beginFromCurrentState, .curveEaseOut]) {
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
                UIView.animate(withDuration: 0.09, delay: 0, options: [.beginFromCurrentState, .curveEaseIn]) {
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

            if showNumRow {
                passwordNumberRow.isHidden = false
                idleBarView.isHidden = true
            } else {
                passwordNumberRow.isHidden = true
                idleBarView.isHidden = false
                updateIdleCenterVisibility()
            }
        }
    }

    private func updateMenuIcon() {
        let theme = KeyStyle.theme(isDark)
        let icon: MaterialIcon = isAnyOverlayPanelOpen ? .close : .gridView
        menuButton.configure(icon: icon, iconSize: 20, theme: theme)
        menuButton.accessibilityLabel = isAnyOverlayPanelOpen ? "关闭面板" : "打开功能面板"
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
        expandButton.configure(icon: .expandMore, iconSize: 22, theme: theme)
        updateMenuIcon()
        dismissButton.configure(icon: .arrowDropDown, iconSize: 22, theme: theme)
        translateButton.configure(icon: .translate, iconSize: 19, theme: theme)
        undoButton.configure(icon: .undo, iconSize: 19, theme: theme)
        clipboardButton.configure(icon: .contentPaste, iconSize: 19, theme: theme)
        emojiButton.configure(icon: .sentimentSatisfied, iconSize: 19, theme: theme)
        settingsButton.configure(icon: .settings, iconSize: 19, theme: theme)
        passwordCollapseButton.configure(icon: .close, iconSize: 17, theme: theme)
        for btn in passwordDigitButtons {
            btn.setTitleColor(theme.keyText, for: .normal)
            btn.backgroundColor = theme.keyBackground.withAlphaComponent(isDark ? 0.65 : 0.8)
        }
        statusLabel.textColor = theme.candidateComment
        collectionView.reloadData()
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

    @objc private func handleMenuTap() {
        delegate?.candidateBarDidToggleStatusPanel(self)
    }

    @objc private func handleDismissTap() {
        delegate?.candidateBarDidTapDismissKeyboard(self)
    }

    @objc private func handleTranslateTap() {
        delegate?.candidateBar(self, didTapToolbarAction: .translate)
    }

    @objc private func handleUndoTap() {
        delegate?.candidateBar(self, didTapToolbarAction: .undo)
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

    @objc private func handlePasswordDigitTap(_ sender: UIButton) {
        guard let title = sender.title(for: .normal), !title.isEmpty else { return }
        delegate?.candidateBar(self, didTapPasswordDigit: title)
    }

    @objc private func handlePasswordCollapseTap() {
        delegate?.candidateBarDidCollapsePasswordNumberRow(self)
    }

    // MARK: UICollectionViewDataSource & Delegate

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        candidates.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: CandidateBarCell.reuseID, for: indexPath) as! CandidateBarCell
        let item = candidates[indexPath.item]
        let showDivider = indexPath.item < candidates.count - 1
        cell.configure(text: item.text, comment: item.comment, showDivider: showDivider, dark: isDark)

        // 接近尾部时自动触发分页加载更多候选
        if hasMoreCandidates && indexPath.item >= candidates.count - 5 {
            delegate?.candidateBarNeedsMoreCandidates(self)
        }
        return cell
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.item < candidates.count else { return }
        delegate?.candidateBar(self, didSelectCandidateAt: candidates[indexPath.item].index)
    }

    func collectionView(_ collectionView: UICollectionView,
                        layout collectionViewLayout: UICollectionViewLayout,
                        sizeForItemAt indexPath: IndexPath) -> CGSize {
        let item = candidates[indexPath.item]
        let width = CandidateBarCell.preferredWidth(text: item.text, comment: item.comment)
        return CGSize(width: width, height: KeyStyle.candidateBarHeight)
    }
}

/// 对齐安卓 ToolButton：圆形按下高亮（keyPressHighlightColor）+ 可独立旋转的 Material Symbols 图标
private final class ToolCircleButton: UIControl {
    let iconImageView = UIImageView()
    private let highlightCircle = UIView()
    private var highlightColor: UIColor = .clear

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear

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
        let diameter = min(bounds.width, bounds.height) - 2
        highlightCircle.bounds = CGRect(x: 0, y: 0, width: diameter, height: diameter)
        highlightCircle.center = CGPoint(x: bounds.midX, y: bounds.midY)
        highlightCircle.layer.cornerRadius = diameter / 2

        let savedTransform = iconImageView.transform
        iconImageView.transform = .identity
        iconImageView.frame = bounds
        iconImageView.transform = savedTransform
    }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: isHighlighted ? 0.06 : 0.14, delay: 0, options: [.beginFromCurrentState]) {
                self.highlightCircle.alpha = self.isHighlighted ? 1 : 0
            }
        }
    }

    func configure(icon: MaterialIcon, iconSize: CGFloat, theme: IfboardTheme) {
        iconImageView.image = MaterialIcons.image(icon, size: iconSize, color: theme.keyText)
        highlightColor = theme.keyPressHighlight
        highlightCircle.backgroundColor = highlightColor
    }
}

/// 单个候选词单元：严格对齐安卓 CandidateItemUi.kt + FlexboxVerticalDecoration.kt
private final class CandidateBarCell: UICollectionViewCell {
    static let reuseID = "CandidateBarCell"

    private let stack = UIStackView()
    private let textLabel = UILabel()
    private let commentLabel = UILabel()
    private let dividerView = UIView()
    private var pressHighlightColor: UIColor = .clear

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.backgroundColor = .clear

        stack.axis = .horizontal
        stack.alignment = .firstBaseline
        stack.spacing = 3
        stack.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(stack)

        textLabel.lineBreakMode = .byTruncatingTail
        textLabel.adjustsFontSizeToFitWidth = true
        textLabel.minimumScaleFactor = 0.78
        commentLabel.lineBreakMode = .byTruncatingTail
        stack.addArrangedSubview(textLabel)
        stack.addArrangedSubview(commentLabel)

        dividerView.translatesAutoresizingMaskIntoConstraints = false
        dividerView.isUserInteractionEnabled = false
        contentView.addSubview(dividerView)

        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: contentView.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: contentView.centerYAnchor),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: contentView.leadingAnchor, constant: 10),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: contentView.trailingAnchor, constant: -10),

            dividerView.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            dividerView.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 6),
            dividerView.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -6),
            dividerView.widthAnchor.constraint(equalToConstant: 1),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            contentView.backgroundColor = isHighlighted ? pressHighlightColor : .clear
        }
    }

    func configure(text: String, comment: String?, showDivider: Bool, dark: Bool) {
        let theme = KeyStyle.theme(dark)
        pressHighlightColor = theme.keyPressHighlight
        contentView.backgroundColor = isHighlighted ? pressHighlightColor : .clear

        textLabel.font = KeyStyle.candidateFont
        textLabel.text = text
        textLabel.textColor = theme.candidateText

        commentLabel.font = KeyStyle.candidateCommentFont
        if let comment, !comment.isEmpty {
            commentLabel.text = comment
            commentLabel.textColor = theme.candidateComment
            commentLabel.isHidden = false
        } else {
            commentLabel.text = nil
            commentLabel.isHidden = true
        }

        dividerView.backgroundColor = theme.divider.withAlphaComponent(dark ? 0.65 : 0.85)
        dividerView.isHidden = !showDivider
    }

    static func preferredWidth(text: String, comment: String?) -> CGFloat {
        let font = KeyStyle.candidateFont
        var width = (text as NSString).size(withAttributes: [.font: font]).width
        if let comment, !comment.isEmpty {
            let cw = (comment as NSString).size(withAttributes: [.font: KeyStyle.candidateCommentFont]).width
            width += 3 + min(cw, 72)
        }
        // 对齐安卓 HorizontalCandidateViewAdapter：minimumWidth = 40dp, horizontalPadding = 10dp×2
        return max(40, ceil(width) + 21)
    }
}
