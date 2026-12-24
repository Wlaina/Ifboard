import CoreGraphics
import Foundation

enum BeamMode: String, CaseIterable, Identifiable {
    case once, always, faint, dim

    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .once: return "弹出时亮一会儿"
        case .always: return "一直亮着"
        case .faint: return "亮一会儿，之后一直很淡"
        case .dim: return "一直很淡"
        }
    }
}

/// 边框流光的算法，和安卓 `BorderBeam` 同一套：什么时候多亮、走到哪、颜色圈怎么配
enum BeamMath {
    static let introSeconds = 3.2
    static let head = 0.42
    private static let tail = 0.38
    private static let front = 0.05
    private static let fadeIn = 0.35
    private static let fadeOut = 0.9
    private static let lap = 2.4

    static func lapSeconds(_ mode: BeamMode) -> Double {
        switch mode {
        case .once: return lap
        case .always: return 7
        case .faint, .dim: return 12
        }
    }

    /// 开头几秒过去以后有多亮
    static func rest(_ mode: BeamMode) -> Double {
        switch mode {
        case .once: return 0
        case .always: return 0.8
        case .faint, .dim: return 0.24
        }
    }

    private static func smooth(_ x: Double) -> Double {
        let t = min(1, max(0, x))
        return t * t * (3 - 2 * t)
    }

    static func strength(_ t: Double, _ mode: BeamMode) -> Double {
        let rise = smooth(t / fadeIn)
        let rest = rest(mode)
        if mode == .dim { return rise * rest }
        return rise * (rest + (1 - rest) * smooth((introSeconds - t) / fadeOut))
    }

    /// 走了几圈。暗下来的同时慢慢减速，不会突然一顿
    static func laps(_ t: Double, _ mode: BeamMode) -> Double {
        let after = lapSeconds(mode)
        if mode == .dim { return t / after }
        let slow = min(fadeOut, max(0, t - (introSeconds - fadeOut)))
        return min(t, introSeconds) / lap + (1 / after - 1 / lap) * slow * slow / (2 * fadeOut) + max(0, t - introSeconds) / after
    }

    /// 沿着宽 w 高 h 的边匀速走，从左下角起顺时针；返回每一小段的方向（弧度，已按长宽比拉成圆，连续递增）
    static func headings(width w: Double, height h: Double, steps: Int = 180) -> [Double] {
        guard w > 0, h > 0 else { return [] }
        let total = 2 * (w + h)
        var out: [Double] = []
        for i in 0...steps {
            var d = total * Double(i) / Double(steps)
            let p: (x: Double, y: Double)
            if d < h { p = (0, h - d) } else {
                d -= h
                if d < w { p = (d, 0) } else {
                    d -= w
                    if d < h { p = (w, d) } else { p = (w - (d - h), h) }
                }
            }
            var a = atan2((p.y - h / 2) / h, (p.x - w / 2) / w)
            if let last = out.last { while a < last - 1e-9 { a += 2 * .pi } }
            out.append(a)
        }
        return out
    }

    static func heading(_ headings: [Double], laps: Double) -> Double {
        guard headings.count > 1 else { return 0 }
        let whole = floor(laps)
        let at = (laps - whole) * Double(headings.count - 1)
        let i = min(Int(at), headings.count - 2)
        return whole * 2 * .pi + headings[i] + (headings[i + 1] - headings[i]) * (at - Double(i))
    }

    /// 光带在 t（0～1 圈）处有多亮：头在 head，前面很快暗下去，后面拖一条越来越淡的尾巴
    static func band(_ t: Double, head: Double, tail: Double) -> Double {
        var behind = head - t
        if behind < -0.5 { behind += 1 }
        if behind > 0.5 { behind -= 1 }
        if behind < -front || behind > tail { return 0 }
        if behind < 0 { return smooth(1 + behind / front) }
        let left = 1 - behind / tail
        return left * left
    }

    struct Stop: Equatable {
        let hue: Double
        let saturation: Double
        let lightness: Double
        let alpha: Double
    }

    /// 一圈颜色。主色是灰的，光就还是灰的
    static func colors(hue: Double, saturation: Double, rainbow: Bool, dark: Bool, count: Int = 60) -> [Stop] {
        let s = saturation < 0.12 ? saturation : min(0.9, max(0.6, saturation))
        return (0...count).map { i in
            let t = Double(i) / Double(count)
            let main = band(t, head: head, tail: tail)
            if rainbow {
                return Stop(hue: (210.0 / 360 + t).truncatingRemainder(dividingBy: 1), saturation: 0.85, lightness: glare(main, dark), alpha: (60 + 195 * main) / 255)
            }
            let echo = band(t, head: head + 0.5, tail: tail * 0.6) * 0.35
            let turn = main >= echo ? max(0, head - t) / tail * -55 : 45
            let light = max(main, echo)
            return Stop(hue: (hue + turn / 360 + 1).truncatingRemainder(dividingBy: 1), saturation: s, lightness: glare(light, dark), alpha: light)
        }
    }

    private static func glare(_ light: Double, _ dark: Bool) -> Double {
        let peak = light * light * light
        return dark ? 0.66 + 0.2 * peak : 0.55 + 0.08 * peak
    }
}
