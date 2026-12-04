import UIKit

/// 仿 iOS 27 原生键盘（Liquid Glass）的尺寸与配色。
/// 数值量自 iPhone 12 mini（375×812pt，@3x）iOS 27.2.1 原生键盘截图：
///   q 键左缘 20px → 6.7pt；按键高 136px → 45pt；行距 56.2pt → 行间缝 11pt；
///   第一排按键顶部离键盘面板顶 51pt（含候选栏）；Shift/退格宽 41pt；123 宽 39.4pt；换行宽 85pt。
///   浅色：所有按键（含功能键）纯白，面板 rgb(225,226,230)；深色：按键 rgb(69,69,69)，面板 rgb(33,33,33)。
enum KeyStyle {
    static let rowHeight: CGFloat = 45
    static let rowGap: CGFloat = 11
    static let keyGap: CGFloat = 6.3
    static let sideInset: CGFloat = 6.7
    static let topInset: CGFloat = 6
    static let bottomInset: CGFloat = 6
    static let cornerRadius: CGFloat = 8.5
    static let candidateBarHeight: CGFloat = 45

    static let letterFont = UIFont.systemFont(ofSize: 25, weight: .regular)
    static let functionFont = UIFont.systemFont(ofSize: 17, weight: .regular)
    static let calloutFont = UIFont.systemFont(ofSize: 36, weight: .regular)

    /// iOS 27 里功能键和字母键同色，只在按下时变色
    static func keyFill(_ dark: Bool, pressed: Bool) -> UIColor {
        if dark { return pressed ? UIColor(white: 0.44, alpha: 1) : UIColor(white: 69.0 / 255, alpha: 1) }
        return pressed ? UIColor(red: 0.74, green: 0.75, blue: 0.78, alpha: 1) : .white
    }

    static func text(_ dark: Bool) -> UIColor { dark ? .white : .black }

    /// 只在拿不到系统键盘底板时使用；正常情况下视图透明，透出系统的玻璃底板
    static func panel(_ dark: Bool) -> UIColor {
        dark ? UIColor(white: 33.0 / 255, alpha: 1) : UIColor(red: 225 / 255.0, green: 226 / 255.0, blue: 230 / 255.0, alpha: 1)
    }
}
