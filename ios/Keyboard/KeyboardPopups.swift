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
        frame = KeyboardLayoutMetrics.previewBubbleFrame(
            keyFrame: keyFrame,
            in: bounds,
            bubbleHeight: bubbleH,
            bubbleGap: bubbleGap
        )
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
        frostImageView.layer.magnificationFilter = .linear
        frostImageView.layer.minificationFilter = .linear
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

    /// 近似安卓 `RenderEffect.createBlurEffect(6f, 6f, CLAMP)` 的磨砂：按 1/4 分辨率截图，再由图层双线性放大（自然变柔）。
    /// 以前用 CIGaussianBlur + 常驻的 Metal CIContext，首次长按要编译着色器，之后一直占着十几 MB 显存，
    /// 在 12 mini 这类内存紧的机器上不划算；这里不用 Core Image，截图只有原来的 1/4 像素。
    private func makeFrostedSnapshot(of view: UIView) -> UIImage? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 0.25
        format.opaque = false
        format.preferredRange = .standard
        let renderer = UIGraphicsImageRenderer(size: view.bounds.size, format: format)
        return renderer.image { ctx in
            view.layer.render(in: ctx.cgContext)
        }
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
    private var currentTheme: IfboardTheme = .current(dark: false)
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
            let maxBubbleW = max(120, bounds.width - 12)
            cellWidth = min(48, floor((maxBubbleW - padH * 2) / CGFloat(max(1, columns))))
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

        // 水平与垂直四边防裁切定位（兼容屏幕边缘、单手模式与横屏小高度）
        let focusCenterX = padH + (CGFloat(focusColumnForAnchor) + 0.5) * cellWidth
        let placement = KeyboardLayoutMetrics.popupPlacement(
            bubbleWidth: bubbleW,
            bubbleHeight: bubbleH,
            focusCenterX: focusCenterX,
            triggerFrame: triggerFrame,
            in: bounds
        )
        let targetFrame = placement.frame
        let belowTrigger = placement.belowTrigger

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

// MARK: - 竖向滑选语言气泡（对齐安卓 PopupChoiceMenuUi.kt + PopupComponent.kt）

/// 竖向长按滑选弹窗：用于翻译「原语言 / 目标语言」长按后上下滑动切换，
/// 也支持长按抬手未滑入列表时保留在点选态，点击任意语言即选中。
final class PopupChoiceMenuView: UIView {
    private final class RowView: UIView {
        let badgeView = UIView()
        let label = UILabel()
        let index: Int

        init(index: Int, title: String) {
            self.index = index
            super.init(frame: .zero)
            isUserInteractionEnabled = false

            badgeView.isUserInteractionEnabled = false
            badgeView.isHidden = true
            addSubview(badgeView)

            label.text = title
            label.font = GboardFont.font(ofSize: 14)
            label.textAlignment = .center
            label.numberOfLines = 1
            label.lineBreakMode = .byTruncatingTail
            label.isUserInteractionEnabled = false
            addSubview(label)
        }

        required init?(coder: NSCoder) { fatalError() }

        override func layoutSubviews() {
            super.layoutSubviews()
            let savedBadge = badgeView.transform
            badgeView.transform = .identity
            badgeView.bounds = bounds
            badgeView.center = CGPoint(x: bounds.midX, y: bounds.midY)
            badgeView.layer.cornerRadius = bounds.height / 2
            badgeView.transform = savedBadge

            let savedLabel = label.transform
            label.transform = .identity
            label.frame = bounds.insetBy(dx: 8, dy: 0)
            label.transform = savedLabel
        }

        func applyFocused(_ focused: Bool, theme: IfboardTheme, animated: Bool) {
            badgeView.backgroundColor = theme.genericActiveBackground
            badgeView.isHidden = !focused
            label.textColor = focused ? theme.genericActiveForeground : theme.keyText

            layer.removeAllAnimations()
            if focused {
                transform = .identity
                if animated {
                    // 对齐安卓 PopupChoiceMenuUi.markFocus：scaleX 0.88->1, scaleY 0.84->1, 150ms Decelerate(2)
                    let sx = AndroidMotion.decelerateKeyframes(from: 0.88, to: 1.0, factor: 2.0)
                    let sy = AndroidMotion.decelerateKeyframes(from: 0.84, to: 1.0, factor: 2.0)
                    let group = CAAnimationGroup()
                    group.duration = 0.15
                    group.animations = [
                        AndroidMotion.keyframeAnimation(keyPath: "transform.scale.x", values: sx, duration: 0.15),
                        AndroidMotion.keyframeAnimation(keyPath: "transform.scale.y", values: sy, duration: 0.15),
                    ]
                    layer.add(group, forKey: "choiceFocus")
                }
            } else {
                if animated {
                    UIView.animate(withDuration: 0.12, delay: 0, options: [.beginFromCurrentState, .curveEaseOut]) {
                        self.transform = .identity
                    }
                } else {
                    transform = .identity
                }
            }
        }
    }

    private let contentContainer = UIView()
    private var rowViews: [RowView] = []
    private var items: [String] = []
    private var currentTheme: IfboardTheme = .current(dark: false)
    private var placement: KeyboardLayoutMetrics.VerticalChoiceMenuPlacement?
    private var triggerFrameInOverlay: CGRect = .zero
    private var isDismissing: Bool = false
    private var tapSelectHandler: ((Int) -> Void)?

    private(set) var focusedIndex: Int = 0
    /// 手指在长按弹出后是否已滑入列表区域（对齐安卓 `PopupChoiceMenuUi.hasEnteredList`）
    private(set) var hasEnteredList: Bool = false
    /// 是否处于长按松手未滑入后的「点选态」
    private(set) var isTapSelectionMode: Bool = false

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
        items: [String],
        initialIndex: Int,
        triggerFrame: CGRect,
        dark: Bool,
        in bounds: CGRect,
        animated: Bool = true
    ) {
        guard !items.isEmpty else {
            dismiss(animated: false)
            return
        }

        isDismissing = false
        isTapSelectionMode = false
        tapSelectHandler = nil
        isUserInteractionEnabled = false
        layer.removeAllAnimations()
        transform = .identity
        alpha = 1

        for rv in rowViews { rv.removeFromSuperview() }
        rowViews.removeAll()

        self.items = items
        self.triggerFrameInOverlay = triggerFrame
        let theme = KeyStyle.theme(dark)
        self.currentTheme = theme
        self.focusedIndex = min(max(0, initialIndex), items.count - 1)
        self.hasEnteredList = false

        let font = GboardFont.font(ofSize: 14)
        let maxTextW = items.reduce(CGFloat(40)) { acc, s in
            let w = (s as NSString).size(withAttributes: [.font: font]).width
            return max(acc, ceil(w))
        }

        let p = KeyboardLayoutMetrics.verticalChoiceMenuPlacement(
            itemCount: items.count,
            maxTextWidth: maxTextW,
            triggerFrame: triggerFrame,
            in: bounds
        )
        self.placement = p

        let targetFrame = p.frame
        let cornerRadius: CGFloat = 18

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

        for (idx, title) in items.enumerated() {
            let rv = RowView(index: idx, title: title)
            rv.frame = CGRect(
                x: p.padX,
                y: p.padY + CGFloat(idx) * p.rowHeight,
                width: p.rowWidth,
                height: p.rowHeight
            )
            rv.layoutIfNeeded()
            rv.applyFocused(idx == focusedIndex, theme: theme, animated: false)
            contentContainer.addSubview(rv)
            rowViews.append(rv)
        }

        let anchorX = min(max((triggerFrame.midX - targetFrame.minX) / max(1, targetFrame.width), 0), 1)
        let anchorY: CGFloat = p.belowTrigger ? 0.0 : 1.0
        setAnchorPoint(CGPoint(x: anchorX, y: anchorY), frame: targetFrame)

        isHidden = false
        if animated {
            animateIn(belowTrigger: p.belowTrigger)
        }
    }

    /// 切换为点选态（当用户长按呼出语言选择栏但未滑入列表即抬手时，允许直接点选任意语言）
    func enableTapSelection(onPick: @escaping (Int) -> Void) {
        guard !isHidden, !isDismissing else { return }
        isTapSelectionMode = true
        tapSelectHandler = onPick
        isUserInteractionEnabled = true
    }

    /// 根据 overlay 坐标系下的手指位置更新当前焦点；返回 `(dismissed, changed)`
    func updateSelection(at pointInOverlay: CGPoint, animated: Bool = true) -> (dismissed: Bool, changed: Bool) {
        guard !isHidden, !isDismissing, !items.isEmpty, let p = placement else {
            return (true, false)
        }
        let baseOrigin = CGPoint(
            x: center.x - bounds.width * layer.anchorPoint.x,
            y: center.y - bounds.height * layer.anchorPoint.y
        )
        let x = pointInOverlay.x - baseOrigin.x
        let y = pointInOverlay.y - baseOrigin.y
        let containerWidth = bounds.width
        let containerHeight = bounds.height

        // 对齐安卓 PopupChoiceMenuUi.onChangeFocus
        let horizPad: CGFloat = 96
        if x < -horizPad || x > containerWidth + horizPad {
            return (true, false)
        }
        if p.belowTrigger {
            if y < -(triggerFrameInOverlay.height + 48) || y > containerHeight + 56 {
                return (true, false)
            }
            if !hasEnteredList && y < 0 {
                return (false, false)
            }
            if y >= 0 {
                hasEnteredList = true
            }
        } else {
            if y > containerHeight + triggerFrameInOverlay.height + 48 || y < -56 {
                return (true, false)
            }
            if !hasEnteredList && y > containerHeight {
                return (false, false)
            }
            if y <= containerHeight {
                hasEnteredList = true
            }
        }

        let rawRow = min(items.count - 1, max(0, Int(floor((y - p.padY) / p.rowHeight))))
        if rawRow != focusedIndex {
            let old = focusedIndex
            focusedIndex = rawRow
            if old >= 0 && old < rowViews.count {
                rowViews[old].applyFocused(false, theme: currentTheme, animated: animated)
            }
            if rawRow >= 0 && rawRow < rowViews.count {
                rowViews[rawRow].applyFocused(true, theme: currentTheme, animated: animated)
            }
            return (false, true)
        }
        return (false, false)
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard isTapSelectionMode, let touch = touches.first else { return }
        highlightRow(atLocalY: touch.location(in: self).y)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard isTapSelectionMode, let touch = touches.first else { return }
        highlightRow(atLocalY: touch.location(in: self).y)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard isTapSelectionMode, let touch = touches.first else { return }
        let local = touch.location(in: self)
        guard bounds.insetBy(dx: -8, dy: -8).contains(local) else { return }
        highlightRow(atLocalY: local.y)
        let picked = focusedIndex
        let handler = tapSelectHandler
        tapSelectHandler = nil
        isTapSelectionMode = false
        isUserInteractionEnabled = false
        handler?(picked)
    }

    private func highlightRow(atLocalY y: CGFloat) {
        guard let p = placement, !items.isEmpty else { return }
        let rawRow = min(items.count - 1, max(0, Int(floor((y - p.padY) / p.rowHeight))))
        guard rawRow != focusedIndex else { return }
        let old = focusedIndex
        focusedIndex = rawRow
        let anim = !SharedSettings.shared.disableAnimation
        if old >= 0 && old < rowViews.count {
            rowViews[old].applyFocused(false, theme: currentTheme, animated: anim)
        }
        if rawRow >= 0 && rawRow < rowViews.count {
            rowViews[rawRow].applyFocused(true, theme: currentTheme, animated: anim)
        }
    }

    func dismiss(animated: Bool = true) {
        isTapSelectionMode = false
        tapSelectHandler = nil
        isUserInteractionEnabled = false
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
        guard !isDismissing else { return }
        isDismissing = true
        let finalScale = CGAffineTransform(scaleX: 0.85, y: 0.80)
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

    private func animateIn(belowTrigger: Bool) {
        // 对齐安卓 PopupComponent.animateContainerIn：230ms Overshoot(1.4)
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
        layer.add(group, forKey: "choicePopupEnter")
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

    private func resetState() {
        for rv in rowViews { rv.removeFromSuperview() }
        rowViews.removeAll()
        items.removeAll()
        placement = nil
        hasEnteredList = false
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
    private var items: [(display: String, commit: String)] = []
    private var titleFont = KeyStyle.numberStripFont
    /// 和按键一样的圆角设置：0 跟随默认，负数是方角
    var cornerRadiusOverride = 0 {
        didSet { if oldValue != cornerRadiusOverride { setNeedsLayout() } }
    }

    /// 换一批内容（数字层的运算符号、九键的标点或可选音节），内容没变就什么也不做
    func setItems(_ newItems: [(display: String, commit: String)], fontSize: CGFloat? = nil) {
        let font = fontSize.map { GboardFont.font(ofSize: $0) } ?? KeyStyle.numberStripFont
        guard font != titleFont || items.map(\.display) != newItems.map(\.display) else { return }
        items = newItems
        titleFont = font
        while buttons.count < items.count {
            let btn = StripSymbolButton()
            btn.tag = buttons.count
            btn.titleLabel?.adjustsFontSizeToFitWidth = true
            btn.titleLabel?.minimumScaleFactor = 0.72
            btn.titleLabel?.textAlignment = .center
            btn.contentEdgeInsets = .zero
            btn.titleEdgeInsets = .zero
            btn.contentVerticalAlignment = .center
            btn.contentHorizontalAlignment = .center
            btn.addTarget(self, action: #selector(handleTouchDown), for: .touchDown)
            btn.addTarget(self, action: #selector(handleTap(_:)), for: .touchUpInside)
            scrollView.addSubview(btn)
            buttons.append(btn)
        }
        for (index, btn) in buttons.enumerated() {
            btn.isHidden = index >= items.count
            // 音节每打一下就换，不要系统按钮换字时的淡入淡出
            if index < items.count {
                UIView.performWithoutAnimation {
                    btn.setTitle(items[index].display, for: .normal)
                    btn.layoutIfNeeded()
                }
            }
        }
        applyTheme()
        resetScroll()
    }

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

        setItems(KeyboardPresets.numberStripItems)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        let radius = KeyboardLayoutMetrics.gridStripCornerRadius(
            gridRadiusOverride: cornerRadiusOverride,
            keyboardWidth: superview?.bounds.width ?? bounds.width
        )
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
        scrollView.contentSize = CGSize(width: bounds.width, height: CGFloat(items.count) * cellH)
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
            btn.titleLabel?.font = titleFont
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
        guard idx >= 0, idx < items.count else { return }
        onSelectSymbol?(items[idx].commit)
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
