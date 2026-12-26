import SwiftUI
import UIKit

/// 挑主色：平时只露一行，点「更多颜色」展开全部（和安卓 `AccentPreference` 一样）
struct AccentPickerRow: View {
    @ObservedObject var store: SettingsStore

    @Environment(\.colorScheme) private var colorScheme
    @State private var expanded = false
    @State private var picking = false

    private let columns = Array(repeating: GridItem(.flexible(), spacing: 0), count: 4)

    private var collapsed: [AppAccent] {
        let presets = AppAccent.allCases.filter { $0 != .custom }
        let first = store.appAccent == .custom ? [] : [store.appAccent]
        return Array((first + presets.filter { !first.contains($0) }).prefix(3)) + [.custom]
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("主色")
                .foregroundColor(AppTheme.text)
            Text(store.unifiedColor ? SettingDescriptions.accentScopeAll : SettingDescriptions.accentScope)
                .font(.footnote)
                .foregroundColor(AppTheme.muted)
            if expanded {
                ForEach(AppAccent.Group.allCases) { group in
                    let list = AppAccent.allCases.filter { $0.group == group }
                    if list.count > 1 {
                        Text(group.rawValue)
                            .font(.footnote)
                            .foregroundColor(AppTheme.muted)
                            .padding(.top, 6)
                    }
                    swatches(list)
                }
            } else {
                swatches(collapsed)
            }
            Button(expanded ? "收起" : "更多颜色") {
                withAnimation(.easeInOut(duration: 0.2)) { expanded.toggle() }
            }
            .buttonStyle(.plain)
            .font(.system(size: 14, weight: .medium))
            .foregroundColor(AppTheme.brandInk)
            .frame(maxWidth: .infinity, minHeight: 40)
            .contentShape(Rectangle())
        }
        .padding(.vertical, 4)
        .sheet(isPresented: $picking) {
            SystemColorPicker(argb: store.appAccentCustomARGB) { argb in
                store.appAccentCustomARGB = argb
                store.appAccent = .custom
            }
            .ignoresSafeArea()
        }
    }

    private func swatches(_ list: [AppAccent]) -> some View {
        LazyVGrid(columns: columns, spacing: 8) {
            ForEach(list) { accent in
                swatch(accent, selected: accent == store.appAccent)
            }
        }
    }

    private func swatch(_ accent: AppAccent, selected: Bool) -> some View {
        let tones = accent.tones(dark: colorScheme == .dark)
        let fill = Color(uiColor: AppTheme.uiColor(tones.fill))
        return Button {
            if accent == .custom {
                picking = true
            } else {
                store.appAccent = accent
            }
        } label: {
            VStack(spacing: 4) {
                ZStack {
                    Circle()
                        .strokeBorder(selected ? fill : Color.clear, lineWidth: 2)
                        .frame(width: 42, height: 42)
                    if accent == .custom && !selected {
                        Circle()
                            .fill(AngularGradient(
                                colors: (0...6).map { Color(hue: Double($0 % 6) / 6, saturation: 0.55, brightness: 0.9) },
                                center: .center
                            ))
                            .frame(width: 32, height: 32)
                    } else {
                        Circle().fill(fill).frame(width: 32, height: 32)
                    }
                    if selected {
                        Image(systemName: "checkmark")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundColor(Color(uiColor: AppTheme.uiColor(tones.on)))
                    }
                }
                Text(accent.displayName)
                    .font(.system(size: 13))
                    .foregroundColor(selected ? AppTheme.text : AppTheme.muted)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// 系统的取色面板
private struct SystemColorPicker: UIViewControllerRepresentable {
    let argb: UInt32
    let onPick: (UInt32) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onPick: onPick) }

    func makeUIViewController(context: Context) -> UIColorPickerViewController {
        let picker = UIColorPickerViewController()
        picker.supportsAlpha = false
        picker.selectedColor = AppTheme.uiColor(argb)
        picker.title = "自己调颜色"
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIColorPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIColorPickerViewControllerDelegate {
        let onPick: (UInt32) -> Void
        init(onPick: @escaping (UInt32) -> Void) { self.onPick = onPick }

        func colorPickerViewController(_ controller: UIColorPickerViewController, didSelect color: UIColor, continuously: Bool) {
            var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0
            guard !continuously, color.getRed(&r, green: &g, blue: &b, alpha: nil) else { return }
            func part(_ v: CGFloat) -> UInt32 { UInt32((min(max(v, 0), 1) * 255).rounded()) }
            onPick(0xFF000000 | part(r) << 16 | part(g) << 8 | part(b))
        }
    }
}

struct GlideSensitivityRow: View {
    @ObservedObject var store: SettingsStore

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Picker("滑行输入触发灵敏度", selection: $store.glideStartSensitivity) {
                ForEach(GlideStartSensitivity.allCases) { item in
                    Text(item.displayName).tag(item)
                }
            }
            Text(SettingDescriptions.glideStartSensitivity)
                .font(.footnote)
                .foregroundColor(AppTheme.muted)
        }
        .disabled(!store.glideTyping)
        .opacity(store.glideTyping ? 1.0 : 0.45)
    }
}
