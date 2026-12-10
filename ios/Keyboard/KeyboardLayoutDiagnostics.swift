import UIKit

/// 键盘几何诊断：每次弹出后记录系统给键盘的各项尺寸（视图 / 父视图链 / 窗口 / 屏幕坐标 / 安全区），
/// 1 分钟内尺寸和上一条完全相同时不重复记录（弹出后 0.6s 的复查多半和弹出时一样）；保存最近 12 条到 `ifboard.diag.layout`，
/// 主 App「高级 → 键盘几何诊断」可一键复制。
/// 用途：iOS 26 起系统在第三方键盘上方另画一条约 16pt 的玻璃「顶冠」，键盘无法直接读到它；
/// 对比「有顶冠」与「没顶冠」两种状态下的记录，找出能间接反映顶冠的信号。只记尺寸，不记任何输入内容。
enum KeyboardLayoutDiagnostics {
    private static let maxRecords = 12
    private static let timestampFormatter = ISO8601DateFormatter()
    private static var lastRecordTime: Date = .distantPast

    static func record(controller vc: UIInputViewController, reason: String) {
        guard let view = vc.view else { return }
        var lines: [String] = []
        lines.append("view.frame=\(fmt(view.frame)) bounds=\(fmt(view.bounds)) safe=\(fmt(view.safeAreaInsets))")
        var v: UIView? = view.superview
        var depth = 1
        while let cur = v, depth <= 6 {
            lines.append("  super[\(depth)] \(type(of: cur)) frame=\(fmt(cur.frame)) clips=\(cur.clipsToBounds ? 1 : 0)")
            v = cur.superview
            depth += 1
        }
        if let w = view.window {
            lines.append("window \(type(of: w)) frame=\(fmt(w.frame)) safe=\(fmt(w.safeAreaInsets))")
            lines.append("view->window=\(fmt(view.convert(view.bounds, to: w)))")
            let screen = w.screen
            lines.append("screen=\(fmt(screen.bounds)) scale=\(screen.scale)")
            lines.append("window->screen=\(fmt(w.convert(w.bounds, to: screen.coordinateSpace)))")
            if let scene = w.windowScene {
                lines.append("scene.coords=\(fmt(scene.coordinateSpace.bounds)) iface=\(scene.interfaceOrientation.rawValue)")
            }
        } else {
            lines.append("window=nil")
        }
        let tc = vc.traitCollection
        lines.append("traits h=\(tc.horizontalSizeClass.rawValue) v=\(tc.verticalSizeClass.rawValue) style=\(tc.userInterfaceStyle.rawValue) globe=\(vc.needsInputModeSwitchKey ? 1 : 0)")
        if let ivc = vc.inputView {
            lines.append("inputView allowsSelfSizing=\(ivc.allowsSelfSizing ? 1 : 0) style=\(ivc.inputViewStyle.rawValue)")
        }
        let body = lines.joined(separator: "\n")
        let settings = SharedSettings.shared
        if !settings.keyboardHasBeenSeen {
            settings.keyboardHasBeenSeen = true
        }
        var all = settings.keyboardLayoutDiagnostics
        // 只比较尺寸部分（去掉首行时间戳）：1 分钟内和上一条一样就不再记
        let now = Date()
        if now.timeIntervalSince(lastRecordTime) < 60,
           let last = all.last, let cut = last.firstIndex(of: "\n"), last[last.index(after: cut)...] == body[...] {
            return
        }
        lastRecordTime = now
        let ts = timestampFormatter.string(from: now)
        all.append("[\(ts)] \(reason)\n" + body)
        if all.count > maxRecords { all.removeFirst(all.count - maxRecords) }
        settings.keyboardLayoutDiagnostics = all
    }

    private static func fmt(_ r: CGRect) -> String {
        String(format: "(%.1f,%.1f %.1fx%.1f)", r.minX, r.minY, r.width, r.height)
    }

    private static func fmt(_ e: UIEdgeInsets) -> String {
        String(format: "(t%.1f l%.1f b%.1f r%.1f)", e.top, e.left, e.bottom, e.right)
    }
}
