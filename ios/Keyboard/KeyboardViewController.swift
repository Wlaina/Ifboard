import UIKit

/// 让 UIDevice.playInputClick() 生效：输入视图必须遵守 UIInputViewAudioFeedback
final class KeyboardInputView: UIInputView, UIInputViewAudioFeedback {
    var enableInputClicksWhenVisible: Bool { true }
}

final class KeyboardViewController: UIInputViewController, KeyboardViewDelegate {
    private let keyboard = KeyboardView()
    private var heightConstraint: NSLayoutConstraint?
    private var lastShiftTap = Date.distantPast
    private lazy var haptic = UIImpactFeedbackGenerator(style: .light)

    override func loadView() {
        inputView = KeyboardInputView(frame: .zero, inputViewStyle: .keyboard)
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        keyboard.delegate = self
        keyboard.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(keyboard)
        NSLayoutConstraint.activate([
            keyboard.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            keyboard.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            keyboard.topAnchor.constraint(equalTo: view.topAnchor),
            keyboard.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        let h = view.heightAnchor.constraint(equalToConstant: KeyboardLayout.height)
        h.priority = UILayoutPriority(999)
        h.isActive = true
        heightConstraint = h
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        keyboard.showGlobe = needsInputModeSwitchKey
        updateAppearance()
        if hasFullAccess { haptic.prepare() }
    }

    override func traitCollectionDidChange(_ previous: UITraitCollection?) {
        super.traitCollectionDidChange(previous)
        updateAppearance()
    }

    override func textDidChange(_ textInput: UITextInput?) {
        updateAppearance()
        keyboard.refreshReturnKey()
    }

    private func updateAppearance() {
        let dark = textDocumentProxy.keyboardAppearance == .dark || traitCollection.userInterfaceStyle == .dark
        if keyboard.isDark != dark { keyboard.isDark = dark }
    }

    // MARK: KeyboardViewDelegate

    var returnKeyTitle: String {
        switch textDocumentProxy.returnKeyType ?? .default {
        case .go: return "前往"
        case .google, .yahoo, .search: return "搜索"
        case .join: return "加入"
        case .next: return "下一项"
        case .route: return "路线"
        case .send: return "发送"
        case .done: return "完成"
        case .emergencyCall: return "紧急呼叫"
        case .continue: return "继续"
        default: return "换行"
        }
    }

    var returnKeyIsPrimary: Bool {
        switch textDocumentProxy.returnKeyType ?? .default {
        case .default, .next, .continue: return false
        default: return textDocumentProxy.hasText || textDocumentProxy.enablesReturnKeyAutomatically != true
        }
    }

    func keyboardViewDidPressDown(_ view: KeyboardView, kind: KeyKind) {
        if hasFullAccess { haptic.impactOccurred() }
        UIDevice.current.playInputClick()
    }

    func keyboardView(_ view: KeyboardView, didTap kind: KeyKind) {
        let proxy = textDocumentProxy
        switch kind {
        case .char(let c):
            proxy.insertText(view.displayText(c))
            if view.shift == .once { view.shift = .off }
        case .space:
            proxy.insertText(" ")
            if view.layer_ != .letters { view.layer_ = .letters }
        case .ret:
            proxy.insertText("\n")
        case .backspace:
            proxy.deleteBackward()
        case .shift:
            let now = Date()
            if now.timeIntervalSince(lastShiftTap) < 0.3 {
                view.shift = .locked
            } else {
                view.shift = view.shift == .off ? .once : .off
            }
            lastShiftTap = now
        case .layer(let l):
            view.layer_ = l
        case .globe:
            advanceToNextInputMode()
        }
    }
}
