import UIKit

/// 状态面板中单个功能磁贴模型（对齐安卓 `StatusAreaEntry.kt` + 参考截图）
struct StatusTileItem: Equatable {
    enum Kind: String, Equatable {
        case autoSpace = "a:AutoSpace"
        case oneHanded = "a:FloatingKeyboard"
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
        case fuzzyPinyin = "a:FuzzyPinyin"
        case dictSync = "a:DictSync"
        case textEditing = "a:TextEditing"
        case perfLog = "a:PerfLog"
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
    func statusPanel(_ panel: StatusPanelView, didToggleFuzzyZhChSh enabled: Bool)
    func statusPanel(_ panel: StatusPanelView, didToggleFuzzyEnEng enabled: Bool)
    func statusPanel(_ panel: StatusPanelView, didToggleFuzzyInIng enabled: Bool)
    func statusPanel(_ panel: StatusPanelView, didToggleFlypyShowRawCode enabled: Bool)
    func statusPanelDidRequestDictSyncNow(_ panel: StatusPanelView)
    func statusPanel(_ panel: StatusPanelView, didSelectThemeStyle style: KeyboardThemeStyle)
    func statusPanel(_ panel: StatusPanelView, didSelectCustomSeedARGB argb: UInt32, silent: Bool)
    func statusPanelDidCycleThemeAppearance(_ panel: StatusPanelView)
    func statusPanelDidTogglePerfLogging(_ panel: StatusPanelView)
    func statusPanelDidCopyPerfLog(_ panel: StatusPanelView)
    func statusPanelDidClearPerfLog(_ panel: StatusPanelView)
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
    private var lastLayoutWidth: CGFloat = 0

    // 方案切换弹层
    private let schemaDimView = UIControl()
    private let schemaCardView = ShadowCardView(cornerRadius: 18)
    private let schemaStackView = UIStackView()

    // 性能日志操作弹层（无 App Group 时也可在键盘内直接导出）
    private let perfDimView = UIControl()
    private let perfCardView = ShadowCardView(cornerRadius: 18)
    private let perfStackView = UIStackView()

    // 模糊音与双拼原始显示设置弹层（无 App Group 时也可在键盘内直接切换）
    private let fuzzyDimView = UIControl()
    private let fuzzyCardView = ShadowCardView(cornerRadius: 18)
    private let fuzzyStackView = UIStackView()

    // 词库同步状态与手动触发弹层（无 App Group 时可在键盘内查看上次同步时间与结果）
    private let dictSyncDimView = UIControl()
    private let dictSyncCardView = ShadowCardView(cornerRadius: 18)
    private let dictSyncStackView = UIStackView()
    private var lastDictSyncSnapshot: DictSyncStatusSnapshot?

    // 主题配色与键盘内取色弹层（无色 / 安卓同款 / 自定义 + 24 色色板 + HSB 连续滑条 + 深浅模式）
    private enum ColorPickerTab: Int {
        case palette = 0
        case sliders = 1
    }
    private var colorPickerTab: ColorPickerTab = .palette
    private var currentH: Double = 0.04
    private var currentS: Double = 0.60
    private var currentB: Double = 0.85
    private var lastLiveColorDispatch: CFTimeInterval = 0

    private let themeDimView = UIControl()
    private let themeCardView = ShadowCardView(cornerRadius: 18)
    private let themeScrollView = UIScrollView()
    private let themeContentStack = UIStackView()
    private let themeTitleLabel = UILabel()
    private let themeAppearanceButton = UIButton(type: .system)
    private let themeCloseButton = UIButton(type: .system)
    private let themeModesStack = UIStackView()
    private let colorTabRow = UIStackView()
    private let paletteTabButton = UIButton(type: .system)
    private let slidersTabButton = UIButton(type: .system)
    private let colorPreviewDot = UIView()
    private let colorHexLabel = UILabel()
    private let themeSwatchesGridStack = UIStackView()
    private let themeSlidersStack = UIStackView()
    private let hueSlider = ColorGradientSlider(kind: .hue)
    private let satSlider = ColorGradientSlider(kind: .saturation)
    private let briSlider = ColorGradientSlider(kind: .brightness)
    private let themeFooterLabel = UILabel()
    private var hasSetupThemePicker = false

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
        setupPerfLogOverlay()
        setupFuzzyPinyinOverlay()
        setupDictSyncOverlay()
        // 24 色色板与 HSB 渐变取色弹层推迟至首次点击「主题」磁贴时懒创建，减少冷启动初始化耗时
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

    private func setupPerfLogOverlay() {
        perfDimView.isHidden = true
        perfDimView.alpha = 0
        perfDimView.translatesAutoresizingMaskIntoConstraints = false
        perfDimView.addTarget(self, action: #selector(dismissPerfLogOverlay), for: .touchUpInside)
        addSubview(perfDimView)

        perfCardView.translatesAutoresizingMaskIntoConstraints = false
        perfDimView.addSubview(perfCardView)

        perfStackView.axis = .vertical
        perfStackView.spacing = 6
        perfStackView.translatesAutoresizingMaskIntoConstraints = false
        perfCardView.addSubview(perfStackView)

        NSLayoutConstraint.activate([
            perfDimView.leadingAnchor.constraint(equalTo: leadingAnchor),
            perfDimView.trailingAnchor.constraint(equalTo: trailingAnchor),
            perfDimView.topAnchor.constraint(equalTo: topAnchor),
            perfDimView.bottomAnchor.constraint(equalTo: bottomAnchor),

            perfCardView.centerXAnchor.constraint(equalTo: perfDimView.centerXAnchor),
            perfCardView.centerYAnchor.constraint(equalTo: perfDimView.centerYAnchor),
            perfCardView.widthAnchor.constraint(equalToConstant: 230),

            perfStackView.leadingAnchor.constraint(equalTo: perfCardView.leadingAnchor, constant: 10),
            perfStackView.trailingAnchor.constraint(equalTo: perfCardView.trailingAnchor, constant: -10),
            perfStackView.topAnchor.constraint(equalTo: perfCardView.topAnchor, constant: 10),
            perfStackView.bottomAnchor.constraint(equalTo: perfCardView.bottomAnchor, constant: -10),
        ])
    }

    private func setupFuzzyPinyinOverlay() {
        fuzzyDimView.isHidden = true
        fuzzyDimView.alpha = 0
        fuzzyDimView.translatesAutoresizingMaskIntoConstraints = false
        fuzzyDimView.addTarget(self, action: #selector(dismissFuzzyPinyinOverlay), for: .touchUpInside)
        addSubview(fuzzyDimView)

        fuzzyCardView.translatesAutoresizingMaskIntoConstraints = false
        fuzzyDimView.addSubview(fuzzyCardView)

        fuzzyStackView.axis = .vertical
        fuzzyStackView.spacing = 6
        fuzzyStackView.translatesAutoresizingMaskIntoConstraints = false
        fuzzyCardView.addSubview(fuzzyStackView)

        NSLayoutConstraint.activate([
            fuzzyDimView.leadingAnchor.constraint(equalTo: leadingAnchor),
            fuzzyDimView.trailingAnchor.constraint(equalTo: trailingAnchor),
            fuzzyDimView.topAnchor.constraint(equalTo: topAnchor),
            fuzzyDimView.bottomAnchor.constraint(equalTo: bottomAnchor),

            fuzzyCardView.centerXAnchor.constraint(equalTo: fuzzyDimView.centerXAnchor),
            fuzzyCardView.centerYAnchor.constraint(equalTo: fuzzyDimView.centerYAnchor),
            fuzzyCardView.widthAnchor.constraint(lessThanOrEqualTo: fuzzyDimView.widthAnchor, constant: -24),
            fuzzyCardView.widthAnchor.constraint(greaterThanOrEqualToConstant: 256),

            fuzzyStackView.leadingAnchor.constraint(equalTo: fuzzyCardView.leadingAnchor, constant: 10),
            fuzzyStackView.trailingAnchor.constraint(equalTo: fuzzyCardView.trailingAnchor, constant: -10),
            fuzzyStackView.topAnchor.constraint(equalTo: fuzzyCardView.topAnchor, constant: 10),
            fuzzyStackView.bottomAnchor.constraint(equalTo: fuzzyCardView.bottomAnchor, constant: -10),
        ])
    }

    private func setupDictSyncOverlay() {
        dictSyncDimView.isHidden = true
        dictSyncDimView.alpha = 0
        dictSyncDimView.translatesAutoresizingMaskIntoConstraints = false
        dictSyncDimView.addTarget(self, action: #selector(dismissDictSyncOverlay), for: .touchUpInside)
        addSubview(dictSyncDimView)

        dictSyncCardView.translatesAutoresizingMaskIntoConstraints = false
        dictSyncDimView.addSubview(dictSyncCardView)

        dictSyncStackView.axis = .vertical
        dictSyncStackView.spacing = 6
        dictSyncStackView.translatesAutoresizingMaskIntoConstraints = false
        dictSyncCardView.addSubview(dictSyncStackView)

        NSLayoutConstraint.activate([
            dictSyncDimView.leadingAnchor.constraint(equalTo: leadingAnchor),
            dictSyncDimView.trailingAnchor.constraint(equalTo: trailingAnchor),
            dictSyncDimView.topAnchor.constraint(equalTo: topAnchor),
            dictSyncDimView.bottomAnchor.constraint(equalTo: bottomAnchor),

            dictSyncCardView.centerXAnchor.constraint(equalTo: dictSyncDimView.centerXAnchor),
            dictSyncCardView.centerYAnchor.constraint(equalTo: dictSyncDimView.centerYAnchor),
            dictSyncCardView.widthAnchor.constraint(lessThanOrEqualTo: dictSyncDimView.widthAnchor, constant: -20),
            dictSyncCardView.widthAnchor.constraint(greaterThanOrEqualToConstant: 268),

            dictSyncStackView.leadingAnchor.constraint(equalTo: dictSyncCardView.leadingAnchor, constant: 12),
            dictSyncStackView.trailingAnchor.constraint(equalTo: dictSyncCardView.trailingAnchor, constant: -12),
            dictSyncStackView.topAnchor.constraint(equalTo: dictSyncCardView.topAnchor, constant: 10),
            dictSyncStackView.bottomAnchor.constraint(equalTo: dictSyncCardView.bottomAnchor, constant: -10),
        ])
    }

    private func setupThemePickerOverlay() {
        themeDimView.isHidden = true
        themeDimView.alpha = 0
        themeDimView.translatesAutoresizingMaskIntoConstraints = false
        themeDimView.addTarget(self, action: #selector(dismissThemePicker), for: .touchUpInside)
        addSubview(themeDimView)

        themeCardView.translatesAutoresizingMaskIntoConstraints = false
        themeDimView.addSubview(themeCardView)

        themeScrollView.showsVerticalScrollIndicator = false
        themeScrollView.showsHorizontalScrollIndicator = false
        themeScrollView.alwaysBounceVertical = true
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

        themeTitleLabel.text = "主题与取色"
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

        // 第二排：取色方式切换（24 色板 / 调色滑条）+ 当前种子色实时预览圆点与 HEX
        colorTabRow.axis = .horizontal
        colorTabRow.alignment = .center
        colorTabRow.spacing = 6

        for (btn, title, tag) in [(paletteTabButton, "24 色板", 0), (slidersTabButton, "自定义调色", 1)] {
            var cfg = UIButton.Configuration.plain()
            cfg.contentInsets = NSDirectionalEdgeInsets(top: 4, leading: 10, bottom: 4, trailing: 10)
            btn.configuration = cfg
            btn.setTitle(title, for: .normal)
            btn.layer.cornerRadius = 11
            btn.clipsToBounds = true
            btn.tag = tag
            btn.addTarget(self, action: #selector(handleColorPickerTabTap(_:)), for: .touchUpInside)
            colorTabRow.addArrangedSubview(btn)
        }

        let tabSpacer = UIView()
        tabSpacer.setContentHuggingPriority(.defaultLow, for: .horizontal)
        colorTabRow.addArrangedSubview(tabSpacer)

        colorPreviewDot.layer.cornerRadius = 8
        colorPreviewDot.layer.borderWidth = 1
        colorPreviewDot.translatesAutoresizingMaskIntoConstraints = false
        colorPreviewDot.widthAnchor.constraint(equalToConstant: 16).isActive = true
        colorPreviewDot.heightAnchor.constraint(equalToConstant: 16).isActive = true
        colorTabRow.addArrangedSubview(colorPreviewDot)

        colorHexLabel.font = UIFont.monospacedSystemFont(ofSize: 11, weight: .medium)
        colorTabRow.addArrangedSubview(colorHexLabel)

        themeContentStack.addArrangedSubview(colorTabRow)

        // 面板 A：24 色色板网格（4 行 × 6 列）
        themeSwatchesGridStack.axis = .vertical
        themeSwatchesGridStack.alignment = .fill
        themeSwatchesGridStack.spacing = 6
        themeContentStack.addArrangedSubview(themeSwatchesGridStack)

        // 面板 B：HSB 连续调色滑条（色相 / 饱和度 / 明度）
        themeSlidersStack.axis = .vertical
        themeSlidersStack.alignment = .fill
        themeSlidersStack.spacing = 8
        themeSlidersStack.isHidden = true

        hueSlider.onValueChanged = { [weak self] v, ended in
            self?.handleHSBSliderChanged(h: v, s: nil, b: nil, ended: ended)
        }
        satSlider.onValueChanged = { [weak self] v, ended in
            self?.handleHSBSliderChanged(h: nil, s: v, b: nil, ended: ended)
        }
        briSlider.onValueChanged = { [weak self] v, ended in
            self?.handleHSBSliderChanged(h: nil, s: nil, b: v, ended: ended)
        }

        themeSlidersStack.addArrangedSubview(makeSliderRow(label: "色相", slider: hueSlider))
        themeSlidersStack.addArrangedSubview(makeSliderRow(label: "饱和", slider: satSlider))
        themeSlidersStack.addArrangedSubview(makeSliderRow(label: "明度", slider: briSlider))
        themeContentStack.addArrangedSubview(themeSlidersStack)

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

            themeCardView.leadingAnchor.constraint(equalTo: themeDimView.leadingAnchor, constant: 8),
            themeCardView.trailingAnchor.constraint(equalTo: themeDimView.trailingAnchor, constant: -8),
            themeCardView.topAnchor.constraint(equalTo: themeDimView.topAnchor, constant: 4),
            themeCardView.bottomAnchor.constraint(equalTo: themeDimView.bottomAnchor, constant: -4),

            themeScrollView.leadingAnchor.constraint(equalTo: themeCardView.leadingAnchor),
            themeScrollView.trailingAnchor.constraint(equalTo: themeCardView.trailingAnchor),
            themeScrollView.topAnchor.constraint(equalTo: themeCardView.topAnchor),
            themeScrollView.bottomAnchor.constraint(equalTo: themeCardView.bottomAnchor),

            themeContentStack.leadingAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.leadingAnchor, constant: 10),
            themeContentStack.trailingAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.trailingAnchor, constant: -10),
            themeContentStack.topAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.topAnchor, constant: 8),
            themeContentStack.bottomAnchor.constraint(equalTo: themeScrollView.contentLayoutGuide.bottomAnchor, constant: -8),
            themeContentStack.widthAnchor.constraint(equalTo: themeScrollView.frameLayoutGuide.widthAnchor, constant: -20),
        ])
    }

    private func makeSliderRow(label: String, slider: ColorGradientSlider) -> UIView {
        let row = UIStackView()
        row.axis = .horizontal
        row.alignment = .center
        row.spacing = 8

        let lbl = UILabel()
        lbl.text = label
        lbl.font = GboardFont.font(ofSize: 11.5, weight: .medium)
        lbl.tag = 901
        lbl.translatesAutoresizingMaskIntoConstraints = false
        lbl.widthAnchor.constraint(equalToConstant: 28).isActive = true

        slider.translatesAutoresizingMaskIntoConstraints = false
        slider.heightAnchor.constraint(equalToConstant: 26).isActive = true

        row.addArrangedSubview(lbl)
        row.addArrangedSubview(slider)
        return row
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
        dismissPerfLogOverlay()
        dismissFuzzyPinyinOverlay()
        dismissDictSyncOverlay()
    }

    func presentDictSyncOverlay(snapshot: DictSyncStatusSnapshot) {
        dismissSchemaPicker()
        dismissThemePicker()
        dismissPerfLogOverlay()
        dismissFuzzyPinyinOverlay()
        lastDictSyncSnapshot = snapshot
        rebuildDictSyncOverlayContents(snapshot: snapshot)

        dictSyncDimView.isHidden = false
        dictSyncCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.16, delay: 0, options: [.curveEaseOut]) {
            self.dictSyncDimView.alpha = 1
            self.dictSyncCardView.transform = .identity
        }
    }

    func updateDictSyncOverlay(snapshot: DictSyncStatusSnapshot) {
        lastDictSyncSnapshot = snapshot
        guard !dictSyncDimView.isHidden else { return }
        rebuildDictSyncOverlayContents(snapshot: snapshot)
    }

    private func rebuildDictSyncOverlayContents(snapshot: DictSyncStatusSnapshot) {
        let theme = KeyStyle.theme(isDark)
        dictSyncDimView.backgroundColor = theme.scrim
        dictSyncCardView.backgroundColor = theme.popupBackground
        dictSyncCardView.layer.borderWidth = 1
        dictSyncCardView.layer.borderColor = theme.popupGlassStroke.cgColor

        dictSyncStackView.arrangedSubviews.forEach {
            dictSyncStackView.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }

        let headerRow = UIStackView()
        headerRow.axis = .horizontal
        headerRow.alignment = .center
        headerRow.spacing = 6

        let titleLabel = UILabel()
        titleLabel.text = "词库同步状态"
        titleLabel.font = GboardFont.font(ofSize: 13, weight: .semibold)
        titleLabel.textColor = theme.keyText
        headerRow.addArrangedSubview(titleLabel)

        let spacer = UIView()
        spacer.setContentHuggingPriority(.defaultLow, for: .horizontal)
        headerRow.addArrangedSubview(spacer)

        let closeBtn = UIButton(type: .system)
        closeBtn.setImage(MaterialIcons.image(.close, size: 18, color: theme.candidateComment), for: .normal)
        closeBtn.tintColor = theme.candidateComment
        closeBtn.accessibilityLabel = "关闭词库同步状态"
        closeBtn.addTarget(self, action: #selector(dismissDictSyncOverlay), for: .touchUpInside)
        headerRow.addArrangedSubview(closeBtn)
        dictSyncStackView.addArrangedSubview(headerRow)

        func addInfoLine(_ prefix: String, _ value: String, lines: Int = 1) {
            let lbl = UILabel()
            lbl.text = "\(prefix)：\(value)"
            lbl.font = GboardFont.font(ofSize: 11.5)
            lbl.textColor = theme.candidateComment
            lbl.numberOfLines = lines
            lbl.lineBreakMode = .byTruncatingTail
            dictSyncStackView.addArrangedSubview(lbl)
        }

        addInfoLine("模式", snapshot.modeTitle, lines: 2)
        addInfoLine("设备号", snapshot.installationId)
        addInfoLine("WebDAV", snapshot.webDavHint)
        addInfoLine("上次同步", snapshot.lastSuccessTimeText)
        if let attempt = snapshot.lastAttemptTimeText {
            addInfoLine("上次尝试", attempt)
        }
        if snapshot.nextAutoSyncRemainingSec > 0 {
            let mins = max(1, (snapshot.nextAutoSyncRemainingSec + 59) / 60)
            addInfoLine("自动同步冷却", "约 \(mins) 分钟后允许下次空闲同步")
        }
        addInfoLine("同步结果", snapshot.lastSummary, lines: 3)

        let syncBtn = UIButton(type: .system)
        let canSync = !snapshot.isSyncing && snapshot.hasFullAccess && snapshot.webDavConfigured
        let btnTitle: String
        if snapshot.isSyncing {
            btnTitle = "正在同步词库…"
        } else if !snapshot.hasFullAccess {
            btnTitle = "需开启「允许完全访问」"
        } else if !snapshot.webDavConfigured {
            btnTitle = "未配置 WebDAV"
        } else {
            btnTitle = "立即同步词库"
        }
        syncBtn.setTitle(btnTitle, for: .normal)
        syncBtn.titleLabel?.font = GboardFont.font(ofSize: 13.5, weight: .semibold)
        syncBtn.setTitleColor(canSync ? theme.genericActiveForeground : theme.candidateComment, for: .normal)
        syncBtn.backgroundColor = canSync ? theme.genericActiveBackground : theme.surfaceContainerHigh
        syncBtn.layer.cornerRadius = 11
        syncBtn.isEnabled = canSync
        syncBtn.heightAnchor.constraint(equalToConstant: 36).isActive = true
        syncBtn.addTarget(self, action: #selector(handleDictSyncNowTap), for: .touchUpInside)
        dictSyncStackView.addArrangedSubview(syncBtn)
    }

    @objc private func dismissDictSyncOverlay() {
        guard !dictSyncDimView.isHidden else { return }
        UIView.animate(withDuration: 0.12, animations: {
            self.dictSyncDimView.alpha = 0
        }) { _ in
            self.dictSyncDimView.isHidden = true
        }
    }

    @objc private func handleDictSyncNowTap() {
        delegate?.statusPanelDidRequestDictSyncNow(self)
    }

    func presentFuzzyPinyinOverlay() {
        dismissSchemaPicker()
        dismissThemePicker()
        dismissPerfLogOverlay()
        dismissDictSyncOverlay()
        rebuildFuzzyPinyinOverlayContents()

        fuzzyDimView.isHidden = false
        fuzzyCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.16, delay: 0, options: [.curveEaseOut]) {
            self.fuzzyDimView.alpha = 1
            self.fuzzyCardView.transform = .identity
        }
    }

    private func rebuildFuzzyPinyinOverlayContents() {
        let theme = KeyStyle.theme(isDark)
        let s = SharedSettings.shared
        fuzzyDimView.backgroundColor = theme.scrim
        fuzzyCardView.backgroundColor = theme.popupBackground
        fuzzyCardView.layer.borderWidth = 1
        fuzzyCardView.layer.borderColor = theme.popupGlassStroke.cgColor

        fuzzyStackView.arrangedSubviews.forEach {
            fuzzyStackView.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }

        let headerRow = UIStackView()
        headerRow.axis = .horizontal
        headerRow.alignment = .center
        headerRow.spacing = 6

        let titleLabel = UILabel()
        titleLabel.text = "模糊音与双拼显示"
        titleLabel.font = GboardFont.font(ofSize: 13, weight: .semibold)
        titleLabel.textColor = theme.keyText
        headerRow.addArrangedSubview(titleLabel)

        let spacer = UIView()
        spacer.setContentHuggingPriority(.defaultLow, for: .horizontal)
        headerRow.addArrangedSubview(spacer)

        let closeBtn = UIButton(type: .system)
        closeBtn.setImage(MaterialIcons.image(.close, size: 18, color: theme.candidateComment), for: .normal)
        closeBtn.tintColor = theme.candidateComment
        closeBtn.accessibilityLabel = "关闭模糊音设置"
        closeBtn.addTarget(self, action: #selector(dismissFuzzyPinyinOverlay), for: .touchUpInside)
        headerRow.addArrangedSubview(closeBtn)
        fuzzyStackView.addArrangedSubview(headerRow)

        let rows: [(String, Bool, Int)] = [
            ("z = zh · c = ch · s = sh", s.fuzzyZhChSh, 0),
            ("en = eng", s.fuzzyEnEng, 1),
            ("in = ing", s.fuzzyInIng, 2),
            ("双拼显示原始字母", s.flypyShowRawCode, 3),
        ]
        for (title, active, tag) in rows {
            let btn = UIButton(type: .system)
            let stateText = active ? "开" : "关"
            btn.setTitle("\(title)  [\(stateText)]", for: .normal)
            btn.titleLabel?.font = GboardFont.font(ofSize: 13.5, weight: active ? .semibold : .regular)
            btn.setTitleColor(active ? theme.genericActiveForeground : theme.keyText, for: .normal)
            btn.backgroundColor = active ? theme.genericActiveBackground : theme.surfaceContainerHigh
            btn.layer.cornerRadius = 11
            btn.contentHorizontalAlignment = .center
            btn.heightAnchor.constraint(equalToConstant: 34).isActive = true
            btn.tag = tag
            btn.addTarget(self, action: #selector(handleFuzzyToggleTap(_:)), for: .touchUpInside)
            fuzzyStackView.addArrangedSubview(btn)
        }
    }

    @objc private func dismissFuzzyPinyinOverlay() {
        guard !fuzzyDimView.isHidden else { return }
        UIView.animate(withDuration: 0.12, animations: {
            self.fuzzyDimView.alpha = 0
        }) { _ in
            self.fuzzyDimView.isHidden = true
        }
    }

    @objc private func handleFuzzyToggleTap(_ sender: UIButton) {
        let s = SharedSettings.shared
        switch sender.tag {
        case 0:
            delegate?.statusPanel(self, didToggleFuzzyZhChSh: !s.fuzzyZhChSh)
        case 1:
            delegate?.statusPanel(self, didToggleFuzzyEnEng: !s.fuzzyEnEng)
        case 2:
            delegate?.statusPanel(self, didToggleFuzzyInIng: !s.fuzzyInIng)
        case 3:
            delegate?.statusPanel(self, didToggleFlypyShowRawCode: !s.flypyShowRawCode)
        default:
            break
        }
        rebuildFuzzyPinyinOverlayContents()
    }

    func presentPerfLogOverlay() {
        dismissSchemaPicker()
        dismissThemePicker()
        dismissFuzzyPinyinOverlay()
        dismissDictSyncOverlay()

        let theme = KeyStyle.theme(isDark)
        let enabled = SharedSettings.shared.perfLoggingEnabled
        perfDimView.backgroundColor = theme.scrim
        perfCardView.backgroundColor = theme.popupBackground

        perfStackView.arrangedSubviews.forEach {
            perfStackView.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }

        let titleLabel = UILabel()
        titleLabel.text = enabled ? "性能日志（记录中）" : "性能日志（已关闭）"
        titleLabel.font = GboardFont.font(ofSize: 12.5, weight: .semibold)
        titleLabel.textColor = theme.keyText
        titleLabel.textAlignment = .center
        perfStackView.addArrangedSubview(titleLabel)

        let entries: [(String, Selector, Bool)] = [
            (enabled ? "关闭性能日志" : "开启性能日志", #selector(handlePerfToggleTap), enabled),
            ("复制性能日志到剪贴板", #selector(handlePerfCopyTap), false),
            ("清空性能日志", #selector(handlePerfClearTap), false),
        ]
        for (title, sel, accent) in entries {
            let btn = UIButton(type: .system)
            btn.setTitle(title, for: .normal)
            btn.titleLabel?.font = GboardFont.font(ofSize: 14, weight: accent ? .semibold : .regular)
            btn.setTitleColor(accent ? theme.genericActiveForeground : theme.keyText, for: .normal)
            btn.backgroundColor = accent ? theme.genericActiveBackground : theme.surfaceContainerHigh
            btn.layer.cornerRadius = 12
            btn.heightAnchor.constraint(equalToConstant: 36).isActive = true
            btn.addTarget(self, action: sel, for: .touchUpInside)
            perfStackView.addArrangedSubview(btn)
        }

        perfDimView.isHidden = false
        perfCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.16, delay: 0, options: [.curveEaseOut]) {
            self.perfDimView.alpha = 1
            self.perfCardView.transform = .identity
        }
    }

    @objc private func dismissPerfLogOverlay() {
        guard !perfDimView.isHidden else { return }
        UIView.animate(withDuration: 0.12, animations: {
            self.perfDimView.alpha = 0
        }) { _ in
            self.perfDimView.isHidden = true
        }
    }

    @objc private func handlePerfToggleTap() {
        dismissPerfLogOverlay()
        delegate?.statusPanelDidTogglePerfLogging(self)
    }

    @objc private func handlePerfCopyTap() {
        dismissPerfLogOverlay()
        delegate?.statusPanelDidCopyPerfLog(self)
    }

    @objc private func handlePerfClearTap() {
        dismissPerfLogOverlay()
        delegate?.statusPanelDidClearPerfLog(self)
    }

    func presentSchemaPicker() {
        dismissThemePicker()
        dismissPerfLogOverlay()
        dismissFuzzyPinyinOverlay()
        dismissDictSyncOverlay()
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
        if !hasSetupThemePicker {
            hasSetupThemePicker = true
            setupThemePickerOverlay()
        }
        dismissSchemaPicker()
        dismissPerfLogOverlay()
        dismissFuzzyPinyinOverlay()
        dismissDictSyncOverlay()
        let hsb = SharedSettings.hsbFromARGB(SharedSettings.shared.themeCustomSeedARGB)
        currentH = hsb.h
        currentS = max(0.05, hsb.s)
        currentB = max(0.15, hsb.b)
        rebuildThemePickerContents()

        themeDimView.isHidden = false
        themeCardView.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
        UIView.animate(withDuration: 0.16, delay: 0, options: [.curveEaseOut]) {
            self.themeDimView.alpha = 1
            self.themeCardView.transform = .identity
        }
    }

    @objc private func dismissThemePicker() {
        guard hasSetupThemePicker, !themeDimView.isHidden else { return }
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

        // 更新取色方式切换栏与实时色点/HEX
        for (btn, tab) in [(paletteTabButton, ColorPickerTab.palette), (slidersTabButton, ColorPickerTab.sliders)] {
            let active = (colorPickerTab == tab)
            var cfg = btn.configuration ?? UIButton.Configuration.plain()
            var attrs = AttributeContainer()
            attrs.uiKit.font = GboardFont.font(ofSize: 11.5, weight: active ? .semibold : .regular)
            attrs.uiKit.foregroundColor = active ? theme.genericActiveForeground : theme.keyText
            cfg.attributedTitle = AttributedString(tab == .palette ? "24 色板" : "自定义调色", attributes: attrs)
            btn.configuration = cfg
            btn.backgroundColor = active ? theme.genericActiveBackground : theme.surfaceContainerHigh
        }
        colorPreviewDot.backgroundColor = IfboardTheme.color(currentSeed)
        colorPreviewDot.layer.borderColor = theme.keyText.withAlphaComponent(0.28).cgColor
        colorHexLabel.text = SharedSettings.formatHexRGB(currentSeed)
        colorHexLabel.textColor = theme.candidateComment

        themeSwatchesGridStack.isHidden = (colorPickerTab != .palette)
        themeSlidersStack.isHidden = (colorPickerTab != .sliders)

        // 重建 24 色色板网格（每行 6 色，共 4 行）
        themeSwatchesGridStack.arrangedSubviews.forEach {
            themeSwatchesGridStack.removeArrangedSubview($0)
            $0.removeFromSuperview()
        }
        let presets = ThemeColorPreset.presets
        let cols = 6
        var rowIdx = 0
        while rowIdx * cols < presets.count {
            let rowStack = UIStackView()
            rowStack.axis = .horizontal
            rowStack.alignment = .top
            rowStack.distribution = .fillEqually
            rowStack.spacing = 2
            let end = min(presets.count, (rowIdx + 1) * cols)
            for idx in (rowIdx * cols)..<end {
                let preset = presets[idx]
                let selected = (currentStyle == .custom) && ((currentSeed & 0x00FFFFFF) == (preset.argb & 0x00FFFFFF))
                let swatch = ThemeSwatchButton(preset: preset, selected: selected, theme: theme)
                swatch.tag = idx
                swatch.addTarget(self, action: #selector(handleThemeSwatchTap(_:)), for: .touchUpInside)
                rowStack.addArrangedSubview(swatch)
            }
            themeSwatchesGridStack.addArrangedSubview(rowStack)
            rowIdx += 1
        }

        // 更新 HSB 滑条视觉状态与标签颜色
        for row in themeSlidersStack.arrangedSubviews {
            if let lbl = row.viewWithTag(901) as? UILabel {
                lbl.textColor = theme.keyText
            }
        }
        syncSlidersUI()

        // 底部说明文字
        switch currentStyle {
        case .nativeNeutral:
            themeFooterLabel.text = "当前：Apple 原生中性无色 · 点击色板或调色滑条立即切换"
        case .androidMonet:
            themeFooterLabel.text = "当前：安卓同款 Monet #769CDF"
        case .custom:
            let hex = SharedSettings.formatHexRGB(currentSeed)
            themeFooterLabel.text = "当前：自定义 \(hex)（已保存至键盘本地，立即生效）"
        }
        themeFooterLabel.textColor = theme.candidateComment
    }

    private func syncSlidersUI() {
        hueSlider.setValue(currentH, hue: currentH, saturation: currentS, brightness: currentB)
        satSlider.setValue(currentS, hue: currentH, saturation: currentS, brightness: currentB)
        briSlider.setValue(currentB, hue: currentH, saturation: currentS, brightness: currentB)
    }

    @objc private func handleColorPickerTabTap(_ sender: UIButton) {
        guard let next = ColorPickerTab(rawValue: sender.tag), next != colorPickerTab else { return }
        colorPickerTab = next
        if next == .sliders {
            let hsb = SharedSettings.hsbFromARGB(SharedSettings.shared.themeCustomSeedARGB)
            currentH = hsb.h
            currentS = max(0.05, hsb.s)
            currentB = max(0.15, hsb.b)
        }
        rebuildThemePickerContents()
    }

    private func handleHSBSliderChanged(h: Double?, s: Double?, b: Double?, ended: Bool) {
        if let h { currentH = h }
        if let s { currentS = s }
        if let b { currentB = b }
        let argb = SharedSettings.argbFromHSB(h: currentH, s: currentS, b: currentB)
        colorPreviewDot.backgroundColor = IfboardTheme.color(argb)
        colorHexLabel.text = SharedSettings.formatHexRGB(argb)
        syncSlidersUI()

        let now = CACurrentMediaTime()
        if ended || (now - lastLiveColorDispatch) >= 0.045 {
            lastLiveColorDispatch = now
            delegate?.statusPanel(self, didSelectCustomSeedARGB: argb, silent: !ended)
        }
    }

    @objc private func handleThemeStyleTap(_ sender: UIControl) {
        let all = KeyboardThemeStyle.allCases
        guard sender.tag >= 0 && sender.tag < all.count else { return }
        delegate?.statusPanel(self, didSelectThemeStyle: all[sender.tag])
    }

    @objc private func handleThemeSwatchTap(_ sender: UIControl) {
        let presets = ThemeColorPreset.presets
        guard sender.tag >= 0 && sender.tag < presets.count else { return }
        let argb = presets[sender.tag].argb
        let hsb = SharedSettings.hsbFromARGB(argb)
        currentH = hsb.h
        currentS = hsb.s
        currentB = hsb.b
        delegate?.statusPanel(self, didSelectCustomSeedARGB: argb, silent: false)
    }

    @objc private func handleThemeAppearanceTap() {
        delegate?.statusPanelDidCycleThemeAppearance(self)
    }

    private func applyTheme() {
        collectionView.reloadData()
        if hasSetupThemePicker && !themeDimView.isHidden {
            rebuildThemePickerContents()
        }
        if !fuzzyDimView.isHidden {
            rebuildFuzzyPinyinOverlayContents()
        }
        if !dictSyncDimView.isHidden, let snap = lastDictSyncSnapshot {
            rebuildDictSyncOverlayContents(snapshot: snap)
        }
    }

    // MARK: 长按拖拽排序（对齐安卓 ItemTouchHelper）

    @objc private func handleLongPressDrag(_ gesture: UILongPressGestureRecognizer) {
        let point = gesture.location(in: collectionView)
        switch gesture.state {
        case .began:
            dismissSchemaPicker()
            dismissThemePicker()
            dismissPerfLogOverlay()
            dismissFuzzyPinyinOverlay()
            dismissDictSyncOverlay()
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
        } else if item.kind == .fuzzyPinyin {
            presentFuzzyPinyinOverlay()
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
        let cols = CGFloat(KeyboardLayoutMetrics.statusPanelColumns(forWidth: collectionView.bounds.width))
        let width = floor(available / cols)
        return CGSize(width: width, height: 62)
    }

    // MARK: 默认磁贴构建与排序恢复

    static func buildOrderedItems(
        autoSpace: Bool,
        oneHandedMode: OneHandedMode,
        clipSyncEnabled: Bool,
        clipSyncShortState: String,
        traditionalization: Bool,
        fullShape: Bool,
        emoji: Bool,
        asciiPunct: Bool,
        searchSingleChar: Bool,
        fuzzyOptions: FuzzyPinyinOptions,
        perfLoggingEnabled: Bool,
        schema: RimeSchema,
        savedOrder: [String]
    ) -> [StatusTileItem] {
        // 默认顺序按参考截图排列：「单手模式」占原「悬浮键盘」磁贴位（a:FloatingKeyboard）
        let oneHandedLabel: String
        switch oneHandedMode {
        case .off: oneHandedLabel = "单手模式"
        case .left: oneHandedLabel = "单手·靠左"
        case .right: oneHandedLabel = "单手·靠右"
        }
        let defaults: [StatusTileItem] = [
            StatusTileItem(
                kind: .autoSpace,
                label: "「. ,」后加空格",
                icon: .material(.spaceBar),
                active: autoSpace,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .oneHanded,
                label: oneHandedLabel,
                icon: .material(.oneHanded),
                active: oneHandedMode.isEnabled,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .textEditing,
                label: "文本编辑",
                icon: .material(.cursorMove),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .transfer,
                label: "传输文件",
                icon: .material(.send),
                active: false,
                isPlaceholder: false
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
            StatusTileItem(
                kind: .fuzzyPinyin,
                label: fuzzyOptions.isAnyEnabled ? "模糊音·\(fuzzyOptions.shortSummary)" : "模糊音·关",
                icon: .text("模"),
                active: fuzzyOptions.isAnyEnabled,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .dictSync,
                label: "词库同步",
                icon: .material(.sync),
                active: false,
                isPlaceholder: false
            ),
            StatusTileItem(
                kind: .perfLog,
                label: perfLoggingEnabled ? "性能日志·开" : "性能日志",
                icon: .material(.tune),
                active: perfLoggingEnabled,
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
        titleLabel.adjustsFontSizeToFitWidth = true
        titleLabel.minimumScaleFactor = 0.80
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

            iconBox.leadingAnchor.constraint(equalTo: pillView.leadingAnchor, constant: 14),
            iconBox.centerYAnchor.constraint(equalTo: pillView.centerYAnchor),
            iconBox.widthAnchor.constraint(equalToConstant: 26),
            iconBox.heightAnchor.constraint(equalToConstant: 26),

            iconImageView.centerXAnchor.constraint(equalTo: iconBox.centerXAnchor),
            iconImageView.centerYAnchor.constraint(equalTo: iconBox.centerYAnchor),
            iconImageView.widthAnchor.constraint(equalToConstant: 21),
            iconImageView.heightAnchor.constraint(equalToConstant: 21),

            textIconLabel.leadingAnchor.constraint(equalTo: iconBox.leadingAnchor),
            textIconLabel.trailingAnchor.constraint(equalTo: iconBox.trailingAnchor),
            textIconLabel.topAnchor.constraint(equalTo: iconBox.topAnchor),
            textIconLabel.bottomAnchor.constraint(equalTo: iconBox.bottomAnchor),

            titleLabel.leadingAnchor.constraint(equalTo: iconBox.trailingAnchor, constant: 10),
            titleLabel.trailingAnchor.constraint(equalTo: pillView.trailingAnchor, constant: -10),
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
        ring.layer.cornerRadius = 14
        ring.layer.borderWidth = selected ? 2.0 : 0
        ring.layer.borderColor = theme.genericActiveBackground.cgColor
        ring.translatesAutoresizingMaskIntoConstraints = false
        stack.addArrangedSubview(ring)

        let circle = UIView()
        circle.backgroundColor = IfboardTheme.color(preset.argb)
        circle.layer.cornerRadius = 11
        circle.translatesAutoresizingMaskIntoConstraints = false
        ring.addSubview(circle)

        if selected {
            let check = UIImageView(image: MaterialIcons.image(.done, size: 14, color: .white))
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
        nameLabel.font = GboardFont.font(ofSize: 9.5, weight: selected ? .semibold : .regular)
        nameLabel.textColor = selected ? theme.keyText : theme.candidateComment
        nameLabel.textAlignment = .center
        stack.addArrangedSubview(nameLabel)

        NSLayoutConstraint.activate([
            ring.widthAnchor.constraint(equalToConstant: 28),
            ring.heightAnchor.constraint(equalToConstant: 28),
            circle.widthAnchor.constraint(equalToConstant: 22),
            circle.heightAnchor.constraint(equalToConstant: 22),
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

/// 带预计算 `shadowPath` 的圆角浮层卡片，避免 CoreAnimation 离屏阴影计算
final class ShadowCardView: UIView {
    private let cardCornerRadius: CGFloat

    init(cornerRadius: CGFloat) {
        self.cardCornerRadius = cornerRadius
        super.init(frame: .zero)
        layer.cornerRadius = cornerRadius
        layer.masksToBounds = false
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.24
        layer.shadowRadius = 10
        layer.shadowOffset = CGSize(width: 0, height: 4)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        layer.shadowPath = UIBezierPath(roundedRect: bounds, cornerRadius: cardCornerRadius).cgPath
    }
}

/// 键盘内 HSB 渐变取色滑条（色相 / 饱和度 / 明度），支持点击与连续拖动
private final class ColorGradientSlider: UIControl {
    enum Kind {
        case hue
        case saturation
        case brightness
    }

    private let kind: Kind
    private let gradientLayer = CAGradientLayer()
    private let thumbView = UIView()
    private var value: Double = 0.5

    var onValueChanged: ((Double, Bool) -> Void)?

    init(kind: Kind) {
        self.kind = kind
        super.init(frame: .zero)
        backgroundColor = .clear

        gradientLayer.startPoint = CGPoint(x: 0, y: 0.5)
        gradientLayer.endPoint = CGPoint(x: 1, y: 0.5)
        gradientLayer.cornerRadius = 7
        gradientLayer.masksToBounds = true
        layer.addSublayer(gradientLayer)

        thumbView.isUserInteractionEnabled = false
        thumbView.layer.cornerRadius = 10
        thumbView.layer.borderWidth = 2.5
        thumbView.layer.borderColor = UIColor.white.cgColor
        thumbView.layer.shadowColor = UIColor.black.cgColor
        thumbView.layer.shadowOpacity = 0.30
        thumbView.layer.shadowRadius = 2
        thumbView.layer.shadowOffset = CGSize(width: 0, height: 1)
        addSubview(thumbView)
    }

    required init?(coder: NSCoder) { fatalError() }

    func setValue(_ v: Double, hue: Double, saturation: Double, brightness: Double) {
        value = min(1.0, max(0.0, v))
        switch kind {
        case .hue:
            gradientLayer.colors = [
                UIColor(hue: 0.0, saturation: 0.9, brightness: 0.92, alpha: 1).cgColor,
                UIColor(hue: 1.0 / 6.0, saturation: 0.9, brightness: 0.92, alpha: 1).cgColor,
                UIColor(hue: 2.0 / 6.0, saturation: 0.9, brightness: 0.92, alpha: 1).cgColor,
                UIColor(hue: 3.0 / 6.0, saturation: 0.9, brightness: 0.92, alpha: 1).cgColor,
                UIColor(hue: 4.0 / 6.0, saturation: 0.9, brightness: 0.92, alpha: 1).cgColor,
                UIColor(hue: 5.0 / 6.0, saturation: 0.9, brightness: 0.92, alpha: 1).cgColor,
                UIColor(hue: 1.0, saturation: 0.9, brightness: 0.92, alpha: 1).cgColor,
            ]
        case .saturation:
            gradientLayer.colors = [
                UIColor(hue: hue, saturation: 0.0, brightness: brightness, alpha: 1).cgColor,
                UIColor(hue: hue, saturation: 1.0, brightness: brightness, alpha: 1).cgColor,
            ]
        case .brightness:
            gradientLayer.colors = [
                UIColor(hue: hue, saturation: saturation, brightness: 0.12, alpha: 1).cgColor,
                UIColor(hue: hue, saturation: saturation, brightness: 1.0, alpha: 1).cgColor,
            ]
        }
        thumbView.backgroundColor = UIColor(hue: hue, saturation: saturation, brightness: brightness, alpha: 1)
        positionThumb()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let trackH: CGFloat = 14
        let trackRect = CGRect(x: 10, y: (bounds.height - trackH) / 2, width: max(1, bounds.width - 20), height: trackH)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        gradientLayer.frame = trackRect
        CATransaction.commit()
        positionThumb()
    }

    private func positionThumb() {
        let trackW = max(1, bounds.width - 20)
        let cx = 10 + CGFloat(value) * trackW
        thumbView.bounds = CGRect(x: 0, y: 0, width: 20, height: 20)
        thumbView.center = CGPoint(x: cx, y: bounds.midY)
        thumbView.layer.shadowPath = UIBezierPath(ovalIn: thumbView.bounds).cgPath
    }

    override func beginTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
        updateFromTouch(touch, ended: false)
        return true
    }

    override func continueTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
        updateFromTouch(touch, ended: false)
        return true
    }

    override func endTracking(_ touch: UITouch?, with event: UIEvent?) {
        if let touch {
            updateFromTouch(touch, ended: true)
        } else {
            onValueChanged?(value, true)
        }
    }

    private func updateFromTouch(_ touch: UITouch, ended: Bool) {
        let p = touch.location(in: self)
        let trackW = max(1, bounds.width - 20)
        let norm = Double(min(1, max(0, (p.x - 10) / trackW)))
        value = norm
        positionThumb()
        onValueChanged?(norm, ended)
    }
}
