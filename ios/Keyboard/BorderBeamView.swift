import UIKit

/// 边框流光：一段淡淡的光沿着键盘边缘走。转动交给系统的动画层，键盘本身不用重画。
/// iPhone 键盘下面还有系统的一条（地球、麦克风），光走到下边就隐去，再从另一侧冒出来，不会在中间画一道横线。
final class BorderBeamView: UIView {
    private let squeeze = CALayer()
    private let wheel = CAGradientLayer()
    private let edge = CALayer()
    private var builtSize: CGSize = .zero
    private var playing = false
    private var mode: BeamMode = .once
    private var generation = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        isAccessibilityElement = false
        backgroundColor = .clear
        wheel.type = .conic
        wheel.startPoint = CGPoint(x: 0.5, y: 0.5)
        wheel.endPoint = CGPoint(x: 1, y: 0.5)
        squeeze.addSublayer(wheel)
        layer.addSublayer(squeeze)
        layer.mask = edge
        layer.opacity = 0
    }

    required init?(coder: NSCoder) { fatalError() }

    func play(dark: Bool) {
        let s = SharedSettings.shared
        guard s.borderBeam, !s.disableAnimation, !UIAccessibility.isReduceMotionEnabled else { return stop() }
        mode = ProcessInfo.processInfo.isLowPowerModeEnabled ? .once : s.borderBeamMode
        let seed: UInt32
        switch s.borderBeamTint {
        case .custom: seed = s.borderBeamCustomARGB
        case .accent, .rainbow: seed = s.appAccent.tones(dark: dark).fill
        }
        var h: CGFloat = 0, sat: CGFloat = 0, b: CGFloat = 0
        IfboardTheme.color(seed | 0xFF000000).getHue(&h, saturation: &sat, brightness: &b, alpha: nil)
        // HSB 换成 HSL 的饱和度
        let light = b * (1 - sat / 2)
        let span = min(light, 1 - light)
        let level = Double(s.borderBeamLevel) / 100
        let stops = BeamMath.colors(hue: Double(h), saturation: span > 0 ? Double((b - light) / span) : 0,
                                    rainbow: s.borderBeamTint == .rainbow, dark: dark)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        wheel.colors = stops.map { Self.color($0, level: level) }
        CATransaction.commit()
        playing = true
        builtSize = .zero
        setNeedsLayout()
    }

    func stop() {
        playing = false
        generation += 1
        wheel.removeAllAnimations()
        layer.removeAnimation(forKey: "glow")
        layer.opacity = 0
        edge.contents = nil
        builtSize = .zero
    }

    private static func color(_ s: BeamMath.Stop, level: Double) -> CGColor {
        let v = s.lightness + s.saturation * min(s.lightness, 1 - s.lightness)
        let sat = v > 0 ? 2 * (1 - s.lightness / v) : 0
        return UIColor(hue: CGFloat(s.hue), saturation: CGFloat(sat), brightness: CGFloat(v), alpha: CGFloat(s.alpha * level)).cgColor
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard playing, bounds.width > 40, bounds.height > 40, builtSize != bounds.size else { return }
        builtSize = bounds.size
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        edge.frame = bounds
        edge.contentsScale = traitCollection.displayScale
        edge.contents = edgeImage().cgImage
        // 先转再拉成键盘的长宽比：走长边和短边一样从容
        let side = max(bounds.width, bounds.height) * 1.5
        squeeze.bounds = CGRect(x: 0, y: 0, width: side, height: side)
        squeeze.position = CGPoint(x: bounds.midX, y: bounds.midY)
        wheel.frame = squeeze.bounds
        squeeze.transform = CATransform3DMakeScale(bounds.width / max(bounds.width, bounds.height), bounds.height / max(bounds.width, bounds.height), 1)
        CATransaction.commit()
        animate()
    }

    private func animate() {
        generation += 1
        let now = generation
        let path = BeamMath.headings(width: Double(bounds.width), height: Double(bounds.height))
        // 光头在颜色圈里的位置要转到正在走的方向上
        func turn(_ laps: Double) -> Double { BeamMath.heading(path, laps: laps) - BeamMath.head * 2 * .pi }
        let intro = BeamMath.introSeconds
        let steps = 96
        let times = (0...steps).map { Double($0) / Double(steps) }

        let spin = CAKeyframeAnimation(keyPath: "transform.rotation.z")
        spin.keyTimes = times.map { NSNumber(value: $0) }
        spin.values = times.map { turn(BeamMath.laps($0 * intro, mode)) }
        let glow = CAKeyframeAnimation(keyPath: "opacity")
        glow.keyTimes = spin.keyTimes
        glow.values = times.map { BeamMath.strength($0 * intro, mode) }
        for a in [spin, glow] {
            a.duration = intro
            a.calculationMode = .linear
            a.fillMode = .forwards
            a.isRemovedOnCompletion = false
        }
        let mode = mode
        CATransaction.begin()
        CATransaction.setCompletionBlock { [weak self] in
            guard let self, self.playing, self.generation == now else { return }
            mode == .once ? self.stop() : self.cruise(from: BeamMath.laps(intro, mode), turn: turn)
        }
        wheel.add(spin, forKey: "spin")
        layer.add(glow, forKey: "glow")
        CATransaction.commit()
    }

    /// 开头几秒过去以后，慢慢地一直转
    private func cruise(from laps: Double, turn: (Double) -> Double) {
        let steps = 120
        let spin = CAKeyframeAnimation(keyPath: "transform.rotation.z")
        spin.values = (0...steps).map { turn(laps + Double($0) / Double(steps)) }
        spin.duration = BeamMath.lapSeconds(mode)
        spin.calculationMode = .linear
        spin.repeatCount = .infinity
        spin.isRemovedOnCompletion = false
        wheel.add(spin, forKey: "spin")
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer.removeAnimation(forKey: "glow")
        layer.opacity = Float(BeamMath.rest(mode))
        CATransaction.commit()
    }

    /// 细线加一圈晕开的光，存成一张图当遮罩；下边不画，左右两条到底部时渐隐
    private func edgeImage() -> UIImage {
        let size = bounds.size
        let format = UIGraphicsImageRendererFormat()
        format.scale = traitCollection.displayScale
        format.opaque = false
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            let r: CGFloat = 24
            func trace(_ inset: CGFloat) -> CGPath {
                let p = CGMutablePath()
                p.move(to: CGPoint(x: inset, y: size.height + 30))
                p.addArc(tangent1End: CGPoint(x: inset, y: inset), tangent2End: CGPoint(x: size.width / 2, y: inset), radius: r)
                p.addArc(tangent1End: CGPoint(x: size.width - inset, y: inset), tangent2End: CGPoint(x: size.width - inset, y: size.height), radius: r)
                p.addLine(to: CGPoint(x: size.width - inset, y: size.height + 30))
                return p
            }
            UIColor.black.setStroke()
            for width in stride(from: CGFloat(30), through: 4, by: -2) {
                c.setAlpha(0.045)
                c.setLineWidth(width)
                c.addPath(trace(0))
                c.strokePath()
            }
            c.setAlpha(0.9)
            c.setLineWidth(2)
            c.addPath(trace(1))
            c.strokePath()
            c.setAlpha(1)
            c.setBlendMode(.destinationIn)
            let fade = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(),
                                  colors: [UIColor.black.cgColor, UIColor.clear.cgColor] as CFArray, locations: [0, 1])
            if let fade {
                c.drawLinearGradient(fade, start: CGPoint(x: 0, y: size.height - 56), end: CGPoint(x: 0, y: size.height), options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
            }
        }
    }
}
