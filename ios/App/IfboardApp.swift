import SwiftUI

@main
struct IfboardApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

struct ContentView: View {
    @State private var sample = ""
    @State private var schema: RimeSchema = SharedSettings.shared.selectedSchema
    private let appGroupAvailable = SharedSettings.shared.isAppGroupAvailable

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("拼音方案", selection: $schema) {
                        ForEach(RimeSchema.allCases) { item in
                            Text(item.displayName).tag(item)
                        }
                    }
                    .pickerStyle(.inline)
                    .onChange(of: schema) { newValue in
                        SharedSettings.shared.selectedSchema = newValue
                    }
                } header: {
                    Text("雾凇拼音（Rime）")
                } footer: {
                    if appGroupAvailable {
                        Text("已启用 App Group，切换后重新弹出键盘即可生效；也可以在键盘候选栏为空时长按「中/英」键快速切换。")
                    } else {
                        Text("当前签名未启用 App Group，主 App 的设置无法直接同步到键盘扩展。请在键盘候选栏为空时长按左上角「中/英」键切换全拼与小鹤双拼。")
                    }
                }

                Section("启用键盘") {
                    Text("1. 打开「设置 → 通用 → 键盘 → 键盘 → 添加新键盘」，选择 Ifboard。")
                    Text("2. 点进 Ifboard，打开「允许完全访问」（剪贴板同步、触感反馈需要）。")
                    Button("打开本 App 的设置页") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                }

                Section("试一试") {
                    TextField("在这里切换到 Ifboard 打字", text: $sample)
                }

                Section {
                    Text("版本 \(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?")（iOS 移植预览版）")
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Ifboard")
            .onAppear {
                schema = SharedSettings.shared.selectedSchema
            }
        }
    }
}
