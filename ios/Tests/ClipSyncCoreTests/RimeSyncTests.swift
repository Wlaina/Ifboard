import Foundation
import XCTest
@testable import ClipSyncCore

/// 校验 iOS 词库同步路径布局、installation.yaml 生成、设置与自定义短语同步规则，以及局域网子网与地址工具
final class RimeSyncTests: XCTestCase {
    private var tempDir: URL!

    override func setUpWithError() throws {
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("IfboardRimeSyncTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: tempDir)
    }

    // MARK: - installation.yaml 生成与解析

    func testEnsureInstallationYamlGeneratesUniqueIdAndSyncDir() throws {
        let info1 = try RimeInstallation.ensureInstallationYaml(in: tempDir)
        XCTAssertTrue(info1.installationId.hasPrefix("ifboard-ios-"))
        XCTAssertEqual(info1.installationId.count, "ifboard-ios-".count + 8)
        XCTAssertEqual(info1.syncDir, tempDir.appendingPathComponent("sync").path)
        XCTAssertTrue(FileManager.default.fileExists(atPath: info1.yamlURL.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: info1.syncDir))

        let yamlText = try String(contentsOf: info1.yamlURL, encoding: .utf8)
        XCTAssertEqual(RimeInstallation.parseInstallationId(from: yamlText), info1.installationId)
        XCTAssertEqual(RimeInstallation.parseSyncDir(from: yamlText), info1.syncDir)

        // 再次调用应保持同一个 installation_id
        let info2 = try RimeInstallation.ensureInstallationYaml(in: tempDir)
        XCTAssertEqual(info2.installationId, info1.installationId)
    }

    func testEnsureInstallationYamlPreservesExistingIdAndUpdatesStaleSyncDir() throws {
        let yamlURL = tempDir.appendingPathComponent("installation.yaml")
        let oldContent = """
        distribution_code_name: Ifboard
        installation_id: 'ifboard-ios-deadbeef'
        sync_dir: "/var/mobile/Containers/OldUUID/Rime/sync"
        custom_note: keep_me
        """
        try oldContent.write(to: yamlURL, atomically: true, encoding: .utf8)

        let info = try RimeInstallation.ensureInstallationYaml(in: tempDir)
        XCTAssertEqual(info.installationId, "ifboard-ios-deadbeef")
        XCTAssertEqual(info.syncDir, tempDir.appendingPathComponent("sync").path)

        let updated = try String(contentsOf: yamlURL, encoding: .utf8)
        XCTAssertEqual(RimeInstallation.parseInstallationId(from: updated), "ifboard-ios-deadbeef")
        XCTAssertEqual(RimeInstallation.parseSyncDir(from: updated), tempDir.appendingPathComponent("sync").path)
        XCTAssertTrue(updated.contains("custom_note: keep_me"))
    }

    func testParseInstallationIdHandlesQuotesAndComments() {
        XCTAssertEqual(
            RimeInstallation.parseInstallationId(from: "installation_id: \"Android-houji\" # comment"),
            "Android-houji"
        )
        XCTAssertEqual(
            RimeInstallation.parseInstallationId(from: "installation_id: 'PC-TEST'\n"),
            "PC-TEST"
        )
        XCTAssertEqual(
            RimeInstallation.parseInstallationId(from: "installation_id: ifboard-ios-1234abcd # inline"),
            "ifboard-ios-1234abcd"
        )
    }

    // MARK: - WebDAV 词库路径布局与过滤（对齐安卓 IfboardSync.kt）

    func testRimeSyncPathLayoutAndDeviceDirFiltering() {
        XCTAssertEqual(RimeSyncLayout.normalizedBaseDir(" /Ifboard/ "), "Ifboard")
        XCTAssertEqual(RimeSyncLayout.normalizedBaseDir(""), "Ifboard")
        XCTAssertEqual(
            RimeSyncLayout.remoteDeviceDir(baseDir: "/Ifboard/", installationId: "ifboard-ios-a1b2c3d4"),
            "Ifboard/ifboard-ios-a1b2c3d4"
        )
        XCTAssertEqual(
            RimeSyncLayout.remoteUserDbPath(
                baseDir: "Ifboard",
                installationId: "ifboard-ios-a1b2c3d4",
                fileName: "rime_ice.userdb.txt"
            ),
            "Ifboard/ifboard-ios-a1b2c3d4/rime_ice.userdb.txt"
        )

        let rawEntries = [
            "ifboard-ios-a1b2c3d4/",
            "Android-device1/",
            "PC-workstation/",
            "_clipboard/",
            "_settings/",
            "_touch_model/",
            "_pc_profile/",
            ".hidden/",
            "readme.txt",
        ]
        let others = RimeSyncLayout.filterOtherDeviceDirs(from: rawEntries, selfId: "ifboard-ios-a1b2c3d4")
        XCTAssertEqual(others, ["Android-device1", "PC-workstation"])

        XCTAssertTrue(RimeSyncLayout.isUserDbSnapshotFile("rime_ice.userdb.txt"))
        XCTAssertFalse(RimeSyncLayout.isUserDbSnapshotFile(".temp.userdb.txt"))
        XCTAssertFalse(RimeSyncLayout.isUserDbSnapshotFile("rime_ice.userdb/"))
        XCTAssertFalse(RimeSyncLayout.isUserDbSnapshotFile("installation.yaml"))
    }

    func testKeyboardIdleSyncScheduleWithoutAppGroup() {
        let now: Int64 = 1_765_000_000_000
        let thirtyMin: Int64 = 30 * 60 * 1000

        // App Group 可用时，键盘收起不走退回自动同步
        XCTAssertFalse(RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: true, hasFullAccess: true, hasWebDav: true,
            pending: true, lastAttemptMs: 0, nowMs: now
        ))
        // 无完全访问或未配置 WebDAV 时不触发
        XCTAssertFalse(RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: false, hasFullAccess: false, hasWebDav: true,
            pending: false, lastAttemptMs: 0, nowMs: now
        ))
        XCTAssertFalse(RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: false, hasFullAccess: true, hasWebDav: false,
            pending: false, lastAttemptMs: 0, nowMs: now
        ))
        // 首次空闲（无 App Group + 完全访问 + WebDAV）应触发
        XCTAssertTrue(RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: false, hasFullAccess: true, hasWebDav: true,
            pending: false, lastAttemptMs: 0, nowMs: now
        ))
        // 10 分钟前刚尝试过且无 pending -> 限频拦截
        XCTAssertFalse(RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: false, hasFullAccess: true, hasWebDav: true,
            pending: false, lastAttemptMs: now - 10 * 60 * 1000, nowMs: now
        ))
        XCTAssertEqual(
            RimeSyncSchedule.nextAutoSyncRemainingSeconds(lastAttemptMs: now - 10 * 60 * 1000, nowMs: now),
            20 * 60
        )
        // 有 pending 标记时立即放行
        XCTAssertTrue(RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: false, hasFullAccess: true, hasWebDav: true,
            pending: true, lastAttemptMs: now - 10 * 60 * 1000, nowMs: now
        ))
        // 超过 30 分钟后再次放行
        XCTAssertTrue(RimeSyncSchedule.shouldTriggerKeyboardIdleSync(
            appGroupAvailable: false, hasFullAccess: true, hasWebDav: true,
            pending: false, lastAttemptMs: now - thirtyMin, nowMs: now
        ))
        XCTAssertEqual(
            RimeSyncSchedule.nextAutoSyncRemainingSeconds(lastAttemptMs: now - thirtyMin, nowMs: now),
            0
        )
        XCTAssertEqual(RimeSyncSchedule.formatSyncTimestamp(ms: 0), "尚未同步")
        XCTAssertEqual(
            RimeSyncSchedule.formatSyncTimestamp(ms: 1_700_000_000_000, timeZone: TimeZone(secondsFromGMT: 0)!),
            "2023-11-14 22:13:20"
        )
    }

    // MARK: - 设置与自定义短语双向同步（对齐安卓 SettingsSync.kt）

    private final class InMemoryRemoteStore: RemoteSettingsStore {
        var dirs: Set<String> = []
        var files: [String: RemoteSettingsBlob] = [:]

        func mkcol(_ path: String) async throws {
            dirs.insert(path.trimmingCharacters(in: CharacterSet(charactersIn: "/")))
        }

        func getWithMeta(_ path: String) async throws -> RemoteSettingsBlob? {
            files[path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))]
        }

        func put(_ path: String, data: Data, contentType: String) async throws {
            let key = path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            files[key] = RemoteSettingsBlob(data: data, lastModifiedMs: 1_700_000_000_000)
        }

        func list(_ path: String) async throws -> [String] {
            let prefix = path.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + "/"
            var out: [String] = []
            for key in files.keys where key.hasPrefix(prefix) {
                let rest = String(key.dropFirst(prefix.count))
                if !rest.contains("/") {
                    out.append(rest)
                }
            }
            return out.sorted()
        }
    }

    func testSettingsSyncPublicDefaultDoesNotOverwriteCloudAndEmptyPhrasesSkipped() {
        let commentOnlyPhrase = Data("# Rime table\n# comment only\n\n".utf8)
        XCTAssertTrue(RimeSettingsSync.isEffectivelyEmpty(fileName: "custom_phrase.txt", data: commentOnlyPhrase))

        let realPhrase = Data("# Rime table\n测试词\tcs\t1\n".utf8)
        XCTAssertFalse(RimeSettingsSync.isEffectivelyEmpty(fileName: "custom_phrase.txt", data: realPhrase))

        let defaultYaml = Data("# Generated by Ifboard iOS (Public Default)\npatch:\n  menu/page_size: 5\n".utf8)
        XCTAssertTrue(RimeSettingsSync.isPublicDefault(fileName: "default.custom.yaml", data: defaultYaml))

        // 云端为空、本地为公开默认 -> SKIP（不污染云端）
        let d1 = RimeSettingsSync.decide(
            fileName: "default.custom.yaml",
            localData: defaultYaml,
            localMtimeMs: 2000,
            remoteData: nil,
            remoteEffectiveMtimeMs: 0,
            lastSync: nil
        )
        XCTAssertEqual(d1, .skip)

        // 云端有个人配置、本地为较新的公开默认 -> DOWNLOAD_WITH_BACKUP（不覆盖云端）
        let personalYaml = Data("patch:\n  speller/algebra/+:\n    - derive/^([zcs])h/$1/\n".utf8)
        let d2 = RimeSettingsSync.decide(
            fileName: "default.custom.yaml",
            localData: defaultYaml,
            localMtimeMs: 9999,
            remoteData: personalYaml,
            remoteEffectiveMtimeMs: 1000,
            lastSync: nil
        )
        XCTAssertEqual(d2, .downloadWithBackup)
    }

    func testSettingsSyncFullFlowIosScopeAndSharedPhrases() async throws {
        let store = InMemoryRemoteStore()
        let stateFile = tempDir.appendingPathComponent("ifboard_settings_sync.json")

        // 云端已有来自安卓的共享短语 custom_phrase.txt（放在 _settings/shared/）
        let cloudPhrase = Data("# Rime table\n共享短语\tgxdy\t10\n".utf8)
        try await store.put("Ifboard/_settings/shared/custom_phrase.txt", data: cloudPhrase, contentType: "text/plain")

        // 本地有 iOS 专属的 rime_ice.custom.yaml
        let localIosCustom = Data("patch:\n  translator/enable_word_completion: true\n".utf8)
        try localIosCustom.write(to: tempDir.appendingPathComponent("rime_ice.custom.yaml"))

        let outcome = try await RimeSettingsSync.syncAll(
            rimeDir: tempDir,
            stateFile: stateFile,
            store: store,
            baseDir: "Ifboard",
            deviceId: "ifboard-ios-test1234",
            nowMs: 1_700_000_050_000
        )

        XCTAssertEqual(outcome.uploaded, 1)
        XCTAssertEqual(outcome.downloaded, 1)
        XCTAssertEqual(outcome.downloadedFiles, ["custom_phrase.txt"])

        // iOS 配置应上传到 _settings/ios/，不污染 _settings/android/
        XCTAssertEqual(store.files["Ifboard/_settings/ios/rime_ice.custom.yaml"]?.data, localIosCustom)
        XCTAssertNil(store.files["Ifboard/_settings/android/rime_ice.custom.yaml"])
        XCTAssertNotNil(store.files["Ifboard/_settings/ios/meta.json"])

        // 共享短语应下载到本地 rimeDir
        let localPhrase = try Data(contentsOf: tempDir.appendingPathComponent("custom_phrase.txt"))
        XCTAssertEqual(localPhrase, cloudPhrase)

        // 再次同步应无变化
        let second = try await RimeSettingsSync.syncAll(
            rimeDir: tempDir,
            stateFile: stateFile,
            store: store,
            baseDir: "Ifboard",
            deviceId: "ifboard-ios-test1234",
            nowMs: 1_700_000_060_000
        )
        XCTAssertEqual(second.uploaded, 0)
        XCTAssertEqual(second.downloaded, 0)
    }

    func testBackupKeepsAtMostFiveFiles() throws {
        for i in 1...7 {
            try RimeSettingsSync.backupData(
                rimeDir: tempDir,
                fileName: "custom_phrase.txt",
                data: Data("v\(i)".utf8),
                tag: "local",
                nowMs: 1_700_000_000_000 + Int64(i * 1000)
            )
        }
        let bdir = tempDir.appendingPathComponent(RimeSettingsSync.backupDir)
        let files = try FileManager.default.contentsOfDirectory(atPath: bdir.path)
            .filter { $0.hasPrefix("custom_phrase.txt.") && $0.hasSuffix(".bak") }
        XCTAssertEqual(files.count, RimeSettingsSync.maxBackupsPerFile)
    }

    // MARK: - 局域网地址解析与 IPv4 子网判断

    func testLanAddressParsingAndSubnetMatching() {
        let p1 = LanAddressUtils.parseHostPort("172.29.68.203")
        XCTAssertEqual(p1?.host, "172.29.68.203")
        XCTAssertEqual(p1?.port, 47321)

        let p2 = LanAddressUtils.parseHostPort("172.29.68.203:47321")
        XCTAssertEqual(p2?.host, "172.29.68.203")
        XCTAssertEqual(p2?.port, 47321)

        let p3 = LanAddressUtils.parseHostPort("[fe80::1]:47321")
        XCTAssertEqual(p3?.host, "fe80::1")
        XCTAssertEqual(p3?.port, 47321)

        let subnet = LanAddressUtils.makeSubnetInfo(
            interfaceName: "en0",
            address: "172.29.68.105",
            netmask: "255.255.255.0"
        )
        XCTAssertNotNil(subnet)
        XCTAssertEqual(subnet?.prefixLength, 24)
        XCTAssertEqual(subnet?.networkAddress, "172.29.68.0")
        XCTAssertTrue(subnet?.contains(ipv4: "172.29.68.203") == true)
        XCTAssertFalse(subnet?.contains(ipv4: "192.168.1.10") == true)
    }
}
