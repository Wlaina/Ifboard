import ImageIO
import UIKit

protocol ClipboardPanelViewDelegate: AnyObject {
    func clipboardPanel(_ panel: ClipboardPanelView, didPasteText text: String)
    func clipboardPanel(_ panel: ClipboardPanelView, didPasteAndDeleteText text: String, id: String)
    func clipboardPanel(_ panel: ClipboardPanelView, didCopyImageData data: Data)
    func clipboardPanel(_ panel: ClipboardPanelView, didCopyAndDeleteImageData data: Data, id: String)
    func clipboardPanelDidTapQuickPhrases(_ panel: ClipboardPanelView)
    func clipboardPanel(_ panel: ClipboardPanelView, showToast message: String)
    func clipboardPanelDidRequestSync(_ panel: ClipboardPanelView)
    func clipboardPanelDidUpdatePairing(_ panel: ClipboardPanelView)
    func clipboardPanelDidTriggerHaptic(_ panel: ClipboardPanelView)
}

/// 键盘内剪贴板面板（对齐安卓 `input/clipboard/`）：
/// - 「最近」与「已固定」两个分区，双列圆角卡片，最多显示 4 行摘录；
/// - 点击文字卡片直接上屏（同步来的图片卡片写入系统剪贴板供粘贴）；
/// - 长按卡片弹出浮层菜单（固定/取消固定、删除）；
/// - 顶栏提供剪贴板监听开关、一键清空未固定条目、立即同步、以及键盘内配对码输入弹层（无 App Group 时也能独立配对）；
/// - 所有颜色均来自 `KeyStyle.theme(isDark)`，绝不硬编码色值。
final class ClipboardPanelView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    weak var delegate: ClipboardPanelViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    /// 主题样式/种子色变化但明暗未变时由控制器调用
    func refreshTheme() {
        applyTheme()
    }

    var hasFullAccess: Bool = false {
        didSet { updateEmptyState() }
    }

    private struct SectionData {
        let title: String
        let isPinned: Bool
        let items: [ClipboardItem]
    }

    private var sections: [SectionData] = []
    private var currentListMode: ClipboardListMode = SharedSettings.shared.clipboardListMode
    private var menuTargetItem: ClipboardItem?
    private var pairingInputChars: [Character] = []

    // 顶栏控件
    private let headerBar = UIView()
    private let titleLabel = UILabel()
    private let quickPhraseButton = UIButton(type: .system)
    private let syncChipButton = UIButton(type: .system)
    private let pairButton = UIButton(type: .system)
    private let listeningSwitch = UISwitch()
    private let clearButton = UIButton(type: .system)
    private let headerDivider = UIView()

    // 主列表与空态
    private let collectionView: UICollectionView
    private var lastLayoutWidth: CGFloat = 0
    private let emptyContainer = UIStackView()
    private let emptyLabel = UILabel()
    private let enableButton = UIButton(type: .system)

    // 长按操作菜单浮层
    private let actionDimView = UIControl()
    private let actionCardView = ShadowCardView(cornerRadius: 16)
    private let actionStackView = UIStackView()

    // 键盘内配对码弹层（支持明文输入 24 位配对码、从剪贴板粘贴「配对码@中转地址」、生成新码）
    private let pairDimView = UIControl()
    private let pairCardView = ShadowCardView(cornerRadius: 16)
    private let pairTitleLabel = UILabel()
    private let pairCodeLabel = UILabel()
    private let pairFingerprintLabel = UILabel()
    private let pairPadStack = UIStackView()
    private let pairActionsStack = UIStackView()
    private var pairKeyButtons: [UIButton] = []
    private var pendingRelayUrl: String?
    private var hasSetupPairingOverlay = false

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.minimumInteritemSpacing = ClipboardListLayout.spacing
        layout.minimumLineSpacing = ClipboardListLayout.spacing
        layout.sectionInset = UIEdgeInsets(
            top: 4,
            left: ClipboardListLayout.sideInset,
            bottom: 8,
            right: ClipboardListLayout.sideInset
        )
        layout.headerReferenceSize = CGSize(width: 200, height: 22)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false

        setupHeaderBar()
        setupCollectionView()
        setupEmptyState()
        setupActionOverlay()
        // 32 键虚拟配对键盘推迟至首次打开配对弹层时懒创建，降低冷启动首帧视图创建开销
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

    // MARK: 公开刷新与弹层控制

    func reloadData() {
        let listMode = SharedSettings.shared.clipboardListMode
        let modeChanged = (listMode != currentListMode)
        currentListMode = listMode
        ClipboardStore.shared.setMaxUnpinnedLimit(SharedSettings.shared.clipboardHistoryLimit)
        ClipboardStore.shared.setKeep(SharedSettings.shared.clipboardKeep)
        ClipboardStore.shared.reloadIfChanged()
        let recent = ClipboardStore.shared.recentItems()
        let pinned = ClipboardStore.shared.pinnedItems()
        var built: [SectionData] = []
        if !recent.isEmpty {
            built.append(SectionData(title: "最近", isPinned: false, items: recent))
        }
        if !pinned.isEmpty {
            built.append(SectionData(title: "已固定", isPinned: true, items: pinned))
        }
        sections = built

        listeningSwitch.isOn = SharedSettings.shared.clipboardListening
        clearButton.isEnabled = !recent.isEmpty
        clearButton.alpha = recent.isEmpty ? 0.35 : 1.0
        refreshSyncChip()
        updateEmptyState()
        if modeChanged {
            collectionView.collectionViewLayout.invalidateLayout()
        }
        collectionView.reloadData()
    }

    func refreshSyncChip() {
        let showSync = FeatureAvailability.syncEnabled && SharedSettings.shared.clipboardShowsLink
        syncChipButton.isHidden = !showSync
        pairButton.isHidden = !FeatureAvailability.syncEnabled
        guard showSync else { return }
        let mgr = ClipSyncManager.shared
        let label = mgr.isEnabled ? "同步·\(mgr.shortState())" : "同步·未开"
        syncChipButton.setTitle(label, for: .normal)
        applySyncChipColors()
    }

    func hideOverlays() {
        dismissActionOverlay()
        dismissPairingOverlay()
    }

    func presentPairingOverlay() {
        dismissActionOverlay()
        if !hasSetupPairingOverlay {
            hasSetupPairingOverlay = true
            setupPairingOverlay()
            applyTheme()
        }
        if let existing = ClipSyncManager.shared.pairingCode() {
            pairingInputChars = Array(existing.filter { $0 != "-" && !$0.isWhitespace })
        } else {
            pairingInputChars = []
        }
        refreshPairingOverlayUI()
        pairDimView.isHidden = false
        pairCardView.transform = CGAffineTransform(scaleX: 0.95, y: 0.95)
        UIView.animate(withDuration: 0.16, delay: 0, options: [.curveEaseOut]) {
            self.pairDimView.alpha = 1
            self.pairCardView.transform = .identity
        }
    }

    // MARK: UI 搭建

    private func setupHeaderBar() {
        headerBar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(headerBar)

        titleLabel.text = "剪贴板"
        titleLabel.font = GboardFont.font(ofSize: 13, weight: .semibold)
        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        headerBar.addSubview(titleLabel)

        quickPhraseButton.setTitle("常用语", for: .normal)
        quickPhraseButton.titleLabel?.font = GboardFont.font(ofSize: 11, weight: .medium)
        quickPhraseButton.layer.cornerRadius = 10
        quickPhraseButton.contentEdgeInsets = UIEdgeInsets(top: 3, left: 8, bottom: 3, right: 8)
        quickPhraseButton.translatesAutoresizingMaskIntoConstraints = false
        quickPhraseButton.addTarget(self, action: #selector(handleQuickPhraseTap), for: .touchUpInside)
        headerBar.addSubview(quickPhraseButton)

        syncChipButton.titleLabel?.font = GboardFont.font(ofSize: 11, weight: .medium)
        syncChipButton.layer.cornerRadius = 10
        syncChipButton.contentEdgeInsets = UIEdgeInsets(top: 3, left: 8, bottom: 3, right: 8)
        syncChipButton.translatesAutoresizingMaskIntoConstraints = false
        syncChipButton.addTarget(self, action: #selector(handleSyncChipTap), for: .touchUpInside)
        headerBar.addSubview(syncChipButton)

        pairButton.setImage(UIImage(systemName: "key.fill", withConfiguration: UIImage.SymbolConfiguration(pointSize: 13, weight: .medium)), for: .normal)
        pairButton.accessibilityLabel = "配对码"
        pairButton.translatesAutoresizingMaskIntoConstraints = false
        pairButton.addTarget(self, action: #selector(handlePairButtonTap), for: .touchUpInside)
        headerBar.addSubview(pairButton)

        listeningSwitch.transform = CGAffineTransform(scaleX: 0.68, y: 0.68)
        listeningSwitch.accessibilityLabel = "剪贴板记录开关"
        listeningSwitch.translatesAutoresizingMaskIntoConstraints = false
        listeningSwitch.addTarget(self, action: #selector(handleListeningSwitchChanged), for: .valueChanged)
        headerBar.addSubview(listeningSwitch)

        clearButton.setImage(UIImage(systemName: "trash", withConfiguration: UIImage.SymbolConfiguration(pointSize: 14, weight: .medium)), for: .normal)
        clearButton.accessibilityLabel = "清空未固定条目"
        clearButton.translatesAutoresizingMaskIntoConstraints = false
        clearButton.addTarget(self, action: #selector(handleClearTap), for: .touchUpInside)
        headerBar.addSubview(clearButton)

        headerDivider.translatesAutoresizingMaskIntoConstraints = false
        addSubview(headerDivider)

        NSLayoutConstraint.activate([
            headerBar.leadingAnchor.constraint(equalTo: leadingAnchor),
            headerBar.trailingAnchor.constraint(equalTo: trailingAnchor),
            headerBar.topAnchor.constraint(equalTo: topAnchor),
            headerBar.heightAnchor.constraint(equalToConstant: 34),

            titleLabel.leadingAnchor.constraint(equalTo: headerBar.leadingAnchor, constant: 12),
            titleLabel.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),

            quickPhraseButton.leadingAnchor.constraint(equalTo: titleLabel.trailingAnchor, constant: 6),
            quickPhraseButton.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),
            quickPhraseButton.heightAnchor.constraint(equalToConstant: 22),

            syncChipButton.leadingAnchor.constraint(equalTo: quickPhraseButton.trailingAnchor, constant: 6),
            syncChipButton.trailingAnchor.constraint(lessThanOrEqualTo: pairButton.leadingAnchor, constant: -4),
            syncChipButton.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),
            syncChipButton.heightAnchor.constraint(equalToConstant: 22),

            clearButton.trailingAnchor.constraint(equalTo: headerBar.trailingAnchor, constant: -8),
            clearButton.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),
            clearButton.widthAnchor.constraint(equalToConstant: 30),
            clearButton.heightAnchor.constraint(equalToConstant: 30),

            listeningSwitch.trailingAnchor.constraint(equalTo: clearButton.leadingAnchor, constant: -2),
            listeningSwitch.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),

            pairButton.trailingAnchor.constraint(equalTo: listeningSwitch.leadingAnchor, constant: -2),
            pairButton.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),
            pairButton.widthAnchor.constraint(equalToConstant: 30),
            pairButton.heightAnchor.constraint(equalToConstant: 30),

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
        collectionView.register(ClipboardCardCell.self, forCellWithReuseIdentifier: ClipboardCardCell.reuseID)
        collectionView.register(
            ClipboardSectionHeaderView.self,
            forSupplementaryViewOfKind: UICollectionView.elementKindSectionHeader,
            withReuseIdentifier: ClipboardSectionHeaderView.reuseID
        )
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

        emptyLabel.font = GboardFont.font(ofSize: 13)
        emptyLabel.textAlignment = .center
        emptyLabel.numberOfLines = 0
        emptyContainer.addArrangedSubview(emptyLabel)

        enableButton.setTitle("开启剪贴板记录", for: .normal)
        enableButton.titleLabel?.font = GboardFont.font(ofSize: 13, weight: .semibold)
        enableButton.layer.cornerRadius = 14
        enableButton.contentEdgeInsets = UIEdgeInsets(top: 6, left: 16, bottom: 6, right: 16)
        enableButton.addTarget(self, action: #selector(handleEnableListeningTap), for: .touchUpInside)
        emptyContainer.addArrangedSubview(enableButton)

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
            actionCardView.widthAnchor.constraint(equalToConstant: 210),

            actionStackView.leadingAnchor.constraint(equalTo: actionCardView.leadingAnchor, constant: 10),
            actionStackView.trailingAnchor.constraint(equalTo: actionCardView.trailingAnchor, constant: -10),
            actionStackView.topAnchor.constraint(equalTo: actionCardView.topAnchor, constant: 10),
            actionStackView.bottomAnchor.constraint(equalTo: actionCardView.bottomAnchor, constant: -10),
        ])
    }

    private func setupPairingOverlay() {
        pairDimView.isHidden = true
        pairDimView.alpha = 0
        pairDimView.translatesAutoresizingMaskIntoConstraints = false
        pairDimView.addTarget(self, action: #selector(dismissPairingOverlay), for: .touchUpInside)
        addSubview(pairDimView)

        pairCardView.layer.cornerRadius = 14
        pairCardView.layer.shadowColor = UIColor.black.cgColor
        pairCardView.layer.shadowOpacity = 0.25
        pairCardView.layer.shadowRadius = 10
        pairCardView.layer.shadowOffset = CGSize(width: 0, height: 3)
        pairCardView.translatesAutoresizingMaskIntoConstraints = false
        pairDimView.addSubview(pairCardView)

        pairTitleLabel.text = "同步配对码（24 位明文）"
        pairTitleLabel.font = GboardFont.font(ofSize: 12, weight: .semibold)
        pairTitleLabel.textAlignment = .center
        pairTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        pairCardView.addSubview(pairTitleLabel)

        pairCodeLabel.font = UIFont.monospacedSystemFont(ofSize: 12.5, weight: .medium)
        pairCodeLabel.textAlignment = .center
        pairCodeLabel.adjustsFontSizeToFitWidth = true
        pairCodeLabel.minimumScaleFactor = 0.72
        pairCodeLabel.layer.cornerRadius = 8
        pairCodeLabel.clipsToBounds = true
        pairCodeLabel.translatesAutoresizingMaskIntoConstraints = false
        pairCardView.addSubview(pairCodeLabel)

        pairFingerprintLabel.font = GboardFont.font(ofSize: 10.5)
        pairFingerprintLabel.textAlignment = .center
        pairFingerprintLabel.translatesAutoresizingMaskIntoConstraints = false
        pairCardView.addSubview(pairFingerprintLabel)

        pairPadStack.axis = .vertical
        pairPadStack.spacing = 3
        pairPadStack.distribution = .fillEqually
        pairPadStack.translatesAutoresizingMaskIntoConstraints = false
        pairCardView.addSubview(pairPadStack)

        // 32 个 Crockford Base32 字符（4 行 × 8 键），无需系统键盘即可在扩展内直接录入配对码
        let rows: [[String]] = [
            ["0", "1", "2", "3", "4", "5", "6", "7"],
            ["8", "9", "A", "B", "C", "D", "E", "F"],
            ["G", "H", "J", "K", "M", "N", "P", "Q"],
            ["R", "S", "T", "V", "W", "X", "Y", "Z"],
        ]
        for row in rows {
            let rowStack = UIStackView()
            rowStack.axis = .horizontal
            rowStack.spacing = 3
            rowStack.distribution = .fillEqually
            for ch in row {
                let btn = UIButton(type: .system)
                btn.setTitle(ch, for: .normal)
                btn.titleLabel?.font = UIFont.monospacedSystemFont(ofSize: 13, weight: .medium)
                btn.layer.cornerRadius = 5
                btn.addTarget(self, action: #selector(handlePairCharTap(_:)), for: .touchUpInside)
                pairKeyButtons.append(btn)
                rowStack.addArrangedSubview(btn)
            }
            pairPadStack.addArrangedSubview(rowStack)
        }

        pairActionsStack.axis = .horizontal
        pairActionsStack.spacing = 4
        pairActionsStack.distribution = .fillEqually
        pairActionsStack.translatesAutoresizingMaskIntoConstraints = false
        pairCardView.addSubview(pairActionsStack)

        let actionButtons: [(String, Selector)] = [
            ("粘贴", #selector(handlePairPasteTap)),
            ("生成", #selector(handlePairGenerateTap)),
            ("退格", #selector(handlePairBackspaceTap)),
            ("保存", #selector(handlePairSaveTap)),
        ]
        for (title, sel) in actionButtons {
            let btn = UIButton(type: .system)
            btn.setTitle(title, for: .normal)
            btn.titleLabel?.font = GboardFont.font(ofSize: 12, weight: .semibold)
            btn.layer.cornerRadius = 8
            btn.addTarget(self, action: sel, for: .touchUpInside)
            pairActionsStack.addArrangedSubview(btn)
        }

        NSLayoutConstraint.activate([
            pairDimView.leadingAnchor.constraint(equalTo: leadingAnchor),
            pairDimView.trailingAnchor.constraint(equalTo: trailingAnchor),
            pairDimView.topAnchor.constraint(equalTo: topAnchor),
            pairDimView.bottomAnchor.constraint(equalTo: bottomAnchor),

            pairCardView.leadingAnchor.constraint(equalTo: pairDimView.leadingAnchor, constant: 8),
            pairCardView.trailingAnchor.constraint(equalTo: pairDimView.trailingAnchor, constant: -8),
            pairCardView.topAnchor.constraint(equalTo: pairDimView.topAnchor, constant: 4),
            pairCardView.bottomAnchor.constraint(equalTo: pairDimView.bottomAnchor, constant: -4),

            pairTitleLabel.topAnchor.constraint(equalTo: pairCardView.topAnchor, constant: 6),
            pairTitleLabel.leadingAnchor.constraint(equalTo: pairCardView.leadingAnchor, constant: 8),
            pairTitleLabel.trailingAnchor.constraint(equalTo: pairCardView.trailingAnchor, constant: -8),

            pairCodeLabel.topAnchor.constraint(equalTo: pairTitleLabel.bottomAnchor, constant: 4),
            pairCodeLabel.leadingAnchor.constraint(equalTo: pairCardView.leadingAnchor, constant: 8),
            pairCodeLabel.trailingAnchor.constraint(equalTo: pairCardView.trailingAnchor, constant: -8),
            pairCodeLabel.heightAnchor.constraint(equalToConstant: 26),

            pairFingerprintLabel.topAnchor.constraint(equalTo: pairCodeLabel.bottomAnchor, constant: 2),
            pairFingerprintLabel.leadingAnchor.constraint(equalTo: pairCardView.leadingAnchor, constant: 8),
            pairFingerprintLabel.trailingAnchor.constraint(equalTo: pairCardView.trailingAnchor, constant: -8),

            pairActionsStack.bottomAnchor.constraint(equalTo: pairCardView.bottomAnchor, constant: -6),
            pairActionsStack.leadingAnchor.constraint(equalTo: pairCardView.leadingAnchor, constant: 8),
            pairActionsStack.trailingAnchor.constraint(equalTo: pairCardView.trailingAnchor, constant: -8),
            pairActionsStack.heightAnchor.constraint(equalToConstant: 28),

            pairPadStack.topAnchor.constraint(equalTo: pairFingerprintLabel.bottomAnchor, constant: 4),
            pairPadStack.leadingAnchor.constraint(equalTo: pairCardView.leadingAnchor, constant: 8),
            pairPadStack.trailingAnchor.constraint(equalTo: pairCardView.trailingAnchor, constant: -8),
            pairPadStack.bottomAnchor.constraint(equalTo: pairActionsStack.topAnchor, constant: -6),
        ])
    }

    // MARK: 主题着色（全部经 KeyStyle.theme(isDark) 获取）

    private func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        titleLabel.textColor = theme.keyText
        quickPhraseButton.backgroundColor = theme.surfaceContainerHigh
        quickPhraseButton.setTitleColor(theme.keyText, for: .normal)
        pairButton.tintColor = theme.keyText
        clearButton.tintColor = theme.keyText
        listeningSwitch.onTintColor = theme.genericActiveBackground
        headerDivider.backgroundColor = theme.divider.withAlphaComponent(0.6)

        emptyLabel.textColor = theme.candidateComment
        enableButton.backgroundColor = theme.genericActiveBackground
        enableButton.setTitleColor(theme.genericActiveForeground, for: .normal)

        actionDimView.backgroundColor = theme.scrim
        actionCardView.backgroundColor = theme.popupBackground

        guard hasSetupPairingOverlay else { return }
        pairDimView.backgroundColor = theme.scrim
        pairCardView.backgroundColor = theme.popupBackground
        pairTitleLabel.textColor = theme.keyText
        pairCodeLabel.backgroundColor = theme.surfaceContainerHigh
        pairCodeLabel.textColor = theme.keyText
        pairFingerprintLabel.textColor = theme.candidateComment

        for btn in pairKeyButtons {
            btn.backgroundColor = theme.surfaceContainerHigh
            btn.setTitleColor(theme.keyText, for: .normal)
        }
        for (idx, view) in pairActionsStack.arrangedSubviews.enumerated() {
            guard let btn = view as? UIButton else { continue }
            if idx == pairActionsStack.arrangedSubviews.count - 1 {
                btn.backgroundColor = theme.genericActiveBackground
                btn.setTitleColor(theme.genericActiveForeground, for: .normal)
            } else {
                btn.backgroundColor = theme.altKeyBackground
                btn.setTitleColor(theme.altKeyText, for: .normal)
            }
        }

        applySyncChipColors()
        collectionView.reloadData()
    }

    private func applySyncChipColors() {
        let theme = KeyStyle.theme(isDark)
        let active = ClipSyncManager.shared.isEnabled && ClipSyncManager.shared.isPaired
        syncChipButton.backgroundColor = active ? theme.genericActiveBackground : theme.surfaceContainerHigh
        syncChipButton.setTitleColor(active ? theme.genericActiveForeground : theme.candidateComment, for: .normal)
    }

    private func updateEmptyState() {
        let listening = SharedSettings.shared.clipboardListening
        let isEmpty = sections.isEmpty
        if !listening && isEmpty {
            emptyContainer.isHidden = false
            emptyLabel.text = "剪贴板记录已关闭\n开启后将自动保存复制与同步的文字"
            enableButton.isHidden = false
        } else if isEmpty {
            emptyContainer.isHidden = false
            if !hasFullAccess {
                emptyLabel.text = "暂无剪贴板记录\n请在系统设置中打开「允许完全访问」以读取系统剪贴板与跨设备同步"
            } else {
                emptyLabel.text = "暂无剪贴板记录\n复制文字或同步电脑剪贴板后会自动出现在这里"
            }
            enableButton.isHidden = true
        } else {
            emptyContainer.isHidden = true
        }
    }

    // MARK: 顶栏事件

    @objc private func handleQuickPhraseTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        delegate?.clipboardPanelDidTapQuickPhrases(self)
    }

    @objc private func handleSyncChipTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        if !ClipSyncManager.shared.isPaired {
            presentPairingOverlay()
            return
        }
        if !ClipSyncManager.shared.isEnabled {
            ClipSyncManager.shared.setEnabled(true)
            refreshSyncChip()
        }
        delegate?.clipboardPanelDidRequestSync(self)
    }

    @objc private func handlePairButtonTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        presentPairingOverlay()
    }

    @objc private func handleListeningSwitchChanged() {
        SharedSettings.shared.clipboardListening = listeningSwitch.isOn
        updateEmptyState()
        delegate?.clipboardPanel(self, showToast: listeningSwitch.isOn ? "已开启剪贴板记录" : "已关闭剪贴板记录")
    }

    @objc private func handleEnableListeningTap() {
        SharedSettings.shared.clipboardListening = true
        listeningSwitch.isOn = true
        updateEmptyState()
        delegate?.clipboardPanel(self, showToast: "已开启剪贴板记录")
    }

    @objc private func handleClearTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        guard ClipboardStore.shared.hasUnpinned else {
            delegate?.clipboardPanel(self, showToast: "没有未固定的条目")
            return
        }
        presentConfirmClearOverlay()
    }

    // MARK: 长按菜单 & 清空确认浮层

    @objc private func handleLongPress(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began else { return }
        let pt = gesture.location(in: collectionView)
        guard let indexPath = collectionView.indexPathForItem(at: pt),
              indexPath.section < sections.count,
              indexPath.item < sections[indexPath.section].items.count else { return }
        delegate?.clipboardPanelDidTriggerHaptic(self)
        let item = sections[indexPath.section].items[indexPath.item]
        presentItemMenu(for: item)
    }

    private func presentItemMenu(for item: ClipboardItem) {
        menuTargetItem = item
        let theme = KeyStyle.theme(isDark)
        clearActionStack()

        let preview = UILabel()
        preview.text = Self.excerptText(item.text, maxLines: 2, maxChars: 60)
        preview.font = GboardFont.font(ofSize: 12)
        preview.textColor = theme.candidateComment
        preview.textAlignment = .center
        preview.numberOfLines = 2
        actionStackView.addArrangedSubview(preview)

        let pasteAndDeleteBtn = makeOverlayButton(
            title: item.isImage ? "复制并删除" : "粘贴并删除",
            highlighted: true,
            theme: theme,
            action: #selector(handleMenuPasteAndDelete)
        )
        let pinBtn = makeOverlayButton(
            title: item.pinned ? "取消固定" : "固定",
            highlighted: false,
            theme: theme,
            action: #selector(handleMenuTogglePin)
        )
        let delBtn = makeOverlayButton(
            title: "删除",
            highlighted: false,
            theme: theme,
            action: #selector(handleMenuDelete)
        )
        let cancelBtn = makeOverlayButton(
            title: "取消",
            highlighted: false,
            theme: theme,
            action: #selector(dismissActionOverlay)
        )
        actionStackView.addArrangedSubview(pasteAndDeleteBtn)
        actionStackView.addArrangedSubview(pinBtn)
        actionStackView.addArrangedSubview(delBtn)
        actionStackView.addArrangedSubview(cancelBtn)

        showActionOverlay()
    }

    private func presentConfirmClearOverlay() {
        menuTargetItem = nil
        let theme = KeyStyle.theme(isDark)
        clearActionStack()

        let label = UILabel()
        label.text = "清空所有未固定条目？（已固定条目会保留）"
        label.font = GboardFont.font(ofSize: 12.5, weight: .medium)
        label.textColor = theme.keyText
        label.textAlignment = .center
        label.numberOfLines = 0
        actionStackView.addArrangedSubview(label)

        let okBtn = makeOverlayButton(
            title: "清空未固定",
            highlighted: true,
            theme: theme,
            action: #selector(handleConfirmClearUnpinned)
        )
        let cancelBtn = makeOverlayButton(
            title: "取消",
            highlighted: false,
            theme: theme,
            action: #selector(dismissActionOverlay)
        )
        actionStackView.addArrangedSubview(okBtn)
        actionStackView.addArrangedSubview(cancelBtn)

        showActionOverlay()
    }

    private func clearActionStack() {
        actionStackView.arrangedSubviews.forEach {
            actionStackView.removeArrangedSubview($0)
            $0.removeFromSuperview()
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

    private func showActionOverlay() {
        actionDimView.isHidden = false
        actionCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.15, delay: 0, options: [.curveEaseOut]) {
            self.actionDimView.alpha = 1
            self.actionCardView.transform = .identity
        }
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

    @objc private func handleMenuPasteAndDelete() {
        guard let item = menuTargetItem else { return }
        dismissActionOverlay()
        if item.isImage {
            guard let data = ClipboardStore.shared.imageData(for: item) else {
                delegate?.clipboardPanel(self, showToast: "图片读取失败")
                return
            }
            ClipboardStore.shared.delete(id: item.id)
            reloadData()
            delegate?.clipboardPanel(self, didCopyAndDeleteImageData: data, id: item.id)
        } else {
            let text = ClipboardStore.shared.consumeText(id: item.id) ?? item.text
            reloadData()
            delegate?.clipboardPanel(self, didPasteAndDeleteText: text, id: item.id)
        }
    }

    @objc private func handleMenuTogglePin() {
        guard let item = menuTargetItem else { return }
        let targetPinned = !item.pinned
        ClipboardStore.shared.setPinned(id: item.id, pinned: targetPinned)
        dismissActionOverlay()
        reloadData()
        delegate?.clipboardPanel(self, showToast: targetPinned ? "已固定" : "已取消固定")
    }

    @objc private func handleMenuDelete() {
        guard let item = menuTargetItem else { return }
        ClipboardStore.shared.delete(id: item.id)
        dismissActionOverlay()
        reloadData()
        delegate?.clipboardPanel(self, showToast: "已删除")
    }

    @objc private func handleConfirmClearUnpinned() {
        let count = ClipboardStore.shared.clearUnpinned()
        dismissActionOverlay()
        reloadData()
        delegate?.clipboardPanel(self, showToast: "已清空 \(count) 条未固定记录")
    }

    // MARK: 键盘内配对弹层逻辑

    private func refreshPairingOverlayUI() {
        var formatted = ""
        for (idx, ch) in pairingInputChars.enumerated() {
            if idx > 0 && idx % 4 == 0 { formatted.append("-") }
            formatted.append(ch)
        }
        let relayPreview = (pendingRelayUrl ?? ClipSyncManager.shared.relayBase.map(CloudStoreAccess.httpsBase(fromRelayBase:)))
            .map(SyncInvite.masked) ?? ""
        if formatted.isEmpty {
            pairCodeLabel.text = "点下方按键输入，或点「粘贴」配对信息"
        } else if pairingInputChars.count == PairingCode.length, !relayPreview.isEmpty {
            pairCodeLabel.text = SyncInvite.format(code: formatted, relay: relayPreview)
        } else {
            pairCodeLabel.text = formatted
        }
        let currentFP = ClipSyncManager.shared.fingerprint()
        if let pending = pendingRelayUrl, !pending.isEmpty {
            pairFingerprintLabel.text = "已识别中转地址，点「保存」一起生效"
        } else if let fp = currentFP {
            pairFingerprintLabel.text = "已输入 \(pairingInputChars.count)/24 · 当前核对码：\(fp)"
        } else {
            pairFingerprintLabel.text = "已输入 \(pairingInputChars.count)/24 · 尚未配对"
        }
    }

    @objc private func dismissPairingOverlay() {
        guard hasSetupPairingOverlay, !pairDimView.isHidden else { return }
        pendingRelayUrl = nil
        UIView.animate(withDuration: 0.12, animations: {
            self.pairDimView.alpha = 0
        }) { _ in
            self.pairDimView.isHidden = true
        }
    }

    @objc private func handlePairCharTap(_ sender: UIButton) {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        guard pairingInputChars.count < PairingCode.length,
              let ch = sender.title(for: .normal)?.first else { return }
        pairingInputChars.append(ch)
        refreshPairingOverlayUI()
    }

    @objc private func handlePairBackspaceTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        guard !pairingInputChars.isEmpty else { return }
        pairingInputChars.removeLast()
        refreshPairingOverlayUI()
    }

    @objc private func handlePairPasteTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        guard hasFullAccess else {
            delegate?.clipboardPanel(self, showToast: "请先在系统设置打开「允许完全访问」")
            return
        }
        guard let raw = UIPasteboard.general.string, !raw.isEmpty else {
            delegate?.clipboardPanel(self, showToast: "系统剪贴板为空")
            return
        }
        guard let parsed = SyncInvite.parse(raw),
              let secret = PairingCode.parse(parsed.code) else {
            delegate?.clipboardPanel(self, showToast: "剪贴板内容不是有效的配对码或配对信息")
            return
        }
        let formatted = PairingCode.format(secret)
        pairingInputChars = Array(formatted.filter { $0 != "-" })
        pendingRelayUrl = parsed.relay
        refreshPairingOverlayUI()
        let msg = parsed.relay != nil ? "已填入配对码与中转地址，点「保存」生效" : "已填入配对码，点「保存」生效"
        delegate?.clipboardPanel(self, showToast: msg)
    }

    @objc private func handlePairGenerateTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        let code = ClipSyncManager.shared.generatePairing()
        ClipSyncManager.shared.setEnabled(true)
        pendingRelayUrl = nil
        pairingInputChars = Array(code.filter { $0 != "-" })
        let invite = ClipSyncManager.shared.syncInviteText() ?? code
        if hasFullAccess {
            ClipSyncManager.copySensitiveToPasteboard(invite)
        }
        refreshPairingOverlayUI()
        refreshSyncChip()
        delegate?.clipboardPanelDidUpdatePairing(self)
        let fp = ClipSyncManager.shared.fingerprint() ?? ""
        let copiedTip = hasFullAccess ? "并已复制（仅本机 2 分钟有效）" : ""
        delegate?.clipboardPanel(self, showToast: "已生成新配对信息（核对码 \(fp)）\(copiedTip)")
    }

    @objc private func handlePairSaveTap() {
        delegate?.clipboardPanelDidTriggerHaptic(self)
        let rawCode = String(pairingInputChars)
        let fullInput: String
        if let pending = pendingRelayUrl, !pending.isEmpty {
            fullInput = SyncInvite.format(code: rawCode, relay: pending)
        } else {
            fullInput = rawCode
        }
        guard let res = ClipSyncManager.shared.setPairingInvite(fullInput) else {
            delegate?.clipboardPanel(self, showToast: "配对码格式不对（需 24 位字母和数字）")
            return
        }
        pendingRelayUrl = nil
        ClipSyncManager.shared.setEnabled(true)
        dismissPairingOverlay()
        refreshSyncChip()
        delegate?.clipboardPanelDidUpdatePairing(self)
        let msg = res.relaySaved
            ? "已配对并保存中转地址（核对码 \(res.fingerprint)）"
            : "配对成功（核对码 \(res.fingerprint)）"
        delegate?.clipboardPanel(self, showToast: msg)
        delegate?.clipboardPanelDidRequestSync(self)
    }

    // MARK: UICollectionViewDataSource & DelegateFlowLayout

    func numberOfSections(in collectionView: UICollectionView) -> Int {
        sections.count
    }

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        sections[section].items.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: ClipboardCardCell.reuseID, for: indexPath) as! ClipboardCardCell
        let item = sections[indexPath.section].items[indexPath.item]
        let listLayout = ClipboardListLayout.make(mode: currentListMode, panelWidth: collectionView.bounds.width)
        let excerpt = Self.excerptText(item.text, maxLines: listLayout.textLines, maxChars: 128)
        cell.configure(
            excerpt: excerpt,
            pinned: item.pinned,
            sourceName: item.sourceName,
            image: item.isImage ? Self.thumbnail(for: item) : nil,
            textLines: listLayout.textLines,
            pinCentered: listLayout.pinCentered,
            dark: isDark
        )
        return cell
    }

    /// 卡片缩略图：用 ImageIO 只解出卡片大小（最长边 360px），不整张解码原图（一张手机截图整张解码约 10 MB）
    private static let thumbCache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.countLimit = 40
        return c
    }()

    private static func thumbnail(for item: ClipboardItem) -> UIImage? {
        let key = item.id as NSString
        if let hit = thumbCache.object(forKey: key) { return hit }
        guard let data = ClipboardStore.shared.imageData(for: item),
              let src = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: 360,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        let img = UIImage(cgImage: cg)
        thumbCache.setObject(img, forKey: key)
        return img
    }

    /// 收到内存警告时调用：清掉缩略图缓存
    static func purgeThumbnailCache() {
        thumbCache.removeAllObjects()
    }

    func collectionView(
        _ collectionView: UICollectionView,
        viewForSupplementaryElementOfKind kind: String,
        at indexPath: IndexPath
    ) -> UICollectionReusableView {
        let header = collectionView.dequeueReusableSupplementaryView(
            ofKind: kind,
            withReuseIdentifier: ClipboardSectionHeaderView.reuseID,
            for: indexPath
        ) as! ClipboardSectionHeaderView
        header.configure(title: sections[indexPath.section].title, dark: isDark)
        return header
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.section < sections.count,
              indexPath.item < sections[indexPath.section].items.count else { return }
        delegate?.clipboardPanelDidTriggerHaptic(self)
        let item = sections[indexPath.section].items[indexPath.item]
        if item.isImage, let data = ClipboardStore.shared.imageData(for: item) {
            delegate?.clipboardPanel(self, didCopyImageData: data)
        } else {
            delegate?.clipboardPanel(self, didPasteText: item.text)
        }
    }

    func collectionView(
        _ collectionView: UICollectionView,
        layout collectionViewLayout: UICollectionViewLayout,
        sizeForItemAt indexPath: IndexPath
    ) -> CGSize {
        let listLayout = ClipboardListLayout.make(mode: currentListMode, panelWidth: collectionView.bounds.width)
        let width = listLayout.itemWidth(panelWidth: collectionView.bounds.width)
        let item = sections[indexPath.section].items[indexPath.item]
        if item.isImage {
            return CGSize(width: width, height: listLayout.imageHeight)
        }
        if listLayout.fixedHeight, let fixedH = listLayout.fixedTextHeight {
            return CGSize(width: width, height: fixedH)
        }
        let excerpt = Self.excerptText(item.text, maxLines: listLayout.textLines, maxChars: 128)
        let font = GboardFont.font(ofSize: 13.5)
        let bounding = (excerpt as NSString).boundingRect(
            with: CGSize(width: max(40, width - 16), height: 74),
            options: [.usesLineFragmentOrigin, .usesFontLeading],
            attributes: [.font: font],
            context: nil
        )
        let height = max(42, min(86, ceil(bounding.height) + 16))
        return CGSize(width: width, height: height)
    }

    /// 对齐安卓 `ClipboardAdapter.excerptText`：避免超长剪贴板文本拖慢渲染
    private static func excerptText(_ str: String, maxLines: Int, maxChars: Int) -> String {
        var result = ""
        let lines = str.split(separator: "\n", omittingEmptySubsequences: false)
        for (idx, line) in lines.prefix(maxLines).enumerated() {
            if idx > 0 { result.append("\n") }
            if line.count > maxChars {
                result.append(String(line.prefix(maxChars)))
                result.append("…")
            } else {
                result.append(contentsOf: line)
            }
        }
        return result
    }
}

/// 分区标题（「最近」 / 「已固定」）
private final class ClipboardSectionHeaderView: UICollectionReusableView {
    static let reuseID = "ClipboardSectionHeaderView"
    private let label = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        label.font = GboardFont.font(ofSize: 11.5, weight: .semibold)
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)
        NSLayoutConstraint.activate([
            label.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 12),
            label.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -12),
            label.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    func configure(title: String, dark: Bool) {
        label.text = title
        label.textColor = KeyStyle.theme(dark).candidateComment
    }
}

/// 单个剪贴板圆角卡片（对齐安卓 `ClipboardEntryUi.kt`）
private final class ClipboardCardCell: UICollectionViewCell {
    static let reuseID = "ClipboardCardCell"

    private let cardView = UIView()
    private let highlightOverlay = UIView()
    private let textLabel = UILabel()
    private let thumbImageView = UIImageView()
    private let pinImageView = UIImageView()
    private var textTrailingConstraint: NSLayoutConstraint?
    private var pinBottomConstraint: NSLayoutConstraint?
    private var pinCenterYConstraint: NSLayoutConstraint?
    private var pinTrailingConstraint: NSLayoutConstraint?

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

        textLabel.font = GboardFont.font(ofSize: 13.5)
        textLabel.numberOfLines = 4
        textLabel.lineBreakMode = .byTruncatingTail
        textLabel.translatesAutoresizingMaskIntoConstraints = false
        cardView.addSubview(textLabel)

        thumbImageView.contentMode = .scaleAspectFill
        thumbImageView.clipsToBounds = true
        thumbImageView.layer.cornerRadius = 6
        thumbImageView.isHidden = true
        thumbImageView.translatesAutoresizingMaskIntoConstraints = false
        cardView.addSubview(thumbImageView)

        pinImageView.image = UIImage(systemName: "pin.fill", withConfiguration: UIImage.SymbolConfiguration(pointSize: 10, weight: .medium))
        pinImageView.contentMode = .scaleAspectFit
        pinImageView.isHidden = true
        pinImageView.translatesAutoresizingMaskIntoConstraints = false
        cardView.addSubview(pinImageView)

        let textTrailing = textLabel.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -8)
        let pinBottom = pinImageView.bottomAnchor.constraint(equalTo: cardView.bottomAnchor, constant: -4)
        let pinCenterY = pinImageView.centerYAnchor.constraint(equalTo: cardView.centerYAnchor)
        let pinTrailing = pinImageView.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -4)
        textTrailingConstraint = textTrailing
        pinBottomConstraint = pinBottom
        pinCenterYConstraint = pinCenterY
        pinTrailingConstraint = pinTrailing

        NSLayoutConstraint.activate([
            cardView.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            cardView.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            cardView.topAnchor.constraint(equalTo: contentView.topAnchor),
            cardView.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),

            highlightOverlay.leadingAnchor.constraint(equalTo: cardView.leadingAnchor),
            highlightOverlay.trailingAnchor.constraint(equalTo: cardView.trailingAnchor),
            highlightOverlay.topAnchor.constraint(equalTo: cardView.topAnchor),
            highlightOverlay.bottomAnchor.constraint(equalTo: cardView.bottomAnchor),

            textLabel.leadingAnchor.constraint(equalTo: cardView.leadingAnchor, constant: 8),
            textTrailing,
            textLabel.topAnchor.constraint(equalTo: cardView.topAnchor, constant: 6),
            textLabel.bottomAnchor.constraint(lessThanOrEqualTo: cardView.bottomAnchor, constant: -6),

            thumbImageView.leadingAnchor.constraint(equalTo: cardView.leadingAnchor, constant: 6),
            thumbImageView.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -6),
            thumbImageView.topAnchor.constraint(equalTo: cardView.topAnchor, constant: 6),
            thumbImageView.bottomAnchor.constraint(equalTo: cardView.bottomAnchor, constant: -6),

            pinTrailing,
            pinBottom,
            pinImageView.widthAnchor.constraint(equalToConstant: 12),
            pinImageView.heightAnchor.constraint(equalToConstant: 12),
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

    func configure(
        excerpt: String,
        pinned: Bool,
        sourceName: String?,
        image: UIImage?,
        textLines: Int,
        pinCentered: Bool,
        dark: Bool
    ) {
        let theme = KeyStyle.theme(dark)
        cardView.backgroundColor = theme.keyBackground
        highlightOverlay.backgroundColor = theme.keyPressHighlight
        textLabel.textColor = theme.keyText
        textLabel.numberOfLines = max(1, textLines)
        pinImageView.tintColor = theme.altKeyText.withAlphaComponent(0.45)
        pinImageView.isHidden = !pinned

        pinBottomConstraint?.isActive = !pinCentered
        pinCenterYConstraint?.isActive = pinCentered
        pinTrailingConstraint?.constant = pinCentered ? -8 : -4
        textTrailingConstraint?.constant = (pinCentered && pinned) ? -24 : -8

        if let image {
            thumbImageView.image = image
            thumbImageView.isHidden = false
            textLabel.isHidden = true
        } else {
            thumbImageView.image = nil
            thumbImageView.isHidden = true
            textLabel.isHidden = false
            textLabel.text = excerpt
        }
    }
}
