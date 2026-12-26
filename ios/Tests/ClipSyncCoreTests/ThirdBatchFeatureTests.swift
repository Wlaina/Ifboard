import Foundation
import XCTest
@testable import ClipSyncCore

/// 覆盖 1.6 第三批核心纯逻辑单测：
/// - SyncInvite 配对信息解析与格式化
/// - 空格触控板纵向光标推算（含中文、emoji、CRLF、列记忆、无上下文不动）与 iPad 双指触控板
/// - 英文学词大小写优先（preferredForm）与同步快照合并
/// - 个人词条含数字补全（如 abc123 打到数字不断）与屏蔽表
/// - 主备同步回落（Cloudflare 失败回落网盘、7 天顺带备份、取消不触发回落）
final class ThirdBatchFeatureTests: XCTestCase {
    private var tempDir: URL!

    override func setUpWithError() throws {
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("IfboardThirdBatchTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: tempDir)
    }

    // MARK: - 1. SyncInvite

    func testSyncInviteFormatAndParse() {
        let code = PairingCode.format(PairingCode.generate())

        XCTAssertEqual(SyncInvite.format(code: code, relay: nil), code)
        XCTAssertEqual(SyncInvite.format(code: code, relay: "   "), code)
        XCTAssertEqual(
            SyncInvite.format(code: code, relay: "https://ifboard-relay.demo.workers.dev/"),
            "\(code)@ifboard-relay.demo.workers.dev"
        )
        XCTAssertEqual(
            SyncInvite.format(code: code, relay: "wss://ifboard-relay.demo.workers.dev///"),
            "\(code)@ifboard-relay.demo.workers.dev"
        )

        // 纯配对码也能解析
        let onlyCode = SyncInvite.parse("  \(code.lowercased()) \n")
        XCTAssertEqual(onlyCode, SyncInvite.Parsed(code: code.lowercased(), relay: nil))

        // 完整配对信息（省略协议自动补 https://）
        let full = SyncInvite.parse("\(code)@ifboard-relay.demo.workers.dev/")
        XCTAssertEqual(full, SyncInvite.Parsed(code: code, relay: "https://ifboard-relay.demo.workers.dev"))

        // 带协议的配对信息保留协议
        let withScheme = SyncInvite.parse("\(code)@wss://ifboard-relay.demo.workers.dev/")
        XCTAssertEqual(withScheme, SyncInvite.Parsed(code: code, relay: "https://ifboard-relay.demo.workers.dev"))

        // 末尾只有 @ 等价于无中转地址
        let emptyRelay = SyncInvite.parse("\(code)@")
        XCTAssertEqual(emptyRelay, SyncInvite.Parsed(code: code, relay: nil))

        // 非法配对码或非法地址返回 nil
        XCTAssertNil(SyncInvite.parse("NOT-A-VALID-CODE@ifboard-relay.demo.workers.dev"))
        XCTAssertNil(SyncInvite.parse("\(code)@https://"))
    }

    // MARK: - 2. 纵向光标推算与双指触控板

    /// 模拟输入框：按键盘给的偏移挪光标，返回光标前面的字
    private struct Field {
        var text: String
        var at: Int // UTF-16
        var before: String { String(decoding: Array(text.utf16)[..<at], as: UTF16.self) }
        var after: String { String(decoding: Array(text.utf16)[at...], as: UTF16.self) }
        init(_ before: String, _ after: String) { text = before + after; at = before.utf16.count }
        mutating func move(_ pad: inout CursorPadSession, dx: Int = 0, dy: Int = 0, onlyParagraph: Bool = false) -> String {
            let c = context(onlyParagraph)
            go(pad.move(dx: dx, dy: dy) { c })
            let d = context(onlyParagraph)
            if pad.landing != 0, let o = pad.settle(context: { d }) { go(o) }
            return before
        }
        private mutating func go(_ offset: Int) { at = max(0, min(text.utf16.count, at + offset)) }
        private func context(_ onlyParagraph: Bool) -> (before: String?, after: String?) {
            guard onlyParagraph else { return (before, after) }
            let b = before, a = after
            return (String(b[(b.lastIndex(of: "\n").map { b.index(after: $0) } ?? b.startIndex)...]),
                    String(a[..<(a.firstIndex(of: "\n") ?? a.endIndex)]))
        }
    }

    func testCursorPadLongLineMovesOneRow() {
        // 一行 10 个汉字，没有换行也要能上下
        let s = "一二三四五六七八九十甲乙丙丁戊己庚辛壬癸子丑寅卯"
        var f = Field(s, ""), pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(f.move(&pad, dy: -1), String(s.prefix(14)))
        XCTAssertEqual(f.move(&pad, dy: -1), String(s.prefix(4)))
        XCTAssertEqual(f.move(&pad, dy: -1), "", "已经在第一行，到开头")
        XCTAssertEqual(f.move(&pad, dy: 1), String(s.prefix(10)))
        // 英文两个字母算一格
        var e = Field(String(repeating: "abcde ", count: 8), "")
        pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(e.move(&pad, dy: -1).count, 28)
    }

    func testCursorPadAlignsColumnAcrossNewlines() {
        var f = Field("你好世界啊\n\n再见朋", "友"), pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(f.move(&pad, dy: -1), "你好世界啊\n")
        XCTAssertEqual(f.move(&pad, dy: -1), "你好世", "经过空行后回到原来那一列")
        XCTAssertEqual(f.move(&pad, dy: 2), "你好世界啊\n\n再见朋")
        XCTAssertEqual(f.move(&pad, dy: 1), "你好世界啊\n\n再见朋友")
        // 上一段折成两行时，先到它的第二行
        var g = Field("一二三四五六七八九十甲乙丙\n你好", ""); pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(g.move(&pad, dy: -1), "一二三四五六七八九十甲乙")
    }

    func testCursorPadCrossesParagraphsTheSystemHides() {
        // 有的输入框只把当前这一段告诉键盘
        var f = Field("一二三四五\n甲乙", "丙"), pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(f.move(&pad, dy: -1, onlyParagraph: true), "一二", "一步就到上一段的同一列")
        XCTAssertEqual(f.move(&pad, dy: 1, onlyParagraph: true), "一二三四五\n甲乙")
        XCTAssertEqual(f.move(&pad, dy: 1, onlyParagraph: true), "一二三四五\n甲乙丙", "已经是最后一行，到末尾")
        // 上一段折成两行时到它的第二行；空段落也能一步步走过去
        var g = Field("一二三四五六七八九十甲乙丙\n\n你好", ""); pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(g.move(&pad, dy: -1, onlyParagraph: true), "一二三四五六七八九十甲乙丙\n")
        XCTAssertEqual(g.move(&pad, dy: -1, onlyParagraph: true), "一二三四五六七八九十甲乙")
        // 系统迟迟不更新内容：不乱动，也不会一直卡着
        pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(pad.move(dx: 0, dy: -1) { ("你好", "") }, -3)
        for _ in 0..<4 { XCTAssertNil(pad.settle { ("你好", "") }) }
        XCTAssertNotNil(pad.settle { ("你好", "") })
        XCTAssertEqual(pad.landing, 0)
    }

    func testCursorPadKeepsEmojiWhole() {
        let family = "👨‍👩‍👧‍👦"
        var f = Field("hi" + family, ""), pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(f.move(&pad, dx: -1), "hi")
        XCTAssertEqual(f.move(&pad, dx: 1), "hi" + family)
        var g = Field(family + "x\r\n你", "b"); pad = CursorPadSession(lineUnits: 10)
        XCTAssertEqual(g.move(&pad, dy: -1), family)
        // 光标挪动后系统还没更新内容，接着滑也不能错位
        var h = Field("a😀b", ""); pad = CursorPadSession(lineUnits: 10)
        let stale = h.before
        XCTAssertEqual(pad.move(dx: -1, dy: 0) { (stale, "") }, -1)
        XCTAssertEqual(pad.move(dx: -1, dy: 0) { (stale, "") }, -2)
        _ = h.move(&pad)
    }

    func testTwoFingerPadStateMachine() {
        let pad = TwoFingerPad(slop: 14, stepX: 12, stepY: 26, secondFingerWindowMs: 250)

        XCTAssertEqual(pad.onEvent(action: .down, xs: [100], ys: [100], sinceDownMs: 0), .ignore)
        XCTAssertEqual(pad.onEvent(action: .pointerDown, xs: [100, 160], ys: [100, 100], sinceDownMs: 80), .ignore)
        // 两指同向向右移动 20pt（超过 14pt slop）-> 启动触控板
        XCTAssertEqual(pad.onEvent(action: .move, xs: [120, 180], ys: [100, 100], sinceDownMs: 120), .start)
        // 继续向右下移动 (dx=+24 -> +2, dy=+28 -> +1)
        XCTAssertEqual(pad.onEvent(action: .move, xs: [144, 204], ys: [128, 128], sinceDownMs: 160), .move(dx: 2, dy: 1))
        // 一指抬起 -> 结束触控板；第二指抬起 -> swallow
        XCTAssertEqual(pad.onEvent(action: .pointerUp, xs: [144], ys: [128], sinceDownMs: 200), .end)
        XCTAssertEqual(pad.onEvent(action: .upOrCancel, xs: [], ys: [], sinceDownMs: 240), .swallow)
    }

    // MARK: - 3. 英文学词大小写优先（preferredForm）

    func testPreferredFormCaseWeight() {
        // 规格示例：Ifboard 2 次、ifboard 7 次 -> 2 * 4 = 8 >= 7 -> 选 Ifboard
        XCTAssertEqual(WordLearner.preferredForm(["Ifboard": 2, "ifboard": 7]), "Ifboard")
        // 边界：1 * 4 = 4 >= 4 -> 选大写；1 * 4 = 4 < 5 -> 选小写
        XCTAssertEqual(WordLearner.preferredForm(["Ifboard": 1, "ifboard": 4]), "Ifboard")
        XCTAssertEqual(WordLearner.preferredForm(["Ifboard": 1, "ifboard": 5]), "ifboard")
        // 多种大写形式取次数最高的大写
        XCTAssertEqual(WordLearner.preferredForm(["iPhone": 3, "IPHONE": 1, "iphone": 10]), "iPhone")
    }

    func testSyncSnapshotsMergeWithPreferredForm() throws {
        let syncDev1 = tempDir.appendingPathComponent("sync/dev1", isDirectory: true)
        let syncDev2 = tempDir.appendingPathComponent("sync/dev2", isDirectory: true)
        try FileManager.default.createDirectory(at: syncDev1, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: syncDev2, withIntermediateDirectories: true)

        let snap1 = """
        # Rime user dictionary
        ifboard\tIfboard\tc=2 d=1 t=10
        ifboard\tifboard\tc=7 d=1 t=10
        """
        let snap2 = """
        # Rime user dictionary
        ifboard\tIfboard\tc=2 d=1 t=12
        """
        try snap1.write(to: syncDev1.appendingPathComponent("ifb_learn.userdb.txt"), atomically: true, encoding: .utf8)
        try snap2.write(to: syncDev2.appendingPathComponent("ifb_learn.userdb.txt"), atomically: true, encoding: .utf8)

        let learner = WordLearner()
        learner.loadSync(rimeDir: tempDir)
        XCTAssertEqual(learner.complete(prefix: "ifb", limit: 3, asyncReload: false), ["Ifboard"])
    }

    // MARK: - 4. 个人词条数字补全与中文词库快照

    func testManualCompletionWithDigitsStaysVisible() throws {
        let learner = WordLearner()
        let content = """
        # 个人补全词条
        abc123
        wang03@example.com
        id1 = user_001
        """
        try learner.writeManualText(content, in: tempDir)
        learner.loadSync(rimeDir: tempDir)

        // 打到 abc1 / abc12 时（含数字），completeToken 依然命中 abc123，候选不消失
        let m1 = learner.completeToken(before: "hello abc1", asyncReload: false)
        XCTAssertEqual(m1?.token, "abc1")
        XCTAssertEqual(m1?.completions, ["abc123"])

        let m2 = learner.completeToken(before: "abc12", asyncReload: false)
        XCTAssertEqual(m2?.token, "abc12")
        XCTAssertEqual(m2?.completions, ["abc123"])

        // 邮箱含数字/符号持续命中
        let m3 = learner.completeToken(before: "wang03@ex", asyncReload: false)
        XCTAssertEqual(m3?.token, "wang03@ex")
        XCTAssertEqual(m3?.completions, ["wang03@example.com"])

        // 带数字缩写别名命中
        let m4 = learner.completeToken(before: "id1", asyncReload: false)
        XCTAssertEqual(m4?.token, "id1")
        XCTAssertEqual(m4?.completions, ["user_001"])

        // 纯字母不走 completeToken
        XCTAssertNil(WordLearner.tokenBeforeCursor("hello"))
    }

    func testChineseUserDictListAndTombstone() throws {
        let ownDir = tempDir.appendingPathComponent("sync/ifboard-ios-test0001", isDirectory: true)
        let delDir = tempDir.appendingPathComponent("sync/ifboard-delete", isDirectory: true)
        try FileManager.default.createDirectory(at: ownDir, withIntermediateDirectories: true)

        let snapshot = """
        # Rime user dictionary
        #@/tick\t42
        ni hao \t你好\tc=5 d=1 t=42
        zi \t字\tc=9 d=1 t=42
        ce shi \t测试词\tc=3 d=1 t=42
        jiu ci \t旧词\tc=-2 d=0 t=40
        """
        try snapshot.write(to: ownDir.appendingPathComponent("rime_ice.userdb.txt"), atomically: true, encoding: .utf8)

        let words = ChineseUserDict.list(in: ownDir)
        XCTAssertEqual(words, [
            ChineseUserDict.Word(text: "你好", count: 5),
            ChineseUserDict.Word(text: "测试词", count: 3),
        ])

        let written = try ChineseUserDict.writeTombstones(ownDir: ownDir, targetDir: delDir, text: "你好")
        XCTAssertEqual(written, 1)
        let tomb = try String(contentsOf: delDir.appendingPathComponent("rime_ice.userdb.txt"), encoding: .utf8)
        XCTAssertTrue(tomb.contains("ni hao \t你好\tc=-6 d=0 t=42"))
    }

    // MARK: - 5. 主备同步回落与 7 天顺带备份

    private struct FakeSyncError: Error {}

    func testFailoverCloudSuccessAndWeeklyBackup() async throws {
        let now: Int64 = 1_765_000_000_000
        let recentBackup = now - 2 * 24 * 60 * 60 * 1000
        let staleBackup = now - 8 * 24 * 60 * 60 * 1000

        // 7 天内已备份：只走 Cloudflare，不顺带备份
        var backupCalls = 0
        let r1 = try await SyncFailoverCoordinator.run(
            hasCloud: true,
            hasBackup: true,
            lastBackupMs: recentBackup,
            nowMs: now,
            runCloud: { "cloud-ok" },
            runBackup: { backupCalls += 1; return "dav-ok" }
        )
        XCTAssertEqual(r1.value, "cloud-ok")
        XCTAssertEqual(r1.via, .cloudflare)
        XCTAssertFalse(r1.didBackupSync)
        XCTAssertEqual(backupCalls, 0)

        // 超过 7 天：走 Cloudflare 并顺带备份一次网盘
        let r2 = try await SyncFailoverCoordinator.run(
            hasCloud: true,
            hasBackup: true,
            lastBackupMs: staleBackup,
            nowMs: now,
            runCloud: { "cloud-ok" },
            runBackup: { backupCalls += 1; return "dav-ok" }
        )
        XCTAssertEqual(r2.value, "cloud-ok")
        XCTAssertEqual(r2.via, .cloudflare)
        XCTAssertTrue(r2.didBackupSync)
        XCTAssertEqual(backupCalls, 1)

        // 超过 7 天但顺带备份失败：不破坏主同步结果
        let r3 = try await SyncFailoverCoordinator.run(
            hasCloud: true,
            hasBackup: true,
            lastBackupMs: staleBackup,
            nowMs: now,
            runCloud: { "cloud-ok" },
            runBackup: { throw FakeSyncError() }
        )
        XCTAssertEqual(r3.value, "cloud-ok")
        XCTAssertEqual(r3.via, .cloudflare)
        XCTAssertFalse(r3.didBackupSync)
    }

    func testFailoverFallsBackOnCloudErrorButNotOnCancellation() async throws {
        let now: Int64 = 1_765_000_000_000

        // Cloudflare 失败且配好备用网盘 -> 改走备用网盘
        let fallback = try await SyncFailoverCoordinator.run(
            hasCloud: true,
            hasBackup: true,
            lastBackupMs: now,
            nowMs: now,
            runCloud: { throw FakeSyncError() },
            runBackup: { "backup-ok" }
        )
        XCTAssertEqual(fallback.value, "backup-ok")
        XCTAssertEqual(fallback.via, .backupWebdav)
        XCTAssertTrue(fallback.didBackupSync)

        // 取消（CancellationError）绝不触发回落
        var backupCalledOnCancel = false
        do {
            _ = try await SyncFailoverCoordinator.run(
                hasCloud: true,
                hasBackup: true,
                lastBackupMs: now,
                nowMs: now,
                runCloud: { () async throws -> String in throw CancellationError() },
                runBackup: { () async throws -> String in backupCalledOnCancel = true; return "should-not-run" }
            )
            XCTFail("Expected CancellationError to be rethrown")
        } catch is CancellationError {
            XCTAssertFalse(backupCalledOnCancel)
        }

        // URLError(.cancelled) 同样绝不触发回落
        var backupCalledOnUrlCancel = false
        do {
            _ = try await SyncFailoverCoordinator.run(
                hasCloud: true,
                hasBackup: true,
                lastBackupMs: now,
                nowMs: now,
                runCloud: { () async throws -> String in throw URLError(.cancelled) },
                runBackup: { () async throws -> String in backupCalledOnUrlCancel = true; return "should-not-run" }
            )
            XCTFail("Expected URLError.cancelled to be rethrown")
        } catch let err as URLError where err.code == .cancelled {
            XCTAssertFalse(backupCalledOnUrlCancel)
        }

        // 未配置 Cloudflare 时直接走网盘
        let davOnly = try await SyncFailoverCoordinator.run(
            hasCloud: false,
            hasBackup: true,
            lastBackupMs: 0,
            nowMs: now,
            runCloud: { "unused" },
            runBackup: { "dav-only" }
        )
        XCTAssertEqual(davOnly.value, "dav-only")
        XCTAssertEqual(davOnly.via, .webdav)
        XCTAssertTrue(davOnly.didBackupSync)
    }
}
