import Foundation

/// 设置界面的主色（和安卓 `AppAccent.kt` 同一张表、同一套算法）：只换按钮、开关、图标这些点缀，底色和文字不变。
/// 打开「键盘也用这个颜色」后，键盘上的激活色也跟着用它。
enum AppAccent: String, CaseIterable, Identifiable {
    case custom
    case coral, brick, orange, amber, honey, sakura, rose, berry
    case olive, green, mint, teal, sky, blue, indigo, violet
    case graphite, slate, cocoa, sand

    enum Group: String, CaseIterable, Identifiable {
        case custom = "自己调"
        case warm = "暖色"
        case cool = "冷色"
        case neutral = "中性色"
        var id: String { rawValue }
    }

    /// fill 按钮和打开的开关；on 放在 fill 上的字；ink 当文字、图标用
    struct Tones: Equatable {
        let fill: UInt32
        let on: UInt32
        let ink: UInt32
    }

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .custom: return "自己调"
        case .coral: return "珊瑚"
        case .brick: return "砖红"
        case .orange: return "橘橙"
        case .amber: return "琥珀"
        case .honey: return "蜜黄"
        case .sakura: return "樱粉"
        case .rose: return "玫红"
        case .berry: return "莓紫"
        case .olive: return "橄榄"
        case .green: return "松绿"
        case .mint: return "薄荷"
        case .teal: return "青瓷"
        case .sky: return "天青"
        case .blue: return "雾蓝"
        case .indigo: return "靛蓝"
        case .violet: return "藤紫"
        case .graphite: return "石墨"
        case .slate: return "青灰"
        case .cocoa: return "可可"
        case .sand: return "沙色"
        }
    }

    var group: Group {
        switch self {
        case .custom: return .custom
        case .coral, .brick, .orange, .amber, .honey, .sakura, .rose, .berry: return .warm
        case .olive, .green, .mint, .teal, .sky, .blue, .indigo, .violet: return .cool
        case .graphite, .slate, .cocoa, .sand: return .neutral
        }
    }

    private var seed: UInt32 {
        switch self {
        case .custom: return SharedSettings.shared.appAccentCustomARGB
        case .coral: return 0xFFCC785C
        case .brick: return 0xFFB4483C
        case .orange: return 0xFFD2712B
        case .amber: return 0xFFB0742A
        case .honey: return 0xFFE0B341
        case .sakura: return 0xFFE08FA4
        case .rose: return 0xFFB85A7A
        case .berry: return 0xFF96416F
        case .olive: return 0xFF7C8540
        case .green: return 0xFF5C8A5E
        case .mint: return 0xFF6FBF9F
        case .teal: return 0xFF3D8D7F
        case .sky: return 0xFF3A94BD
        case .blue: return 0xFF4F7CAC
        case .indigo: return 0xFF4A5BB0
        case .violet: return 0xFF8468B0
        case .graphite: return 0xFF6B6E73
        case .slate: return 0xFF61758A
        case .cocoa: return 0xFF80604F
        case .sand: return 0xFFB39B7A
        }
    }

    /// 手调过的文字色；没有的按主色算
    private func handInk(dark: Bool) -> UInt32? {
        switch self {
        case .coral: return dark ? 0xFFE0957B : 0xFFA9583E
        case .teal: return dark ? 0xFF6CC2B2 : 0xFF2A6E62
        case .green: return dark ? 0xFF94C295 : 0xFF40683F
        case .blue: return dark ? 0xFF93B8DF : 0xFF355F8C
        case .violet: return dark ? 0xFFB9A4DE : 0xFF65499A
        case .rose: return dark ? 0xFFE297B1 : 0xFF963C5E
        case .amber: return dark ? 0xFFE8A55A : 0xFF85540F
        default: return nil
        }
    }

    static let cardLight: UInt32 = 0xFFEFE9DE
    static let cardDark: UInt32 = 0xFF282623

    func tones(dark: Bool) -> Tones {
        let base = Self.tones(of: seed, dark: dark)
        guard let ink = handInk(dark: dark) else { return base }
        return Tones(fill: base.fill, on: base.on, ink: AccentMath.legible(ink, on: Self.card(dark), text: Self.text(dark)))
    }

    static func tones(of seed: UInt32, dark: Bool) -> Tones {
        // 自己调的颜色可能和卡片几乎一样，拉开一点，不然按钮和开关看不见
        let fill = AccentMath.legible(seed | 0xFF000000, on: card(dark), text: text(dark), ratio: 1.4)
        return Tones(fill: fill, on: AccentMath.onColor(fill), ink: AccentMath.legible(seed | 0xFF000000, on: card(dark), text: text(dark)))
    }

    private static func card(_ dark: Bool) -> UInt32 { dark ? cardDark : cardLight }
    private static func text(_ dark: Bool) -> UInt32 { dark ? 0xFFFAF9F5 : 0xFF141413 }
}

/// 对应安卓 `PlateColor` 里主色用到的几个函数
enum AccentMath {
    private static func channels(_ c: UInt32) -> [Double] {
        [c >> 16 & 0xFF, c >> 8 & 0xFF, c & 0xFF].map(Double.init)
    }

    static func luminance(_ c: UInt32) -> Double {
        let l = channels(c).map { v -> Double in
            let s = v / 255
            return s <= 0.04045 ? s / 12.92 : pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]
    }

    static func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        let x = luminance(a), y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    static func blend(_ from: UInt32, _ to: UInt32, _ ratio: Double) -> UInt32 {
        let mixed = zip(channels(from), channels(to)).map { UInt32(($0 + ($1 - $0) * ratio).rounded()) }
        return 0xFF000000 | mixed[0] << 16 | mixed[1] << 8 | mixed[2]
    }

    /// 把颜色往文字色靠，直到放在底色上看得清（4.5 是当文字用）
    static func legible(_ color: UInt32, on: UInt32, text: UInt32, ratio: Double = 4.5) -> UInt32 {
        for step in 0...10 {
            let c = step == 0 ? color : blend(color, text, Double(step) / 10)
            if contrast(c, on) >= ratio { return c }
        }
        return text
    }

    /// 放在这个底色上的字：白的看不清就用深色
    static func onColor(_ fill: UInt32) -> UInt32 {
        contrast(0xFFFFFFFF, fill) >= 2.9 ? 0xFFFFFFFF : 0xFF1B1A18
    }
}
