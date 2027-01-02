import SwiftUI

/// 选一个：标题、当前值、说明
struct PickerRow<Value: Hashable>: View {
    let title: String
    let note: String
    @Binding var selection: Value
    let options: [(Value, String)]

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Picker(title, selection: $selection) {
                ForEach(options, id: \.0) { Text($0.1).tag($0.0) }
            }
            if !note.isEmpty {
                Text(note)
                    .font(.footnote)
                    .foregroundColor(AppTheme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

struct SliderRow: View {
    let title: String
    let note: String
    @Binding var value: Int
    let range: ClosedRange<Double>
    let step: Double
    let unit: String

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(title)
                Spacer()
                Text("\(value)\(unit)")
                    .foregroundColor(AppTheme.muted)
                    .monospacedDigit()
            }
            Slider(value: Binding(get: { Double(value) }, set: { value = Int($0.rounded()) }), in: range, step: step)
                .accessibilityLabel(title)
            if !note.isEmpty {
                Text(note)
                    .font(.footnote)
                    .foregroundColor(AppTheme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

struct BorderBeamSection: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    var body: some View {
        Section(header: SectionTitle("边框流光")) {
            SettingToggleRow(title: "边框流光", note: SettingDescriptions.borderBeam, isOn: $store.borderBeam)
                .settingAnchor("borderBeam", highlightedId: highlightedId)
            if store.borderBeam {
                PickerRow(title: "什么时候亮", note: "", selection: $store.borderBeamMode, options: BeamMode.allCases.map { ($0, $0.displayName) })
                    .warmCardRow()
                SliderRow(title: "流光的亮度", note: "", value: $store.borderBeamLevel, range: 20...100, step: 5, unit: "%")
                    .warmCardRow()
                PickerRow(title: "流光的配色", note: "", selection: $store.borderBeamTint, options: BeamTint.allCases.map { ($0, $0.displayName) })
                    .warmCardRow()
                if store.borderBeamTint == .custom {
                    ColorPicker("流光的颜色", selection: custom, supportsOpacity: false)
                        .warmCardRow()
                }
            }
        }
    }

    private var custom: Binding<Color> {
        Binding(
            get: { Color(uiColor: AppTheme.uiColor(store.borderBeamCustomARGB)) },
            set: { store.borderBeamCustomARGB = UIColor($0).opaqueARGB ?? store.borderBeamCustomARGB }
        )
    }
}

extension UIColor {
    var opaqueARGB: UInt32? {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0
        guard getRed(&r, green: &g, blue: &b, alpha: nil) else { return nil }
        func part(_ v: CGFloat) -> UInt32 { UInt32((min(max(v, 0), 1) * 255).rounded()) }
        return 0xFF000000 | part(r) << 16 | part(g) << 8 | part(b)
    }
}

/// 菜单里有哪些磁贴、谁在前面
struct MenuTilesView: View {
    @ObservedObject var store: SettingsStore

    private struct Tile: Identifiable {
        let id: String
        let name: String
    }

    /// 顺序和键盘上默认的一样
    private static let all = [
        Tile(id: "a:AutoSpace", name: "「. ,」后加空格"),
        Tile(id: "a:FloatingKeyboard", name: "单手模式"),
        Tile(id: "a:TextEditing", name: "文本编辑"),
        Tile(id: "a:QuickPhrase", name: "常用语"),
        Tile(id: "a:Transfer", name: "传输文件"),
        Tile(id: "a:ClipSync", name: "剪贴板同步"),
        Tile(id: "f:rime-traditionalization", name: "简体 / 繁体"),
        Tile(id: "f:rime-full_shape", name: "半角 / 全角"),
        Tile(id: "f:rime-emoji", name: "候选词带表情"),
        Tile(id: "f:rime-ascii_punct", name: "中文 / 英文标点"),
        Tile(id: "f:rime-search_single_char", name: "辅码查词单字优先"),
        Tile(id: "a:ThemeList", name: "主题"),
        Tile(id: "a:InputMethod", name: "输入法设置"),
        Tile(id: "a:ReloadConfig", name: "重载配置"),
        Tile(id: "a:Keyboard", name: "虚拟键盘"),
        Tile(id: "f:rime-schema", name: "输入方案"),
        Tile(id: "a:DictSync", name: "词库同步"),
    ]

    private var ordered: [Tile] {
        let rank = Dictionary(store.statusAreaOrder.enumerated().map { ($1, $0) }, uniquingKeysWith: { a, _ in a })
        return Self.all.enumerated()
            .sorted { (rank[$0.element.id] ?? 999, $0.offset) < (rank[$1.element.id] ?? 999, $1.offset) }
            .map { $0.element }
    }

    var body: some View {
        List {
            Section {
                ForEach(ordered) { tile in
                    Toggle(tile.name, isOn: Binding(
                        get: { !store.hiddenStatusTiles.contains(tile.id) },
                        set: { shown in
                            store.hiddenStatusTiles.removeAll { $0 == tile.id }
                            if !shown { store.hiddenStatusTiles.append(tile.id) }
                        }
                    ))
                    .warmCardRow()
                }
                .onMove { from, to in
                    var ids = ordered.map { $0.id }
                    ids.move(fromOffsets: from, toOffset: to)
                    store.statusAreaOrder = ids
                }
            } footer: {
                Text("关掉的不在菜单里显示。按住右边的横线可以拖动换位置。")
            }

            Section {
                Button("恢复默认") {
                    store.statusAreaOrder = []
                    store.hiddenStatusTiles = []
                }
                .foregroundColor(AppTheme.brandInk)
                .disabled(store.statusAreaOrder.isEmpty && store.hiddenStatusTiles.isEmpty)
                .warmCardRow()
            }
        }
        .environment(\.editMode, .constant(.active))
        .warmFormStyle()
        .navigationTitle("调整菜单里的磁贴")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// 自动检查更新：一天最多看一次，记录最新版本号并支持跳过此版本
enum UpdateCheck {
    static let currentVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"

    static var newVersion: String? {
        let s = SharedSettings.shared
        return UpdateReminderPolicy.visibleVersion(
            foundVersion: s.foundVersion,
            currentVersion: currentVersion,
            skippedVersion: s.skippedUpdateVersion,
            autoCheckEnabled: s.autoCheckUpdate
        )
    }

    static func skipVersion(_ version: String) {
        let clean = UpdateReminderPolicy.normalizeVersion(version)
        guard !clean.isEmpty else { return }
        SharedSettings.shared.skippedUpdateVersion = clean
        SettingsBridge.shared.syncInBackground()
    }

    @discardableResult
    static func runIfDue() async -> Bool {
        let s = SharedSettings.shared
        let now = Date().timeIntervalSince1970
        guard s.autoCheckUpdate, abs(now - s.lastUpdateCheck) > 24 * 3600,
              let url = URL(string: UpdateReminderPolicy.latestReleaseAPIURL) else { return false }
        var request = URLRequest(url: url, timeoutInterval: 10)
        request.setValue("Ifboard-iOS", forHTTPHeaderField: "User-Agent")
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = json["tag_name"] as? String else { return false }
        s.lastUpdateCheck = now
        let normalized = UpdateReminderPolicy.normalizeVersion(tag)
        let changed = s.foundVersion != normalized
        s.foundVersion = normalized
        SettingsBridge.shared.syncInBackground()
        return changed
    }
}
