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

    var body: some View {
        NavigationStack {
            Form {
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
        }
    }
}
