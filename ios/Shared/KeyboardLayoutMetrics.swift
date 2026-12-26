import CoreGraphics
import Foundation

/// 键盘几何度量、长按气泡防裁切定位与候选宽度上限计算（纯 Foundation + CoreGraphics，供键盘与单元测试共用）
public struct KeyboardMetrics: Equatable {
    public let candidateBarHeight: CGFloat
    public let topInset: CGFloat
    public let bottomInset: CGFloat
    public let rowHeight: CGFloat
    public let rowGap: CGFloat
    public let keyGap: CGFloat
    public let sideInset: CGFloat
    public let numberRowGap: CGFloat
    public let numberKeyGap: CGFloat
    public let numberSideInset: CGFloat
    public let numberRowHeight: CGFloat
    public let isLandscape: Bool
    public let heightScalePercent: Int
    /// 键盘顶部临时让出的高度（翻译栏展开时 82pt）：总高不变，键区按比例压矮
    public var reservedTop: CGFloat = 0
    /// 键区被压矮的比例（未压矮为 1）：键帽上的文字和图标按它等比缩小
    public var keyContentScale: CGFloat = 1
    /// 键帽文字 / 图标的放大倍数（iPhone 为 1；iPad 按键大，字也跟着放大）
    public var labelScale: CGFloat = 1
    /// 是否使用 iPad 尺寸
    public var isPad: Bool = false

    /// 4 行键区总高度
    public var keyAreaTotalHeight: CGFloat {
        4 * rowHeight + 3 * rowGap
    }

    /// 键盘总高度（含候选栏与顶部让出的部分）。翻译栏开关时这个值不变——键盘弹出后绝不改自己的高度
    public var totalHeight: CGFloat {
        reservedTop + candidateBarHeight + topInset + keyAreaTotalHeight + bottomInset
    }
}

public enum KeyboardLayoutMetrics {
    /// 候选栏 / 工具栏高度。
    /// iOS 26 起系统会在第三方键盘视图上方、键盘窗口之外画一条约 16pt 的液态玻璃「顶冠」（键盘无法检测、也无法去掉），
    /// 少数情况下（键盘弹出后改过高度，系统在该 App 里重排键盘容器时）顶冠会消失直到 App 重进。
    /// 栏高 40pt（可点区域够大，不会「判定太严」）；图标中线 17pt（见 CandidateBarView.visualCenterY）：
    /// 有顶冠时只比「顶冠 + 栏」的正中低约 4pt，没顶冠时比正中高约 4pt、图标顶边离玻璃边缘约 6pt——两种状态都完整、都接近居中。
    /// 总高仍是 249pt：行距 11→9（三处共 6pt）让给栏。
    public static let candidateBarHeight: CGFloat = 40
    public static let portraitRowHeight: CGFloat = 45
    public static let portraitRowGap: CGFloat = 9
    public static let landscapeRowHeight: CGFloat = 36
    public static let landscapeRowGap: CGFloat = 5
    public static let keyGap: CGFloat = 6.3
    public static let sideInset: CGFloat = 6.7
    /// 设置里「按键间距」的默认值（和安卓同一个数），对应上面的 keyGap 和 rowGap
    public static let defaultHorizontalMargin = 3
    public static let defaultVerticalMargin = 6
    public static let topInset: CGFloat = 2
    public static let bottomInset: CGFloat = 0
    public static let numberRowGap: CGFloat = 4.8
    public static let numberKeyGap: CGFloat = 4.8
    public static let numberSideInset: CGFloat = 4.8

    /// iPad 尺寸（参照 iPadOS 15 原生全尺寸键盘：iPad Air 2 横屏字母键帽约 62pt 高、竖屏约 54pt，
    /// 原生键区不含联想栏横屏约 352pt、竖屏约 264pt）。只在键盘宽度够宽（≥ `padMinimumWidth`）时使用，
    /// 侧拉 / 分屏下的窄键盘仍按 iPhone 竖屏尺寸。
    public struct PadSize: Equatable {
        public let rowHeight: CGFloat
        public let rowGap: CGFloat
        public let keyGap: CGFloat
        public let sideInset: CGFloat
        public let topInset: CGFloat
        public let bottomInset: CGFloat
        public let labelScale: CGFloat
    }
    public static let padPortrait = PadSize(rowHeight: 56, rowGap: 10, keyGap: 9, sideInset: 8, topInset: 4, bottomInset: 4, labelScale: 1.12)
    public static let padLandscape = PadSize(rowHeight: 66, rowGap: 12, keyGap: 11, sideInset: 10, topInset: 5, bottomInset: 5, labelScale: 1.22)
    /// 低于这个宽度的 iPad 键盘（侧拉、窄分屏）按 iPhone 竖屏尺寸
    public static let padMinimumWidth: CGFloat = 500

    /// 根据横竖屏与用户高度缩放百分比（85 ~ 115）计算键盘几何度量：
    /// - 竖屏 100% 时 45pt 行高 / 9pt 行距 / 249pt 总高；
    /// - 横屏时自动收敛为 36pt 行高 / 5pt 行距 / 201pt 总高，避免遮挡宿主输入框。
    /// - `reservedTop` > 0（翻译栏展开）时总高不变，四行键按比例压矮让出顶部空间。
    public static func metrics(isLandscape: Bool, heightScalePercent: Int = 100, reservedTop: CGFloat = 0, isPad: Bool = false, sidePadding: Int = 0,
                               horizontalMargin: Int = defaultHorizontalMargin, verticalMargin: Int = defaultVerticalMargin) -> KeyboardMetrics {
        let side = CGFloat(min(40, max(0, sidePadding)))
        let clampedScale = min(115, max(85, heightScalePercent))
        let scale = CGFloat(clampedScale) / 100.0
        let pad: PadSize? = isPad ? (isLandscape ? padLandscape : padPortrait) : nil
        let baseRowH = pad?.rowHeight ?? (isLandscape ? landscapeRowHeight : portraitRowHeight)
        let baseRowGap = pad?.rowGap ?? (isLandscape ? landscapeRowGap : portraitRowGap)
        var rowH = (clampedScale == 100) ? baseRowH : round(baseRowH * scale * 2) / 2
        var rowG = (clampedScale == 100) ? baseRowGap : round(baseRowGap * scale * 2) / 2
        let across = CGFloat(max(0, horizontalMargin)) / CGFloat(defaultHorizontalMargin)
        let down = CGFloat(max(0, verticalMargin)) / CGFloat(defaultVerticalMargin)
        if down != 1 {
            // 行距变了由按键高度补上，四行总高不变
            let gap = rowG * down
            rowH += 3 * (rowG - gap) / 4
            rowG = gap
        }
        var reserved: CGFloat = 0
        var contentScale: CGFloat = 1
        var numRowGap: CGFloat = (pad.map { $0.rowGap * 0.6 } ?? (isLandscape ? 4.0 : numberRowGap)) * down
        if reservedTop > 0 {
            let full = 4 * rowH + 3 * rowG
            // 至少留 60% 键区，避免横屏等极端情况下按键过小；实际让出的高度 = 键区缩掉的部分（总高严格不变）
            let f = max(0.6, (full - reservedTop) / full)
            rowH *= f
            rowG *= f
            numRowGap *= f
            contentScale = f
            reserved = full - (4 * rowH + 3 * rowG)
        }
        let totalKeyH = 4 * rowH + 3 * rowG
        let numRowH = (totalKeyH - 3 * numRowGap) / 4

        var m = KeyboardMetrics(
            candidateBarHeight: candidateBarHeight,
            topInset: pad?.topInset ?? topInset,
            bottomInset: pad?.bottomInset ?? bottomInset,
            rowHeight: rowH,
            rowGap: rowG,
            keyGap: (pad?.keyGap ?? keyGap) * across,
            sideInset: (pad?.sideInset ?? sideInset) + side,
            numberRowGap: numRowGap,
            numberKeyGap: (pad.map { $0.keyGap * 0.8 } ?? numberKeyGap) * across,
            numberSideInset: (pad?.sideInset ?? numberSideInset) + side,
            numberRowHeight: numRowH,
            isLandscape: isLandscape,
            heightScalePercent: clampedScale
        )
        m.reservedTop = reserved
        m.keyContentScale = contentScale
        m.labelScale = pad?.labelScale ?? 1
        m.isPad = isPad
        return m
    }

    /// 气泡定位结果（保证完全落在容器边界内，四边绝不裁切）
    public struct PopupPlacement: Equatable {
        public let frame: CGRect
        public let belowTrigger: Bool
    }

    /// 计算长按候选气泡在 overlay 坐标系下的不越界 frame
    public static func popupPlacement(
        bubbleWidth: CGFloat,
        bubbleHeight: CGFloat,
        focusCenterX: CGFloat,
        triggerFrame: CGRect,
        in bounds: CGRect,
        edgeMarginX: CGFloat = 4,
        edgeMarginY: CGFloat = 2
    ) -> PopupPlacement {
        let safeW = min(bubbleWidth, max(1, bounds.width - edgeMarginX * 2))
        let safeH = min(bubbleHeight, max(1, bounds.height - edgeMarginY * 2))

        var x = triggerFrame.midX - focusCenterX
        let maxX = max(edgeMarginX, bounds.width - safeW - edgeMarginX)
        x = min(max(x, edgeMarginX), maxX)

        var y = triggerFrame.minY - safeH - 4
        var belowTrigger = false
        if triggerFrame.minY < 16 && triggerFrame.maxY + 4 + safeH <= bounds.height - edgeMarginY {
            y = triggerFrame.maxY + 4
            belowTrigger = true
        } else if y < edgeMarginY {
            y = edgeMarginY
            belowTrigger = false
        }
        let maxY = max(edgeMarginY, bounds.height - safeH - edgeMarginY)
        y = min(max(y, edgeMarginY), maxY)

        return PopupPlacement(
            frame: CGRect(x: round(x), y: round(y), width: round(safeW), height: round(safeH)),
            belowTrigger: belowTrigger
        )
    }

    /// 按键预览气泡在 overlay 坐标系下的不越界 frame
    public static func previewBubbleFrame(
        keyFrame: CGRect,
        in bounds: CGRect,
        bubbleHeight: CGFloat = 48,
        bubbleGap: CGFloat = 4
    ) -> CGRect {
        let bubbleW = min(max(keyFrame.width, 38), max(1, bounds.width - 4))
        var x = keyFrame.midX - bubbleW / 2
        x = min(max(x, 2), max(2, bounds.width - bubbleW - 2))
        var y = keyFrame.minY - bubbleGap - bubbleHeight
        let maxY = max(2, bounds.height - bubbleHeight - 2)
        y = min(max(y, 2), maxY)
        return CGRect(x: round(x), y: round(y), width: round(bubbleW), height: bubbleHeight)
    }

    /// 候选栏第一排放得下几个词、每个再加宽多少才正好填满。
    /// - Parameters:
    ///   - minWidth: 每个词至少多宽；0 表示有多宽算多宽
    ///   - fillFrom: 词全放得下时，至少有几个才拉宽；0 表示总是拉宽
    public static func candidateRowFill(widths: [CGFloat], available: CGFloat, minWidth: CGFloat, fillFrom: Int, hasMore: Bool) -> (count: Int, extra: CGFloat) {
        var used: CGFloat = 0
        var count = 0
        for w in widths {
            let next = used + max(w, minWidth)
            if next > available + 0.5 { break }
            used = next
            count += 1
        }
        guard count > 0 else { return (0, 0) }
        let allFit = count == widths.count && !hasMore
        if allFit && count < fillFrom { return (count, 0) }
        return (count, max(0, (available - used) / CGFloat(count)))
    }

    /// 候选栏单条候选词宽度约束（防止超长句子/URL 霸占整条候选栏）
    public static func candidateBarItemWidth(
        rawWidth: CGFloat,
        containerWidth: CGFloat,
        minWidth: CGFloat = 40
    ) -> CGFloat {
        let base = max(minWidth, rawWidth)
        guard containerWidth > 0 else { return base }
        let maxAllowed = max(160, floor(containerWidth * 0.72))
        return min(base, maxAllowed)
    }

    /// 状态面板自适应列数（横屏宽屏 3 列，竖屏 2 列）
    public static func statusPanelColumns(forWidth width: CGFloat) -> Int {
        width >= 540 ? 3 : 2
    }

    /// 按键圆角所属键盘类型：
    /// - `regular`：26 键、符号层等，跟随字母键盘形状设置；
    /// - `t9`：中文九键，对齐安卓 `T9Keyboard`（`noPill = true`，含 `?123`/回车与左侧竖条统一跟随九键圆角）；
    /// - `numbers`：九宫格数字，对齐安卓 `NumberKeyboard`（方角时返回/回车也是方角，圆角/大圆角时保留胶囊）。
    public enum KeyCornerSurface: Equatable {
        case regular
        case t9
        case numbers
    }

    /// 默认自动圆角（窄屏 <380pt 收至 6pt，其余 7pt，对齐安卓 `ThemePrefs.keyRadius`）
    public static func defaultKeyCornerRadius(forWidth width: CGFloat) -> CGFloat {
        guard width > 0 else { return 7.0 }
        return width < 380 ? 6.0 : 7.0
    }

    /// 计算单个按键的实际绘制圆角（单位 pt）
    public static func keyCornerRadius(
        surface: KeyCornerSurface,
        isPill: Bool,
        keyPillShape: Bool,
        letterRadiusOverride: Int,
        gridRadiusOverride: Int,
        keyHeight: CGFloat,
        keyboardWidth: CGFloat
    ) -> CGFloat {
        let halfH = max(0, keyHeight / 2)
        func resolve(_ chosen: Int) -> CGFloat {
            if chosen < 0 { return 0 }
            if chosen > 0 { return min(CGFloat(chosen), halfH) }
            return min(defaultKeyCornerRadius(forWidth: keyboardWidth), halfH)
        }
        switch surface {
        case .t9:
            return resolve(gridRadiusOverride)
        case .numbers:
            if gridRadiusOverride < 0 { return 0 }
            if isPill && keyPillShape { return halfH }
            return resolve(gridRadiusOverride)
        case .regular:
            if isPill && keyPillShape { return halfH }
            return resolve(letterRadiusOverride)
        }
    }

    /// 九键 / 九宫格数字左侧可滚动竖条的圆角（对齐安卓 `T9Keyboard.strip` / `NumberKeyboard.strip`）
    public static func gridStripCornerRadius(gridRadiusOverride: Int, keyboardWidth: CGFloat) -> CGFloat {
        if gridRadiusOverride < 0 { return 0 }
        if gridRadiusOverride > 0 { return CGFloat(gridRadiusOverride) }
        return defaultKeyCornerRadius(forWidth: keyboardWidth)
    }

    /// 竖向滑选弹窗布局结果（对齐安卓 `PopupChoiceMenuUi.kt`）
    public struct VerticalChoiceMenuPlacement: Equatable {
        public let frame: CGRect
        public let rowWidth: CGFloat
        public let rowHeight: CGFloat
        public let padX: CGFloat
        public let padY: CGFloat
        public let belowTrigger: Bool
    }

    /// 计算竖向语言滑选气泡的尺寸与不越界定位（对齐安卓 `PopupChoiceMenuUi`）
    public static func verticalChoiceMenuPlacement(
        itemCount: Int,
        maxTextWidth: CGFloat,
        triggerFrame: CGRect,
        in bounds: CGRect,
        padX: CGFloat = 6,
        padY: CGFloat = 6,
        gap: CGFloat = 4
    ) -> VerticalChoiceMenuPlacement {
        let count = max(1, itemCount)
        let availBelow = (bounds.maxY - 4) - (triggerFrame.maxY + gap)
        let availAbove = (triggerFrame.minY - gap) - (bounds.minY + 4)
        let placeBelow = availBelow >= availAbove || availBelow >= CGFloat(count) * 24 + padY * 2
        let availHeight = max(120, placeBelow ? availBelow : availAbove)

        let rawRowH = floor((availHeight - padY * 2) / CGFloat(count))
        // 条目多、键盘矮（横屏）时再压一点，整张列表不能超出键盘
        let fitRowH = floor((bounds.height - 8 - padY * 2) / CGFloat(count))
        let rowHeight = max(1, min(32, max(24, rawRowH), fitRowH))
        let containerHeight = padY * 2 + rowHeight * CGFloat(count)

        let desiredRowW = max(triggerFrame.width + 16, maxTextWidth + 28, 92)
        let maxContainerW = max(92, bounds.width - 8)
        let containerWidth = min(desiredRowW + padX * 2, maxContainerW)
        let rowWidth = max(1, containerWidth - padX * 2)

        let minX = bounds.minX + 4
        let maxX = max(minX, bounds.maxX - 4 - containerWidth)
        let x = min(max(triggerFrame.midX - containerWidth / 2, minX), maxX)

        let rawY = placeBelow ? (triggerFrame.maxY + gap) : (triggerFrame.minY - gap - containerHeight)
        let minY = bounds.minY + 4
        let maxY = max(minY, bounds.maxY - 4 - containerHeight)
        let y = min(max(rawY, minY), maxY)

        return VerticalChoiceMenuPlacement(
            frame: CGRect(x: round(x), y: round(y), width: round(containerWidth), height: round(containerHeight)),
            rowWidth: round(rowWidth),
            rowHeight: rowHeight,
            padX: padX,
            padY: padY,
            belowTrigger: placeBelow
        )
    }
}
