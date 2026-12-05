/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard iOS: 单手模式侧边控制栏（占总宽约 18%，位于缩窄后 82% 键区的对侧），
 * 提供「换边」（左右停靠切换）与「恢复」（退出单手模式回到全宽）两个按钮。
 */
import UIKit

protocol OneHandedSideRailViewDelegate: AnyObject {
    func oneHandedSideRailDidTapSwapSide(_ view: OneHandedSideRailView)
    func oneHandedSideRailDidTapRestore(_ view: OneHandedSideRailView)
}

final class OneHandedSideRailView: UIView {
    /// 单手模式下键盘主区占比（82%），侧栏占剩余 18%
    static let keyboardWidthRatio: CGFloat = 0.82

    weak var delegate: OneHandedSideRailViewDelegate?

    var isDark: Bool = false {
        didSet {
            guard oldValue != isDark else { return }
            applyTheme()
        }
    }

    /// 当前键区是否靠右（true = 侧栏在左，换边按钮指向左侧让键区移向左边；false = 侧栏在右，指向右侧）
    var isKeyboardRightAligned: Bool = true {
        didSet {
            guard oldValue != isKeyboardRightAligned else { return }
            applyTheme()
        }
    }

    private let stackView = UIStackView()
    private let swapButton = RailActionButton()
    private let restoreButton = RailActionButton()

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false

        stackView.axis = .vertical
        stackView.alignment = .center
        stackView.distribution = .equalSpacing
        stackView.spacing = 18
        stackView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stackView)

        swapButton.accessibilityLabel = "单手模式换边"
        swapButton.addTarget(self, action: #selector(handleSwapTap), for: .touchUpInside)

        restoreButton.accessibilityLabel = "恢复全宽键盘"
        restoreButton.addTarget(self, action: #selector(handleRestoreTap), for: .touchUpInside)

        stackView.addArrangedSubview(swapButton)
        stackView.addArrangedSubview(restoreButton)

        NSLayoutConstraint.activate([
            stackView.centerXAnchor.constraint(equalTo: centerXAnchor),
            stackView.centerYAnchor.constraint(equalTo: centerYAnchor, constant: 12),
            stackView.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 4),
            stackView.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -4),

            swapButton.widthAnchor.constraint(equalToConstant: 46),
            swapButton.heightAnchor.constraint(equalToConstant: 56),
            restoreButton.widthAnchor.constraint(equalToConstant: 46),
            restoreButton.heightAnchor.constraint(equalToConstant: 56),
        ])

        applyTheme()
    }

    required init?(coder: NSCoder) { fatalError() }

    func refreshTheme() {
        applyTheme()
    }

    private func applyTheme() {
        let theme = KeyStyle.theme(isDark)
        // 键区靠右时侧栏在左侧，换边箭头指向左（把键区拉到左边）；键区靠左时侧栏在右侧，指向右
        let swapIcon: MaterialIcon = isKeyboardRightAligned ? .arrowLeft : .arrowRight
        swapButton.configure(icon: swapIcon, title: "换边", theme: theme)
        restoreButton.configure(icon: .openInFull, title: "恢复", theme: theme)
    }

    @objc private func handleSwapTap() {
        delegate?.oneHandedSideRailDidTapSwapSide(self)
    }

    @objc private func handleRestoreTap() {
        delegate?.oneHandedSideRailDidTapRestore(self)
    }
}

private final class RailActionButton: UIControl {
    private let bgView = UIView()
    private let iconView = UIImageView()
    private let captionLabel = UILabel()
    private var normalBg: UIColor = .clear
    private var highlightBg: UIColor = .clear

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear

        bgView.isUserInteractionEnabled = false
        bgView.layer.cornerRadius = 14
        bgView.clipsToBounds = true
        bgView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(bgView)

        iconView.isUserInteractionEnabled = false
        iconView.contentMode = .center
        iconView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(iconView)

        captionLabel.isUserInteractionEnabled = false
        captionLabel.font = GboardFont.font(ofSize: 10.5, weight: .medium)
        captionLabel.textAlignment = .center
        captionLabel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(captionLabel)

        NSLayoutConstraint.activate([
            bgView.leadingAnchor.constraint(equalTo: leadingAnchor),
            bgView.trailingAnchor.constraint(equalTo: trailingAnchor),
            bgView.topAnchor.constraint(equalTo: topAnchor),
            bgView.bottomAnchor.constraint(equalTo: bottomAnchor),

            iconView.centerXAnchor.constraint(equalTo: centerXAnchor),
            iconView.topAnchor.constraint(equalTo: topAnchor, constant: 8),
            iconView.widthAnchor.constraint(equalToConstant: 24),
            iconView.heightAnchor.constraint(equalToConstant: 24),

            captionLabel.centerXAnchor.constraint(equalTo: centerXAnchor),
            captionLabel.topAnchor.constraint(equalTo: iconView.bottomAnchor, constant: 2),
            captionLabel.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 2),
            captionLabel.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -2),
        ])
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isHighlighted: Bool {
        didSet {
            bgView.backgroundColor = isHighlighted ? highlightBg : normalBg
        }
    }

    func configure(icon: MaterialIcon, title: String, theme: IfboardTheme) {
        normalBg = theme.altKeyBackground.withAlphaComponent(theme.isDark ? 0.72 : 0.85)
        highlightBg = theme.keyPressHighlight
        bgView.backgroundColor = isHighlighted ? highlightBg : normalBg
        iconView.image = MaterialIcons.image(icon, size: 22, color: theme.altKeyText)
        captionLabel.text = title
        captionLabel.textColor = theme.altKeyText
    }
}
