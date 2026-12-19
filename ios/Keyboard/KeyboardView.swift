import UIKit

protocol KeyboardViewDelegate: AnyObject {
    /// 任意按键按下时触发（用于触感反馈与按键音）
    func keyboardViewDidPressDown(_ view: KeyboardView, kind: KeyKind)
    /// 正常点按抬手时触发（用于可选的松手二次轻振 hapticOnKeyUp）
    func keyboardViewDidReleaseKey(_ view: KeyboardView)
    /// 长按弹窗出现、选项变化等辅助触感反馈
    func keyboardViewDidTriggerSelectionHaptic(_ view: KeyboardView)
    /// 长按退格连删、空格滑移光标、退格左滑删字时每步的重复触感反馈（对齐 haptic_on_repeat）
    func keyboardViewDidTriggerRepeatHaptic(_ view: KeyboardView)

    /// 字母层点按字母（已按当前 Shift 状态转大小写，附带按下坐标与当前几何用于邻键纠错）
    func keyboardView(_ view: KeyboardView, didTapLetter text: String, rawPoint: CGPoint, geometry: GlideTyping.Geometry?)
    /// 滑行输入实时预览（45ms 节流，后台解码）
    func keyboardView(_ view: KeyboardView, didProgressGlide xy: [Float], count: Int, geometry: GlideTyping.Geometry)
    /// 滑行输入结束（抬手提交，后台解码）
    func keyboardView(_ view: KeyboardView, didFinishGlide xy: [Float], count: Int, geometry: GlideTyping.Geometry)
    /// 滑行输入取消或结束时清理实时预览
    func keyboardViewDidCancelGlide(_ view: KeyboardView)
    /// 字母键下滑/上划触发副标符号
    func keyboardView(_ view: KeyboardView, didSwipeSymbol symbol: String)
    /// 字母键下滑/上划触发自定义动作（命令或自定义文字）
    func keyboardView(_ view: KeyboardView, didTriggerKeySwipe binding: KeySwipeBinding)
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
    func keyboardViewDidTapEmoji(_ view: KeyboardView)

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
    var lastDoublePinyinSchema: RimeSchema { get }
}

enum ReturnLabel: Equatable {
    case icon(MaterialIcon)
    case text(String)
}

enum ShiftState { case off, once, locked }

/// 透传触摸的气泡与磨砂遮罩覆盖层，由 Controller 置于候选栏之上，避免顶排气泡被候选栏遮挡
final class KeyboardOverlayView: UIView {
    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        clipsToBounds = false
    }
    required init?(coder: NSCoder) { fatalError() }
}

/// 自己画全部按键（外观对齐安卓版 Ifboard）并处理完整多点触控与手势状态机
final class KeyboardView: UIView {
    weak var delegate: KeyboardViewDelegate?
    /// 长按弹窗展开时要进行磨砂快照的来源视图（通常由 Controller 设为根视图以同时磨砂候选栏与按键区）
    weak var frostSourceView: UIView?

    var layer_: Layer = .letters {
        didSet {
            if layer_ == .letters && oldValue != .letters {
                shift = .off
            }
            if layer_ != oldValue {
                ripples.removeAll()
            }
            relayout()
        }
    }
    var shift: ShiftState = .off {
        didSet {
            guard oldValue != shift else { return }
            invalidateStaticKeys()
        }
    }
    private var autoCapped: Bool = false
    var showGlobe = false {
        didSet {
            guard oldValue != showGlobe else { return }
            relayout()
        }
    }
    var showLangSwitchKey = true {
        didSet {
            guard oldValue != showLangSwitchKey else { return }
            relayout()
        }
    }
    var isDark = false {
        didSet {
            guard oldValue != isDark else { return }
            numberStrip.isDark = isDark
            glideTrailLayer.applyTheme(KeyStyle.theme(isDark))
            invalidateStaticKeys()
        }
    }

    func refreshTheme() {
        numberStrip.isDark = isDark
        numberStrip.applyTheme()
        glideTrailLayer.applyTheme(KeyStyle.theme(isDark))
        invalidateStaticKeys()
    }
    var isAsciiMode = false {
        didSet {
            guard oldValue != isAsciiMode else { return }
            let oldLayout = oldValue ? englishLayout : .qwerty
            let newLayout = effectiveLetterLayout
            let oldSemi = !oldValue && activeSchema.usesSemicolonInAlphabet
            let newSemi = usesSemicolonOnL
            if oldLayout != newLayout || oldSemi != newSemi {
                relayout()
            } else {
                invalidateStaticKeys()
            }
        }
    }
    var activeSchema: RimeSchema = .rimeIce {
        didSet {
            guard oldValue != activeSchema else { return }
            let oldSemi = !isAsciiMode && oldValue.usesSemicolonInAlphabet
            let newSemi = usesSemicolonOnL
            if oldSemi != newSemi {
                relayout()
            } else {
                invalidateStaticKeys()
            }
        }
    }
    var englishLayout: EnglishLayout = .qwerty {
        didSet {
            guard oldValue != englishLayout else { return }
            if isAsciiMode && layer_ == .letters {
                relayout()
            }
        }
    }
    var effectiveLetterLayout: EnglishLayout {
        isAsciiMode ? englishLayout : .qwerty
    }
    private var usesSemicolonOnL: Bool {
        !isAsciiMode && activeSchema.usesSemicolonInAlphabet
    }
    var keySwipeEnabled: Bool = false {
        didSet {
            guard oldValue != keySwipeEnabled else { return }
            invalidateStaticKeys()
        }
    }
    var keySwipeBindings: [Character: KeySwipeBinding] = [:] {
        didSet {
            guard oldValue != keySwipeBindings else { return }
            if keySwipeEnabled {
                invalidateStaticKeys()
            }
        }
    }
    var layoutMetrics: KeyboardMetrics = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 100) {
        didSet {
            guard oldValue != layoutMetrics else { return }
            // 度量变化时视图尺寸通常也要跟着变（翻译栏开关、横竖屏）：推迟到下一次 layoutSubviews 拿到新尺寸后只排一次，
            // 避免先按旧尺寸画一遍整张键面再按新尺寸画第二遍
            metricsDirty = true
            setNeedsLayout()
        }
    }
    private var metricsDirty = false
    var punctuationPosition: PunctuationPosition = .topRight {
        didSet {
            guard oldValue != punctuationPosition else { return }
            invalidateStaticKeys()
        }
    }
    var keyCornerRadiusOverride: Int = 0 {
        didSet {
            guard oldValue != keyCornerRadiusOverride else { return }
            invalidateStaticKeys()
        }
    }
    var keyBorder: Bool = true {
        didSet {
            guard oldValue != keyBorder else { return }
            invalidateStaticKeys()
        }
    }
    var keyBorderStroke: Bool = false {
        didSet {
            guard oldValue != keyBorderStroke else { return }
            invalidateStaticKeys()
        }
    }
    var keyRippleEffect: Bool = true
    var swipeSymbolDirection: SwipeSymbolDirection = .down
    var keepLettersUppercase: Bool = false {
        didSet {
            guard oldValue != keepLettersUppercase else { return }
            invalidateStaticKeys()
        }
    }
    var popupOnKeyPress: Bool = true
    var longPressDelay: TimeInterval = 0.30
    var spaceSwipeMoveCursor: Bool = true
    var spaceLongPressBehavior: SpaceLongPressBehavior = .showPicker
    var expandKeypressArea: Bool = false
    var glideTypingEnabled: Bool = true
    var glideTypingAllowed: Bool = true
    var glideTypingTrail: Bool = true

    private func effectiveKeySwipeBinding(for letter: String) -> KeySwipeBinding? {
        guard keySwipeEnabled, let ch = letter.first else { return nil }
        return KeySwipeActions.effectiveBinding(for: ch, enabled: true, bindings: keySwipeBindings)
    }

    /// 对齐安卓 BaseKeyboard.swipeDirectionOf：即使关掉「滑动输入符号」，设了自定义下滑动作的键仍可向下滑触发
    private func effectiveSwipeDirection(for letter: String) -> SwipeSymbolDirection {
        if swipeSymbolDirection == .disabled && effectiveKeySwipeBinding(for: letter) != nil {
            return .down
        }
        return swipeSymbolDirection
    }

    /// 供英文句首自动大写使用（对齐安卓 TextKeyboard.setAutoCaps）
    func setAutoCaps(_ on: Bool) {
        if on && shift == .off {
            autoCapped = true
            shift = .once
        } else if !on && shift == .once && autoCapped {
            autoCapped = false
            shift = .off
        }
    }

    /// 手动改变 Shift 状态时清除自动大写标记
    func setManualShift(_ state: ShiftState) {
        autoCapped = false
        shift = state
    }

    /// 承载磨砂遮罩、浮动药丸预览气泡与长按弹窗的图层；默认在 KeyboardView 内，由 VC 移到候选栏上方
    let overlayView = KeyboardOverlayView()

    private var keys: [Key] = []
    private let staticKeysImageView = UIImageView()
    private let effectsOverlayView = KeyboardEffectsOverlayView()
    private let glideTrailLayer = GlideTrailLayer()
    private var cachedGlideGeometry: GlideTyping.Geometry?
    private var staticKeysDirty: Bool = true
    private var cachedStaticBounds: CGSize = .zero
    private var lastReturnLabel: ReturnLabel?
    private var lastReturnEnabled: Bool?
    private let scrimFrostView = PopupScrimFrostView()
    private let previewContainer = UIView()
    private lazy var previewPool = KeyPreviewPool(container: previewContainer)
    private let popupView = PopupCandidatesView()
    private let numberStrip = NumberStripView()

    // 按键水波纹（对齐安卓 KeyView RippleDrawable）与 ?123 滑选连线 140ms 淡出动画
    struct KeyRipple {
        let id: Int
        let keyFrame: CGRect
        let cornerRadius: CGFloat
        let center: CGPoint
        let startTime: CFTimeInterval
        var releaseTime: CFTimeInterval?
    }

    private var ripples: [KeyRipple] = []
    private var nextEffectId: Int = 1

    private var slideLineStart: CGPoint = .zero
    private var slideLineEnd: CGPoint = .zero
    private var slideLineActive: Bool = false
    private var slideLineFadeStart: CFTimeInterval? = nil
    private var slideLineAlpha: CGFloat = 0

    private var displayLink: CADisplayLink?

    // 手势常量（与安卓 BaseKeyboard / CustomGestureView / KeyboardWindow 对齐）
    private static let repeatInterval: TimeInterval = 0.055
    private static let swipeSymbolThreshold: CGFloat = 36
    private static let swipeSymbolRevertThreshold: CGFloat = 24
    private static let spaceCursorStep: CGFloat = 10
    private static let backspaceSwipeStep: CGFloat = 14
    private static let backspaceClearMinUp: CGFloat = 28
    private static let backspaceClearPreUp: CGFloat = 16
    private static let symbolSlideThreshold: CGFloat = 12
    private static let symbolHoldReturnDelay: TimeInterval = 0.45
    private static let slideLineFadeDuration: CFTimeInterval = 0.14
    private static let rippleExpandDuration: CFTimeInterval = 0.18
    private static let rippleFadeDuration: CFTimeInterval = 0.16
    private static let glideSlop: CGFloat = 8.0
    private static let glidePreviewInterval: CFTimeInterval = 0.045

    private enum GlideState {
        case idle
        case tracking
        case gliding
        case rejected
    }

    private var glideState: GlideState = .idle
    private weak var glideTouch: UITouch?
    private var glideStartKeyIndex: Int = -1
    private var glideStartKeyFrame: CGRect = .zero
    private var glideDownTime: CFTimeInterval = 0
    private var glideLeftStart: Bool = false
    private var glideXY: [Float] = []
    private var glideT: [CFTimeInterval] = []
    private var glideN: Int = 0
    private var glidePathLen: CGFloat = 0
    private var glideTrailActive: Bool = false
    private var lastGlidePreviewTime: CFTimeInterval = 0
    private var lastGlidePreviewN: Int = 0

    private enum PopupContext {
        case letterItems([String])
        case periodGrid([String])
        case commaMenu([CommaMenuAction])
        case inputModePicker([InputModeChoice])
    }

    private enum TouchMode {
        case normal
        case swipeSymbol(String)
        case swipeBinding(KeySwipeBinding)
        case popupActive(PopupContext)
        case longPressConsumed
        case repeating
        case spaceCursor
        case backspaceSwipeLeft
        case backspaceSwipeUp
        case symbolSlide
        case gliding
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
        let previewId: Int
        var rippleId: Int? = nil

        init(keyIndex: Int, key: Key, point: CGPoint, time: TimeInterval, previewId: Int) {
            self.keyIndex = keyIndex
            self.keyKind = key.kind
            self.keyFrame = key.frame
            self.startPoint = point
            self.currentPoint = point
            self.startTime = time
            self.previewId = previewId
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
        GboardFont.registerIfNeeded()
        isMultipleTouchEnabled = true
        backgroundColor = .clear
        isOpaque = false

        staticKeysImageView.isUserInteractionEnabled = false
        staticKeysImageView.backgroundColor = .clear
        staticKeysImageView.contentMode = .topLeft
        addSubview(staticKeysImageView)

        effectsOverlayView.isUserInteractionEnabled = false
        effectsOverlayView.backgroundColor = .clear
        effectsOverlayView.isOpaque = false
        addSubview(effectsOverlayView)

        glideTrailLayer.applyTheme(KeyStyle.theme(isDark))
        layer.addSublayer(glideTrailLayer)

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

        previewContainer.isUserInteractionEnabled = false
        previewContainer.backgroundColor = .clear
        previewContainer.clipsToBounds = false
        previewContainer.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        previewContainer.frame = overlayView.bounds

        overlayView.addSubview(scrimFrostView)
        overlayView.addSubview(previewContainer)
        overlayView.addSubview(popupView)
        addSubview(overlayView)
    }

    required init?(coder: NSCoder) { fatalError() }

    deinit {
        stopDisplayLink()
    }

    override func willMove(toWindow newWindow: UIWindow?) {
        super.willMove(toWindow: newWindow)
        if newWindow == nil {
            stopDisplayLink()
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        staticKeysImageView.frame = bounds
        effectsOverlayView.frame = bounds
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        glideTrailLayer.frame = bounds
        CATransaction.commit()
        if overlayView.superview === self {
            overlayView.frame = bounds
        }
        previewContainer.frame = overlayView.bounds
        // 只在尺寸真的变了时重排：气泡、数字条等子视图变化也会触发 layoutSubviews，
        // 以前每次都 relayout() → 整张静态键面重画（12 mini 上一次约 5~10 ms）。属性变化各自会直接调 relayout()。
        if bounds.size != lastLayoutSize || metricsDirty {
            lastLayoutSize = bounds.size
            relayout()
        }
    }
    private var lastLayoutSize: CGSize = .zero

    func relayout() {
        metricsDirty = false
        let top = layoutMetrics.candidateBarHeight + layoutMetrics.topInset
        keys = KeyboardLayout.keys(
            for: layer_,
            width: bounds.width,
            top: top,
            showGlobe: showGlobe,
            showLangSwitchKey: showLangSwitchKey,
            letterLayout: effectiveLetterLayout,
            useSemicolonOnL: usesSemicolonOnL,
            metrics: layoutMetrics
        )
        if layer_ == .numbers {
            numberStrip.frame = KeyboardLayout.numberStripFrame(
                width: bounds.width,
                top: top,
                metrics: layoutMetrics
            )
            if numberStrip.isHidden {
                numberStrip.isHidden = false
                numberStrip.layoutIfNeeded()
                numberStrip.resetScroll()
                numberStrip.flashScrollHint()
            }
        } else {
            numberStrip.isHidden = true
        }
        cachedGlideGeometry = nil
        invalidateStaticKeys()
    }

    /// 获取当前字母层的键位几何（26 键中心与中位键宽/键高，对齐安卓 BaseKeyboard.glideGeometry）
    func currentGlideGeometry() -> GlideTyping.Geometry? {
        if let cached = cachedGlideGeometry { return cached }
        guard layer_ == .letters else { return nil }
        var cx = [Float](repeating: 0, count: 26)
        var cy = [Float](repeating: 0, count: 26)
        var present = [Bool](repeating: false, count: 26)
        var ws: [Float] = []
        var hs: [Float] = []
        ws.reserveCapacity(26)
        hs.reserveCapacity(26)
        for key in keys {
            if case .letter(let ch, _) = key.kind,
               let ascii = ch.lowercased().utf8.first,
               ascii >= 97 && ascii <= 122,
               key.frame.width > 0 {
                let idx = Int(ascii - 97)
                cx[idx] = Float(key.frame.midX)
                cy[idx] = Float(key.frame.midY)
                present[idx] = true
                ws.append(Float(key.frame.width))
                hs.append(Float(key.frame.height))
            }
        }
        guard !ws.isEmpty else { return nil }
        ws.sort()
        hs.sort()
        let geom = GlideTyping.Geometry(
            cx: cx,
            cy: cy,
            present: present,
            keyW: ws[ws.count / 2],
            keyH: hs[hs.count / 2]
        )
        cachedGlideGeometry = geom
        return geom
    }

    func clearGlideGeometryCache() {
        cachedGlideGeometry?.clearCache()
    }

    /// 仅当回车键图标或可用态实际变化时重绘静态键面，避免每次打字无谓全键盘重绘
    func refreshReturnKey() {
        let label = delegate?.returnKeyLabel ?? .icon(.keyboardReturn)
        let enabled = delegate?.returnKeyEnabled ?? true
        if label == lastReturnLabel && enabled == lastReturnEnabled && !staticKeysDirty {
            return
        }
        lastReturnLabel = label
        lastReturnEnabled = enabled
        invalidateStaticKeys()
    }

    private func invalidateStaticKeys() {
        staticKeysDirty = true
        renderStaticKeysIfNeeded()
    }

    private func renderStaticKeysIfNeeded() {
        guard bounds.width > 0, bounds.height > 0 else { return }
        if !staticKeysDirty && cachedStaticBounds == bounds.size {
            return
        }
        staticKeysDirty = false
        cachedStaticBounds = bounds.size

        let sp = KeyboardPerfMonitor.shared.beginInterval("StaticKeyRender")
        let theme = KeyStyle.theme(isDark)
        lastReturnLabel = delegate?.returnKeyLabel ?? .icon(.keyboardReturn)
        lastReturnEnabled = delegate?.returnKeyEnabled ?? true

        let format = UIGraphicsImageRendererFormat()
        let scale = window?.screen.scale ?? traitCollection.displayScale
        format.scale = scale > 0 ? scale : 3.0
        format.opaque = false
        // 键面只有 sRGB 颜色：不用 P3 宽色域（16 位/通道），位图内存减半
        format.preferredRange = .standard
        let renderer = UIGraphicsImageRenderer(size: bounds.size, format: format)
        let image = renderer.image { _ in
            for key in keys {
                drawKey(key, theme: theme)
            }
        }
        staticKeysImageView.image = image
        KeyboardPerfMonitor.shared.endInterval("StaticKeyRender", sp)
    }

    private func syncEffectsOverlay() {
        let theme = KeyStyle.theme(isDark)
        effectsOverlayView.update(
            ripples: ripples,
            slideLineStart: slideLineStart,
            slideLineEnd: slideLineEnd,
            slideLineAlpha: slideLineAlpha,
            rippleExpandDuration: Self.rippleExpandDuration,
            rippleFadeDuration: Self.rippleFadeDuration,
            highlightColor: theme.keyPressHighlight,
            activeColor: theme.genericActiveBackground
        )
    }

    /// 切出面板或键盘隐藏时取消一切进行中的触摸、涟漪与气泡
    func cancelAllInteractions() {
        for (_, state) in activeTouches {
            state.invalidateTimers()
            if case .backspaceSwipeLeft = state.mode {
                delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
            }
        }
        activeTouches.removeAll()
        symbolSlideTouch = nil
        if glideState == .gliding {
            delegate?.keyboardViewDidCancelGlide(self)
        }
        glideState = .idle
        glideTouch = nil
        glideN = 0
        glideTrailActive = false
        glideTrailLayer.clear()
        slideLineActive = false
        slideLineFadeStart = nil
        slideLineAlpha = 0
        ripples.removeAll()
        stopDisplayLink()
        syncEffectsOverlay()
        previewPool.dismissAll()
        scrimFrostView.hide()
        popupView.dismiss(animated: false)
    }

    // MARK: 涟漪与滑选连线动画驱动

    private func allocEffectId() -> Int {
        let id = nextEffectId
        nextEffectId &+= 1
        if nextEffectId <= 0 { nextEffectId = 1 }
        return id
    }

    private func spawnRipple(for key: Key, at point: CGPoint) -> Int {
        guard keyRippleEffect else { return -1 }
        let id = allocEffectId()
        let corner = cornerRadius(for: key)
        let clamped = CGPoint(
            x: min(max(point.x, key.frame.minX), key.frame.maxX),
            y: min(max(point.y, key.frame.minY), key.frame.maxY)
        )
        ripples.append(
            KeyRipple(
                id: id,
                keyFrame: key.frame,
                cornerRadius: corner,
                center: clamped,
                startTime: CACurrentMediaTime(),
                releaseTime: nil
            )
        )
        if ripples.count > 12 {
            ripples.removeFirst(ripples.count - 12)
        }
        ensureDisplayLink()
        return id
    }

    private func releaseRipple(id: Int?) {
        guard let id, let idx = ripples.firstIndex(where: { $0.id == id }) else { return }
        if ripples[idx].releaseTime == nil {
            ripples[idx].releaseTime = CACurrentMediaTime()
            ensureDisplayLink()
        }
    }

    private func startSlideLineFade() {
        slideLineActive = false
        if slideLineAlpha > 0.01 {
            slideLineFadeStart = CACurrentMediaTime()
            ensureDisplayLink()
        } else {
            slideLineFadeStart = nil
            slideLineAlpha = 0
        }
    }

    private func ensureDisplayLink() {
        guard displayLink == nil else { return }
        let dl = CADisplayLink(target: self, selector: #selector(handleAnimationTick))
        dl.add(to: .main, forMode: .common)
        displayLink = dl
    }

    private func stopDisplayLink() {
        displayLink?.invalidate()
        displayLink = nil
    }

    @objc private func handleAnimationTick() {
        let now = CACurrentMediaTime()
        var needsMoreFrames = false

        // 清理已淡出完毕的按键涟漪
        ripples.removeAll { ripple in
            if let rel = ripple.releaseTime, (now - rel) >= Self.rippleFadeDuration {
                return true
            }
            return false
        }
        for ripple in ripples {
            if ripple.releaseTime != nil || (now - ripple.startTime) < Self.rippleExpandDuration {
                needsMoreFrames = true
                break
            }
        }

        // 更新 ?123 滑选连线 140ms 淡出
        if let fadeStart = slideLineFadeStart {
            let progress = (now - fadeStart) / Self.slideLineFadeDuration
            if progress >= 1.0 {
                slideLineAlpha = 0
                slideLineFadeStart = nil
            } else {
                slideLineAlpha = CGFloat(1.0 - progress)
                needsMoreFrames = true
            }
        }

        syncEffectsOverlay()

        // 独立更新滑行拖尾图层（CAShapeLayer GPU 合成，不触发 KeyboardView 重绘）
        if glideTrailActive {
            let stillVisible = glideTrailLayer.update(
                pointsXY: glideXY,
                timestamps: glideT,
                count: glideN,
                now: now,
                isGliding: glideState == .gliding
            )
            if stillVisible {
                needsMoreFrames = true
            } else if glideState != .gliding {
                glideTrailActive = false
            }
        }

        if !needsMoreFrames {
            stopDisplayLink()
        }
    }

    // MARK: 绘制（静态键面离屏缓存至 staticKeysImageView，动效由独立透明 effectsOverlayView 轻量绘制）

    private func cornerRadius(for key: Key) -> CGFloat {
        if key.isPill {
            return key.frame.height / 2
        }
        if keyCornerRadiusOverride > 0 {
            return min(CGFloat(keyCornerRadiusOverride), key.frame.height / 2)
        }
        return KeyStyle.keyCornerRadius(forWidth: bounds.width)
    }

    private func showsPreview(_ kind: KeyKind) -> Bool {
        guard popupOnKeyPress, layer_ != .numbers else { return false }
        switch kind {
        case .letter, .punct, .commit: return true
        default: return false
        }
    }

    /// 原生（无色）主题下，搜索 / 前往 / 发送 / 完成等动作型回车键用系统蓝（iOS 27 同屏实测：浅色 rgb(52,120,246)，深色 rgb(0,122,255)）；
    /// 普通换行、正在组字、输入框为空而回车不可用时保持中性色
    private func nativeActionReturnColor(dark: Bool) -> UIColor? {
        guard SharedSettings.shared.themeStyle == .nativeNeutral,
              delegate?.returnKeyEnabled != false,
              let label = delegate?.returnKeyLabel,
              label != .icon(.keyboardReturn) else { return nil }
        return dark ? UIColor(red: 0, green: 122 / 255, blue: 1, alpha: 1)
                    : UIColor(red: 52 / 255, green: 120 / 255, blue: 246 / 255, alpha: 1)
    }

    private func fillColor(for variant: KeyVariant, theme: IfboardTheme) -> UIColor {
        switch variant {
        case .normal, .altForeground: return theme.keyBackground
        case .alternative: return theme.altKeyBackground
        case .accent: return theme.accentKeyBackground
        }
    }

    private func foregroundColor(for variant: KeyVariant, theme: IfboardTheme) -> UIColor {
        switch variant {
        case .normal: return theme.keyText
        case .altForeground, .alternative: return theme.altKeyText
        case .accent: return theme.accentKeyText
        }
    }

    private func drawKey(_ key: Key, theme: IfboardTheme) {
        let r = key.frame
        let radius = cornerRadius(for: key)

        let drawsKeyBackground: Bool
        if keyBorder {
            drawsKeyBackground = true
        } else {
            switch key.kind {
            case .space, .ret:
                drawsKeyBackground = true
            case .shift:
                drawsKeyBackground = (shift != .off)
            default:
                drawsKeyBackground = false
            }
        }

        // 浅色主题 1pt 柔和底影，深色纯平无阴影（对齐安卓 Theme.Monet + shadowedKeyBackgroundDrawable）
        if drawsKeyBackground && !theme.isDark {
            theme.keyShadow.setFill()
            UIBezierPath(roundedRect: r.offsetBy(dx: 0, dy: 1), cornerRadius: radius).fill()
        }

        var fill = fillColor(for: key.variant, theme: theme)
        var fg = foregroundColor(for: key.variant, theme: theme)
        if case .ret = key.kind, let blue = nativeActionReturnColor(dark: theme.isDark) {
            fill = blue
            fg = .white
        }
        if drawsKeyBackground {
            fill.setFill()
            let path = UIBezierPath(roundedRect: r, cornerRadius: radius)
            path.fill()
            if keyBorder && keyBorderStroke {
                theme.divider.withAlphaComponent(theme.isDark ? 0.55 : 0.72).setStroke()
                path.lineWidth = 0.75
                path.stroke()
            }
        }

        // 键区被临时压矮（翻译栏展开、宿主遮挡）时，键帽上的文字和图标按高度等比缩小，不会溢出键帽
        let contentScale = min(1, layoutMetrics.keyContentScale)
        let ctx = UIGraphicsGetCurrentContext()
        if contentScale < 0.999, let ctx {
            ctx.saveGState()
            ctx.translateBy(x: r.midX, y: r.midY)
            ctx.scaleBy(x: contentScale, y: contentScale)
            ctx.translateBy(x: -r.midX, y: -r.midY)
        }
        defer {
            if contentScale < 0.999 { ctx?.restoreGState() }
        }

        switch key.kind {
        case .letter(let ch, _):
            let text = drawnLetter(ch)
            let isUpper = keepLettersUppercase || (shift != .off)
            let baseLetterSize: CGFloat = key.textSize ?? 25
            let font: UIFont
            if r.height < 40 {
                let compactRatio = max(0.74, min(1.0, r.height / 42.0))
                let sz = (isUpper ? min(baseLetterSize - 2.5, 21.5) : baseLetterSize) * compactRatio
                font = GboardFont.font(ofSize: sz)
            } else {
                font = isUpper ? KeyStyle.uppercaseLetterFont : KeyStyle.letterFont
            }
            if let customAction = effectiveKeySwipeBinding(for: ch) {
                // 对齐安卓 AltTextKeyView.setHint(text, action = true)：动作名放右上角小字，主字母下移避免压字
                let actionText = customAction.short
                let yOff = min(5.5, r.height * 0.13)
                drawText(text, in: r, font: font, color: fg, yOffset: yOff)
                var hintFont = KeyStyle.actionHintFont
                var hintAttrs: [NSAttributedString.Key: Any] = [
                    .font: hintFont,
                    .foregroundColor: theme.candidateComment,
                ]
                var hintSize = (actionText as NSString).size(withAttributes: hintAttrs)
                let maxHintW = max(8, r.width - 6)
                if hintSize.width > maxHintW {
                    let scale = max(0.75, maxHintW / hintSize.width)
                    hintFont = GboardFont.font(ofSize: hintFont.pointSize * scale)
                    hintAttrs[.font] = hintFont
                    hintSize = (actionText as NSString).size(withAttributes: hintAttrs)
                }
                let hx = max(r.minX + 3, r.maxX - hintSize.width - 3.5)
                let hp = CGPoint(x: hx, y: r.minY + 1.0)
                (actionText as NSString).draw(at: hp, withAttributes: hintAttrs)
            } else if let hint = key.cornerHint, punctuationPosition != .none {
                // 对齐安卓 AltTextKeyView：第 1 行右上角 10.5pt 数字提示（或微软/搜狗/紫光 L 键 ; 提示），主字母略下移
                let yOff = min(2.5, r.height * 0.06)
                drawText(text, in: r, font: font, color: fg, yOffset: yOff)
                let hintAttrs: [NSAttributedString.Key: Any] = [
                    .font: KeyStyle.topRowHintFont,
                    .foregroundColor: theme.candidateComment,
                ]
                let hintSize = (hint as NSString).size(withAttributes: hintAttrs)
                let hp = CGPoint(x: r.maxX - hintSize.width - 4, y: r.minY + 1.5)
                (hint as NSString).draw(at: hp, withAttributes: hintAttrs)
            } else {
                drawText(text, in: r, font: font, color: fg, yOffset: 0)
            }

        case .punct(let raw, let isComma):
            let displayed = KeyboardPresets.displayPunctuation(raw, isAsciiMode: isAsciiMode)
            let pFont = key.textSize.map { GboardFont.font(ofSize: $0) } ?? KeyStyle.symbolFont
            if isComma {
                // 对齐安卓 CommaKey（ImageTextKeyView）：上方 Material tag_faces 笑脸（12pt），下方主标点
                let iconSize: CGFloat = r.height < 40 ? 10.5 : 12
                let iconRect = CGRect(x: r.midX - iconSize / 2, y: r.minY + (r.height < 40 ? 3.5 : 5.5), width: iconSize, height: iconSize)
                MaterialIcons.draw(.tagFaces, centeredIn: iconRect, size: iconSize, color: fg)
                drawText(displayed, in: r, font: pFont, color: fg, yOffset: r.height < 40 ? 5.0 : 6.5)
            } else {
                drawText(displayed, in: r, font: pFont, color: fg, yOffset: 0)
            }

        case .commit(let sym):
            let baseSize = key.textSize ?? 26.8
            let font = GboardFont.font(ofSize: sym.count >= 2 ? min(baseSize, 19.5) : baseSize)
            drawText(sym, in: r, font: font, color: fg, yOffset: 0)

        case .space:
            if r.width < 80 {
                // 5×6 滑行布局两侧窄空格键：绘制简洁空格图标，避免文字挤压
                MaterialIcons.draw(.spaceBar, centeredIn: r, size: min(20, r.height * 0.58), color: fg)
            } else {
                // 对齐安卓 TextKeyboard / GboardSymbolKeyboard：空格键显示当前方案名或 "English" + 3pt 签名圆点
                let label = isAsciiMode ? "English" : activeSchema.displayName
                let attrs: [NSAttributedString.Key: Any] = [
                    .font: KeyStyle.spaceLabelFont,
                    .foregroundColor: fg,
                ]
                let size = (label as NSString).size(withAttributes: attrs)
                let dotSize: CGFloat = 3.0
                let dotGap: CGFloat = 5.0
                let totalW = size.width + dotGap + dotSize
                let startX = r.midX - totalW / 2
                let textY = r.midY - size.height / 2
                (label as NSString).draw(at: CGPoint(x: startX, y: textY), withAttributes: attrs)

                let dotRect = CGRect(
                    x: startX + size.width + dotGap,
                    y: r.midY - dotSize / 2,
                    width: dotSize,
                    height: dotSize
                )
                theme.signatureDot.setFill()
                UIBezierPath(ovalIn: dotRect).fill()
            }

        case .miniSpace:
            MaterialIcons.draw(.spaceBar, centeredIn: r, size: 22, color: fg)

        case .ret:
            let dimmed = delegate?.returnKeyEnabled == false
            let color = dimmed ? fg.withAlphaComponent(0.38) : fg
            switch delegate?.returnKeyLabel ?? .icon(.keyboardReturn) {
            case .icon(let icon):
                MaterialIcons.draw(icon, centeredIn: r, size: min(29, r.height * 0.72), color: color)
            case .text(let t):
                drawText(t, in: r, font: KeyStyle.functionFont, color: color)
            }

        case .layer(_, let label, let isDigitGrid):
            if isDigitGrid {
                drawDigitGridIcon(in: r, color: fg)
            } else {
                let font = GboardFont.font(ofSize: key.textSize ?? 19.5)
                drawText(label, in: r, font: font, color: fg)
            }

        case .shift:
            let icon: MaterialIcon = shift == .locked ? .capslockLock : shift == .once ? .capslockOnce : .capslockNone
            MaterialIcons.draw(icon, centeredIn: r, size: min(27, r.height * 0.70), color: fg)

        case .backspace:
            MaterialIcons.draw(.backspace, centeredIn: r, size: min(34, r.height * 0.78), color: fg)

        case .langSwitch:
            drawText(isAsciiMode ? "英" : "中", in: r, font: KeyStyle.langSwitchFont, color: fg)

        case .globe:
            MaterialIcons.draw(.language, centeredIn: r, size: min(24, r.height * 0.66), color: fg)

        case .emoji:
            MaterialIcons.draw(.tagFaces, centeredIn: r, size: min(22, r.height * 0.64), color: fg)
        }
    }

    /// 绘制 Gboard 风格的 2×2 "1 2 / 3 4" 紧凑图标（对齐安卓 GboardSymbolKeyboard.DigitGridView）
    private func drawDigitGridIcon(in r: CGRect, color: UIColor) {
        let font = KeyStyle.digitGridFont
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        let cellW = font.pointSize * 0.68
        let cellH = font.pointSize * 1.02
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

    func drawnLetter(_ c: String) -> String {
        (keepLettersUppercase || shift != .off) ? c.uppercased() : c.lowercased()
    }

    func displayLetter(_ c: String) -> String {
        shift == .off ? c.lowercased() : c.uppercased()
    }

    private func drawText(_ s: String, in r: CGRect, font: UIFont, color: UIColor, yOffset: CGFloat = 0) {
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        var size = (s as NSString).size(withAttributes: attrs)
        if size.width > r.width - 5 {
            let scale = max(0.62, (r.width - 5) / size.width)
            let scaledFont = GboardFont.font(ofSize: font.pointSize * scale)
            let scaledAttrs: [NSAttributedString.Key: Any] = [.font: scaledFont, .foregroundColor: color]
            size = (s as NSString).size(withAttributes: scaledAttrs)
            let p = CGPoint(x: r.midX - size.width / 2, y: r.midY - size.height / 2 + yOffset)
            (s as NSString).draw(at: p, withAttributes: scaledAttrs)
            return
        }
        let p = CGPoint(x: r.midX - size.width / 2, y: r.midY - size.height / 2 + yOffset)
        (s as NSString).draw(at: p, withAttributes: attrs)
    }

    // MARK: 命中检测

    private var activeRowGapForHitTest: CGFloat {
        if layer_ == .numbers {
            return layoutMetrics.numberRowGap
        }
        if layer_ == .letters && effectiveLetterLayout.isFiveRowGlideLayout {
            return min(layoutMetrics.rowGap, layoutMetrics.isLandscape ? 4.0 : 5.0)
        }
        return layoutMetrics.rowGap
    }

    private func keyIndex(at p: CGPoint, strict: Bool = false) -> Int? {
        guard p.y > KeyStyle.candidateBarHeight else { return nil }
        if layer_ == .numbers && !numberStrip.isHidden && numberStrip.frame.contains(p) {
            return nil
        }
        let activeKeyGap = (layer_ == .numbers) ? layoutMetrics.numberKeyGap : layoutMetrics.keyGap
        let activeRowGap = activeRowGapForHitTest
        if let i = keys.firstIndex(where: { $0.frame.insetBy(dx: -activeKeyGap / 2, dy: -activeRowGap / 2).contains(p) }) {
            return i
        }
        if expandKeypressArea {
            // 将每行两端的空白并入该行最左或最右按键（对齐 expand_keypress_area）
            let rowCandidates = keys.enumerated().filter { _, key in
                let band = key.frame.insetBy(dx: 0, dy: -activeRowGap / 2)
                return p.y >= band.minY && p.y <= band.maxY
            }
            if !rowCandidates.isEmpty {
                if let leftmost = rowCandidates.min(by: { $0.element.frame.minX < $1.element.frame.minX }),
                   p.x < leftmost.element.frame.minX {
                    return leftmost.offset
                }
                if let rightmost = rowCandidates.max(by: { $0.element.frame.maxX < $1.element.frame.maxX }),
                   p.x > rightmost.element.frame.maxX {
                    return rightmost.offset
                }
            }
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

    private func letterKeyIndex(at p: CGPoint) -> Int? {
        guard layer_ == .letters else { return nil }
        for (i, key) in keys.enumerated() {
            if case .letter = key.kind, key.frame.contains(p) {
                return i
            }
        }
        return nil
    }

    private func glideAdd(point p: CGPoint, now: CFTimeInterval) {
        let fx = Float(p.x)
        let fy = Float(p.y)
        if glideN > 0 {
            let px = glideXY[2 * glideN - 2]
            let py = glideXY[2 * glideN - 1]
            let d = hypot(CGFloat(fx - px), CGFloat(fy - py))
            if d < 1.0 { return }
            glidePathLen += d
        }
        if glideXY.count < 2 * glideN + 2 {
            glideXY.append(fx)
            glideXY.append(fy)
        } else {
            glideXY[2 * glideN] = fx
            glideXY[2 * glideN + 1] = fy
        }
        if glideT.count <= glideN {
            glideT.append(now)
        } else {
            glideT[glideN] = now
        }
        glideN += 1
    }

    private func glideAddMove(touch: UITouch, event: UIEvent?, now: CFTimeInterval) {
        if let coalesced = event?.coalescedTouches(for: touch), coalesced.count > 1 {
            let lastTs = touch.timestamp
            for ct in coalesced {
                let dt = max(0, lastTs - ct.timestamp)
                glideAdd(point: ct.location(in: self), now: now - dt)
            }
        } else {
            glideAdd(point: touch.location(in: self), now: now)
        }
    }

    private func glideCheckStart(state: TouchState, now: CFTimeInterval) {
        guard glideN > 0 else { return }
        let x = CGFloat(glideXY[2 * glideN - 2])
        let y = CGFloat(glideXY[2 * glideN - 1])
        if !glideLeftStart {
            // 停留在起点键上超过长按延迟：交给长按弹窗，放弃滑行
            if (now - glideDownTime) >= longPressDelay {
                glideState = .rejected
                glideTouch = nil
                return
            }
            let expanded = glideStartKeyFrame.insetBy(dx: -Self.glideSlop, dy: -Self.glideSlop)
            if expanded.contains(CGPoint(x: x, y: y)) { return }
            glideLeftStart = true
        }
        guard let g = currentGlideGeometry() else { return }
        let dx = abs(x - CGFloat(glideXY[0]))
        let dy = y - CGFloat(glideXY[1])
        let over = letterKeyIndex(at: CGPoint(x: x, y: y))
        // 对齐安卓 BaseKeyboard.kt:592-600：仅保留与设置方向一致的短距离纯纵向滑动给单键“滑出符号/下滑动作”，
        // 其余跨键/斜向/较长轨迹立即进入滑行输入（覆盖 d->e, u->h, e->d 等 2~3 键高频词）
        let startSwipeDir: SwipeSymbolDirection
        if case .letter(let startCh, _) = state.keyKind {
            startSwipeDir = effectiveSwipeDirection(for: startCh)
        } else {
            startSwipeDir = swipeSymbolDirection
        }
        let matchesSwipeDir: Bool
        switch startSwipeDir {
        case .down: matchesSwipeDir = dy > 0
        case .up: matchesSwipeDir = dy < 0
        case .disabled: matchesSwipeDir = false
        }
        let isPureSymbolFlick = matchesSwipeDir &&
            dx <= 0.35 * CGFloat(g.keyW) &&
            glidePathLen <= 1.45 * CGFloat(g.keyH)

        if (over != nil && over != glideStartKeyIndex && !isPureSymbolFlick) ||
            dx > 0.42 * CGFloat(g.keyW) ||
            glidePathLen > 1.55 * CGFloat(g.keyW) {
            beginGlide(state: state, now: now, geometry: g)
        }
    }

    private func beginGlide(state: TouchState, now: CFTimeInterval, geometry g: GlideTyping.Geometry) {
        glideState = .gliding
        state.mode = .gliding
        state.invalidateTimers()
        previewPool.dismiss(id: state.previewId, immediate: true)
        releaseRipple(id: state.rippleId)
        glideTrailActive = glideTypingTrail
        lastGlidePreviewTime = now
        lastGlidePreviewN = glideN
        if glideTrailActive {
            glideTrailLayer.applyTheme(KeyStyle.theme(isDark))
            glideTrailLayer.update(
                pointsXY: glideXY,
                timestamps: glideT,
                count: glideN,
                now: now,
                isGliding: true
            )
            ensureDisplayLink()
        }
        if glideN >= 2 {
            delegate?.keyboardView(self, didProgressGlide: Array(glideXY.prefix(2 * glideN)), count: glideN, geometry: g)
        }
    }

    private func finishGlide(commit: Bool) {
        glideState = .idle
        glideTouch = nil
        delegate?.keyboardViewDidCancelGlide(self)
        if commit && glideN >= 2, let g = currentGlideGeometry() {
            delegate?.keyboardView(self, didFinishGlide: Array(glideXY.prefix(2 * glideN)), count: glideN, geometry: g)
        }
        if glideTrailActive {
            ensureDisplayLink()
        }
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            // 正在滑行时忽略第二根手指按下（对齐安卓 BaseKeyboard.ACTION_POINTER_DOWN）
            if glideState == .gliding {
                continue
            }
            // 若此前处于追踪态但又按下第二根手指（双拇指快打），立即放弃滑行回到普通快打
            if glideState == .tracking {
                glideState = .rejected
                glideTouch = nil
            }

            let p = touch.location(in: self)

            // 处于 ?123 按住状态下的双手和弦：如果主手指尚未滑动，允许第二根手指正常点按符号层按键
            if let slideTouch = symbolSlideTouch, let slideState = activeTouches[slideTouch] {
                if slideState.symbolSlideMoved {
                    continue
                }
                slideState.symbolSlideChorded = true
            } else {
                // 快速连打：新手指按下时，先提交其他尚处于普通态的字符键
                for (otherTouch, otherState) in Array(activeTouches) {
                    if case .normal = otherState.mode, isFastTypable(otherState.keyKind) {
                        commitNormal(otherState)
                        otherState.invalidateTimers()
                        releaseRipple(id: otherState.rippleId)
                        previewPool.dismiss(id: otherState.previewId, immediate: false)
                        activeTouches[otherTouch] = nil
                    }
                }
            }

            guard let idx = keyIndex(at: p) else { continue }
            let key = keys[idx]

            // 在字母层按下 ?123：按下的瞬间立即切换到符号层并重绘，不等待任何长按或和弦判定
            if layer_ == .letters, case .layer(.symbols1, _, _) = key.kind {
                let state = TouchState(
                    keyIndex: idx,
                    key: key,
                    point: p,
                    time: touch.timestamp,
                    previewId: allocEffectId()
                )
                state.mode = .symbolSlide
                activeTouches[touch] = state
                symbolSlideTouch = touch
                slideLineStart = p
                slideLineEnd = p
                slideLineActive = false
                slideLineFadeStart = nil
                slideLineAlpha = 0
                layer_ = .symbols1
                // 在符号层左下角「返回」键上立即给一圈按下反馈，然后触发触感与按键音
                if let bottomLeft = keys.first(where: { $0.frame.contains(p) }) {
                    state.rippleId = spawnRipple(for: bottomLeft, at: p)
                }
                syncEffectsOverlay()
                delegate?.keyboardViewDidPressDown(self, kind: key.kind)
                continue
            }

            delegate?.keyboardViewDidPressDown(self, kind: key.kind)

            let state = TouchState(
                keyIndex: idx,
                key: key,
                point: p,
                time: touch.timestamp,
                previewId: allocEffectId()
            )
            state.rippleId = spawnRipple(for: key, at: p)
            activeTouches[touch] = state
            beginKeyInteraction(touch: touch, state: state)

            // 字母层单指起始追踪滑行（若开启滑行输入、当前方案支持滑行且无其他手指在按）
            if layer_ == .letters && glideTypingEnabled && glideTypingAllowed && activeTouches.count == 1,
               case .letter = key.kind {
                let now = CACurrentMediaTime()
                glideState = .tracking
                glideTouch = touch
                glideStartKeyIndex = idx
                glideStartKeyFrame = key.frame
                glideDownTime = now
                glideLeftStart = false
                glideN = 0
                glidePathLen = 0
                glideTrailActive = false
                glideTrailLayer.clear()
                glideAdd(point: p, now: now)
            }
        }
        syncEffectsOverlay()
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        let now = CACurrentMediaTime()
        for touch in touches {
            guard let state = activeTouches[touch] else { continue }
            let p = touch.location(in: self)
            let prev = state.currentPoint
            state.currentPoint = p

            switch state.mode {
            case .gliding:
                glideAddMove(touch: touch, event: event, now: now)
                if glideN >= 2 && glideN != lastGlidePreviewN && (now - lastGlidePreviewTime) >= Self.glidePreviewInterval,
                   let g = currentGlideGeometry() {
                    lastGlidePreviewTime = now
                    lastGlidePreviewN = glideN
                    delegate?.keyboardView(self, didProgressGlide: Array(glideXY.prefix(2 * glideN)), count: glideN, geometry: g)
                }
                if glideTrailActive {
                    glideTrailLayer.update(
                        pointsXY: glideXY,
                        timestamps: glideT,
                        count: glideN,
                        now: now,
                        isGliding: true
                    )
                    ensureDisplayLink()
                }

            case .symbolSlide:
                handleSymbolSlideMove(state, point: p)

            case .popupActive:
                let pInOverlay = convert(p, to: overlayView)
                let (_, changed) = popupView.updateSelection(at: pInOverlay)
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
                break

            case .normal, .swipeSymbol, .swipeBinding:
                if glideState == .tracking && touch === glideTouch {
                    glideAddMove(touch: touch, event: event, now: now)
                    glideCheckStart(state: state, now: now)
                    if glideState == .gliding {
                        continue
                    }
                }
                handleNormalMove(touch: touch, state: state, point: p, prevPoint: prev)
            }
        }
        if slideLineActive || !ripples.isEmpty {
            syncEffectsOverlay()
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            guard let state = activeTouches.removeValue(forKey: touch) else { continue }
            state.invalidateTimers()
            releaseRipple(id: state.rippleId)
            let p = touch.location(in: self)
            state.currentPoint = p

            switch state.mode {
            case .gliding:
                glideAdd(point: p, now: CACurrentMediaTime())
                finishGlide(commit: true)

            case .symbolSlide:
                // 若按住 ?123 的手指先于和弦手指松开，先把和弦手指正在按的符号提交掉再切回字母层
                for (otherTouch, otherState) in Array(activeTouches) where otherTouch !== touch {
                    if case .normal = otherState.mode, isFastTypable(otherState.keyKind) {
                        commitNormal(otherState)
                        otherState.invalidateTimers()
                        releaseRipple(id: otherState.rippleId)
                        previewPool.dismiss(id: otherState.previewId, immediate: false)
                        activeTouches[otherTouch] = nil
                    }
                }
                finishSymbolSlide(state, released: true, endTimestamp: touch.timestamp)
                symbolSlideTouch = nil

            case .popupActive(let ctx):
                let chosen = popupView.selectedIndex
                dismissActivePopup(animated: true)
                if let idx = chosen {
                    commitPopupSelection(context: ctx, index: idx)
                }

            case .swipeSymbol(let sym):
                previewPool.dismiss(id: state.previewId, immediate: false)
                delegate?.keyboardView(self, didSwipeSymbol: sym)

            case .swipeBinding(let binding):
                previewPool.dismiss(id: state.previewId, immediate: false)
                delegate?.keyboardView(self, didTriggerKeySwipe: binding)

            case .longPressConsumed, .repeating, .spaceCursor:
                previewPool.dismiss(id: state.previewId, immediate: true)

            case .backspaceSwipeLeft:
                delegate?.keyboardView(self, didEndBackspaceSwipe: false, totalSteps: state.backspaceTotalSteps)

            case .backspaceSwipeUp:
                if isBackspaceClearSwipe(start: state.startPoint, current: p, minUp: Self.backspaceClearMinUp) {
                    delegate?.keyboardViewDidSwipeUpBackspaceToClearAll(self)
                } else if state.backspaceSwipeStarted {
                    delegate?.keyboardView(self, didEndBackspaceSwipe: false, totalSteps: state.backspaceTotalSteps)
                }

            case .normal:
                if touch === glideTouch {
                    glideState = .idle
                    glideTouch = nil
                }
                previewPool.dismiss(id: state.previewId, immediate: false)
                let expanded = state.keyFrame.insetBy(dx: -24, dy: -24)
                if expanded.contains(p) || !isFastTypable(state.keyKind) {
                    commitNormal(state)
                    delegate?.keyboardViewDidReleaseKey(self)
                }
            }
            if touch === glideTouch && glideState != .gliding {
                glideState = .idle
                glideTouch = nil
            }
        }

        if activeTouches.isEmpty {
            scrimFrostView.hide()
            if !popupView.isHidden {
                popupView.dismiss(animated: true)
            }
        }
        syncEffectsOverlay()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            guard let state = activeTouches.removeValue(forKey: touch) else { continue }
            state.invalidateTimers()
            releaseRipple(id: state.rippleId)
            previewPool.dismiss(id: state.previewId, immediate: true)
            switch state.mode {
            case .gliding:
                finishGlide(commit: false)
            case .symbolSlide:
                finishSymbolSlide(state, released: false, endTimestamp: touch.timestamp)
                symbolSlideTouch = nil
            case .popupActive:
                dismissActivePopup(animated: true)
            case .backspaceSwipeLeft:
                delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
            case .backspaceSwipeUp:
                if state.backspaceSwipeStarted {
                    delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
                }
            default:
                if touch === glideTouch {
                    glideState = .idle
                    glideTouch = nil
                }
            }
        }
        if activeTouches.isEmpty {
            scrimFrostView.hide()
            popupView.dismiss(animated: false)
        }
        syncEffectsOverlay()
    }

    // MARK: 各按键按下与移动逻辑

    private func beginKeyInteraction(touch: UITouch, state: TouchState) {
        switch state.keyKind {
        case .letter(let ch, _):
            if showsPreview(state.keyKind) {
                showPreview(id: state.previewId, text: drawnLetter(ch), frame: state.keyFrame)
            }
            let includeSemi = usesSemicolonOnL
            scheduleLongPress(touch: touch, state: state) { [weak self] in
                guard let self else { return }
                let items = KeyboardPresets.letterLongPressItems(for: ch, includeSemicolon: includeSemi)
                let content = items.map { PopupCandidatesView.ItemContent.text($0) }
                self.activatePopup(
                    state: state,
                    context: .letterItems(items),
                    items: content,
                    style: .keyboard
                )
            }

        case .punct(let raw, let isComma):
            if showsPreview(state.keyKind) {
                showPreview(
                    id: state.previewId,
                    text: KeyboardPresets.displayPunctuation(raw, isAsciiMode: isAsciiMode),
                    frame: state.keyFrame
                )
            }
            if isComma {
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    guard let self else { return }
                    // 对齐安卓 CommaKey PopupMenuUi：左剪贴板 / 中表情（默认聚焦）/ 右设置
                    let actions: [CommaMenuAction] = [.clipboard, .emoji, .settings]
                    let items: [PopupCandidatesView.ItemContent] = [
                        .icon(.contentPaste),
                        .icon(.sentimentSatisfied),
                        .icon(.settings),
                    ]
                    self.activatePopup(
                        state: state,
                        context: .commaMenu(actions),
                        items: items,
                        style: .iconMenu(initialFocus: 1)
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
                        style: .grid(
                            columns: KeyboardPresets.periodGridColumns,
                            initialFocus: KeyboardPresets.periodGridInitialFocus
                        )
                    )
                }
            }

        case .commit(let sym):
            if showsPreview(state.keyKind) {
                showPreview(id: state.previewId, text: sym, frame: state.keyFrame)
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

        case .space:
            switch spaceLongPressBehavior {
            case .none:
                break
            case .toggleAscii:
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    guard let self else { return }
                    state.mode = .longPressConsumed
                    self.delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                    self.delegate?.keyboardViewDidTapLangSwitch(self)
                }
            case .showPicker:
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    guard let self else { return }
                    self.presentInputModePickerPopup(for: state)
                }
            }

        case .langSwitch, .globe:
            scheduleLongPress(touch: touch, state: state) { [weak self] in
                guard let self else { return }
                self.presentInputModePickerPopup(for: state)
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
            let effectiveDir = effectiveSwipeDirection(for: ch)
            if effectiveDir != .disabled {
                let isTrigger: Bool
                let isRevert: Bool
                switch effectiveDir {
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
                    let custom = effectiveKeySwipeBinding(for: ch)
                    if case .normal = state.mode {
                        state.invalidateTimers()
                        if let custom {
                            state.mode = .swipeBinding(custom)
                        } else {
                            state.mode = .swipeSymbol(swipe)
                        }
                        delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                    }
                    if popupOnKeyPress {
                        let previewText = custom?.short ?? KeyboardPresets.displayPunctuation(swipe, isAsciiMode: isAsciiMode)
                        previewPool.updateText(id: state.previewId, text: previewText)
                    }
                    return
                } else if isRevert {
                    switch state.mode {
                    case .swipeSymbol, .swipeBinding:
                        state.mode = .normal
                        if popupOnKeyPress {
                            previewPool.updateText(id: state.previewId, text: drawnLetter(ch))
                        }
                        return
                    default:
                        break
                    }
                }
            }

            if hypot(dx, dy) > 14 {
                state.longPressTimer?.invalidate()
                state.longPressTimer = nil
            }

        case .space:
            if spaceSwipeMoveCursor {
                state.swipeAccumX += (p.x - prev.x)
                if abs(dx) >= Self.spaceCursorStep && abs(dx) > abs(dy) * 0.8 {
                    state.invalidateTimers()
                    state.mode = .spaceCursor
                    drainSpaceCursorSteps(state)
                    return
                }
            }
            if hypot(dx, dy) > 14 {
                state.longPressTimer?.invalidate()
                state.longPressTimer = nil
            }

        case .backspace:
            handleBackspaceSwipeMove(state, point: p, deltaX: p.x - prev.x)

        case .commit:
            if layer_ != .numbers, let newIdx = keyIndex(at: p, strict: true), newIdx != state.keyIndex {
                if case .commit(let sym) = keys[newIdx].kind {
                    state.keyIndex = newIdx
                    releaseRipple(id: state.rippleId)
                    state.rippleId = spawnRipple(for: keys[newIdx], at: p)
                    showPreview(id: state.previewId, text: sym, frame: keys[newIdx].frame)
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
            delegate?.keyboardViewDidTriggerRepeatHaptic(self)
        }
    }

    private func isBackspaceClearSwipe(start: CGPoint, current: CGPoint, minUp: CGFloat) -> Bool {
        let up = start.y - current.y
        return up >= minUp && up > abs(current.x - start.x) * 1.2
    }

    private func handleBackspaceSwipeMove(_ state: TouchState, point p: CGPoint, deltaX: CGFloat) {
        if isBackspaceClearSwipe(start: state.startPoint, current: p, minUp: Self.backspaceClearPreUp) {
            state.invalidateTimers()
            state.mode = .backspaceSwipeUp
            return
        }

        state.swipeAccumX += deltaX
        let step = Self.backspaceSwipeStep
        if abs(state.swipeAccumX) >= step {
            if !state.backspaceSwipeStarted {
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
                delegate?.keyboardViewDidTriggerRepeatHaptic(self)
            }
        }
    }

    private func handleSymbolSlideMove(_ state: TouchState, point p: CGPoint) {
        guard !state.symbolSlideChorded else { return }
        if !state.symbolSlideMoved {
            let dist = hypot(p.x - state.startPoint.x, p.y - state.startPoint.y)
            if dist > Self.symbolSlideThreshold {
                state.symbolSlideMoved = true
                releaseRipple(id: state.rippleId)
                state.rippleId = nil
            }
        }
        guard state.symbolSlideMoved else { return }

        slideLineStart = state.startPoint
        slideLineEnd = p
        slideLineActive = true
        slideLineFadeStart = nil
        slideLineAlpha = 1.0

        if let hitIdx = keyIndex(at: p, strict: true), case .commit(let sym) = keys[hitIdx].kind {
            if state.symbolSlideHitIndex != hitIdx {
                releaseRipple(id: state.rippleId)
                state.symbolSlideHitIndex = hitIdx
                state.rippleId = spawnRipple(for: keys[hitIdx], at: p)
                showPreview(id: state.previewId, text: sym, frame: keys[hitIdx].frame)
            }
        } else {
            if state.symbolSlideHitIndex != nil {
                releaseRipple(id: state.rippleId)
                state.rippleId = nil
                state.symbolSlideHitIndex = nil
                previewPool.dismiss(id: state.previewId, immediate: true)
            }
        }
    }

    private func finishSymbolSlide(_ state: TouchState, released: Bool, endTimestamp: TimeInterval) {
        previewPool.dismiss(id: state.previewId, immediate: true)
        startSlideLineFade()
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

    private func presentInputModePickerPopup(for state: TouchState) {
        let choices = InputModeChoice.allCases
        let current = delegate?.currentInputModeChoice ?? .rimeIce
        let lastDP = delegate?.lastDoublePinyinSchema ?? .doublePinyinFlypy
        let focusIdx = choices.firstIndex(of: current) ?? 0
        let items = choices.map { PopupCandidatesView.ItemContent.text($0.title(lastDoublePinyin: lastDP)) }
        activatePopup(
            state: state,
            context: .inputModePicker(choices),
            items: items,
            style: .choicePill(initialFocus: focusIdx)
        )
    }

    private func scheduleLongPress(touch: UITouch, state: TouchState, action: @escaping () -> Void) {
        state.longPressTimer?.invalidate()
        state.longPressTimer = Timer.scheduledTimer(withTimeInterval: longPressDelay, repeats: false) { [weak self] _ in
            guard let self, self.activeTouches[touch] === state else { return }
            guard case .normal = state.mode else { return }
            action()
        }
    }

    private func scheduleBackspaceRepeat(touch: UITouch, state: TouchState) {
        state.repeatTimer?.invalidate()
        state.repeatTimer = Timer.scheduledTimer(withTimeInterval: longPressDelay, repeats: false) { [weak self] _ in
            guard let self, self.activeTouches[touch] === state else { return }
            guard case .normal = state.mode else { return }
            state.mode = .repeating
            self.delegate?.keyboardViewDidTapBackspace(self)
            self.delegate?.keyboardViewDidTriggerRepeatHaptic(self)
            state.repeatTimer = Timer.scheduledTimer(withTimeInterval: Self.repeatInterval, repeats: true) { [weak self] _ in
                guard let self, self.activeTouches[touch] === state else { return }
                self.delegate?.keyboardViewDidTapBackspace(self)
                self.delegate?.keyboardViewDidTriggerRepeatHaptic(self)
            }
        }
    }

    private func activatePopup(
        state: TouchState,
        context: PopupContext,
        items: [PopupCandidatesView.ItemContent],
        style: PopupCandidatesView.PresentationStyle
    ) {
        if glideState == .tracking {
            glideState = .rejected
            glideTouch = nil
        }
        previewPool.dismiss(id: state.previewId, immediate: true)
        state.mode = .popupActive(context)
        delegate?.keyboardViewDidTriggerSelectionHaptic(self)
        showPopupScrim()
        let frameInOverlay = convert(state.keyFrame, to: overlayView)
        popupView.show(
            items: items,
            style: style,
            triggerFrame: frameInOverlay,
            dark: isDark,
            in: overlayView.bounds
        )
    }

    /// 展示底层磨砂暗遮罩（对齐 `frostSourceView` 的精确区域，供按键弹窗、工具栏撤销菜单及翻译语言选择栏共用）
    func showPopupScrim() {
        let source = frostSourceView ?? self
        let targetFrame: CGRect
        if let superV = source.superview {
            targetFrame = superV.convert(source.frame, to: overlayView)
        } else {
            targetFrame = overlayView.bounds
        }
        scrimFrostView.show(frosting: source, in: targetFrame)
    }

    /// 收起底层磨砂暗遮罩
    func hidePopupScrim() {
        scrimFrostView.hide()
    }

    private func dismissActivePopup(animated: Bool) {
        scrimFrostView.hide()
        popupView.dismiss(animated: animated)
    }

    private func showPreview(id: Int, text: String, frame: CGRect) {
        guard popupOnKeyPress else { return }
        let frameInOverlay = convert(frame, to: overlayView)
        previewPool.show(id: id, text: text, keyFrame: frameInOverlay, dark: isDark, in: overlayView.bounds)
    }

    // MARK: 提交动作

    private func commitNormal(_ state: TouchState) {
        let effectiveKind: KeyKind
        if state.keyIndex >= 0 && state.keyIndex < keys.count {
            effectiveKind = keys[state.keyIndex].kind
        } else {
            effectiveKind = state.keyKind
        }

        switch effectiveKind {
        case .letter(let ch, _):
            delegate?.keyboardView(self, didTapLetter: displayLetter(ch), rawPoint: state.startPoint, geometry: currentGlideGeometry())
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
        case .emoji:
            delegate?.keyboardViewDidTapEmoji(self)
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

/// 独立透明动效覆盖层：仅重绘当前 1~2 个按键水波纹与 `?123` 滑选连线，
/// 彻底避免在 60~120Hz 涟漪动画或手指滑动期间重绘全部 35+ 静态按键与文字。
private final class KeyboardEffectsOverlayView: UIView {
    private var ripples: [KeyboardView.KeyRipple] = []
    private var slideLineStart: CGPoint = .zero
    private var slideLineEnd: CGPoint = .zero
    private var slideLineAlpha: CGFloat = 0
    private var rippleExpandDuration: CFTimeInterval = 0.18
    private var rippleFadeDuration: CFTimeInterval = 0.16
    private var highlightColor: UIColor = .clear
    private var activeColor: UIColor = .clear
    private var wasEmpty: Bool = true
    /// 上一帧画过的区域：下一帧只重画「上一帧 ∪ 这一帧」，不再每帧重画整块键盘
    private var lastDirty: CGRect = .null

    func update(
        ripples: [KeyboardView.KeyRipple],
        slideLineStart: CGPoint,
        slideLineEnd: CGPoint,
        slideLineAlpha: CGFloat,
        rippleExpandDuration: CFTimeInterval,
        rippleFadeDuration: CFTimeInterval,
        highlightColor: UIColor,
        activeColor: UIColor
    ) {
        let nowEmpty = ripples.isEmpty && slideLineAlpha <= 0.01
        if nowEmpty && wasEmpty {
            return
        }
        wasEmpty = nowEmpty
        self.ripples = ripples
        self.slideLineStart = slideLineStart
        self.slideLineEnd = slideLineEnd
        self.slideLineAlpha = slideLineAlpha
        self.rippleExpandDuration = rippleExpandDuration
        self.rippleFadeDuration = rippleFadeDuration
        self.highlightColor = highlightColor
        self.activeColor = activeColor
        var dirty = CGRect.null
        for r in ripples { dirty = dirty.union(r.keyFrame.insetBy(dx: -2, dy: -2)) }
        if slideLineAlpha > 0.01 {
            dirty = dirty.union(CGRect(
                x: min(slideLineStart.x, slideLineEnd.x), y: min(slideLineStart.y, slideLineEnd.y),
                width: abs(slideLineEnd.x - slideLineStart.x), height: abs(slideLineEnd.y - slideLineStart.y)
            ).insetBy(dx: -6, dy: -6))
        }
        let area = dirty.union(lastDirty)
        lastDirty = dirty
        if area.isNull { setNeedsDisplay() } else { setNeedsDisplay(area) }
    }

    override func draw(_ rect: CGRect) {
        guard !ripples.isEmpty || slideLineAlpha > 0.01 else { return }
        let now = CACurrentMediaTime()

        if !ripples.isEmpty, let ctx = UIGraphicsGetCurrentContext() {
            let baseAlpha = highlightColor.cgColor.alpha
            for ripple in ripples {
                let expandT = min(1.0, max(0.0, (now - ripple.startTime) / rippleExpandDuration))
                let easedExpand = 1.0 - pow(1.0 - expandT, 3.0)
                let fadeAlpha: CGFloat
                if let rel = ripple.releaseTime {
                    let fadeT = min(1.0, max(0.0, (now - rel) / rippleFadeDuration))
                    fadeAlpha = CGFloat(1.0 - fadeT)
                } else {
                    fadeAlpha = 1.0
                }
                guard fadeAlpha > 0.01 else { continue }

                let kf = ripple.keyFrame
                let dx = max(ripple.center.x - kf.minX, kf.maxX - ripple.center.x)
                let dy = max(ripple.center.y - kf.minY, kf.maxY - ripple.center.y)
                let maxR = hypot(dx, dy) + 2
                let minR = min(kf.width, kf.height) * 0.25
                let curR = minR + (maxR - minR) * CGFloat(easedExpand)

                ctx.saveGState()
                let clipPath = UIBezierPath(roundedRect: kf, cornerRadius: ripple.cornerRadius)
                clipPath.addClip()
                highlightColor.withAlphaComponent(baseAlpha * fadeAlpha).setFill()
                let circleRect = CGRect(
                    x: ripple.center.x - curR,
                    y: ripple.center.y - curR,
                    width: curR * 2,
                    height: curR * 2
                )
                UIBezierPath(ovalIn: circleRect).fill()
                ctx.restoreGState()
            }
        }

        if slideLineAlpha > 0.01 {
            let path = UIBezierPath()
            path.move(to: slideLineStart)
            path.addLine(to: slideLineEnd)
            path.lineWidth = 5.0
            path.lineCapStyle = .round
            activeColor.withAlphaComponent((235.0 / 255.0) * slideLineAlpha).setStroke()
            path.stroke()
        }
    }
}
