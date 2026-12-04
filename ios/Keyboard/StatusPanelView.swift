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
    func statusPanel(_ panel: StatusPanelView, didSelectThemeStyle style: KeyboardThemeStyle)
    func statusPanel(_ panel: StatusPanelView, didSelectCustomSeedARGB argb: UInt32)
    func statusPanelDidCycleThemeAppearance(_ panel: StatusPanelView)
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

    // 主题配色选择弹层（无色 / 安卓同款 / 自定义 + 预设种子色 + 深浅模式）
    private let themeDimView = UIControl()
    private let themeCardView = UIView()
    private let themeScrollView = UIScrollView()
    private let themeContentStack = UIStackView()
    private let themeTitleLabel = UILabel()
    private let themeAppearanceButton = UIButton(type: .system)
    private let themeCloseButton = UIButton(type: .system)
    private let themeModesStack = UIStackView()
    private let themeSwatchesStack = UIStackView()
    private let themeFooterLabel = UILabel()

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
        setupThemePickerOverlay()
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

    private func setupThemePickerOverlay() {
        themeDimView.isHidden = true
        themeDimView.alpha = 0
        themeDimView.translatesAutoresizingMaskIntoConstraints = false
        themeDimView.addTarget(self, action: #selector(dismissThemePicker), for: .touchUpInside)
        addSubview(themeDimView)

        themeCardView.layer.cornerRadius = 18
        themeCardView.layer.shadowColor = UIColor.black.cgColor
        themeCardView.layer.shadowOpacity = 0.25
        themeCardView.layer.shadowRadius = 12
        themeCardView.layer.shadowOffset = CGSize(width: 0, height: 4)
        themeCardView.translatesAutoresizingMaskIntoConstraints = false
        themeDimView.addSubview(themeCardView)

        themeScrollView.showsVerticalScrollIndicator = false
        themeScrollView.showsHorizontalScrollIndicator = false
        themeScrollView.alwaysBounceVertical = false
        themeScrollView.translatesAutoresizingMaskIntoConstraints = false
        themeCardView.addSubview(themeScrollView)

        themeContentStack.axis = .vertical
        themeContentStack.spacing = 8
        themeContentStack.translatesAutoresizingMaskIntoConstraints = false
        themeScrollView.addSubview(themeContentStack)

        // 顶栏：标题 + 外观模式切换按钮 + 关闭按钮
        let headerRow = UIStackView()
        headerRow.axis = .horizontal
        headerRow.alignment = .center
        headerRow.spacing = 6

        themeTitleLabel.text = "主题配色"
        themeTitleLabel.font = GboardFont.font(ofSize: 13, weight: .semibold)
        headerRow.addArrangedSubview(themeTitleLabel)

        let headerSpacer = UIView()
        headerSpacer.setContentHuggingPriority(.defaultLow, for: .horizontal)
        headerRow.addArrangedSubview(headerSpacer)

        var appearConfig = UIButton.Configuration.plain()
        appearConfig.contentInsets = NSDirectionalEdgeInsets(top: 4, leading: 10, bottom: 4, trailing: 10)
        themeAppearanceButton.configuration = appearConfig
        themeAppearanceButton.layer.cornerRadius = 11
        themeAppearanceButton.clipsToBounds = true
        themeAppearanceButton.addTarget(self, action: #selector(handleThemeAppearanceTap), for: .touchUpInside)
        headerRow.addArrangedSubview(themeAppearanceButton)

        var closeConfig = UIButton.Configuration.plain()
        closeConfig.contentInsets = NSDirectionalEdgeInsets(top: 2, leading: 4, bottom: 2, trailing: 4)
        themeCloseButton.configuration = closeConfig
        themeCloseButton.accessibilityLabel = "关闭主题选择"
        themeCloseButton.addTarget(self, action: #selector(dismissThemePicker), for: .touchUpInside)
        headerRow.addArrangedSubview(themeCloseButton)

        themeContentStack.addArrangedSubview(headerRow)

        // 第一排：三套主题模式（无色 / 安卓同款 / 自定义）
        themeModesStack.axis = .horizontal
        themeModesStack.alignment = .fill
        themeModesStack.distribution = .fillEqually
        themeModesStack.spacing = 8
        themeContentStack.addArrangedSubview(themeModesStack)

        // 第二排：预设种子色色板
        themeSwatchesStack.axis = .horizontal
        themeSwatchesStack.alignment = .top
        themeSwatchesStack.distribution = .fillEqually
        themeSwatchesStack.spacing = 4
        themeContentStack.addArrangedSubview(themeSwatchesStack)

        // 底部说明
        themeFooterLabel.font = GboardFont.font(ofSize: 11)
        themeFooterLabel.textAlignment = .center
        themeFooterLabel.lineBreakMode = .byTruncatingTail
        themeContentStack.addArrangedSubview(themeFooterLabel)

        NSLayoutConstraint.activate([
            themeDimView.leadingAnchor.constraint(equalTo: leadingAnchor),
            themeDimView.trailingAnchor.constraint(equalTo: trailingAnchor),
            themeDimView.topAnchor.constraint(equalTo: topAnchor),
            themeDimView.bottomAnchor.constraint(equalTo: bottomAnchor),

            themeCardView.leadingAnchor.constraint(equalTo: themeDimView.leadingAnchor, constant: 10),
            themeCardView.trailingAnchor.constraint(equalTo: themeDimView.trailingAnchor, constant: -10),
            themeCardView.centerYAnchor.constraint(equalTo: themeDimView.centerYAnchor),
            themeCardView.topAnchor.constraint(greaterThanOrEqualTo: themeDimView.topAnchor, constant: 6),
            themeCardView.bottomAnchor.constraint(lessThanOrEqualTo: themeDimView.bottomAnchor, constant: -6),

            themeScrollView.leadingAnchor.constraint(equalTo: themeCardView.leadingAnchor),
            themeScrollView.trailingAnchor.constraint(equalTo: themeCardView.trailingAnchor),
            themeScrollView.topAnchor.constraint(equalTo: themeCardView.topAnchor),
            themeScrollView.bottomAnchor.constraint(equalTo: themeCardView.bottomAnchor),

            themeContentStack.leadingAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.leadingAnchor, constant: 12),
            themeContentStack.trailingAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.trailingAnchor, constant: -12),
            themeContentStack.topAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.topAnchor, constant: 10),
            themeContentStack.bottomAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.bottomAnchor, constant: -10),
            themeContentStack.widthAnchor.constraint(equalTo: themeScrollView.frameLayoutGuide.widthAnchor, constant: -24),
        ])

        let contentHeightConstraint = themeScrollView.heightAnchor.constraint(equalTo: themeContentStack.heightAnchor, constant: 20)
        contentHeightConstraint.priority = .defaultHigh
        contentHeightConstraint.isActive = true
    }

    func update(items: [StatusTileItem], currentSchema: RimeSchema) {
        self.items = items
        self.currentSchema = currentSchema
        collectionView.reloadData()
    }

    func refreshTheme() {
        applyTheme()
    }

    func hideOverlays() {
        dismissSchemaPicker()
        dismissThemePicker()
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

    func presentThemePicker() {
        dismissSchemaPicker()
        rebuildThemePickerContents()

        themeDimView.isHidden = false
        themeCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.16, delay: 0, options: [.curveEaseOut]) {
            self.themeDimView.alpha = 1
            self.themeCardView.transform = .identity
        }
    }

    @objc private func dismissThemePicker() {
        guard !themeDimView.isHidden else { return }
        UIView.animate(withDuration: 0.12, animations: {
            self.themeDimView.alpha = 0
        }) { _ in
            self.themeDimView.isHidden = true
        }
    }

    private func rebuildThemePickerContents() {
        let s = SharedSettings.shared
        let theme = KeyStyle.theme(isDark)
        let currentStyle = s.themeStyle
        let currentSeed = s.themeCustomSeedARGB

        themeDimView.backgroundColor = theme.scrim
        themeCardView.backgroundColor = theme.popupBackground
        themeCardView.layer.borderWidth = 1
        themeCardView.layer.borderColor = theme.popupGlassStroke.cgColor

        themeTitleLabel.textColor = theme.keyText
        var appearConfig = themeAppearanceButton.configuration ?? UIButton.Configuration.plain()
        var titleAttrs = AttributeContainer()
        titleAttrs.uiKit.font = GboardFont.font(ofSize: 12, weight: .medium)
        titleAttrs.uiKit.foregroundColor = theme.keyText
        appearConfig.attributedTitle = AttributedString("外观：\(s.themeAppearance.displayName)", attributes: titleAttrs)
        appearConfig.baseForegroundColor = theme.keyText
        themeAppearanceButton.configuration = appearConfig
        themeAppearanceButton.backgroundColor = theme.surfaceContainerHigh

        var closeConfig = themeCloseButton.configuration ?? UIButton.Configuration.plain()
        closeConfig.image = MaterialIcons.image(.close, size: 18, color: theme.candidateComment)
        themeCloseButton.configuration = closeConfig

        // 重建 3 个主题风格按钮
        themeModesStack.arrangedSubviews.forEach {
            themeModesStack.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }
        for (idx, style) in KeyboardThemeStyle.allCases.enumerated() {
            let selected = (style == currentStyle)
            let dotColor: UIColor
            switch style {
            case .nativeNeutral:
                dotColor = isDark ? UIColor(white: 0.55, alpha: 1) : UIColor(white: 0.72, alpha: 1)
            case .androidMonet:
                dotColor = IfboardTheme.color(IfboardTheme.androidDefaultSeedARGB)
            case .custom:
                dotColor = IfboardTheme.color(currentSeed)
            }
            let btn = ThemeModeOptionButton(
                title: style.shortName,
                dotColor: dotColor,
                selected: selected,
                theme: theme
            )
            btn.tag = idx
            btn.heightAnchor.constraint(equalToConstant: 42).isActive = true
            btn.addTarget(self, action: #selector(handleThemeStyleTap(_:)), for: .touchUpInside)
            themeModesStack.addArrangedSubview(btn)
        }

        // 重建 6 个预设种子色圆钮
        themeSwatchesStack.arrangedSubviews.forEach {
            themeSwatchesStack.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }
        for (idx, preset) in ThemeColorPreset.presets.enumerated() {
            let selected = (currentStyle == .custom) && ((currentSeed & 0x00FFFFFF) == (preset.argb & 0x00FFFFFF))
            let swatch = ThemeSwatchButton(
                preset: preset,
                selected: selected,
                theme: theme
            )
            swatch.tag = idx
            swatch.addTarget(self, action: #selector(handleThemeSwatchTap(_:)), for: .touchUpInside)
            themeSwatchesStack.addArrangedSubview(swatch)
        }

        // 底部说明文字
        switch currentStyle {
        case .nativeNeutral:
            themeFooterLabel.text = "当前：Apple 原生中性无色 · 点击下方色圆可快速切自定义色"
        case .androidMonet:
            themeFooterLabel.text = "当前：安卓同款 Monet #769CDF"
        case .custom:
            let hex = SharedSettings.formatHexRGB(currentSeed)
            themeFooterLabel.text = "当前：自定义 \(hex) · 任意颜色可在主 App 取色器中选择"
        }
        themeFooterLabel.textColor = theme.candidateComment
    }

    @objc private func handleThemeStyleTap(_ sender: UIControl) {
        let all = KeyboardThemeStyle.allCases
        guard sender.tag >= 0 && sender.tag < all.count else { return }
        delegate?.statusPanel(self, didSelectThemeStyle: all[sender.tag])
    }

    @objc private func handleThemeSwatchTap(_ sender: UIControl) {
        let presets = ThemeColorPreset.presets
        guard sender.tag >= 0 && sender.tag < presets.count else { return }
        delegate?.statusPanel(self, didSelectCustomSeedARGB: presets[sender.tag].argb)
    }

    @objc private func handleThemeAppearanceTap() {
        delegate?.statusPanelDidCycleThemeAppearance(self)
    }

    private func applyTheme() {
        collectionView.reloadData()
        if !themeDimView.isHidden {
            rebuildThemePickerContents()
        }
    }

    // MARK: 长按拖拽排序（对齐安卓 ItemTouchHelper）

    @objc private func handleLongPressDrag(_ gesture: UILongPressGestureRecognizer) {
        let point = gesture.location(in: collectionView)
        switch gesture.state {
        case .began:
            dismissSchemaPicker()
            dismissThemePicker()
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

/// 键盘内主题选择弹层的模式选项按钮（无色 / 安卓同款 / 自定义）
private final class ThemeModeOptionButton: UIControl {
    private let dotView = UIView()
    private let titleLabel = UILabel()

    init(title: String, dotColor: UIColor, selected: Bool, theme: IfboardTheme) {
        super.init(frame: .zero)
        layer.cornerRadius = 12
        backgroundColor = selected ? theme.genericActiveBackground : theme.surfaceContainerHigh

        let stack = UIStackView()
        stack.axis = .horizontal
        stack.alignment = .center
        stack.spacing = 6
        stack.isUserInteractionEnabled = false
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)

        dotView.backgroundColor = dotColor
        dotView.layer.cornerRadius = 6
        dotView.layer.borderWidth = 1.2
        dotView.layer.borderColor = (selected ? theme.genericActiveForeground : theme.keyText).withAlphaComponent(0.35).cgColor
        dotView.translatesAutoresizingMaskIntoConstraints = false
        stack.addArrangedSubview(dotView)

        titleLabel.text = title
        titleLabel.font = GboardFont.font(ofSize: 13, weight: selected ? .semibold : .regular)
        titleLabel.textColor = selected ? theme.genericActiveForeground : theme.keyText
        titleLabel.lineBreakMode = .byTruncatingTail
        stack.addArrangedSubview(titleLabel)

        NSLayoutConstraint.activate([
            dotView.widthAnchor.constraint(equalToConstant: 12),
            dotView.heightAnchor.constraint(equalToConstant: 12),
            stack.centerXAnchor.constraint(equalTo: centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: centerYAnchor),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 6),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -6),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet { alpha = isHighlighted ? 0.72 : 1.0 }
    }
}

/// 键盘内预设种子色圆钮
private final class ThemeSwatchButton: UIControl {
    init(preset: ThemeColorPreset, selected: Bool, theme: IfboardTheme) {
        super.init(frame: .zero)
        let stack = UIStackView()
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 4
        stack.isUserInteractionEnabled = false
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)

        let ring = UIView()
        ring.layer.cornerRadius = 17
        ring.layer.borderWidth = selected ? 2.0 : 0
        ring.layer.borderColor = theme.genericActiveBackground.cgColor
        ring.translatesAutoresizingMaskIntoConstraints = false
        stack.addArrangedSubview(ring)

        let circle = UIView()
        circle.backgroundColor = IfboardTheme.color(preset.argb)
        circle.layer.cornerRadius = 13
        circle.translatesAutoresizingMaskIntoConstraints = false
        ring.addSubview(circle)

        if selected {
            let check = UIImageView(image: MaterialIcons.image(.done, size: 16, color: .white))
            check.contentMode = .center
            check.translatesAutoresizingMaskIntoConstraints = false
            circle.addSubview(check)
            NSLayoutConstraint.activate([
                check.centerXAnchor.constraint(equalTo: circle.centerXAnchor),
                check.centerYAnchor.constraint(equalTo: circle.centerYAnchor),
            ])
        }

        let nameLabel = UILabel()
        nameLabel.text = preset.name
        nameLabel.font = GboardFont.font(ofSize: 10.5, weight: selected ? .semibold : .regular)
        nameLabel.textColor = selected ? theme.keyText : theme.candidateComment
        nameLabel.textAlignment = .center
        stack.addArrangedSubview(nameLabel)

        NSLayoutConstraint.activate([
            ring.widthAnchor.constraint(equalToConstant: 34),
            ring.heightAnchor.constraint(equalToConstant: 34),
            circle.widthAnchor.constraint(equalToConstant: 26),
            circle.heightAnchor.constraint(equalToConstant: 26),
            circle.centerXAnchor.constraint(equalTo: ring.centerXAnchor),
            circle.centerYAnchor.constraint(equalTo: ring.centerYAnchor),

            stack.topAnchor.constraint(equalTo: topAnchor),
            stack.bottomAnchor.constraint(equalTo: bottomAnchor),
            stack.leadingAnchor.constraint(equalTo: leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: trailingAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet { alpha = isHighlighted ? 0.72 : 1.0 }
    }
}
