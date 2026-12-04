import UIKit

/// 安卓版 Ifboard 使用的 Material Symbols Rounded（Apache-2.0）与 Gboard 风格 Shift 矢量图标。
/// 路径数据直接对应安卓 `app/src/main/res/drawable/` 下的矢量 XML，按需渲染并缓存为模板 `UIImage`。
enum MaterialIcon: String, Hashable {
    case capslockNone
    case capslockOnce
    case capslockLock
    case backspace
    case language
    case tagFaces
    case spaceBar
    case keyboardReturn
    case search
    case arrowForward
    case send
    case keyboardTab
    case done
    case sentimentSatisfied
    case settings
    case contentPaste
    case expandMore
}

enum MaterialIcons {
    private struct PathLayer {
        let data: String
        let filled: Bool
        let stroked: Bool
        let strokeWidth: CGFloat
        let lineCap: CGLineCap
        let lineJoin: CGLineJoin
    }

    private struct VectorSpec {
        let viewport: CGFloat
        let translateY: CGFloat
        let layers: [PathLayer]
    }

    private struct CacheKey: Hashable {
        let icon: MaterialIcon
        let sizeKey: Int
        let rgba: UInt32
    }

    private static var imageCache: [CacheKey: UIImage] = [:]
    private static var pathCache: [String: CGPath] = [:]

    private static let specs: [MaterialIcon: VectorSpec] = [
        .capslockNone: VectorSpec(
            viewport: 24,
            translateY: 0,
            layers: [
                PathLayer(
                    data: "M12,3.6 L21,12.4 H16.2 V20.2 H7.8 V12.4 H3 Z",
                    filled: false,
                    stroked: true,
                    strokeWidth: 1.9,
                    lineCap: .butt,
                    lineJoin: .round
                ),
            ]
        ),
        .capslockOnce: VectorSpec(
            viewport: 24,
            translateY: 0,
            layers: [
                PathLayer(
                    data: "M12,3.6 L21,12.4 H16.2 V20.2 H7.8 V12.4 H3 Z",
                    filled: true,
                    stroked: true,
                    strokeWidth: 1.9,
                    lineCap: .butt,
                    lineJoin: .round
                ),
            ]
        ),
        .capslockLock: VectorSpec(
            viewport: 24,
            translateY: 0,
            layers: [
                PathLayer(
                    data: "M12,3.6 L21,12.4 H16.2 V18.6 H7.8 V12.4 H3 Z",
                    filled: true,
                    stroked: true,
                    strokeWidth: 1.9,
                    lineCap: .butt,
                    lineJoin: .round
                ),
                PathLayer(
                    data: "M7.8,22.4 H16.2",
                    filled: false,
                    stroked: true,
                    strokeWidth: 1.9,
                    lineCap: .round,
                    lineJoin: .round
                ),
            ]
        ),
        .backspace: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M360-200q-20 0-37.5-9T294-234L153-434q-15-21-15-46t15-46l141-200q11-16 28.5-25t37.5-9h400q33 0 56.5 23.5T840-680v400q0 33-23.5 56.5T760-200H360Zm400-80v-400 400Zm-400 0h400v-400H360L218-480l142 200Zm200-144 76 76q11 11 28 11t28-11q11-11 11-28t-11-28l-76-76 76-76q11-11 11-28t-11-28q-11-11-28-11t-28 11l-76 76-76-76q-11-11-28-11t-28 11q-11 11-11 28t11 28l76 76-76 76q-11 11-11 28t11 28q11 11 28 11t28-11l76-76Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .language: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M480-80q-82 0-155-31.5t-127.5-86Q143-252 111.5-325T80-480q0-83 31.5-155.5t86-127Q252-817 325-848.5T480-880q83 0 155.5 31.5t127 86q54.5 54.5 86 127T880-480q0 82-31.5 155t-86 127.5q-54.5 54.5-127 86T480-80Zm0-82q26-36 45-75t31-83H404q12 44 31 83t45 75Zm-104-16q-18-33-31.5-68.5T322-320H204q29 50 72.5 87t99.5 55Zm208 0q56-18 99.5-55t72.5-87H638q-9 38-22.5 73.5T584-178ZM170-400h136q-3-20-4.5-39.5T300-480q0-21 1.5-40.5T306-560H170q-5 20-7.5 39.5T160-480q0 21 2.5 40.5T170-400Zm216 0h188q3-20 4.5-39.5T580-480q0-21-1.5-40.5T574-560H386q-3 20-4.5 39.5T380-480q0 21 1.5 40.5T386-400Zm268 0h136q5-20 7.5-39.5T800-480q0-21-2.5-40.5T790-560H654q3 20 4.5 39.5T660-480q0 21-1.5 40.5T654-400Zm-16-240h118q-29-50-72.5-87T584-782q18 33 31.5 68.5T638-640Zm-234 0h152q-12-44-31-83t-45-75q-26 36-45 75t-31 83Zm-200 0h118q9-38 22.5-73.5T376-782q-56 18-99.5 55T204-640Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .tagFaces: VectorSpec(
            viewport: 24,
            translateY: 0,
            layers: [
                PathLayer(
                    data: "M11.99,2C6.47,2 2,6.48 2,12s4.47,10 9.99,10C17.52,22 22,17.52 22,12S17.52,2 11.99,2zM12,20c-4.42,0 -8,-3.58 -8,-8s3.58,-8 8,-8 8,3.58 8,8 -3.58,8 -8,8zM15.5,11c0.83,0 1.5,-0.67 1.5,-1.5S16.33,8 15.5,8 14,8.67 14,9.5s0.67,1.5 1.5,1.5zM8.5,11c0.83,0 1.5,-0.67 1.5,-1.5S9.33,8 8.5,8 7,8.67 7,9.5 7.67,11 8.5,11zM12,17.5c2.33,0 4.31,-1.46 5.11,-3.5L6.89,14c0.8,2.04 2.78,3.5 5.11,3.5z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .spaceBar: VectorSpec(
            viewport: 24,
            translateY: 0,
            layers: [
                PathLayer(
                    data: "M18,9v4H6V9H4v6h16V9z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .keyboardReturn: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "m272-440 116 116q11 11 11 28t-11 28q-11 11-28 11t-28-11L148-452q-6-6-8.5-13t-2.5-15q0-8 2.5-15t8.5-13l184-184q11-11 28-11t28 11q11 11 11 28t-11 28L272-520h488v-120q0-17 11.5-28.5T800-680q17 0 28.5 11.5T840-640v120q0 33-23.5 56.5T760-440H272Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .search: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M380-320q-109 0-184.5-75.5T120-580q0-109 75.5-184.5T380-840q109 0 184.5 75.5T640-580q0 44-14 83t-38 69l224 224q11 11 11 28t-11 28q-11 11-28 11t-28-11L532-372q-30 24-69 38t-83 14Zm0-80q75 0 127.5-52.5T560-580q0-75-52.5-127.5T380-760q-75 0-127.5 52.5T200-580q0 75 52.5 127.5T380-400Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .arrowForward: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M647-440H200q-17 0-28.5-11.5T160-480q0-17 11.5-28.5T200-520h447L451-716q-12-12-11.5-28t12.5-28q12-11 28-11.5t28 11.5l264 264q6 6 8.5 13t2.5 15q0 8-2.5 15t-8.5 13L508-188q-11 11-27.5 11T452-188q-12-12-12-28.5t12-28.5l195-195Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .send: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M792-443 176-183q-20 8-38-3.5T120-220v-520q0-22 18-33.5t38-3.5l616 260q25 11 25 37t-25 37ZM200-280l474-200-474-200v140l240 60-240 60v140Zm0 0v-400 400Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .keyboardTab: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M840-240q-17 0-28.5-11.5T800-280v-400q0-17 11.5-28.5T840-720q17 0 28.5 11.5T880-680v400q0 17-11.5 28.5T840-240ZM567-440H120q-17 0-28.5-11.5T80-480q0-17 11.5-28.5T120-520h447L452-636q-11-11-11.5-27.5T452-692q11-11 28-11t28 11l184 184q6 6 8.5 13t2.5 15q0 8-2.5 15t-8.5 13L508-268q-11 11-27.5 11T452-268q-12-12-12-28.5t12-28.5l115-115Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .done: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "m382-354 339-339q12-12 28-12t28 12q12 12 12 28.5T777-636L410-268q-12 12-28 12t-28-12L182-440q-12-12-11.5-28.5T183-497q12-12 28.5-12t28.5 12l142 143Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .sentimentSatisfied: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M480-260q53 0 100.5-23t76.5-67q11-17 3-33.5T634-400q-8 0-14.5 3.5T609-386q-23 31-57 48.5T480-320q-38 0-72-17.5T351-386q-5-7-11.5-10.5T325-400q-18 0-26 16t3 32q29 45 76.5 68.5T480-260Zm140-260q25 0 42.5-17.5T680-580q0-25-17.5-42.5T620-640q-25 0-42.5 17.5T560-580q0 25 17.5 42.5T620-520Zm-280 0q25 0 42.5-17.5T400-580q0-25-17.5-42.5T340-640q-25 0-42.5 17.5T280-580q0 25 17.5 42.5T340-520ZM480-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-400Zm0 320q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .settings: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M433-80q-27 0-46.5-18T363-142l-9-66q-13-5-24.5-12T307-235l-62 26q-25 11-50 2t-39-32l-47-82q-14-23-8-49t27-43l53-40q-1-7-1-13.5v-27q0-6.5 1-13.5l-53-40q-21-17-27-43t8-49l47-82q14-23 39-32t50 2l62 26q11-8 23-15t24-12l9-66q4-26 23.5-44t46.5-18h94q27 0 46.5 18t23.5 44l9 66q13 5 24.5 12t22.5 15l62-26q25-11 50-2t39 32l47 82q14 23 8 49t-27 43l-53 40q1 7 1 13.5v27q0 6.5-2 13.5l53 40q21 17 27 43t-8 49l-48 82q-14 23-39 32t-50-2l-60-26q-11 8-23 15t-24 12l-9 66q-4 26-23.5 44T527-80h-94Zm49-260q58 0 99-41t41-99q0-58-41-99t-99-41q-59 0-99.5 41T342-480q0 58 40.5 99t99.5 41Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .contentPaste: VectorSpec(
            viewport: 960,
            translateY: 960,
            layers: [
                PathLayer(
                    data: "M200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h168q13-36 43.5-58t68.5-22q38 0 68.5 22t43.5 58h168q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm0-80h560v-560H200v560Zm120-80h200q17 0 28.5-11.5T560-320q0-17-11.5-28.5T520-360H320q-17 0-28.5 11.5T280-320q0 17 11.5 28.5T320-280Zm0-160h320q17 0 28.5-11.5T680-480q0-17-11.5-28.5T640-520H320q-17 0-28.5 11.5T280-480q0 17 11.5 28.5T320-440Zm0-160h320q17 0 28.5-11.5T680-640q0-17-11.5-28.5T640-680H320q-17 0-28.5 11.5T280-640q0 17 11.5 28.5T320-600Zm160-190q13 0 21.5-8.5T510-820q0-13-8.5-21.5T480-850q-13 0-21.5 8.5T450-820q0 13 8.5 21.5T480-790ZM200-200v-560 560Z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
        .expandMore: VectorSpec(
            viewport: 24,
            translateY: 0,
            layers: [
                PathLayer(
                    data: "M16.59,8.59L12,13.17 7.41,8.59 6,10l6,6 6,-6z",
                    filled: true,
                    stroked: false,
                    strokeWidth: 0,
                    lineCap: .butt,
                    lineJoin: .miter
                ),
            ]
        ),
    ]

    static func image(_ icon: MaterialIcon, size: CGFloat, color: UIColor) -> UIImage {
        let key = CacheKey(icon: icon, sizeKey: Int(round(size * 2)), rgba: rgbaKey(color))
        if let cached = imageCache[key] { return cached }
        guard let spec = specs[icon] else { return UIImage() }

        let renderer = UIGraphicsImageRenderer(size: CGSize(width: size, height: size))
        let img = renderer.image { ctx in
            let cg = ctx.cgContext
            let scale = size / spec.viewport
            cg.scaleBy(x: scale, y: scale)
            if spec.translateY != 0 {
                cg.translateBy(x: 0, y: spec.translateY)
            }
            for layer in spec.layers {
                let path = parsedPath(for: layer.data)
                if layer.filled {
                    cg.addPath(path)
                    cg.setFillColor(color.cgColor)
                    cg.fillPath(using: .winding)
                }
                if layer.stroked {
                    cg.addPath(path)
                    cg.setStrokeColor(color.cgColor)
                    cg.setLineWidth(layer.strokeWidth)
                    cg.setLineCap(layer.lineCap)
                    cg.setLineJoin(layer.lineJoin)
                    cg.strokePath()
                }
            }
        }.withRenderingMode(.alwaysOriginal)

        if imageCache.count > 128 {
            imageCache.removeAll(keepingCapacity: true)
        }
        imageCache[key] = img
        return img
    }

    static func draw(_ icon: MaterialIcon, centeredIn rect: CGRect, size: CGFloat, color: UIColor) {
        let img = image(icon, size: size, color: color)
        img.draw(at: CGPoint(x: rect.midX - size / 2, y: rect.midY - size / 2))
    }

    private static func rgbaKey(_ color: UIColor) -> UInt32 {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        let ri = UInt32(max(0, min(255, round(r * 255))))
        let gi = UInt32(max(0, min(255, round(g * 255))))
        let bi = UInt32(max(0, min(255, round(b * 255))))
        let ai = UInt32(max(0, min(255, round(a * 255))))
        return (ri << 24) | (gi << 16) | (bi << 8) | ai
    }

    private static func parsedPath(for data: String) -> CGPath {
        if let cached = pathCache[data] { return cached }
        let path = parseSVGPath(data)
        pathCache[data] = path
        return path
    }

    // MARK: 轻量 SVG Path 解析器（覆盖 M/L/H/V/C/S/Q/T/Z 及小写相对命令）

    private static func parseSVGPath(_ d: String) -> CGPath {
        let path = CGMutablePath()
        let bytes = Array(d.utf8)
        let count = bytes.count
        var i = 0

        var curX: CGFloat = 0
        var curY: CGFloat = 0
        var startX: CGFloat = 0
        var startY: CGFloat = 0
        var lastCtrlX: CGFloat = 0
        var lastCtrlY: CGFloat = 0
        var lastCmd: UInt8 = 0
        var currentCmd: UInt8 = 0

        @inline(__always)
        func skipSeparators() {
            while i < count {
                let c = bytes[i]
                if c == 32 || c == 44 || c == 9 || c == 10 || c == 13 { // space, ',', tab, \n, \r
                    i += 1
                } else {
                    break
                }
            }
        }

        @inline(__always)
        func isLetter(_ c: UInt8) -> Bool {
            (c >= 65 && c <= 90) || (c >= 97 && c <= 122)
        }

        func readNumber() -> CGFloat? {
            skipSeparators()
            guard i < count else { return nil }
            let start = i
            var hasDot = false
            var hasDigit = false

            if bytes[i] == 43 || bytes[i] == 45 { // '+' or '-'
                i += 1
            }
            while i < count {
                let c = bytes[i]
                if c >= 48 && c <= 57 {
                    hasDigit = true
                    i += 1
                } else if c == 46 && !hasDot { // '.'
                    hasDot = true
                    i += 1
                } else {
                    break
                }
            }
            guard hasDigit else {
                i = start
                return nil
            }
            // 可选科学计数法
            if i < count && (bytes[i] == 101 || bytes[i] == 69) {
                let expPos = i
                i += 1
                if i < count && (bytes[i] == 43 || bytes[i] == 45) {
                    i += 1
                }
                var expDigits = false
                while i < count && bytes[i] >= 48 && bytes[i] <= 57 {
                    expDigits = true
                    i += 1
                }
                if !expDigits { i = expPos }
            }
            let slice = String(bytes: bytes[start..<i], encoding: .ascii) ?? "0"
            return CGFloat(Double(slice) ?? 0)
        }

        while true {
            skipSeparators()
            guard i < count else { break }

            if isLetter(bytes[i]) {
                currentCmd = bytes[i]
                i += 1
            } else if currentCmd == 0 {
                break
            }

            switch currentCmd {
            case 77, 109: // M, m
                guard let x = readNumber(), let y = readNumber() else { currentCmd = 0; break }
                if currentCmd == 109 {
                    curX += x
                    curY += y
                } else {
                    curX = x
                    curY = y
                }
                startX = curX
                startY = curY
                path.move(to: CGPoint(x: curX, y: curY))
                lastCmd = currentCmd
                // 后续隐式坐标对按 L / l 解析
                currentCmd = (currentCmd == 109) ? 108 : 76

            case 76, 108: // L, l
                guard let x = readNumber(), let y = readNumber() else { currentCmd = 0; break }
                if currentCmd == 108 {
                    curX += x
                    curY += y
                } else {
                    curX = x
                    curY = y
                }
                path.addLine(to: CGPoint(x: curX, y: curY))
                lastCmd = currentCmd

            case 72, 104: // H, h
                guard let x = readNumber() else { currentCmd = 0; break }
                curX = (currentCmd == 104) ? (curX + x) : x
                path.addLine(to: CGPoint(x: curX, y: curY))
                lastCmd = currentCmd

            case 86, 118: // V, v
                guard let y = readNumber() else { currentCmd = 0; break }
                curY = (currentCmd == 118) ? (curY + y) : y
                path.addLine(to: CGPoint(x: curX, y: curY))
                lastCmd = currentCmd

            case 67, 99: // C, c
                guard let x1 = readNumber(), let y1 = readNumber(),
                      let x2 = readNumber(), let y2 = readNumber(),
                      let x = readNumber(), let y = readNumber() else { currentCmd = 0; break }
                let rel = (currentCmd == 99)
                let c1x = rel ? curX + x1 : x1
                let c1y = rel ? curY + y1 : y1
                let c2x = rel ? curX + x2 : x2
                let c2y = rel ? curY + y2 : y2
                let ex = rel ? curX + x : x
                let ey = rel ? curY + y : y
                path.addCurve(
                    to: CGPoint(x: ex, y: ey),
                    control1: CGPoint(x: c1x, y: c1y),
                    control2: CGPoint(x: c2x, y: c2y)
                )
                lastCtrlX = c2x
                lastCtrlY = c2y
                curX = ex
                curY = ey
                lastCmd = currentCmd

            case 83, 115: // S, s
                guard let x2 = readNumber(), let y2 = readNumber(),
                      let x = readNumber(), let y = readNumber() else { currentCmd = 0; break }
                let rel = (currentCmd == 115)
                let hasCubicPrev = (lastCmd == 67 || lastCmd == 99 || lastCmd == 83 || lastCmd == 115)
                let c1x = hasCubicPrev ? (2 * curX - lastCtrlX) : curX
                let c1y = hasCubicPrev ? (2 * curY - lastCtrlY) : curY
                let c2x = rel ? curX + x2 : x2
                let c2y = rel ? curY + y2 : y2
                let ex = rel ? curX + x : x
                let ey = rel ? curY + y : y
                path.addCurve(
                    to: CGPoint(x: ex, y: ey),
                    control1: CGPoint(x: c1x, y: c1y),
                    control2: CGPoint(x: c2x, y: c2y)
                )
                lastCtrlX = c2x
                lastCtrlY = c2y
                curX = ex
                curY = ey
                lastCmd = currentCmd

            case 81, 113: // Q, q
                guard let x1 = readNumber(), let y1 = readNumber(),
                      let x = readNumber(), let y = readNumber() else { currentCmd = 0; break }
                let rel = (currentCmd == 113)
                let cx = rel ? curX + x1 : x1
                let cy = rel ? curY + y1 : y1
                let ex = rel ? curX + x : x
                let ey = rel ? curY + y : y
                path.addQuadCurve(to: CGPoint(x: ex, y: ey), control: CGPoint(x: cx, y: cy))
                lastCtrlX = cx
                lastCtrlY = cy
                curX = ex
                curY = ey
                lastCmd = currentCmd

            case 84, 116: // T, t
                guard let x = readNumber(), let y = readNumber() else { currentCmd = 0; break }
                let rel = (currentCmd == 116)
                let hasQuadPrev = (lastCmd == 81 || lastCmd == 113 || lastCmd == 84 || lastCmd == 116)
                let cx = hasQuadPrev ? (2 * curX - lastCtrlX) : curX
                let cy = hasQuadPrev ? (2 * curY - lastCtrlY) : curY
                let ex = rel ? curX + x : x
                let ey = rel ? curY + y : y
                path.addQuadCurve(to: CGPoint(x: ex, y: ey), control: CGPoint(x: cx, y: cy))
                lastCtrlX = cx
                lastCtrlY = cy
                curX = ex
                curY = ey
                lastCmd = currentCmd

            case 90, 122: // Z, z
                path.closeSubpath()
                curX = startX
                curY = startY
                lastCmd = currentCmd
                currentCmd = 0

            default:
                currentCmd = 0
            }
        }

        return path
    }
}
