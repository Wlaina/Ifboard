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
    private(set) var genericActiveBackground: UIColor // primary（无色主题下为中性深灰/近白）
    private(set) var genericActiveForeground: UIColor // onPrimary（无色主题下为纯白/深灰）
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
        // 2026-12-05 与 iOS 27 原生键盘同屏截图逐像素对比：功能键（Shift / 删除 / 123 / 表情）与字母键同为纯白，
        // 按键底部没有阴影；回车键在搜索 / 前往 / 发送等输入框是系统蓝（见 KeyboardView.nativeActionReturnColor）
        altKeyBackground: color(0xFFFFFFFF),
        altKeyText: color(0xFF000000),
        accentKeyBackground: color(0xFFFFFFFF),
        accentKeyText: color(0xFF000000),
        keyPressHighlight: color(0x1F000000),       // 黑 @ 12%
        keyShadow: .clear,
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
        keyBackground: color(0xFF434343),           // rgb(67,67,67)，原生同屏实测
        keyText: color(0xFFFFFFFF),                 // 纯白
        candidateText: color(0xFFFFFFFF),
        candidateComment: color(0xFFA6A6A6),        // 中性浅灰
        altKeyBackground: color(0xFF434343),        // 功能键与字母键同色（原生同屏实测）
        altKeyText: color(0xFFFFFFFF),
        accentKeyBackground: color(0xFF434343),
        accentKeyText: color(0xFFFFFFFF),
        keyPressHighlight: color(0x33FFFFFF),       // 白 @ 20%
        keyShadow: .clear,
        popupBackground: color(0xFF434343),
        popupGlassBackground: color(0xD1434343),    // #434343 @ 82%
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
        let base = theme(style: s.effectiveThemeStyle, customSeedARGB: s.effectiveSeedARGB, dark: dark)
        // 自己挑了键盘颜色的保持原样，和安卓一样
        guard s.unifiedColor || (s.themeStyle != .custom && s.accentOnKeyboard) else { return base }
        let tones = s.appAccent.tones(dark: dark)
        return base.withAccent(color(tones.fill), on: color(tones.on))
    }

    private func withAccent(_ fill: UIColor, on: UIColor) -> IfboardTheme {
        var copy = self
        copy.genericActiveBackground = fill
        copy.genericActiveForeground = on
        return copy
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
    private struct FontKey: Hashable {
        let sizeTenths: Int
        let weightRaw: CGFloat
    }
    private static var cache: [FontKey: UIFont] = [:]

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

    /// 设置里选了「手机系统字体」
    private(set) static var usesSystem = SharedSettings.shared.keyFont == .system
    private static var widest: [String: CGFloat] = [:]

    /// 返回字体有没有真的换
    @discardableResult
    static func use(_ choice: KeyFontChoice) -> Bool {
        guard usesSystem != (choice == .system) else { return false }
        usesSystem = choice == .system
        cache.removeAll()
        widest.removeAll()
        return true
    }

    /// 这个字占字号的几成宽
    static func widthRatio(of text: String) -> CGFloat {
        if let hit = widest[text] { return hit }
        let ratio = (text as NSString).size(withAttributes: [.font: font(ofSize: 25)]).width / 25
        widest[text] = ratio
        return ratio
    }

    static func font(ofSize size: CGFloat, weight: UIFont.Weight = .regular) -> UIFont {
        registerIfNeeded()
        let key = FontKey(sizeTenths: Int(round(size * 10)), weightRaw: weight.rawValue)
        if let cached = cache[key] { return cached }
        let f = (usesSystem ? nil : UIFont(name: postScriptName, size: size)) ?? UIFont.systemFont(ofSize: size, weight: weight)
        cache[key] = f
        return f
    }
}

/// 样式常量。行高、行距、边距等几何尺寸统一在 Shared/KeyboardLayoutMetrics.swift（有单测覆盖）。
enum KeyStyle {
    static let candidateBarHeight: CGFloat = KeyboardLayoutMetrics.candidateBarHeight

    // ---- 安卓对齐的圆角（ThemePrefs.keyRadius = 7dp；窄屏 <380dp 按 KeyboardLayoutMetrics 收至 6dp） ----
    static let cornerRadius: CGFloat = 7

    static func keyCornerRadius(forWidth width: CGFloat) -> CGFloat {
        guard width > 0 else { return cornerRadius }
        return width < 380 ? 6.0 : 7.0
    }

    // ---- 安卓对齐的字体（Google Sans Regular，缓存在 GboardFont 里；换字体时一起换） ----
    static var letterFont: UIFont { GboardFont.font(ofSize: 25) }
    static var uppercaseLetterFont: UIFont { GboardFont.font(ofSize: 21.5) }
    /// 最宽的字母占字号的几成：小写是 m，大写是 W
    static var widestLowercaseRatio: CGFloat { GboardFont.widthRatio(of: "m") }
    static var widestUppercaseRatio: CGFloat { GboardFont.widthRatio(of: "W") }
    static var topRowHintFont: UIFont { GboardFont.font(ofSize: 10.5) }
    static var actionHintFont: UIFont { GboardFont.font(ofSize: 8.5) }
    static var symbolFont: UIFont { GboardFont.font(ofSize: 26) }
    static var numberStripFont: UIFont { GboardFont.font(ofSize: 25.5) }
    static var functionFont: UIFont { GboardFont.font(ofSize: 19.5) }
    static var langSwitchFont: UIFont { GboardFont.font(ofSize: 17.5) }
    static var digitGridFont: UIFont { GboardFont.font(ofSize: 13.5) }
    static var spaceLabelFont: UIFont { GboardFont.font(ofSize: 13) }
    static var previewBubbleFont: UIFont { GboardFont.font(ofSize: 24) }
    static var popupKeyFont: UIFont { GboardFont.font(ofSize: 22) }
    static var candidateFontSize: Int = CandidateFontMetrics.defaultSize
    static var candidateFontWeight: CandidateFontWeight = .regular

    @discardableResult
    static func applyCandidateFont(size: Int, weight: CandidateFontWeight) -> Bool {
        let clamped = CandidateFontMetrics.clampedSize(size)
        guard clamped != candidateFontSize || weight != candidateFontWeight else { return false }
        candidateFontSize = clamped
        candidateFontWeight = weight
        return true
    }

    static var candidateFont: UIFont {
        let sz = CGFloat(candidateFontSize)
        if candidateFontWeight == .regular {
            return GboardFont.font(ofSize: sz)
        }
        return UIFont.systemFont(ofSize: sz, weight: candidateFontWeight.uiFontWeight)
    }

    static var candidateCommentFont: UIFont {
        GboardFont.font(ofSize: CandidateFontMetrics.commentSize(for: candidateFontSize))
    }

    static func theme(_ dark: Bool) -> IfboardTheme {
        IfboardTheme.current(dark: dark)
    }
}

extension CandidateFontWeight {
    var uiFontWeight: UIFont.Weight {
        switch self {
        case .light: return .light
        case .regular: return .regular
        case .medium: return .medium
        case .semibold: return .semibold
        }
    }
}
