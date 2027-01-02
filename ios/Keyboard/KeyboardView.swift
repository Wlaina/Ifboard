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
    func keyboardView(_ view: KeyboardView, didTapLetter text: String, rawPoint: CGPoint, geometry: GlideTyping.Geometry?, hit: Character?)
    /// 键帽和编码不同的键（九键 / 注音等）：key 是要交给 Rime 的键
    func keyboardView(_ view: KeyboardView, didTapCode key: String)
    /// 九键「重输」：清掉没上屏的编码
    func keyboardViewDidTapReset(_ view: KeyboardView)
    /// 九键左列点了一个拼音音节
    func keyboardView(_ view: KeyboardView, didPickSyllable syllable: String)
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

    /// 盲打纠正要用的：按哪份词典猜、前面已经打了哪些字母。nil 表示现在不该猜（密码框、大写锁定等）
    func keyboardViewSmartTargetContext(_ view: KeyboardView) -> (mode: GlideTyping.Mode, typed: String)?
    /// 现在有没有候选词可以左右滑着选
    func keyboardViewCanSlideCandidates(_ view: KeyboardView) -> Bool
    /// 滑到第 index 个候选词（-1 为不选），返回实际高亮的位置
    func keyboardView(_ view: KeyboardView, didSlideToCandidate index: Int) -> Int
    /// 松手：commit 为 true 时上屏高亮的词
    func keyboardView(_ view: KeyboardView, didEndCandidateSlide commit: Bool)

    /// 功能键点按与长按
    func keyboardViewDidTapShift(_ view: KeyboardView)
    func keyboardViewDidLongPressShift(_ view: KeyboardView)
    func keyboardViewDidTapBackspace(_ view: KeyboardView)
    func keyboardViewDidTapSpace(_ view: KeyboardView)
    func keyboardViewDidTapReturn(_ view: KeyboardView)
    func keyboardViewDidTapLangSwitch(_ view: KeyboardView)
    func keyboardViewDidTapGlobe(_ view: KeyboardView)
    /// 开启「?123 / 符 打开分类符号面板」后点击符号入口键时触发
    func keyboardViewDidRequestSymbolPanel(_ view: KeyboardView)

    /// 空格键 / 语言键长按选中输入模式或方案
    func keyboardViewDidTapDismiss(_ view: KeyboardView)
    func keyboardView(_ view: KeyboardView, didSelectInputMode choice: InputModeChoice)
    /// 进入 / 离开光标触控板模式（长按空格或 iPad 双指滑动）
    func keyboardViewDidBeginCursorPad(_ view: KeyboardView)
    func keyboardViewDidEndCursorPad(_ view: KeyboardView)
    /// 空格键滑动或触控板移动光标（dx：右正左负；dy：下正上负）
    func keyboardView(_ view: KeyboardView, didMoveCursorX dx: Int, y dy: Int)
    /// iPad 双指反向拉开/捏合请求切换分体键盘
    func keyboardView(_ view: KeyboardView, didRequestSplitKeyboard split: Bool)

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
            let inSymbols = (layer_ == .symbols1 || layer_ == .symbols2)
            if oldLayout != newLayout || oldSemi != newSemi || activeSchema.board != .full || (inSymbols && symbolChinesePunctuation) {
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
            if oldSemi != newSemi || (!isAsciiMode && oldValue.board != activeSchema.board) {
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
    /// 非中文/多布局自定义字母行（如 Dvorak / Colemak / Workman / 德 / 法 / 西 / 匈牙利等）；nil 表示用 `englishLayout`
    var customLetterRows: [[(letter: String, swipe: String)]]? = nil {
        didSet {
            if isAsciiMode && layer_ == .letters {
                relayout()
            }
        }
    }
    /// 当前英文/外语模式在空格键上显示的语言/布局标签（nil 时按默认显示 English）
    var activeSpaceLabel: String? = nil {
        didSet {
            guard oldValue != activeSpaceLabel else { return }
            if isAsciiMode {
                invalidateStaticKeys()
            }
        }
    }
    /// 当前外语布局专属长按变音表（如德语 äöüß、匈牙利语 áéíóöőúüű 等）
    var customLongPressMap: [String: [String]]? = nil
    /// 当前外语 Locale（用于正确大小写转换如 ß→ẞ / ς→Σ）
    var activeLocale: Locale = Locale(identifier: "en_US")
    var effectiveLetterLayout: EnglishLayout {
        isAsciiMode ? englishLayout : .qwerty
    }
    /// 现在用哪一种字母键盘；英文和外语一律是 26 键
    var board: LetterBoard { isAsciiMode ? .full : activeSchema.board }
    /// 正显示九键（和数字层用同一套格子，左侧有竖条）
    private var showsT9: Bool { layer_ == .letters && board == .t9 }
    /// 九键左列现在能选的音节；空的时候显示常用标点
    var syllables: [String] = [] {
        didSet {
            guard oldValue != syllables, showsT9 else { return }
            updateStripItems()
        }
    }
    private var usesSemicolonOnL: Bool {
        !isAsciiMode && activeSchema.usesSemicolonInAlphabet
    }
    /// iPad 专属配置（仅在 `traitCollection.userInterfaceIdiom == .pad` 时生效；iPhone 上完全不进入）
    var ipadTwoFingerCursorEnabled: Bool = true {
        didSet { syncTabletGestureConfig() }
    }
    var ipadNativeLayout: Bool = true {
        didSet { if oldValue != ipadNativeLayout, isPadDevice { relayout() } }
    }
    var ipadSplitKeyboardEnabled: Bool = false {
        didSet {
            syncTabletGestureConfig()
            guard oldValue != ipadSplitKeyboardEnabled else { return }
            if isPadDevice {
                relayout()
            }
        }
    }
    var ipadSplitGapPercent: Int = 26 {
        didSet {
            guard oldValue != ipadSplitGapPercent else { return }
            if isPadDevice && ipadSplitKeyboardEnabled {
                relayout()
            }
        }
    }
    var ipadGestureSensitivity: TabletTwoFingerGestureEngine.Sensitivity = .standard {
        didSet { syncTabletGestureConfig() }
    }
    /// 下滑触发距离（短 / 标准 / 长）
    var swipeTriggerDistance: SwipeTriggerDistance = .standard
    /// 滑行启动灵敏度（低 / 标准 / 高）
    var glideStartSensitivity: GlideStartSensitivity = .standard

    private var isPadDevice: Bool {
        traitCollection.userInterfaceIdiom == .pad
    }
    /// iPhone 横屏时按键分到两边，中间空出宽度的百分之几；0 为不分开
    var landscapeSplitGapPercent: Int = 0 {
        didSet {
            guard oldValue != landscapeSplitGapPercent, !isPadDevice, layoutMetrics.isLandscape else { return }
            relayout()
        }
    }
    /// 九键的圆角：0 跟着屏幕宽度变，-1 方角（默认方角，对齐安卓 GridKeyShape.Square）
    var gridCornerRadius: Int = -1 {
        didSet {
            guard oldValue != gridCornerRadius else { return }
            syncStripCorner()
            invalidateStaticKeys()
        }
    }

    /// 数字键盘从九键打开时跟九键的形状，从字母键盘打开时跟字母键盘
    private func syncStripCorner() {
        numberStrip.cornerRadiusOverride = board == .t9 ? gridCornerRadius : keyCornerRadiusOverride
    }

    /// 数字键盘：逗号、句号和数字键一样宽
    var numberPadWidePunct = false {
        didSet { if oldValue != numberPadWidePunct { relayout() } }
    }

    /// 中文九键回车键位置（默认右下角，可与第三行句号互换）
    var t9ReturnPosition: T9ReturnPosition = .bottomRight {
        didSet { if oldValue != t9ReturnPosition { relayout() } }
    }

    /// 拆分左下角「?123」为「符」和「123」两个键
    var splitSymbolNumber = false {
        didSet { if oldValue != splitSymbolNumber { relayout() } }
    }

    /// 互换拆分后的「符」和「123」位置
    var swapSymbolNumber = false {
        didSet { if oldValue != swapSymbolNumber { relayout() } }
    }

    /// 拆分后「符」「123」的圆角形状
    var splitKeyShape: SplitKeyShape = .follow {
        didSet { if oldValue != splitKeyShape { relayout() } }
    }

    /// 点「?123」或「符」时是否直接打开分类符号面板
    var symbolKeyOpensPicker = false

    /// 符号键盘中文标点开关（中文模式且未开英文标点时自动映射为中文标点）
    var symbolChinesePunctuation = false {
        didSet {
            if oldValue != symbolChinesePunctuation, layer_ == .symbols1 || layer_ == .symbols2 {
                relayout()
            }
        }
    }

    /// 当前 Rime 是否处于英文半角标点态（用于联动符号键盘中文标点）
    var rimeAsciiPunct = false {
        didSet {
            if oldValue != rimeAsciiPunct, symbolChinesePunctuation, layer_ == .symbols1 || layer_ == .symbols2 {
                relayout()
            }
        }
    }

    private var effectiveChineseSymbolPunct: Bool {
        SymbolChinesePunctuationPolicy.shouldUseChinesePunctuation(
            settingEnabled: symbolChinesePunctuation,
            isAsciiMode: isAsciiMode,
            rimeAsciiPunct: rimeAsciiPunct
        )
    }

    /// 当前英文布局是否为紧凑布局（美式/英式紧凑，对应 1.7.6 #21）
    var compactEnglish = false {
        didSet { if oldValue != compactEnglish, isAsciiMode && layer_ == .letters { relayout() } }
    }

    /// 左右分开后，G 和 V 两边都有
    var splitTwins = true {
        didSet { if oldValue != splitTwins { relayout() } }
    }

    /// 换了字体，键帽要重画
    func fontDidChange() { invalidateStaticKeys() }

    var letterScalePercent: Int = 100 {
        didSet { if oldValue != letterScalePercent { invalidateStaticKeys() } }
    }
    /// 回车和 ?123 画成两头圆的胶囊
    var keyPillShape: Bool = true {
        didSet { if oldValue != keyPillShape { invalidateStaticKeys() } }
    }

    /// 浮动小键盘（宽度 < 480pt）和竖着的 iPhone 上为 0，按手机连续布局显示
    private var effectiveSplitGapRatio: CGFloat {
        guard bounds.width >= KeyboardLayout.minimumWidthForSplit else { return 0 }
        if !isPadDevice {
            return layoutMetrics.isLandscape && landscapeSplitGapPercent > 0 ? CGFloat(landscapeSplitGapPercent) / 100 : 0
        }
        guard ipadSplitKeyboardEnabled else {
            return 0
        }
        return CGFloat(min(38, max(16, ipadSplitGapPercent))) / 100.0
    }
    /// 当前是否正处于有效的左右分体显示状态
    var isEffectivelySplit: Bool {
        effectiveSplitGapRatio > 0.01
    }
    /// 九键、注音这类键盘不分体
    private var layerSplitGapRatio: CGFloat {
        layer_ == .letters && !board.hasAllLetters ? 0 : effectiveSplitGapRatio
    }
    /// 当前是否允许滑行输入（平板分体状态下不启用滑行输入，规格 F）
    private var canStartGlideNow: Bool {
        glideTypingEnabled && glideTypingAllowed && !isEffectivelySplit
    }
    var keySwipeEnabled: Bool = false {
        didSet {
            guard oldValue != keySwipeEnabled else { return }
            invalidateStaticKeys()
        }
    }
    var keySwipeRestSilent: Bool = false {
        didSet {
            if oldValue != keySwipeRestSilent && keySwipeEnabled { invalidateStaticKeys() }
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
            syncStripCorner()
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
    var candidateSlideArea: CandidateSlideArea = .space
    var rememberNumberPad: Bool = true
    var smartTargetLevel: SmartTargetLevel = .standard
    private var guessMemory = SmartTarget.GuessMemory()
    /// 全拼打字途中：大写键临时当「分词」用
    var separating: Bool = false {
        didSet {
            guard oldValue != separating else { return }
            invalidateStaticKeys()
        }
    }
    var spaceLongPressBehavior: SpaceLongPressBehavior = .moveCursor
    var expandKeypressArea: Bool = false
    var glideTypingEnabled: Bool = true
    var glideTypingAllowed: Bool = true
    var glideTypingTrail: Bool = true

    private func effectiveKeySwipeBinding(for letter: String) -> KeySwipeBinding? {
        guard keySwipeEnabled, let ch = letter.first else { return nil }
        return KeySwipeActions.effectiveBinding(for: ch, enabled: true, bindings: keySwipeBindings, restSilent: keySwipeRestSilent)
    }

    /// 对齐安卓 BaseKeyboard.swipeDirectionOf：即使关掉「滑动输入符号」，设了自定义下滑动作的键仍可向下滑触发
    /// 没有下滑符号的键（滑行布局），整个滑动都归滑行输入
    private func effectiveSwipeDirection(for letter: String, swipe: String) -> SwipeSymbolDirection {
        let binding = effectiveKeySwipeBinding(for: letter)
        // 「无动作」：这一滑不归按键管，留给滑行输入
        if binding == .command(.none) { return .disabled }
        if binding != nil {
            return swipeSymbolDirection == .disabled ? .down : swipeSymbolDirection
        }
        return swipe.isEmpty ? .disabled : swipeSymbolDirection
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
    private static let cursorLineStep: CGFloat = 22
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
        /// 选中后直接上屏，不经 Rime
        case directItems([String])
        case periodGrid([String])
        case commaMenu([CommaMenuAction])
        case inputModePicker([InputModeChoice])
    }

    private enum TouchMode {
        case normal
        case swipeSymbol(String)
        /// 滑出来的内容直接上屏，不经 Rime（注音的 q、仓颉的 q 都是编码键）
        case swipeDirect(String)
        case swipeBinding(KeySwipeBinding)
        case popupActive(PopupContext)
        case longPressConsumed
        case repeating
        case spaceCursor
        case candidateSlide
        case spaceCursorPad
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
        var swipeAccumY: CGFloat = 0
        var backspaceTotalSteps: Int = 0
        var backspaceSwipeStarted: Bool = false
        var symbolSlideMoved: Bool = false
        var symbolSlideChorded: Bool = false
        var symbolSlideHitIndex: Int? = nil
        /// 盲打纠正之前，手指实际按到的字母
        var hitLetter: Character?
        /// 从这个键开始可以左右滑选候选词；nil 表示不行
        var candidateSlide: CandidateSlideTracker? = nil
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

    // 触控板与 iPad 双指手势状态（长按空格进入，或 iPad 双指同向滑 / 按住 0.3 秒转光标 / 反向拉开分体 / 捏合合回）
    private var isCursorPadActive: Bool = false
    private let tabletGestureEngine = TabletTwoFingerGestureEngine()
    private var padTrackedTouches: [UITouch] = []
    /// 双指观察期间第一根手指的字母暂不提交（见 touchesBegan）；手指全部松开后复位
    private var twoFingerDeferredCommit = false
    private var padFirstDownTimestamp: TimeInterval = 0
    private var twoFingerHoldTimer: Timer?
    private var splitGapRect: CGRect = .zero

    private func syncTabletGestureConfig() {
        tabletGestureEngine.cursorEnabled = ipadTwoFingerCursorEnabled
        tabletGestureEngine.splitGestureEnabled = isPadDevice && bounds.width >= KeyboardLayout.minimumWidthForSplit
        tabletGestureEngine.isCurrentlySplit = ipadSplitKeyboardEnabled
        tabletGestureEngine.downForKeys = keySwipeEnabled
        tabletGestureEngine.sensitivity = ipadGestureSensitivity
        // 赶在第二根手指的长按气泡/退格连删前进入光标模式（longPressDelay 最低 100ms，留 20ms 余量）
        let longPressMs = Int64((longPressDelay * 1000.0).rounded())
        tabletGestureEngine.holdToCursorMs = max(80, min(300, longPressMs - 20))
    }

    /// 双指手势观察期：取消已按下手指尚未触发的长按气泡与退格连删，避免第二根手指落下后第一根手指抢先弹气泡或连删
    private func cancelPendingLongPressAndRepeat() {
        for (_, state) in activeTouches {
            state.invalidateTimers()
        }
    }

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
        syncStripCorner()
        numberStrip.onPressDown = { [weak self] in
            guard let self else { return }
            self.delegate?.keyboardViewDidPressDown(self, kind: .commit(""))
        }
        numberStrip.onSelectSymbol = { [weak self] symbol in
            guard let self else { return }
            if self.showsT9 && !self.syllables.isEmpty {
                self.delegate?.keyboardView(self, didPickSyllable: symbol)
            } else {
                self.delegate?.keyboardView(self, didCommitDirect: symbol)
            }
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

        // 地球键的触摸交给系统：键盘控制器把它接到 handleInputModeList(from:with:)，
        // 点按切到下一个键盘，长按弹出系统的键盘列表（iPad、带 Home 键的 iPhone 上用）
        globeControl.backgroundColor = .clear
        globeControl.isHidden = true
        globeControl.isAccessibilityElement = true
        globeControl.accessibilityLabel = "切换键盘"
        globeControl.addTarget(self, action: #selector(globeControlTouchDown), for: .touchDown)
        addSubview(globeControl)
    }

    /// 盖在地球键上的透明控件（见 init）；没有地球键时隐藏
    let globeControl = UIControl()

    @objc private func globeControlTouchDown() {
        delegate?.keyboardViewDidPressDown(self, kind: .globe)
    }

    private func updateGlobeControl() {
        if let globe = keys.first(where: { $0.kind == .globe }), !isCursorPadActive {
            globeControl.frame = globe.frame
            globeControl.isHidden = false
            bringSubviewToFront(globeControl)
        } else {
            globeControl.isHidden = true
        }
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

    private func updateStripItems() {
        syncStripCorner()
        if !showsT9 {
            numberStrip.setItems(KeyboardPresets.numberStripItems)
        } else if syllables.isEmpty {
            numberStrip.setItems(T9Syllables.punctuation.map { ($0, $0) }, fontSize: 20)
        } else {
            numberStrip.setItems(syllables.map { ($0, $0) }, fontSize: 17)
        }
        accessibilityKeys = nil
    }

    func relayout() {
        metricsDirty = false
        let top = layoutMetrics.candidateBarHeight + layoutMetrics.topInset
        let splitRatio = layerSplitGapRatio
        let customRows = isAsciiMode ? customLetterRows : nil
        splitGapRect = KeyboardLayout.splitGapRect(
            width: bounds.width,
            top: top,
            splitGapRatio: splitRatio,
            metrics: layoutMetrics
        )
        syncTabletGestureConfig()
        keys = KeyboardLayout.keys(
            for: layer_,
            board: board,
            width: bounds.width,
            top: top,
            showGlobe: showGlobe,
            showLangSwitchKey: showLangSwitchKey,
            letterLayout: effectiveLetterLayout,
            customLetterRows: customRows,
            useSemicolonOnL: usesSemicolonOnL,
            splitGapRatio: splitRatio,
            splitTwins: splitTwins,
            padNative: isPadDevice && ipadNativeLayout,
            widePunct: numberPadWidePunct,
            t9ReturnPosition: t9ReturnPosition,
            splitSymbolNumber: splitSymbolNumber,
            swapSymbolNumber: swapSymbolNumber,
            splitKeyShape: splitKeyShape,
            compactEnglish: isAsciiMode && compactEnglish,
            useChinesePunct: effectiveChineseSymbolPunct,
            metrics: layoutMetrics
        )
        if layer_ == .numbers || showsT9 {
            updateStripItems()
            numberStrip.frame = KeyboardLayout.numberStripFrame(
                width: bounds.width,
                top: top,
                splitGapRatio: splitRatio,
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
        updateGlobeControl()
        invalidateStaticKeys()
    }

    /// 获取当前字母层的键位几何（26 键中心与中位键宽/键高，对齐安卓 BaseKeyboard.glideGeometry）
    func currentGlideGeometry() -> GlideTyping.Geometry? {
        if let cached = cachedGlideGeometry { return cached }
        guard layer_ == .letters, board.hasAllLetters else { return nil }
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
                if present[idx] { continue } // 分开后右半边重复的 G、V：以左边那个为准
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

    /// 点在右半边重复的字母上时，换算成点在左边原来那个键的同一处，免得纠错以为按偏了很远
    private func untwinned(_ p: CGPoint) -> CGPoint {
        guard layer_ == .letters, let i = letterKeyIndex(at: p), let c = Self.asciiLetter(keys[i].kind),
              let left = keys.first(where: { Self.asciiLetter($0.kind) == c }) else { return p }
        return CGPoint(x: p.x + left.frame.midX - keys[i].frame.midX, y: p.y)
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
        accessibilityKeys = nil
        renderStaticKeysIfNeeded()
    }

    // MARK: 旁白

    /// 键面是整张画出来的，旁白（VoiceOver）看不见单个键，要自己报名字。系统来问时才生成
    private var accessibilityKeys: [Any]?

    override var accessibilityElements: [Any]? {
        get {
            if let list = accessibilityKeys { return list }
            var list: [Any] = keys.compactMap { key in
                if key.kind == .globe { return nil }
                let e = UIAccessibilityElement(accessibilityContainer: self)
                e.accessibilityFrameInContainerSpace = key.frame
                e.accessibilityLabel = spokenName(key.kind)
                e.accessibilityTraits = .keyboardKey
                return e
            }
            if !globeControl.isHidden { list.append(globeControl) }
            if !numberStrip.isHidden { list.append(numberStrip) }
            accessibilityKeys = list
            return list
        }
        set {}
    }

    private func spokenName(_ kind: KeyKind) -> String {
        switch kind {
        case .letter(let ch, _): return displayLetter(ch)
        case .punct(let s, _), .commit(let s): return s
        case .code(let cap, let key, _):
            // 笔画念名字（横、竖……），九键把数字也念出来
            if board == .stroke, let name = keys.first(where: { $0.kind == kind })?.note { return name }
            return board == .t9 && key != "'" ? "\(key)，\(cap)" : cap
        case .reset: return "重输"
        case .shift where separating && shift == .off: return "分词"
        case .shift: return shift == .off ? "大写" : shift == .once ? "大写，已打开" : "大写，已锁定"
        case .backspace: return "退格"
        case .layer(let target, let label, _):
            switch target {
            case .letters: return "返回字母键盘"
            case .numbers: return "数字键盘"
            default: return label == "=\\<" ? "更多符号" : "符号"
            }
        case .langSwitch: return isAsciiMode ? "切换到中文" : "切换到英文"
        case .globe: return "切换键盘"
        case .space, .miniSpace: return "空格"
        case .dismiss: return "收起键盘"
        case .ret:
            if case .text(let t) = delegate?.returnKeyLabel ?? .icon(.keyboardReturn) { return t }
            return "回车"
        }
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
        let wasPad = isCursorPadActive
        for (_, state) in activeTouches {
            state.invalidateTimers()
            if case .backspaceSwipeLeft = state.mode {
                delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
            }
        }
        activeTouches.removeAll()
        twoFingerDeferredCommit = false
        symbolSlideTouch = nil
        twoFingerHoldTimer?.invalidate()
        twoFingerHoldTimer = nil
        padTrackedTouches.removeAll()
        tabletGestureEngine.reset()
        if wasPad {
            setCursorPadActive(false, animated: false)
            delegate?.keyboardViewDidEndCursorPad(self)
        }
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

    /// 进入 / 离开触控板模式：保留键帽轮廓，键帽文字与图标像 Apple 默认键盘一样平滑淡出
    private func setCursorPadActive(_ active: Bool, animated: Bool = true) {
        guard isCursorPadActive != active else { return }
        isCursorPadActive = active
        staticKeysDirty = true
        updateGlobeControl()
        let useAnim = animated && !SharedSettings.shared.disableAnimation
        if useAnim {
            UIView.transition(
                with: staticKeysImageView,
                duration: 0.14,
                options: [.transitionCrossDissolve, .allowUserInteraction, .beginFromCurrentState]
            ) {
                self.renderStaticKeysIfNeeded()
            }
            if !numberStrip.isHidden {
                UIView.animate(withDuration: 0.14, delay: 0, options: [.beginFromCurrentState, .allowUserInteraction]) {
                    self.numberStrip.alpha = active ? 0.18 : 1.0
                }
            }
        } else {
            renderStaticKeysIfNeeded()
            if !numberStrip.isHidden {
                numberStrip.alpha = active ? 0.18 : 1.0
            }
        }
    }

    /// 进入双指触控板时中止普通按键触摸与滑行（绝不提交已按下的键）
    private func abortActiveTouchesForCursorPad() {
        for (_, state) in activeTouches {
            state.invalidateTimers()
            releaseRipple(id: state.rippleId)
            previewPool.dismiss(id: state.previewId, immediate: true)
            if case .backspaceSwipeLeft = state.mode {
                delegate?.keyboardView(self, didEndBackspaceSwipe: true, totalSteps: state.backspaceTotalSteps)
            } else if case .symbolSlide = state.mode {
                finishSymbolSlide(state, released: false, endTimestamp: ProcessInfo.processInfo.systemUptime)
            } else if case .popupActive = state.mode {
                dismissActivePopup(animated: false)
            }
        }
        activeTouches.removeAll()
        twoFingerDeferredCommit = false
        symbolSlideTouch = nil
        if glideState == .gliding {
            finishGlide(commit: false)
        } else {
            glideState = .idle
            glideTouch = nil
        }
        scrimFrostView.hide()
        popupView.dismiss(animated: false)
        syncEffectsOverlay()
    }

    /// iPad 双指手势触摸拦截（iPhone 上直接返回 false，不走任何平板逻辑）；
    /// 返回 `true` 表示已由双指手势接管，不再走按键分发。
    private func handleTwoFingerPad(action: TabletTwoFingerGestureEngine.Action, touches: Set<UITouch>) -> Bool {
        guard isPadDevice else { return false }
        if layer_ == .numbers || symbolSlideTouch != nil || glideState == .gliding {
            if !padTrackedTouches.isEmpty || tabletGestureEngine.isWatching || tabletGestureEngine.isCursorActive {
                cancelTwoFingerHoldTimer()
                padTrackedTouches.removeAll()
                tabletGestureEngine.reset()
            }
            return false
        }
        syncTabletGestureConfig()

        let nowMs = Int64((ProcessInfo.processInfo.systemUptime * 1000.0).rounded())

        switch action {
        case .down:
            padTrackedTouches.removeAll { $0.phase == .ended || $0.phase == .cancelled }
            if padTrackedTouches.isEmpty {
                padFirstDownTimestamp = touches.map(\.timestamp).min() ?? ProcessInfo.processInfo.systemUptime
            }
            for t in touches where !padTrackedTouches.contains(t) {
                padTrackedTouches.append(t)
            }
            let xs = padTrackedTouches.map { Double($0.location(in: self).x) }
            let ys = padTrackedTouches.map { Double($0.location(in: self).y) }
            let mappedAction: TabletTwoFingerGestureEngine.Action = padTrackedTouches.count == 1 ? .down : .pointerDown
            let nowTs = touches.map(\.timestamp).max() ?? padFirstDownTimestamp
            let sinceMs = Int64(max(0, (nowTs - padFirstDownTimestamp) * 1000.0))
            let res = tabletGestureEngine.onEvent(
                action: mappedAction,
                xs: xs,
                ys: ys,
                sinceFirstDownMs: sinceMs,
                nowMs: nowMs
            )
            if mappedAction == .pointerDown && tabletGestureEngine.isWatching {
                // 第二根手指落下进入双指观察态：立刻取消第一根手指待触发的长按气泡 / 退格连删
                cancelPendingLongPressAndRepeat()
                if ipadTwoFingerCursorEnabled {
                    scheduleTwoFingerHoldTimer()
                } else {
                    cancelTwoFingerHoldTimer()
                }
            } else if !tabletGestureEngine.isWatching {
                cancelTwoFingerHoldTimer()
            }
            return res == .swallow

        case .move:
            guard !padTrackedTouches.isEmpty else { return false }
            let xs = padTrackedTouches.map { Double($0.location(in: self).x) }
            let ys = padTrackedTouches.map { Double($0.location(in: self).y) }
            let res = tabletGestureEngine.onEvent(
                action: .move,
                xs: xs,
                ys: ys,
                sinceFirstDownMs: 0,
                nowMs: nowMs
            )
            if !tabletGestureEngine.isWatching {
                cancelTwoFingerHoldTimer()
            }
            return applyTabletGestureResult(res)

        case .pointerUp, .upOrCancel:
            cancelTwoFingerHoldTimer()
            for t in touches {
                padTrackedTouches.removeAll { $0 === t }
            }
            let mappedAction: TabletTwoFingerGestureEngine.Action = (action == .upOrCancel || padTrackedTouches.isEmpty) ? .upOrCancel : .pointerUp
            let xs = padTrackedTouches.map { Double($0.location(in: self).x) }
            let ys = padTrackedTouches.map { Double($0.location(in: self).y) }
            let res = tabletGestureEngine.onEvent(
                action: mappedAction,
                xs: xs,
                ys: ys,
                sinceFirstDownMs: 0,
                nowMs: nowMs
            )
            return applyTabletGestureResult(res)

        case .pointerDown, .tick:
            return false
        }
    }

    private func scheduleTwoFingerHoldTimer() {
        twoFingerHoldTimer?.invalidate()
        let delay = TimeInterval(tabletGestureEngine.holdToCursorMs) / 1000.0
        twoFingerHoldTimer = Timer.scheduledTimer(withTimeInterval: delay, repeats: false) { [weak self] _ in
            guard let self, self.isPadDevice, self.padTrackedTouches.count == 2 else { return }
            let xs = self.padTrackedTouches.map { Double($0.location(in: self).x) }
            let ys = self.padTrackedTouches.map { Double($0.location(in: self).y) }
            let nowMs = Int64((ProcessInfo.processInfo.systemUptime * 1000.0).rounded())
            let res = self.tabletGestureEngine.onEvent(
                action: .tick,
                xs: xs,
                ys: ys,
                sinceFirstDownMs: 0,
                nowMs: nowMs
            )
            _ = self.applyTabletGestureResult(res)
        }
    }

    private func cancelTwoFingerHoldTimer() {
        twoFingerHoldTimer?.invalidate()
        twoFingerHoldTimer = nil
    }

    /// 双指观察期间暂缓提交的字母：某根手指松开时，先把比它更早按下的键按顺序补上（两指快打不丢字、不颠倒）
    private func commitDeferredTouches(before startTime: TimeInterval) {
        let earlier = activeTouches
            .filter { pair in
                if case .normal = pair.value.mode, isFastTypable(pair.value.keyKind) {
                    return pair.value.startTime < startTime
                }
                return false
            }
            .sorted { $0.value.startTime < $1.value.startTime }
        for (otherTouch, otherState) in earlier {
            commitNormal(otherState)
            otherState.invalidateTimers()
            releaseRipple(id: otherState.rippleId)
            previewPool.dismiss(id: otherState.previewId, immediate: false)
            activeTouches[otherTouch] = nil
        }
    }

    private func applyTabletGestureResult(_ res: TabletTwoFingerGestureEngine.Result) -> Bool {
        switch res {
        case .cursorStart:
            cancelTwoFingerHoldTimer()
            abortActiveTouchesForCursorPad()
            setCursorPadActive(true)
            delegate?.keyboardViewDidTriggerSelectionHaptic(self)
            delegate?.keyboardViewDidBeginCursorPad(self)
            return true
        case .cursorMove(let dx, let dy):
            delegate?.keyboardView(self, didMoveCursorX: dx, y: dy)
            delegate?.keyboardViewDidTriggerRepeatHaptic(self)
            return true
        case .cursorEnd:
            cancelTwoFingerHoldTimer()
            setCursorPadActive(false)
            delegate?.keyboardViewDidEndCursorPad(self)
            return true
        case .splitOpen:
            cancelTwoFingerHoldTimer()
            abortActiveTouchesForCursorPad()
            delegate?.keyboardViewDidTriggerSelectionHaptic(self)
            delegate?.keyboardView(self, didRequestSplitKeyboard: true)
            return true
        case .splitClose:
            cancelTwoFingerHoldTimer()
            abortActiveTouchesForCursorPad()
            delegate?.keyboardViewDidTriggerSelectionHaptic(self)
            delegate?.keyboardView(self, didRequestSplitKeyboard: false)
            return true
        case .swallow:
            return true
        case .ignore:
            return false
        }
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
        if key.roundedCorners != nil { return 0 }
        return baseCornerRadius(for: key)
    }

    private func keyPath(for key: Key) -> UIBezierPath {
        guard let corners = key.roundedCorners, !corners.isEmpty else {
            return UIBezierPath(roundedRect: key.frame, cornerRadius: cornerRadius(for: key))
        }
        let r = baseCornerRadius(for: key)
        return UIBezierPath(roundedRect: key.frame, byRoundingCorners: corners, cornerRadii: CGSize(width: r, height: r))
    }

    private func baseCornerRadius(for key: Key) -> CGFloat {
        let surface: KeyboardLayoutMetrics.KeyCornerSurface = showsT9 ? .t9 : (layer_ == .numbers && board == .t9 ? .numbers : .regular)
        return KeyboardLayoutMetrics.keyCornerRadius(
            surface: surface,
            isPill: key.isPill,
            keyPillShape: keyPillShape,
            letterRadiusOverride: keyCornerRadiusOverride,
            gridRadiusOverride: gridCornerRadius,
            keyHeight: key.frame.height,
            keyboardWidth: bounds.width
        )
    }

    private func showsPreview(_ kind: KeyKind) -> Bool {
        guard popupOnKeyPress, layer_ != .numbers, !showsT9 else { return false }
        switch kind {
        case .letter, .punct, .commit, .code: return true
        default: return false
        }
    }

    /// 原生（无色）主题下，搜索 / 前往 / 发送 / 完成等动作型回车键用系统蓝（iOS 27 同屏实测：浅色 rgb(52,120,246)，深色 rgb(0,122,255)）；
    /// 普通换行、正在组字、输入框为空而回车不可用时保持中性色
    private func nativeActionReturnColor(dark: Bool) -> UIColor? {
        guard SharedSettings.shared.effectiveThemeStyle == .nativeNeutral,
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

    /// iPad 系统键盘的功能键比字母键深一档（iPhone 上两种同色）；自己选了主题色的照主题
    private func padFunctionColor(for key: Key, dark: Bool) -> UIColor? {
        guard isPadDevice, ipadNativeLayout, layoutMetrics.isPad, SharedSettings.shared.effectiveThemeStyle == .nativeNeutral else { return nil }
        switch key.variant {
        case .normal: return nil
        case .altForeground, .alternative, .accent:
            return dark ? UIColor(white: 0.17, alpha: 1) : UIColor(red: 171 / 255, green: 177 / 255, blue: 189 / 255, alpha: 1)
        }
    }

    /// 字母键上标什么：默认只标第一行的数字，也可以把每个键滑出来的符号都标上
    private func letterHint(_ key: Key, swipe: String) -> String? {
        switch punctuationPosition {
        case .none: return nil
        case .topRight: return key.cornerHint
        case .topRightAll, .bottom:
            // 底部只在竖屏显示：横屏的键矮，放不下
            if punctuationPosition == .bottom && layoutMetrics.isLandscape { return nil }
            // 五笔、仓颉键下面已经写了字根
            if punctuationPosition == .bottom && key.note != nil { return key.cornerHint }
            return key.cornerHint ?? (swipe.isEmpty ? nil : swipe)
        }
    }

    private func drawKey(_ key: Key, theme: IfboardTheme) {
        var r = key.frame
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
        if drawsKeyBackground && !theme.isDark && key.roundedCorners == nil {
            theme.keyShadow.setFill()
            UIBezierPath(roundedRect: r.offsetBy(dx: 0, dy: 1), cornerRadius: radius).fill()
        }

        var fill = fillColor(for: key.variant, theme: theme)
        var fg = foregroundColor(for: key.variant, theme: theme)
        if let pad = padFunctionColor(for: key, dark: theme.isDark) { fill = pad }
        if case .ret = key.kind, let blue = nativeActionReturnColor(dark: theme.isDark) {
            fill = blue
            fg = .white
        }
        if drawsKeyBackground {
            fill.setFill()
            let path = keyPath(for: key)
            path.fill()
            if keyBorder && keyBorderStroke {
                theme.divider.withAlphaComponent(theme.isDark ? 0.55 : 0.72).setStroke()
                path.lineWidth = 0.75
                path.stroke()
            }
        }

        // 触控板模式下只保留空白键帽，文字与图标全部淡出（对齐 Apple 默认键盘）
        if isCursorPadActive {
            return
        }

        // 键区被临时压矮（翻译栏展开、宿主遮挡）时，键帽上的文字和图标按高度等比缩小，不会溢出键帽
        // iPad 键帽大，文字和图标一起放大（labelScale，iPhone 为 1）
        let contentScale = min(1, layoutMetrics.keyContentScale) * max(1, layoutMetrics.labelScale)
        let scaled = abs(contentScale - 1) > 0.001
        let ctx = UIGraphicsGetCurrentContext()
        if scaled, let ctx {
            ctx.saveGState()
            ctx.translateBy(x: r.midX, y: r.midY)
            ctx.scaleBy(x: contentScale, y: contentScale)
            ctx.translateBy(x: -r.midX, y: -r.midY)
            // 放大时把范围反过来缩小，画完正好是键帽：不然右上角的小数字会被推到键外面
            if contentScale > 1 {
                r = r.insetBy(dx: r.width * (1 - 1 / contentScale) / 2, dy: r.height * (1 - 1 / contentScale) / 2)
            }
        }
        defer {
            if scaled { ctx?.restoreGState() }
        }

        let letterScale = CGFloat(letterScalePercent) / 100
        switch key.kind {
        case .letter(let ch, let swipe):
            let text = drawnLetter(ch)
            let isUpper = keepLettersUppercase || (shift != .off)
            let baseLetterSize: CGFloat = key.textSize ?? 25
            var font: UIFont
            if r.height < 40 {
                let compactRatio = max(0.74, min(1.0, r.height / 42.0))
                let sz = (isUpper ? min(baseLetterSize - 2.5, 21.5) : baseLetterSize) * compactRatio
                font = GboardFont.font(ofSize: sz * letterScale)
            } else {
                let normal = isUpper ? KeyStyle.uppercaseLetterFont : KeyStyle.letterFont
                font = letterScalePercent == 100 ? normal : GboardFont.font(ofSize: normal.pointSize * letterScale)
            }
            // 放大后最宽的 m 放不下时，所有字母一起缩到刚好放下，不能只有 m 变小
            let widest = font.pointSize * (isUpper ? KeyStyle.widestUppercaseRatio : KeyStyle.widestLowercaseRatio)
            if widest > r.width - 3 { font = GboardFont.font(ofSize: font.pointSize * (r.width - 3) / widest) }
            // 五笔键名写在字母下面，字母让出一点位置
            let noteLift: CGFloat = key.note == nil ? 0 : -min(5, r.height * 0.11)
            if let note = key.note { drawNote(note, in: r, color: theme.candidateComment) }
            if let customAction = effectiveKeySwipeBinding(for: ch) {
                // 对齐安卓 AltTextKeyView.setHint(text, action = true)：动作名放右上角小字，主字母下移避免压字
                let actionText = customAction.short
                let yOff = key.note == nil ? min(5.5, r.height * 0.13) : 0
                drawText(text, in: r, font: font, color: fg, yOffset: yOff, inset: 3)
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
            } else if let hint = letterHint(key, swipe: swipe) {
                // 对齐安卓 AltTextKeyView：第 1 行右上角 10.5pt 数字提示（或微软/搜狗/紫光 L 键 ; 提示），主字母略下移
                let atBottom = punctuationPosition == .bottom && !key.hintAbove
                let yOff = atBottom ? -min(6, r.height * 0.12) : key.hintAbove ? (key.note == nil ? r.height * 0.14 : 2) : key.note == nil ? min(2.5, r.height * 0.06) : noteLift
                drawText(text, in: r, font: font, color: fg, yOffset: yOff, inset: 3)
                let hintAttrs: [NSAttributedString.Key: Any] = [
                    .font: KeyStyle.topRowHintFont,
                    .foregroundColor: theme.candidateComment,
                ]
                let hintSize = (hint as NSString).size(withAttributes: hintAttrs)
                let hp = key.hintAbove
                    ? CGPoint(x: r.midX - hintSize.width / 2, y: r.minY + 2.5)
                    : atBottom ? CGPoint(x: r.midX - hintSize.width / 2, y: r.maxY - hintSize.height - 1.5)
                    : CGPoint(x: r.maxX - hintSize.width - 4, y: r.minY + 1.5)
                (hint as NSString).draw(at: hp, withAttributes: hintAttrs)
            } else {
                drawText(text, in: r, font: font, color: fg, yOffset: noteLift, inset: 3)
            }

        case .code(let cap, _, _):
            let compact = r.height < 40 ? max(0.74, r.height / 42) : 1
            let font = GboardFont.font(ofSize: (key.textSize ?? 20) * compact * letterScale)
            var yOff: CGFloat = 0
            if let note = key.note {
                drawNote(note, in: r, color: theme.candidateComment)
                yOff = -min(5, r.height * 0.11)
            } else if key.cornerHint != nil {
                yOff = min(2.5, r.height * 0.06)
            }
            drawText(cap, in: r, font: font, color: fg, yOffset: yOff)
            if let hint = key.cornerHint {
                let attrs: [NSAttributedString.Key: Any] = [
                    .font: KeyStyle.topRowHintFont, .foregroundColor: theme.candidateComment,
                ]
                let size = (hint as NSString).size(withAttributes: attrs)
                (hint as NSString).draw(at: CGPoint(x: r.maxX - size.width - 4, y: r.minY + 1.5), withAttributes: attrs)
            }

        case .reset:
            drawText("重输", in: r, font: GboardFont.font(ofSize: key.textSize ?? 17), color: fg, yOffset: 0)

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
                // 对齐安卓 TextKeyboard / GboardSymbolKeyboard：空格键显示当前方案名或当前外语/英文布局名 + 3pt 签名圆点
                var label = isAsciiMode ? (activeSpaceLabel ?? "English") : activeSchema.displayName
                var attrs: [NSAttributedString.Key: Any] = [
                    .font: KeyStyle.spaceLabelFont,
                    .foregroundColor: fg,
                ]
                var size = (label as NSString).size(withAttributes: attrs)
                let dotSize: CGFloat = 3.0
                let dotGap: CGFloat = 5.0
                // 横屏分开、两侧留白时空格键窄：先换短名字，还放不下再缩小
                let room = r.width - 12 - dotGap - dotSize
                if size.width > room, !isAsciiMode {
                    label = activeSchema.shortName
                    size = (label as NSString).size(withAttributes: attrs)
                }
                if size.width > room {
                    attrs[.font] = GboardFont.font(ofSize: KeyStyle.spaceLabelFont.pointSize * max(0.6, room / size.width))
                    size = (label as NSString).size(withAttributes: attrs)
                }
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

        case .dismiss:
            let config = UIImage.SymbolConfiguration(pointSize: 19, weight: .regular)
            if let image = UIImage(systemName: "keyboard.chevron.compact.down", withConfiguration: config)?
                .withTintColor(fg, renderingMode: .alwaysOriginal) {
                image.draw(at: CGPoint(x: r.midX - image.size.width / 2, y: r.midY - image.size.height / 2))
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

        case .shift where separating && shift == .off:
            drawText("分词", in: r, font: KeyStyle.functionFont, color: fg)

        case .shift:
            let icon: MaterialIcon = shift == .locked ? .capslockLock : shift == .once ? .capslockOnce : .capslockNone
            MaterialIcons.draw(icon, centeredIn: r, size: min(27, r.height * 0.70), color: fg)

        case .backspace:
            MaterialIcons.draw(.backspace, centeredIn: r, size: min(36, r.height * 0.82), color: fg)

        case .langSwitch:
            drawText(isAsciiMode ? "英" : "中", in: r, font: KeyStyle.langSwitchFont, color: fg)

        case .globe:
            MaterialIcons.draw(.language, centeredIn: r, size: min(24, r.height * 0.66), color: fg)
        }
    }

    /// 键面下方的小字（五笔键名、笔画名）
    private func drawNote(_ note: String, in r: CGRect, color: UIColor) {
        let font = GboardFont.font(ofSize: r.height < 40 ? 8.5 : 10)
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        let size = (note as NSString).size(withAttributes: attrs)
        (note as NSString).draw(at: CGPoint(x: r.midX - size.width / 2, y: r.maxY - size.height - 1.5), withAttributes: attrs)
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
        if keepLettersUppercase || shift != .off {
            return isAsciiMode ? KeyboardCatalog.uppercaseChar(c, locale: activeLocale) : c.uppercased()
        }
        return c.lowercased()
    }

    func displayLetter(_ c: String) -> String {
        if shift != .off {
            return isAsciiMode ? KeyboardCatalog.uppercaseChar(c, locale: activeLocale) : c.uppercased()
        }
        return c.lowercased()
    }

    /// inset：文字放不下时两边一共至少留多少
    private func drawText(_ s: String, in r: CGRect, font: UIFont, color: UIColor, yOffset: CGFloat = 0, inset: CGFloat = 5) {
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        var size = (s as NSString).size(withAttributes: attrs)
        if size.width > r.width - inset + 0.01 {
            let scale = max(0.62, (r.width - inset) / size.width)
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

    /// 现在画的是 5×6 滑行布局（格子之间只隔 2pt）
    private var usesFiveRowGlideLayout: Bool {
        layer_ == .letters && effectiveLetterLayout.isFiveRowGlideLayout
            && splitGapRect.isEmpty && !(isAsciiMode && customLetterRows != nil)
    }

    private var activeRowGapForHitTest: CGFloat {
        if layer_ == .numbers || showsT9 {
            return layoutMetrics.numberRowGap
        }
        if usesFiveRowGlideLayout { return 2 }
        if layer_ == .letters && (board == .zhuyin || (isAsciiMode && customLetterRows?.count == 4)) {
            return min(layoutMetrics.rowGap, layoutMetrics.isLandscape ? 4.0 : 5.0)
        }
        return layoutMetrics.rowGap
    }

    private func keyIndex(at p: CGPoint, strict: Bool = false) -> Int? {
        guard p.y > KeyStyle.candidateBarHeight else { return nil }
        // iPad 分体模式下，点按中间空白区绝不误触任何按键（不做最近邻回退）
        if !splitGapRect.isEmpty && splitGapRect.contains(p) {
            return nil
        }
        if !numberStrip.isHidden && numberStrip.frame.contains(p) {
            return nil
        }
        let activeKeyGap = usesFiveRowGlideLayout ? 2
            : (layer_ == .numbers || showsT9) ? layoutMetrics.numberKeyGap : layoutMetrics.keyGap
        let activeRowGap = activeRowGapForHitTest
        if let i = keys.firstIndex(where: { $0.frame.insetBy(dx: -activeKeyGap / 2, dy: -activeRowGap / 2).contains(p) }) {
            return i
        }
        // 滑行布局两侧的键高矮不一，按最近的键算更准
        if expandKeypressArea && !usesFiveRowGlideLayout {
            // 将每行两端的空白并入该行最左或最右按键（对齐 expand_keypress_area）；不向分体中间空白延伸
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
        // 分体状态下只在同一半边里找最近邻，避免跨空白误触另一半
        if !splitGapRect.isEmpty {
            let onLeft = p.x < splitGapRect.midX
            let sideIndices = keys.indices.filter { idx in
                onLeft ? (keys[idx].frame.midX < splitGapRect.midX) : (keys[idx].frame.midX > splitGapRect.midX)
            }
            return sideIndices.min(by: { distSquared(keys[$0].frame, p) < distSquared(keys[$1].frame, p) })
        }
        return keys.indices.min(by: { distSquared(keys[$0].frame, p) < distSquared(keys[$1].frame, p) })
    }

    private func distSquared(_ r: CGRect, _ p: CGPoint) -> CGFloat {
        let dx = max(r.minX - p.x, 0, p.x - r.maxX)
        let dy = max(r.minY - p.y, 0, p.y - r.maxY)
        return dx * dx + dy * dy
    }

    private func isFastTypable(_ kind: KeyKind) -> Bool {
        switch kind {
        case .letter, .punct, .commit, .code: return true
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
        if case .letter(let startCh, let startSwipe) = state.keyKind {
            startSwipeDir = effectiveSwipeDirection(for: startCh, swipe: startSwipe)
        } else {
            startSwipeDir = swipeSymbolDirection
        }
        let matchesSwipeDir: Bool
        switch startSwipeDir {
        case .down: matchesSwipeDir = dy > 0
        case .up: matchesSwipeDir = dy < 0
        case .disabled: matchesSwipeDir = false
        }
        let sensMul = CGFloat(glideStartSensitivity.thresholdMultiplier)
        let isPureSymbolFlick = matchesSwipeDir &&
            dx <= 0.35 * CGFloat(g.keyW) * sensMul &&
            glidePathLen <= 1.45 * CGFloat(g.keyH) * sensMul

        if (over != nil && over != glideStartKeyIndex && !isPureSymbolFlick) ||
            dx > 0.42 * CGFloat(g.keyW) * sensMul ||
            glidePathLen > 1.55 * CGFloat(g.keyW) * sensMul {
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
        if handleTwoFingerPad(action: .down, touches: touches) {
            return
        }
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
            } else if isPadDevice && tabletGestureEngine.isWatching {
                // iPad 双指手势观察中（第二根手指紧跟着落下）：先不提交第一根手指的字母，
                // 等看出是移动光标 / 分体（两个键都作废）还是只是两指快打（松手时按落下顺序补上）
                twoFingerDeferredCommit = true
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

            guard let hitIdx = keyIndex(at: p) else { continue }
            let idx = smartKeyIndex(hit: hitIdx, at: p)
            let key = keys[idx]

            // 在字母层按下 ?123 或拆分后的「符」：
            // - 若开启「?123 / 符 打开分类符号面板」（且未走 rememberNumberPad 进数字页），直接回调打开分类符号面板；
            // - 否则按下的瞬间立即切换到符号层并重绘，支持按住滑选符号。
            if layer_ == .letters, case .layer(.symbols1, let label, _) = key.kind {
                let openNumbers = (label == "?123") && rememberNumberPad && SharedSettings.shared.lastNumberPad
                if !openNumbers && symbolKeyOpensPicker {
                    delegate?.keyboardViewDidPressDown(self, kind: key.kind)
                    delegate?.keyboardViewDidRequestSymbolPanel(self)
                    continue
                }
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
                layer_ = openNumbers ? .numbers : .symbols1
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
            state.hitLetter = Self.asciiLetter(keys[hitIdx].kind)
            activeTouches[touch] = state
            beginKeyInteraction(touch: touch, state: state)

            // 字母层单指起始追踪滑行（若开启滑行输入、当前方案支持滑行、未处于分体状态且无其他手指在按）
            if layer_ == .letters && canStartGlideNow && activeTouches.count == 1,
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
        if handleTwoFingerPad(action: .move, touches: touches) {
            return
        }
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

            case .candidateSlide:
                _ = handleCandidateSlide(state, point: p)

            case .spaceCursorPad:
                handleSpaceCursorPadMove(state, deltaX: p.x - prev.x, deltaY: p.y - prev.y)

            case .backspaceSwipeLeft:
                handleBackspaceSwipeMove(state, point: p, deltaX: p.x - prev.x)

            case .backspaceSwipeUp:
                break

            case .normal, .swipeSymbol, .swipeDirect, .swipeBinding:
                if glideState == .tracking && touch === glideTouch {
                    glideAddMove(touch: touch, event: event, now: now)
                    glideCheckStart(state: state, now: now)
                    if glideState == .gliding {
                        continue
                    }
                }
                if handleCandidateSlide(state, point: p) { continue }
                handleNormalMove(touch: touch, state: state, point: p, prevPoint: prev)
            }
        }
        if slideLineActive || !ripples.isEmpty {
            syncEffectsOverlay()
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        if handleTwoFingerPad(action: .pointerUp, touches: touches) {
            return
        }
        for touch in touches {
            guard let state = activeTouches.removeValue(forKey: touch) else { continue }
            if twoFingerDeferredCommit, case .normal = state.mode {
                commitDeferredTouches(before: state.startTime)
            }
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

            case .swipeDirect(let text):
                previewPool.dismiss(id: state.previewId, immediate: false)
                delegate?.keyboardView(self, didSelectPopupText: text, directCommit: true)

            case .swipeBinding(let binding):
                previewPool.dismiss(id: state.previewId, immediate: false)
                delegate?.keyboardView(self, didTriggerKeySwipe: binding)

            case .longPressConsumed, .repeating, .spaceCursor:
                previewPool.dismiss(id: state.previewId, immediate: true)

            case .candidateSlide:
                delegate?.keyboardView(self, didEndCandidateSlide: true)

            case .spaceCursorPad:
                previewPool.dismiss(id: state.previewId, immediate: true)
                setCursorPadActive(false)
                delegate?.keyboardViewDidEndCursorPad(self)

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
            twoFingerDeferredCommit = false
            scrimFrostView.hide()
            if !popupView.isHidden {
                popupView.dismiss(animated: true)
            }
        }
        syncEffectsOverlay()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        if handleTwoFingerPad(action: .upOrCancel, touches: touches) {
            return
        }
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
            case .candidateSlide:
                delegate?.keyboardView(self, didEndCandidateSlide: false)
            case .spaceCursorPad:
                setCursorPadActive(false)
                delegate?.keyboardViewDidEndCursorPad(self)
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
            twoFingerDeferredCommit = false
            scrimFrostView.hide()
            popupView.dismiss(animated: false)
        }
        syncEffectsOverlay()
    }

    // MARK: 各按键按下与移动逻辑

    private static func asciiLetter(_ kind: KeyKind) -> Character? {
        guard case .letter(let ch, _) = kind, let c = ch.lowercased().first, c >= "a", c <= "z", ch.count == 1 else { return nil }
        return c
    }

    /// 手指刚按下：点在两个字母交界处时，猜一猜想按的是哪个
    private func smartKeyIndex(hit idx: Int, at p: CGPoint) -> Int {
        guard layer_ == .letters, board == .full, let hit = Self.asciiLetter(keys[idx].kind), !guessMemory.trusts(hit) else { return idx }
        let tuning: SmartTarget.Tuning
        switch smartTargetLevel {
        case .off: return idx
        case .standard: tuning = .standard
        case .strong: tuning = .strong
        }
        guard let context = delegate?.keyboardViewSmartTargetContext(self), let g = currentGlideGeometry(),
              let model = SmartTarget.model(for: context.mode) else { return idx }
        // 两个拇指交替快打时，上一个字母常常还没松手，也算在前面打的里
        let held = activeTouches.values
            .filter { if case .normal = $0.mode { return true } else { return false } }
            .sorted { $0.startTime < $1.startTime }
            .compactMap { Self.asciiLetter($0.keyKind) }
        let at = untwinned(p)
        let want = SmartTarget.resolve(
            hit: Int(hit.asciiValue! - 97), x: Float(at.x), y: Float(at.y), geometry: g,
            typed: context.typed + String(held), model: model, tuning: tuning
        )
        let letter = Character(UnicodeScalar(UInt8(want + 97)))
        guard letter != hit else { return idx }
        // 有两个一样的字母时挑离手指近的
        return keys.indices.filter { Self.asciiLetter(keys[$0].kind) == letter }
            .min { abs(keys[$0].frame.midX - p.x) < abs(keys[$1].frame.midX - p.x) } ?? idx
    }

    /// 按下的键能不能开始「左右滑选候选词」：空格总可以；整个键盘时字母键也行，但开着滑行输入就让给滑行
    private func canSlideCandidates(from kind: KeyKind) -> Bool {
        guard candidateSlideArea != .off, layer_ == .letters else { return false }
        switch kind {
        case .space: break
        case .letter, .code:
            guard candidateSlideArea == .keyboard, !(glideTypingEnabled && glideTypingAllowed) else { return false }
        default: return false
        }
        return delegate?.keyboardViewCanSlideCandidates(self) == true
    }

    /// 返回 true：这次移动归选候选词管
    private func handleCandidateSlide(_ state: TouchState, point p: CGPoint) -> Bool {
        guard var slide = state.candidateSlide else { return false }
        let changed = slide.move(to: p)
        if changed {
            if case .candidateSlide = state.mode {} else {
                state.invalidateTimers()
                state.mode = .candidateSlide
                previewPool.dismiss(id: state.previewId, immediate: true)
            }
            let shown = delegate?.keyboardView(self, didSlideToCandidate: slide.index) ?? CandidateSlideTracker.cancel
            slide.clamp(to: shown, x: p.x)
            delegate?.keyboardViewDidTriggerRepeatHaptic(self)
        }
        state.candidateSlide = slide
        return slide.active
    }

    private func beginKeyInteraction(touch: UITouch, state: TouchState) {
        if canSlideCandidates(from: state.keyKind) {
            state.candidateSlide = CandidateSlideTracker(start: state.startPoint)
        }
        switch state.keyKind {
        case .letter(let ch, let swipe):
            if showsPreview(state.keyKind) {
                showPreview(id: state.previewId, text: drawnLetter(ch), frame: state.keyFrame)
            }
            let includeSemi = usesSemicolonOnL
            let customLP = isAsciiMode ? customLongPressMap : nil
            let localeForCase = activeLocale
            scheduleLongPress(touch: touch, state: state) { [weak self] in
                guard let self else { return }
                let items: [String]
                if let extras = customLP?[ch.lowercased()], !extras.isEmpty {
                    var built: [String] = []
                    if swipe.count == 1 && swipe.first?.isNumber == true {
                        built.append(swipe)
                    }
                    let baseChar = self.shift != .off
                        ? KeyboardCatalog.uppercaseChar(ch, locale: localeForCase)
                        : ch.lowercased()
                    built.append(baseChar)
                    for ex in extras {
                        let rendered = self.shift != .off
                            ? KeyboardCatalog.uppercaseChar(ex, locale: localeForCase)
                            : ex
                        if !built.contains(rendered) {
                            built.append(rendered)
                        }
                    }
                    items = built
                } else {
                    items = KeyboardPresets.letterLongPressItems(for: ch, includeSemicolon: includeSemi)
                }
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
                    // 对齐安卓 CommaKey PopupMenuUi：剪贴板开启时 左剪贴板 / 中表情（默认聚焦）/ 右设置；关闭剪贴板时不显示剪贴板项
                    let actions: [CommaMenuAction]
                    let items: [PopupCandidatesView.ItemContent]
                    let focusIdx: Int
                    if FeatureAvailability.clipboardAvailable {
                        actions = [.clipboard, .emoji, .settings]
                        items = [.icon(.contentPaste), .icon(.sentimentSatisfied), .icon(.settings)]
                        focusIdx = 1
                    } else {
                        actions = [.emoji, .settings]
                        items = [.icon(.sentimentSatisfied), .icon(.settings)]
                        focusIdx = 0
                    }
                    self.activatePopup(
                        state: state,
                        context: .commaMenu(actions),
                        items: items,
                        style: .iconMenu(initialFocus: focusIdx)
                    )
                }
            } else {
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    guard let self else { return }
                    let isSpanish = self.isAsciiMode && self.activeLocale.identifier.lowercased().hasPrefix("es")
                    let keys = isSpanish ? KeyboardPresets.spanishPeriodGridKeys : KeyboardPresets.periodGridKeys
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

        case .code(let cap, let key, let swipe):
            if showsPreview(state.keyKind) {
                showPreview(id: state.previewId, text: cap, frame: state.keyFrame)
            }
            let items = KeyboardPresets.codeLongPressItems(cap: cap, key: key, swipe: swipe)
            if !items.isEmpty {
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    self?.activatePopup(
                        state: state,
                        context: .directItems(items),
                        items: items.map { .text($0) },
                        style: .keyboard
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
            case .moveCursor:
                scheduleLongPress(touch: touch, state: state) { [weak self] in
                    guard let self else { return }
                    state.mode = .spaceCursorPad
                    state.swipeAccumX = 0
                    state.swipeAccumY = 0
                    self.previewPool.dismiss(id: state.previewId, immediate: true)
                    self.releaseRipple(id: state.rippleId)
                    self.setCursorPadActive(true)
                    self.delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                    self.delegate?.keyboardViewDidBeginCursorPad(self)
                }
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
            // 滑行输入期间绝不触发按键下滑动作（第 4 条防误触）
            if glideState == .gliding { return }
            let effectiveDir = effectiveSwipeDirection(for: ch, swipe: swipe)
            if effectiveDir != .disabled {
                let triggerDist = CGFloat(swipeTriggerDistance.triggerThresholdPt)
                let revertDist = CGFloat(swipeTriggerDistance.revertThresholdPt)
                let isTrigger: Bool
                let isRevert: Bool
                switch effectiveDir {
                case .down:
                    isTrigger = dy >= triggerDist && dy > abs(dx) * 1.05
                    isRevert = dy < revertDist
                case .up:
                    isTrigger = -dy >= triggerDist && -dy > abs(dx) * 1.05
                    isRevert = -dy < revertDist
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

        case .code(let cap, _, let swipe):
            if !swipe.isEmpty && swipeSymbolDirection != .disabled {
                let along = swipeSymbolDirection == .up ? -dy : dy
                if along >= CGFloat(swipeTriggerDistance.triggerThresholdPt) && along > abs(dx) * 1.05 {
                    if case .normal = state.mode {
                        state.invalidateTimers()
                        state.mode = .swipeDirect(swipe)
                        delegate?.keyboardViewDidTriggerSelectionHaptic(self)
                    }
                    if popupOnKeyPress { previewPool.updateText(id: state.previewId, text: swipe) }
                    return
                }
                if along < CGFloat(swipeTriggerDistance.revertThresholdPt), case .swipeDirect = state.mode {
                    state.mode = .normal
                    if popupOnKeyPress { previewPool.updateText(id: state.previewId, text: cap) }
                    return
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

    private func handleSpaceCursorPadMove(_ state: TouchState, deltaX: CGFloat, deltaY: CGFloat) {
        state.swipeAccumX += deltaX
        state.swipeAccumY += deltaY
        let stepX = Self.spaceCursorStep
        let stepY = Self.cursorLineStep
        var dx = 0
        var dy = 0
        while abs(state.swipeAccumX) >= stepX {
            let dir = state.swipeAccumX > 0 ? 1 : -1
            state.swipeAccumX -= CGFloat(dir) * stepX
            dx += dir
            // 左右滑时手指难免带一点上下，别攒够了就跳一行
            state.swipeAccumY *= 0.8
        }
        while abs(state.swipeAccumY) >= stepY {
            let dir = state.swipeAccumY > 0 ? 1 : -1
            state.swipeAccumY -= CGFloat(dir) * stepY
            dy += dir
        }
        if dx != 0 || dy != 0 {
            delegate?.keyboardView(self, didMoveCursorX: dx, y: dy)
            delegate?.keyboardViewDidTriggerRepeatHaptic(self)
        }
    }

    private func drainSpaceCursorSteps(_ state: TouchState) {
        let step = Self.spaceCursorStep
        while abs(state.swipeAccumX) >= step {
            let dir = state.swipeAccumX > 0 ? 1 : -1
            state.swipeAccumX -= CGFloat(dir) * step
            delegate?.keyboardView(self, didMoveCursorX: dir, y: 0)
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
        // 每次长按都现读设置（主 App 改过「长按时可选的方案」会经钥匙串同步过来）
        let current = delegate?.currentInputModeChoice ?? .schema(.rimeIce)
        let choices = InputModeChoice.pickerChoices(
            enabled: SharedSettings.shared.pickerSchemas,
            active: activeSchema
        )
        let focusIdx = choices.firstIndex(of: current) ?? 0
        let items = choices.map { PopupCandidatesView.ItemContent.text($0.title) }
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

        if let c = Self.asciiLetter(effectiveKind) {
            guessMemory.typed(c, hit: state.hitLetter)
        } else if case .backspace = effectiveKind {
            guessMemory.erased()
        } else if case .shift = effectiveKind {} else {
            guessMemory.reset()
        }

        switch effectiveKind {
        case .letter(let ch, _):
            delegate?.keyboardView(self, didTapLetter: displayLetter(ch), rawPoint: untwinned(state.startPoint), geometry: currentGlideGeometry(), hit: state.hitLetter)
        case .code(let cap, let key, _):
            if key.isEmpty {
                delegate?.keyboardView(self, didCommitDirect: cap)
            } else {
                delegate?.keyboardView(self, didTapCode: shift == .off ? key : key.uppercased())
            }
        case .reset:
            delegate?.keyboardViewDidTapReset(self)
        case .punct(let raw, _):
            delegate?.keyboardView(self, didTapPunctuation: raw)
        case .commit(let sym):
            delegate?.keyboardView(self, didCommitDirect: sym)
        case .shift where separating && shift == .off:
            delegate?.keyboardView(self, didTapCode: "'")
        case .shift:
            delegate?.keyboardViewDidTapShift(self)
        case .backspace:
            delegate?.keyboardViewDidTapBackspace(self)
        case .layer(let target, _, _):
            if target == .symbols1 && symbolKeyOpensPicker {
                if layer_ != .letters {
                    SharedSettings.shared.lastNumberPad = false
                }
                layer_ = .letters
                delegate?.keyboardViewDidRequestSymbolPanel(self)
                return
            }
            // 只在符号页和九宫格之间换的时候记；九键自己的「123」不算
            if layer_ != .letters, target != .letters {
                SharedSettings.shared.lastNumberPad = (target == .numbers)
            }
            layer_ = target
        case .langSwitch:
            delegate?.keyboardViewDidTapLangSwitch(self)
        case .globe:
            delegate?.keyboardViewDidTapGlobe(self)
        case .space, .miniSpace:
            delegate?.keyboardViewDidTapSpace(self)
        case .ret:
            delegate?.keyboardViewDidTapReturn(self)
        case .dismiss:
            delegate?.keyboardViewDidTapDismiss(self)
        }
    }

    private func commitPopupSelection(context: PopupContext, index: Int) {
        switch context {
        case .letterItems(let items):
            guard index >= 0, index < items.count else { return }
            delegate?.keyboardView(self, didSelectPopupText: items[index], directCommit: false)

        case .directItems(let items):
            guard index >= 0, index < items.count else { return }
            delegate?.keyboardView(self, didSelectPopupText: items[index], directCommit: true)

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
