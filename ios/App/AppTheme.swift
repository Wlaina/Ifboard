import SwiftUI
import UIKit

/// 暖纸（WarmPaper）主题色板，对齐 Windows 控制中心 `WarmPaperPalette` 与默认陶土暖橙（`#D97757`），
/// 自动响应 iOS 浅色 / 深色模式。
enum AppTheme {
    private static func dynamicColor(light: UInt32, dark: UInt32, lightAlpha: CGFloat = 1.0, darkAlpha: CGFloat = 1.0) -> Color {
        Color(uiColor: UIColor { traits in
            let hex = (traits.userInterfaceStyle == .dark) ? dark : light
            let alpha = (traits.userInterfaceStyle == .dark) ? darkAlpha : lightAlpha
            let r = CGFloat((hex >> 16) & 0xFF) / 255.0
            let g = CGFloat((hex >> 8) & 0xFF) / 255.0
            let b = CGFloat(hex & 0xFF) / 255.0
            return UIColor(red: r, green: g, blue: b, alpha: alpha)
        })
    }

    /// 主题暖橙（陶土色 `#D97757`）
    static let brand = dynamicColor(light: 0xD97757, dark: 0xDF8263)
    /// 浅色下更深一点的主题文字色，深色下偏亮保证可读性
    static let brandInk = dynamicColor(light: 0xC6613F, dark: 0xE69072)
    /// 主题色柔和底色（图标徽章 / 选中高亮 / 引导卡片）
    static let brandSoft = dynamicColor(light: 0xD97757, dark: 0xD97757, lightAlpha: 0.14, darkAlpha: 0.24)
    /// 搜索定位闪光底色
    static let highlightFill = dynamicColor(light: 0xD97757, dark: 0xD97757, lightAlpha: 0.22, darkAlpha: 0.30)

    /// 鼠尾草绿（正常 / 已连接 / 已启用）
    static let sage = dynamicColor(light: 0x6A7A58, dark: 0x8FA17A)
    static let sageSoft = dynamicColor(light: 0x7D8B6A, dark: 0x7D8B6A, lightAlpha: 0.15, darkAlpha: 0.24)

    /// 琥珀警告色
    static let amber = dynamicColor(light: 0xC97108, dark: 0xE59A3A)
    static let amberSoft = dynamicColor(light: 0xD97706, dark: 0xD97706, lightAlpha: 0.14, darkAlpha: 0.22)

    /// 页面画布底色（暖纸米白 / 暖炭黑）
    static let canvas = dynamicColor(light: 0xF5F4ED, dark: 0x141413)
    /// 卡片 / 列表行底色
    static let card = dynamicColor(light: 0xFFFFFF, dark: 0x222220)
    /// 次级内嵌块底色（如预览区、提示框）
    static let subtleSurface = dynamicColor(light: 0xFAF9F5, dark: 0x2A2A27)
    /// 细描边
    static let border = dynamicColor(light: 0xE6E1D6, dark: 0x353532)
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

/// 与 Windows 侧边栏一致的暖橙渐变「If」应用徽章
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

/// 分类图标胶囊（暖橙柔和底 + SF Symbols）
struct CategoryIconBadge: View {
    let systemName: String
    var tint: Color = AppTheme.brandInk
    var background: Color = AppTheme.brandSoft
    var size: CGFloat = 34

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                .fill(background)
            Image(systemName: systemName)
                .font(.system(size: size * 0.47, weight: .semibold))
                .foregroundStyle(tint)
        }
        .frame(width: size, height: size)
    }
}

/// 状态小胶囊（用于首页 / 分类顶部的状态展示）
struct StatusPillBadge: View {
    let text: String
    var dotColor: Color? = nil
    var tint: Color = AppTheme.brandInk
    var background: Color = AppTheme.brandSoft

    var body: some View {
        HStack(spacing: 5) {
            if let dotColor {
                Circle()
                    .fill(dotColor)
                    .frame(width: 7, height: 7)
            }
            Text(text)
                .font(.caption.weight(.medium))
                .foregroundStyle(tint)
                .lineLimit(1)
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(background, in: Capsule())
    }
}

/// 通用开关设置行（标题 + 说明文字）
struct SettingToggleRow: View {
    let title: String
    let note: String
    @Binding var isOn: Bool

    var body: some View {
        Toggle(isOn: $isOn) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                if !note.isEmpty {
                    Text(note)
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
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
