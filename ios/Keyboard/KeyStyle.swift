import CoreText
import UIKit

/// 安卓版 Ifboard 主题色板：基于安卓 `ThemeMonet.kt` 默认种子色 `#769CDF` 的 Material Design 3 静态浅/深色板，
/// 字段命名与映射关系严格对齐安卓 `Theme.kt`（`Theme.Monet` 构造器）与 `Glass.kt`。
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
    let accentKeyBackground: UIColor     // secondaryContainer
    let accentKeyText: UIColor           // onSecondaryContainer
    let keyPressHighlight: UIColor       // onSurface @ 12% (light) / 20% (dark)
    let keyShadow: UIColor               // 0x16000000 (light) / 0x00000000 (dark)
    let popupBackground: UIColor         // surfaceBright
    let popupGlassBackground: UIColor    // surfaceBright @ 78% (PopupKeyboardUi / PopupMenuUi)
    let popupGlassStroke: UIColor        // 0x1FFFFFFF
    let popupText: UIColor               // onSurface
    let divider: UIColor                 // surfaceBright
    let genericActiveBackground: UIColor // primary
    let genericActiveForeground: UIColor // onPrimary
    let scrim: UIColor                   // 0x33000000 (PopupComponent scrim)
    let signatureDot: UIColor            // 0xB3D97757 (Ifboard 空格键陶土色圆点)

    static let light = makeMonet(
        isDark: false,
        surfaceContainer: 0xFFEDEDF4,
        surfaceContainerHigh: 0xFFE7E8EE,
        surfaceBright: 0xFFF9F9FF,
        onSurface: 0xFF191C20,
        primary: 0xFF415F91,
        onPrimary: 0xFFFFFFFF,
        secondaryContainer: 0xFFDAE2F9,
        onSurfaceVariant: 0xFF44474E
    )

    static let dark = makeMonet(
        isDark: true,
        surfaceContainer: 0xFF1D2024,
        surfaceContainerHigh: 0xFF282A2F,
        surfaceBright: 0xFF37393E,
        onSurface: 0xFFE2E2E9,
        primary: 0xFFAAC7FF,
        onPrimary: 0xFF0A305F,
        secondaryContainer: 0xFF3E4759,
        onSurfaceVariant: 0xFFC4C6D0
    )

    static func current(dark: Bool) -> IfboardTheme {
        dark ? .dark : .light
    }

    private static func makeMonet(
        isDark: Bool,
        surfaceContainer: UInt32,
        surfaceContainerHigh: UInt32,
        surfaceBright: UInt32,
        onSurface: UInt32,
        primary: UInt32,
        onPrimary: UInt32,
        secondaryContainer: UInt32,
        onSurfaceVariant: UInt32
    ) -> IfboardTheme {
        let bg = color(surfaceContainer)
        let bright = color(surfaceBright)
        let fg = color(onSurface)
        let variant = color(onSurfaceVariant)
        let secondary = color(secondaryContainer)
        return IfboardTheme(
            isDark: isDark,
            background: bg,
            surfaceContainerHigh: color(surfaceContainerHigh),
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
            genericActiveBackground: color(primary),
            genericActiveForeground: color(onPrimary),
            scrim: color(0x33000000),
            signatureDot: color(0xB3D97757)
        )
    }

    private static func color(_ argb: UInt32) -> UIColor {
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

/// 尺寸常量（行高、行距与顶部/底部边距保持既有真机对齐校准不变）+ 安卓版 Ifboard 外观参数。
enum KeyStyle {
    // ---- 既有高度与边距常量（保持不变） ----
    static let rowHeight: CGFloat = 45
    static let rowGap: CGFloat = 11
    static let keyGap: CGFloat = 6.3
    static let sideInset: CGFloat = 6.7
    static let topInset: CGFloat = 4
    static let bottomInset: CGFloat = 0
    static let candidateBarHeight: CGFloat = 32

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

    /// 兼容旧调用的辅助颜色接口（按安卓 ThemeMonet 映射）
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
