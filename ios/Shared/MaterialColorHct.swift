import Foundation

/// Material Color Utilities 的 HCT（Hue-Chroma-Tone）与 MD3 TonalSpot 调色板算法实现。
/// 严格对齐 Google material-color-utilities（CAM16 + ViewingConditions.DEFAULT + HctSolver + SchemeTonalSpot），
/// 与安卓 `ThemeMonet.kt` 的 MD3 色调输出保持逐字节一致。
enum MaterialColorHct {
    /// 与安卓 `ThemeMonet.kt` 中 `Theme.Monet` 构造器一一对应的 8 个 MD3 颜色角色（ARGB 0xAARRGGBB）。
    struct MonetPalette: Equatable {
        let isDark: Bool
        let surfaceContainer: UInt32
        let surfaceContainerHigh: UInt32
        let surfaceBright: UInt32
        let onSurface: UInt32
        let primary: UInt32
        let onPrimary: UInt32
        let secondaryContainer: UInt32
        let onSurfaceVariant: UInt32
    }

    /// 根据种子色（0xAARRGGBB 或 0xRRGGBB）生成 MD3 TonalSpot 浅色或深色 Monet 色板。
    /// 对应 Android 14+ / Material Theme Builder 角色映射：
    /// - Primary chroma = 36, Secondary chroma = 16, Neutral chroma = 6, NeutralVariant chroma = 8
    /// - Light: surfaceContainer=N94, surfaceContainerHigh=N92, surfaceBright=N98, onSurface=N10,
    ///          primary=P40, onPrimary=P100, secondaryContainer=S90, onSurfaceVariant=NV30
    /// - Dark:  surfaceContainer=N12, surfaceContainerHigh=N17, surfaceBright=N24, onSurface=N90,
    ///          primary=P80, onPrimary=P20, secondaryContainer=S30, onSurfaceVariant=NV80
    static func monetPalette(seedARGB: UInt32, isDark: Bool) -> MonetPalette {
        let opaqueSeed = seedARGB | 0xFF000000
        let hue = cam16Hue(fromARGB: opaqueSeed)
        // 灰色照常规彩度算会被染成彩色，换成淡的一档（和安卓 ThemeMonet.of 一致）
        let c = isGray(opaqueSeed) ? (primary: 12.0, secondary: 8.0, neutral: 2.0, variant: 2.0)
                                   : (primary: 36.0, secondary: 16.0, neutral: 6.0, variant: 8.0)

        if isDark {
            return MonetPalette(
                isDark: true,
                surfaceContainer: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 12.0),
                surfaceContainerHigh: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 17.0),
                surfaceBright: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 24.0),
                onSurface: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 90.0),
                primary: solveToInt(hueDegrees: hue, chroma: c.primary, tone: 80.0),
                onPrimary: solveToInt(hueDegrees: hue, chroma: c.primary, tone: 20.0),
                secondaryContainer: solveToInt(hueDegrees: hue, chroma: c.secondary, tone: 30.0),
                onSurfaceVariant: solveToInt(hueDegrees: hue, chroma: c.variant, tone: 80.0)
            )
        } else {
            return MonetPalette(
                isDark: false,
                surfaceContainer: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 94.0),
                surfaceContainerHigh: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 92.0),
                surfaceBright: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 98.0),
                onSurface: solveToInt(hueDegrees: hue, chroma: c.neutral, tone: 10.0),
                primary: solveToInt(hueDegrees: hue, chroma: c.primary, tone: 40.0),
                onPrimary: solveToInt(hueDegrees: hue, chroma: c.primary, tone: 100.0),
                secondaryContainer: solveToInt(hueDegrees: hue, chroma: c.secondary, tone: 90.0),
                onSurfaceVariant: solveToInt(hueDegrees: hue, chroma: c.variant, tone: 30.0)
            )
        }
    }

    static func isGray(_ argb: UInt32) -> Bool {
        let v = [argb >> 16 & 0xFF, argb >> 8 & 0xFF, argb & 0xFF]
        return v.max()! - v.min()! <= 14
    }

    // MARK: - 常量与矩阵

    private typealias Vec3 = (Double, Double, Double)
    private typealias Mat3 = (Vec3, Vec3, Vec3)

    private static let whitePointD65: Vec3 = (95.047, 100.0, 108.883)

    private static let xyzToCam16RGB: Mat3 = (
        (0.401288, 0.650173, -0.051461),
        (-0.250268, 1.204414, 0.045854),
        (-0.002079, 0.048952, 0.953127)
    )

    private static let scaledDiscountFromLinRGB: Mat3 = (
        (0.001200833568784504, 0.002389694492170889, 0.0002795742885861124),
        (0.0005891086651375999, 0.0029785502573438758, 0.0003270666104008398),
        (0.00010146692491640572, 0.0005364214359186694, 0.0032979401770712076)
    )

    private static let linRGBFromScaledDiscount: Mat3 = (
        (1373.2198709594231, -1100.4251190754821, -7.278681089101213),
        (-271.815969077903, 559.6580465743758, -32.46047482791194),
        (1.9622899599665666, -57.173814538844006, 308.7233197812385)
    )

    private static let yFromLinRGB: Vec3 = (0.2126, 0.7152, 0.0722)

    private static let criticalPlanes: [Double] = (0..<255).map { i in
        linearized(Double(i) + 0.5)
    }

    private struct ViewingConditions {
        let n: Double
        let aw: Double
        let nbb: Double
        let ncb: Double
        let c: Double
        let nc: Double
        let rgbD: Vec3
        let fl: Double
        let z: Double

        static let `default`: ViewingConditions = {
            let whitePoint = MaterialColorHct.whitePointD65
            let adaptingLuminance = (200.0 / Double.pi) * yFromLstar(50.0) / 100.0
            let backgroundLstar = 50.0
            let surround = 2.0

            let (rW, gW, bW) = matrixMultiply(whitePoint, xyzToCam16RGB)
            let f = 0.8 + (surround / 10.0)
            let c: Double
            if f >= 0.9 {
                c = 0.59 + (0.69 - 0.59) * ((f - 0.9) * 10.0)
            } else {
                c = 0.525 + (0.59 - 0.525) * ((f - 0.8) * 10.0)
            }
            var d = f * (1.0 - (1.0 / 3.6) * exp((-adaptingLuminance - 42.0) / 92.0))
            d = min(1.0, max(0.0, d))
            let nc = f
            let rgbD: Vec3 = (
                d * (100.0 / rW) + 1.0 - d,
                d * (100.0 / gW) + 1.0 - d,
                d * (100.0 / bW) + 1.0 - d
            )
            let k = 1.0 / (5.0 * adaptingLuminance + 1.0)
            let k4 = k * k * k * k
            let k4f = 1.0 - k4
            let fl = (k4 * adaptingLuminance) + (0.1 * k4f * k4f * pow(5.0 * adaptingLuminance, 1.0 / 3.0))
            let n = yFromLstar(backgroundLstar) / whitePoint.1
            let z = 1.48 + sqrt(n)
            let nbb = 0.725 / pow(n, 0.2)
            let ncb = nbb
            let rAF = pow(fl * rgbD.0 * rW / 100.0, 0.42)
            let gAF = pow(fl * rgbD.1 * gW / 100.0, 0.42)
            let bAF = pow(fl * rgbD.2 * bW / 100.0, 0.42)
            let rA = (400.0 * rAF) / (rAF + 27.13)
            let gA = (400.0 * gAF) / (gAF + 27.13)
            let bA = (400.0 * bAF) / (bAF + 27.13)
            let aw = ((2.0 * rA) + gA + (0.05 * bA)) * nbb
            return ViewingConditions(n: n, aw: aw, nbb: nbb, ncb: ncb, c: c, nc: nc, rgbD: rgbD, fl: fl, z: z)
        }()
    }

    // MARK: - 颜色空间基础函数

    private static func matrixMultiply(_ row: Vec3, _ m: Mat3) -> Vec3 {
        let a = row.0 * m.0.0 + row.1 * m.0.1 + row.2 * m.0.2
        let b = row.0 * m.1.0 + row.1 * m.1.1 + row.2 * m.1.2
        let c = row.0 * m.2.0 + row.1 * m.2.1 + row.2 * m.2.2
        return (a, b, c)
    }

    private static func linearized(_ rgbComponent: Double) -> Double {
        let normalized = rgbComponent / 255.0
        if normalized <= 0.040449936 {
            return normalized / 12.92 * 100.0
        }
        return pow((normalized + 0.055) / 1.055, 2.4) * 100.0
    }

    private static func delinearized(_ rgbComponent: Double) -> Int {
        let normalized = rgbComponent / 100.0
        let delin: Double
        if normalized <= 0.0031308 {
            delin = normalized * 12.92
        } else {
            delin = 1.055 * pow(normalized, 1.0 / 2.4) - 0.055
        }
        return min(255, max(0, Int((delin * 255.0).rounded())))
    }

    private static func trueDelinearized(_ rgbComponent: Double) -> Double {
        let normalized = rgbComponent / 100.0
        let delin: Double
        if normalized <= 0.0031308 {
            delin = normalized * 12.92
        } else {
            delin = 1.055 * pow(normalized, 1.0 / 2.4) - 0.055
        }
        return delin * 255.0
    }

    private static func labInvF(_ ft: Double) -> Double {
        let e = 216.0 / 24389.0
        let kappa = 24389.0 / 27.0
        let ft3 = ft * ft * ft
        if ft3 > e { return ft3 }
        return (116.0 * ft - 16.0) / kappa
    }

    private static func yFromLstar(_ lstar: Double) -> Double {
        100.0 * labInvF((lstar + 16.0) / 116.0)
    }

    private static func argbFromRGB(_ r: Int, _ g: Int, _ b: Int) -> UInt32 {
        (0xFF << 24) | (UInt32(r & 0xFF) << 16) | (UInt32(g & 0xFF) << 8) | UInt32(b & 0xFF)
    }

    private static func argbFromLinRGB(_ linrgb: Vec3) -> UInt32 {
        argbFromRGB(delinearized(linrgb.0), delinearized(linrgb.1), delinearized(linrgb.2))
    }

    private static func argbFromLstar(_ lstar: Double) -> UInt32 {
        let y = yFromLstar(lstar)
        let c = delinearized(y)
        return argbFromRGB(c, c, c)
    }

    private static func sanitizeDegrees(_ degrees: Double) -> Double {
        var deg = degrees.truncatingRemainder(dividingBy: 360.0)
        if deg < 0 { deg += 360.0 }
        return deg
    }

    private static func sanitizeRadians(_ angle: Double) -> Double {
        (angle + Double.pi * 8.0).truncatingRemainder(dividingBy: Double.pi * 2.0)
    }

    private static func signum(_ x: Double) -> Double {
        if x < 0 { return -1.0 }
        if x > 0 { return 1.0 }
        return 0.0
    }

    // MARK: - CAM16 色相提取

    static func cam16Hue(fromARGB argb: UInt32) -> Double {
        let vc = ViewingConditions.default
        let r = linearized(Double((argb >> 16) & 0xFF))
        let g = linearized(Double((argb >> 8) & 0xFF))
        let b = linearized(Double(argb & 0xFF))

        let x = 0.41233895 * r + 0.35762064 * g + 0.18051042 * b
        let y = 0.2126 * r + 0.7152 * g + 0.0722 * b
        let z = 0.01932141 * r + 0.11916382 * g + 0.95034478 * b

        let (rT, gT, bT) = matrixMultiply((x, y, z), xyzToCam16RGB)
        let rD = vc.rgbD.0 * rT
        let gD = vc.rgbD.1 * gT
        let bD = vc.rgbD.2 * bT

        let rAF = pow(vc.fl * abs(rD) / 100.0, 0.42)
        let gAF = pow(vc.fl * abs(gD) / 100.0, 0.42)
        let bAF = pow(vc.fl * abs(bD) / 100.0, 0.42)

        let rA = signum(rD) * 400.0 * rAF / (rAF + 27.13)
        let gA = signum(gD) * 400.0 * gAF / (gAF + 27.13)
        let bA = signum(bD) * 400.0 * bAF / (bAF + 27.13)

        let a = (11.0 * rA - 12.0 * gA + bA) / 11.0
        let bVal = (rA + gA - 2.0 * bA) / 9.0

        let atanDeg = atan2(bVal, a) * 180.0 / Double.pi
        if atanDeg < 0 { return atanDeg + 360.0 }
        if atanDeg >= 360.0 { return atanDeg - 360.0 }
        return atanDeg
    }

    // MARK: - HctSolver（与 Material Color Utilities 精确一致）

    static func solveToInt(hueDegrees: Double, chroma: Double, tone: Double) -> UInt32 {
        if chroma < 0.0001 || tone < 0.0001 || tone > 99.9999 {
            return argbFromLstar(tone)
        }
        let hueDeg = sanitizeDegrees(hueDegrees)
        let hueRad = hueDeg * Double.pi / 180.0
        let y = yFromLstar(tone)
        let exact = findResultByJ(hueRadians: hueRad, chroma: chroma, y: y)
        if exact != 0 {
            return exact
        }
        let linrgb = bisectToLimit(y: y, targetHue: hueRad)
        return argbFromLinRGB(linrgb)
    }

    private static func chromaticAdaptation(_ component: Double) -> Double {
        let af = pow(abs(component), 0.42)
        return signum(component) * 400.0 * af / (af + 27.13)
    }

    private static func inverseChromaticAdaptation(_ adapted: Double) -> Double {
        let adaptedAbs = abs(adapted)
        let base = max(0.0, 27.13 * adaptedAbs / (400.0 - adaptedAbs))
        return signum(adapted) * pow(base, 1.0 / 0.42)
    }

    private static func findResultByJ(hueRadians: Double, chroma: Double, y: Double) -> UInt32 {
        let vc = ViewingConditions.default
        var j = sqrt(y) * 11.0
        let tInnerCoeff = 1.0 / pow(1.64 - pow(0.29, vc.n), 0.73)
        let eHue = 0.25 * (cos(hueRadians + 2.0) + 3.8)
        let p1 = eHue * (50000.0 / 13.0) * vc.nc * vc.ncb
        let hSin = sin(hueRadians)
        let hCos = cos(hueRadians)

        for iterationRound in 0..<5 {
            let jNormalized = j / 100.0
            let alpha = (chroma == 0.0 || j == 0.0) ? 0.0 : chroma / sqrt(jNormalized)
            let t = pow(alpha * tInnerCoeff, 1.0 / 0.9)
            let ac = vc.aw * pow(jNormalized, 1.0 / vc.c / vc.z)
            let p2 = ac / vc.nbb
            let gamma = 23.0 * (p2 + 0.305) * t / (23.0 * p1 + 11.0 * t * hCos + 108.0 * t * hSin)
            let a = gamma * hCos
            let b = gamma * hSin
            let rA = (460.0 * p2 + 451.0 * a + 288.0 * b) / 1403.0
            let gA = (460.0 * p2 - 891.0 * a - 261.0 * b) / 1403.0
            let bA = (460.0 * p2 - 220.0 * a - 6300.0 * b) / 1403.0
            let rCScaled = inverseChromaticAdaptation(rA)
            let gCScaled = inverseChromaticAdaptation(gA)
            let bCScaled = inverseChromaticAdaptation(bA)
            let linrgb = matrixMultiply((rCScaled, gCScaled, bCScaled), linRGBFromScaledDiscount)
            if linrgb.0 < 0 || linrgb.1 < 0 || linrgb.2 < 0 {
                return 0
            }
            let fnj = yFromLinRGB.0 * linrgb.0 + yFromLinRGB.1 * linrgb.1 + yFromLinRGB.2 * linrgb.2
            if fnj <= 0 {
                return 0
            }
            if iterationRound == 4 || abs(fnj - y) < 0.002 {
                if linrgb.0 > 100.01 || linrgb.1 > 100.01 || linrgb.2 > 100.01 {
                    return 0
                }
                return argbFromLinRGB(linrgb)
            }
            j -= (fnj - y) * j / (2.0 * fnj)
        }
        return 0
    }

    private static func isBounded(_ x: Double) -> Bool {
        x >= 0.0 && x <= 100.0
    }

    private static func nthVertex(y: Double, n: Int) -> Vec3 {
        let kR = yFromLinRGB.0
        let kG = yFromLinRGB.1
        let kB = yFromLinRGB.2
        let coordA = (n % 4 <= 1) ? 0.0 : 100.0
        let coordB = (n % 2 == 0) ? 0.0 : 100.0
        if n < 4 {
            let g = coordA
            let b = coordB
            let r = (y - g * kG - b * kB) / kR
            return isBounded(r) ? (r, g, b) : (-1.0, -1.0, -1.0)
        } else if n < 8 {
            let b = coordA
            let r = coordB
            let g = (y - r * kR - b * kB) / kG
            return isBounded(g) ? (r, g, b) : (-1.0, -1.0, -1.0)
        } else {
            let r = coordA
            let g = coordB
            let b = (y - r * kR - g * kG) / kB
            return isBounded(b) ? (r, g, b) : (-1.0, -1.0, -1.0)
        }
    }

    private static func hueOf(_ linrgb: Vec3) -> Double {
        let scaledDiscount = matrixMultiply(linrgb, scaledDiscountFromLinRGB)
        let rA = chromaticAdaptation(scaledDiscount.0)
        let gA = chromaticAdaptation(scaledDiscount.1)
        let bA = chromaticAdaptation(scaledDiscount.2)
        let a = (11.0 * rA - 12.0 * gA + bA) / 11.0
        let b = (rA + gA - 2.0 * bA) / 9.0
        return atan2(b, a)
    }

    private static func areInCyclicOrder(_ a: Double, _ b: Double, _ c: Double) -> Bool {
        sanitizeRadians(b - a) < sanitizeRadians(c - a)
    }

    private static func bisectToSegment(y: Double, targetHue: Double) -> (Vec3, Vec3) {
        var left: Vec3 = (-1.0, -1.0, -1.0)
        var right: Vec3 = (-1.0, -1.0, -1.0)
        var leftHue = 0.0
        var rightHue = 0.0
        var initialized = false
        var uncut = true

        for n in 0..<12 {
            let mid = nthVertex(y: y, n: n)
            if mid.0 < 0 { continue }
            let midHue = hueOf(mid)
            if !initialized {
                left = mid
                right = mid
                leftHue = midHue
                rightHue = midHue
                initialized = true
                continue
            }
            if uncut || areInCyclicOrder(leftHue, midHue, rightHue) {
                uncut = false
                if areInCyclicOrder(leftHue, targetHue, midHue) {
                    right = mid
                    rightHue = midHue
                } else {
                    left = mid
                    leftHue = midHue
                }
            }
        }
        return (left, right)
    }

    private static func axisValue(_ v: Vec3, axis: Int) -> Double {
        switch axis {
        case 0: return v.0
        case 1: return v.1
        default: return v.2
        }
    }

    private static func setCoordinate(source: Vec3, coordinate: Double, target: Vec3, axis: Int) -> Vec3 {
        let s = axisValue(source, axis: axis)
        let tgt = axisValue(target, axis: axis)
        let t = (coordinate - s) / (tgt - s)
        return (
            source.0 + (target.0 - source.0) * t,
            source.1 + (target.1 - source.1) * t,
            source.2 + (target.2 - source.2) * t
        )
    }

    private static func bisectToLimit(y: Double, targetHue: Double) -> Vec3 {
        var (left, right) = bisectToSegment(y: y, targetHue: targetHue)
        var leftHue = hueOf(left)

        for axis in 0..<3 {
            let lv = axisValue(left, axis: axis)
            let rv = axisValue(right, axis: axis)
            if lv != rv {
                var lPlane: Int
                var rPlane: Int
                if lv < rv {
                    lPlane = Int(floor(trueDelinearized(lv) - 0.5))
                    rPlane = Int(ceil(trueDelinearized(rv) - 0.5))
                } else {
                    lPlane = Int(ceil(trueDelinearized(lv) - 0.5))
                    rPlane = Int(floor(trueDelinearized(rv) - 0.5))
                }
                for _ in 0..<8 {
                    if abs(rPlane - lPlane) <= 1 { break }
                    let mPlane = max(0, min(254, (lPlane + rPlane) / 2))
                    let midPlaneCoord = criticalPlanes[mPlane]
                    let mid = setCoordinate(source: left, coordinate: midPlaneCoord, target: right, axis: axis)
                    let midHue = hueOf(mid)
                    if areInCyclicOrder(leftHue, targetHue, midHue) {
                        right = mid
                        rPlane = mPlane
                    } else {
                        left = mid
                        leftHue = midHue
                        lPlane = mPlane
                    }
                }
            }
        }
        return ((left.0 + right.0) / 2.0, (left.1 + right.1) / 2.0, (left.2 + right.2) / 2.0)
    }
}
