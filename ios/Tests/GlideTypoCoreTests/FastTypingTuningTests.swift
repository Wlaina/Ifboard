import XCTest
@testable import GlideTypoCore

/// 覆盖 1.7.7 Batch 4 (build 38) 26 键快打纠错调优单元测试：
/// - 小鹤双拼快打误连击挽救（`wffti` / `wftti` → `wfti` 问题）与正常多字前缀零误触（`nihcd`）
/// - 全拼 3 键短词换位/去重挽救（`hoa` → `hao`、`nni` → `ni`）与 >=4 键重击去重（`nihaao` → `nihao`）
/// - 合法含重复字母词（`xinnian`、`diannao`）保护不被误改
/// - 按键节律时间窗口（快打 vs 慢打）对换位/连击打分的自适应加权
/// - 保守模式关闭快打增强 + 空格直出防竞态判定与自适应防抖时长
final class FastTypingTuningTests: XCTestCase {

    private func makeCorrector(
        mode: GlideTyping.Mode,
        tuning: TypoCorrector.FastTypingTuning = .default
    ) -> TypoCorrector {
        let tc = TypoCorrector(glide: GlideTypoCoreTests.realGlide)
        tc.setMode(mode)
        tc.fastTypingTuning = tuning
        tc.clear()
        tc.resetOffsetsForTest()
        return tc
    }

    private func tap(
        _ tc: TypoCorrector,
        _ ch: Character,
        dx: Float = 0,
        dy: Float = 0,
        t: Int64 = 0,
        g: GlideTyping.Geometry
    ) {
        let k = Int(ch.asciiValue! - 97)
        tc.recordTap(
            ch: ch,
            rawX: g.cx[k] + dx * g.keyW,
            rawY: g.cy[k] + dy * g.keyH,
            geometry: g,
            timestampMs: t
        )
    }

    func testFlypyOddLengthDoubleTapRescueAndMidWordSafety() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        let g = GlideTypoCoreTests.makeQwertyGeometry()
        let tc = makeCorrector(mode: .flypy)

        // 1. 快打双拼误连击 `wffti` (5 键，`ft` 非法音节) → 挽救为 `wfti` (问题) 并置顶
        tap(tc, "w", t: 1000, g: g)
        tap(tc, "f", t: 1080, g: g)
        tap(tc, "f", t: 1140, g: g)
        tap(tc, "t", t: 1220, g: g)
        tap(tc, "i", t: 1300, g: g)
        let s1 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertEqual(s1.first?.code, "wfti")
        XCTAssertEqual(s1.first?.word, "问题")
        XCTAssertEqual(s1.first?.promotePrimary, true)
        XCTAssertTrue(tc.shouldRunImmediateCommitCorrection(rimeCandidateTexts: []))
        XCTAssertEqual(tc.recommendedDebounceMs(rimeCandidateTexts: []), 15)

        // 2. 快打双拼第三键误连击 `wftti` (`tt` 非法音节) → 挽救为 `wfti` (问题)
        tc.clear()
        for (i, ch) in "wftti".enumerated() {
            tap(tc, ch, t: Int64(2000 + i * 70), g: g)
        }
        let s2 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertEqual(s2.first?.code, "wfti")
        XCTAssertEqual(s2.first?.word, "问题")
        XCTAssertEqual(s2.first?.promotePrimary, true)

        // 3. 安全边界：正常打 3 字词中途（`nihcd`，前 4 键 `ni`/`hc` 全部合法）绝不误触发纠错
        tc.clear()
        for (i, ch) in "nihcd".enumerated() {
            tap(tc, ch, t: Int64(4000 + i * 80), g: g)
        }
        XCTAssertTrue(tc.suggest(rimeCandidateTexts: ["你好"], geometry: g).isEmpty)
        XCTAssertFalse(tc.shouldRunImmediateCommitCorrection(rimeCandidateTexts: ["你好"]))
        XCTAssertEqual(tc.recommendedDebounceMs(rimeCandidateTexts: ["你好"]), 45)

        // 4. 关闭快打增强（conservative）时奇数键不触发连击挽救
        let conservative = makeCorrector(mode: .flypy, tuning: .conservative)
        for (i, ch) in "wffti".enumerated() {
            tap(conservative, ch, t: Int64(5000 + i * 60), g: g)
        }
        XCTAssertTrue(conservative.suggest(rimeCandidateTexts: [], geometry: g).isEmpty)
    }

    func testFullPinyinShortEditDoubleTapRescueAndLegitimateDoublesProtected() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.pinyin), "RimeData pinyin dict not found")
        let g = GlideTypoCoreTests.makeQwertyGeometry()
        let tc = makeCorrector(mode: .pinyin)

        // 1. 全拼 3 键快打打反 `hoa` → `hao`
        tap(tc, "h", t: 1000, g: g)
        tap(tc, "o", t: 1070, g: g)
        tap(tc, "a", t: 1130, g: g)
        let s1 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertEqual(s1.first?.code, "hao")
        XCTAssertEqual(s1.first?.promotePrimary, true)

        // 2. 全拼 3 键快打误连击 `nni` → `ni`
        tc.clear()
        tap(tc, "n", t: 2000, g: g)
        tap(tc, "n", t: 2060, g: g)
        tap(tc, "i", t: 2140, g: g)
        let s2 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertEqual(s2.first?.code, "ni")
        XCTAssertEqual(s2.first?.promotePrimary, true)

        // 3. 全拼连击 `nihaao`（即使 `ni+ha+ao` 凑巧可切分，原串不在词典里）→ 挽救为 `nihao` (你好)
        tc.clear()
        for (i, ch) in "nihaao".enumerated() {
            tap(tc, ch, t: Int64(3000 + i * 70), g: g)
        }
        let s3 = tc.suggest(rimeCandidateTexts: ["你哈"], geometry: g)
        XCTAssertEqual(s3.first?.code, "nihao")
        XCTAssertEqual(s3.first?.word, "你好")
        XCTAssertEqual(s3.first?.promotePrimary, true)

        // 4. 保护合法带重复字母的词（如 `xinnian` 新年、`diannao` 电脑）：绝不误改
        for (code, word) in [("xinnian", "新年"), ("diannao", "电脑")] {
            tc.clear()
            for (i, ch) in code.enumerated() {
                tap(tc, ch, t: Int64(4000 + i * 65), g: g)
            }
            XCTAssertTrue(
                tc.suggest(rimeCandidateTexts: [word], geometry: g).isEmpty,
                "合法词 \(code) 不应触发误纠"
            )
            XCTAssertFalse(tc.shouldRunImmediateCommitCorrection(rimeCandidateTexts: [word]))
        }
    }

    func testFastCadenceBoostsTranspositionAndDoubleTapScoreOverSlowCadence() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        let g = GlideTypoCoreTests.makeQwertyGeometry()

        // 1. 相邻打反 `ruog` (`og` 非法音节) → `rugo` (如果)：快打（60ms 间隔）得分应高于慢打（450ms 间隔）
        let fastSwap = makeCorrector(mode: .flypy)
        tap(fastSwap, "r", t: 1000, g: g)
        tap(fastSwap, "u", t: 1060, g: g)
        tap(fastSwap, "o", t: 1120, g: g)
        tap(fastSwap, "g", t: 1180, g: g)
        let fastSwapSug = try XCTUnwrap(fastSwap.suggest(rimeCandidateTexts: [], geometry: g).first { $0.code == "rugo" })

        let slowSwap = makeCorrector(mode: .flypy)
        tap(slowSwap, "r", t: 1000, g: g)
        tap(slowSwap, "u", t: 1450, g: g)
        tap(slowSwap, "o", t: 1900, g: g)
        tap(slowSwap, "g", t: 2350, g: g)
        let slowSwapSug = try XCTUnwrap(slowSwap.suggest(rimeCandidateTexts: [], geometry: g).first { $0.code == "rugo" })

        XCTAssertEqual(fastSwapSug.word, "如果")
        XCTAssertGreaterThan(fastSwapSug.score, slowSwapSug.score)

        // 2. 同键连击 `wffti` → `wfti` (问题)：快打连击（60ms）得分应高于慢打（400ms）
        let fastBounce = makeCorrector(mode: .flypy)
        tap(fastBounce, "w", t: 1000, g: g)
        tap(fastBounce, "f", t: 1080, g: g)
        tap(fastBounce, "f", t: 1140, g: g)
        tap(fastBounce, "t", t: 1240, g: g)
        tap(fastBounce, "i", t: 1320, g: g)
        let fastBounceSug = try XCTUnwrap(fastBounce.suggest(rimeCandidateTexts: [], geometry: g).first { $0.code == "wfti" })

        let slowBounce = makeCorrector(mode: .flypy)
        tap(slowBounce, "w", t: 1000, g: g)
        tap(slowBounce, "f", t: 1400, g: g)
        tap(slowBounce, "f", t: 1800, g: g)
        tap(slowBounce, "t", t: 2200, g: g)
        tap(slowBounce, "i", t: 2600, g: g)
        let slowBounceSug = try XCTUnwrap(slowBounce.suggest(rimeCandidateTexts: [], geometry: g).first { $0.code == "wfti" })

        XCTAssertEqual(fastBounceSug.word, "问题")
        XCTAssertGreaterThan(fastBounceSug.score, slowBounceSug.score)
    }

    func testImmediateCommitCheckAndAdaptiveDebounce() throws {
        try XCTSkipUnless(GlideTypoCoreTests.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        let g = GlideTypoCoreTests.makeQwertyGeometry()
        let tc = makeCorrector(mode: .flypy)

        // 正常完整 2 字词：不需要空格同步补算，保持 45ms 防抖
        for ch in "guge" { tap(tc, ch, g: g) }
        XCTAssertFalse(tc.shouldRunImmediateCommitCorrection(rimeCandidateTexts: ["谷歌"]))
        XCTAssertEqual(tc.recommendedDebounceMs(rimeCandidateTexts: ["谷歌"]), 45)

        // 音节非法或候选不完整：需要即时补算，缩至 15ms 防抖
        tc.clear()
        tap(tc, "g", g: g)
        tap(tc, "i", dx: -0.42, g: g)
        tap(tc, "g", g: g)
        tap(tc, "e", g: g)
        XCTAssertTrue(tc.shouldRunImmediateCommitCorrection(rimeCandidateTexts: []))
        XCTAssertEqual(tc.recommendedDebounceMs(rimeCandidateTexts: []), 15)
    }
}
