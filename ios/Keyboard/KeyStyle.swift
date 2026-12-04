import CoreText
import UIKit

/// Ifboard 键盘主题色板，支持三套配色：
/// 1. 原生（无色）：默认，采用 Apple 原生键盘中性灰/纯白配色（零色相）
/// 2. 安卓同款（Monet #769CDF）：与安卓 `ThemeMonet.kt` 默认静态 MD3 色板逐字节一致
/// 3. 自定义颜色：基于用户选定的种子色，按 Material Color Utilities HCT 算法生成浅/深两套 MD3 色板
struct IfboardTheme {
    let isDark: Bool

    let background: UIColor              // surfaceContainer
    let surfaceContainerHigh: UIColor    // surfaceContainerHigh
    let keyBackground: UIColor           // surfaceBright
    let keyText: UIColor                 // onSurface
    let candidateText: UIColor           // onSurface
    let candidateComment: UIColor        // onSurfaceVariant
    let altKeyBackground: UIColor        // secondaryContainer
    let altKeyText: UIColor              // onSecondaryContainer (= onSurfaceVariant)
    let accentKeyBackground: UIColor     // secondaryContainer (无色主题下可微调灰阶以区分回车)
    let accentKeyText: UIColor           // onSecondaryContainer
    let keyPressHighlight: UIColor       // onSurface @ 12% (light) / 20% (dark)
    let keyShadow: UIColor               // 0x16000000 (light) / 0x00000000 (dark)
    let popupBackground: UIColor         // surfaceBright
    let popupGlassBackground: UIColor    // surfaceBright @ 78%~82% (PopupKeyboardUi / PopupMenuUi)
    let popupGlassStroke: UIColor        // 0x1FFFFFFF (或浅色无色下的淡灰描边)
    let popupText: UIColor               // onSurface
    let divider: UIColor                 // surfaceBright / 中性灰
    let genericActiveBackground: UIColor // primary（无色主题下为中性深灰/近白）
    let genericActiveForeground: UIColor // onPrimary（无色主题下为纯白/深灰）
    let scrim: UIColor                   // 0x33000000 (PopupComponent scrim)
    let signatureDot: UIColor            // 空格键签名小圆点（无色主题中性灰，彩色主题陶土色）

    /// 安卓默认 Monet 种子色（#769CDF）
    static let androidDefaultSeedARGB: UInt32 = 0xFF769CDF

    // MARK: - 原生（无色）主题（严格无色相，按键/面板基准取自 iOS 27 原生键盘 e1e031b 实测值）

    static let nativeNeutralLight = IfboardTheme(
        isDark: false,
        background: color(0xFFE1E2E6),              // rgb(225,226,230)
        surfaceContainerHigh: color(0xFFD8D8D8),    // 纯中性灰
        keyBackground: color(0xFFFFFFFF),           // 纯白
        keyText: color(0xFF000000),                 // 纯黑
        candidateText: color(0xFF000000),
        candidateComment: color(0xFF636363),        // 中性深灰
        altKeyBackground: color(0xFFD4D4D4),        // 比纯白深一档的中性灰（功能键 / ?123）
        altKeyText: color(0xFF2C2C2C),              // 中性深灰文字
        accentKeyBackground: color(0xFFC8C8C8),     // 回车键：再深半档的中性灰，零色相
        accentKeyText: color(0xFF1C1C1C),
        keyPressHighlight: color(0x1F000000),       // 黑 @ 12%
        keyShadow: color(0x16000000),               // 浅色 1pt 柔和底影
        popupBackground: color(0xFFFFFFFF),
        popupGlassBackground: color(0xD1FFFFFF),    // 纯白 @ 82%
        popupGlassStroke: color(0x1F000000),        // 浅色中性描边
        popupText: color(0xFF000000),
        divider: color(0xFFC7C7C7),
        genericActiveBackground: color(0xFF3A3A3A), // 焦点圆 / 滑选连线 / 激活胶囊：深中性灰
        genericActiveForeground: color(0xFFFFFFFF), // 纯白
        scrim: color(0x33000000),
        signatureDot: color(0x733A3A3A)             // 无色主题下圆点同样保持中性灰
    )

    static let nativeNeutralDark = IfboardTheme(
        isDark: true,
        background: color(0xFF212121),              // rgb(33,33,33)
        surfaceContainerHigh: color(0xFF333333),    // 中性暗灰
        keyBackground: color(0xFF454545),           // rgb(69,69,69)
        keyText: color(0xFFFFFFFF),                 // 纯白
        candidateText: color(0xFFFFFFFF),
        candidateComment: color(0xFFA6A6A6),        // 中性浅灰
        altKeyBackground: color(0xFF303030),        // 比普通键深一档的中性灰（功能键 / ?123）
        altKeyText: color(0xFFE5E5E5),
        accentKeyBackground: color(0xFF5C5C5C),     // 回车键：比普通键浅一档的中性灰，零色相
        accentKeyText: color(0xFFFFFFFF),
        keyPressHighlight: color(0x33FFFFFF),       // 白 @ 20%
        keyShadow: .clear,
        popupBackground: color(0xFF454545),
        popupGlassBackground: color(0xD1454545),    // #454545 @ 82%
        popupGlassStroke: color(0x1FFFFFFF),
        popupText: color(0xFFFFFFFF),
        divider: color(0xFF555555),
        genericActiveBackground: color(0xFFE5E5E5), // 焦点圆 / 滑选连线 / 激活胶囊：近白中性色
        genericActiveForeground: color(0xFF1C1C1C), // 深灰文字
        scrim: color(0x33000000),
        signatureDot: color(0x80D4D4D4)             // 无色主题下圆点同样保持中性灰
    )

    // MARK: - 安卓同款 Monet (#769CDF) 主题

    static let androidMonetLight = makeMonet(seedARGB: androidDefaultSeedARGB, isDark: false)
    static let androidMonetDark = makeMonet(seedARGB: androidDefaultSeedARGB, isDark: true)

    /// 兼容旧引用名（默认指向当前激活主题对应浅/深色）
    static var light: IfboardTheme { current(dark: false) }
    static var dark: IfboardTheme { current(dark: true) }

    // 缓存当前配置生成的主题，避免 draw(_:) 每帧重复执行 HCT 求解
    private struct CacheKey: Equatable {
        let style: KeyboardThemeStyle
        let seedARGB: UInt32
        let isDark: Bool
    }
    private static var cachedLightKey: CacheKey?
    private static var cachedLightTheme: IfboardTheme?
    private static var cachedDarkKey: CacheKey?
    private static var cachedDarkTheme: IfboardTheme?

    static func current(dark: Bool) -> IfboardTheme {
        let s = SharedSettings.shared
        return theme(style: s.themeStyle, customSeedARGB: s.themeCustomSeedARGB, dark: dark)
    }

    static func theme(style: KeyboardThemeStyle, customSeedARGB: UInt32, dark: Bool) -> IfboardTheme {
        switch style {
        case .nativeNeutral:
            return dark ? nativeNeutralDark : nativeNeutralLight
        case .androidMonet:
            return dark ? androidMonetDark : androidMonetLight
        case .custom:
            let key = CacheKey(style: style, seedARGB: customSeedARGB | 0xFF000000, isDark: dark)
            if dark {
                if cachedDarkKey == key, let hit = cachedDarkTheme { return hit }
                let built = makeMonet(seedARGB: key.seedARGB, isDark: true)
                cachedDarkKey = key
                cachedDarkTheme = built
                return built
            } else {
                if cachedLightKey == key, let hit = cachedLightTheme { return hit }
                let built = makeMonet(seedARGB: key.seedARGB, isDark: false)
                cachedLightKey = key
                cachedLightTheme = built
                return built
            }
        }
    }

    /// 照安卓 `ThemeMonet.kt` + `Theme.kt`（`Theme.Monet` 构造器）的 MD3 角色映射构建主题。
    static func makeMonet(seedARGB: UInt32, isDark: Bool) -> IfboardTheme {
        let p = MaterialColorHct.monetPalette(seedARGB: seedARGB, isDark: isDark)
        let bg = color(p.surfaceContainer)
        let bright = color(p.surfaceBright)
        let fg = color(p.onSurface)
        let variant = color(p.onSurfaceVariant)
        let secondary = color(p.secondaryContainer)
        return IfboardTheme(
            isDark: isDark,
            background: bg,
            surfaceContainerHigh: color(p.surfaceContainerHigh),
            keyBackground: bright,
            keyText: fg,
            candidateText: fg,
            candidateComment: variant,
            altKeyBackground: secondary,
            altKeyText: variant,
            accentKeyBackground: secondary,
            accentKeyText: variant,
            keyPressHighlight: fg.withAlphaComponent(isDark ? 0.20 : 0.12),
            keyShadow: isDark ? .clear : color(0x16000000),
            popupBackground: bright,
            popupGlassBackground: bright.withAlphaComponent(0.78),
            popupGlassStroke: color(0x1FFFFFFF),
            popupText: fg,
            divider: bright,
            genericActiveBackground: color(p.primary),
            genericActiveForeground: color(p.onPrimary),
            scrim: color(0x33000000),
            signatureDot: color(0xB3D97757)
        )
    }

    static func color(_ argb: UInt32) -> UIColor {
        let a = CGFloat((argb >> 24) & 0xFF) / 255.0
        let r = CGFloat((argb >> 16) & 0xFF) / 255.0
        let g = CGFloat((argb >> 8) & 0xFF) / 255.0
        let b = CGFloat(argb & 0xFF) / 255.0
        return UIColor(red: r, green: g, blue: b, alpha: a)
    }
}

/// Google Sans（SIL OFL 1.1，随扩展打包并保留 `GoogleSans-OFL.txt`），与安卓 `GboardFont.kt` 一致。
/// 中文/CJK 字符自动由系统字体（PingFang SC）回退渲染。
enum GboardFont {
    private static let postScriptName = "GoogleSans-Regular"
    private static var registered = false
    private static var cache: [Int: UIFont] = [:]

    static func registerIfNeeded() {
        guard !registered else { return }
        registered = true
        if UIFont(name: postScriptName, size: 16) != nil {
            return
        }
        let bundle = Bundle(for: KeyboardView.self)
        let url = bundle.url(forResource: "google_sans", withExtension: "ttf")
            ?? bundle.url(forResource: "google_sans", withExtension: "ttf", subdirectory: "Resources")
            ?? Bundle.main.url(forResource: "google_sans", withExtension: "ttf")
            ?? Bundle.main.url(forResource: "google_sans", withExtension: "ttf", subdirectory: "Resources")
        if let url {
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
        }
    }

    static func font(ofSize size: CGFloat, weight: UIFont.Weight = .regular) -> UIFont {
        registerIfNeeded()
        if weight == .regular {
            let key = Int(round(size * 10))
            if let cached = cache[key] { return cached }
            let f = UIFont(name: postScriptName, size: size) ?? UIFont.systemFont(ofSize: size, weight: .regular)
            cache[key] = f
            return f
        }
        return UIFont(name: postScriptName, size: size) ?? UIFont.systemFont(ofSize: size, weight: weight)
    }
}

/// 尺寸常量（字母层/符号层行高、行距与顶部/底部边距保持既有真机对齐校准不变；数字层对齐安卓 NumberKeyboard 2.4dp 紧凑间距）。
enum KeyStyle {
    // ---- 字母层 & 符号层高度与边距常量（保持不变） ----
    static let rowHeight: CGFloat = 45
    static let rowGap: CGFloat = 11
    static let keyGap: CGFloat = 6.3
    static let sideInset: CGFloat = 6.7
    static let topInset: CGFloat = 4
    static let bottomInset: CGFloat = 0
    static let candidateBarHeight: CGFloat = 32

    // ---- 数字层专属尺寸（对齐安卓 NumberKeyboard KeyMarginOverride.dp = 2.4f，两倍边距 = 4.8pt） ----
    // 4 行键区总高度保持 213pt（4 * 45 + 3 * 11）不变，将节省的行距全部分配给按键高度：
    // numberRowHeight = (213 - 3 * 4.8) / 4 = 49.65pt
    static let keyAreaTotalHeight: CGFloat = 4 * rowHeight + 3 * rowGap
    static let numberRowGap: CGFloat = 4.8
    static let numberKeyGap: CGFloat = 4.8
    static let numberSideInset: CGFloat = 4.8
    static let numberRowHeight: CGFloat = (keyAreaTotalHeight - 3 * numberRowGap) / 4

    // ---- 安卓对齐的圆角（ThemePrefs.keyRadius = 7dp；窄屏 <380dp 按 KeyboardLayoutMetrics 收至 6dp） ----
    static let cornerRadius: CGFloat = 7

    static func keyCornerRadius(forWidth width: CGFloat) -> CGFloat {
        guard width > 0 else { return cornerRadius }
        return width < 380 ? 6.0 : 7.0
    }

    // ---- 安卓对齐的字体（Google Sans Regular，字号对照 KeyDefPreset / TextKeyboard / Popup） ----
    static var letterFont: UIFont { GboardFont.font(ofSize: 25) }
    static var uppercaseLetterFont: UIFont { GboardFont.font(ofSize: 21.5) }
    static var topRowHintFont: UIFont { GboardFont.font(ofSize: 10.5) }
    static var symbolFont: UIFont { GboardFont.font(ofSize: 26) }
    static var gbSymbolFont: UIFont { GboardFont.font(ofSize: 26.8) }
    static var numberPadFont: UIFont { GboardFont.font(ofSize: 30) }
    static var numberStripFont: UIFont { GboardFont.font(ofSize: 25.5) }
    static var functionFont: UIFont { GboardFont.font(ofSize: 19.5) }
    static var langSwitchFont: UIFont { GboardFont.font(ofSize: 17.5) }
    static var digitGridFont: UIFont { GboardFont.font(ofSize: 13.5) }
    static var spaceLabelFont: UIFont { GboardFont.font(ofSize: 13) }
    static var previewBubbleFont: UIFont { GboardFont.font(ofSize: 24) }
    static var popupKeyFont: UIFont { GboardFont.font(ofSize: 22) }
    static var candidateFont: UIFont { GboardFont.font(ofSize: 20) }
    static var candidateCommentFont: UIFont { GboardFont.font(ofSize: 11) }

    static func theme(_ dark: Bool) -> IfboardTheme {
        IfboardTheme.current(dark: dark)
    }

    /// 兼容旧调用的辅助颜色接口
    static func keyFill(_ dark: Bool, pressed: Bool) -> UIColor {
        let t = theme(dark)
        return pressed ? t.keyPressHighlight : t.keyBackground
    }

    static func text(_ dark: Bool) -> UIColor {
        theme(dark).keyText
    }

    static func panel(_ dark: Bool) -> UIColor {
        theme(dark).background
    }
}
