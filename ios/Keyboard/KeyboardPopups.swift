import CoreImage
import UIKit

// MARK: - 安卓动画曲线工具（OvershootInterpolator / DecelerateInterpolator / PathInterpolator）

enum AndroidMotion {
    /// Material 3 Emphasized Decelerate：`PathInterpolator(0.05f, 0.7f, 0.1f, 1f)`（面板上升进入）
    static let emphasizedDecelerate = CAMediaTimingFunction(controlPoints: 0.05, 0.7, 0.1, 1.0)

    /// 采样安卓 `OvershootInterpolator(tension)` 公式：`t -= 1; return t*t*((T+1)*t + T) + 1`
    static func overshootKeyframes(
        from: CGFloat,
        to: CGFloat,
        tension: CGFloat,
        steps: Int = 24,
        clampToUnit: Bool = false
    ) -> [CGFloat] {
        var values: [CGFloat] = []
        values.reserveCapacity(steps + 1)
        for i in 0...steps {
            let progress = CGFloat(i) / CGFloat(steps)
            let u = progress - 1.0
            var factor = u * u * ((tension + 1.0) * u + tension) + 1.0
            if clampToUnit {
                factor = min(max(factor, 0.0), 1.0)
            }
            values.append(from + (to - from) * factor)
        }
        return values
    }

    /// 采样安卓 `DecelerateInterpolator(factor)` 公式：`1 - (1 - t)^(2 * factor)`
    static func decelerateKeyframes(
        from: CGFloat,
        to: CGFloat,
        factor: CGFloat = 2.0,
        steps: Int = 20
    ) -> [CGFloat] {
        var values: [CGFloat] = []
        values.reserveCapacity(steps + 1)
        let power = 2.0 * factor
        for i in 0...steps {
            let progress = CGFloat(i) / CGFloat(steps)
            let eased = 1.0 - pow(1.0 - progress, power)
            values.append(from + (to - from) * eased)
        }
        return values
    }

    static func keyframeAnimation(keyPath: String, values: [CGFloat], duration: CFTimeInterval) -> CAKeyframeAnimation {
        let anim = CAKeyframeAnimation(keyPath: keyPath)
        anim.values = values
        anim.duration = duration
        anim.calculationMode = .linear
        anim.isRemovedOnCompletion = true
        return anim
    }
}

// MARK: - 按键按下浮动药丸预览气泡（对齐安卓 PopupEntryUi.kt + PopupComponent.kt）

final class KeyPreviewBubbleView: UIView {
    private let label = UILabel()
    var lastShowTime: TimeInterval = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        layer.masksToBounds = false

        label.font = KeyStyle.previewBubbleFont
        label.textAlignment = .center
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.55
        addSubview(label)
    }

    required init?(coder: NSCoder) { fatalError() }

    func configure(text: String, keyFrame: CGRect, dark: Bool, in bounds: CGRect) {
        let theme = KeyStyle.theme(dark)
        let bubbleH: CGFloat = 48
        let bubbleGap: CGFloat = 4
        let bubbleW = max(keyFrame.width, 38)

        var x = keyFrame.midX - bubbleW / 2
        x = min(max(x, 2), max(2, bounds.width - bubbleW - 2))
        let y = max(2, keyFrame.minY - bubbleGap - bubbleH)

        frame = CGRect(x: round(x), y: round(y), width: round(bubbleW), height: bubbleH)
        backgroundColor = theme.popupBackground
        layer.cornerRadius = bubbleH / 2

        // 对齐安卓 PopupEntryUi elevation = 2dp
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = dark ? 0.36 : 0.18
        layer.shadowRadius = 2.5
        layer.shadowOffset = CGSize(width: 0, height: 1.5)
        layer.shadowPath = UIBezierPath(roundedRect: CGRect(origin: .zero, size: frame.size), cornerRadius: bubbleH / 2).cgPath

        label.font = KeyStyle.previewBubbleFont
        label.textColor = theme.popupText
        label.text = text
        label.frame = CGRect(x: 3, y: 0, width: frame.width - 6, height: frame.height)
        isHidden = false
    }

    func updateText(_ text: String) {
        label.text = text
    }
}

/// 管理多个按键预览气泡的复用池与 100ms 最小停留时长（对齐安卓 PopupComponent.hideThreshold = 100L）
final class KeyPreviewPool {
    private static let hideThreshold: TimeInterval = 0.10

    private weak var container: UIView?
    private var showing: [Int: KeyPreviewBubbleView] = [:]
    private var dismissTimers: [Int: Timer] = [:]
    private var freeList: [KeyPreviewBubbleView] = []

    init(container: UIView) {
        self.container = container
    }

    func show(id: Int, text: String, keyFrame: CGRect, dark: Bool, in bounds: CGRect) {
        guard let container else { return }
        let now = CACurrentMediaTime()
        if let existing = showing[id] {
            dismissTimers.removeValue(forKey: id)?.invalidate()
            existing.lastShowTime = now
            existing.configure(text: text, keyFrame: keyFrame, dark: dark, in: bounds)
            return
        }
        let bubble = freeList.popLast() ?? KeyPreviewBubbleView()
        bubble.lastShowTime = now
        bubble.configure(text: text, keyFrame: keyFrame, dark: dark, in: bounds)
        if bubble.superview !== container {
            container.addSubview(bubble)
        }
        showing[id] = bubble
    }

    func updateText(id: Int, text: String) {
        showing[id]?.updateText(text)
    }

    func dismiss(id: Int, immediate: Bool = false) {
        dismissTimers.removeValue(forKey: id)?.invalidate()
        guard let bubble = showing[id] else { return }
        if immediate {
            removeBubble(id: id, bubble: bubble)
            return
        }
        let elapsed = CACurrentMediaTime() - bubble.lastShowTime
        let remaining = Self.hideThreshold - elapsed
        if remaining <= 0.005 {
            removeBubble(id: id, bubble: bubble)
        } else {
            let timer = Timer.scheduledTimer(withTimeInterval: remaining, repeats: false) { [weak self] _ in
                guard let self else { return }
                self.dismissTimers.removeValue(forKey: id)
                if let current = self.showing[id], current === bubble {
                    self.removeBubble(id: id, bubble: current)
                }
            }
            dismissTimers[id] = timer
        }
    }

    func dismissAll() {
        for (_, t) in dismissTimers { t.invalidate() }
        dismissTimers.removeAll()
        for (_, b) in showing {
            b.removeFromSuperview()
            freeList.append(b)
        }
        showing.removeAll()
    }

    private func removeBubble(id: Int, bubble: KeyPreviewBubbleView) {
        showing.removeValue(forKey: id)
        bubble.removeFromSuperview()
        if freeList.count < 8 {
            freeList.append(bubble)
        }
    }
}

// MARK: - 长按背景磨砂与暗遮罩（对齐安卓 PopupComponent.showScrim + Glass.frost）

final class PopupScrimFrostView: UIView {
    private static let ciContext = CIContext(options: [.useSoftwareRenderer: false])

    private let frostImageView = UIImageView()
    private let scrimView = UIView()
    private weak var frostedSource: UIView?
    private var isShowing = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        isHidden = true
        alpha = 0

        frostImageView.contentMode = .scaleToFill
        frostImageView.isUserInteractionEnabled = false
        addSubview(frostImageView)

        scrimView.backgroundColor = UIColor(white: 0, alpha: 0.20) // 0x33000000
        scrimView.isUserInteractionEnabled = false
        addSubview(scrimView)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        frostImageView.frame = bounds
        scrimView.frame = bounds
    }

    func show(frosting sourceView: UIView?, in targetFrame: CGRect) {
        frame = targetFrame
        frostImageView.frame = bounds
        scrimView.frame = bounds

        if frostedSource !== sourceView {
            frostedSource?.alpha = 1
        }
        frostedSource = sourceView

        var hasFrost = false
        if let sourceView, sourceView.bounds.width > 0, sourceView.bounds.height > 0 {
            let savedAlpha = sourceView.alpha
            sourceView.alpha = 1
            frostImageView.image = makeFrostedSnapshot(of: sourceView)
            sourceView.alpha = savedAlpha
            hasFrost = (frostImageView.image != nil)
            frostImageView.isHidden = !hasFrost
        } else {
            frostImageView.image = nil
            frostImageView.isHidden = true
        }

        let fresh = !isShowing
        isShowing = true
        isHidden = false
        layer.removeAllAnimations()
        if fresh {
            alpha = 0
            // 对齐安卓 PopupComponent.showScrim：160ms 淡入，同时把原始清晰层淡至 0.02 避免锐利边缘穿透磨砂层（保持 >=0.02 不中断进行中的触摸）
            UIView.animate(withDuration: 0.16, delay: 0, options: [.beginFromCurrentState, .curveEaseOut]) {
                self.alpha = 1
                if hasFrost {
                    sourceView?.alpha = 0.02
                }
            }
        } else {
            alpha = 1
            if hasFrost {
                sourceView?.alpha = 0.02
            }
        }
    }

    func hide() {
        isShowing = false
        layer.removeAllAnimations()
        frostedSource?.layer.removeAllAnimations()
        frostedSource?.alpha = 1
        frostedSource = nil
        isHidden = true
        alpha = 0
        frostImageView.image = nil
    }

    /// 生成近似安卓 `RenderEffect.createBlurEffect(6f, 6f, CLAMP)` 的轻量高斯磨砂快照（0.5x 降采样，像素量减少 4 倍）
    private func makeFrostedSnapshot(of view: UIView) -> UIImage? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 0.5
        format.opaque = false
        let renderer = UIGraphicsImageRenderer(size: view.bounds.size, format: format)
        let snap = renderer.image { ctx in
            view.layer.render(in: ctx.cgContext)
        }
        guard let ciImg = CIImage(image: snap) else { return nil }
        let clamped = ciImg.clampedToExtent()
        guard let filter = CIFilter(name: "CIGaussianBlur") else { return nil }
        filter.setValue(clamped, forKey: kCIInputImageKey)
        filter.setValue(1.5, forKey: kCIInputRadiusKey)
        guard let output = filter.outputImage?.cropped(to: ciImg.extent),
              let cg = Self.ciContext.createCGImage(output, from: ciImg.extent) else {
            return nil
        }
        return UIImage(cgImage: cg)
    }
}

// MARK: - 长按候选 / 图标菜单 / 方案选择气泡（对齐安卓 PopupKeyboardUi / PopupMenuUi / PopupComponent）

final class PopupCandidatesView: UIView {
    enum ItemContent {
        case text(String)
        case icon(MaterialIcon)
    }

    enum PresentationStyle {
        /// 字母长按：对齐安卓 PopupKeyboardUi（每行最多 5 项，以默认聚焦列为中心向两侧展开）
        case keyboard
        /// 固定行列网格（如句号 8×2 符号面板）：从上到下按行排布
        case grid(columns: Int, initialFocus: Int)
        /// 图标横向菜单（如逗号 剪贴板/表情/设置）：对齐安卓 PopupMenuUi（48pt 格 + 40pt 圆形焦点）
        case iconMenu(initialFocus: Int)
        /// 文本选项胶囊（如空格/语言键长按 全拼/双拼/英文）：对齐安卓 PopupChoiceMenuUi / PopupKeyboardUi
        case choicePill(initialFocus: Int)
    }

    private final class CellView: UIView {
        let badgeView = UIView()
        let label = UILabel()
        let iconView = UIImageView()

        let logicalIndex: Int
        let content: ItemContent
        let isMenuIcon: Bool
        let isChoicePill: Bool

        init(logicalIndex: Int, content: ItemContent, isMenuIcon: Bool, isChoicePill: Bool) {
            self.logicalIndex = logicalIndex
            self.content = content
            self.isMenuIcon = isMenuIcon
            self.isChoicePill = isChoicePill
            super.init(frame: .zero)
            isUserInteractionEnabled = false

            badgeView.isUserInteractionEnabled = false
            badgeView.isHidden = true
            addSubview(badgeView)

            label.textAlignment = .center
            label.adjustsFontSizeToFitWidth = true
            label.minimumScaleFactor = 0.55
            label.isUserInteractionEnabled = false
            addSubview(label)

            iconView.contentMode = .center
            iconView.isUserInteractionEnabled = false
            addSubview(iconView)
        }

        required init?(coder: NSCoder) { fatalError() }

        override func layoutSubviews() {
            super.layoutSubviews()
            let savedBadge = badgeView.transform
            badgeView.transform = .identity
            if isMenuIcon {
                let d: CGFloat = min(bounds.width, bounds.height) - 8 // 48 -> 40pt 圆
                badgeView.bounds = CGRect(x: 0, y: 0, width: d, height: d)
                badgeView.center = CGPoint(x: bounds.midX, y: bounds.midY)
                badgeView.layer.cornerRadius = d / 2
            } else if isChoicePill {
                let insetRect = bounds.insetBy(dx: 3, dy: 5)
                badgeView.bounds = CGRect(origin: .zero, size: insetRect.size)
                badgeView.center = CGPoint(x: bounds.midX, y: bounds.midY)
                badgeView.layer.cornerRadius = insetRect.height / 2
            } else {
                // 对齐安卓 PopupKeyboardUi.focusBackground：高为 keyHeight * 4/5 的圆形/椭圆形高亮
                let targetH = bounds.height * 0.80
                let targetW = min(bounds.width, targetH)
                badgeView.bounds = CGRect(x: 0, y: 0, width: targetW, height: targetH)
                badgeView.center = CGPoint(x: bounds.midX, y: bounds.midY)
                badgeView.layer.cornerRadius = min(targetW, targetH) / 2
            }
            badgeView.transform = savedBadge

            let savedLabel = label.transform
            label.transform = .identity
            label.frame = bounds.insetBy(dx: 2, dy: 0)
            label.transform = savedLabel

            let savedIcon = iconView.transform
            iconView.transform = .identity
            iconView.frame = bounds
            iconView.transform = savedIcon
        }

        func applyFocused(_ focused: Bool, theme: IfboardTheme, font: UIFont, animated: Bool) {
            badgeView.backgroundColor = theme.genericActiveBackground
            badgeView.layer.removeAllAnimations()
            label.layer.removeAllAnimations()
            iconView.layer.removeAllAnimations()

            if isMenuIcon {
                badgeView.isHidden = !focused
                if case .icon(let icon) = content {
                    let fg = focused ? theme.genericActiveForeground : theme.keyText
                    iconView.image = MaterialIcons.image(icon, size: 24, color: fg)
                }
                if focused {
                    if animated {
                        // 对齐安卓 PopupMenuUi.markFocus：scale 0.7 -> 1.0，180ms，Decelerate(2)
                        let sVals = AndroidMotion.decelerateKeyframes(from: 0.7, to: 1.0, factor: 2.0)
                        badgeView.transform = .identity
                        iconView.transform = .identity
                        badgeView.layer.add(AndroidMotion.keyframeAnimation(keyPath: "transform.scale", values: sVals, duration: 0.18), forKey: "focusScale")
                        iconView.layer.add(AndroidMotion.keyframeAnimation(keyPath: "transform.scale", values: sVals, duration: 0.18), forKey: "focusScale")
                    } else {
                        badgeView.transform = .identity
                        iconView.transform = .identity
                    }
                } else {
                    badgeView.transform = .identity
                    if animated {
                        UIView.animate(withDuration: 0.14) { self.iconView.transform = .identity }
                    } else {
                        iconView.transform = .identity
                    }
                }
                return
            }

            if case .text(let s) = content {
                label.font = font
                label.text = s
                label.textColor = focused ? theme.genericActiveForeground : theme.popupText
            }
            badgeView.isHidden = !focused

            if isChoicePill {
                if focused {
                    badgeView.transform = .identity
                    label.transform = .identity
                    if animated {
                        let sVals = AndroidMotion.decelerateKeyframes(from: 0.86, to: 1.0, factor: 2.0)
                        badgeView.layer.add(AndroidMotion.keyframeAnimation(keyPath: "transform.scale", values: sVals, duration: 0.15), forKey: "focusScale")
                    }
                } else {
                    badgeView.transform = .identity
                    label.transform = .identity
                }
                return
            }

            // 对齐安卓 PopupKeyboardUi.markFocus / markInactive
            let focusScale: CGFloat = 1.25
            let liftY: CGFloat = -2.0
            if focused {
                let finalLabelTransform = CGAffineTransform(translationX: 0, y: liftY).scaledBy(x: focusScale, y: focusScale)
                badgeView.transform = .identity
                label.transform = finalLabelTransform
                if animated {
                    // 圆形高亮 0.6 -> 1.0，180ms，Decelerate(2)
                    let badgeVals = AndroidMotion.decelerateKeyframes(from: 0.6, to: 1.0, factor: 2.0)
                    badgeView.layer.add(
                        AndroidMotion.keyframeAnimation(keyPath: "transform.scale", values: badgeVals, duration: 0.18),
                        forKey: "badgeScale"
                    )
                    // 聚焦字符 1.0 -> 1.25 + y: 0 -> -2pt，200ms，Overshoot(3)
                    let textScaleVals = AndroidMotion.overshootKeyframes(from: 1.0, to: focusScale, tension: 3.0)
                    let textYVals = AndroidMotion.overshootKeyframes(from: 0.0, to: liftY, tension: 3.0)
                    label.layer.add(
                        AndroidMotion.keyframeAnimation(keyPath: "transform.scale", values: textScaleVals, duration: 0.20),
                        forKey: "textScale"
                    )
                    label.layer.add(
                        AndroidMotion.keyframeAnimation(keyPath: "transform.translation.y", values: textYVals, duration: 0.20),
                        forKey: "textLift"
                    )
                }
            } else {
                badgeView.transform = .identity
                if animated {
                    UIView.animate(withDuration: 0.14, delay: 0, options: [.beginFromCurrentState, .curveEaseOut]) {
                        self.label.transform = .identity
                    }
                } else {
                    label.transform = .identity
                }
            }
        }
    }

    private let contentContainer = UIView()
    private var cellViews: [CellView] = []
    private var gridMatrix: [[Int?]] = [] // [displayRow][col] -> logicalIndex?
    private var itemCount: Int = 0
    private var columns: Int = 1
    private var rows: Int = 1
    private var cellWidth: CGFloat = 38
    private var cellHeight: CGFloat = 48
    private var padH: CGFloat = 6
    private var padV: CGFloat = 0
    private var currentTheme: IfboardTheme = .light
    private var currentFont: UIFont = KeyStyle.popupKeyFont
    private var isDismissing: Bool = false

    private(set) var selectedIndex: Int? = nil

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        isHidden = true
        layer.masksToBounds = false

        contentContainer.isUserInteractionEnabled = false
        contentContainer.clipsToBounds = true
        addSubview(contentContainer)
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(
        items: [ItemContent],
        style: PresentationStyle,
        triggerFrame: CGRect,
        dark: Bool,
        in bounds: CGRect
    ) {
        guard !items.isEmpty else {
            dismiss(animated: false)
            return
        }

        isDismissing = false
        layer.removeAllAnimations()
        transform = .identity
        alpha = 1

        for v in cellViews { v.removeFromSuperview() }
        cellViews.removeAll()
        gridMatrix.removeAll()

        let theme = KeyStyle.theme(dark)
        currentTheme = theme
        itemCount = items.count

        let isMenuIcon: Bool
        let isChoicePill: Bool
        let initialFocusLogical: Int
        let focusColumnForAnchor: Int

        switch style {
        case .keyboard:
            isMenuIcon = false
            isChoicePill = false
            padH = 6
            padV = 0
            rows = Int(ceil(Double(items.count) / 5.0))
            columns = max(1, Int(round(Double(items.count) / Double(rows))))
            let maxBubbleW = max(120, bounds.width - 12)
            let fitCellW = floor((maxBubbleW - padH * 2) / CGFloat(columns))
            cellWidth = min(38, fitCellW)
            cellHeight = 48
            currentFont = KeyStyle.popupKeyFont

            // 对齐安卓 PopupContainerUi.calcInitialFocusedColumn
            let leftSpace = triggerFrame.minX
            let rightSpace = bounds.width - triggerFrame.maxX
            var fc = (columns - 1) / 2
            while cellWidth * CGFloat(fc) > leftSpace { fc -= 1 }
            while cellWidth * CGFloat(columns - fc - 1) > rightSpace { fc += 1 }
            fc = max(0, min(columns - 1, fc))
            focusColumnForAnchor = fc

            // 对齐安卓 PopupContainerUi.createColumnOrder：中心 -> 右 -> 左 交替扩展
            let colOrder = Self.createColumnOrder(columnCount: columns, initialFocus: fc)

            // displayRow 0 为最顶行，对应 androidRow = rows - 1；displayRow = rows - 1 为最底行（默认聚焦项 0 所在行）
            gridMatrix = Array(repeating: Array(repeating: nil, count: columns), count: rows)
            for displayRow in 0..<rows {
                let androidRow = (rows - 1) - displayRow
                for col in 0..<columns {
                    let logical = androidRow * columns + colOrder[col]
                    if logical < items.count {
                        gridMatrix[displayRow][col] = logical
                    }
                }
            }
            initialFocusLogical = 0

        case .grid(let cols, let initialFocus):
            isMenuIcon = false
            isChoicePill = false
            padH = 6
            padV = 2
            columns = max(1, min(items.count, cols))
            rows = Int(ceil(Double(items.count) / Double(columns)))
            let maxBubbleW = max(120, bounds.width - 12)
            let fitCellW = floor((maxBubbleW - padH * 2) / CGFloat(columns))
            cellWidth = min(38, fitCellW)
            cellHeight = rows > 1 ? 44 : 48
            currentFont = GboardFont.font(ofSize: rows > 1 ? 18 : 22)

            gridMatrix = Array(repeating: Array(repeating: nil, count: columns), count: rows)
            for idx in 0..<items.count {
                let r = idx / columns
                let c = idx % columns
                gridMatrix[r][c] = idx
            }
            initialFocusLogical = max(0, min(items.count - 1, initialFocus))
            focusColumnForAnchor = initialFocusLogical % columns

        case .iconMenu(let initialFocus):
            isMenuIcon = true
            isChoicePill = false
            padH = 4
            padV = 0
            columns = items.count
            rows = 1
            cellWidth = 48
            cellHeight = 48
            currentFont = KeyStyle.popupKeyFont

            gridMatrix = [Array(0..<items.count).map { Optional($0) }]
            initialFocusLogical = max(0, min(items.count - 1, initialFocus))
            focusColumnForAnchor = initialFocusLogical

        case .choicePill(let initialFocus):
            isMenuIcon = false
            isChoicePill = true
            padH = 6
            padV = 0
            columns = items.count
            rows = 1
            let maxBubbleW = max(140, bounds.width - 16)
            cellWidth = min(64, floor((maxBubbleW - padH * 2) / CGFloat(columns)))
            cellHeight = 44
            currentFont = GboardFont.font(ofSize: 15)

            gridMatrix = [Array(0..<items.count).map { Optional($0) }]
            initialFocusLogical = max(0, min(items.count - 1, initialFocus))
            focusColumnForAnchor = initialFocusLogical
        }

        let bubbleW = CGFloat(columns) * cellWidth + padH * 2
        let bubbleH = CGFloat(rows) * cellHeight + padV * 2
        let cornerRadius = cellHeight / 2

        // 水平定位：尽量让默认聚焦列正对触发键中心，同时不越出屏幕
        let focusCenterX = padH + (CGFloat(focusColumnForAnchor) + 0.5) * cellWidth
        var x = triggerFrame.midX - focusCenterX
        x = min(max(x, 4), max(4, bounds.width - bubbleW - 4))

        // 垂直定位：默认放在触发键上方 4pt；若触发源位于最顶栏（如工具栏撤销键），则自动开在按钮正下方避免遮挡手指
        var y = triggerFrame.minY - bubbleH - 4
        var belowTrigger = false
        if triggerFrame.minY < 16 && triggerFrame.maxY + 4 + bubbleH <= bounds.height {
            y = triggerFrame.maxY + 4
            belowTrigger = true
        } else if y < 2 {
            y = 2
            belowTrigger = false
        }

        let targetFrame = CGRect(x: round(x), y: round(y), width: round(bubbleW), height: round(bubbleH))

        // 玻璃胶囊底板 + 细亮描边 + 阴影（对齐安卓 PopupKeyboardUi / PopupMenuUi）
        contentContainer.frame = CGRect(origin: .zero, size: targetFrame.size)
        contentContainer.backgroundColor = theme.popupGlassBackground
        contentContainer.layer.cornerRadius = cornerRadius
        contentContainer.layer.borderWidth = 1.0
        contentContainer.layer.borderColor = theme.popupGlassStroke.cgColor

        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = dark ? 0.38 : 0.20
        layer.shadowRadius = 4.0
        layer.shadowOffset = CGSize(width: 0, height: 2.0)
        layer.shadowPath = UIBezierPath(roundedRect: contentContainer.bounds, cornerRadius: cornerRadius).cgPath

        // 创建并排布每个 CellView
        for r in 0..<rows {
            // 若该行存在空位且第 0 列为空（如安卓 PopupKeyboardUi 右对齐逻辑），计算行起始偏移
            let rowItems = gridMatrix[r].compactMap { $0 }
            let missing = columns - rowItems.count
            let alignRight = (missing > 0 && gridMatrix[r].first == nil)
            let rowOriginX: CGFloat = padH + (alignRight ? CGFloat(missing) * cellWidth : 0)
            var packedCol = 0

            for c in 0..<columns {
                guard let logical = gridMatrix[r][c] else { continue }
                let cellX: CGFloat
                if missing > 0 {
                    cellX = rowOriginX + CGFloat(packedCol) * cellWidth
                    packedCol += 1
                } else {
                    cellX = padH + CGFloat(c) * cellWidth
                }
                let cellFrame = CGRect(
                    x: cellX,
                    y: padV + CGFloat(r) * cellHeight,
                    width: cellWidth,
                    height: cellHeight
                )
                let cv = CellView(
                    logicalIndex: logical,
                    content: items[logical],
                    isMenuIcon: isMenuIcon,
                    isChoicePill: isChoicePill
                )
                cv.frame = cellFrame
                cv.layoutIfNeeded()
                let cellFont: UIFont
                if case .text(let s) = items[logical], s.count >= 2 && s != "……" && !isChoicePill {
                    cellFont = GboardFont.font(ofSize: 15)
                } else {
                    cellFont = currentFont
                }
                cv.applyFocused(logical == initialFocusLogical, theme: theme, font: cellFont, animated: false)
                contentContainer.addSubview(cv)
                cellViews.append(cv)
            }
        }

        selectedIndex = initialFocusLogical

        // 设置缩放锚点指向触发键中心（对齐安卓 PopupComponent.animateContainerIn）
        let anchorX = min(max((triggerFrame.midX - targetFrame.minX) / max(1, targetFrame.width), 0), 1)
        let anchorY: CGFloat = belowTrigger ? 0.0 : 1.0
        setAnchorPoint(CGPoint(x: anchorX, y: anchorY), frame: targetFrame)

        isHidden = false
        animateIn(belowTrigger: belowTrigger)
    }

    func dismiss(animated: Bool = true) {
        guard !isHidden else {
            isDismissing = false
            resetState()
            return
        }
        if !animated {
            isDismissing = false
            layer.removeAllAnimations()
            transform = .identity
            alpha = 1
            isHidden = true
            resetState()
            return
        }
        // 已在执行 110ms 退出动画时直接放行，避免重复调用取消动画
        guard !isDismissing else { return }
        isDismissing = true
        let finalScale = CGAffineTransform(scaleX: 0.85, y: 0.80)
        // 对齐安卓 PopupComponent.removeContainerAnimated：110ms AccelerateInterpolator
        UIView.animate(
            withDuration: 0.11,
            delay: 0,
            options: [.beginFromCurrentState, .curveEaseIn]
        ) {
            self.alpha = 0
            self.transform = finalScale
        } completion: { [weak self] _ in
            guard let self, self.isDismissing else { return }
            self.isDismissing = false
            self.isHidden = true
            self.transform = .identity
            self.alpha = 1
            self.resetState()
        }
    }

    /// 根据键盘坐标系下的手指位置更新当前选中项；返回 (是否仍在有效选区内, 选中项是否发生变化)
    func updateSelection(at pointInKeyboard: CGPoint) -> (active: Bool, changed: Bool) {
        guard !isHidden, !isDismissing, itemCount > 0 else { return (false, false) }
        // 注意读取 presentation/bounds 对应的未变换几何位置
        let baseOrigin = CGPoint(
            x: center.x - bounds.width * layer.anchorPoint.x,
            y: center.y - bounds.height * layer.anchorPoint.y
        )
        let local = CGPoint(x: pointInKeyboard.x - baseOrigin.x, y: pointInKeyboard.y - baseOrigin.y)

        // 滑出 ±2 行/列范围外自动取消（对齐安卓 PopupKeyboardUi / PopupMenuUi）
        let marginX = cellWidth * 2.0
        let marginTop = cellHeight * 2.0
        let marginBottom: CGFloat = 135
        if local.x < -marginX || local.x > bounds.width + marginX ||
            local.y < -marginTop || local.y > bounds.height + marginBottom {
            let changed = selectedIndex != nil
            if let old = selectedIndex {
                applyCellFocus(logicalIndex: old, focused: false, animated: true)
            }
            selectedIndex = nil
            return (false, changed)
        }

        // 在当前行内命中最近的 cell
        let rawRow = rows == 1 ? 0 : Int(floor((local.y - padV) / cellHeight))
        let clampedRow = max(0, min(rows - 1, rawRow))
        let rowY = padV + (CGFloat(clampedRow) + 0.5) * cellHeight

        // 取该行内距离 local.x 最近的真实 cell（自动兼容顶行少于满列时的对齐偏移）
        let candidatesInRow = cellViews.filter { abs($0.frame.midY - rowY) < cellHeight * 0.5 }
        let hitCell = candidatesInRow.min { abs($0.frame.midX - local.x) < abs($1.frame.midX - local.x) }
        let newIdx = hitCell?.logicalIndex
        let changed = (newIdx != selectedIndex)
        if changed {
            if let old = selectedIndex {
                applyCellFocus(logicalIndex: old, focused: false, animated: true)
            }
            selectedIndex = newIdx
            if let newIdx {
                applyCellFocus(logicalIndex: newIdx, focused: true, animated: true)
            }
        }
        return (true, changed)
    }

    // MARK: 内部动画与布局辅助

    private func animateIn(belowTrigger: Bool) {
        // 对齐安卓 PopupComponent.animateContainerIn：
        // 230ms, OvershootInterpolator(1.4f), alpha 0->1, scaleX 0.7->1, scaleY 0.55->1, ty ±10->0
        let duration: CFTimeInterval = 0.23
        let startY: CGFloat = belowTrigger ? -10.0 : 10.0

        let sx = AndroidMotion.overshootKeyframes(from: 0.70, to: 1.0, tension: 1.4)
        let sy = AndroidMotion.overshootKeyframes(from: 0.55, to: 1.0, tension: 1.4)
        let ty = AndroidMotion.overshootKeyframes(from: startY, to: 0.0, tension: 1.4)
        let op = AndroidMotion.overshootKeyframes(from: 0.0, to: 1.0, tension: 1.4, clampToUnit: true)

        let group = CAAnimationGroup()
        group.duration = duration
        group.animations = [
            AndroidMotion.keyframeAnimation(keyPath: "transform.scale.x", values: sx, duration: duration),
            AndroidMotion.keyframeAnimation(keyPath: "transform.scale.y", values: sy, duration: duration),
            AndroidMotion.keyframeAnimation(keyPath: "transform.translation.y", values: ty, duration: duration),
            AndroidMotion.keyframeAnimation(keyPath: "opacity", values: op, duration: duration),
        ]
        layer.add(group, forKey: "popupEnter")
    }

    private func setAnchorPoint(_ anchor: CGPoint, frame targetFrame: CGRect) {
        transform = .identity
        layer.anchorPoint = anchor
        bounds = CGRect(origin: .zero, size: targetFrame.size)
        center = CGPoint(
            x: targetFrame.minX + targetFrame.width * anchor.x,
            y: targetFrame.minY + targetFrame.height * anchor.y
        )
    }

    private func applyCellFocus(logicalIndex: Int, focused: Bool, animated: Bool) {
        guard let cell = cellViews.first(where: { $0.logicalIndex == logicalIndex }) else { return }
        let cellFont: UIFont
        if case .text(let s) = cell.content, s.count >= 2 && s != "……" && !cell.isChoicePill {
            cellFont = GboardFont.font(ofSize: 15)
        } else {
            cellFont = currentFont
        }
        cell.applyFocused(focused, theme: currentTheme, font: cellFont, animated: animated)
    }

    private func resetState() {
        for v in cellViews { v.removeFromSuperview() }
        cellViews.removeAll()
        gridMatrix.removeAll()
        itemCount = 0
        selectedIndex = nil
    }

    /// 对齐安卓 PopupContainerUi.createColumnOrder：0 在初始焦点列，随后按 +1, -1, +2, -2... 依次分配
    private static func createColumnOrder(columnCount: Int, initialFocus: Int) -> [Int] {
        var order = Array(repeating: 0, count: columnCount)
        var next = 0
        order[initialFocus] = next
        next += 1
        for i in 1..<(columnCount * 2) {
            let sign = (i % 2 == 0) ? -1 : 1
            let delta = Int(round(Float(i) / 2.0))
            let col = initialFocus + sign * delta
            if col < 0 || col >= columnCount { continue }
            order[col] = next
            next += 1
        }
        return order
    }
}

// MARK: - 数字层左侧跨 3 行可滚动符号条（对齐安卓 NumberKeyboard.strip）

final class NumberStripView: UIView {
    private static let verticalPadding: CGFloat = 2.0

    var onSelectSymbol: ((String) -> Void)?
    var onPressDown: (() -> Void)?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    private let clipContainer = UIView()
    private let scrollView = UIScrollView()
    private var buttons: [StripSymbolButton] = []

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        clipsToBounds = false

        clipContainer.clipsToBounds = true
        clipContainer.layer.cornerRadius = KeyStyle.cornerRadius
        addSubview(clipContainer)

        scrollView.showsVerticalScrollIndicator = true
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.alwaysBounceVertical = true
        scrollView.contentInsetAdjustmentBehavior = .never
        scrollView.contentInset = UIEdgeInsets(
            top: Self.verticalPadding,
            left: 0,
            bottom: Self.verticalPadding,
            right: 0
        )
        clipContainer.addSubview(scrollView)

        for (index, item) in KeyboardPresets.numberStripItems.enumerated() {
            let btn = StripSymbolButton()
            btn.tag = index
            btn.setTitle(item.display, for: .normal)
            btn.titleLabel?.font = KeyStyle.numberStripFont
            btn.titleLabel?.adjustsFontSizeToFitWidth = true
            btn.titleLabel?.minimumScaleFactor = 0.72
            btn.contentVerticalAlignment = .center
            btn.contentHorizontalAlignment = .center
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
        let radius = KeyStyle.keyCornerRadius(forWidth: superview?.bounds.width ?? bounds.width)
        clipContainer.frame = bounds
        clipContainer.layer.cornerRadius = radius
        scrollView.frame = clipContainer.bounds

        // 浅色主题补上与普通按键一致的 1pt 柔和底影
        let theme = KeyStyle.theme(isDark)
        if !theme.isDark && bounds.width > 0 && bounds.height > 0 {
            layer.shadowColor = UIColor.black.cgColor
            layer.shadowOpacity = Float(theme.keyShadow.cgColor.alpha)
            layer.shadowRadius = 0
            layer.shadowOffset = CGSize(width: 0, height: 1)
            layer.shadowPath = UIBezierPath(roundedRect: bounds, cornerRadius: radius).cgPath
        } else {
            layer.shadowOpacity = 0
            layer.shadowPath = nil
        }

        guard bounds.width > 0, bounds.height > 0 else { return }
        // 精确显示 4 个完整符号，上下各留 verticalPadding 避免贴近圆角边缘被截断
        let usableH = max(1, bounds.height - Self.verticalPadding * 2)
        let cellH = usableH / 4.0
        for (index, btn) in buttons.enumerated() {
            btn.frame = CGRect(x: 0, y: CGFloat(index) * cellH, width: bounds.width, height: cellH)
        }
        scrollView.contentSize = CGSize(width: bounds.width, height: CGFloat(buttons.count) * cellH)
    }

    func resetScroll() {
        scrollView.setContentOffset(CGPoint(x: 0, y: -Self.verticalPadding), animated: false)
    }

    func flashScrollHint() {
        scrollView.flashScrollIndicators()
    }

    func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        clipContainer.backgroundColor = theme.altKeyBackground
        for btn in buttons {
            btn.titleLabel?.font = KeyStyle.numberStripFont
            btn.setTitleColor(theme.altKeyText, for: .normal)
            btn.highlightFill = theme.keyPressHighlight
        }
        scrollView.indicatorStyle = theme.isDark ? .white : .black
        setNeedsLayout()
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

private final class StripSymbolButton: UIButton {
    var highlightFill: UIColor = .clear

    override var isHighlighted: Bool {
        didSet {
            backgroundColor = isHighlighted ? highlightFill : .clear
        }
    }
}
