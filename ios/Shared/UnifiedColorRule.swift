import Foundation

/// 「软件和键盘用同一个颜色」第一次启动时定下来，之后只听用户的（和安卓 `ThemePrefs.decideUnifiedColor` 一致）：
/// 新装的打开；从 1.7.4 以前更新上来的关着，键盘颜色一点都不变。
public enum UnifiedColorRule {
    public static let key = "ifboard.theme.unified_color"

    /// 键盘一载入就会写的诊断和缓存，刚装好也有，不能当成「用过」
    private static let writtenAtLaunch: Set<String> = ["ifboard.diag.launch_trace", "ifboard.emoji.support_memo"]

    /// - localKeys: 这一侧（主 App 或键盘）启动前存过的键
    /// - shared: 没有 App Group 时，另一侧经钥匙串留下的设置
    public static func initialValue(localKeys: Set<String>, shared: [String: Any]) -> Bool {
        if let decided = shared[key] as? Bool { return decided }
        let usedBefore = localKeys.contains {
            ($0.hasPrefix("ifboard.") || $0.hasPrefix("ifb_")) && !writtenAtLaunch.contains($0)
        }
        return !usedBefore && shared.isEmpty
    }
}
