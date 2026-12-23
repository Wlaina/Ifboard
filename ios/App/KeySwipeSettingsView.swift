import SwiftUI

/// 「按键下滑动作」设置页（对齐安卓 `KeySwipeFragment.kt`）：
/// - 总开关默认关闭；关闭时保留已设置的动作，字母键照旧输入符号；
/// - 支持一键套用推荐配置、二次确认全部恢复默认、为任意字母键选默认符号 / 自定义文字 / iOS 实装命令。
struct KeySwipeSettingsView: View {
    @ObservedObject var store: SettingsStore

    @State private var showClearConfirm = false
    @State private var editingLetter: EditingLetter?

    private static let letterRows = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]

    private struct EditingLetter: Identifiable {
        let letter: Character
        var id: String { String(letter) }
    }

    private var directionPrefix: String {
        store.swipeSymbolDirection == .up ? "按住向上滑" : "按住向下滑"
    }

    var body: some View {
        Form {
            Section("下滑动作") {
                SettingToggleRow(
                    title: "启用下滑动作",
                    note: SettingDescriptions.keySwipeEnabled,
                    isOn: $store.keySwipeEnabled
                )
                .warmCardRow()
            }

            Section {
                SettingToggleRow(
                    title: "滑行输入",
                    note: SettingDescriptions.glideTyping,
                    isOn: $store.glideTyping
                )
                .warmCardRow()

                VStack(alignment: .leading, spacing: 4) {
                    Picker("下滑要滑多远", selection: $store.swipeTriggerDistance) {
                        ForEach(SwipeTriggerDistance.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.swipeTriggerDistance)
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                }
                .warmCardRow()

                VStack(alignment: .leading, spacing: 4) {
                    Picker("滑行启动灵敏度", selection: $store.glideStartSensitivity) {
                        ForEach(GlideStartSensitivity.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    Text(SettingDescriptions.glideStartSensitivity)
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                }
                .disabled(!store.glideTyping)
                .opacity(store.glideTyping ? 1.0 : 0.45)
                .warmCardRow()

                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "hand.raised.slash")
                        .foregroundStyle(AppTheme.brandInk)
                        .padding(.top, 2)
                    Text(SettingDescriptions.glideBlocksKeySwipe)
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .warmCardRow()
            } header: {
                Text("防误触与滑行协调")
            } footer: {
                Text("这里的「滑行输入」开关与「按键与手势」里的滑行输入完全同步。滑行输入过程中不会触发按键下滑动作。")
            }

            Section {
                SettingToggleRow(
                    title: "没指定动作的键不起作用",
                    note: "关着时，没指定的键照旧滑出符号",
                    isOn: $store.keySwipeRestSilent
                )
            }
            .disabled(!store.keySwipeEnabled)
            .opacity(store.keySwipeEnabled ? 1.0 : 0.45)

            Section("快速设置") {
                Button {
                    store.applyRecommendedKeySwipeBindings()
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("套用推荐配置")
                            .foregroundStyle(Color.primary)
                        Text("Z 撤销、X 剪切、C 复制、V 粘贴、A 光标移到行首、E 光标移到行尾。其他键保持不变")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 2)
                }
                .warmCardRow()

                Button(role: .destructive) {
                    showClearConfirm = true
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("全部恢复默认")
                            .foregroundStyle(.red)
                        Text("所有字母键滑动时都输入默认符号")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                    }
                    .padding(.vertical, 2)
                }
                .warmCardRow()
            }
            .disabled(!store.keySwipeEnabled)
            .opacity(store.keySwipeEnabled ? 1.0 : 0.45)

            ForEach(Self.letterRows, id: \.self) { row in
                Section("\(directionPrefix) · \(row.uppercased())") {
                    ForEach(Array(row), id: \.self) { letter in
                        Button {
                            editingLetter = EditingLetter(letter: letter)
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(String(letter).uppercased())
                                        .font(.body.weight(.medium))
                                        .foregroundStyle(Color.primary)
                                    Text(summaryText(for: letter))
                                        .font(.caption)
                                        .foregroundStyle(Color.secondary)
                                        .lineLimit(1)
                                }
                                Spacer()
                                if let binding = store.keySwipeBindings[letter], !binding.short.isEmpty {
                                    StatusPillBadge(
                                        text: binding.short,
                                        tint: AppTheme.brandInk,
                                        background: AppTheme.brandSoft
                                    )
                                }
                                Image(systemName: "chevron.right")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(.tertiary)
                            }
                            .padding(.vertical, 1)
                        }
                        .warmCardRow()
                    }
                }
                .disabled(!store.keySwipeEnabled)
                .opacity(store.keySwipeEnabled ? 1.0 : 0.45)
            }
        }
        .warmFormStyle()
        .navigationTitle("按键下滑动作")
        .navigationBarTitleDisplayMode(.inline)
        .alert("全部恢复默认？", isPresented: $showClearConfirm) {
            Button("恢复默认", role: .destructive) {
                store.clearAllKeySwipeBindings()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("已设置的动作和自定义文字都会清除。")
        }
        .sheet(item: $editingLetter) { item in
            KeySwipeActionPickerSheet(
                letter: item.letter,
                defaultSymbol: KeySwipeActions.defaultSymbols[item.letter] ?? "",
                current: store.keySwipeBindings[item.letter]
            ) { newBinding in
                store.setKeySwipeBinding(newBinding, for: item.letter)
            }
        }
    }

    private func summaryText(for letter: Character) -> String {
        if let binding = store.keySwipeBindings[letter] {
            return binding.label
        }
        if store.keySwipeRestSilent { return "默认：无动作" }
        let sym = KeySwipeActions.defaultSymbols[letter] ?? ""
        return "默认：输入 \(sym)"
    }
}

private struct KeySwipeActionPickerSheet: View {
    let letter: Character
    let defaultSymbol: String
    let current: KeySwipeBinding?
    let onSelect: (KeySwipeBinding?) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var showCustomTextEditor = false
    @State private var customText: String = ""

    var body: some View {
        CompatNavigationStack {
            List {
                Section("默认与自定义文字") {
                    Button {
                        onSelect(nil)
                        dismiss()
                    } label: {
                        HStack {
                            Text("默认：输入 \(defaultSymbol)")
                                .foregroundStyle(Color.primary)
                            Spacer()
                            if current == nil {
                                Image(systemName: "checkmark")
                                    .font(.body.weight(.semibold))
                                    .foregroundStyle(AppTheme.brand)
                            }
                        }
                    }

                    Button {
                        if case .text(let existing) = current {
                            customText = existing
                        } else {
                            customText = ""
                        }
                        showCustomTextEditor = true
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("输入自定义文字…")
                                    .foregroundStyle(Color.primary)
                                if case .text(let existing) = current {
                                    Text("当前：\(existing.replacingOccurrences(of: "\n", with: " "))")
                                        .font(.caption)
                                        .foregroundStyle(Color.secondary)
                                        .lineLimit(1)
                                }
                            }
                            Spacer()
                            if case .text = current {
                                Image(systemName: "checkmark")
                                    .font(.body.weight(.semibold))
                                    .foregroundStyle(AppTheme.brand)
                            }
                        }
                    }
                }

                if showCustomTextEditor {
                    Section("自定义文字内容（支持多行）") {
                        TextEditor(text: $customText)
                            .frame(minHeight: 84)
                        HStack {
                            Text("例如常用的一句话、表情、邮箱或网址")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                            Spacer()
                            Button("保存") {
                                onSelect(customText.isEmpty ? nil : .text(customText))
                                dismiss()
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(AppTheme.brand)
                        }
                    }
                }

                Section("快捷命令") {
                    let availableCommands = KeySwipeCommand.allCases.filter { cmd in
                        cmd != .clipboard || FeatureAvailability.clipboardAvailable
                    }
                    ForEach(availableCommands) { cmd in
                        let isSelected: Bool = {
                            if case .command(let active) = current {
                                return active == cmd
                            }
                            return false
                        }()
                        Button {
                            onSelect(.command(cmd))
                            dismiss()
                        } label: {
                            HStack {
                                Text(cmd.label)
                                    .foregroundStyle(Color.primary)
                                Spacer()
                                Text(cmd.short)
                                    .font(.caption)
                                    .foregroundStyle(Color.secondary)
                                if isSelected {
                                    Image(systemName: "checkmark")
                                        .font(.body.weight(.semibold))
                                        .foregroundStyle(AppTheme.brand)
                                }
                            }
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("\(String(letter).uppercased()) 键滑动时")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
        .tint(AppTheme.brand)
    }
}
