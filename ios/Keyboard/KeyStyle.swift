import UIKit

/// 仿 iOS 27 原生键盘（Liquid Glass）的尺寸与配色。
/// 数值量自 iPhone 12 mini（375×812pt，@3x）iOS 27.2.1 原生键盘截图：
///   q 键左缘 20px → 6.7pt；按键高 136px → 45pt；行距 56.2pt → 行间缝 11pt；
///   浅色：所有按键（含功能键）纯白，面板 rgb(225,226,230)；深色：按键 rgb(69,69,69)，面板 rgb(33,33,33)。
///
/// 高度对齐校准（iPhone 12 mini，375pt 宽真机截图实测）：
///   1. 按键行高 45pt、行间距 11pt 与原生一致，保持不变（4 行按键区 = 4×45 + 3×11 = 213pt）。
///   2. 原 bottomInset = 6pt 时，加上系统在键盘下方预留的空白，导致首/底排按键整体比原生英文键盘偏高约 9pt；
///      将 bottomInset 降为 0pt 抵消底部多余留白。
///   3. 原 candidateBarHeight(45) + topInset(6) = 51pt，但系统会在自定义键盘上方额外增加约 16pt 面板高度，
///      导致面板顶部到第一排按键实测约 67pt，而原生中文键盘（带候选栏）约 52pt（高出约 15pt）；
///      因此将 candidateBarHeight + topInset 从 51pt 降至 36pt（候选栏 32pt + topInset 4pt），
///      36pt + 系统额外 ~16pt ≈ 52pt，对齐原生中文键盘顶部高度。
///   4. 校准后视图总高度：32 + 4 + 4×45 + 3×11 + 0 = 249pt（原 270pt）。
enum KeyStyle {
    static let rowHeight: CGFloat = 45
    static let rowGap: CGFloat = 11
    static let keyGap: CGFloat = 6.3
    static let sideInset: CGFloat = 6.7
    static let topInset: CGFloat = 4
    static let bottomInset: CGFloat = 0
    static let cornerRadius: CGFloat = 8.5
    static let candidateBarHeight: CGFloat = 32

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
