import Foundation
import XCTest
@testable import ClipSyncCore

/// 自建中继：地址与配对信息（对齐安卓 SyncInviteTest、Windows SyncInviteTests），以及同步进度按服务器和房间分开
final class SelfHostedRelayTests: XCTestCase {
    private let key = String(repeating: "a1", count: 32)

    func testServerOrigin() {
        XCTAssertEqual(SyncInvite.serverOrigin(" relay.example.com/ "), "https://relay.example.com")
        XCTAssertEqual(SyncInvite.serverOrigin("https://Relay.Example.com:443"), "https://relay.example.com")
        XCTAssertEqual(SyncInvite.serverOrigin("relay.example.com:8443"), "https://relay.example.com:8443")
        XCTAssertEqual(SyncInvite.serverOrigin("http://192.168.1.20:9854"), "http://192.168.1.20:9854")
        for bad in ["", "https://", "http://relay.example.com", "relay.example.com/ifboard", "a@relay.example.com",
                    "relay.example.com?x", "relay example.com", "https://relay.example.com/ifboard/\(key)"] {
            XCTAssertNil(SyncInvite.serverOrigin(bad), bad)
        }
    }

    func testSelfHostedUrl() {
        let origin = "https://relay.example.com"
        let url = "\(origin)/ifboard/\(key)"
        XCTAssertEqual(SyncInvite.selfHostedUrl(origin: origin, key: key), url)
        for bad in ["", String(key.dropLast()), key + "0", key.uppercased(), String(repeating: "g", count: 64)] {
            XCTAssertNil(SyncInvite.selfHostedUrl(origin: origin, key: bad))
        }
        XCTAssertTrue(SyncInvite.isSelfHosted(url + "/"))
        XCTAssertFalse(SyncInvite.isSelfHosted("https://ifboard-relay.demo.workers.dev"))
        let parts = SyncInvite.splitSelfHosted(url)
        XCTAssertEqual(parts?.origin, origin)
        XCTAssertEqual(parts?.key, key)
        XCTAssertNil(SyncInvite.splitSelfHosted(origin))
        XCTAssertFalse(SyncInvite.masked(url).contains(key))
        // 密钥缺一位：不能当成 Cloudflare 地址存下来
        XCTAssertNil(RelayClient.normalize(String(url.dropLast())))
        XCTAssertEqual(RelayClient.normalize(url + "/health"), "wss://relay.example.com/ifboard/\(key)")
    }

    func testInviteCarriesTheKeyAndRejectsPublicHttp() {
        let code = PairingCode.format(PairingCode.generate())
        for url in ["https://relay.example.com:8443/ifboard/\(key)", "http://192.168.1.20:9854/ifboard/\(key)"] {
            XCTAssertEqual(SyncInvite.parse(SyncInvite.format(code: code, relay: url)), SyncInvite.Parsed(code: code, relay: url))
        }
        XCTAssertNil(SyncInvite.parse("\(code)@http://relay.example.com/ifboard/\(key)"))
        XCTAssertNil(SyncInvite.parse("\(code)@relay.example.com/ifboard/\(key.dropLast())"))
    }

    private func access(_ base: String, room: String = "room1") -> CloudStoreAccess {
        CloudStoreAccess(baseUrl: base, room: room, store: Data(), token: "", dev: "is0000000000")
    }

    func testProgressFileIsSeparatePerServerAndRoom() {
        let a = access("https://a.example.com/ifboard/\(key)").settingsStateFileName
        XCTAssertEqual(a, access("https://a.example.com/ifboard/\(key)").settingsStateFileName)
        let all = [
            a,
            access("https://b.example.com/ifboard/\(key)").settingsStateFileName,
            access("https://a.example.com/ifboard/\(key)", room: "room2").settingsStateFileName,
            access("https://ifboard-relay.demo.workers.dev").settingsStateFileName,
        ]
        XCTAssertEqual(Set(all).count, 4)
        XCTAssertEqual(all[3], "ifboard_settings_sync_cf.json")
        for name in all {
            XCTAssertFalse(name.contains(key))
            XCTAssertFalse(BackupPolicy.isAllowedBackupRimeFile(name))
        }
        XCTAssertNil(BackupPolicy.filterBackupPreferences([
            "ifboard.clip.self_hosted_url": "https://a.example.com/ifboard/\(key)",
            "ifboard.dict.touch_model_remote_ts.\(a)": 1.0,
        ]).first)
        XCTAssertTrue(BackupPolicy.hasConfiguredSync(localPrefs: ["ifboard.clip.self_hosted_url": "x"]))
    }

    /// 在 A 上同步过，换到一台只有旧词条的 B：本机的词一个都不能少。
    /// 共用一份进度时，B 上没有的词会被当成「别处删掉了」
    func testSwitchingServersKeepsPersonalWords() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("SelfHosted-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let words = dir.appendingPathComponent(WordLearner.manualFile)
        let remote = "Ifboard/_settings/shared/\(WordLearner.manualFile)"
        func sync(_ store: MemoryStore, _ stateName: String, _ now: Int64) async throws {
            _ = try await RimeSettingsSync.syncAll(
                rimeDir: dir, stateFile: dir.appendingPathComponent(stateName), store: store,
                baseDir: "Ifboard", deviceId: "devA", only: [WordLearner.manualFile], nowMs: now
            )
        }
        func run(separate: Bool) async throws -> String {
            for f in try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) {
                try FileManager.default.removeItem(at: f)
            }
            let first = access("https://a.example.com/ifboard/\(key)").settingsStateFileName
            let second = separate ? access("https://b.example.com/ifboard/\(key)").settingsStateFileName : first
            let a = MemoryStore(), b = MemoryStore()
            try Data("# words\nkeep1\nkeep2\n".utf8).write(to: words)
            try await sync(a, first, 1_000_000)
            try await b.put(remote, data: Data("# words\nother\n".utf8), contentType: "text/plain")
            try Data("# words\nkeep1\nkeep2\nnew\n".utf8).write(to: words)
            try await sync(b, second, 2_000_000)
            return try String(contentsOf: words, encoding: .utf8)
        }
        let shared = try await run(separate: false)
        XCTAssertFalse(shared.contains("keep1"), "这一步证明共用进度真的会丢词；不丢了说明用例失效")
        let separate = try await run(separate: true)
        for w in ["keep1", "keep2", "new", "other"] {
            XCTAssertTrue(separate.contains(w), "\(w) 丢了：\(separate)")
        }
    }
}

private final class MemoryStore: RemoteSettingsStore {
    private var files: [String: RemoteSettingsBlob] = [:]
    private var tick: Int64 = 1_000_000

    func mkcol(_ path: String) async throws {}
    func getWithMeta(_ path: String) async throws -> RemoteSettingsBlob? { files[path] }
    func put(_ path: String, data: Data, contentType: String) async throws {
        tick += 1000
        files[path] = RemoteSettingsBlob(data: data, lastModifiedMs: tick)
    }
    func list(_ path: String) async throws -> [String] {
        files.keys.filter { $0.hasPrefix(path + "/") }.map { String($0.dropFirst(path.count + 1)) }.filter { !$0.contains("/") }
    }
}
