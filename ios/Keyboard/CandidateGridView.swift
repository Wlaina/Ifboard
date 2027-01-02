import UIKit

protocol CandidateGridViewDelegate: AnyObject {
    func candidateGrid(_ grid: CandidateGridView, didSelectCandidate item: CandidateDisplayItem)
    func candidateGrid(_ grid: CandidateGridView, didLongPressCandidate item: CandidateDisplayItem)
    func candidateGridNeedsMoreCandidates(_ grid: CandidateGridView)
}

/// 展开后的多行候选词网格：外观对齐安卓 GridExpandedCandidateWindow / CandidateItemUi / GridDecoration。
/// 透明背景以透出系统液态玻璃底板（展开时由 KeyboardViewController 隐藏按键层并以安卓过渡动画切换）。
final class CandidateGridView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    weak var delegate: CandidateGridViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    /// 每行基础列数（对齐安卓 `expandedCandidateGridSpanCount`，默认竖屏 6 / 横屏 8，范围 4...12）
    var spanCount: Int = 6 {
        didSet {
            let clamped = min(12, max(4, spanCount))
            if spanCount != clamped { spanCount = clamped }
            guard oldValue != spanCount else { return }
            collectionView.collectionViewLayout.invalidateLayout()
        }
    }

    var style: ExpandedCandidateStyle = .grid {
        didSet { if oldValue != style { collectionView.collectionViewLayout.invalidateLayout() } }
    }

    private var candidates: [CandidateDisplayItem] = []
    private var cachedItemWidths: [CGFloat] = []
    private var hasMoreCandidates: Bool = false
    private var pendingMoreRequest: Bool = false
    private var currentTheme: IfboardTheme = KeyStyle.theme(false)
    private var lastLayoutWidth: CGFloat = 0
    private let collectionView: CandidateTapCollectionView

    override init(frame: CGRect) {
        let layout = LeftAlignedCandidateFlowLayout()
        layout.minimumInteritemSpacing = 0
        layout.minimumLineSpacing = 2
        layout.sectionInset = UIEdgeInsets(top: 4, left: 4, bottom: 8, right: 4)
        collectionView = CandidateTapCollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false

        collectionView.backgroundColor = .clear
        collectionView.alwaysBounceVertical = true
        collectionView.showsVerticalScrollIndicator = false
        collectionView.delaysContentTouches = false
        collectionView.allowsSelection = false
        collectionView.dataSource = self
        collectionView.delegate = self
        collectionView.register(CandidateGridCell.self, forCellWithReuseIdentifier: CandidateGridCell.reuseID)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        collectionView.itemAtIndex = { [weak self] index in
            guard let self, index >= 0, index < self.candidates.count else { return nil }
            return self.candidates[index]
        }
        collectionView.onSelectItem = { [weak self] item in
            guard let self else { return }
            self.delegate?.candidateGrid(self, didSelectCandidate: item)
        }
        collectionView.onFlushDeferredRefresh = { [weak self] deferred in
            guard let self else { return }
            self.applyCandidateUpdate(deferred.items, hasMore: deferred.hasMore, resetScroll: deferred.resetScroll)
        }
        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleCandidateLongPress(_:)))
        longPress.minimumPressDuration = 0.42
        longPress.delaysTouchesBegan = false
        longPress.delaysTouchesEnded = false
        collectionView.addGestureRecognizer(longPress)
        addSubview(collectionView)

        NSLayoutConstraint.activate([
            collectionView.leadingAnchor.constraint(equalTo: leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: trailingAnchor),
            collectionView.topAnchor.constraint(equalTo: topAnchor),
            collectionView.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])

        applyTheme()
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        if abs(bounds.width - lastLayoutWidth) > 0.5 {
            lastLayoutWidth = bounds.width
            collectionView.collectionViewLayout.invalidateLayout()
        }
    }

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
            cachedItemWidths.append(contentsOf: appended.map {
                CandidateGridCell.preferredWidth(text: $0.text, comment: $0.comment)
            })
            let newPaths = (oldCount..<items.count).map { IndexPath(item: $0, section: 0) }
            UIView.performWithoutAnimation {
                collectionView.insertItems(at: newPaths)
            }
            return
        }

        collectionView.cancelActiveTouch()
        candidates = items
        hasMoreCandidates = hasMore
        cachedItemWidths = items.map {
            CandidateGridCell.preferredWidth(text: $0.text, comment: $0.comment)
        }
        UIView.performWithoutAnimation {
            collectionView.reloadData()
            if resetScroll {
                collectionView.setContentOffset(.zero, animated: false)
            }
        }
    }

    func refreshTheme() {
        applyTheme()
    }

    func refreshCandidateFont() {
        cachedItemWidths = candidates.map {
            CandidateGridCell.preferredWidth(text: $0.text, comment: $0.comment)
        }
        collectionView.collectionViewLayout.invalidateLayout()
        if !candidates.isEmpty {
            collectionView.reloadData()
        }
    }

    private func applyTheme() {
        currentTheme = KeyStyle.theme(isDark)
        backgroundColor = .clear
        if !candidates.isEmpty {
            collectionView.reloadData()
        }
    }

    // MARK: UICollectionViewDataSource & Delegate

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        candidates.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: CandidateGridCell.reuseID, for: indexPath) as! CandidateGridCell
        let item = candidates[indexPath.item]
        cell.configure(
            text: item.text,
            comment: item.comment,
            showDivider: indexPath.item < candidates.count - 1,
            theme: currentTheme
        )
        cell.onAccessibilityActivate = { [weak self] in
            guard let self else { return }
            self.delegate?.candidateGrid(self, didSelectCandidate: item)
        }

        if hasMoreCandidates && !pendingMoreRequest && indexPath.item >= candidates.count - 12 {
            pendingMoreRequest = true
            DispatchQueue.main.async { [weak self] in
                guard let self, self.pendingMoreRequest else { return }
                self.pendingMoreRequest = false
                self.delegate?.candidateGridNeedsMoreCandidates(self)
            }
        }
        return cell
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.item < candidates.count else { return }
        delegate?.candidateGrid(self, didSelectCandidate: candidates[indexPath.item])
    }

    @objc private func handleCandidateLongPress(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began else { return }
        let pt = gesture.location(in: collectionView)
        guard let ip = collectionView.indexPathForItem(at: pt),
              ip.item >= 0, ip.item < candidates.count else { return }
        let item = candidates[ip.item]
        if case .rime = item.source {
            delegate?.candidateGrid(self, didLongPressCandidate: item)
        }
    }

    func collectionView(_ collectionView: UICollectionView,
                        layout collectionViewLayout: UICollectionViewLayout,
                        sizeForItemAt indexPath: IndexPath) -> CGSize {
        let item = candidates[indexPath.item]
        let available = max(120, collectionView.bounds.width - 8)
        // 每行按配置的列数对齐（对齐安卓默认竖屏 6 列 / 横屏 8 列），长词自动跨多列
        let colsTotal = max(4, min(12, spanCount))
        let colUnit = floor(available / CGFloat(colsTotal))
        let needed: CGFloat
        if indexPath.item < cachedItemWidths.count {
            needed = cachedItemWidths[indexPath.item]
        } else {
            needed = CandidateGridCell.preferredWidth(text: item.text, comment: item.comment)
        }
        let rowH = CandidateFontMetrics.gridRowHeight(for: KeyStyle.candidateFontSize)
        if style == .flow { return CGSize(width: min(available, max(44, needed)), height: rowH) }
        let width: CGFloat
        if needed <= colUnit {
            width = colUnit
        } else {
            let cols = min(CGFloat(colsTotal), max(2, ceil(needed / colUnit)))
            width = min(available, cols * colUnit)
        }
        return CGSize(width: width, height: rowH)
    }
}

private final class CandidateGridCell: UICollectionViewCell {
    static let reuseID = "CandidateGridCell"

    private let stack = UIStackView()
    private let textLabel = UILabel()
    private let commentLabel = UILabel()
    private let rightDivider = UIView()
    private var pressHighlightColor: UIColor = .clear
    var onAccessibilityActivate: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.backgroundColor = .clear
        contentView.layer.cornerRadius = 6

        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 1
        stack.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(stack)

        textLabel.textAlignment = .center
        textLabel.lineBreakMode = .byTruncatingTail
        textLabel.adjustsFontSizeToFitWidth = true
        textLabel.minimumScaleFactor = 0.78
        commentLabel.textAlignment = .center
        commentLabel.lineBreakMode = .byTruncatingTail
        stack.addArrangedSubview(textLabel)
        stack.addArrangedSubview(commentLabel)

        rightDivider.translatesAutoresizingMaskIntoConstraints = false
        rightDivider.isUserInteractionEnabled = false
        contentView.addSubview(rightDivider)

        NSLayoutConstraint.activate([
            stack.centerYAnchor.constraint(equalTo: contentView.centerYAnchor),
            stack.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 6),
            stack.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -6),

            rightDivider.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            rightDivider.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 8),
            rightDivider.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -8),
            rightDivider.widthAnchor.constraint(equalToConstant: 1),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            contentView.backgroundColor = isHighlighted ? pressHighlightColor : .clear
        }
    }

    override func accessibilityActivate() -> Bool {
        guard let onAccessibilityActivate else { return super.accessibilityActivate() }
        onAccessibilityActivate()
        return true
    }

    func configure(text: String, comment: String?, showDivider: Bool, theme: IfboardTheme) {
        pressHighlightColor = theme.keyPressHighlight
        contentView.backgroundColor = isHighlighted ? pressHighlightColor : .clear

        textLabel.font = KeyStyle.candidateFont
        textLabel.text = text
        textLabel.textColor = theme.candidateText

        commentLabel.font = GboardFont.font(ofSize: 10)
        if let comment, !comment.isEmpty {
            commentLabel.text = comment
            commentLabel.textColor = theme.candidateComment
            commentLabel.isHidden = false
        } else if !commentLabel.isHidden {
            commentLabel.text = nil
            commentLabel.isHidden = true
        }

        rightDivider.backgroundColor = theme.divider.withAlphaComponent(theme.isDark ? 0.55 : 0.75)
        rightDivider.isHidden = !showDivider
    }

    static func preferredWidth(text: String, comment: String?) -> CGFloat {
        let tw = (text as NSString).size(withAttributes: [.font: KeyStyle.candidateFont]).width
        let cw = (comment.map { ($0 as NSString).size(withAttributes: [.font: GboardFont.font(ofSize: 10)]).width } ?? 0)
        return ceil(max(tw, min(cw, 90))) + 18
    }
}

/// 左对齐的多行流式布局，避免 FlowLayout 在最后一行拉大间距。
private final class LeftAlignedCandidateFlowLayout: UICollectionViewFlowLayout {
    override func layoutAttributesForElements(in rect: CGRect) -> [UICollectionViewLayoutAttributes]? {
        guard let attrs = super.layoutAttributesForElements(in: rect) else { return nil }
        let copies = attrs.map { $0.copy() as! UICollectionViewLayoutAttributes }
        var leftMargin = sectionInset.left
        var currentY: CGFloat = -1

        for attr in copies where attr.representedElementCategory == .cell {
            if abs(attr.frame.origin.y - currentY) > 1 {
                leftMargin = sectionInset.left
                currentY = attr.frame.origin.y
            }
            attr.frame.origin.x = leftMargin
            leftMargin += attr.frame.width + minimumInteritemSpacing
        }
        return copies
    }
}
