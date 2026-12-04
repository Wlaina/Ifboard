import UIKit

protocol CandidateBarViewDelegate: AnyObject {
    func candidateBar(_ bar: CandidateBarView, didSelectCandidateAt index: UInt)
    func candidateBarDidToggleExpand(_ bar: CandidateBarView)
    func candidateBarDidTapModeSwitch(_ bar: CandidateBarView)
    func candidateBarDidLongPressModeSwitch(_ bar: CandidateBarView)
    func candidateBarNeedsMoreCandidates(_ bar: CandidateBarView)
}

/// 键盘顶部的候选栏（32pt 高，与 4pt topInset 合计 36pt，加上系统顶部留白对齐原生 52pt）：
/// - 候选为空时：只显示短暂状态提示。中/英切换照安卓版放在键盘底排，不在候选栏上（用户要求）；
/// - 候选非空时：横向滚动候选词，右侧显示展开/收起多行候选网格按钮。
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
        didSet { updateExpandButtonIcon() }
    }

    private var candidates: [RimeCandidateItem] = []
    private var hasMoreCandidates: Bool = false
    private var toastTimer: Timer?
    private var persistentStatusText: String?

    private let collectionView: UICollectionView
    private let expandButton = UIButton(type: .system)
    private let expandSeparator = UIView()
    private let bottomSeparator = UIView()
    private let modeButton = UIButton(type: .system)
    private let statusLabel = UILabel()

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.scrollDirection = .horizontal
        layout.minimumInteritemSpacing = 2
        layout.minimumLineSpacing = 2
        layout.sectionInset = UIEdgeInsets(top: 0, left: 6, bottom: 0, right: 6)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear

        setupViews()
        applyTheme()
        updateVisibility()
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

        expandSeparator.translatesAutoresizingMaskIntoConstraints = false
        addSubview(expandSeparator)

        expandButton.translatesAutoresizingMaskIntoConstraints = false
        expandButton.addTarget(self, action: #selector(handleExpandTap), for: .touchUpInside)
        addSubview(expandButton)

        modeButton.translatesAutoresizingMaskIntoConstraints = false
        modeButton.titleLabel?.font = UIFont.systemFont(ofSize: 14, weight: .medium)
        modeButton.layer.cornerRadius = 6
        modeButton.contentEdgeInsets = UIEdgeInsets(top: 2, left: 9, bottom: 2, right: 9)
        modeButton.addTarget(self, action: #selector(handleModeTap), for: .touchUpInside)
        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleModeLongPress(_:)))
        longPress.minimumPressDuration = 0.45
        modeButton.addGestureRecognizer(longPress)
        addSubview(modeButton)

        statusLabel.translatesAutoresizingMaskIntoConstraints = false
        statusLabel.font = UIFont.systemFont(ofSize: 13, weight: .regular)
        statusLabel.textAlignment = .center
        statusLabel.isHidden = true
        addSubview(statusLabel)

        bottomSeparator.translatesAutoresizingMaskIntoConstraints = false
        bottomSeparator.isHidden = true   // 原生键盘候选栏和按键之间没有分隔线
        addSubview(bottomSeparator)

        NSLayoutConstraint.activate([
            expandButton.trailingAnchor.constraint(equalTo: trailingAnchor),
            expandButton.topAnchor.constraint(equalTo: topAnchor),
            expandButton.bottomAnchor.constraint(equalTo: bottomAnchor),
            expandButton.widthAnchor.constraint(equalToConstant: 44),

            expandSeparator.trailingAnchor.constraint(equalTo: expandButton.leadingAnchor),
            expandSeparator.centerYAnchor.constraint(equalTo: centerYAnchor),
            expandSeparator.widthAnchor.constraint(equalToConstant: 0.5),
            expandSeparator.heightAnchor.constraint(equalToConstant: 18),

            collectionView.leadingAnchor.constraint(equalTo: leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: expandSeparator.leadingAnchor),
            collectionView.topAnchor.constraint(equalTo: topAnchor),
            collectionView.bottomAnchor.constraint(equalTo: bottomAnchor),

            modeButton.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 8),
            modeButton.centerYAnchor.constraint(equalTo: centerYAnchor),
            modeButton.heightAnchor.constraint(equalToConstant: 24),
            modeButton.widthAnchor.constraint(greaterThanOrEqualToConstant: 40),

            statusLabel.centerXAnchor.constraint(equalTo: centerXAnchor),
            statusLabel.centerYAnchor.constraint(equalTo: centerYAnchor),
            statusLabel.leadingAnchor.constraint(greaterThanOrEqualTo: modeButton.trailingAnchor, constant: 8),
            statusLabel.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -8),

            bottomSeparator.leadingAnchor.constraint(equalTo: leadingAnchor),
            bottomSeparator.trailingAnchor.constraint(equalTo: trailingAnchor),
            bottomSeparator.bottomAnchor.constraint(equalTo: bottomAnchor),
            bottomSeparator.heightAnchor.constraint(equalToConstant: 0.5),
        ])

        updateModeButtonTitle()
        updateExpandButtonIcon()
    }

    func updateCandidates(_ items: [RimeCandidateItem], hasMore: Bool, resetScroll: Bool) {
        candidates = items
        hasMoreCandidates = hasMore
        updateVisibility()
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

    private func updateVisibility() {
        let hasCandidates = !candidates.isEmpty
        collectionView.isHidden = !hasCandidates
        expandButton.isHidden = !hasCandidates
        expandSeparator.isHidden = !hasCandidates
        modeButton.isHidden = true   // 中/英在底排，候选栏不再放切换按钮
        if hasCandidates {
            statusLabel.isHidden = true
        } else if toastTimer == nil {
            refreshStatusLabel()
        } else {
            statusLabel.isHidden = false
        }
    }

    private func updateModeButtonTitle() {
        modeButton.setTitle(isAsciiMode ? "英" : "中", for: .normal)
    }

    private func updateExpandButtonIcon() {
        let cfg = UIImage.SymbolConfiguration(pointSize: 15, weight: .medium)
        let img = UIImage(systemName: isExpanded ? "chevron.up" : "chevron.down", withConfiguration: cfg)
        expandButton.setImage(img, for: .normal)
    }

    private func applyTheme() {
        let fg = KeyStyle.text(isDark)
        let sep = isDark ? UIColor(white: 1.0, alpha: 0.16) : UIColor(white: 0.0, alpha: 0.12)
        expandButton.tintColor = fg.withAlphaComponent(0.8)
        expandSeparator.backgroundColor = sep
        bottomSeparator.backgroundColor = sep.withAlphaComponent(0.6)

        modeButton.setTitleColor(fg, for: .normal)
        modeButton.backgroundColor = KeyStyle.keyFill(isDark, pressed: false).withAlphaComponent(0.85)
        statusLabel.textColor = fg.withAlphaComponent(0.65)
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
        cell.configure(text: item.text, comment: item.comment, highlighted: indexPath.item == 0, dark: isDark)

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
        let width = CandidateBarCell.preferredWidth(text: item.text, comment: item.comment, highlighted: indexPath.item == 0)
        return CGSize(width: width, height: KeyStyle.candidateBarHeight - 2)
    }
}

private final class CandidateBarCell: UICollectionViewCell {
    static let reuseID = "CandidateBarCell"

    private static let textFont = UIFont.systemFont(ofSize: 18, weight: .regular)
    private static let highlightedFont = UIFont.systemFont(ofSize: 18, weight: .medium)
    private static let commentFont = UIFont.systemFont(ofSize: 11, weight: .regular)

    private let stack = UIStackView()
    private let textLabel = UILabel()
    private let commentLabel = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.layer.cornerRadius = 7

        stack.axis = .horizontal
        stack.alignment = .firstBaseline
        stack.spacing = 3
        stack.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(stack)

        textLabel.lineBreakMode = .byTruncatingTail
        commentLabel.font = Self.commentFont
        commentLabel.lineBreakMode = .byTruncatingTail
        stack.addArrangedSubview(textLabel)
        stack.addArrangedSubview(commentLabel)

        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: contentView.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: contentView.centerYAnchor),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: contentView.leadingAnchor, constant: 10),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: contentView.trailingAnchor, constant: -10),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            contentView.alpha = isHighlighted ? 0.55 : 1.0
        }
    }

    func configure(text: String, comment: String?, highlighted: Bool, dark: Bool) {
        let fg = KeyStyle.text(dark)
        textLabel.text = text
        textLabel.font = highlighted ? Self.highlightedFont : Self.textFont
        textLabel.textColor = fg

        if let comment, !comment.isEmpty {
            commentLabel.text = comment
            commentLabel.textColor = fg.withAlphaComponent(0.55)
            commentLabel.isHidden = false
        } else {
            commentLabel.text = nil
            commentLabel.isHidden = true
        }

        if highlighted {
            contentView.backgroundColor = dark ? UIColor(white: 1.0, alpha: 0.12) : UIColor(white: 0.0, alpha: 0.07)
        } else {
            contentView.backgroundColor = .clear
        }
    }

    static func preferredWidth(text: String, comment: String?, highlighted: Bool) -> CGFloat {
        let font = highlighted ? highlightedFont : textFont
        var width = (text as NSString).size(withAttributes: [.font: font]).width
        if let comment, !comment.isEmpty {
            let cw = (comment as NSString).size(withAttributes: [.font: commentFont]).width
            width += 3 + min(cw, 72)
        }
        return max(44, ceil(width) + 22)
    }
}
