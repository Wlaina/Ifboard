import UIKit

/// 仿 iPhone 原生键盘的尺寸与配色。数值是按竖屏 iPhone 估的初值，
/// 拿到真机原生键盘截图后再逐项校准。
enum KeyStyle {
    static let rowHeight: CGFloat = 42
    static let rowGap: CGFloat = 11
    static let keyGap: CGFloat = 6
    static let sideInset: CGFloat = 3
    static let topInset: CGFloat = 8
    static let bottomInset: CGFloat = 4
    static let cornerRadius: CGFloat = 5
    static let candidateBarHeight: CGFloat = 40

    static let letterFont = UIFont.systemFont(ofSize: 22.5, weight: .light)
    static let functionFont = UIFont.systemFont(ofSize: 16, weight: .regular)
    static let calloutFont = UIFont.systemFont(ofSize: 34, weight: .light)

    static func keyFill(_ dark: Bool, function: Bool, pressed: Bool) -> UIColor {
        if dark {
            if function { return pressed ? UIColor(white: 0.42, alpha: 1) : UIColor(white: 0.27, alpha: 1) }
            return pressed ? UIColor(white: 0.27, alpha: 1) : UIColor(white: 0.42, alpha: 1)
        } else {
            let fn = UIColor(red: 0.67, green: 0.69, blue: 0.73, alpha: 1)
            if function { return pressed ? .white : fn }
            return pressed ? fn : .white
        }
    }

    static func keyShadow(_ dark: Bool) -> UIColor {
        dark ? UIColor(white: 0, alpha: 0.5) : UIColor(red: 0.53, green: 0.54, blue: 0.56, alpha: 1)
    }

    static func text(_ dark: Bool) -> UIColor { dark ? .white : .black }

    static func background(_ dark: Bool) -> UIColor {
        // 系统键盘背景是半透明毛玻璃；扩展里拿不到同款材质，先用接近的实色。
        dark ? UIColor(white: 0.17, alpha: 1) : UIColor(red: 0.82, green: 0.83, blue: 0.85, alpha: 1)
    }
}
