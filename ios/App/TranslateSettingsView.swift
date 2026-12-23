import SwiftUI

/// 「翻译」分类页（对齐安卓 CategoryTranslateFragment）
struct TranslateSettingsView: View {
    @ObservedObject var store: SettingsStore
    let highlightedId: String?

    @State private var testing = false
    @State private var testResult = ""

    private var languageSummary: String {
        TranslateLang.shown(saved: store.translateLangs).map(\.name).joined(separator: "、")
    }

    var body: some View {
        Form {
            Section("用什么翻译") {
                choicePicker("翻译方式", selection: $store.translateSource, note: store.translateSource.note)
                    .settingAnchor("translateSource", highlightedId: highlightedId)

                NavigationLink {
                    TranslateLanguagesView(store: store)
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("翻译栏里的语言")
                        Text(languageSummary)
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                    }
                }
                .settingAnchor("translateLangs", highlightedId: highlightedId)

                SettingToggleRow(
                    title: "翻译时显示当前方案",
                    note: SettingDescriptions.translateShowScheme,
                    isOn: $store.translateShowScheme
                )
                .settingAnchor("translateShowScheme", highlightedId: highlightedId)
            }

            if store.translateSource == .custom {
                Section {
                    choicePicker("用哪个接口", selection: $store.translateService, note: store.translateService.note)
                        .settingAnchor("translateService", highlightedId: highlightedId)

                    NavigationLink {
                        TranslateAccountView(store: store, service: store.translateService)
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(store.translateService == .ai ? "AI 接口" : "账号和密钥")
                            Text(accountSummary)
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                        }
                    }
                    .warmCardRow()

                    if store.translateService == .ai {
                        VStack(alignment: .leading, spacing: 4) {
                            TextField("翻译风格，例如：口语一点", text: $store.translateAiStyle)
                            Text("告诉 AI 你想要什么样的译文，留空就按原文的语气")
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                        }
                        .warmCardRow()
                    }

                    if ready {
                        VStack(alignment: .leading, spacing: 4) {
                            Button(testing ? "正在测试…" : "测试一下") { test() }
                                .disabled(testing)
                            if !testResult.isEmpty {
                                Text(testResult)
                                    .font(.caption)
                                    .foregroundStyle(Color.secondary)
                            }
                        }
                        .warmCardRow()
                    }
                } header: {
                    Text("自己的接口")
                } footer: {
                    Text("密钥只存在这台设备的钥匙串里，只发给你填的那个接口。")
                }
            }
        }
        .warmFormStyle()
        .onChange(of: store.translateService) { _ in testResult = "" }
    }

    private func choicePicker<T: Hashable & CaseIterable & Identifiable>(
        _ title: String, selection: Binding<T>, note: String
    ) -> some View where T.AllCases: RandomAccessCollection, T: TranslateChoice {
        VStack(alignment: .leading, spacing: 4) {
            Picker(title, selection: selection) {
                ForEach(T.allCases) { item in
                    Text(item.displayName).tag(item)
                }
            }
            Text(note)
                .font(.caption)
                .foregroundStyle(Color.secondary)
        }
    }

    private func has(_ account: PairingKeychain.Account) -> Bool {
        PairingKeychain.shared.loadString(for: account)?.isEmpty == false
    }

    private var ready: Bool {
        switch store.translateService {
        case .ai: return !store.aiUrl.isEmpty && !store.aiModel.isEmpty
        case .deepl: return !store.translateDeepLUrl.isEmpty || has(.translateDeepL)
        case .azure: return has(.translateAzure)
        case .baidu: return has(.translateBaidu) && !store.translateBaiduId.isEmpty
        }
    }

    private var accountSummary: String {
        guard ready else { return "还没填，点这里填" }
        switch store.translateService {
        case .ai: return "\(AiEndpoint.displayName(store.aiUrl)) · \(store.aiModel)"
        case .deepl: return store.translateDeepLUrl.isEmpty ? "已填好，用 DeepL 官方接口" : "已填好 · \(store.translateDeepLUrl)"
        case .azure, .baidu: return "已填好"
        }
    }

    private func test() {
        testing = true
        testResult = ""
        Task { @MainActor in
            let r = await Translator.shared.custom("今天天气真好", from: "zh-CN", to: "en")
            testing = false
            switch r {
            case .ok(let t, _): testResult = "能用。「今天天气真好」→「\(t.prefix(60))」"
            case .failed(let e): testResult = "没成功：\(e.message)"
            case nil: testResult = ""
            }
        }
    }
}

protocol TranslateChoice {
    var displayName: String { get }
}

extension TranslateSource: TranslateChoice {}
extension TranslateService: TranslateChoice {}

/// 挑翻译栏里要出现的语言
private struct TranslateLanguagesView: View {
    @ObservedObject var store: SettingsStore

    private var picked: [String] { TranslateLang.shown(saved: store.translateLangs).map(\.code) }

    var body: some View {
        Form {
            Section {
                ForEach(TranslateLang.all) { lang in
                    let on = picked.contains(lang.code)
                    Button {
                        toggle(lang.code, on: on)
                    } label: {
                        HStack {
                            Text(lang.name).foregroundStyle(Color.primary)
                            Spacer()
                            if on {
                                Image(systemName: "checkmark").foregroundStyle(AppTheme.brandInk)
                            }
                        }
                    }
                    .disabled(on ? picked.count <= 2 : picked.count >= TranslateLang.maxShown)
                    .accessibilityAddTraits(on ? .isSelected : [])
                    .warmCardRow()
                }
            } footer: {
                Text("在翻译栏里点语言会在这几种之间切换，长按可以直接选。至少两种，最多 \(TranslateLang.maxShown) 种。")
            }
        }
        .warmFormStyle()
        .navigationTitle("翻译栏里的语言")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func toggle(_ code: String, on: Bool) {
        let next = on ? picked.filter { $0 != code } : picked + [code]
        store.translateLangs = TranslateLang.all.map(\.code).filter(next.contains).joined(separator: ",")
    }
}

/// 填某一家的账号和密钥
private struct TranslateAccountView: View {
    @ObservedObject var store: SettingsStore
    let service: TranslateService

    @Environment(\.dismiss) private var dismiss
    @State private var key = ""
    @State private var address = ""
    @State private var extra = ""
    @State private var message = ""
    @State private var models: [String] = []
    @State private var loadingModels = false
    @State private var loaded = false

    private var account: PairingKeychain.Account {
        switch service {
        case .ai: return .aiKey
        case .deepl: return .translateDeepL
        case .azure: return .translateAzure
        case .baidu: return .translateBaidu
        }
    }

    private var hasKey: Bool { PairingKeychain.shared.loadString(for: account)?.isEmpty == false }

    var body: some View {
        Form {
            Section {
                switch service {
                case .ai:
                    Menu(AiEndpoint.presets.first { $0.url == address }?.name ?? "选一家常用的") {
                        ForEach(AiEndpoint.presets) { p in
                            Button(p.name) { address = p.url }
                        }
                    }
                    .warmCardRow()
                    plain("接口地址", $address)
                    secret("密钥")
                    plain("模型名", $extra)
                    Button(loadingModels ? "正在获取…" : "从服务器获取模型") { loadModels() }
                        .disabled(loadingModels)
                        .warmCardRow()
                case .deepl:
                    secret("密钥")
                    plain("地址（用官方的就留空）", $address)
                case .azure:
                    secret("密钥")
                    plain("区域，例如 eastasia", $extra)
                case .baidu:
                    plain("APP ID", $extra)
                    secret("密钥")
                }
            } footer: {
                Text(hint)
            }

            if !models.isEmpty {
                Section("点一个模型") {
                    ForEach(models, id: \.self) { m in
                        Button {
                            extra = m
                        } label: {
                            HStack {
                                Text(m).foregroundStyle(Color.primary)
                                Spacer()
                                if m == extra { Image(systemName: "checkmark").foregroundStyle(AppTheme.brandInk) }
                            }
                        }
                        .warmCardRow()
                    }
                }
            }

            Section {
                Button("保存") { save() }
                    .warmCardRow()
                if hasKey {
                    Button("删除已保存的密钥", role: .destructive) {
                        PairingKeychain.shared.deleteString(for: account)
                        store.objectWillChange.send()
                        message = "已删除"
                    }
                    .warmCardRow()
                }
            } footer: {
                Text(message)
            }
        }
        .warmFormStyle()
        .navigationTitle(service == .ai ? "AI 接口" : service.displayName)
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard !loaded else { return }
            loaded = true
            switch service {
            case .ai: (address, extra) = (store.aiUrl, store.aiModel)
            case .deepl: address = store.translateDeepLUrl
            case .azure: extra = store.translateAzureRegion
            case .baidu: extra = store.translateBaiduId
            }
        }
    }

    private var hint: String {
        switch service {
        case .ai: return "支持 OpenAI 格式的接口。先填地址和密钥，再获取模型来选。翻译的文字会发给这个接口。"
        case .deepl: return "用官方接口只填密钥。自己搭的 DeepLX 填地址，有访问密码再填密钥。"
        case .azure: return "在 Azure 门户新建「翻译」资源，在「密钥和终结点」里能看到这两项。"
        case .baidu: return "在百度翻译开放平台开通「通用文本翻译」，开发者信息里能看到这两项。"
        }
    }

    private func plain(_ title: String, _ text: Binding<String>) -> some View {
        TextField(title, text: text)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .warmCardRow()
    }

    private func secret(_ title: String) -> some View {
        SecureField(hasKey ? "已保存，留空则不改" : title, text: $key)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .warmCardRow()
    }

    private func trimmed(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// 换了服务器就不能再把原来的密钥发过去
    private func currentKey(for url: String, saved: String) -> String {
        let k = trimmed(key)
        return !k.isEmpty || url != saved ? k : PairingKeychain.shared.loadString(for: account) ?? ""
    }

    private func loadModels() {
        guard let url = AiEndpoint.normalizeUrl(address) else {
            message = "地址不对。公网地址要用 https 开头"
            return
        }
        let cfg = AiEndpoint.Config(url: url, model: "", key: currentKey(for: url, saved: store.aiUrl))
        loadingModels = true
        message = ""
        Task { @MainActor in
            do {
                models = try await Translator.shared.models(cfg)
                message = models.isEmpty ? "这个接口没有列出模型，自己填模型名" : ""
            } catch {
                message = (error as? TranslateError)?.message ?? "没有连上"
            }
            loadingModels = false
        }
    }

    private func save() {
        var fixed = ""
        if !trimmed(address).isEmpty {
            guard let u = AiEndpoint.normalizeUrl(address) else {
                message = "地址不对。公网地址要用 https 开头"
                return
            }
            fixed = u
        }
        let k = trimmed(key)
        let x = trimmed(extra)
        switch service {
        case .ai:
            guard !fixed.isEmpty else { message = "还没填接口地址"; return }
            guard !x.isEmpty else { message = "还没填模型名"; return }
            writeKey(k, addressChanged: fixed != store.aiUrl)
            store.aiUrl = fixed
            store.aiModel = x
        case .deepl:
            let changed = fixed != store.translateDeepLUrl
            guard !fixed.isEmpty || !k.isEmpty || hasKey && !changed else { message = "还没填密钥"; return }
            writeKey(k, addressChanged: changed)
            store.translateDeepLUrl = fixed
        case .azure:
            guard !k.isEmpty || hasKey else { message = "还没填密钥"; return }
            writeKey(k, addressChanged: false)
            store.translateAzureRegion = x.lowercased().replacingOccurrences(of: " ", with: "")
        case .baidu:
            guard !x.isEmpty else { message = "还没填 APP ID"; return }
            guard !k.isEmpty || hasKey else { message = "还没填密钥"; return }
            writeKey(k, addressChanged: false)
            store.translateBaiduId = x
        }
        store.objectWillChange.send()
        dismiss()
    }

    private func writeKey(_ k: String, addressChanged: Bool) {
        if !k.isEmpty || addressChanged {
            PairingKeychain.shared.saveString(k, for: account)
        }
    }
}
