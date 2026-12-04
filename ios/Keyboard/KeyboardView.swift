import UIKit

protocol KeyboardViewDelegate: AnyObject {
    /// 任意按键按下时触发（用于触感反馈与按键音）
    func keyboardViewDidPressDown(_ view: KeyboardView, kind: KeyKind)
    /// 长按弹窗出现、选项变化、滑移步进等辅助触感反馈
    func keyboardViewDidTriggerSelectionHaptic(_ view: KeyboardView)

    /// 字母层点按字母（已按当前 Shift 状态转大小写）
    func keyboardView(_ view: KeyboardView, didTapLetter text: String)
    /// 字母键下滑/上划触发副标符号
    func keyboardView(_ view: KeyboardView, didSwipeSymbol symbol: String)
    /// 字母层底行标点键（, / .）点按
    func keyboardView(_ view: KeyboardView, didTapPunctuation raw: String)
    /// 长按候选气泡选中文字上屏（字母候选或句号 8×2 符号面板）
    func keyboardView(_ view: KeyboardView, didSelectPopupText text: String, directCommit: Bool)
    /// 长按逗号菜单选中某项
    func keyboardView(_ view: KeyboardView, didSelectCommaMenu action: CommaMenuAction)
    /// 符号层 / 数字层 / 左侧符号条直接提交文本
    func keyboardView(_ view: KeyboardView, didCommitDirect text: String)

    /// 功能键点按与长按
    func keyboardViewDidTapShift(_ view: KeyboardView)
    func keyboardViewDidLongPressShift(_ view: KeyboardView)
    func keyboardViewDidTapBackspace(_ view: KeyboardView)
    func keyboardViewDidTapSpace(_ view: KeyboardView)
    func keyboardViewDidTapReturn(_ view: KeyboardView)
    func keyboardViewDidTapLangSwitch(_ view: KeyboardView)
    func keyboardViewDidTapGlobe(_ view: KeyboardView)

    /// 空格键 / 语言键长按选中输入模式或方案
    func keyboardView(_ view: KeyboardView, didSelectInputMode choice: InputModeChoice)
    /// 空格键左右滑动移动光标（delta 为 -1 或 +1）
    func keyboardView(_ view: KeyboardView, didMoveCursorBy delta: Int)

    /// 退格键左滑/右滑批量删字与上滑清空
    func keyboardViewDidBeginBackspaceSwipe(_ view: KeyboardView)
    func keyboardView(_ view: KeyboardView, didStepBackspaceSwipe delta: Int)
    func keyboardView(_ view: KeyboardView, didEndBackspaceSwipe cancelled: Bool, totalSteps: Int)
    func keyboardViewDidSwipeUpBackspaceToClearAll(_ view: KeyboardView)

    var returnKeyLabel: ReturnLabel { get }
    var returnKeyEnabled: Bool { get }
    var currentInputModeChoice: InputModeChoice { get }
}

enum ReturnLabel { case symbol(String), text(String) }

enum ShiftState { case off, once, locked }

/// 透传触摸的气泡覆盖层，可由 Controller 置于候选栏之上，避免顶排气泡被候选栏遮挡
final class KeyboardOverlayView: UIView {
    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        clipsToBounds = false
    }
    required init?(coder: NSCoder) { fatalError() }
}

/// 自己画全部按键并处理完整多点触控与手势状态机（对齐安卓版 Ifboard 交互）
final class KeyboardView: UIView {
    weak var delegate: KeyboardViewDelegate?

    var layer_: Layer = .letters {
        didSet {
            if layer_ == .letters && oldValue != .letters {
                shift = .off
            }
            relayout()
        }
    }
    var shift: ShiftState = .off { didSet { setNeedsDisplay() } }
    var showGlobe = false { didSet { relayout() } }
    var isDark = false {
        didSet {
            numberStrip.isDark = isDark
            setNeedsDisplay()
        }
    }
    var isAsciiMode = false { didSet { setNeedsDisplay() } }
    var swipeSymbolDirection: SwipeSymbolDirection = .down

    /// 承载放大气泡与长按候选气泡的图层；默认在 KeyboardView 内，也可由 VC 移到候选栏上方
    let overlayView = KeyboardOverlayView()

    private var keys: [Key] = []
    private let callout = CalloutView()
    private let popupView = PopupCandidatesView()
    private let numberStrip = NumberStripView()

    // 手势常量（与安卓 BaseKeyboard / CustomGestureView / KeyboardWindow 对齐）
    private static let longPressDelay: TimeInterval = 0.30
    private static let repeatInterval: TimeInterval = 0.055
    private static let swipeSymbolThreshold: CGFloat = 36
    private static let swipeSymbolRevertThreshold: CGFloat = 24
    private static let spaceCursorStep: CGFloat = 10
    private static let backspaceSwipeStep: CGFloat = 14
    private static let backspaceClearMinUp: CGFloat = 28
    private static let backspaceClearPreUp: CGFloat = 16
    private static let symbolSlideThreshold: CGFloat = 12
    private static let symbolHoldReturnDelay: TimeInterval = 0.45

    private enum PopupContext {
        case letterItems([String])
        case periodGrid([String])
        case commaMenu([CommaMenuAction])
        case inputModePicker([InputModeChoice])
    }

    private enum TouchMode {
        case normal
        case swipeSymbol(String)
        case popupActive(PopupContext)
        case longPressConsumed
        case repeating
        case spaceCursor
        case backspaceSwipeLeft
        case backspaceSwipeUp
        case symbolSlide
    }

    private final class TouchState {
        var keyIndex: Int
        let keyKind: KeyKind
        let keyFrame: CGRect
        let startPoint: CGPoint
        let startTime: TimeInterval
        var currentPoint: CGPoint
        var mode: TouchMode = .normal
        var longPressTimer: Timer?
        var repeatTimer: Timer?
        var swipeAccumX: CGFloat = 0
        var backspaceTotalSteps: Int = 0
        var backspaceSwipeStarted: Bool = false
        var symbolSlideMoved: Bool = false
        var symbolSlideChorded: Bool = false
        var symbolSlideHitIndex: Int? = nil

        init(keyIndex: Int, key: Key, point: CGPoint, time: TimeInterval) {
            self.keyIndex = keyIndex
            self.keyKind = key.kind
            self.keyFrame = key.frame
            self.startPoint = point
            self.currentPoint = point
            self.startTime = time
        }

        func invalidateTimers() {
            longPressTimer?.invalidate()
            longPressTimer = nil
            repeatTimer?.invalidate()
            repeatTimer = nil
        }
    }

    private var activeTouches: [UITouch: TouchState] = [:]
    private weak var symbolSlideTouch: UITouch?

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        contentMode = .redraw
        backgroundColor = .clear
        isOpaque = false

        numberStrip.isHidden = true
        numberStrip.onPressDown = { [weak self] in
            guard let self else { return }
            self.delegate?.keyboardViewDidPressDown(self, kind: .commit(""))
        }
        numberStrip.onSelectSymbol = { [weak self] symbol in
            guard let self else { return }
            self.delegate?.keyboardView(self, didCommitDirect: symbol)
        }
        addSubview(numberStrip)

        callout.isHidden = true
        popupView.isHidden = true
        overlayView.addSubview(callout)
        overlayView.addSubview(popupView)
        addSubview(overlayView)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        if overlayView.superview === self {
            overlayView.frame = bounds
        }
        relayout()
    }

    func relayout() {
        let top = KeyStyle.candidateBarHeight + KeyStyle.topInset
        keys = KeyboardLayout.keys(for: layer_, width: bounds.width, top: top, showGlobe: showGlobe)
        if layer_ == .numbers {
            numberStrip.frame = KeyboardLayout.numberStripFrame(width: bounds.width, top: top)
            if numberStrip.isHidden {
                numberStrip.resetScroll()
                numberStrip.isHidden = false
            }
        } else {
            numberStrip.isHidden = true
        }
        setNeedsDisplay()
    }

    func refreshReturnKey() { setNeedsDisplay() }

    /// 切出面板或键盘隐藏时取消一切进行中的触摸与气泡
    func cancelAllInteractions() {
        for (_, state) in activeTouches {
            state.invalidateTimers()
            if case .backspaceSwipeLeft = state.mode {
                delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
            }
        }
        activeTouches.removeAll()
        symbolSlideTouch = nil
        callout.isHidden = true
        popupView.dismiss()
        setNeedsDisplay()
    }

    // MARK: 绘制

    override func draw(_ rect: CGRect) {
        var pressedIndices = Set<Int>()
        for state in activeTouches.values {
            switch state.mode {
            case .symbolSlide:
                if let hit = state.symbolSlideHitIndex {
                    pressedIndices.insert(hit)
                }
            default:
                if state.keyIndex >= 0 && state.keyIndex < keys.count {
                    pressedIndices.insert(state.keyIndex)
                }
            }
        }

        for (i, key) in keys.enumerated() {
            let showPressed = pressedIndices.contains(i) && !showsCallout(key.kind)
            drawKey(key, pressed: showPressed)
        }

        // 按住 ?123 滑动选符号时的连线提示（对齐安卓 SlideFrame）
        if let slideTouch = symbolSlideTouch,
           let state = activeTouches[slideTouch],
           state.symbolSlideMoved {
            let path = UIBezierPath()
            path.move(to: state.startPoint)
            path.addLine(to: state.currentPoint)
            path.lineWidth = 4.5
            path.lineCapStyle = .round
            UIColor.systemBlue.withAlphaComponent(0.55).setStroke()
            path.stroke()
        }
    }

    private func showsCallout(_ kind: KeyKind) -> Bool {
        guard layer_ != .numbers else { return false }
        switch kind {
        case .letter, .punct, .commit: return true
        default: return false
        }
    }

    private func drawKey(_ key: Key, pressed: Bool) {
        let r = key.frame
        KeyStyle.keyFill(isDark, pressed: pressed).setFill()
        UIBezierPath(roundedRect: r, cornerRadius: KeyStyle.cornerRadius).fill()

        let fg = KeyStyle.text(isDark)
        switch key.kind {
        case .letter(let ch, _):
            let text = displayLetter(ch)
            if let hint = key.cornerHint {
                // 对齐安卓 AltTextKeyView：第 1 行右上角显示小数字提示，字母略下移防碰撞
                drawText(text, in: r, font: KeyStyle.letterFont, color: fg, yOffset: 1.5)
                let hintFont = UIFont.systemFont(ofSize: 10, weight: .regular)
                let hintAttrs: [NSAttributedString.Key: Any] = [
                    .font: hintFont,
                    .foregroundColor: fg.withAlphaComponent(0.48),
                ]
                let hintSize = (hint as NSString).size(withAttributes: hintAttrs)
                let hp = CGPoint(x: r.maxX - hintSize.width - 4, y: r.minY + 2)
                (hint as NSString).draw(at: hp, withAttributes: hintAttrs)
            } else {
                drawText(text, in: r, font: KeyStyle.letterFont, color: fg, yOffset: -1.5)
            }

        case .punct(let raw, let isComma):
            let displayed = KeyboardPresets.displayPunctuation(raw, isAsciiMode: isAsciiMode)
            if isComma {
                // 对齐安卓 CommaKey：上方极小笑脸提示（表示长按含表情菜单），下方主标点
                let cfg = UIImage.SymbolConfiguration(pointSize: 9.5, weight: .regular)
                if let img = UIImage(systemName: "face.smiling", withConfiguration: cfg)?
                    .withTintColor(fg.withAlphaComponent(0.45), renderingMode: .alwaysOriginal) {
                    img.draw(at: CGPoint(x: r.midX - img.size.width / 2, y: r.minY + 4))
                }
                drawText(displayed, in: r, font: KeyStyle.letterFont, color: fg, yOffset: 3.5)
            } else {
                drawText(displayed, in: r, font: KeyStyle.letterFont, color: fg, yOffset: -1.0)
            }

        case .commit(let sym):
            let font: UIFont = (sym.count >= 2) ? KeyStyle.functionFont : KeyStyle.letterFont
            drawText(sym, in: r, font: font, color: fg, yOffset: font == KeyStyle.letterFont ? -1.0 : 0)

        case .space:
            // 保持 Apple 原生键盘外观：空格键留白
            break

        case .miniSpace:
            drawSymbol("space", in: r, color: fg, pointSize: 17)

        case .ret:
            let dimmed = delegate?.returnKeyEnabled == false
            let color = dimmed ? fg.withAlphaComponent(0.35) : fg
            switch delegate?.returnKeyLabel ?? .symbol("return.left") {
            case .symbol(let name): drawSymbol(name, in: r, color: color)
            case .text(let t): drawText(t, in: r, font: KeyStyle.functionFont, color: color)
            }

        case .layer(_, let label, let isDigitGrid):
            if isDigitGrid {
                drawDigitGridIcon(in: r, color: fg)
            } else {
                drawText(label, in: r, font: KeyStyle.functionFont, color: fg)
            }

        case .shift:
            let name = shift == .locked ? "capslock.fill" : shift == .once ? "shift.fill" : "shift"
            drawSymbol(name, in: r, color: fg)

        case .backspace:
            drawSymbol(pressed ? "delete.left.fill" : "delete.left", in: r, color: fg)

        case .langSwitch:
            drawText(isAsciiMode ? "英" : "中", in: r, font: KeyStyle.functionFont, color: fg)

        case .globe:
            drawSymbol("globe", in: r, color: fg)
        }
    }

    /// 绘制 Gboard 风格的 2×2 "1 2 / 3 4" 紧凑图标
    private func drawDigitGridIcon(in r: CGRect, color: UIColor) {
        let font = UIFont.systemFont(ofSize: 11.5, weight: .medium)
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        let cellW: CGFloat = 10
        let cellH: CGFloat = 12
        let digits = ["1", "2", "3", "4"]
        let startX = r.midX - cellW
        let startY = r.midY - cellH
        for (i, d) in digits.enumerated() {
            let col = CGFloat(i % 2)
            let row = CGFloat(i / 2)
            let size = (d as NSString).size(withAttributes: attrs)
            let cx = startX + (col + 0.5) * cellW
            let cy = startY + (row + 0.5) * cellH
            (d as NSString).draw(at: CGPoint(x: cx - size.width / 2, y: cy - size.height / 2), withAttributes: attrs)
        }
    }

    func displayLetter(_ c: String) -> String {
        shift == .off ? c.lowercased() : c.uppercased()
    }

    private func drawText(_ s: String, in r: CGRect, font: UIFont, color: UIColor, yOffset: CGFloat = 0) {
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        var drawFont = font
        var size = (s as NSString).size(withAttributes: attrs)
        if size.width > r.width - 4 {
            let scale = max(0.65, (r.width - 4) / size.width)
            drawFont = UIFont.systemFont(ofSize: font.pointSize * scale, weight: .regular)
            let scaledAttrs: [NSAttributedString.Key: Any] = [.font: drawFont, .foregroundColor: color]
            size = (s as NSString).size(withAttributes: scaledAttrs)
            let p = CGPoint(x: r.midX - size.width / 2, y: r.midY - size.height / 2 + yOffset)
            (s as NSString).draw(at: p, withAttributes: scaledAttrs)
            return
        }
        let p = CGPoint(x: r.midX - size.width / 2, y: r.midY - size.height / 2 + yOffset)
        (s as NSString).draw(at: p, withAttributes: attrs)
    }

    private func drawSymbol(_ name: String, in r: CGRect, color: UIColor, pointSize: CGFloat = 20) {
        let cfg = UIImage.SymbolConfiguration(pointSize: pointSize, weight: .regular)
        guard let img = UIImage(systemName: name, withConfiguration: cfg)?
            .withTintColor(color, renderingMode: .alwaysOriginal) else { return }
        img.draw(at: CGPoint(x: r.midX - img.size.width / 2, y: r.midY - img.size.height / 2))
    }

    // MARK: 命中检测

    private func keyIndex(at p: CGPoint, strict: Bool = false) -> Int? {
        guard p.y > KeyStyle.candidateBarHeight else { return nil }
        if layer_ == .numbers && !numberStrip.isHidden && numberStrip.frame.contains(p) {
            return nil
        }
        if let i = keys.firstIndex(where: { $0.frame.insetBy(dx: -KeyStyle.keyGap / 2, dy: -KeyStyle.rowGap / 2).contains(p) }) {
            return i
        }
        if strict { return nil }
        return keys.indices.min(by: { distSquared(keys[$0].frame, p) < distSquared(keys[$1].frame, p) })
    }

    private func distSquared(_ r: CGRect, _ p: CGPoint) -> CGFloat {
        let dx = max(r.minX - p.x, 0, p.x - r.maxX)
        let dy = max(r.minY - p.y, 0, p.y - r.maxY)
        return dx * dx + dy * dy
    }

    private func isFastTypable(_ kind: KeyKind) -> Bool {
        switch kind {
        case .letter, .punct, .commit: return true
        default: return false
        }
    }

    // MARK: 触摸处理

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            let p = touch.location(in: self)

            // 处于 ?123 按住状态下的双手和弦：如果主手指尚未滑动，允许第二根手指正常点按符号层按键
            if let slideTouch = symbolSlideTouch, let slideState = activeTouches[slideTouch] {
                if slideState.symbolSlideMoved {
                    // 单指已经在滑动选符号，忽略多余手指防止冲突
                    continue
                }
                slideState.symbolSlideChorded = true
            } else {
                // 快速连打：新手指按下时，先提交其他尚处于普通态的字符键
                for (otherTouch, otherState) in Array(activeTouches) {
                    if case .normal = otherState.mode, isFastTypable(otherState.keyKind) {
                        commitNormal(otherState)
                        otherState.invalidateTimers()
                        activeTouches[otherTouch] = nil
                    }
                }
            }

            guard let idx = keyIndex(at: p) else { continue }
            let key = keys[idx]
            delegate?.keyboardViewDidPressDown(self, kind: key.kind)

            // 在字母层按下 ?123：立即切到 ?123 符号层，进入 Slide/Chord 状态（对齐安卓 SlideFrame）
            if layer_ == .letters, case .layer(.symbols1, _, _) = key.kind {
                let state = TouchState(keyIndex: idx, key: key, point: p, time: touch.timestamp)
                state.mode = .symbolSlide
                activeTouches[touch] = state
                symbolSlideTouch = touch
                layer_ = .symbols1
                continue
            }

            let state = TouchState(keyIndex: idx, key: key, point: p, time: touch.timestamp)
            activeTouches[touch] = state
            beginKeyInteraction(touch: touch, state: state)
        }
        setNeedsDisplay()
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            guard let state = activeTouches[touch] else { continue }
            let p = touch.location(in: self)
            let prev = state.currentPoint
            state.currentPoint = p

            switch state.mode {
            case .symbolSlide:
                handleSymbolSlideMove(state, point: p)

            case .popupActive:
                let (_, changed) = popupView.updateSelection(at: p)
                if changed {
                    delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                }

            case .longPressConsumed, .repeating:
                break

            case .spaceCursor:
                handleSpaceCursorMove(state, deltaX: p.x - prev.x)

            case .backspaceSwipeLeft:
                handleBackspaceSwipeMove(state, point: p, deltaX: p.x - prev.x)

            case .backspaceSwipeUp:
                // 保持跟踪，松手时按整体方向决定是否清空
                break

            case .normal, .swipeSymbol:
                handleNormalMove(touch: touch, state: state, point: p, prevPoint: prev)
            }
        }
        setNeedsDisplay()
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            guard let state = activeTouches.removeValue(forKey: touch) else { continue }
            state.invalidateTimers()
            let p = touch.location(in: self)
            state.currentPoint = p

            switch state.mode {
            case .symbolSlide:
                // 若按住 ?123 的手指先于和弦手指松开，先把和弦手指正在按的符号提交掉再切回字母层
                for (otherTouch, otherState) in Array(activeTouches) where otherTouch !== touch {
                    if case .normal = otherState.mode, isFastTypable(otherState.keyKind) {
                        commitNormal(otherState)
                        otherState.invalidateTimers()
                        activeTouches[otherTouch] = nil
                    }
                }
                finishSymbolSlide(state, released: true, endTimestamp: touch.timestamp)
                symbolSlideTouch = nil

            case .popupActive(let ctx):
                let chosen = popupView.selectedIndex
                popupView.dismiss()
                if let idx = chosen {
                    commitPopupSelection(context: ctx, index: idx)
                }

            case .swipeSymbol(let sym):
                callout.isHidden = true
                delegate?.keyboardView(self, didSwipeSymbol: sym)

            case .longPressConsumed, .repeating, .spaceCursor:
                callout.isHidden = true

            case .backspaceSwipeLeft:
                delegate?.keyboardView(self, didEndBackspaceSwipe: false, totalSteps: state.backspaceTotalSteps)

            case .backspaceSwipeUp:
                if isBackspaceClearSwipe(start: state.startPoint, current: p, minUp: Self.backspaceClearMinUp) {
                    delegate?.keyboardViewDidSwipeUpBackspaceToClearAll(self)
                } else if state.backspaceSwipeStarted {
                    delegate?.keyboardView(self, didEndBackspaceSwipe: false, totalSteps: state.backspaceTotalSteps)
                }

            case .normal:
                callout.isHidden = true
                // 检查手指是否滑离按键过远（避免误触；字母与标点键锁定本键）
                let expanded = state.keyFrame.insetBy(dx: -24, dy: -24)
                if expanded.contains(p) || !isFastTypable(state.keyKind) {
                    commitNormal(state)
                }
            }
        }

        if activeTouches.isEmpty {
            callout.isHidden = true
            popupView.dismiss()
        }
        setNeedsDisplay()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            guard let state = activeTouches.removeValue(forKey: touch) else { continue }
            state.invalidateTimers()
            switch state.mode {
            case .symbolSlide:
                finishSymbolSlide(state, released: false, endTimestamp: touch.timestamp)
                symbolSlideTouch = nil
            case .popupActive:
                popupView.dismiss()
            case .backspaceSwipeLeft:
                delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
            case .backspaceSwipeUp:
                if state.backspaceSwipeStarted {
                    delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
                }
            default:
                break
            }
        }
        if activeTouches.isEmpty {
            callout.isHidden = true
            popupView.dismiss()
        }
        setNeedsDisplay()
    }

    // MARK: 各按键按下与移动逻辑

    private func beginKeyInteraction(touch: UITouch, state: TouchState) {
        switch state.keyKind {
        case .letter(let ch, _):
            showCallout(text: displayLetter(ch), frame: state.keyFrame)
            scheduleLongPress(touch: touch, state: state) { [weak self] in
                guard let self else { return }
                let items = KeyboardPresets.letterLongPressItems(for: ch)
                let content = items.map { PopupCandidatesView.ItemContent.text($0) }
                    self.activatePopup(
                        state: state,
                        context: .letterItems(items),
                        items: content,
                        columns: nil,
                        initialFocus: 0,
                        minCellWidth: 40
                    )
            }

        case .punct(let raw, let isComma):
            showCallout(text: KeyboardPresets.displayPunctuation(raw, isAsciiMode: isAsciiMode), frame: state.keyFrame)
            if isComma {
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    guard let self else { return }
                    // 对齐安卓 CommaKey：左剪贴板 / 中表情（默认聚焦）/ 右设置
                    let actions: [CommaMenuAction] = [.clipboard, .emoji, .settings]
                    let items: [PopupCandidatesView.ItemContent] = [
                        .symbol("doc.on.clipboard"),
                        .symbol("face.smiling"),
                        .symbol("gearshape"),
                    ]
                    self.activatePopup(
                        state: state,
                        context: .commaMenu(actions),
                        items: items,
                        columns: 3,
                        initialFocus: 1,
                        minCellWidth: 46
                    )
                }
            } else {
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    guard let self else { return }
                    let keys = KeyboardPresets.periodGridKeys
                    let labels = keys.map {
                        PopupCandidatesView.ItemContent.text(
                            KeyboardPresets.displayPunctuation($0, isAsciiMode: self.isAsciiMode)
                        )
                    }
                    self.activatePopup(
                        state: state,
                        context: .periodGrid(keys),
                        items: labels,
                        columns: KeyboardPresets.periodGridColumns,
                        initialFocus: KeyboardPresets.periodGridInitialFocus,
                        minCellWidth: 42
                    )
                }
            }

        case .commit(let sym):
            if showsCallout(state.keyKind) {
                showCallout(text: sym, frame: state.keyFrame)
            }

        case .shift:
            scheduleLongPress(touch: touch, state: state) { [weak self] in
                guard let self else { return }
                state.mode = .longPressConsumed
                self.delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                self.delegate?.keyboardViewDidLongPressShift(self)
            }

        case .backspace:
            scheduleBackspaceRepeat(touch: touch, state: state)

        case .space, .langSwitch, .globe:
            scheduleLongPress(touch: touch, state: state) { [weak self] in
                guard let self else { return }
                let choices = InputModeChoice.allCases
                let current = self.delegate?.currentInputModeChoice ?? .rimeIce
                let focusIdx = choices.firstIndex(of: current) ?? 0
                let items = choices.map { PopupCandidatesView.ItemContent.text($0.title) }
                self.activatePopup(
                    state: state,
                    context: .inputModePicker(choices),
                    items: items,
                    columns: choices.count,
                    initialFocus: focusIdx,
                    minCellWidth: 58
                )
            }

        default:
            break
        }
    }

    private func handleNormalMove(touch: UITouch, state: TouchState, point p: CGPoint, prevPoint prev: CGPoint) {
        let dx = p.x - state.startPoint.x
        let dy = p.y - state.startPoint.y

        switch state.keyKind {
        case .letter(let ch, let swipe):
            if swipeSymbolDirection != .disabled {
                let isTrigger: Bool
                let isRevert: Bool
                switch swipeSymbolDirection {
                case .down:
                    isTrigger = dy >= Self.swipeSymbolThreshold && dy > abs(dx) * 1.05
                    isRevert = dy < Self.swipeSymbolRevertThreshold
                case .up:
                    isTrigger = -dy >= Self.swipeSymbolThreshold && -dy > abs(dx) * 1.05
                    isRevert = -dy < Self.swipeSymbolRevertThreshold
                case .disabled:
                    isTrigger = false
                    isRevert = true
                }

                if isTrigger {
                    if case .normal = state.mode {
                        state.invalidateTimers()
                        state.mode = .swipeSymbol(swipe)
                        delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                    }
                    callout.updateText(KeyboardPresets.displayPunctuation(swipe, isAsciiMode: isAsciiMode))
                    return
                } else if case .swipeSymbol = state.mode, isRevert {
                    state.mode = .normal
                    callout.updateText(displayLetter(ch))
                    return
                }
            }

            // 手指明显移动则取消长按（防止滑动过程中误弹长按气泡）
            if hypot(dx, dy) > 14 {
                state.longPressTimer?.invalidate()
                state.longPressTimer = nil
            }

        case .space:
            // 左右滑动移动光标（每 10pt 一步，对齐安卓 spaceSwipeMoveCursor）
            state.swipeAccumX += (p.x - prev.x)
            if abs(dx) >= Self.spaceCursorStep && abs(dx) > abs(dy) * 0.8 {
                state.invalidateTimers()
                state.mode = .spaceCursor
                drainSpaceCursorSteps(state)
            } else if hypot(dx, dy) > 14 {
                state.longPressTimer?.invalidate()
                state.longPressTimer = nil
            }

        case .backspace:
            handleBackspaceSwipeMove(state, point: p, deltaX: p.x - prev.x)

        case .commit:
            // 符号层滑到邻近符号键时跟随切换预览（保持原生手感；数字层不弹气泡）
            if layer_ != .numbers, let newIdx = keyIndex(at: p, strict: true), newIdx != state.keyIndex {
                if case .commit(let sym) = keys[newIdx].kind {
                    state.keyIndex = newIdx
                    showCallout(text: sym, frame: keys[newIdx].frame)
                }
            }

        default:
            if hypot(dx, dy) > 16 {
                state.longPressTimer?.invalidate()
                state.longPressTimer = nil
            }
        }
    }

    private func handleSpaceCursorMove(_ state: TouchState, deltaX: CGFloat) {
        state.swipeAccumX += deltaX
        drainSpaceCursorSteps(state)
    }

    private func drainSpaceCursorSteps(_ state: TouchState) {
        let step = Self.spaceCursorStep
        while abs(state.swipeAccumX) >= step {
            let dir = state.swipeAccumX > 0 ? 1 : -1
            state.swipeAccumX -= CGFloat(dir) * step
            delegate?.keyboardView(self, didMoveCursorBy: dir)
            delegate?.keyboardViewDidTriggerSelectionHaptic(self)
        }
    }

    private func isBackspaceClearSwipe(start: CGPoint, current: CGPoint, minUp: CGFloat) -> Bool {
        let up = start.y - current.y
        return up >= minUp && up > abs(current.x - start.x) * 1.2
    }

    private func handleBackspaceSwipeMove(_ state: TouchState, point p: CGPoint, deltaX: CGFloat) {
        // 优先判断是否在明显向上滑（清空输入框）
        if isBackspaceClearSwipe(start: state.startPoint, current: p, minUp: Self.backspaceClearPreUp) {
            state.invalidateTimers()
            state.mode = .backspaceSwipeUp
            return
        }

        state.swipeAccumX += deltaX
        let step = Self.backspaceSwipeStep
        if abs(state.swipeAccumX) >= step {
            if !state.backspaceSwipeStarted {
                // 首次向左滑才启动退格滑删（向右滑不触发）
                if state.swipeAccumX > 0 {
                    state.swipeAccumX = 0
                    return
                }
                state.invalidateTimers()
                state.backspaceSwipeStarted = true
                state.mode = .backspaceSwipeLeft
                delegate?.keyboardViewDidBeginBackspaceSwipe(self)
            }
            while abs(state.swipeAccumX) >= step {
                let dir = state.swipeAccumX > 0 ? 1 : -1
                state.swipeAccumX -= CGFloat(dir) * step
                state.backspaceTotalSteps += dir
                delegate?.keyboardView(self, didStepBackspaceSwipe: dir)
                delegate?.keyboardViewDidTriggerSelectionHaptic(self)
            }
        }
    }

    private func handleSymbolSlideMove(_ state: TouchState, point p: CGPoint) {
        guard !state.symbolSlideChorded else { return }
        if !state.symbolSlideMoved {
            let dist = hypot(p.x - state.startPoint.x, p.y - state.startPoint.y)
            if dist > Self.symbolSlideThreshold {
                state.symbolSlideMoved = true
            }
        }
        guard state.symbolSlideMoved else { return }

        if let hitIdx = keyIndex(at: p, strict: true), case .commit(let sym) = keys[hitIdx].kind {
            if state.symbolSlideHitIndex != hitIdx {
                state.symbolSlideHitIndex = hitIdx
                showCallout(text: sym, frame: keys[hitIdx].frame)
            }
        } else {
            state.symbolSlideHitIndex = nil
            callout.isHidden = true
        }
    }

    private func finishSymbolSlide(_ state: TouchState, released: Bool, endTimestamp: TimeInterval) {
        callout.isHidden = true
        if state.symbolSlideMoved {
            if released, let hitIdx = state.symbolSlideHitIndex,
               hitIdx >= 0, hitIdx < keys.count,
               case .commit(let sym) = keys[hitIdx].kind {
                delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                delegate?.keyboardView(self, didCommitDirect: sym)
            }
            layer_ = .letters
        } else if released {
            let heldDuration = endTimestamp - state.startTime
            if state.symbolSlideChorded || heldDuration > Self.symbolHoldReturnDelay {
                layer_ = .letters
            }
        }
    }

    // MARK: 计时器与气泡激活

    private func scheduleLongPress(touch: UITouch, state: TouchState, action: @escaping () -> Void) {
        state.longPressTimer?.invalidate()
        state.longPressTimer = Timer.scheduledTimer(withTimeInterval: Self.longPressDelay, repeats: false) { [weak self] _ in
            guard let self, self.activeTouches[touch] === state else { return }
            guard case .normal = state.mode else { return }
            action()
            self.setNeedsDisplay()
        }
    }

    private func scheduleBackspaceRepeat(touch: UITouch, state: TouchState) {
        state.repeatTimer?.invalidate()
        state.repeatTimer = Timer.scheduledTimer(withTimeInterval: Self.longPressDelay, repeats: false) { [weak self] _ in
            guard let self, self.activeTouches[touch] === state else { return }
            guard case .normal = state.mode else { return }
            state.mode = .repeating
            self.delegate?.keyboardViewDidTapBackspace(self)
            state.repeatTimer = Timer.scheduledTimer(withTimeInterval: Self.repeatInterval, repeats: true) { [weak self] _ in
                guard let self, self.activeTouches[touch] === state else { return }
                self.delegate?.keyboardViewDidTapBackspace(self)
            }
        }
    }

    private func activatePopup(
        state: TouchState,
        context: PopupContext,
        items: [PopupCandidatesView.ItemContent],
        columns: Int?,
        initialFocus: Int,
        minCellWidth: CGFloat
    ) {
        callout.isHidden = true
        state.mode = .popupActive(context)
        delegate?.keyboardViewDidTriggerSelectionHaptic(self)
        popupView.show(
            items: items,
            columns: columns,
            initialFocus: initialFocus,
            minCellWidth: minCellWidth,
            triggerFrame: state.keyFrame,
            dark: isDark,
            in: bounds
        )
    }

    private func showCallout(text: String, frame: CGRect) {
        callout.show(text: text, keyFrame: frame, dark: isDark, in: bounds)
    }

    // MARK: 提交动作

    private func commitNormal(_ state: TouchState) {
        // 符号层滑切换了按键时取最新 keyIndex
        let effectiveKind: KeyKind
        if state.keyIndex >= 0 && state.keyIndex < keys.count {
            effectiveKind = keys[state.keyIndex].kind
        } else {
            effectiveKind = state.keyKind
        }

        switch effectiveKind {
        case .letter(let ch, _):
            delegate?.keyboardView(self, didTapLetter: displayLetter(ch))
        case .punct(let raw, _):
            delegate?.keyboardView(self, didTapPunctuation: raw)
        case .commit(let sym):
            delegate?.keyboardView(self, didCommitDirect: sym)
        case .shift:
            delegate?.keyboardViewDidTapShift(self)
        case .backspace:
            delegate?.keyboardViewDidTapBackspace(self)
        case .layer(let target, _, _):
            layer_ = target
        case .langSwitch:
            delegate?.keyboardViewDidTapLangSwitch(self)
        case .globe:
            delegate?.keyboardViewDidTapGlobe(self)
        case .space, .miniSpace:
            delegate?.keyboardViewDidTapSpace(self)
        case .ret:
            delegate?.keyboardViewDidTapReturn(self)
        }
    }

    private func commitPopupSelection(context: PopupContext, index: Int) {
        switch context {
        case .letterItems(let items):
            guard index >= 0, index < items.count else { return }
            delegate?.keyboardView(self, didSelectPopupText: items[index], directCommit: false)

        case .periodGrid(let items):
            guard index >= 0, index < items.count else { return }
            let raw = items[index]
            // 多字符颜文字与 "……" 直接上屏；单字符标点交 Rime 转换（对齐安卓 PopupKeyboardUi.onTrigger）
            let direct = raw.count > 1
            delegate?.keyboardView(self, didSelectPopupText: raw, directCommit: direct)

        case .commaMenu(let actions):
            guard index >= 0, index < actions.count else { return }
            delegate?.keyboardView(self, didSelectCommaMenu: actions[index])

        case .inputModePicker(let choices):
            guard index >= 0, index < choices.count else { return }
            delegate?.keyboardView(self, didSelectInputMode: choices[index])
        }
    }
}
