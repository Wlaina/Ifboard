import UIKit

enum TextEditingAction: Equatable {
    case moveLeft
    case moveRight
    case moveUp
    case moveDown
    case moveHome
    case moveEnd
    case copy
    case cut
    case paste
    case undo
    case redo
    case selectNote
    case backspace
}

protocol TextEditingPanelViewDelegate: AnyObject {
    func textEditingPanel(_ panel: TextEditingPanelView, didTrigger action: TextEditingAction, isRepeat: Bool)
    func textEditingPanelDidTriggerHaptic(_ panel: TextEditingPanelView, isRepeat: Bool)
}

/// 照安卓 `input/editing/TextEditingUi.kt` & `TextEditingWindow.kt` 实现的文本编辑面板：
/// - 左侧 70%：十字方向键（左/上/下/右，均支持长按连发）+ 中央「选区/状态」键 + 底排「行首 Home」「行尾 End」；
/// - 右侧 30%（alt 底色）：复制 / 剪切 / 粘贴 / 撤销·重做 / 退格（支持长按连删）；
/// - 兼容 iOS `UITextDocumentProxy` 限制：方向键、行首/行尾、粘贴、退格、内部撤销/重做及已选文本复制/剪切全部实装，
///   无法由扩展创建的跨行程序选区在「选区」键点击时给出清晰说明。
final class TextEditingPanelView: UIView {
    weak var delegate: TextEditingPanelViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    private let leftButton = EditPadButton(action: .moveLeft, repeats: true)
    private let upButton = EditPadButton(action: .moveUp, repeats: true)
    private let selectButton = EditPadButton(action: .selectNote, repeats: false)
    private let downButton = EditPadButton(action: .moveDown, repeats: true)
    private let rightButton = EditPadButton(action: .moveRight, repeats: true)
    private let homeButton = EditPadButton(action: .moveHome, repeats: false)
    private let endButton = EditPadButton(action: .moveEnd, repeats: false)

    private let copyButton = EditPadButton(action: .copy, repeats: false, altStyle: true)
    private let cutButton = EditPadButton(action: .cut, repeats: false, altStyle: true)
    private let pasteButton = EditPadButton(action: .paste, repeats: false, altStyle: true)
    private let undoButton = EditPadButton(action: .undo, repeats: false, altStyle: true)
    private let redoButton = EditPadButton(action: .redo, repeats: false, altStyle: true)
    private let backspaceButton = EditPadButton(action: .backspace, repeats: true, altStyle: true)

    private var allButtons: [EditPadButton] {
        [
            leftButton, upButton, selectButton, downButton, rightButton,
            homeButton, endButton, copyButton, cutButton, pasteButton,
            undoButton, redoButton, backspaceButton,
        ]
    }

    private var hasActiveSelection: Bool = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false
        setupLayout()
        applyTheme()
    }

    required init?(coder: NSCoder) { fatalError() }

    private func setupLayout() {
        for btn in allButtons {
            btn.translatesAutoresizingMaskIntoConstraints = false
            btn.onTrigger = { [weak self] action, isRepeat in
                guard let self else { return }
                self.delegate?.textEditingPanelDidTriggerHaptic(self, isRepeat: isRepeat)
                self.delegate?.textEditingPanel(self, didTrigger: action, isRepeat: isRepeat)
            }
            addSubview(btn)
        }

        let gap: CGFloat = 6
        let inset: CGFloat = 6

        // 左侧导航区容器（70%）与右侧操作列（30%）
        let leftZone = UILayoutGuide()
        let rightZone = UILayoutGuide()
        addLayoutGuide(leftZone)
        addLayoutGuide(rightZone)

        NSLayoutConstraint.activate([
            leftZone.leadingAnchor.constraint(equalTo: leadingAnchor, constant: inset),
            leftZone.topAnchor.constraint(equalTo: topAnchor, constant: inset),
            leftZone.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -inset),

            rightZone.leadingAnchor.constraint(equalTo: leftZone.trailingAnchor, constant: gap),
            rightZone.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -inset),
            rightZone.topAnchor.constraint(equalTo: topAnchor, constant: inset),
            rightZone.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -inset),
            rightZone.widthAnchor.constraint(equalTo: widthAnchor, multiplier: 0.30, constant: -inset),
        ])

        // 左侧 4 行结构：前 3 行给 左 + (上/选区/下) + 右，第 4 行给 行首 + 行尾
        NSLayoutConstraint.activate([
            homeButton.leadingAnchor.constraint(equalTo: leftZone.leadingAnchor),
            homeButton.bottomAnchor.constraint(equalTo: leftZone.bottomAnchor),
            homeButton.heightAnchor.constraint(equalTo: leftZone.heightAnchor, multiplier: 0.25, constant: -gap * 0.75),

            endButton.leadingAnchor.constraint(equalTo: homeButton.trailingAnchor, constant: gap),
            endButton.trailingAnchor.constraint(equalTo: leftZone.trailingAnchor),
            endButton.bottomAnchor.constraint(equalTo: leftZone.bottomAnchor),
            endButton.heightAnchor.constraint(equalTo: homeButton.heightAnchor),
            endButton.widthAnchor.constraint(equalTo: homeButton.widthAnchor),

            leftButton.leadingAnchor.constraint(equalTo: leftZone.leadingAnchor),
            leftButton.topAnchor.constraint(equalTo: leftZone.topAnchor),
            leftButton.bottomAnchor.constraint(equalTo: homeButton.topAnchor, constant: -gap),

            upButton.leadingAnchor.constraint(equalTo: leftButton.trailingAnchor, constant: gap),
            upButton.topAnchor.constraint(equalTo: leftZone.topAnchor),
            upButton.widthAnchor.constraint(equalTo: leftButton.widthAnchor),

            selectButton.leadingAnchor.constraint(equalTo: upButton.leadingAnchor),
            selectButton.trailingAnchor.constraint(equalTo: upButton.trailingAnchor),
            selectButton.topAnchor.constraint(equalTo: upButton.bottomAnchor, constant: gap),
            selectButton.heightAnchor.constraint(equalTo: upButton.heightAnchor),

            downButton.leadingAnchor.constraint(equalTo: upButton.leadingAnchor),
            downButton.trailingAnchor.constraint(equalTo: upButton.trailingAnchor),
            downButton.topAnchor.constraint(equalTo: selectButton.bottomAnchor, constant: gap),
            downButton.bottomAnchor.constraint(equalTo: homeButton.topAnchor, constant: -gap),
            downButton.heightAnchor.constraint(equalTo: upButton.heightAnchor),

            rightButton.leadingAnchor.constraint(equalTo: upButton.trailingAnchor, constant: gap),
            rightButton.trailingAnchor.constraint(equalTo: leftZone.trailingAnchor),
            rightButton.topAnchor.constraint(equalTo: leftZone.topAnchor),
            rightButton.bottomAnchor.constraint(equalTo: endButton.topAnchor, constant: -gap),
            rightButton.widthAnchor.constraint(equalTo: leftButton.widthAnchor),
        ])

        // 右侧 4 行操作列：第 1 行 复制/剪切，第 2 行 粘贴，第 3 行 撤销/重做，第 4 行 退格
        NSLayoutConstraint.activate([
            copyButton.leadingAnchor.constraint(equalTo: rightZone.leadingAnchor),
            copyButton.topAnchor.constraint(equalTo: rightZone.topAnchor),

            cutButton.leadingAnchor.constraint(equalTo: copyButton.trailingAnchor, constant: gap),
            cutButton.trailingAnchor.constraint(equalTo: rightZone.trailingAnchor),
            cutButton.topAnchor.constraint(equalTo: rightZone.topAnchor),
            cutButton.heightAnchor.constraint(equalTo: copyButton.heightAnchor),
            cutButton.widthAnchor.constraint(equalTo: copyButton.widthAnchor),

            pasteButton.leadingAnchor.constraint(equalTo: rightZone.leadingAnchor),
            pasteButton.trailingAnchor.constraint(equalTo: rightZone.trailingAnchor),
            pasteButton.topAnchor.constraint(equalTo: copyButton.bottomAnchor, constant: gap),
            pasteButton.heightAnchor.constraint(equalTo: copyButton.heightAnchor),

            undoButton.leadingAnchor.constraint(equalTo: rightZone.leadingAnchor),
            undoButton.topAnchor.constraint(equalTo: pasteButton.bottomAnchor, constant: gap),
            undoButton.heightAnchor.constraint(equalTo: copyButton.heightAnchor),

            redoButton.leadingAnchor.constraint(equalTo: undoButton.trailingAnchor, constant: gap),
            redoButton.trailingAnchor.constraint(equalTo: rightZone.trailingAnchor),
            redoButton.topAnchor.constraint(equalTo: pasteButton.bottomAnchor, constant: gap),
            redoButton.heightAnchor.constraint(equalTo: copyButton.heightAnchor),
            redoButton.widthAnchor.constraint(equalTo: undoButton.widthAnchor),

            backspaceButton.leadingAnchor.constraint(equalTo: rightZone.leadingAnchor),
            backspaceButton.trailingAnchor.constraint(equalTo: rightZone.trailingAnchor),
            backspaceButton.topAnchor.constraint(equalTo: undoButton.bottomAnchor, constant: gap),
            backspaceButton.bottomAnchor.constraint(equalTo: rightZone.bottomAnchor),
            backspaceButton.heightAnchor.constraint(equalTo: copyButton.heightAnchor),
        ])
    }

    func updateSelectionState(hasSelection: Bool) {
        hasActiveSelection = hasSelection
        let theme = KeyStyle.theme(isDark)
        selectButton.configure(
            text: hasSelection ? "已选" : "选区",
            icon: nil,
            active: hasSelection,
            theme: theme
        )
    }

    func refreshTheme() {
        applyTheme()
    }

    func cancelInteractions() {
        for btn in allButtons {
            btn.cancelRepeat()
        }
    }

    private func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        leftButton.configure(text: nil, icon: .arrowLeft, active: false, theme: theme)
        upButton.configure(text: nil, icon: .arrowUp, active: false, theme: theme)
        selectButton.configure(text: hasActiveSelection ? "已选" : "选区", icon: nil, active: hasActiveSelection, theme: theme)
        downButton.configure(text: nil, icon: .arrowDown, active: false, theme: theme)
        rightButton.configure(text: nil, icon: .arrowRight, active: false, theme: theme)
        homeButton.configure(text: nil, icon: .firstPage, active: false, theme: theme)
        endButton.configure(text: nil, icon: .lastPage, active: false, theme: theme)

        copyButton.configure(text: "复制", icon: nil, active: false, theme: theme)
        cutButton.configure(text: "剪切", icon: nil, active: false, theme: theme)
        pasteButton.configure(text: "粘贴", icon: nil, active: false, theme: theme)
        undoButton.configure(text: nil, icon: .undo, active: false, theme: theme)
        redoButton.configure(text: nil, icon: .redo, active: false, theme: theme)
        backspaceButton.configure(text: nil, icon: .backspace, active: false, theme: theme)
    }
}

private final class EditPadButton: UIControl {
    let editAction: TextEditingAction
    let repeats: Bool
    let altStyle: Bool

    var onTrigger: ((TextEditingAction, Bool) -> Void)?

    private let highlightOverlay = UIView()
    private let label = UILabel()
    private let iconView = UIImageView()
    private var longPressTimer: Timer?
    private var repeatTimer: Timer?

    init(action: TextEditingAction, repeats: Bool, altStyle: Bool = false) {
        self.editAction = action
        self.repeats = repeats
        self.altStyle = altStyle
        super.init(frame: .zero)

        layer.cornerRadius = 8
        clipsToBounds = true

        highlightOverlay.isUserInteractionEnabled = false
        highlightOverlay.alpha = 0
        highlightOverlay.translatesAutoresizingMaskIntoConstraints = false
        addSubview(highlightOverlay)

        label.textAlignment = .center
        label.isUserInteractionEnabled = false
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.75
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)

        iconView.contentMode = .center
        iconView.isUserInteractionEnabled = false
        iconView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(iconView)

        NSLayoutConstraint.activate([
            highlightOverlay.leadingAnchor.constraint(equalTo: leadingAnchor),
            highlightOverlay.trailingAnchor.constraint(equalTo: trailingAnchor),
            highlightOverlay.topAnchor.constraint(equalTo: topAnchor),
            highlightOverlay.bottomAnchor.constraint(equalTo: bottomAnchor),

            label.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 4),
            label.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            label.centerYAnchor.constraint(equalTo: centerYAnchor),

            iconView.centerXAnchor.constraint(equalTo: centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])

        addTarget(self, action: #selector(handleTouchDown), for: .touchDown)
        addTarget(self, action: #selector(handleTouchEnd), for: [.touchUpInside, .touchUpOutside, .touchCancel])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            highlightOverlay.alpha = isHighlighted ? 1 : 0
        }
    }

    func configure(text: String?, icon: MaterialIcon?, active: Bool, theme: IfboardTheme) {
        let bg: UIColor
        let fg: UIColor
        if active {
            bg = theme.genericActiveBackground
            fg = theme.genericActiveForeground
        } else if altStyle {
            bg = theme.altKeyBackground
            fg = theme.altKeyText
        } else {
            bg = theme.keyBackground
            fg = theme.keyText
        }
        backgroundColor = bg
        highlightOverlay.backgroundColor = theme.keyPressHighlight

        if let icon {
            iconView.isHidden = false
            label.isHidden = true
            iconView.image = MaterialIcons.image(icon, size: 22, color: fg)
        } else {
            iconView.isHidden = true
            label.isHidden = false
            label.text = text
            label.font = GboardFont.font(ofSize: 13.5, weight: active ? .semibold : .medium)
            label.textColor = fg
        }
    }

    func cancelRepeat() {
        longPressTimer?.invalidate()
        longPressTimer = nil
        repeatTimer?.invalidate()
        repeatTimer = nil
    }

    @objc private func handleTouchDown() {
        onTrigger?(editAction, false)
        guard repeats else { return }
        cancelRepeat()
        let delay = TimeInterval(SharedSettings.shared.longPressDelayMs) / 1000.0
        longPressTimer = Timer.scheduledTimer(withTimeInterval: delay, repeats: false) { [weak self] _ in
            guard let self else { return }
            self.onTrigger?(self.editAction, true)
            self.repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.065, repeats: true) { [weak self] _ in
                guard let self else { return }
                self.onTrigger?(self.editAction, true)
            }
        }
    }

    @objc private func handleTouchEnd() {
        cancelRepeat()
    }
}
