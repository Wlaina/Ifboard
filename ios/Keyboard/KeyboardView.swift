import UIKit

protocol KeyboardViewDelegate: AnyObject {
    func keyboardView(_ view: KeyboardView, didTap kind: KeyKind)
    func keyboardViewDidPressDown(_ view: KeyboardView, kind: KeyKind)
    var returnKeyTitle: String { get }
    var returnKeyIsPrimary: Bool { get }
}

enum ShiftState { case off, once, locked }

/// 自己画全部按键并自己处理触摸：比每个键一个 UIButton 更省内存，
/// 也方便做原生键盘那种"手指滑到哪个键就松开哪个键"。
final class KeyboardView: UIView {
    weak var delegate: KeyboardViewDelegate?

    var layer_: Layer = .letters { didSet { relayout() } }
    var shift: ShiftState = .off { didSet { setNeedsDisplay() } }
    var showGlobe = false { didSet { relayout() } }
    var isDark = false { didSet { backgroundColor = KeyStyle.background(isDark); setNeedsDisplay() } }

    private var keys: [Key] = []
    private var active: [UITouch: Int] = [:]     // 每根手指当前按在哪个键
    private let callout = CalloutView()
    private var repeatTimer: Timer?

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        contentMode = .redraw
        backgroundColor = KeyStyle.background(false)
        callout.isHidden = true
        addSubview(callout)
    }
    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        relayout()
    }

    func relayout() {
        keys = KeyboardLayout.keys(for: layer_, width: bounds.width,
                                   top: KeyStyle.candidateBarHeight + KeyStyle.topInset,
                                   showGlobe: showGlobe)
        setNeedsDisplay()
    }

    func refreshReturnKey() { setNeedsDisplay() }

    // MARK: 绘制

    override func draw(_ rect: CGRect) {
        let pressed = Set(active.values)
        for (i, key) in keys.enumerated() {
            drawKey(key, pressed: pressed.contains(i) && !isCharKey(key))
        }
    }

    private func isCharKey(_ k: Key) -> Bool { if case .char = k.kind { return true }; return false }

    private func drawKey(_ key: Key, pressed: Bool) {
        let r = key.frame
        let radius = KeyStyle.cornerRadius
        KeyStyle.keyShadow(isDark).setFill()
        UIBezierPath(roundedRect: r.offsetBy(dx: 0, dy: 1), cornerRadius: radius).fill()

        var fill = KeyStyle.keyFill(isDark, function: key.isFunction, pressed: pressed)
        if key.kind == .ret, delegate?.returnKeyIsPrimary == true {
            fill = pressed ? KeyStyle.keyFill(isDark, function: true, pressed: false) : .systemBlue
        }
        if key.kind == .shift, shift != .off {
            fill = KeyStyle.keyFill(isDark, function: false, pressed: false)
        }
        fill.setFill()
        UIBezierPath(roundedRect: r, cornerRadius: radius).fill()

        let fg = (key.kind == .ret && delegate?.returnKeyIsPrimary == true) ? UIColor.white : KeyStyle.text(isDark)
        switch key.kind {
        case .char(let c):
            drawText(displayText(c), in: r, font: KeyStyle.letterFont, color: fg)
        case .space:
            drawText("空格", in: r, font: KeyStyle.functionFont, color: fg)
        case .ret:
            drawText(delegate?.returnKeyTitle ?? "换行", in: r, font: KeyStyle.functionFont, color: fg)
        case .layer(let l):
            drawText(l == .letters ? "拼音" : l == .numbers ? "123" : "#+=", in: r, font: KeyStyle.functionFont, color: fg)
        case .shift:
            let name = shift == .locked ? "capslock.fill" : shift == .once ? "shift.fill" : "shift"
            drawSymbol(name, in: r, color: fg)
        case .backspace:
            drawSymbol(pressed ? "delete.left.fill" : "delete.left", in: r, color: fg)
        case .globe:
            drawSymbol("globe", in: r, color: fg)
        }
    }

    func displayText(_ c: String) -> String {
        guard layer_ == .letters else { return c }
        return shift == .off ? c : c.uppercased()
    }

    private func drawText(_ s: String, in r: CGRect, font: UIFont, color: UIColor) {
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        let size = (s as NSString).size(withAttributes: attrs)
        let p = CGPoint(x: r.midX - size.width / 2, y: r.midY - size.height / 2 - (font == KeyStyle.letterFont ? 1.5 : 0))
        (s as NSString).draw(at: p, withAttributes: attrs)
    }

    private func drawSymbol(_ name: String, in r: CGRect, color: UIColor) {
        let cfg = UIImage.SymbolConfiguration(pointSize: 19, weight: .regular)
        guard let img = UIImage(systemName: name, withConfiguration: cfg)?.withTintColor(color, renderingMode: .alwaysOriginal) else { return }
        img.draw(at: CGPoint(x: r.midX - img.size.width / 2, y: r.midY - img.size.height / 2))
    }

    // MARK: 触摸

    private func keyIndex(at p: CGPoint) -> Int? {
        // 按键之间的缝隙也算最近的键，和原生键盘一样不会"点空"
        if let i = keys.firstIndex(where: { $0.frame.insetBy(dx: -KeyStyle.keyGap / 2, dy: -KeyStyle.rowGap / 2).contains(p) }) {
            return i
        }
        guard p.y > KeyStyle.candidateBarHeight else { return nil }
        return keys.indices.min(by: { dist(keys[$0].frame, p) < dist(keys[$1].frame, p) })
    }

    private func dist(_ r: CGRect, _ p: CGPoint) -> CGFloat {
        let dx = max(r.minX - p.x, 0, p.x - r.maxX), dy = max(r.minY - p.y, 0, p.y - r.maxY)
        return dx * dx + dy * dy
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            // 新手指按下时，先把其他还按着的字符键提交掉（原生键盘的快速连打行为）
            for (other, idx) in active where isCharKey(keys[idx]) {
                commit(idx); active[other] = nil
            }
            guard let i = keyIndex(at: t.location(in: self)) else { continue }
            active[t] = i
            delegate?.keyboardViewDidPressDown(self, kind: keys[i].kind)
            showCallout(for: i)
            if keys[i].kind == .backspace { startRepeat() }
        }
        setNeedsDisplay()
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            guard let cur = active[t], let i = keyIndex(at: t.location(in: self)), i != cur else { continue }
            // 退格键按住时滑出去不切换
            if keys[cur].kind == .backspace { continue }
            active[t] = i
            showCallout(for: i)
        }
        setNeedsDisplay()
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches {
            guard let i = active.removeValue(forKey: t) else { continue }
            if keys[i].kind == .backspace {
                let fired = repeatFired
                stopRepeat()
                if fired { continue }
            }
            commit(i)
        }
        if active.isEmpty { callout.isHidden = true }
        setNeedsDisplay()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches { active[t] = nil }
        stopRepeat()
        callout.isHidden = true
        setNeedsDisplay()
    }

    private func commit(_ i: Int) {
        delegate?.keyboardView(self, didTap: keys[i].kind)
        callout.isHidden = true
    }

    private func showCallout(for i: Int) {
        guard case .char(let c) = keys[i].kind else { callout.isHidden = true; return }
        callout.show(text: displayText(c), keyFrame: keys[i].frame, dark: isDark, in: bounds)
    }

    // MARK: 退格长按连删

    private var repeatFired = false
    private func startRepeat() {
        repeatFired = false
        repeatTimer?.invalidate()
        repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.45, repeats: false) { [weak self] _ in
            guard let self else { return }
            self.repeatFired = true
            self.delegate?.keyboardView(self, didTap: .backspace)
            self.repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.09, repeats: true) { [weak self] _ in
                guard let self else { return }
                self.delegate?.keyboardView(self, didTap: .backspace)
            }
        }
    }
    private func stopRepeat() { repeatTimer?.invalidate(); repeatTimer = nil }
}

/// 字母键按下时弹出的放大气泡
final class CalloutView: UIView {
    private let label = UILabel()
    private let shape = CAShapeLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        layer.addSublayer(shape)
        shape.shadowOpacity = 0.25
        shape.shadowRadius = 2
        shape.shadowOffset = CGSize(width: 0, height: 1)
        label.font = KeyStyle.calloutFont
        label.textAlignment = .center
        addSubview(label)
    }
    required init?(coder: NSCoder) { fatalError() }

    func show(text: String, keyFrame k: CGRect, dark: Bool, in bounds: CGRect) {
        let extra: CGFloat = 11
        let topH: CGFloat = 54
        var w = k.width + extra * 2
        var x = k.minX - extra
        x = min(max(x, 0), bounds.width - w)
        w = min(w, bounds.width)
        let top = k.minY - topH - 4
        frame = CGRect(x: x, y: top, width: w, height: k.maxY - top)

        // 上宽下窄：气泡头 + 收窄到按键宽度的颈部 + 按键本体
        let kx = k.minX - x, r: CGFloat = 8
        let p = UIBezierPath()
        p.move(to: CGPoint(x: r, y: 0))
        p.addLine(to: CGPoint(x: w - r, y: 0))
        p.addQuadCurve(to: CGPoint(x: w, y: r), controlPoint: CGPoint(x: w, y: 0))
        p.addLine(to: CGPoint(x: w, y: topH - 6))
        p.addQuadCurve(to: CGPoint(x: kx + k.width, y: topH + 14), controlPoint: CGPoint(x: kx + k.width, y: topH))
        p.addLine(to: CGPoint(x: kx + k.width, y: frame.height - KeyStyle.cornerRadius))
        p.addQuadCurve(to: CGPoint(x: kx + k.width - KeyStyle.cornerRadius, y: frame.height), controlPoint: CGPoint(x: kx + k.width, y: frame.height))
        p.addLine(to: CGPoint(x: kx + KeyStyle.cornerRadius, y: frame.height))
        p.addQuadCurve(to: CGPoint(x: kx, y: frame.height - KeyStyle.cornerRadius), controlPoint: CGPoint(x: kx, y: frame.height))
        p.addLine(to: CGPoint(x: kx, y: topH + 14))
        p.addQuadCurve(to: CGPoint(x: 0, y: topH - 6), controlPoint: CGPoint(x: kx, y: topH))
        p.addLine(to: CGPoint(x: 0, y: r))
        p.addQuadCurve(to: CGPoint(x: r, y: 0), controlPoint: CGPoint(x: 0, y: 0))
        p.close()
        shape.path = p.cgPath
        shape.fillColor = KeyStyle.keyFill(dark, function: false, pressed: false).cgColor
        label.textColor = KeyStyle.text(dark)
        label.text = text
        label.frame = CGRect(x: 0, y: 4, width: w, height: topH - 8)
        isHidden = false
    }
}
