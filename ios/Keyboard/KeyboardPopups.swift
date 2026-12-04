import UIKit

/// 字母/符号键按下时弹出的原生风格放大气泡
final class CalloutView: UIView {
    private let label = UILabel()
    private let shape = CAShapeLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        layer.addSublayer(shape)
        shape.shadowOpacity = 0.25
        shape.shadowRadius = 2
        shape.shadowOffset = CGSize(width: 0, height: 1)
        label.font = KeyStyle.calloutFont
        label.textAlignment = .center
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.55
        addSubview(label)
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(text: String, keyFrame k: CGRect, dark: Bool, in bounds: CGRect) {
        let extra: CGFloat = 12
        let topH: CGFloat = 56
        var w = k.width + extra * 2
        w = min(w, bounds.width)
        var x = k.minX - extra
        x = min(max(x, 0), bounds.width - w)

        // 避免顶排按键气泡越出键盘上边缘被系统裁剪
        let rawTop = k.minY - topH - 4
        let top = max(2, rawTop)
        let headH = max(36, k.minY - top - 4)
        frame = CGRect(x: x, y: top, width: w, height: k.maxY - top)

        // 上宽下窄：气泡头 + 收窄到按键宽度的颈部 + 按键本体
        let kx = k.minX - x
        let r: CGFloat = KeyStyle.cornerRadius
        let neckBottom = min(frame.height - r, headH + 16)
        let p = UIBezierPath()
        p.move(to: CGPoint(x: r, y: 0))
        p.addLine(to: CGPoint(x: w - r, y: 0))
        p.addQuadCurve(to: CGPoint(x: w, y: r), controlPoint: CGPoint(x: w, y: 0))
        p.addLine(to: CGPoint(x: w, y: max(r, headH - 6)))
        p.addQuadCurve(to: CGPoint(x: kx + k.width, y: neckBottom), controlPoint: CGPoint(x: kx + k.width, y: headH))
        p.addLine(to: CGPoint(x: kx + k.width, y: frame.height - r))
        p.addQuadCurve(to: CGPoint(x: kx + k.width - r, y: frame.height), controlPoint: CGPoint(x: kx + k.width, y: frame.height))
        p.addLine(to: CGPoint(x: kx + r, y: frame.height))
        p.addQuadCurve(to: CGPoint(x: kx, y: frame.height - r), controlPoint: CGPoint(x: kx, y: frame.height))
        p.addLine(to: CGPoint(x: kx, y: neckBottom))
        p.addQuadCurve(to: CGPoint(x: 0, y: max(r, headH - 6)), controlPoint: CGPoint(x: kx, y: headH))
        p.addLine(to: CGPoint(x: 0, y: r))
        p.addQuadCurve(to: CGPoint(x: r, y: 0), controlPoint: CGPoint(x: 0, y: 0))
        p.close()

        shape.path = p.cgPath
        shape.fillColor = KeyStyle.keyFill(dark, pressed: false).cgColor
        label.textColor = KeyStyle.text(dark)
        label.text = text
        label.frame = CGRect(x: 4, y: 2, width: w - 8, height: max(32, headH - 4))
        isHidden = false
    }

    func updateText(_ text: String) {
        label.text = text
    }
}

/// 长按候选 / 菜单 / 方案选择的 iOS 原生风格气泡（支持单行横向与多行网格，手指滑动选定、松手上屏）
final class PopupCandidatesView: UIView {
    enum ItemContent {
        case text(String)
        case symbol(String)
    }

    private var items: [ItemContent] = []
    private var columns: Int = 1
    private var rows: Int = 1
    private var cellWidth: CGFloat = 38
    private var cellHeight: CGFloat = 44
    private let padH: CGFloat = 6
    private let padV: CGFloat = 5
    private var isDark: Bool = false

    private(set) var selectedIndex: Int? = nil

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        isOpaque = false
        backgroundColor = .clear
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.22
        layer.shadowRadius = 6
        layer.shadowOffset = CGSize(width: 0, height: 2)
    }

    required init?(coder: NSCoder) { fatalError() }

    /// 展示气泡并定位到触发键上方，确保完全落在键盘视图 bounds 内不被系统裁剪
    func show(
        items: [ItemContent],
        columns: Int? = nil,
        initialFocus: Int = 0,
        minCellWidth: CGFloat = 38,
        triggerFrame: CGRect,
        dark: Bool,
        in bounds: CGRect
    ) {
        guard !items.isEmpty else { isHidden = true; return }
        self.items = items
        self.isDark = dark

        let cols = max(1, min(items.count, columns ?? items.count))
        let rowCount = Int(ceil(Double(items.count) / Double(cols)))
        self.columns = cols
        self.rows = rowCount

        let maxBubbleW = max(120, bounds.width - 12)
        let idealCellW = max(minCellWidth, triggerFrame.width + 2)
        let fitCellW = floor((maxBubbleW - padH * 2) / CGFloat(cols))
        self.cellWidth = min(idealCellW, fitCellW)
        self.cellHeight = rowCount > 1 ? 40 : 44

        let bubbleW = CGFloat(cols) * cellWidth + padH * 2
        let bubbleH = CGFloat(rowCount) * cellHeight + padV * 2

        let clampedFocus = max(0, min(items.count - 1, initialFocus))
        self.selectedIndex = clampedFocus

        // 让默认聚焦列尽量正对触发键中心，同时保证左右不越界
        let focusCol = clampedFocus % cols
        let focusCenterOffset = padH + (CGFloat(focusCol) + 0.5) * cellWidth
        var x = triggerFrame.midX - focusCenterOffset
        x = min(max(x, 6), bounds.width - bubbleW - 6)

        // 放在触发键上方；若顶排气泡会越出键盘上沿，则贴顶部安全留白（2pt）
        var y = triggerFrame.minY - bubbleH - 6
        if y < 2 {
            y = 2
        }

        frame = CGRect(x: round(x), y: round(y), width: bubbleW, height: bubbleH)
        isHidden = false
        setNeedsDisplay()
    }

    func dismiss() {
        isHidden = true
        items = []
        selectedIndex = nil
    }

    /// 根据键盘坐标系下的手指位置更新当前选中项；返回 (是否仍在有效选区内, 选中项是否发生变化)
    func updateSelection(at pointInKeyboard: CGPoint) -> (active: Bool, changed: Bool) {
        guard !isHidden, !items.isEmpty else { return (false, false) }
        let local = CGPoint(x: pointInKeyboard.x - frame.minX, y: pointInKeyboard.y - frame.minY)

        // 手指滑离气泡过远时视为取消选择（保留充足的下方容差，方便手指停在原按键上横向拖动）
        let marginX = cellWidth * 1.8
        let marginTop = cellHeight * 1.6
        let marginBottom: CGFloat = 130
        if local.x < -marginX || local.x > bounds.width + marginX ||
            local.y < -marginTop || local.y > bounds.height + marginBottom {
            let changed = selectedIndex != nil
            selectedIndex = nil
            if changed { setNeedsDisplay() }
            return (false, changed)
        }

        let col = max(0, min(columns - 1, Int(floor((local.x - padH) / cellWidth))))
        let row: Int
        if rows == 1 {
            row = 0
        } else {
            // 手指还在原按键高度（气泡下方）时默认落在底行，向上滑动切到顶行
            let rawRow = Int(floor((local.y - padV) / cellHeight))
            row = max(0, min(rows - 1, rawRow))
        }

        let idx = row * columns + col
        let newIdx: Int? = idx < items.count ? idx : nil
        let changed = newIdx != selectedIndex
        if changed {
            selectedIndex = newIdx
            setNeedsDisplay()
        }
        return (true, changed)
    }

    override func draw(_ rect: CGRect) {
        guard !items.isEmpty else { return }

        // 原生风格气泡底板（沿用 KeyStyle 颜色与圆角风格）
        let bubbleRect = bounds
        let bubbleRadius = KeyStyle.cornerRadius + 2.5
        let bgPath = UIBezierPath(roundedRect: bubbleRect, cornerRadius: bubbleRadius)
        KeyStyle.keyFill(isDark, pressed: false).setFill()
        bgPath.fill()

        let borderColor = isDark ? UIColor(white: 1, alpha: 0.14) : UIColor(white: 0, alpha: 0.08)
        borderColor.setStroke()
        bgPath.lineWidth = 0.5
        bgPath.stroke()

        let normalColor = KeyStyle.text(isDark)
        let fontSize: CGFloat = rows > 1 ? 18 : 21
        let textFont = UIFont.systemFont(ofSize: fontSize, weight: .regular)
        let smallFont = UIFont.systemFont(ofSize: 15, weight: .medium)

        for (index, item) in items.enumerated() {
            let r = index / columns
            let c = index % columns
            let cellRect = CGRect(
                x: padH + CGFloat(c) * cellWidth,
                y: padV + CGFloat(r) * cellHeight,
                width: cellWidth,
                height: cellHeight
            )
            let isSelected = (index == selectedIndex)

            if isSelected {
                let hiRect = cellRect.insetBy(dx: 2, dy: 2)
                UIColor.systemBlue.setFill()
                UIBezierPath(roundedRect: hiRect, cornerRadius: KeyStyle.cornerRadius - 1).fill()
            }

            let fg: UIColor = isSelected ? .white : normalColor
            switch item {
            case .text(let str):
                let chosenFont: UIFont = (str.count >= 2 && str != "……") ? smallFont : textFont
                let attrs: [NSAttributedString.Key: Any] = [.font: chosenFont, .foregroundColor: fg]
                var size = (str as NSString).size(withAttributes: attrs)
                if size.width > cellRect.width - 4 {
                    let fitted = UIFont.systemFont(ofSize: max(11, chosenFont.pointSize * (cellRect.width - 4) / size.width), weight: .regular)
                    let fittedAttrs: [NSAttributedString.Key: Any] = [.font: fitted, .foregroundColor: fg]
                    size = (str as NSString).size(withAttributes: fittedAttrs)
                    let pt = CGPoint(x: cellRect.midX - size.width / 2, y: cellRect.midY - size.height / 2)
                    (str as NSString).draw(at: pt, withAttributes: fittedAttrs)
                } else {
                    let pt = CGPoint(x: cellRect.midX - size.width / 2, y: cellRect.midY - size.height / 2)
                    (str as NSString).draw(at: pt, withAttributes: attrs)
                }

            case .symbol(let name):
                let cfg = UIImage.SymbolConfiguration(pointSize: 19, weight: .regular)
                if let img = UIImage(systemName: name, withConfiguration: cfg)?.withTintColor(fg, renderingMode: .alwaysOriginal) {
                    img.draw(at: CGPoint(x: cellRect.midX - img.size.width / 2, y: cellRect.midY - img.size.height / 2))
                }
            }
        }
    }
}

/// 数字层左侧跨 3 行的可垂直滚动符号条（对齐安卓 NumberKeyboard.strip）
final class NumberStripView: UIView {
    var onSelectSymbol: ((String) -> Void)?
    var onPressDown: (() -> Void)?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    private let scrollView = UIScrollView()
    private var buttons: [UIButton] = []

    override init(frame: CGRect) {
        super.init(frame: frame)
        clipsToBounds = true
        layer.cornerRadius = KeyStyle.cornerRadius

        scrollView.showsVerticalScrollIndicator = true
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.alwaysBounceVertical = true
        addSubview(scrollView)

        for (index, item) in KeyboardPresets.numberStripItems.enumerated() {
            let btn = UIButton(type: .system)
            btn.tag = index
            btn.setTitle(item.display, for: .normal)
            btn.titleLabel?.font = UIFont.systemFont(ofSize: 22, weight: .regular)
            btn.addTarget(self, action: #selector(handleTouchDown), for: .touchDown)
            btn.addTarget(self, action: #selector(handleTap(_:)), for: .touchUpInside)
            scrollView.addSubview(btn)
            buttons.append(btn)
        }

        applyTheme()
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        scrollView.frame = bounds
        guard bounds.width > 0, bounds.height > 0 else { return }
        // 对齐安卓 NumberKeyboard：每格高度约为总高的 1/4.4，露出半格暗示可滚动
        let cellH = floor(bounds.height / 4.4)
        for (index, btn) in buttons.enumerated() {
            btn.frame = CGRect(x: 0, y: CGFloat(index) * cellH, width: bounds.width, height: cellH)
        }
        scrollView.contentSize = CGSize(width: bounds.width, height: CGFloat(buttons.count) * cellH)
    }

    func resetScroll() {
        scrollView.setContentOffset(.zero, animated: false)
    }

    private func applyTheme() {
        backgroundColor = KeyStyle.keyFill(isDark, pressed: false)
        let fg = KeyStyle.text(isDark)
        for btn in buttons {
            btn.setTitleColor(fg, for: .normal)
        }
        scrollView.indicatorStyle = isDark ? .white : .black
    }

    @objc private func handleTouchDown() {
        onPressDown?()
    }

    @objc private func handleTap(_ sender: UIButton) {
        let idx = sender.tag
        guard idx >= 0, idx < KeyboardPresets.numberStripItems.count else { return }
        onSelectSymbol?(KeyboardPresets.numberStripItems[idx].commit)
    }
}
