import UIKit

protocol QuickPhrasePanelViewDelegate: AnyObject {
    func quickPhrasePanel(_ panel: QuickPhrasePanelView, didCommit content: String)
    func quickPhrasePanelDidTapManage(_ panel: QuickPhrasePanelView)
    func quickPhrasePanel(_ panel: QuickPhrasePanelView, showToast message: String)
    func quickPhrasePanelDidTriggerHaptic(_ panel: QuickPhrasePanelView)
    func quickPhrasePanelDidMutateStore(_ panel: QuickPhrasePanelView)
}

/// 键盘内「常用语」面板：
/// - 展示用户配置的常用语列表（完整支持多行正文、可选短标题、自定义顺序）；
/// - 点按卡片直接插入整段正文（保留多行换行）；
/// - 长按卡片弹出浮层菜单：上移一位、移到顶部、删除，随时可在键盘里顺手调整顺序；
/// - 全部配色经 `KeyStyle.theme(isDark)` 读取，绝不硬编码色值。
final class QuickPhrasePanelView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    weak var delegate: QuickPhrasePanelViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    func refreshTheme() {
        applyTheme()
    }

    private var items: [QuickPhraseItem] = []
    private var menuTargetItem: QuickPhraseItem?
    private var lastLayoutWidth: CGFloat = 0

    private let headerBar = UIView()
    private let titleLabel = UILabel()
    private let countLabel = UILabel()
    private let manageButton = UIButton(type: .system)
    private let headerDivider = UIView()

    private let collectionView: UICollectionView
    private let emptyContainer = UIStackView()
    private let emptyLabel = UILabel()
    private let openManageButton = UIButton(type: .system)

    // 长按操作菜单浮层
    private let actionDimView = UIControl()
    private let actionCardView = ShadowCardView(cornerRadius: 16)
    private let actionStackView = UIStackView()

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.minimumInteritemSpacing = 8
        layout.minimumLineSpacing = 8
        layout.sectionInset = UIEdgeInsets(top: 6, left: 10, bottom: 10, right: 10)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false

        setupHeaderBar()
        setupCollectionView()
        setupEmptyState()
        setupActionOverlay()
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

    func reloadData() {
        QuickPhraseStore.shared.reloadIfChanged()
        items = QuickPhraseStore.shared.allItems()
        countLabel.text = items.isEmpty ? "" : "\(items.count) 条"
        emptyContainer.isHidden = !items.isEmpty
        collectionView.reloadData()
    }

    func hideOverlays() {
        dismissActionOverlay()
    }

    // MARK: UI 搭建

    private func setupHeaderBar() {
        headerBar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(headerBar)

        titleLabel.text = "常用语"
        titleLabel.font = GboardFont.font(ofSize: 13, weight: .semibold)
        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        headerBar.addSubview(titleLabel)

        countLabel.font = GboardFont.font(ofSize: 11.5, weight: .medium)
        countLabel.translatesAutoresizingMaskIntoConstraints = false
        headerBar.addSubview(countLabel)

        manageButton.setTitle("管理", for: .normal)
        manageButton.titleLabel?.font = GboardFont.font(ofSize: 12, weight: .semibold)
        manageButton.layer.cornerRadius = 10
        manageButton.contentEdgeInsets = UIEdgeInsets(top: 3, left: 10, bottom: 3, right: 10)
        manageButton.translatesAutoresizingMaskIntoConstraints = false
        manageButton.addTarget(self, action: #selector(handleManageTap), for: .touchUpInside)
        headerBar.addSubview(manageButton)

        headerDivider.translatesAutoresizingMaskIntoConstraints = false
        addSubview(headerDivider)

        NSLayoutConstraint.activate([
            headerBar.leadingAnchor.constraint(equalTo: leadingAnchor),
            headerBar.trailingAnchor.constraint(equalTo: trailingAnchor),
            headerBar.topAnchor.constraint(equalTo: topAnchor),
            headerBar.heightAnchor.constraint(equalToConstant: 34),

            titleLabel.leadingAnchor.constraint(equalTo: headerBar.leadingAnchor, constant: 12),
            titleLabel.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),

            countLabel.leadingAnchor.constraint(equalTo: titleLabel.trailingAnchor, constant: 6),
            countLabel.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),

            manageButton.trailingAnchor.constraint(equalTo: headerBar.trailingAnchor, constant: -10),
            manageButton.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),
            manageButton.heightAnchor.constraint(equalToConstant: 24),

            headerDivider.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10),
            headerDivider.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -10),
            headerDivider.topAnchor.constraint(equalTo: headerBar.bottomAnchor),
            headerDivider.heightAnchor.constraint(equalToConstant: 0.5),
        ])
    }

    private func setupCollectionView() {
        collectionView.backgroundColor = .clear
        collectionView.alwaysBounceVertical = true
        collectionView.showsVerticalScrollIndicator = false
        collectionView.dataSource = self
        collectionView.delegate = self
        collectionView.register(QuickPhraseCardCell.self, forCellWithReuseIdentifier: QuickPhraseCardCell.reuseID)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(collectionView)

        let lp = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
        lp.minimumPressDuration = 0.35
        collectionView.addGestureRecognizer(lp)

        NSLayoutConstraint.activate([
            collectionView.leadingAnchor.constraint(equalTo: leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: trailingAnchor),
            collectionView.topAnchor.constraint(equalTo: headerDivider.bottomAnchor, constant: 2),
            collectionView.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    private func setupEmptyState() {
        emptyContainer.axis = .vertical
        emptyContainer.alignment = .center
        emptyContainer.spacing = 10
        emptyContainer.isHidden = true
        emptyContainer.translatesAutoresizingMaskIntoConstraints = false
        addSubview(emptyContainer)

        emptyLabel.text = "还没有常用语\n前往 Ifboard 主 App「词库与短语 → 常用语」添加，支持多行文本与自由排序"
        emptyLabel.font = GboardFont.font(ofSize: 13)
        emptyLabel.textAlignment = .center
        emptyLabel.numberOfLines = 0
        emptyContainer.addArrangedSubview(emptyLabel)

        openManageButton.setTitle("去添加常用语", for: .normal)
        openManageButton.titleLabel?.font = GboardFont.font(ofSize: 13, weight: .semibold)
        openManageButton.layer.cornerRadius = 14
        openManageButton.contentEdgeInsets = UIEdgeInsets(top: 6, left: 16, bottom: 6, right: 16)
        openManageButton.addTarget(self, action: #selector(handleManageTap), for: .touchUpInside)
        emptyContainer.addArrangedSubview(openManageButton)

        NSLayoutConstraint.activate([
            emptyContainer.centerXAnchor.constraint(equalTo: centerXAnchor),
            emptyContainer.centerYAnchor.constraint(equalTo: collectionView.centerYAnchor),
            emptyContainer.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 24),
            emptyContainer.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -24),
        ])
    }

    private func setupActionOverlay() {
        actionDimView.isHidden = true
        actionDimView.alpha = 0
        actionDimView.translatesAutoresizingMaskIntoConstraints = false
        actionDimView.addTarget(self, action: #selector(dismissActionOverlay), for: .touchUpInside)
        addSubview(actionDimView)

        actionCardView.layer.cornerRadius = 16
        actionCardView.layer.shadowColor = UIColor.black.cgColor
        actionCardView.layer.shadowOpacity = 0.25
        actionCardView.layer.shadowRadius = 12
        actionCardView.layer.shadowOffset = CGSize(width: 0, height: 4)
        actionCardView.translatesAutoresizingMaskIntoConstraints = false
        actionDimView.addSubview(actionCardView)

        actionStackView.axis = .vertical
        actionStackView.spacing = 6
        actionStackView.translatesAutoresizingMaskIntoConstraints = false
        actionCardView.addSubview(actionStackView)

        NSLayoutConstraint.activate([
            actionDimView.leadingAnchor.constraint(equalTo: leadingAnchor),
            actionDimView.trailingAnchor.constraint(equalTo: trailingAnchor),
            actionDimView.topAnchor.constraint(equalTo: topAnchor),
            actionDimView.bottomAnchor.constraint(equalTo: bottomAnchor),

            actionCardView.centerXAnchor.constraint(equalTo: actionDimView.centerXAnchor),
            actionCardView.centerYAnchor.constraint(equalTo: actionDimView.centerYAnchor),
            actionCardView.widthAnchor.constraint(equalToConstant: 216),

            actionStackView.leadingAnchor.constraint(equalTo: actionCardView.leadingAnchor, constant: 10),
            actionStackView.trailingAnchor.constraint(equalTo: actionCardView.trailingAnchor, constant: -10),
            actionStackView.topAnchor.constraint(equalTo: actionCardView.topAnchor, constant: 10),
            actionStackView.bottomAnchor.constraint(equalTo: actionCardView.bottomAnchor, constant: -10),
        ])
    }

    private func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        titleLabel.textColor = theme.keyText
        countLabel.textColor = theme.candidateComment
        manageButton.backgroundColor = theme.surfaceContainerHigh
        manageButton.setTitleColor(theme.keyText, for: .normal)
        headerDivider.backgroundColor = theme.divider.withAlphaComponent(0.6)

        emptyLabel.textColor = theme.candidateComment
        openManageButton.backgroundColor = theme.genericActiveBackground
        openManageButton.setTitleColor(theme.genericActiveForeground, for: .normal)

        actionDimView.backgroundColor = theme.scrim
        actionCardView.backgroundColor = theme.popupBackground
        collectionView.reloadData()
    }

    // MARK: 交互事件

    @objc private func handleManageTap() {
        delegate?.quickPhrasePanelDidTriggerHaptic(self)
        delegate?.quickPhrasePanelDidTapManage(self)
    }

    @objc private func handleLongPress(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began else { return }
        let pt = gesture.location(in: collectionView)
        guard let ip = collectionView.indexPathForItem(at: pt), ip.item < items.count else { return }
        delegate?.quickPhrasePanelDidTriggerHaptic(self)
        presentMenu(for: items[ip.item], index: ip.item)
    }

    private func presentMenu(for item: QuickPhraseItem, index: Int) {
        menuTargetItem = item
        let theme = KeyStyle.theme(isDark)
        actionStackView.arrangedSubviews.forEach {
            actionStackView.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }

        let preview = UILabel()
        preview.text = item.displayTitle
        preview.font = GboardFont.font(ofSize: 12, weight: .medium)
        preview.textColor = theme.candidateComment
        preview.textAlignment = .center
        preview.numberOfLines = 2
        actionStackView.addArrangedSubview(preview)

        if index > 0 {
            actionStackView.addArrangedSubview(
                makeOverlayButton(title: "上移一位", highlighted: true, theme: theme, action: #selector(handleMoveUp))
            )
            actionStackView.addArrangedSubview(
                makeOverlayButton(title: "移到顶部", highlighted: false, theme: theme, action: #selector(handleMoveToTop))
            )
        }
        actionStackView.addArrangedSubview(
            makeOverlayButton(title: "删除", highlighted: false, theme: theme, action: #selector(handleDelete))
        )
        actionStackView.addArrangedSubview(
            makeOverlayButton(title: "取消", highlighted: false, theme: theme, action: #selector(dismissActionOverlay))
        )

        actionDimView.isHidden = false
        actionCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.15, delay: 0, options: [.curveEaseOut]) {
            self.actionDimView.alpha = 1
            self.actionCardView.transform = .identity
        }
    }

    private func makeOverlayButton(title: String, highlighted: Bool, theme: IfboardTheme, action: Selector) -> UIButton {
        let btn = UIButton(type: .system)
        btn.setTitle(title, for: .normal)
        btn.titleLabel?.font = GboardFont.font(ofSize: 14, weight: highlighted ? .semibold : .regular)
        btn.backgroundColor = highlighted ? theme.genericActiveBackground : theme.surfaceContainerHigh
        btn.setTitleColor(highlighted ? theme.genericActiveForeground : theme.keyText, for: .normal)
        btn.layer.cornerRadius = 11
        btn.heightAnchor.constraint(equalToConstant: 36).isActive = true
        btn.addTarget(self, action: action, for: .touchUpInside)
        return btn
    }

    @objc private func dismissActionOverlay() {
        guard !actionDimView.isHidden else { return }
        UIView.animate(withDuration: 0.12, animations: {
            self.actionDimView.alpha = 0
        }) { _ in
            self.actionDimView.isHidden = true
            self.menuTargetItem = nil
        }
    }

    @objc private func handleMoveUp() {
        guard let item = menuTargetItem else { return }
        if QuickPhraseStore.shared.moveUp(id: item.id) {
            delegate?.quickPhrasePanelDidMutateStore(self)
        }
        dismissActionOverlay()
        reloadData()
        delegate?.quickPhrasePanel(self, showToast: "已上移常用语")
    }

    @objc private func handleMoveToTop() {
        guard let item = menuTargetItem else { return }
        if QuickPhraseStore.shared.moveToTop(id: item.id) {
            delegate?.quickPhrasePanelDidMutateStore(self)
        }
        dismissActionOverlay()
        reloadData()
        delegate?.quickPhrasePanel(self, showToast: "已移到顶部")
    }

    @objc private func handleDelete() {
        guard let item = menuTargetItem else { return }
        if QuickPhraseStore.shared.delete(id: item.id) {
            delegate?.quickPhrasePanelDidMutateStore(self)
        }
        dismissActionOverlay()
        reloadData()
        delegate?.quickPhrasePanel(self, showToast: "已删除常用语")
    }

    // MARK: UICollectionViewDataSource & DelegateFlowLayout

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        items.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: QuickPhraseCardCell.reuseID, for: indexPath) as! QuickPhraseCardCell
        cell.configure(item: items[indexPath.item], dark: isDark)
        return cell
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.item < items.count else { return }
        delegate?.quickPhrasePanelDidTriggerHaptic(self)
        delegate?.quickPhrasePanel(self, didCommit: items[indexPath.item].content)
    }

    func collectionView(
        _ collectionView: UICollectionView,
        layout collectionViewLayout: UICollectionViewLayout,
        sizeForItemAt indexPath: IndexPath
    ) -> CGSize {
        let panelW = max(160, collectionView.bounds.width)
        let columns: CGFloat = panelW >= 540 ? 3 : 2
        let totalInset: CGFloat = 20 + (columns - 1) * 8
        let width = floor((panelW - totalInset) / columns)
        let item = items[indexPath.item]
        let height: CGFloat = (item.hasCustomTitle || item.lineCount > 1) ? 62 : 46
        return CGSize(width: max(80, width), height: height)
    }
}

private final class QuickPhraseCardCell: UICollectionViewCell {
    static let reuseID = "QuickPhraseCardCell"

    private let cardView = UIView()
    private let highlightOverlay = UIView()
    private let stackView = UIStackView()
    private let titleLabel = UILabel()
    private let bodyLabel = UILabel()
    private let multiLineBadge = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.backgroundColor = .clear

        cardView.layer.cornerRadius = 10
        cardView.clipsToBounds = true
        cardView.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(cardView)

        highlightOverlay.isUserInteractionEnabled = false
        highlightOverlay.alpha = 0
        highlightOverlay.translatesAutoresizingMaskIntoConstraints = false
        cardView.addSubview(highlightOverlay)

        stackView.axis = .vertical
        stackView.spacing = 2
        stackView.translatesAutoresizingMaskIntoConstraints = false
        cardView.addSubview(stackView)

        titleLabel.font = GboardFont.font(ofSize: 13, weight: .semibold)
        titleLabel.numberOfLines = 1
        titleLabel.lineBreakMode = .byTruncatingTail
        stackView.addArrangedSubview(titleLabel)

        bodyLabel.font = GboardFont.font(ofSize: 12.5)
        bodyLabel.numberOfLines = 2
        bodyLabel.lineBreakMode = .byTruncatingTail
        stackView.addArrangedSubview(bodyLabel)

        multiLineBadge.font = GboardFont.font(ofSize: 10, weight: .medium)
        multiLineBadge.textAlignment = .right
        multiLineBadge.translatesAutoresizingMaskIntoConstraints = false
        cardView.addSubview(multiLineBadge)

        NSLayoutConstraint.activate([
            cardView.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            cardView.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            cardView.topAnchor.constraint(equalTo: contentView.topAnchor),
            cardView.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),

            highlightOverlay.leadingAnchor.constraint(equalTo: cardView.leadingAnchor),
            highlightOverlay.trailingAnchor.constraint(equalTo: cardView.trailingAnchor),
            highlightOverlay.topAnchor.constraint(equalTo: cardView.topAnchor),
            highlightOverlay.bottomAnchor.constraint(equalTo: cardView.bottomAnchor),

            stackView.leadingAnchor.constraint(equalTo: cardView.leadingAnchor, constant: 9),
            stackView.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -9),
            stackView.centerYAnchor.constraint(equalTo: cardView.centerYAnchor),

            multiLineBadge.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -6),
            multiLineBadge.topAnchor.constraint(equalTo: cardView.topAnchor, constant: 4),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: isHighlighted ? 0.05 : 0.14, delay: 0, options: [.beginFromCurrentState]) {
                self.highlightOverlay.alpha = self.isHighlighted ? 1 : 0
            }
        }
    }

    func configure(item: QuickPhraseItem, dark: Bool) {
        let theme = KeyStyle.theme(dark)
        cardView.backgroundColor = theme.keyBackground
        highlightOverlay.backgroundColor = theme.keyPressHighlight
        titleLabel.textColor = theme.keyText
        bodyLabel.textColor = item.hasCustomTitle ? theme.candidateComment : theme.keyText
        multiLineBadge.textColor = theme.candidateComment.withAlphaComponent(0.75)

        if item.hasCustomTitle {
            titleLabel.isHidden = false
            titleLabel.text = item.displayTitle
            bodyLabel.text = item.content
            bodyLabel.numberOfLines = 2
        } else {
            titleLabel.isHidden = true
            bodyLabel.text = item.content
            bodyLabel.numberOfLines = item.lineCount > 1 ? 3 : 2
        }

        if item.lineCount > 1 {
            multiLineBadge.isHidden = false
            multiLineBadge.text = "\(item.lineCount)行"
        } else {
            multiLineBadge.isHidden = true
        }
    }
}
