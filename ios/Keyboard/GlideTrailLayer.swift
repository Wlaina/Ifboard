/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard iOS: 独立 CAShapeLayer 滑行拖尾图层（对齐安卓 BaseKeyboard.kt:499-508, 721-766）。
 *
 * - 独立于静态键面缓存与水波纹层，更新 path 时禁用隐式动画，全程 GPU 合成、不触发 KeyboardView 重绘；
 * - 变细丝带（tapered ribbon）+ 头部圆帽：宽度 6.5pt，320ms 线性收细消失；
 * - 颜色跟随当前主题 `genericActiveBackground`，整层统一透明度 190/255（折返处无重叠加深）。
 */
import UIKit

final class GlideTrailLayer: CAShapeLayer {
    static let trailWidth: CGFloat = 6.5
    static let trailDuration: CFTimeInterval = 0.32
    static let trailAlpha: Float = 190.0 / 255.0

    private var scratchL: [CGPoint] = []
    private var scratchR: [CGPoint] = []
    private var hasActivePath: Bool = false

    override init() {
        super.init()
        configureDefaults()
    }

    override init(layer: Any) {
        super.init(layer: layer)
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        configureDefaults()
    }

    private func configureDefaults() {
        fillRule = .nonZero
        strokeColor = nil
        opacity = Self.trailAlpha
        actions = [
            "path": NSNull(),
            "fillColor": NSNull(),
            "opacity": NSNull(),
            "bounds": NSNull(),
            "position": NSNull(),
        ]
    }

    func applyTheme(_ theme: IfboardTheme) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        fillColor = theme.genericActiveBackground.withAlphaComponent(1.0).cgColor
        opacity = Self.trailAlpha
        CATransaction.commit()
    }

    func clear() {
        guard hasActivePath else { return }
        hasActivePath = false
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        path = nil
        CATransaction.commit()
    }

    /// 按当前时间戳更新丝带路径；返回 `true` 表示仍有未淡出完毕的点、需要继续下一帧
    @discardableResult
    func update(
        pointsXY: [Float],
        timestamps: [CFTimeInterval],
        count n: Int,
        now: CFTimeInterval,
        isGliding: Bool
    ) -> Bool {
        guard n >= 2, pointsXY.count >= 2 * n, timestamps.count >= n else {
            clear()
            return false
        }

        // 查找第一个仍在 320ms 可见窗口内的采样点
        var first = n
        for i in 0..<n {
            if (now - timestamps[i]) < Self.trailDuration {
                first = i
                break
            }
        }
        let count = n - first
        if count < 2 {
            clear()
            return isGliding
        }

        if scratchL.count < count {
            scratchL = [CGPoint](repeating: .zero, count: max(count * 2, 64))
            scratchR = [CGPoint](repeating: .zero, count: max(count * 2, 64))
        }

        for k in 0..<count {
            let i = first + k
            let a = max(i - 1, first)
            let b = min(i + 1, n - 1)
            var nx = -CGFloat(pointsXY[2 * b + 1] - pointsXY[2 * a + 1])
            var ny = CGFloat(pointsXY[2 * b] - pointsXY[2 * a])
            let len = hypot(nx, ny)
            if len > 1e-4 {
                nx /= len
                ny /= len
            } else {
                nx = 0
                ny = 0
            }
            let age = now - timestamps[i]
            let f = CGFloat(max(0.0, min(1.0, 1.0 - age / Self.trailDuration)))
            let half = Self.trailWidth * 0.5 * f
            let px = CGFloat(pointsXY[2 * i])
            let py = CGFloat(pointsXY[2 * i + 1])
            scratchL[k] = CGPoint(x: px + nx * half, y: py + ny * half)
            scratchR[k] = CGPoint(x: px - nx * half, y: py - ny * half)
        }

        let cgPath = CGMutablePath()
        cgPath.move(to: scratchL[0])
        for k in 1..<count {
            cgPath.addLine(to: scratchL[k])
        }
        for k in stride(from: count - 1, through: 0, by: -1) {
            cgPath.addLine(to: scratchR[k])
        }
        cgPath.closeSubpath()

        // 头部圆帽（与丝带同层填充，无重叠加深）
        let hx = CGFloat(pointsXY[2 * n - 2])
        let hy = CGFloat(pointsXY[2 * n - 1])
        let headF = CGFloat(max(0.0, min(1.0, 1.0 - (now - timestamps[n - 1]) / Self.trailDuration)))
        let headR = Self.trailWidth * 0.5 * headF
        if headR > 0.25 {
            cgPath.addEllipse(in: CGRect(x: hx - headR, y: hy - headR, width: headR * 2, height: headR * 2))
        }

        hasActivePath = true
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        path = cgPath
        CATransaction.commit()
        return true
    }
}
