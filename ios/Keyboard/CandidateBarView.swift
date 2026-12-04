import UIKit

protocol CandidateBarViewDelegate: AnyObject {
    func candidateBar(_ bar: CandidateBarView, didSelectCandidateAt index: UInt)
    func candidateBarDidToggleExpand(_ bar: CandidateBarView)
    func candidateBarDidTapModeSwitch(_ bar: CandidateBarView)
    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView)
    func candidateBarNeedsMoreCandidates(_ bar: CandidateBarView)
}

/// 键盘顶部的候选栏（32pt 高度保持不变，外观与交互对齐安卓 CandidateUi / CandidateItemUi / KawaiiBarComponent）：
/// - 候选为空时：只显示短暂状态提示（中/英切换放在键盘底排）；
/// - 候选非空时：横向滚动候选词（Google Sans 20pt + 右侧 1pt 竖分隔线 + keyPressHighlightColor 按下高亮），
///   右侧为 Material Symbols `expand_more` 按钮，展开/收起时 150ms 旋转 0°↔180°。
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
            updateExpandButtonRotation(animated: !expandButton.isHidden)
        }
    }

    private var candidates: [RimeCandidateItem] = []
    private var hasMoreCandidates: Bool = false
    private var wasShowingCandidates: Bool = false
    private var toastTimer: Timer?
    private var persistentStatusText: String?

    private let collectionView: UICollectionView
    private let expandButton = ToolCircleButton()
    private let modeButton = UIButton(type: .system)
    private let statusLabel = UILabel()

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.scrollDirection = .horizontal
        layout.minimumInteritemSpacing = 0
        layout.minimumLineSpacing = 0
        layout.sectionInset = UIEdgeInsets(top: 0, left: 4, bottom: 0, right: 4)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear

        setupViews()
        applyTheme()
        updateVisibility(animated: false)
    }

    required init?(coder: NSCoder) { fatalError() }

    private func setupViews() {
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

        // 保留隐藏的 modeButton 与代理方法签名兼容，中/英切换已对齐安卓放在底排
        modeButton.translatesAutoresizingMaskIntoConstraints = false
        modeButton.isHidden = true
        modeButton.addTarget(self, action: #selector(handleModeTap), for: .touchUpInside)
        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleModeLongPress(_:)))
        longPress.minimumPressDuration = 0.45
        modeButton.addGestureRecognizer(longPress)
        addSubview(modeButton)

        statusLabel.translatesAutoresizingMaskIntoConstraints = false
        statusLabel.font = GboardFont.font(ofSize: 13)
        statusLabel.textAlignment = .center
        statusLabel.isHidden = true
        addSubview(statusLabel)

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

            statusLabel.centerXAnchor.constraint(equalTo: centerXAnchor),
            statusLabel.centerYAnchor.constraint(equalTo: centerYAnchor),
            statusLabel.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 12),
            statusLabel.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -12),
        ])

        updateModeButtonTitle()
        updateExpandButtonRotation(animated: false)
    }

    func updateCandidates(_ items: [RimeCandidateItem], hasMore: Bool, resetScroll: Bool) {
        candidates = items
        hasMoreCandidates = hasMore
        updateVisibility(animated: true)
        collectionView.reloadData()
        if resetScroll && !items.isEmpty {
            collectionView.setContentOffset(.zero, animated: false)
        }
    }

    /// 持续性状态文本（例如首次加载词库提示），传 nil 清除
    func setPersistentStatus(_ text: String?) {
        persistentStatusText = text
        if toastTimer == nil {
            refreshStatusLabel()
        }
    }

    /// 短暂 toast 提示（例如长按切换全拼/小鹤双拼）
    func showToast(_ text: String, duration: TimeInterval = 1.6) {
        toastTimer?.invalidate()
        statusLabel.text = text
        statusLabel.isHidden = !candidates.isEmpty
        toastTimer = Timer.scheduledTimer(withTimeInterval: duration, repeats: false) { [weak self] _ in
            guard let self else { return }
            self.toastTimer?.invalidate()
            self.toastTimer = nil
            self.refreshStatusLabel()
        }
    }

    private func refreshStatusLabel() {
        if let text = persistentStatusText, !text.isEmpty, candidates.isEmpty {
            statusLabel.text = text
            statusLabel.isHidden = false
        } else {
            statusLabel.text = nil
            statusLabel.isHidden = true
        }
    }

    /// 对齐安卓 KawaiiBarComponent ViewAnimator：候选栏淡入 120ms、淡出 90ms
    private func updateVisibility(animated: Bool) {
        let hasCandidates = !candidates.isEmpty
        let changed = (hasCandidates != wasShowingCandidates)
        wasShowingCandidates = hasCandidates

        modeButton.isHidden = true
        if hasCandidates {
            statusLabel.isHidden = true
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
                    if self.candidates.isEmpty {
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
            if toastTimer == nil {
                refreshStatusLabel()
            } else {
                statusLabel.isHidden = false
            }
        }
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

    private func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        expandButton.configure(icon: .expandMore, iconSize: 22, theme: theme)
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
