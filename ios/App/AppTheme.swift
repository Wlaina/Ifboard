import SwiftUI
import UIKit

/// 奶油底色板，和安卓 `WarmPaperUi` 同一组颜色；点缀色跟着设置里选的主色走
enum AppTheme {
    private static func dynamicColor(light: UInt32, dark: UInt32, lightAlpha: CGFloat = 1.0, darkAlpha: CGFloat = 1.0) -> Color {
        Color(uiColor: UIColor { traits in
            let isDark = traits.userInterfaceStyle == .dark
            return uiColor(isDark ? dark : light, alpha: isDark ? darkAlpha : lightAlpha)
        })
    }

    static func uiColor(_ hex: UInt32, alpha: CGFloat = 1) -> UIColor {
        UIColor(
            red: CGFloat((hex >> 16) & 0xFF) / 255,
            green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255,
            alpha: alpha
        )
    }

    private static var tones: (light: AppAccent.Tones, dark: AppAccent.Tones) {
        let accent = SharedSettings.shared.appAccent
        return (accent.tones(dark: false), accent.tones(dark: true))
    }

    /// 主色：按钮、打开的开关
    static var brand: Color { let t = tones; return dynamicColor(light: t.light.fill, dark: t.dark.fill) }
    /// 放在主色上的字
    static var onBrand: Color { let t = tones; return dynamicColor(light: t.light.on, dark: t.dark.on) }
    /// 当文字、图标用的主色
    static var brandInk: Color { let t = tones; return dynamicColor(light: t.light.ink, dark: t.dark.ink) }
    /// 主色浅底（选中的行、提示卡片）
    static var brandSoft: Color { let t = tones; return dynamicColor(light: t.light.fill, dark: t.dark.fill, lightAlpha: 0.13, darkAlpha: 0.2) }
    /// 搜索定位时闪一下的底色
    static var highlightFill: Color { let t = tones; return dynamicColor(light: t.light.fill, dark: t.dark.fill, lightAlpha: 0.24, darkAlpha: 0.32) }

    /// 正常 / 已连接 / 已启用
    static let sage = dynamicColor(light: 0x4E8A5B, dark: 0x7FBF8C)
    static let sageSoft = dynamicColor(light: 0x4E8A5B, dark: 0x7FBF8C, lightAlpha: 0.15, darkAlpha: 0.22)

    static let amber = dynamicColor(light: 0xB0742A, dark: 0xE8A55A)
    static let amberSoft = dynamicColor(light: 0xB0742A, dark: 0xE8A55A, lightAlpha: 0.14, darkAlpha: 0.22)

    static let canvas = dynamicColor(light: 0xFAF9F5, dark: 0x181715)
    static let card = dynamicColor(light: 0xEFE9DE, dark: 0x282623)
    static let subtleSurface = dynamicColor(light: 0xFAF9F5, dark: 0x1F1E1B)
    static let border = dynamicColor(light: 0xDFD7CA, dark: 0x3A3732)
    static let text = dynamicColor(light: 0x141413, dark: 0xFAF9F5)
    /// 说明文字
    static let muted = dynamicColor(light: 0x5C5A54, dark: 0xB0ADA4)

    static let cardRadius: CGFloat = 16

    /// 大标题的衬线字体，和安卓同一个文件，只带了设置界面用得到的字；缺的字系统会补
    static func serif(_ size: CGFloat) -> UIFont {
        UIFont(name: "NotoSerifSC-ExtraLight", size: size) ?? UIFont.systemFont(ofSize: size, weight: .medium)
    }

    /// 首页图标的底色和线条颜色：同一组一种颜色。主色组跟着主色走
    static func iconTones(hue: UInt32?) -> (fill: Color, on: Color) {
        guard let hue else { return (brand, onBrand) }
        let night = AccentMath.blend(hue, 0xFF000000, 0.12)
        return (dynamicColor(light: hue, dark: night),
                dynamicColor(light: AccentMath.onColor(hue), dark: AccentMath.onColor(night)))
    }

    static func applyTitleFont() {
        UINavigationBar.appearance().largeTitleTextAttributes = [.font: serif(30)]
    }
}

/// 主色换了要跟着重画的小控件从这里读：它们的参数没变，不写依赖 SwiftUI 不会重画
private struct AccentKey: EnvironmentKey {
    static let defaultValue: UInt32 = 0
}

extension EnvironmentValues {
    var accentToken: UInt32 {
        get { self[AccentKey.self] }
        set { self[AccentKey.self] = newValue }
    }
}

/// 检测 Ifboard 键盘扩展是否已在系统「设置 → 通用 → 键盘」中启用
enum KeyboardEnableStatus {
    static func isEnabled() -> Bool {
        // 优先看系统键盘列表；读不到（沙盒限制）时，键盘弹出过就认为已启用
        guard let keyboards = UserDefaults.standard.object(forKey: "AppleKeyboards") as? [String] else {
            return SharedSettings.shared.keyboardHasBeenSeen
        }
        let mainBundleId = Bundle.main.bundleIdentifier ?? "io.github.wlaina.ifboard"
        let expected = "\(mainBundleId).keyboard"
        return keyboards.contains { id in
            id == expected
                || id == "io.github.wlaina.ifboard.keyboard"
                || id.hasPrefix("\(mainBundleId).")
        }
    }
}

/// 暖橙渐变「If」应用徽章
struct IfboardLogoBadge: View {
    var size: CGFloat = 44

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.27, style: .continuous)
                .fill(
                    LinearGradient(
                        colors: [
                            Color(red: 0xE3 / 255.0, green: 0x86 / 255.0, blue: 0x67 / 255.0),
                            Color(red: 0xBC / 255.0, green: 0x57 / 255.0, blue: 0x36 / 255.0),
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                )
            RoundedRectangle(cornerRadius: size * 0.18, style: .continuous)
                .fill(Color(red: 0xFA / 255.0, green: 0xF9 / 255.0, blue: 0xF5 / 255.0))
                .padding(size * 0.14)
                .overlay(alignment: .center) {
                    Text("If")
                        .font(.system(size: size * 0.42, weight: .bold, design: .serif))
                        .foregroundStyle(Color(red: 0xC6 / 255.0, green: 0x61 / 255.0, blue: 0x3F / 255.0))
                        .offset(x: -size * 0.02, y: -size * 0.02)
                }
                .overlay(alignment: .topTrailing) {
                    Circle()
                        .fill(Color(red: 0x7D / 255.0, green: 0x8B / 255.0, blue: 0x6A / 255.0))
                        .frame(width: size * 0.12, height: size * 0.12)
                        .padding(size * 0.22)
                }
        }
        .frame(width: size, height: size)
    }
}

/// 首页的分类图标：实色底加单色图案，图案和安卓一样
struct CategoryBadge: View {
    let category: SettingsCategory
    var size: CGFloat = 36

    @Environment(\.accentToken) private var accentToken

    var body: some View {
        let tones = AppTheme.iconTones(hue: category.group?.hue)
        Image(category.icon)
            .resizable()
            .renderingMode(.template)
            .scaledToFit()
            .frame(width: size * 0.56, height: size * 0.56)
            .foregroundColor(tones.on)
            .frame(width: size, height: size)
            .background(tones.fill, in: RoundedRectangle(cornerRadius: size * 0.3, style: .continuous))
            .accessibilityHidden(true)
    }
}

/// 页面里偶尔用到的系统图标，浅底
struct CategoryIconBadge: View {
    let systemName: String
    var tint: Color?
    var background: Color?
    var size: CGFloat = 34

    @Environment(\.accentToken) private var accentToken

    var body: some View {
        Image(systemName: systemName)
            .font(.system(size: size * 0.47, weight: .semibold))
            .foregroundColor(tint ?? AppTheme.brandInk)
            .frame(width: size, height: size)
            .background(background ?? AppTheme.brandSoft, in: RoundedRectangle(cornerRadius: size * 0.3, style: .continuous))
    }
}

/// 分组标题
struct SectionTitle: View {
    let text: String

    @Environment(\.accentToken) private var accentToken

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .font(.system(size: 14, weight: .medium))
            .foregroundColor(AppTheme.brandInk)
            .textCase(nil)
    }
}

/// 点进去或点一下就做事的一行：标题加一句说明
struct SettingLinkLabel: View {
    let title: String
    let note: String

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title)
                .foregroundColor(AppTheme.text)
            if !note.isEmpty {
                Text(note)
                    .font(.footnote)
                    .foregroundColor(AppTheme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .multilineTextAlignment(.leading)
    }
}

/// 状态小胶囊（用于首页 / 分类顶部的状态展示）
struct StatusPillBadge: View {
    let text: String
    var dotColor: Color? = nil
    var tint: Color?
    var background: Color?

    var body: some View {
        HStack(spacing: 5) {
            if let dotColor {
                Circle()
                    .fill(dotColor)
                    .frame(width: 7, height: 7)
            }
            Text(text)
                .font(.caption.weight(.medium))
                .foregroundColor(tint ?? AppTheme.brandInk)
                .lineLimit(1)
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(background ?? AppTheme.brandSoft, in: Capsule())
    }
}

/// 通用开关设置行（标题 + 说明文字）
struct SettingToggleRow: View {
    let title: String
    let note: String
    @Binding var isOn: Bool

    @Environment(\.accentToken) private var accentToken

    var body: some View {
        Toggle(isOn: $isOn) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                if !note.isEmpty {
                    Text(note)
                        .font(.footnote)
                        .foregroundColor(AppTheme.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .tint(AppTheme.brand)
    }
}

/// 表单页面统一样式：WarmPaper 画布背景 + 卡片圆角列表行；iPad 宽屏自动居中限宽以保证阅读舒适
struct WarmFormStyle: ViewModifier {
    var applyPadMaxWidth: Bool = true

    func body(content: Content) -> some View {
        if applyPadMaxWidth && SharedSettings.isPadDevice {
            ZStack {
                AppTheme.canvas.ignoresSafeArea()
                content
                    .hideScrollBackground()
                    .background(AppTheme.canvas)
                    .frame(maxWidth: 740)
            }
        } else {
            content
                .hideScrollBackground()
                .background(AppTheme.canvas)
        }
    }
}

/// 搜索跳转定位时给目标行闪一次暖橙底色，并绑定 `ScrollViewReader` 锚点
struct SettingAnchorModifier: ViewModifier {
    let id: String
    let highlightedId: String?

    func body(content: Content) -> some View {
        content
            .id(id)
            .listRowBackground(highlightedId == id ? AppTheme.highlightFill : AppTheme.card)
    }
}

extension View {
    /// 去掉列表自带的灰底。iOS 15 没有这个修饰符，由 `IfboardApp.init` 统一把 `UITableView` 底色设为透明
    @ViewBuilder
    func hideScrollBackground() -> some View {
        if #available(iOS 16.0, *) {
            scrollContentBackground(.hidden)
        } else {
            self
        }
    }

    func warmFormStyle(applyPadMaxWidth: Bool = true) -> some View {
        modifier(WarmFormStyle(applyPadMaxWidth: applyPadMaxWidth))
    }

    func settingAnchor(_ id: String, highlightedId: String?) -> some View {
        modifier(SettingAnchorModifier(id: id, highlightedId: highlightedId))
    }

    func warmCardRow() -> some View {
        listRowBackground(AppTheme.card)
    }
}
