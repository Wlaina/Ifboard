import UIKit

enum Layer { case letters, numbers, symbols }

enum KeyKind: Equatable {
    case char(String)          // 直接上屏的字符
    case shift
    case backspace
    case layer(Layer)          // 切换到某个键盘层
    case globe
    case emoji                 // 原生键盘这个位置是表情键；表情面板稍后实现
    case space
    case ret
}

struct Key {
    let kind: KeyKind
    var frame: CGRect = .zero

    var isFunction: Bool {
        switch kind {
        case .char, .space: return false
        default: return true
        }
    }
}

/// 按 iPhone 原生键盘的比例，把一层键盘排进给定宽度。
enum KeyboardLayout {
    static func keys(for layer: Layer, width: CGFloat, top: CGFloat, showGlobe: Bool) -> [Key] {
        let s = KeyStyle.self
        let unit = (width - 2 * s.sideInset - 9 * s.keyGap) / 10
        var out: [Key] = []
        func y(_ row: Int) -> CGFloat { top + CGFloat(row) * (s.rowHeight + s.rowGap) }

        // 一行等宽字符键，居中排列
        func charRow(_ chars: [String], row: Int, keyWidth: CGFloat? = nil, leftX: CGFloat? = nil, rightX: CGFloat? = nil) {
            let kw = keyWidth ?? unit
            let total = CGFloat(chars.count) * kw + CGFloat(chars.count - 1) * s.keyGap
            let l = leftX ?? 0, r = rightX ?? width
            var x = l + (r - l - total) / 2
            for c in chars {
                out.append(Key(kind: .char(c), frame: CGRect(x: x, y: y(row), width: kw, height: s.rowHeight)))
                x += kw + s.keyGap
            }
        }

        let rows: [[String]]
        let row3Left: KeyKind
        switch layer {
        case .letters:
            rows = ["qwertyuiop", "asdfghjkl", "zxcvbnm"].map { $0.map(String.init) }
            row3Left = .shift
        case .numbers:
            rows = [["1","2","3","4","5","6","7","8","9","0"],
                    ["-","/","：","；","（","）","¥","@","“","”"],
                    ["。","，","、","？","！","."]]
            row3Left = .layer(.symbols)
        case .symbols:
            rows = [["【","】","｛","｝","#","%","^","*","+","="],
                    ["_","—","\\","|","～","《","》","$","&","·"],
                    ["…","，","^_^","？","！","‘"]]
            row3Left = .layer(.numbers)
        }

        charRow(rows[0], row: 0)
        charRow(rows[1], row: 1)

        // 第三行：左功能键 + 字符 + 退格
        let scale = width / 375   // 量自 375pt 宽的 iPhone 12 mini
        let fnW = 41 * scale
        out.append(Key(kind: row3Left, frame: CGRect(x: s.sideInset, y: y(2), width: fnW, height: s.rowHeight)))
        out.append(Key(kind: .backspace, frame: CGRect(x: width - s.sideInset - fnW, y: y(2), width: fnW, height: s.rowHeight)))
        let innerL = s.sideInset + fnW + s.keyGap * 2
        let innerR = width - s.sideInset - fnW - s.keyGap * 2
        if layer == .letters {
            charRow(rows[2], row: 2, leftX: innerL, rightX: innerR)
        } else {
            let n = CGFloat(rows[2].count)
            let kw = (innerR - innerL - (n - 1) * s.keyGap) / n
            charRow(rows[2], row: 2, keyWidth: kw, leftX: innerL, rightX: innerR)
        }

        // 第四行：123/ABC、(地球)、空格、换行
        let modeW = 39.4 * scale
        let globeW = 39.4 * scale
        let retW = 85 * scale
        var x = s.sideInset
        let modeKind: KeyKind = layer == .letters ? .layer(.numbers) : .layer(.letters)
        out.append(Key(kind: modeKind, frame: CGRect(x: x, y: y(3), width: modeW, height: s.rowHeight)))
        x += modeW + s.keyGap
        // 全面屏机型由系统在键盘下方画地球键，这个位置放表情键（和原生一致）
        out.append(Key(kind: showGlobe ? .globe : .emoji, frame: CGRect(x: x, y: y(3), width: globeW, height: s.rowHeight)))
        x += globeW + s.keyGap
        let retX = width - s.sideInset - retW
        out.append(Key(kind: .space, frame: CGRect(x: x, y: y(3), width: retX - s.keyGap - x, height: s.rowHeight)))
        out.append(Key(kind: .ret, frame: CGRect(x: retX, y: y(3), width: retW, height: s.rowHeight)))
        return out
    }

    static var height: CGFloat {
        let s = KeyStyle.self
        return s.candidateBarHeight + s.topInset + 4 * s.rowHeight + 3 * s.rowGap + s.bottomInset
    }
}
