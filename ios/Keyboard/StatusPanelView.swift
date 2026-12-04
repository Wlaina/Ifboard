import UIKit

/// 状态面板中单个功能磁贴模型（对齐安卓 `StatusAreaEntry.kt` + 参考截图）
struct StatusTileItem: Equatable {
    enum Kind: String, Equatable {
        case autoSpace = "a:AutoSpace"
        case clipSync = "a:ClipSync"
        case transfer = "a:Transfer"
        case traditionalization = "f:rime-traditionalization"
        case fullShape = "f:rime-full_shape"
        case emoji = "f:rime-emoji"
        case asciiPunct = "f:rime-ascii_punct"
        case searchSingleChar = "f:rime-search_single_char"
        case theme = "a:ThemeList"
        case inputMethod = "a:InputMethod"
        case reloadConfig = "a:ReloadConfig"
        case virtualKeyboard = "a:Keyboard"
        case schema = "f:rime-schema"
    }

    enum Icon: Equatable {
        case material(MaterialIcon)
        case text(String)
    }

    let kind: Kind
    let label: String
    let icon: Icon
    let active: Bool
    let isPlaceholder: Bool

    var orderKey: String { kind.rawValue }
}

protocol StatusPanelViewDelegate: AnyObject {
    func statusPanel(_ panel: StatusPanelView, didSelectTile kind: StatusTileItem.Kind)
    func statusPanel(_ panel: StatusPanelView, didSelectSchema schema: RimeSchema)
    func statusPanel(_ panel: StatusPanelView, didReorderKeys keys: [String])
    func statusPanelDidTriggerHaptic(_ panel: StatusPanelView)
}

/// 对齐安卓 `StatusAreaWindow.kt` & `StatusAreaEntryUi.kt` 的状态面板：
/// - 两列圆角胶囊磁贴（圆角 26pt、胶囊高 52pt、行高 62pt，左右边距 11pt）
/// - 激活态用主题 `genericActiveBackground` / `genericActiveForeground`，未激活态用 `keyBackground` / `keyText`
/// - 支持长按拖拽自由排序并持久化顺序
/// - 点击「方案」磁贴时在面板内弹出方案切换浮层菜单（雾凇拼音 / 小鹤双拼）
final class StatusPanelView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    weak var delegate: StatusPanelViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    private var items: [StatusTileItem] = []
    private var currentSchema: RimeSchema = .rimeIce
    private let collectionView: UICollectionView
    private var draggingIndexPath: IndexPath?

    // 方案切换弹层
    private let schemaDimView = UIControl()
    private let schemaCardView = UIView()
    private let schemaStackView = UIStackView()

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.minimumInteritemSpacing = 0
        layout.minimumLineSpacing = 0
        layout.sectionInset = UIEdgeInsets(top: 10, left: 11, bottom: 10, right: 11)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false

        setupCollectionView()
        setupSchemaPickerOverlay()
        applyTheme()
    }

    required init?(coder: NSCoder) { fatalError() }

    private func setupCollectionView() {
        collectionView.backgroundColor = .clear
        collectionView.alwaysBounceVertical = true
        collectionView.showsVerticalScrollIndicator = false
        collectionView.dataSource = self
        collectionView.delegate = self
        collectionView.register(StatusTileCell.self, forCellWithReuseIdentifier: StatusTileCell.reuseID)
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(collectionView)

        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPressDrag(_:)))
        longPress.minimumPressDuration = 0.35
        collectionView.addGestureRecognizer(longPress)

        NSLayoutConstraint.activate([
            collectionView.leadingAnchor.constraint(equalTo: leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: trailingAnchor),
            collectionView.topAnchor.constraint(equalTo: topAnchor),
            collectionView.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    private func setupSchemaPickerOverlay() {
        schemaDimView.isHidden = true
        schemaDimView.alpha = 0
        schemaDimView.translatesAutoresizingMaskIntoConstraints = false
        schemaDimView.addTarget(self, action: #selector(dismissSchemaPicker), for: .touchUpInside)
        addSubview(schemaDimView)

        schemaCardView.layer.cornerRadius = 18
        schemaCardView.layer.shadowColor = UIColor.black.cgColor
        schemaCardView.layer.shadowOpacity = 0.25
        schemaCardView.layer.shadowRadius = 12
        schemaCardView.layer.shadowOffset = CGSize(width: 0, height: 4)
        schemaCardView.translatesAutoresizingMaskIntoConstraints = false
        schemaDimView.addSubview(schemaCardView)

        schemaStackView.axis = .vertical
        schemaStackView.spacing = 6
        schemaStackView.translatesAutoresizingMaskIntoConstraints = false
        schemaCardView.addSubview(schemaStackView)

        NSLayoutConstraint.activate([
            schemaDimView.leadingAnchor.constraint(equalTo: leadingAnchor),
            schemaDimView.trailingAnchor.constraint(equalTo: trailingAnchor),
            schemaDimView.topAnchor.constraint(equalTo: topAnchor),
            schemaDimView.bottomAnchor.constraint(equalTo: bottomAnchor),

            schemaCardView.centerXAnchor.constraint(equalTo: schemaDimView.centerXAnchor),
            schemaCardView.centerYAnchor.constraint(equalTo: schemaDimView.centerYAnchor),
            schemaCardView.widthAnchor.constraint(equalToConstant: 210),

            schemaStackView.leadingAnchor.constraint(equalTo: schemaCardView.leadingAnchor, constant: 10),
            schemaStackView.trailingAnchor.constraint(equalTo: schemaCardView.trailingAnchor, constant: -10),
            schemaStackView.topAnchor.constraint(equalTo: schemaCardView.topAnchor, constant: 10),
            schemaStackView.bottomAnchor.constraint(equalTo: schemaCardView.bottomAnchor, constant: -10),
        ])
    }

    func update(items: [StatusTileItem], currentSchema: RimeSchema) {
        self.items = items
        self.currentSchema = currentSchema
        collectionView.reloadData()
    }

    func hideOverlays() {
        dismissSchemaPicker()
    }

    func presentSchemaPicker() {
        let theme = KeyStyle.theme(isDark)
        schemaDimView.backgroundColor = theme.scrim
        schemaCardView.backgroundColor = theme.popupBackground

        schemaStackView.arrangedSubviews.forEach {
            schemaStackView.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }

        let titleLabel = UILabel()
        titleLabel.text = "切换输入方案"
        titleLabel.font = GboardFont.font(ofSize: 12, weight: .medium)
        titleLabel.textColor = theme.candidateComment
        titleLabel.textAlignment = .center
        schemaStackView.addArrangedSubview(titleLabel)

        for schema in RimeSchema.allCases {
            let selected = (schema == currentSchema)
            let btn = UIButton(type: .system)
            btn.setTitle(schema.displayName, for: .normal)
            btn.titleLabel?.font = GboardFont.font(ofSize: 15, weight: selected ? .semibold : .regular)
            btn.setTitleColor(selected ? theme.genericActiveForeground : theme.keyText, for: .normal)
            btn.backgroundColor = selected ? theme.genericActiveBackground : theme.surfaceContainerHigh
            btn.layer.cornerRadius = 12
            btn.heightAnchor.constraint(equalToConstant: 40).isActive = true
            btn.tag = RimeSchema.allCases.firstIndex(of: schema) ?? 0
            btn.addTarget(self, action: #selector(handleSchemaChoiceTap(_:)), for: .touchUpInside)
            schemaStackView.addArrangedSubview(btn)
        }

        schemaDimView.isHidden = false
        schemaCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.16, delay: 0, options: [.curveEaseOut]) {
            self.schemaDimView.alpha = 1
            self.schemaCardView.transform = .identity
        }
    }

    @objc private func dismissSchemaPicker() {
        guard !schemaDimView.isHidden else { return }
        UIView.animate(withDuration: 0.12, animations: {
            self.schemaDimView.alpha = 0
        }) { _ in
            self.schemaDimView.isHidden = true
        }
    }

    @objc private func handleSchemaChoiceTap(_ sender: UIButton) {
        let all = RimeSchema.allCases
        guard sender.tag >= 0 && sender.tag < all.count else { return }
        let chosen = all[sender.tag]
        dismissSchemaPicker()
        delegate?.statusPanel(self, didSelectSchema: chosen)
    }

    private func applyTheme() {
        collectionView.reloadData()
    }

    // MARK: 长按拖拽排序（对齐安卓 ItemTouchHelper）

    @objc private func handleLongPressDrag(_ gesture: UILongPressGestureRecognizer) {
        let point = gesture.location(in: collectionView)
        switch gesture.state {
        case .began:
            dismissSchemaPicker()
            guard let indexPath = collectionView.indexPathForItem(at: point) else { return }
            draggingIndexPath = indexPath
            delegate?.statusPanelDidTriggerHaptic(self)
            collectionView.beginInteractiveMovementForItem(at: indexPath)
            if let cell = collectionView.cellForItem(at: indexPath) {
                UIView.animate(withDuration: 0.12) {
                    cell.transform = CGAffineTransform(scaleX: 1.06, y: 1.06)
                }
            }
        case .changed:
            collectionView.updateInteractiveMovementTargetPosition(point)
        case .ended:
            if let idx = draggingIndexPath, let cell = collectionView.cellForItem(at: idx) {
                UIView.animate(withDuration: 0.12) { cell.transform = .identity }
            }
            collectionView.endInteractiveMovement()
            draggingIndexPath = nil
        default:
            if let idx = draggingIndexPath, let cell = collectionView.cellForItem(at: idx) {
                UIView.animate(withDuration: 0.12) { cell.transform = .identity }
            }
            collectionView.cancelInteractiveMovement()
            draggingIndexPath = nil
        }
    }

    // MARK: UICollectionViewDataSource & Delegate

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        items.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: StatusTileCell.reuseID, for: indexPath) as! StatusTileCell
        cell.configure(item: items[indexPath.item], dark: isDark)
        return cell
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.item < items.count else { return }
        let item = items[indexPath.item]
        if item.kind == .schema {
            presentSchemaPicker()
        } else {
            delegate?.statusPanel(self, didSelectTile: item.kind)
        }
    }

    func collectionView(_ collectionView: UICollectionView, canMoveItemAt indexPath: IndexPath) -> Bool {
        true
    }

    func collectionView(_ collectionView: UICollectionView, moveItemAt sourceIndexPath: IndexPath, to destinationIndexPath: IndexPath) {
        guard sourceIndexPath.item < items.count, destinationIndexPath.item < items.count else { return }
        let moved = items.remove(at: sourceIndexPath.item)
        items.insert(moved, at: destinationIndexPath.item)
        draggingIndexPath = destinationIndexPath
        delegate?.statusPanel(self, didReorderKeys: items.map { $0.orderKey })
    }

    func collectionView(_ collectionView: UICollectionView,
                        layout collectionViewLayout: UICollectionViewLayout,
                        sizeForItemAt indexPath: IndexPath) -> CGSize {
        let available = max(120, collectionView.bounds.width - 22)
        let width = floor(available / 2)
        return CGSize(width: width, height: 62)
    }

    // MARK: 默认磁贴构建与排序恢复

    static func buildOrderedItems(
        autoSpace: Bool,
        clipSyncEnabled: Bool,
        clipSyncShortState: String,
        traditionalization: Bool,
        fullShape: Bool,
        emoji: Bool,
        asciiPunct: Bool,
        searchSingleChar: Bool,
        schema: RimeSchema,
        savedOrder: [String]
    ) -> [StatusTileItem] {
        // 默认顺序按参考截图排列（去掉 iOS 无法实现的悬浮键盘）
        let defaults: [StatusTileItem] = [
            StatusTileItem(
                kind: .autoSpace,
                label: "「. ,」后加空格",
                icon: .material(.spaceBar),
                active: autoSpace,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .transfer,
                label: "传输文件·未实现",
                icon: .material(.send),
                active: false,
                isPlaceholder: true
            ),
            StatusTileItem(
                kind: .clipSync,
                label: clipSyncEnabled ? "同步·\(clipSyncShortState)" : "剪贴板同步",
                icon: .material(.contentPaste),
                active: clipSyncEnabled,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .traditionalization,
                label: traditionalization ? "繁 → 简" : "简 → 繁",
                icon: .text(traditionalization ? "繁" : "简"),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .fullShape,
                label: fullShape ? "全角 → 半角" : "半角 → 全角",
                icon: .text(fullShape ? "全" : "半"),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .emoji,
                label: emoji ? "😄 → 💀" : "💀 → 😄",
                icon: .text(emoji ? "😄" : "💀"),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .asciiPunct,
                label: asciiPunct ? "$ → ¥" : "¥ → $",
                icon: .text(asciiPunct ? "$" : "¥"),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .searchSingleChar,
                label: searchSingleChar ? "单字 → 正常" : "正常 → 单字",
                icon: .text(searchSingleChar ? "单" : "正"),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .theme,
                label: "主题",
                icon: .material(.palette),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .inputMethod,
                label: "输入法设置",
                icon: .material(.language),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .reloadConfig,
                label: "重载配置",
                icon: .material(.sync),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .virtualKeyboard,
                label: "虚拟键盘",
                icon: .material(.keyboard),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .schema,
                label: schema.statusLabel,
                icon: .material(.code),
                active: false,
                isPlaceholder: false
            ),
        ]

        guard !savedOrder.isEmpty else { return defaults }
        var rank: [String: Int] = [:]
        for (i, k) in savedOrder.enumerated() {
            rank[k] = i
        }
        return defaults.enumerated().sorted { a, b in
            let ra = rank[a.element.orderKey] ?? Int.max
            let rb = rank[b.element.orderKey] ?? Int.max
            if ra != rb { return ra < rb }
            return a.offset < b.offset
        }.map { $0.element }
    }
}

/// 单个双列胶囊磁贴（严格对齐安卓 `StatusAreaEntryUi.kt`：52pt 高、26pt 圆角、28×28 图标框 + 12pt 间距 + 14pt 单行文字）
private final class StatusTileCell: UICollectionViewCell {
    static let reuseID = "StatusTileCell"

    private let pillView = UIView()
    private let highlightOverlay = UIView()
    private let iconBox = UIView()
    private let iconImageView = UIImageView()
    private let textIconLabel = UILabel()
    private let titleLabel = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.backgroundColor = .clear

        pillView.layer.cornerRadius = 26
        pillView.clipsToBounds = true
        pillView.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(pillView)

        highlightOverlay.isUserInteractionEnabled = false
        highlightOverlay.alpha = 0
        highlightOverlay.translatesAutoresizingMaskIntoConstraints = false
        pillView.addSubview(highlightOverlay)

        iconBox.translatesAutoresizingMaskIntoConstraints = false
        pillView.addSubview(iconBox)

        iconImageView.contentMode = .scaleAspectFit
        iconImageView.translatesAutoresizingMaskIntoConstraints = false
        iconBox.addSubview(iconImageView)

        textIconLabel.textAlignment = .center
        textIconLabel.font = UIFont.systemFont(ofSize: 18, weight: .semibold)
        textIconLabel.adjustsFontSizeToFitWidth = true
        textIconLabel.minimumScaleFactor = 0.7
        textIconLabel.translatesAutoresizingMaskIntoConstraints = false
        iconBox.addSubview(textIconLabel)

        titleLabel.font = GboardFont.font(ofSize: 14)
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.numberOfLines = 1
        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        pillView.addSubview(titleLabel)

        NSLayoutConstraint.activate([
            pillView.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 5),
            pillView.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -5),
            pillView.centerYAnchor.constraint(equalTo: contentView.centerYAnchor),
            pillView.heightAnchor.constraint(equalToConstant: 52),

            highlightOverlay.leadingAnchor.constraint(equalTo: pillView.leadingAnchor),
            highlightOverlay.trailingAnchor.constraint(equalTo: pillView.trailingAnchor),
            highlightOverlay.topAnchor.constraint(equalTo: pillView.topAnchor),
            highlightOverlay.bottomAnchor.constraint(equalTo: pillView.bottomAnchor),

            iconBox.leadingAnchor.constraint(equalTo: pillView.leadingAnchor, constant: 18),
            iconBox.centerYAnchor.constraint(equalTo: pillView.centerYAnchor),
            iconBox.widthAnchor.constraint(equalToConstant: 28),
            iconBox.heightAnchor.constraint(equalToConstant: 28),

            iconImageView.centerXAnchor.constraint(equalTo: iconBox.centerXAnchor),
            iconImageView.centerYAnchor.constraint(equalTo: iconBox.centerYAnchor),
            iconImageView.widthAnchor.constraint(equalToConstant: 22),
            iconImageView.heightAnchor.constraint(equalToConstant: 22),

            textIconLabel.leadingAnchor.constraint(equalTo: iconBox.leadingAnchor),
            textIconLabel.trailingAnchor.constraint(equalTo: iconBox.trailingAnchor),
            textIconLabel.topAnchor.constraint(equalTo: iconBox.topAnchor),
            textIconLabel.bottomAnchor.constraint(equalTo: iconBox.bottomAnchor),

            titleLabel.leadingAnchor.constraint(equalTo: iconBox.trailingAnchor, constant: 12),
            titleLabel.trailingAnchor.constraint(equalTo: pillView.trailingAnchor, constant: -14),
            titleLabel.centerYAnchor.constraint(equalTo: pillView.centerYAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: isHighlighted ? 0.06 : 0.14, delay: 0, options: [.beginFromCurrentState]) {
                self.highlightOverlay.alpha = self.isHighlighted ? 1 : 0
            }
        }
    }

    func configure(item: StatusTileItem, dark: Bool) {
        let theme = KeyStyle.theme(dark)
        let fg = item.active ? theme.genericActiveForeground : (item.isPlaceholder ? theme.candidateComment : theme.keyText)
        let bg = item.active ? theme.genericActiveBackground : theme.keyBackground

        pillView.backgroundColor = bg
        highlightOverlay.backgroundColor = theme.keyPressHighlight
        titleLabel.text = item.label
        titleLabel.textColor = fg

        switch item.icon {
        case .material(let icon):
            iconImageView.isHidden = false
            textIconLabel.isHidden = true
            iconImageView.image = MaterialIcons.image(icon, size: 22, color: fg)
        case .text(let s):
            iconImageView.isHidden = true
            textIconLabel.isHidden = false
            textIconLabel.text = s
            textIconLabel.textColor = fg
        }
    }
}
