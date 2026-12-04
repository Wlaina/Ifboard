import UIKit

protocol CandidateGridViewDelegate: AnyObject {
    func candidateGrid(_ grid: CandidateGridView, didSelectCandidateAt index: UInt)
    func candidateGridNeedsMoreCandidates(_ grid: CandidateGridView)
}

/// 展开后的多行候选词网格，覆盖在按键区域上方。
final class CandidateGridView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    weak var delegate: CandidateGridViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    private var candidates: [RimeCandidateItem] = []
    private var hasMoreCandidates: Bool = false
    private let collectionView: UICollectionView

    override init(frame: CGRect) {
        let layout = LeftAlignedCandidateFlowLayout()
        layout.minimumInteritemSpacing = 6
        layout.minimumLineSpacing = 6
        layout.sectionInset = UIEdgeInsets(top: 8, left: 8, bottom: 10, right: 8)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)

        collectionView.backgroundColor = .clear
        collectionView.alwaysBounceVertical = true
        collectionView.dataSource = self
        collectionView.delegate = self
        collectionView.register(CandidateGridCell.self, forCellWithReuseIdentifier: CandidateGridCell.reuseID)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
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

    func updateCandidates(_ items: [RimeCandidateItem], hasMore: Bool, resetScroll: Bool) {
        candidates = items
        hasMoreCandidates = hasMore
        collectionView.reloadData()
        if resetScroll {
            collectionView.setContentOffset(.zero, animated: false)
        }
    }

    private func applyTheme() {
        backgroundColor = KeyStyle.panel(isDark).withAlphaComponent(0.96)
        collectionView.reloadData()
    }

    // MARK: UICollectionViewDataSource & Delegate

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        candidates.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: CandidateGridCell.reuseID, for: indexPath) as! CandidateGridCell
        let item = candidates[indexPath.item]
        cell.configure(text: item.text, comment: item.comment, highlighted: indexPath.item == 0, dark: isDark)

        if hasMoreCandidates && indexPath.item >= candidates.count - 12 {
            delegate?.candidateGridNeedsMoreCandidates(self)
        }
        return cell
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.item < candidates.count else { return }
        delegate?.candidateGrid(self, didSelectCandidateAt: candidates[indexPath.item].index)
    }

    func collectionView(_ collectionView: UICollectionView,
                        layout collectionViewLayout: UICollectionViewLayout,
                        sizeForItemAt indexPath: IndexPath) -> CGSize {
        let item = candidates[indexPath.item]
        let available = max(120, collectionView.bounds.width - 16)
        // 每行基础按 5 列宽度对齐，长词自动占多列宽度
        let colUnit = floor((available - 4 * 6) / 5)
        let needed = CandidateGridCell.preferredWidth(text: item.text, comment: item.comment)
        let width: CGFloat
        if needed <= colUnit {
            width = colUnit
        } else {
            let cols = min(5, max(2, ceil((needed + 6) / (colUnit + 6))))
            width = min(available, cols * colUnit + (cols - 1) * 6)
        }
        return CGSize(width: width, height: 42)
    }
}

private final class CandidateGridCell: UICollectionViewCell {
    static let reuseID = "CandidateGridCell"

    private static let textFont = UIFont.systemFont(ofSize: 18, weight: .regular)
    private static let highlightedFont = UIFont.systemFont(ofSize: 18, weight: .medium)
    private static let commentFont = UIFont.systemFont(ofSize: 10, weight: .regular)

    private let stack = UIStackView()
    private let textLabel = UILabel()
    private let commentLabel = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.layer.cornerRadius = 8

        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 1
        stack.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(stack)

        textLabel.textAlignment = .center
        textLabel.lineBreakMode = .byTruncatingTail
        commentLabel.font = Self.commentFont
        commentLabel.textAlignment = .center
        commentLabel.lineBreakMode = .byTruncatingTail
        stack.addArrangedSubview(textLabel)
        stack.addArrangedSubview(commentLabel)

        NSLayoutConstraint.activate([
            stack.centerYAnchor.constraint(equalTo: contentView.centerYAnchor),
            stack.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 6),
            stack.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -6),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            contentView.alpha = isHighlighted ? 0.6 : 1.0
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

        contentView.backgroundColor = KeyStyle.keyFill(dark, pressed: highlighted)
    }

    static func preferredWidth(text: String, comment: String?) -> CGFloat {
        let tw = (text as NSString).size(withAttributes: [.font: highlightedFont]).width
        let cw = (comment.map { ($0 as NSString).size(withAttributes: [.font: commentFont]).width } ?? 0)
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
