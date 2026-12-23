import Foundation

enum TranslateOutcome {
    /// via：这句是谁翻的，显示在翻译栏的小标签里
    case ok(String, via: String)
    case failed(TranslateError)
}

/// 按设置选一家翻译并发请求（键盘和主 App 的「测试一下」共用）
@MainActor
final class Translator: NSObject, URLSessionTaskDelegate {
    static let shared = Translator()

    private var settings: SharedSettings { .shared }
    private lazy var session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.waitsForConnectivity = false
        return URLSession(configuration: c, delegate: self, delegateQueue: nil)
    }()

    /// 自动模式下谷歌连不上时先歇几分钟，直接用微软，免得每句话都白等
    private var googleRetryAt = Date.distantPast
    private static let googlePause: TimeInterval = 5 * 60
    private static let googlePatience: TimeInterval = 1.8

    private func secret(_ account: PairingKeychain.Account) -> String {
        PairingKeychain.shared.loadString(for: account) ?? ""
    }

    var aiConfig: AiEndpoint.Config? {
        let url = settings.aiUrl, model = settings.aiModel
        guard !url.isEmpty, !model.isEmpty else { return nil }
        return .init(url: url, model: model, key: secret(.aiKey))
    }

    private var serviceName: String {
        switch settings.translateService {
        case .ai: return settings.aiUrl.isEmpty ? "AI" : AiEndpoint.shortName(settings.aiUrl)
        case .deepl: return "DeepL"
        case .azure: return "Azure"
        case .baidu: return "百度"
        }
    }

    /// 还没翻之前，翻译栏小标签上写什么
    var plan: String {
        switch settings.translateSource {
        case .auto: return "自动"
        case .google: return "谷歌"
        case .bing: return "微软"
        case .yandex: return "Yandex"
        case .mymemory: return "MyMemory"
        case .custom: return serviceName
        }
    }

    /// 停下打字多久才去翻：自己的接口可能按次收费，多等一会儿
    var pause: TimeInterval { settings.translateSource == .custom ? 0.7 : 0.35 }

    /// 返回 nil：被取消了，什么都不用做
    func run(_ text: String, from: String, to: String) async -> TranslateOutcome? {
        switch settings.translateSource {
        case .auto: return await auto(text, from: from, to: to)
        case .google: return await attempt("连不上谷歌翻译", "谷歌") { TranslateAPI.google(text, from: from, to: to) }
        case .bing: return await attempt("连不上微软翻译", "微软") { TranslateAPI.bing(text, from: from, to: to) }
        case .yandex: return await attempt("连不上 Yandex 翻译", "Yandex") { TranslateAPI.yandex(text, from: from, to: to) }
        case .mymemory: return await attempt("连不上 MyMemory", "MyMemory") { try TranslateAPI.myMemory(text, from: from, to: to) }
        case .custom: return await custom(text, from: from, to: to)
        }
    }

    private func auto(_ text: String, from: String, to: String) async -> TranslateOutcome? {
        if Date() >= googleRetryAt {
            switch await attempt("", "谷歌", { TranslateAPI.google(text, from: from, to: to, timeout: Self.googlePatience) }) {
            case .ok(let t, let via): return .ok(t, via: "自动 · \(via)")
            case nil: return nil
            case .failed: googleRetryAt = Date().addingTimeInterval(Self.googlePause)
            }
        }
        switch await attempt("", "微软", { TranslateAPI.bing(text, from: from, to: to, timeout: 6) }) {
        case .ok(let t, let via): return .ok(t, via: "自动 · \(via)")
        case nil: return nil
        case .failed:
            googleRetryAt = .distantPast // 多半是整个断网了，网一好就该马上能用
            return .failed(.init(message: "没连上翻译，检查一下网络"))
        }
    }

    /// 用用户自己的接口翻一句
    func custom(_ text: String, from: String, to: String) async -> TranslateOutcome? {
        let offline = "接口没有连上"
        switch settings.translateService {
        case .ai:
            guard let cfg = aiConfig else { return .failed(.init(message: "还没设置 AI 接口", needsSetup: true)) }
            let prompt = TranslateAPI.aiPrompt(from: from, to: to, style: settings.translateAiStyle)
            return await wrap(offline, serviceName) { try await self.chat(cfg, system: prompt, user: text) }
        case .deepl:
            return await attempt(offline, serviceName) {
                try TranslateAPI.deepl(text, from: from, to: to, key: self.secret(.translateDeepL), address: self.settings.translateDeepLUrl)
            }
        case .azure:
            return await attempt(offline, serviceName) {
                try TranslateAPI.azure(text, from: from, to: to, key: self.secret(.translateAzure), region: self.settings.translateAzureRegion)
            }
        case .baidu:
            return await attempt(offline, serviceName) {
                try TranslateAPI.baidu(text, from: from, to: to, id: self.settings.translateBaiduId, key: self.secret(.translateBaidu),
                                       salt: String(UInt32.random(in: 1...UInt32.max)))
            }
        }
    }

    private func attempt(_ offline: String, _ via: String, _ make: () throws -> TranslateCall?) async -> TranslateOutcome? {
        let call: TranslateCall
        do {
            guard let c = try make() else { return .failed(.init(message: "这个地址用不了")) }
            call = c
        } catch {
            return .failed(error as? TranslateError ?? .init(message: offline))
        }
        return await wrap(offline, via) {
            let (data, code) = try await self.fetch(call.request)
            guard (200..<300).contains(code) else { throw TranslateError(message: call.httpError(code)) }
            return try call.parse(data)
        }
    }

    private func wrap(_ offline: String, _ via: String, _ body: () async throws -> String) async -> TranslateOutcome? {
        do {
            let t = try await body()
            if t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return .failed(.init(message: "没有得到译文")) }
            return .ok(t, via: via)
        } catch let e as TranslateError {
            return .failed(e)
        } catch is CancellationError {
            return nil
        } catch {
            if (error as? URLError)?.code == .cancelled { return nil }
            return .failed(.init(message: offline.isEmpty ? "没有连上" : offline))
        }
    }

    private func fetch(_ req: URLRequest) async throws -> (Data, Int) {
        let (data, resp) = try await session.data(for: req)
        return (data, (resp as? HTTPURLResponse)?.statusCode ?? 0)
    }

    // MARK: AI 接口

    private func chat(_ cfg: AiEndpoint.Config, system: String, user: String) async throws -> String {
        func call(_ extras: Bool) async throws -> (Data, Int) {
            guard let req = AiEndpoint.chatRequest(cfg, system: system, user: user, extras: extras) else {
                throw TranslateError(message: "接口地址不对", needsSetup: true)
            }
            return try await fetch(req)
        }
        var (data, code) = try await call(true)
        if code == 400 { (data, code) = try await call(false) }
        guard (200..<300).contains(code) else { throw TranslateError(message: AiEndpoint.errorText(code)) }
        guard let t = AiEndpoint.parseReply(data, source: user) else { throw TranslateError(message: "接口没有返回内容") }
        return t
    }

    /// 服务器上能用的模型
    func models(_ cfg: AiEndpoint.Config) async throws -> [String] {
        guard let req = AiEndpoint.request(cfg, path: "/models") else { throw TranslateError(message: "接口地址不对") }
        let (data, code) = try await fetch(req)
        guard (200..<300).contains(code) else { throw TranslateError(message: AiEndpoint.errorText(code)) }
        return AiEndpoint.parseModels(data)
    }

    /// 只在同一台服务器上跳转：请求头里有密钥，不能跟着跳到别处去
    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let same = task.originalRequest?.url?.host == request.url?.host && request.url?.scheme == "https"
        completionHandler(same ? request : nil)
    }
}
