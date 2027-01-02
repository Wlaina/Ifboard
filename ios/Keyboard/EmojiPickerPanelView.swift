import UIKit

/// 顶部栏表情分类标签描述（供 CandidateBarView 渲染 PickerTabsUi）
struct PickerTabDescriptor: Equatable {
    let label: String
    let icon: MaterialIcon?
}

protocol EmojiPickerPanelViewDelegate: AnyObject {
    func emojiPicker(_ panel: EmojiPickerPanelView, didCommit text: String)
    func emojiPickerDidTapBack(_ panel: EmojiPickerPanelView)
    func emojiPickerDidTapNumbers(_ panel: EmojiPickerPanelView)
    func emojiPickerDidTapSpace(_ panel: EmojiPickerPanelView)
    func emojiPickerDidTapBackspace(_ panel: EmojiPickerPanelView, isRepeat: Bool)
    func emojiPicker(_ panel: EmojiPickerPanelView, didUpdateTabs tabs: [PickerTabDescriptor], activeIndex: Int)
    func emojiPicker(_ panel: EmojiPickerPanelView, didChangeActiveTab index: Int)
    func emojiPickerDidTriggerHaptic(_ panel: EmojiPickerPanelView)
    func emojiPickerDidTriggerSelectionHaptic(_ panel: EmojiPickerPanelView)
}

/// 照安卓 `input/picker/` 实现的表情 / 颜文字 / 扩展符号面板：
/// - 竖向滚动分类网格：Emoji 8 列（大号表情）、颜文字 4 列（自适应字号）、符号 8 列；
/// - 首位分区为「最近使用」（上限 32 项，持久化至 SharedSettings）；
/// - Emoji 遵循 `defaultEmojiSkinTone`，长按任意支持肤色修饰的 Emoji 弹出 6 种肤色变体气泡，滑动松手即上屏；
/// - 底部内嵌操作栏对齐安卓 `PickerLayout.Keyboard`：返回 / Emoji / `:-)` / 符号 / 空格 / 退格（支持长按连删）；
/// - 滚动时实时同步顶栏分类标签高亮，点击顶栏标签平滑跳至对应分类。
final class EmojiPickerPanelView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    weak var delegate: EmojiPickerPanelViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    private(set) var mode: EmojiPickerMode = .emoji

    private struct SectionModel {
        let title: String
        let tab: PickerTabDescriptor
        let items: [String]
        let isRecent: Bool
    }

    private var sections: [SectionModel] = []
    /// 表情支持探测是否已做完（本进程内）：没做完时第一次打开表情面板放到后台做，不卡住键盘
    private static var supportWarm = false
    private static var supportWarming = false
    private var activeTabIndex: Int = 0
    private var isProgrammaticScroll: Bool = false

    private let collectionView: UICollectionView
    private var lastLayoutWidth: CGFloat = 0
    private let bottomBar = UIView()
    private let backButton = PickerBottomKeyButton()
    private let emojiTabButton = PickerBottomKeyButton()
    private let emoticonTabButton = PickerBottomKeyButton()
    private let symbolTabButton = PickerBottomKeyButton()
    private let numbersButton = PickerBottomKeyButton()
    private let spaceButton = PickerBottomKeyButton()
    private let backspaceButton = PickerBottomKeyButton()
    private var spaceLeadingToSymbolConstraint: NSLayoutConstraint?
    private var spaceLeadingToNumbersConstraint: NSLayoutConstraint?

    private var backspaceRepeatTimer: Timer?
    private var backspaceLongPressTimer: Timer?

    // 肤色长按弹层（复用 PopupCandidatesView 的玻璃胶囊与滑动选焦手感）
    private let skinTonePopup = PopupCandidatesView()
    private var activeSkinToneItems: [String] = []

    override init(frame: CGRect) {
        let layout = UICollectionViewFlowLayout()
        layout.scrollDirection = .vertical
        layout.minimumInteritemSpacing = 0
        layout.minimumLineSpacing = 2
        layout.sectionInset = UIEdgeInsets(top: 2, left: 6, bottom: 8, right: 6)
        layout.headerReferenceSize = CGSize(width: 200, height: 22)
        collectionView = UICollectionView(frame: .zero, collectionViewLayout: layout)

        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false

        setupCollectionView()
        setupBottomBar()
        setupSkinTonePopup()
        // 首次冷启动跳过全量 Emoji/符号表构建，推迟至首次打开表情面板（prepareForDisplay）时按需初始化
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
        collectionView.register(PickerItemCell.self, forCellWithReuseIdentifier: PickerItemCell.reuseID)
        collectionView.register(
            PickerSectionHeaderView.self,
            forSupplementaryViewOfKind: UICollectionView.elementKindSectionHeader,
            withReuseIdentifier: PickerSectionHeaderView.reuseID
        )
        collectionView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(collectionView)

        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
        longPress.minimumPressDuration = 0.28
        longPress.cancelsTouchesInView = true
        collectionView.addGestureRecognizer(longPress)
    }

    private func setupBottomBar() {
        bottomBar.backgroundColor = .clear
        bottomBar.translatesAutoresizingMaskIntoConstraints = false
        addSubview(bottomBar)

        backButton.addTarget(self, action: #selector(handleBackTap), for: .touchUpInside)
        emojiTabButton.addTarget(self, action: #selector(handleEmojiModeTap), for: .touchUpInside)
        emoticonTabButton.addTarget(self, action: #selector(handleEmoticonModeTap), for: .touchUpInside)
        symbolTabButton.addTarget(self, action: #selector(handleSymbolModeTap), for: .touchUpInside)
        numbersButton.addTarget(self, action: #selector(handleNumbersTap), for: .touchUpInside)
        spaceButton.addTarget(self, action: #selector(handleSpaceTap), for: .touchUpInside)

        // 退格键支持按下即删 + 300ms 后 55ms 连删
        backspaceButton.addTarget(self, action: #selector(handleBackspaceDown), for: .touchDown)
        backspaceButton.addTarget(self, action: #selector(handleBackspaceUp), for: [.touchUpInside, .touchUpOutside, .touchCancel])

        let buttons = [backButton, emojiTabButton, emoticonTabButton, symbolTabButton, numbersButton, spaceButton, backspaceButton]
        for b in buttons {
            b.translatesAutoresizingMaskIntoConstraints = false
            bottomBar.addSubview(b)
        }
        numbersButton.isHidden = true
        let spaceToSymbol = spaceButton.leadingAnchor.constraint(equalTo: symbolTabButton.trailingAnchor, constant: 5)
        let spaceToNumbers = spaceButton.leadingAnchor.constraint(equalTo: numbersButton.trailingAnchor, constant: 5)
        spaceLeadingToSymbolConstraint = spaceToSymbol
        spaceLeadingToNumbersConstraint = spaceToNumbers

        NSLayoutConstraint.activate([
            bottomBar.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 6),
            bottomBar.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -6),
            bottomBar.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4),
            bottomBar.heightAnchor.constraint(equalToConstant: 42),

            collectionView.leadingAnchor.constraint(equalTo: leadingAnchor),
            collectionView.trailingAnchor.constraint(equalTo: trailingAnchor),
            collectionView.topAnchor.constraint(equalTo: topAnchor),
            collectionView.bottomAnchor.constraint(equalTo: bottomBar.topAnchor, constant: -2),

            backButton.leadingAnchor.constraint(equalTo: bottomBar.leadingAnchor),
            backButton.topAnchor.constraint(equalTo: bottomBar.topAnchor),
            backButton.bottomAnchor.constraint(equalTo: bottomBar.bottomAnchor),
            backButton.widthAnchor.constraint(equalTo: bottomBar.widthAnchor, multiplier: 0.15, constant: -4),

            emojiTabButton.leadingAnchor.constraint(equalTo: backButton.trailingAnchor, constant: 5),
            emojiTabButton.topAnchor.constraint(equalTo: bottomBar.topAnchor),
            emojiTabButton.bottomAnchor.constraint(equalTo: bottomBar.bottomAnchor),
            emojiTabButton.widthAnchor.constraint(equalTo: bottomBar.widthAnchor, multiplier: 0.12, constant: -4),

            emoticonTabButton.leadingAnchor.constraint(equalTo: emojiTabButton.trailingAnchor, constant: 5),
            emoticonTabButton.topAnchor.constraint(equalTo: bottomBar.topAnchor),
            emoticonTabButton.bottomAnchor.constraint(equalTo: bottomBar.bottomAnchor),
            emoticonTabButton.widthAnchor.constraint(equalTo: bottomBar.widthAnchor, multiplier: 0.13, constant: -4),

            symbolTabButton.leadingAnchor.constraint(equalTo: emoticonTabButton.trailingAnchor, constant: 5),
            symbolTabButton.topAnchor.constraint(equalTo: bottomBar.topAnchor),
            symbolTabButton.bottomAnchor.constraint(equalTo: bottomBar.bottomAnchor),
            symbolTabButton.widthAnchor.constraint(equalTo: bottomBar.widthAnchor, multiplier: 0.12, constant: -4),

            numbersButton.leadingAnchor.constraint(equalTo: symbolTabButton.trailingAnchor, constant: 5),
            numbersButton.topAnchor.constraint(equalTo: bottomBar.topAnchor),
            numbersButton.bottomAnchor.constraint(equalTo: bottomBar.bottomAnchor),
            numbersButton.widthAnchor.constraint(equalTo: bottomBar.widthAnchor, multiplier: 0.12, constant: -4),

            backspaceButton.trailingAnchor.constraint(equalTo: bottomBar.trailingAnchor),
            backspaceButton.topAnchor.constraint(equalTo: bottomBar.topAnchor),
            backspaceButton.bottomAnchor.constraint(equalTo: bottomBar.bottomAnchor),
            backspaceButton.widthAnchor.constraint(equalTo: bottomBar.widthAnchor, multiplier: 0.15, constant: -4),

            spaceToSymbol,
            spaceButton.trailingAnchor.constraint(equalTo: backspaceButton.leadingAnchor, constant: -5),
            spaceButton.topAnchor.constraint(equalTo: bottomBar.topAnchor),
            spaceButton.bottomAnchor.constraint(equalTo: bottomBar.bottomAnchor),
        ])
    }

    private func setupSkinTonePopup() {
        addSubview(skinTonePopup)
    }

    // MARK: 公开接口

    func prepareForDisplay(mode: EmojiPickerMode? = nil) {
        if let mode {
            self.mode = mode
        }
        dismissSkinTonePopup(animated: false)
        stopBackspaceRepeat()
        rebuildData(resetScroll: true)
        applyBottomBarTheme()
    }

    func switchMode(_ newMode: EmojiPickerMode) {
        guard mode != newMode else { return }
        mode = newMode
        SharedSettings.shared.lastPickerModeRaw = newMode.rawValue
        dismissSkinTonePopup(animated: false)
        rebuildData(resetScroll: true)
        applyBottomBarTheme()
    }

    func scrollToTab(_ index: Int) {
        guard index >= 0, index < sections.count else { return }
        dismissSkinTonePopup(animated: false)
        activeTabIndex = index
        delegate?.emojiPicker(self, didChangeActiveTab: index)

        if sections[index].items.isEmpty { return }
        isProgrammaticScroll = true
        let ip = IndexPath(item: 0, section: index)
        if let headerAttr = collectionView.layoutAttributesForSupplementaryElement(
            ofKind: UICollectionView.elementKindSectionHeader,
            at: IndexPath(item: 0, section: index)
        ) {
            let maxOffsetY = max(0, collectionView.contentSize.height - collectionView.bounds.height)
            let targetY = min(maxOffsetY, max(0, headerAttr.frame.origin.y))
            collectionView.setContentOffset(CGPoint(x: 0, y: targetY), animated: !SharedSettings.shared.disableAnimation)
        } else {
            collectionView.scrollToItem(at: ip, at: .top, animated: !SharedSettings.shared.disableAnimation)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.28) { [weak self] in
            self?.isProgrammaticScroll = false
        }
    }

    func refreshTheme() {
        applyTheme()
    }

    func cancelInteractions() {
        stopBackspaceRepeat()
        dismissSkinTonePopup(animated: false)
    }

    // MARK: 数据构建与最近使用

    private func rebuildData(resetScroll: Bool) {
        let s = SharedSettings.shared
        let recents: [String]
        let baseCategories: [PickerCategory]
        switch mode {
        case .emoji:
            recents = s.recentEmojis
            baseCategories = EmojiPickerData.emojiCategories
        case .emoticon:
            recents = s.recentEmoticons
            baseCategories = EmojiPickerData.emoticonCategories
        case .symbol:
            recents = s.recentSymbols
            baseCategories = EmojiPickerData.symbolCategories
        }

        var built: [SectionModel] = []
        if !recents.isEmpty {
            built.append(
                SectionModel(
                    title: "最近使用",
                    tab: PickerTabDescriptor(label: "最近", icon: .accessTime),
                    items: recents,
                    isRecent: true
                )
            )
        }
        let defaultTone = s.defaultEmojiSkinTone
        let filterUnsupported = (mode == .emoji) && s.hideUnsupportedEmojis
        // 第一次打开表情：要对一千多个表情逐个排版探测（老机器上 150~400 ms），挪到后台做，
        // 先只显示「最近使用」，做完再整页刷新；结果按系统版本存盘，以后的键盘进程直接读
        if mode == .emoji, filterUnsupported || defaultTone != .default, !Self.supportWarm {
            if !Self.supportWarming {
                Self.supportWarming = true
                let cats = baseCategories
                DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                    EmojiModifier.seedPersistedSupportIfNeeded()
                    var probed = 0
                    for cat in cats {
                        for e in cat.items {
                            let shown = defaultTone != .default ? EmojiModifier.preferredTone(for: e, tone: defaultTone) : e
                            if filterUnsupported, EmojiModifier.cachedSupport(shown) == nil {
                                _ = EmojiModifier.isSupportedBySystem(shown)
                                probed += 1
                            }
                        }
                    }
                    if probed > 0 { EmojiModifier.persistSupportMemo() }
                    DispatchQueue.main.async {
                        Self.supportWarm = true
                        Self.supportWarming = false
                        guard let self, self.mode == .emoji else { return }
                        self.rebuildData(resetScroll: false)
                    }
                }
            }
            sections = built
            collectionView.reloadData()
            if resetScroll {
                collectionView.setContentOffset(.zero, animated: false)
                activeTabIndex = 0
            }
            delegate?.emojiPicker(self, didUpdateTabs: sections.map(\.tab), activeIndex: min(activeTabIndex, max(0, sections.count - 1)))
            return
        }
        for cat in baseCategories {
            let items: [String]
            if mode == .emoji {
                let rawItems = (defaultTone != .default)
                    ? cat.items.map { EmojiModifier.preferredTone(for: $0, tone: defaultTone) }
                    : cat.items
                if filterUnsupported {
                    items = rawItems.filter { EmojiModifier.isSupportedBySystem($0) }
                } else {
                    items = rawItems
                }
            } else {
                items = cat.items
            }
            guard !items.isEmpty else { continue }
            built.append(
                SectionModel(
                    title: cat.title,
                    tab: PickerTabDescriptor(label: cat.label, icon: cat.icon),
                    items: items,
                    isRecent: false
                )
            )
        }
        sections = built
        collectionView.reloadData()
        if resetScroll {
            collectionView.setContentOffset(.zero, animated: false)
            activeTabIndex = 0
        } else {
            activeTabIndex = min(activeTabIndex, max(0, sections.count - 1))
        }
        delegate?.emojiPicker(self, didUpdateTabs: sections.map(\.tab), activeIndex: activeTabIndex)
    }

    private func recordRecent(_ text: String) {
        let s = SharedSettings.shared
        switch mode {
        case .emoji:
            var list = s.recentEmojis.filter { $0 != text }
            list.insert(text, at: 0)
            s.recentEmojis = list
        case .emoticon:
            var list = s.recentEmoticons.filter { $0 != text }
            list.insert(text, at: 0)
            s.recentEmoticons = list
        case .symbol:
            var list = s.recentSymbols.filter { $0 != text }
            list.insert(text, at: 0)
            s.recentSymbols = list
        }
    }

    // MARK: 肤色长按弹出（对齐安卓 EmojiModifier + PopupKeyboardUi）

    @objc private func handleLongPress(_ gesture: UILongPressGestureRecognizer) {
        guard mode == .emoji else { return }
        let pointInView = gesture.location(in: self)
        let pointInCV = gesture.location(in: collectionView)

        switch gesture.state {
        case .began:
            guard let ip = collectionView.indexPathForItem(at: pointInCV),
                  ip.section < sections.count,
                  ip.item < sections[ip.section].items.count,
                  let cell = collectionView.cellForItem(at: ip) else {
                return
            }
            let emoji = sections[ip.section].items[ip.item]
            guard let variants = EmojiModifier.produceSkinTones(for: emoji, excluding: nil), !variants.isEmpty else {
                return
            }
            activeSkinToneItems = variants
            let triggerRect = cell.convert(cell.bounds, to: self)
            let initialIdx = variants.firstIndex(of: emoji) ?? 0
            let contents = variants.map { PopupCandidatesView.ItemContent.text($0) }
            collectionView.isScrollEnabled = false
            delegate?.emojiPickerDidTriggerSelectionHaptic(self)
            skinTonePopup.show(
                items: contents,
                style: .grid(columns: variants.count, initialFocus: initialIdx),
                triggerFrame: triggerRect,
                dark: isDark,
                in: bounds
            )

        case .changed:
            guard !activeSkinToneItems.isEmpty else { return }
            let (_, changed) = skinTonePopup.updateSelection(at: pointInView)
            if changed {
                delegate?.emojiPickerDidTriggerSelectionHaptic(self)
            }

        case .ended:
            collectionView.isScrollEnabled = true
            let chosen = skinTonePopup.selectedIndex
            let items = activeSkinToneItems
            dismissSkinTonePopup(animated: true)
            if let idx = chosen, idx >= 0, idx < items.count {
                let picked = items[idx]
                recordRecent(picked)
                delegate?.emojiPickerDidTriggerHaptic(self)
                delegate?.emojiPicker(self, didCommit: picked)
            }

        default:
            collectionView.isScrollEnabled = true
            dismissSkinTonePopup(animated: true)
        }
    }

    private func dismissSkinTonePopup(animated: Bool) {
        activeSkinToneItems.removeAll()
        skinTonePopup.dismiss(animated: animated)
    }

    // MARK: 底栏交互

    @objc private func handleBackTap() {
        delegate?.emojiPickerDidTriggerHaptic(self)
        delegate?.emojiPickerDidTapBack(self)
    }

    @objc private func handleEmojiModeTap() {
        delegate?.emojiPickerDidTriggerHaptic(self)
        switchMode(.emoji)
    }

    @objc private func handleEmoticonModeTap() {
        delegate?.emojiPickerDidTriggerHaptic(self)
        switchMode(.emoticon)
    }

    @objc private func handleSymbolModeTap() {
        delegate?.emojiPickerDidTriggerHaptic(self)
        switchMode(.symbol)
    }

    @objc private func handleNumbersTap() {
        delegate?.emojiPickerDidTriggerHaptic(self)
        delegate?.emojiPickerDidTapNumbers(self)
    }

    @objc private func handleSpaceTap() {
        delegate?.emojiPickerDidTriggerHaptic(self)
        delegate?.emojiPickerDidTapSpace(self)
    }

    @objc private func handleBackspaceDown() {
        delegate?.emojiPickerDidTriggerHaptic(self)
        delegate?.emojiPickerDidTapBackspace(self, isRepeat: false)
        stopBackspaceRepeat()
        let delay = TimeInterval(SharedSettings.shared.longPressDelayMs) / 1000.0
        backspaceLongPressTimer = Timer.scheduledTimer(withTimeInterval: delay, repeats: false) { [weak self] _ in
            guard let self else { return }
            self.delegate?.emojiPickerDidTapBackspace(self, isRepeat: true)
            self.backspaceRepeatTimer = Timer.scheduledTimer(withTimeInterval: 0.055, repeats: true) { [weak self] _ in
                guard let self else { return }
                self.delegate?.emojiPickerDidTapBackspace(self, isRepeat: true)
            }
        }
    }

    @objc private func handleBackspaceUp() {
        stopBackspaceRepeat()
    }

    private func stopBackspaceRepeat() {
        backspaceLongPressTimer?.invalidate()
        backspaceLongPressTimer = nil
        backspaceRepeatTimer?.invalidate()
        backspaceRepeatTimer = nil
    }

    // MARK: 主题刷新

    private func applyTheme() {
        applyBottomBarTheme()
        collectionView.reloadData()
    }

    private func applyBottomBarTheme() {
        let theme = KeyStyle.theme(isDark)
        backButton.configure(text: "返回", icon: nil, isPill: true, active: false, alternative: true, theme: theme)
        emojiTabButton.configure(text: nil, icon: .sentimentSatisfied, isPill: false, active: mode == .emoji, alternative: false, theme: theme)
        emoticonTabButton.configure(text: ":-)", icon: nil, isPill: false, active: mode == .emoticon, alternative: false, theme: theme)
        symbolTabButton.configure(text: "符号", icon: nil, isPill: false, active: mode == .symbol, alternative: false, theme: theme)
        let showNumbers = (mode == .symbol)
        numbersButton.isHidden = !showNumbers
        spaceLeadingToSymbolConstraint?.isActive = !showNumbers
        spaceLeadingToNumbersConstraint?.isActive = showNumbers
        numbersButton.configure(text: "123", icon: nil, isPill: false, active: false, alternative: true, theme: theme)
        spaceButton.configure(text: nil, icon: .spaceBar, isPill: false, active: false, alternative: false, theme: theme)
        backspaceButton.configure(text: nil, icon: .backspace, isPill: false, active: false, alternative: true, theme: theme)
    }

    // MARK: UICollectionViewDataSource & Delegate

    func numberOfSections(in collectionView: UICollectionView) -> Int {
        sections.count
    }

    func collectionView(_ collectionView: UICollectionView, numberOfItemsInSection section: Int) -> Int {
        sections[section].items.count
    }

    func collectionView(_ collectionView: UICollectionView, cellForItemAt indexPath: IndexPath) -> UICollectionViewCell {
        let cell = collectionView.dequeueReusableCell(withReuseIdentifier: PickerItemCell.reuseID, for: indexPath) as! PickerItemCell
        let text = sections[indexPath.section].items[indexPath.item]
        cell.configure(text: text, mode: mode, dark: isDark)
        return cell
    }

    func collectionView(
        _ collectionView: UICollectionView,
        viewForSupplementaryElementOfKind kind: String,
        at indexPath: IndexPath
    ) -> UICollectionReusableView {
        let header = collectionView.dequeueReusableSupplementaryView(
            ofKind: kind,
            withReuseIdentifier: PickerSectionHeaderView.reuseID,
            for: indexPath
        ) as! PickerSectionHeaderView
        header.configure(title: sections[indexPath.section].title, dark: isDark)
        return header
    }

    func collectionView(_ collectionView: UICollectionView, didSelectItemAt indexPath: IndexPath) {
        guard indexPath.section < sections.count,
              indexPath.item < sections[indexPath.section].items.count else { return }
        let text = sections[indexPath.section].items[indexPath.item]
        recordRecent(text)
        delegate?.emojiPickerDidTriggerHaptic(self)
        delegate?.emojiPicker(self, didCommit: text)
    }

    func collectionView(
        _ collectionView: UICollectionView,
        layout collectionViewLayout: UICollectionViewLayout,
        sizeForItemAt indexPath: IndexPath
    ) -> CGSize {
        let available = max(120, collectionView.bounds.width - 12)
        switch mode {
        case .emoji:
            let w = floor(available / 8)
            return CGSize(width: w, height: 38)
        case .emoticon:
            let w = floor(available / 4)
            return CGSize(width: w, height: 40)
        case .symbol:
            let w = floor(available / 8)
            return CGSize(width: w, height: 36)
        }
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        guard !isProgrammaticScroll, !sections.isEmpty else { return }
        let atBottom = scrollView.contentOffset.y + scrollView.bounds.height >= scrollView.contentSize.height - 8
        let targetSection: Int
        if atBottom {
            targetSection = sections.count - 1
        } else {
            let visible = collectionView.indexPathsForVisibleItems.sorted()
            targetSection = visible.first?.section ?? 0
        }
        if targetSection != activeTabIndex {
            activeTabIndex = targetSection
            delegate?.emojiPicker(self, didChangeActiveTab: targetSection)
        }
    }
}

private final class PickerItemCell: UICollectionViewCell {
    static let reuseID = "PickerItemCell"

    private let label = UILabel()
    private var pressHighlightColor: UIColor = .clear

    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.layer.cornerRadius = 8
        contentView.clipsToBounds = true

        label.textAlignment = .center
        label.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(label)

        NSLayoutConstraint.activate([
            label.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 2),
            label.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -2),
            label.topAnchor.constraint(equalTo: contentView.topAnchor),
            label.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            contentView.backgroundColor = isHighlighted ? pressHighlightColor : .clear
        }
    }

    func configure(text: String, mode: EmojiPickerMode, dark: Bool) {
        let theme = KeyStyle.theme(dark)
        pressHighlightColor = theme.keyPressHighlight
        contentView.backgroundColor = isHighlighted ? pressHighlightColor : .clear
        label.text = text
        switch mode {
        case .emoji:
            label.font = UIFont.systemFont(ofSize: 27)
            label.adjustsFontSizeToFitWidth = false
            label.textColor = theme.keyText
        case .emoticon:
            label.font = GboardFont.font(ofSize: 15)
            label.adjustsFontSizeToFitWidth = true
            label.minimumScaleFactor = 0.55
            label.textColor = theme.keyText
        case .symbol:
            label.font = GboardFont.font(ofSize: 19)
            label.adjustsFontSizeToFitWidth = true
            label.minimumScaleFactor = 0.7
            label.textColor = theme.keyText
        }
    }
}

private final class PickerSectionHeaderView: UICollectionReusableView {
    static let reuseID = "PickerSectionHeaderView"

    private let label = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        label.font = GboardFont.font(ofSize: 11.5, weight: .medium)
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)
        NSLayoutConstraint.activate([
            label.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10),
            label.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -10),
            label.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    func configure(title: String, dark: Bool) {
        label.text = title
        label.textColor = KeyStyle.theme(dark).candidateComment
    }
}

private final class PickerBottomKeyButton: UIControl {
    private let label = UILabel()
    private let iconView = UIImageView()
    private var isPillShape = false
    private var normalBg: UIColor = .clear
    private var highlightOverlay = UIView()

    override init(frame: CGRect) {
        super.init(frame: frame)
        clipsToBounds = true

        highlightOverlay.isUserInteractionEnabled = false
        highlightOverlay.alpha = 0
        highlightOverlay.translatesAutoresizingMaskIntoConstraints = false
        addSubview(highlightOverlay)

        label.textAlignment = .center
        label.isUserInteractionEnabled = false
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)

        iconView.contentMode = .center
        iconView.isUserInteractionEnabled = false
        iconView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(iconView)

        NSLayoutConstraint.activate([
            highlightOverlay.leadingAnchor.constraint(equalTo: leadingAnchor),
            highlightOverlay.trailingAnchor.constraint(equalTo: trailingAnchor),
            highlightOverlay.topAnchor.constraint(equalTo: topAnchor),
            highlightOverlay.bottomAnchor.constraint(equalTo: bottomAnchor),

            label.centerXAnchor.constraint(equalTo: centerXAnchor),
            label.centerYAnchor.constraint(equalTo: centerYAnchor),
            iconView.centerXAnchor.constraint(equalTo: centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        layer.cornerRadius = isPillShape ? bounds.height / 2 : 7
    }

    override var isHighlighted: Bool {
        didSet {
            highlightOverlay.alpha = isHighlighted ? 1 : 0
        }
    }

    func configure(text: String?, icon: MaterialIcon?, isPill: Bool, active: Bool, alternative: Bool, theme: IfboardTheme) {
        isPillShape = isPill
        let fg: UIColor
        if active {
            normalBg = theme.genericActiveBackground
            fg = theme.genericActiveForeground
        } else if alternative {
            normalBg = theme.altKeyBackground
            fg = theme.altKeyText
        } else {
            normalBg = theme.keyBackground
            fg = theme.keyText
        }
        backgroundColor = normalBg
        highlightOverlay.backgroundColor = theme.keyPressHighlight

        if let icon {
            iconView.isHidden = false
            label.isHidden = true
            iconView.image = MaterialIcons.image(icon, size: 22, color: fg)
        } else {
            iconView.isHidden = true
            label.isHidden = false
            label.text = text
            label.font = GboardFont.font(ofSize: 15, weight: active ? .semibold : .medium)
            label.textColor = fg
        }
        setNeedsLayout()
    }
}
