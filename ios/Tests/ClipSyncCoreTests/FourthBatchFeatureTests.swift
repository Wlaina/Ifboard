import Foundation
import XCTest
@testable import ClipSyncCore

final class FourthBatchFeatureTests: XCTestCase {

    // MARK: - 1. iPad 双指手势状态机（光标移动与左右分体严格互斥）

    func testTabletTwoFingerSameDirectionMovesCursorAndBlocksSplit() {
        let engine = TabletTwoFingerGestureEngine(
            cursorEnabled: true,
            splitGestureEnabled: true,
            isCurrentlySplit: false,
            sensitivity: .standard
        )

        XCTAssertEqual(engine.onEvent(action: .down, xs: [200], ys: [100], sinceFirstDownMs: 0, nowMs: 1000), .ignore)
        XCTAssertEqual(engine.onEvent(action: .pointerDown, xs: [200, 320], ys: [100, 100], sinceFirstDownMs: 30, nowMs: 1030), .ignore)
        // 两指同向右滑超过阈值 -> 进入光标模式
        XCTAssertEqual(engine.onEvent(action: .move, xs: [230, 350], ys: [100, 100], sinceFirstDownMs: 60, nowMs: 1060), .cursorStart)
        XCTAssertTrue(engine.isCursorActive)

        // 进入光标模式后继续同向右滑 -> 移动光标
        let moveRes = engine.onEvent(action: .move, xs: [254, 374], ys: [100, 100], sinceFirstDownMs: 90, nowMs: 1090)
        XCTAssertEqual(moveRes, .cursorMove(dx: 2, dy: 0))

        // 互斥验证：已进入光标模式后反向大幅拉开，绝不触发分体
        let spreadAfterCursor = engine.onEvent(action: .move, xs: [100, 520], ys: [100, 100], sinceFirstDownMs: 120, nowMs: 1120)
        XCTAssertNotEqual(spreadAfterCursor, .splitOpen)
        XCTAssertFalse(engine.isCurrentlySplit)

        XCTAssertEqual(engine.onEvent(action: .pointerUp, xs: [100], ys: [100], sinceFirstDownMs: 150, nowMs: 1150), .cursorEnd)
        XCTAssertEqual(engine.onEvent(action: .upOrCancel, xs: [], ys: [], sinceFirstDownMs: 170, nowMs: 1170), .swallow)
    }

    func testTabletTwoFingerHold300msStartsCursor() {
        let engine = TabletTwoFingerGestureEngine(
            cursorEnabled: true,
            splitGestureEnabled: true,
            isCurrentlySplit: false,
            sensitivity: .standard,
            holdToCursorMs: 300
        )

        _ = engine.onEvent(action: .down, xs: [200], ys: [120], sinceFirstDownMs: 0, nowMs: 500)
        _ = engine.onEvent(action: .pointerDown, xs: [200, 300], ys: [120, 120], sinceFirstDownMs: 20, nowMs: 520)

        // 250ms 未满 300ms 不触发
        XCTAssertEqual(engine.onEvent(action: .tick, xs: [202, 301], ys: [120, 120], sinceFirstDownMs: 270, nowMs: 770), .ignore)
        // 满 300ms 触发光标模式
        XCTAssertEqual(engine.onEvent(action: .tick, xs: [202, 301], ys: [120, 120], sinceFirstDownMs: 330, nowMs: 830), .cursorStart)
        XCTAssertTrue(engine.isCursorActive)

        // 随后纵向下滑移动光标
        XCTAssertEqual(engine.onEvent(action: .move, xs: [202, 301], ys: [150, 150], sinceFirstDownMs: 380, nowMs: 880), .cursorMove(dx: 0, dy: 1))
    }

    func testTabletTwoFingerSpreadOpensSplitAndBlocksCursor() {
        let engine = TabletTwoFingerGestureEngine(
            cursorEnabled: true,
            splitGestureEnabled: true,
            isCurrentlySplit: false,
            sensitivity: .standard
        )

        _ = engine.onEvent(action: .down, xs: [260], ys: [100], sinceFirstDownMs: 0, nowMs: 1000)
        _ = engine.onEvent(action: .pointerDown, xs: [260, 340], ys: [100, 100], sinceFirstDownMs: 20, nowMs: 1020)

        // 反向拉开超过阈值 -> 触发分体
        XCTAssertEqual(engine.onEvent(action: .move, xs: [220, 380], ys: [100, 100], sinceFirstDownMs: 80, nowMs: 1080), .splitOpen)
        XCTAssertTrue(engine.isCurrentlySplit)
        XCTAssertFalse(engine.isCursorActive)

        // 互斥验证：触发分体后同向继续滑，全部吞掉，绝不触发光标
        XCTAssertEqual(engine.onEvent(action: .move, xs: [280, 440], ys: [100, 100], sinceFirstDownMs: 120, nowMs: 1120), .swallow)
        XCTAssertEqual(engine.onEvent(action: .upOrCancel, xs: [], ys: [], sinceFirstDownMs: 150, nowMs: 1150), .swallow)
    }

    func testTabletTwoFingerPinchClosesSplitAndDoesNotTriggerCursor() {
        let engine = TabletTwoFingerGestureEngine(
            cursorEnabled: true,
            splitGestureEnabled: true,
            isCurrentlySplit: true,
            sensitivity: .standard
        )

        _ = engine.onEvent(action: .down, xs: [150], ys: [100], sinceFirstDownMs: 0, nowMs: 2000)
        _ = engine.onEvent(action: .pointerDown, xs: [150, 450], ys: [100, 100], sinceFirstDownMs: 20, nowMs: 2020)

        // 已分体时反向捏合 -> 合回键盘
        XCTAssertEqual(engine.onEvent(action: .move, xs: [190, 410], ys: [100, 100], sinceFirstDownMs: 80, nowMs: 2080), .splitClose)
        XCTAssertFalse(engine.isCurrentlySplit)
        XCTAssertEqual(engine.onEvent(action: .move, xs: [230, 450], ys: [100, 100], sinceFirstDownMs: 110, nowMs: 2110), .swallow)
    }

    func testTabletSpreadWhenAlreadySplitSwallowsWithoutCursor() {
        let engine = TabletTwoFingerGestureEngine(
            cursorEnabled: true,
            splitGestureEnabled: true,
            isCurrentlySplit: true,
            sensitivity: .standard
        )

        _ = engine.onEvent(action: .down, xs: [200], ys: [100], sinceFirstDownMs: 0, nowMs: 3000)
        _ = engine.onEvent(action: .pointerDown, xs: [200, 300], ys: [100, 100], sinceFirstDownMs: 20, nowMs: 3020)
        // 已分体又继续往外拉：吞掉，绝不误触发光标
        XCTAssertEqual(engine.onEvent(action: .move, xs: [150, 350], ys: [100, 100], sinceFirstDownMs: 80, nowMs: 3080), .swallow)
        XCTAssertFalse(engine.isCursorActive)
    }

    // MARK: - 2. 同步方式、WebDAV 校验与自动同步计划

    func testSyncMethodLegacyInferenceAndBackupNormalization() {
        XCTAssertEqual(SyncMethod.inferLegacy(hasRelayAndPaired: true, hasWebDav: true, hasOneDrive: true), .cloudflare)
        XCTAssertEqual(SyncMethod.inferLegacy(hasRelayAndPaired: false, hasWebDav: true, hasOneDrive: true), .webdav)
        XCTAssertEqual(SyncMethod.inferLegacy(hasRelayAndPaired: false, hasWebDav: false, hasOneDrive: true), .onedrive)
        XCTAssertEqual(SyncMethod.inferLegacy(hasRelayAndPaired: false, hasWebDav: false, hasOneDrive: false), .lan)

        XCTAssertEqual(SyncBackupMethod.webdav.normalized(for: .webdav), .none)
        XCTAssertEqual(SyncBackupMethod.onedrive.normalized(for: .onedrive), .none)
        XCTAssertEqual(SyncBackupMethod.onedrive.normalized(for: .webdav), .onedrive)
        XCTAssertEqual(SyncBackupMethod.availableOptions(for: .webdav), [.none, .onedrive])
        XCTAssertEqual(SyncBackupMethod.availableOptions(for: .cloudflare), [.none, .webdav, .onedrive])
    }

    func testWebDavUrlValidationHttpsAndLanHttpPolicy() {
        let httpsRes = WebDavUrlValidator.validate("https://dav.example.com/dav/")
        XCTAssertTrue(httpsRes.isAllowed)
        XCTAssertNil(httpsRes.warningMessage)

        let lanHttp = WebDavUrlValidator.validate("http://192.168.1.88:5005/dav")
        XCTAssertTrue(lanHttp.isAllowed)
        XCTAssertNotNil(lanHttp.warningMessage)

        let localDomain = WebDavUrlValidator.validate("http://nas.local/webdav")
        XCTAssertTrue(localDomain.isAllowed)
        XCTAssertNotNil(localDomain.warningMessage)

        let publicHttp = WebDavUrlValidator.validate("http://dav.example.com/dav")
        XCTAssertFalse(publicHttp.isAllowed)
    }

    func testAutoSyncScheduleIntervalAndFixedTimesSingleCatchUp() {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(secondsFromGMT: 8 * 3600)!

        let cfgInterval = AutoSyncScheduleConfig(enabled: true, mode: .interval, intervalMin: 60, wifiOnly: true)
        let now = cal.date(from: DateComponents(year: 2026, month: 12, day: 20, hour: 15, minute: 0))!
        let thirtyMinAgoMs = Int64(now.addingTimeInterval(-30 * 60).timeIntervalSince1970 * 1000)
        let twoHoursAgoMs = Int64(now.addingTimeInterval(-120 * 60).timeIntervalSince1970 * 1000)

        XCTAssertFalse(cfgInterval.isDue(lastSuccessMs: thirtyMinAgoMs, now: now, isOnWiFi: true, calendar: cal))
        XCTAssertFalse(cfgInterval.isDue(lastSuccessMs: twoHoursAgoMs, now: now, isOnWiFi: false, calendar: cal))
        XCTAssertTrue(cfgInterval.isDue(lastSuccessMs: twoHoursAgoMs, now: now, isOnWiFi: true, calendar: cal))

        // 固定时间：09:00 和 14:00；上次同步在昨天 20:00，今天 15:00 检查应触发补同步
        let cfgTimes = AutoSyncScheduleConfig(enabled: true, mode: .times, timesRaw: "14:00,09:00,09:00", wifiOnly: false)
        XCTAssertEqual(AutoSyncScheduleConfig.parseTimes(cfgTimes.timesRaw).map(\.formatted), ["09:00", "14:00"])

        let yesterdayMs = Int64(cal.date(from: DateComponents(year: 2026, month: 12, day: 19, hour: 20, minute: 0))!.timeIntervalSince1970 * 1000)
        XCTAssertTrue(cfgTimes.isDue(lastSuccessMs: yesterdayMs, now: now, isOnWiFi: true, calendar: cal))

        // 补同步一次之后（lastSuccessMs = 15:00），同一时刻再检查不再连补第二次
        let afterSyncMs = Int64(now.timeIntervalSince1970 * 1000)
        XCTAssertFalse(cfgTimes.isDue(lastSuccessMs: afterSyncMs, now: now.addingTimeInterval(60), isOnWiFi: true, calendar: cal))
    }

    // MARK: - 3. 多语言目录、循环切换与词典清洗补全

    func testKeyboardCatalogContentsNoJapaneseAndCycleOrder() {
        // 英文 6+ 布局齐全，包含匈牙利、德、法、西
        for id in ["en_qwerty", "en_dvorak", "en_colemak", "en_workman", "en_clearflow", "en_kasroz", "hu_hu_qwertz", "de_de_qwertz", "fr_azerty", "es_es_qwerty"] {
            XCTAssertNotNil(KeyboardCatalog.findLayout(id), "Missing layout \(id)")
        }
        // iOS 无日语引擎，目录不得包含日语
        XCTAssertNil(KeyboardCatalog.findLanguage(code: "ja"))
        XCTAssertTrue(KeyboardCatalog.searchLanguages("日语").isEmpty)

        let enabled = ["en_qwerty", "en_dvorak", "hu_hu_qwertz"]
        let s1 = KeyboardCatalog.cycleNextInputMode(isAscii: false, currentLayoutId: "en_qwerty", enabledLayoutIds: enabled)
        XCTAssertEqual(s1.isAscii, true)
        XCTAssertEqual(s1.layoutId, "en_qwerty")

        let s2 = KeyboardCatalog.cycleNextInputMode(isAscii: true, currentLayoutId: "en_qwerty", enabledLayoutIds: enabled)
        XCTAssertEqual(s2.isAscii, true)
        XCTAssertEqual(s2.layoutId, "en_dvorak")

        let s3 = KeyboardCatalog.cycleNextInputMode(isAscii: true, currentLayoutId: "en_dvorak", enabledLayoutIds: enabled)
        XCTAssertEqual(s3.isAscii, true)
        XCTAssertEqual(s3.layoutId, "hu_hu_qwertz")

        let s4 = KeyboardCatalog.cycleNextInputMode(isAscii: true, currentLayoutId: "hu_hu_qwertz", enabledLayoutIds: enabled)
        XCTAssertEqual(s4.isAscii, false)
        XCTAssertEqual(s4.layoutId, "en_qwerty")
    }

    func testLanguageDictFoldDiacriticsCleanAndComplete() {
        XCTAssertEqual(LanguageDictManager.foldDiacritics("szó"), "szo")
        XCTAssertEqual(LanguageDictManager.foldDiacritics("über"), "uber")
        XCTAssertEqual(LanguageDictManager.foldDiacritics("Straße"), "strasse")
        XCTAssertEqual(LanguageDictManager.foldDiacritics("Łódź"), "lodz")

        let raw = """
        szó 5000
        szól 3200
        szobor 1800
        aaaa 9999
        12345 8888
        привет 7777
        """
        let cleaned = LanguageDictManager.cleanFrequencyText(raw, script: .latin)
        XCTAssertTrue(cleaned.contains("szó\t5000"))
        XCTAssertFalse(cleaned.contains("aaaa"))
        XCTAssertFalse(cleaned.contains("12345"))
        XCTAssertFalse(cleaned.contains("привет"))

        let dict = LanguageDictManager.parseCleanedTsv(dictCode: "hu", text: cleaned)
        let hits = LanguageDictManager.completeFromDict(dict: dict, prefix: "szo", limit: 3, locale: Locale(identifier: "hu-HU"))
        XCTAssertEqual(hits.first, "szó")
        XCTAssertTrue(hits.contains("szól"))

        let upperHits = LanguageDictManager.completeFromDict(dict: dict, prefix: "Szo", limit: 2, locale: Locale(identifier: "hu-HU"))
        XCTAssertEqual(upperHits.first, "Szó")
    }

    // MARK: - 4. 个人补全词条无损编辑（保留注释行、校验与批量导入）

    func testPersonalCompletionsDocumentPreservesCommentsAndValidates() {
        let initial = """
        # 我的自定义注释
        # 第二行注释
        mail = user01@example.com
        abc123
        """
        var doc = PersonalCompletionsDocument.parse(initial)
        XCTAssertEqual(doc.commentLines.count, 2)
        XCTAssertEqual(doc.items.count, 2)
        XCTAssertEqual(doc.items[0].trigger, "mail")
        XCTAssertEqual(doc.items[0].value, "user01@example.com")

        // 批量导入去重 + 保留注释
        let added = doc.mergeImportedText("mail = user01@example.com\ngit = https://github.com\n# 忽略注释\n")
        XCTAssertEqual(added, 1)

        let serialized = doc.serialize()
        XCTAssertTrue(serialized.contains("# 我的自定义注释"))
        XCTAssertTrue(serialized.contains("# 第二行注释"))
        XCTAssertTrue(serialized.contains("git = https://github.com"))

        // 表单校验
        XCTAssertNotNil(PersonalCompletionsDocument.Item.validate(value: "", trigger: ""))
        XCTAssertNotNil(PersonalCompletionsDocument.Item.validate(value: "ab", trigger: ""))
        XCTAssertNil(PersonalCompletionsDocument.Item.validate(value: "ab", trigger: "ok"))
        XCTAssertNotNil(PersonalCompletionsDocument.Item.validate(value: "hello@test.com", trigger: "bad = trig"))
    }

    func testPersonalCompletionsMatchPinyinDoublePinyinT9CaseAndInstantReload() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("IfboardCompletionsMatchTest-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let learner = WordLearner()
        let v1 = """
        # 测试快捷短语
        mail = user01@example.com
        dz = 北京市朝阳区
        m1 = alt@test.org
        someone@example.com
        """
        try learner.writeManualText(v1, in: dir)

        // 全拼 / 双拼 / 英文：精确触发、3 位前缀、大小写不敏感、原样保留值
        XCTAssertEqual(learner.completeManual(code: "mail"), ["user01@example.com"])
        XCTAssertEqual(learner.completeManual(code: "Mail"), ["user01@example.com"])
        XCTAssertEqual(learner.completeManual(code: "MAIL"), ["user01@example.com"])
        XCTAssertEqual(learner.completeManual(code: "mai"), ["user01@example.com"])
        XCTAssertEqual(learner.completeManual(code: "dz"), ["北京市朝阳区"])
        XCTAssertEqual(learner.completeManual(code: "DZ"), ["北京市朝阳区"])
        XCTAssertEqual(learner.completeManual(code: "m1"), ["alt@test.org"])
        XCTAssertEqual(learner.completeManual(code: "some"), ["someone@example.com"])

        // 九键：纯数字（mail=6245, dz=39）、3 位前缀（624）、左列锁定音节 + 剩余数字（ma'45）、4 位直接词条（some=7663）
        XCTAssertEqual(learner.completeManual(code: "6245", isT9: true), ["user01@example.com"])
        XCTAssertEqual(learner.completeManual(code: "624", isT9: true), ["user01@example.com"])
        XCTAssertEqual(learner.completeManual(code: "ma'45", isT9: true), ["user01@example.com"])
        XCTAssertEqual(learner.completeManual(code: "39", isT9: true), ["北京市朝阳区"])
        XCTAssertEqual(learner.completeManual(code: "7663", isT9: true), ["someone@example.com"])

        // 英文/空闲光标前触发词识别（支持 2 位字母与含数字触发词，选区或词中不触发）
        XCTAssertEqual(learner.completeManualBeforeCursor(before: "hello Mail", after: nil, selected: nil)?.completions, ["user01@example.com"])
        XCTAssertEqual(learner.completeManualBeforeCursor(before: "m1", after: nil, selected: nil)?.completions, ["alt@test.org"])
        XCTAssertNil(learner.completeManualBeforeCursor(before: "mail", after: "s", selected: nil))
        XCTAssertNil(learner.completeManualBeforeCursor(before: "mail", after: nil, selected: "x"))

        // 合并进中文候选：有引擎候选时排在第 2 位（不抢空格默认首选）并去重；无引擎候选时排首位
        let merged = WordLearner.mergeManualCompletions(
            ["北京市朝阳区", "打字"],
            into: ["打字", "大招", "北京市朝阳区"],
            textOf: { $0 },
            makeManual: { $0 }
        )
        XCTAssertEqual(merged, ["打字", "北京市朝阳区", "大招"])
        XCTAssertEqual(
            WordLearner.mergeManualCompletions(["user01@example.com"], into: [String](), textOf: { $0 }, makeManual: { $0 }),
            ["user01@example.com"]
        )

        // 刚保存后立刻被另一个实例（模拟键盘扩展）重新读取，不受 30 秒冷却限制
        let kbLearner = WordLearner()
        XCTAssertTrue(kbLearner.reloadManualIfChanged(in: dir))
        XCTAssertEqual(kbLearner.completeManual(code: "dz"), ["北京市朝阳区"])

        // 主 App 紧接着又加了一条并写盘（不同长度确保 stamp 立即变化）
        let v2 = v1 + "\nwx = wechat_id_99\n"
        try RimeSettingsSync.writeAtomically(data: Data(v2.utf8), to: dir.appendingPathComponent(WordLearner.manualFile))
        XCTAssertTrue(kbLearner.reloadManualIfChanged(in: dir))
        XCTAssertEqual(kbLearner.completeManual(code: "wx"), ["wechat_id_99"])

        // 钥匙串桥同步键不进入 prefs.json 备份（由 rime/ifb_completions.txt 单独备份）
        let filtered = BackupPolicy.filterBackupPreferences([
            "ifboard.rime.schema_id": "rime_ice",
            "ifboard.kb.personal_completions_text": v2,
        ])
        XCTAssertNil(filtered["ifboard.kb.personal_completions_text"])
    }

    // MARK: - 5. 备份 ZIP 与安全策略（排除敏感项 & 每台设备留 3 份）

    func testSimpleZipRoundTripAndBackupPolicy() throws {
        let entries = [
            SimpleZipArchive.Entry(path: "prefs.json", data: Data("{\"ifboard.rime.schema_id\":\"rime_ice\"}".utf8)),
            SimpleZipArchive.Entry(path: "rime/ifb_completions.txt", data: Data("abc123\n".utf8)),
        ]
        let zip = SimpleZipArchive.pack(entries)
        let unpacked = try SimpleZipArchive.unpack(zip)
        XCTAssertEqual(unpacked, entries)

        // 过滤敏感偏好
        let rawPrefs: [String: Any] = [
            "ifboard.rime.schema_id": "rime_ice",
            "ifboard.clip.device_id": "is1234567890",
            "ifboard.dict.installation_id": "ifboard-ios-deadbeef",
            "ifboard.dict.last_sync_ms": 123456,
            "ifboard.custom.password": "secret",
            "ifboard.od.token": "tok",
        ]
        let clean = BackupPolicy.filterBackupPreferences(rawPrefs)
        XCTAssertEqual(clean.count, 1)
        XCTAssertEqual(clean["ifboard.rime.schema_id"] as? String, "rime_ice")

        // 排除大模型与设备配置文件
        XCTAssertFalse(BackupPolicy.isAllowedBackupRimeFile("installation.yaml"))
        XCTAssertFalse(BackupPolicy.isAllowedBackupRimeFile("wanxiang.gram"))
        XCTAssertFalse(BackupPolicy.isAllowedBackupRimeFile("hu.tsv"))
        XCTAssertTrue(BackupPolicy.isAllowedBackupRimeFile("ifb_completions.txt"))

        // 每台设备最多留 3 份，其他设备不删
        let prefix = BackupPolicy.devicePrefix(platform: "ios", deviceName: "My iPhone")
        let all = [
            "ios-MyiPhone-20261217-1000.zip",
            "ios-MyiPhone-20261218-1000.zip",
            "ios-MyiPhone-20261219-1000.zip",
            "ios-MyiPhone-20261220-1000.zip",
            "windows-Desktop-20261216-0900.zip",
        ]
        let prune = BackupPolicy.filesToPrune(allNames: all, devicePrefix: prefix, maxKeep: 3)
        XCTAssertEqual(prune, ["ios-MyiPhone-20261217-1000.zip"])
    }

    // MARK: - 6. iPad 双指手势：开启「按键下滑」时双指同向下划不当成光标

    func testTabletTwoFingerDownForKeysIgnoresDownwardSwipeButAllowsHoldThenMove() {
        let engine = TabletTwoFingerGestureEngine(
            cursorEnabled: true,
            splitGestureEnabled: true,
            isCurrentlySplit: false,
            downForKeys: true,
            sensitivity: .standard,
            holdToCursorMs: 300
        )

        // 开启按键下滑时，两指直接一起往下划 -> 不触发光标模式，让按键下滑生效
        _ = engine.onEvent(action: .down, xs: [200], ys: [100], sinceFirstDownMs: 0, nowMs: 1000)
        _ = engine.onEvent(action: .pointerDown, xs: [200, 320], ys: [100, 100], sinceFirstDownMs: 25, nowMs: 1025)
        XCTAssertEqual(engine.onEvent(action: .move, xs: [202, 322], ys: [140, 140], sinceFirstDownMs: 70, nowMs: 1070), .ignore)
        XCTAssertFalse(engine.isCursorActive)

        // 但两指横向一起划仍然进入光标模式
        _ = engine.onEvent(action: .down, xs: [200], ys: [100], sinceFirstDownMs: 0, nowMs: 2000)
        _ = engine.onEvent(action: .pointerDown, xs: [200, 320], ys: [100, 100], sinceFirstDownMs: 25, nowMs: 2025)
        XCTAssertEqual(engine.onEvent(action: .move, xs: [230, 350], ys: [102, 102], sinceFirstDownMs: 70, nowMs: 2070), .cursorStart)
        XCTAssertTrue(engine.isCursorActive)

        // 先按住满 holdToCursorMs 进入光标模式后，再向下划依然正常移动光标
        engine.reset()
        _ = engine.onEvent(action: .down, xs: [200], ys: [100], sinceFirstDownMs: 0, nowMs: 3000)
        _ = engine.onEvent(action: .pointerDown, xs: [200, 320], ys: [100, 100], sinceFirstDownMs: 20, nowMs: 3020)
        XCTAssertEqual(engine.onEvent(action: .tick, xs: [201, 321], ys: [100, 100], sinceFirstDownMs: 330, nowMs: 3330), .cursorStart)
        XCTAssertEqual(engine.onEvent(action: .move, xs: [201, 321], ys: [130, 130], sinceFirstDownMs: 380, nowMs: 3380), .cursorMove(dx: 0, dy: 1))

        // TwoFingerPad 同样生效
        let pad = TwoFingerPad(slop: 14, stepX: 12, stepY: 26, secondFingerWindowMs: 250)
        pad.downForKeys = true
        _ = pad.onEvent(action: .down, xs: [100], ys: [100], sinceDownMs: 0)
        _ = pad.onEvent(action: .pointerDown, xs: [100, 180], ys: [100, 100], sinceDownMs: 30)
        XCTAssertEqual(pad.onEvent(action: .move, xs: [101, 181], ys: [130, 130], sinceDownMs: 70), .ignore)
        XCTAssertFalse(pad.isActive)
    }

    // MARK: - 7. 词条文件按行三方合并（ifb_completions.txt 与 ifb_learn_block.txt）

    func testPersonalCompletionsThreeWayMerge() {
        let base = """
        # 注释保留
        alpha1
        beta1
        gh\thttps://example.invalid/old
        """
        // 本地删掉 beta1，新增 local1，把 gh 改成 new_local
        let mine = """
        # 注释保留
        alpha1
        gh\thttps://example.invalid/new_local
        local1
        """
        // 远端保留 beta1，新增 remote1，把 gh 改成 new_remote
        let current = """
        # 注释保留
        alpha1
        beta1
        gh\thttps://example.invalid/new_remote
        remote1
        """

        let merged = PersonalCompletionsDocument.merge(base: base, mine: mine, current: current)
        XCTAssertTrue(merged.contains("# 注释保留"))
        XCTAssertTrue(merged.contains("alpha1"))
        XCTAssertFalse(merged.contains("beta1"), "本地已删除且远端未改的条目应保持删除")
        XCTAssertTrue(merged.contains("local1"))
        XCTAssertTrue(merged.contains("remote1"))
        XCTAssertTrue(merged.contains("gh\thttps://example.invalid/new_local"))
        XCTAssertTrue(merged.contains("gh\thttps://example.invalid/new_remote"))

        // base 为 nil 时只增不减
        let unionOnly = PersonalCompletionsDocument.merge(base: nil, mine: "one11\n", current: "two22\n")
        XCTAssertTrue(unionOnly.contains("one11"))
        XCTAssertTrue(unionOnly.contains("two22"))
    }

    func testWordLearnerApplyManualEditMergesConcurrentDiskChanges() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("IfboardMergeEditTest-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let learner = WordLearner()
        let initial = "# header\nbase1\nbase2\n"
        try learner.writeManualText(initial, in: dir)

        // 模拟页面打开期间后台同步写入一条 synced1
        try learner.writeManualText("# header\nbase1\nbase2\nsynced1\n", in: dir)

        // 用户在词条页删除了 base2 并新增了 edited1，保存时基于 initial 合并进磁盘当前内容
        let afterUserEdit = "# header\nbase1\nedited1\n"
        let merged = try learner.applyManualEdit(before: initial, after: afterUserEdit, in: dir)
        XCTAssertTrue(merged.contains("base1"))
        XCTAssertFalse(merged.contains("base2"))
        XCTAssertTrue(merged.contains("edited1"))
        XCTAssertTrue(merged.contains("synced1"), "后台同步进来的词条不应被编辑保存覆盖")
    }

    func testRimeSettingsSyncShouldMergeScopeAndThreeWaySync() async throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("IfboardSettingsMergeTest-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let a = Data("wordA\n".utf8)
        let b = Data("wordB\n".utf8)
        // 只对 ifb_completions.txt 和 ifb_learn_block.txt 生效
        XCTAssertTrue(RimeSettingsSync.shouldMerge(fileName: WordLearner.manualFile, localData: a, remoteData: b, lastSync: nil))
        XCTAssertTrue(RimeSettingsSync.shouldMerge(fileName: WordLearner.blockFile, localData: a, remoteData: b, lastSync: nil))
        XCTAssertFalse(RimeSettingsSync.shouldMerge(fileName: "custom_phrase.txt", localData: a, remoteData: b, lastSync: nil))
        XCTAssertFalse(RimeSettingsSync.shouldMerge(fileName: "rime_ice.custom.yaml", localData: a, remoteData: b, lastSync: nil))

        let store = MockMergeRemoteStore()
        let stateFile = dir.appendingPathComponent("ifboard_settings_sync.json")
        let compURL = dir.appendingPathComponent(WordLearner.manualFile)
        let blockURL = dir.appendingPathComponent(WordLearner.blockFile)

        // 1. 首次同步建立初始基准（并生成 *_base_* 快照）
        try Data("# header\nkeep1\ndrop1\n".utf8).write(to: compURL)
        try Data("# block\nspam1\n".utf8).write(to: blockURL)
        _ = try await RimeSettingsSync.syncAll(
            rimeDir: dir,
            stateFile: stateFile,
            store: store,
            baseDir: "Ifboard",
            deviceId: "devA",
            only: [WordLearner.manualFile, WordLearner.blockFile],
            nowMs: 1_000_000
        )
        let compBaseFile = RimeSettingsSync.baseFile(stateFile: stateFile, fileName: WordLearner.manualFile)
        XCTAssertTrue(FileManager.default.fileExists(atPath: compBaseFile.path))

        // 2. 双端并发修改：本地删 drop1 + 加 localA；远端留 drop1 + 加 remoteB
        try Data("# header\nkeep1\nlocalA\n".utf8).write(to: compURL)
        try Data("# block\nspam1\nlocalBad\n".utf8).write(to: blockURL)
        try await store.put(
            "Ifboard/_settings/shared/\(WordLearner.manualFile)",
            data: Data("# header\nkeep1\ndrop1\nremoteB\n".utf8),
            contentType: "text/plain"
        )
        try await store.put(
            "Ifboard/_settings/shared/\(WordLearner.blockFile)",
            data: Data("# block\nspam1\nremoteBad\n".utf8),
            contentType: "text/plain"
        )

        let outcome = try await RimeSettingsSync.syncAll(
            rimeDir: dir,
            stateFile: stateFile,
            store: store,
            baseDir: "Ifboard",
            deviceId: "devA",
            only: [WordLearner.manualFile, WordLearner.blockFile],
            nowMs: 2_000_000
        )
        XCTAssertEqual(outcome.uploaded, 2)
        XCTAssertEqual(outcome.downloaded, 2)

        let finalCompLocal = try String(contentsOf: compURL, encoding: .utf8)
        let finalCompRemote = String(decoding: try await store.get("Ifboard/_settings/shared/\(WordLearner.manualFile)") ?? Data(), as: UTF8.self)
        XCTAssertEqual(finalCompLocal, finalCompRemote)
        XCTAssertTrue(finalCompLocal.contains("keep1"))
        XCTAssertFalse(finalCompLocal.contains("drop1"))
        XCTAssertTrue(finalCompLocal.contains("localA"))
        XCTAssertTrue(finalCompLocal.contains("remoteB"))

        let finalBlockLocal = try String(contentsOf: blockURL, encoding: .utf8)
        XCTAssertTrue(finalBlockLocal.contains("spam1"))
        XCTAssertTrue(finalBlockLocal.contains("localBad"))
        XCTAssertTrue(finalBlockLocal.contains("remoteBad"))
    }

    // MARK: - 8. 恢复备份时整组保留本机已设置的同步配置

    func testBackupRestorePreservesConfiguredLocalSyncGroup() {
        let backupPrefs: [String: Any] = [
            "ifboard.rime.schema_id": "double_pinyin_flypy",
            "ifb_sync_method": "webdav",
            "ifb_sync_backup": "onedrive",
            "ifboard.clip.relay_url": "https://backup-relay.example.invalid",
            "ifboard.webdav.url": "https://backup-dav.example.invalid/dav",
            "ifboard.webdav.user": "backup_user",
            "ifboard.webdav.dir": "BackupDir",
            "ifboard.od.client_id": "backup-cid",
            "ifboard.clip.device_id": "should-be-filtered",
        ]

        // 本机已设置过同步（任意一项标记非空）-> 整组跳过同步相关键，仅恢复普通偏好
        let localConfigured: [String: Any] = [
            "ifb_sync_method": "cloudflare",
            "ifboard.clip.relay_url": "https://local-relay.example.invalid",
        ]
        let appliedWhenConfigured = BackupPolicy.preferencesToApplyOnRestore(
            backupPrefs: backupPrefs,
            localPrefs: localConfigured,
            hasLocalSyncCredentials: false
        )
        XCTAssertEqual(appliedWhenConfigured["ifboard.rime.schema_id"] as? String, "double_pinyin_flypy")
        for key in BackupPolicy.syncGroupPreferenceKeys {
            XCTAssertNil(appliedWhenConfigured[key], "本机已设置同步时不应覆盖 \(key)")
        }
        XCTAssertNil(appliedWhenConfigured["ifboard.clip.device_id"])

        // 仅钥匙串有凭证（如 OneDrive 已登录或 WebDAV 已存密码）同样整组保留本机
        let appliedWithCreds = BackupPolicy.preferencesToApplyOnRestore(
            backupPrefs: backupPrefs,
            localPrefs: [:],
            hasLocalSyncCredentials: true
        )
        for key in BackupPolicy.syncGroupPreferenceKeys {
            XCTAssertNil(appliedWithCreds[key])
        }

        // 本机从未设置过同步 -> 允许恢复备份中的同步方式与非敏感地址/账号
        let appliedFreshDevice = BackupPolicy.preferencesToApplyOnRestore(
            backupPrefs: backupPrefs,
            localPrefs: [:],
            hasLocalSyncCredentials: false
        )
        XCTAssertEqual(appliedFreshDevice["ifb_sync_method"] as? String, "webdav")
        XCTAssertEqual(appliedFreshDevice["ifboard.webdav.user"] as? String, "backup_user")
        XCTAssertEqual(appliedFreshDevice["ifboard.clip.relay_url"] as? String, "https://backup-relay.example.invalid")
        XCTAssertNil(appliedFreshDevice["ifboard.clip.device_id"])
    }
}

private final class MockMergeRemoteStore: RemoteSettingsStore {
    private var files: [String: RemoteSettingsBlob] = [:]
    private var tick: Int64 = 1_000_000

    func mkcol(_ path: String) async throws {}

    func getWithMeta(_ path: String) async throws -> RemoteSettingsBlob? {
        files[path]
    }

    func put(_ path: String, data: Data, contentType: String) async throws {
        tick += 1000
        files[path] = RemoteSettingsBlob(data: data, lastModifiedMs: tick)
    }

    func list(_ path: String) async throws -> [String] {
        let prefix = path.hasSuffix("/") ? path : path + "/"
        var out: [String] = []
        for k in files.keys where k.hasPrefix(prefix) {
            let rest = String(k.dropFirst(prefix.count))
            if !rest.contains("/") {
                out.append(rest)
            }
        }
        return out
    }
}
