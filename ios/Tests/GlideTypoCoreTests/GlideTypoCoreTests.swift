import XCTest
@testable import GlideTypoCore

final class GlideTypoCoreTests: XCTestCase {
    // 复用标准 QWERTY 几何（对齐安卓 KeyboardGeometryForTest.qwerty()）
    private static func makeQwertyGeometry(keyW: Float = 36.0, keyH: Float = 48.0) -> GlideTyping.Geometry {
        var cx = [Float](repeating: 0, count: 26)
        var cy = [Float](repeating: 0, count: 26)
        var present = [Bool](repeating: false, count: 26)
        let rows: [(String, Float, Float)] = [
            ("qwertyuiop", 0.5, 0.5),
            ("asdfghjkl", 1.0, 1.5),
            ("zxcvbnm", 2.0, 2.5),
        ]
        for (letters, startX, rowY) in rows {
            for (idx, ch) in letters.enumerated() {
                let k = Int(ch.asciiValue! - 97)
                cx[k] = (startX + Float(idx)) * keyW
                cy[k] = rowY * keyH
                present[k] = true
            }
        }
        return GlideTyping.Geometry(cx: cx, cy: cy, present: present, keyW: keyW, keyH: keyH)
    }

    /// 沿给定按键序列生成平滑合成滑行轨迹（每段插值 10 个点）
    private static func synthesizeTrace(for code: String, geometry g: GlideTyping.Geometry, stepsPerSeg: Int = 10) -> ([Float], Int) {
        let keys = GlideTyping.keysOf(code, geometry: g) ?? []
        guard keys.count >= 2 else { return ([], 0) }
        var xy: [Float] = []
        var n = 0
        for s in 0..<(keys.count - 1) {
            let ax = g.cx[keys[s]]
            let ay = g.cy[keys[s]]
            let bx = g.cx[keys[s + 1]]
            let by = g.cy[keys[s + 1]]
            let startStep = (s == 0) ? 0 : 1
            for step in startStep...stepsPerSeg {
                let t = Float(step) / Float(stepsPerSeg)
                xy.append(ax + (bx - ax) * t)
                xy.append(ay + (by - ay) * t)
                n += 1
            }
        }
        return (xy, n)
    }

    private static var iosRootURL: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
    }

    private static var rimeDataURL: URL {
        iosRootURL.appendingPathComponent("RimeData", isDirectory: true)
    }

    private static var enFreqURL: URL {
        iosRootURL.deletingLastPathComponent()
            .appendingPathComponent("ifboard/data/ifb_en_freq.tsv")
    }

    // 共享一个仅加载一次的 GlideTyping 实例以加速整套真实词典单测
    private static let realGlide: GlideTyping = {
        let engine = GlideTyping()
        _ = engine.loadBlocking(mode: .pinyin, sharedDataDir: rimeDataURL)
        _ = engine.loadBlocking(mode: .flypy, sharedDataDir: rimeDataURL)
        _ = engine.loadBlocking(mode: .english, sharedDataDir: rimeDataURL, enFreqFile: enFreqURL)
        return engine
    }()

    // MARK: - 1. 小鹤双拼映射与轨迹工具

    func testFlypySyllableMapping() {
        XCTAssertEqual(GlideTyping.flypy("ni"), "ni")
        XCTAssertEqual(GlideTyping.flypy("hao"), "hc")
        XCTAssertEqual(GlideTyping.flypy("zhong"), "vs")
        XCTAssertEqual(GlideTyping.flypy("guo"), "go")
        XCTAssertEqual(GlideTyping.flypy("shang"), "uh")
        XCTAssertEqual(GlideTyping.flypy("chi"), "ii")
        XCTAssertEqual(GlideTyping.flypy("ang"), "ah")
        XCTAssertEqual(GlideTyping.flypy("a"), "aa")
        XCTAssertEqual(GlideTyping.flypy("xue"), "xt")
        XCTAssertEqual(GlideTyping.flypy("nve"), "nt")
        XCTAssertEqual(GlideTyping.flypy("liang"), "ll")
        XCTAssertNil(GlideTyping.flypy(""))
        XCTAssertNil(GlideTyping.flypy("xyz"))
    }

    func testKeysOfAndResampleAndNormalize() {
        let g = Self.makeQwertyGeometry()
        // 连续重复字母合并（hello -> h,e,l,o）
        let keys = GlideTyping.keysOf("hello", geometry: g)
        XCTAssertEqual(keys, [7, 4, 11, 14])
        // 单键或纯重复单键无效
        XCTAssertNil(GlideTyping.keysOf("aa", geometry: g))
        XCTAssertNil(GlideTyping.keysOf("a", geometry: g))

        let ideal = GlideTyping.buildIdealPath("nihao", geometry: g)
        XCTAssertNotNil(ideal)
        XCTAssertEqual(ideal?.keys.count, 5)
        XCTAssertEqual(ideal?.us.count, GlideTyping.sampleCount * 2)
        XCTAssertEqual(ideal?.un.count, GlideTyping.sampleCount * 2)
        XCTAssertGreaterThan(ideal?.iLen ?? 0, 5.0)
    }

    func testCompactTSVParsingAndDecode() {
        let g = Self.makeQwertyGeometry()
        let tsv = """
        #S\tni,hao,zhong,guo,de
        de\t的\t12.8000
        nihao\t你好\t12.7156
        zhongguo\t中国\t13.1224
        """
        let engine = GlideTyping()
        let dict = GlideTyping.parseCompactTSV(tsv, mode: .pinyin)
        engine.setDict(dict, for: .pinyin)

        XCTAssertEqual(dict.codes, ["de", "nihao", "zhongguo"])
        XCTAssertTrue(dict.codesAreSorted)
        XCTAssertTrue(dict.validSyllables?.contains("zhong") ?? false)

        let (xy, n) = Self.synthesizeTrace(for: "nihao", geometry: g)
        let res = engine.decode(xy: xy, count: n, geometry: g, mode: .pinyin, limit: 3)
        XCTAssertEqual(res.first?.code, "nihao")
        XCTAssertEqual(res.first?.output, "你好")
    }

    // MARK: - 2. 真实词典滑行解码（全拼 / 小鹤双拼 / 英文）

    func testRealDictGlideDecodePinyin() throws {
        try XCTSkipUnless(Self.realGlide.isReady(.pinyin), "RimeData pinyin dict not found")
        let g = Self.makeQwertyGeometry()

        for (code, expected) in [("nihao", "你好"), ("zhongguo", "中国"), ("de", "的")] {
            let (xy, n) = Self.synthesizeTrace(for: code, geometry: g)
            let res = Self.realGlide.decode(xy: xy, count: n, geometry: g, mode: .pinyin, limit: 5)
            XCTAssertFalse(res.isEmpty, "Empty decode for pinyin \(code)")
            XCTAssertEqual(res.first?.code, code, "Expected top-1 code \(code), got \(res.prefix(3))")
            XCTAssertEqual(res.first?.output, expected)
        }
    }

    func testRealDictGlideDecodeFlypy() throws {
        try XCTSkipUnless(Self.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        let g = Self.makeQwertyGeometry()

        for (code, expected) in [("nihc", "你好"), ("guge", "谷歌"), ("rugo", "如果"), ("wfti", "问题"), ("de", "的"), ("uh", "上")] {
            let (xy, n) = Self.synthesizeTrace(for: code, geometry: g)
            let res = Self.realGlide.decode(xy: xy, count: n, geometry: g, mode: .flypy, limit: 5)
            XCTAssertFalse(res.isEmpty, "Empty decode for flypy \(code)")
            XCTAssertEqual(res.first?.code, code, "Expected top-1 code \(code), got \(res.prefix(3))")
            XCTAssertEqual(res.first?.output, expected)
        }

        // vsgo(中国) 与 vsdo(众多) 在 s-d-g 同行共线且 base.dict.yaml 中 众多 权重 500365 > 500000 触发高权重加成，
        // 理想折线轨迹下两者分差仅 ~0.04，验证「中国」稳定命中 Top-2（次优由 GlideAlternates 展示在候选栏第 2 位）
        let (vsgoXY, vsgoN) = Self.synthesizeTrace(for: "vsgo", geometry: g)
        let vsgoRes = Self.realGlide.decode(xy: vsgoXY, count: vsgoN, geometry: g, mode: .flypy, limit: 5)
        XCTAssertTrue(vsgoRes.prefix(2).contains { $0.code == "vsgo" && $0.output == "中国" }, "Expected vsgo/中国 in top-2, got \(vsgoRes.prefix(3))")
    }

    func testRealDictGlideDecodeEnglish() throws {
        try XCTSkipUnless(Self.realGlide.isReady(.english), "RimeData english dict not found")
        let g = Self.makeQwertyGeometry()

        for (code, expectedLower) in [("hello", "hello"), ("google", "google"), ("translate", "translate")] {
            let (xy, n) = Self.synthesizeTrace(for: code, geometry: g)
            let res = Self.realGlide.decode(xy: xy, count: n, geometry: g, mode: .english, limit: 5)
            XCTAssertFalse(res.isEmpty, "Empty decode for english \(code)")
            XCTAssertEqual(res.first?.code, code, "Expected top-1 code \(code), got \(res.prefix(3))")
            XCTAssertEqual(res.first?.output.lowercased(), expectedLower)
        }
    }

    // MARK: - 3. GlideAlternates 行为

    func testGlideAlternatesRules() {
        let alts = GlideAlternates()
        let results = [
            GlideTyping.Result(code: "nihao", output: "你好", score: 10),
            GlideTyping.Result(code: "nihao2", output: "你好", score: 9), // duplicate output filtered
            GlideTyping.Result(code: "nide", output: "你的", score: 8),
            GlideTyping.Result(code: "nihe", output: "你和", score: 7),
            GlideTyping.Result(code: "nimen", output: "你们", score: 6),
            GlideTyping.Result(code: "nishi", output: "你是", score: 5),
        ]
        alts.composing = false
        alts.set(best: results[0], results: results, max: 3)
        XCTAssertEqual(alts.bestCode, "nihao")
        XCTAssertEqual(alts.current.map { $0.word }, ["你的", "你和", "你们"])

        // 正在组字中时不再提供整段替换备选
        alts.composing = true
        alts.set(best: results[0], results: results, max: 3)
        XCTAssertTrue(alts.current.isEmpty)
        XCTAssertEqual(alts.bestCode, "")
    }

    // MARK: - 4. TypoCorrector 邻键纠错（对齐安卓 TypoCorrectorTest）

    private func makeCorrector(mode: GlideTyping.Mode) -> TypoCorrector {
        let tc = TypoCorrector(glide: Self.realGlide)
        tc.setMode(mode)
        tc.clear()
        tc.resetOffsetsForTest()
        return tc
    }

    private func tap(_ tc: TypoCorrector, _ ch: Character, dx: Float = 0, dy: Float = 0, g: GlideTyping.Geometry) {
        let k = Int(ch.asciiValue! - 97)
        tc.recordTap(ch: ch, rawX: g.cx[k] + dx * g.keyW, rawY: g.cy[k] + dy * g.keyH, geometry: g)
    }

    func testFlypySingleAndDoubleSlipsAndPromotion() throws {
        try XCTSkipUnless(Self.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        let g = Self.makeQwertyGeometry()
        let tc = makeCorrector(mode: .flypy)

        // 1. 谷歌 = guge；u 偏右落到 i 左侧 -> gige 纠回 guge 并置顶
        tap(tc, "g", g: g); tap(tc, "i", dx: -0.42, g: g); tap(tc, "g", g: g); tap(tc, "e", g: g)
        let s1 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertEqual(s1.first?.code, "guge")
        XCTAssertEqual(s1.first?.word, "谷歌")
        XCTAssertEqual(s1.first?.promotePrimary, true)

        // 2. 即使 Rime 候选里「谷歌」排在后面，依然必须顶到首位
        let s2 = tc.suggest(rimeCandidateTexts: ["或个", "谷歌"], geometry: g)
        XCTAssertEqual(s2.first?.word, "谷歌")
        XCTAssertEqual(s2.first?.promotePrimary, true)

        // 3. 一词两处邻键误触（gihe -> guge）
        tc.clear()
        tap(tc, "g", g: g); tap(tc, "i", dx: -0.40, g: g); tap(tc, "h", dx: -0.42, g: g); tap(tc, "e", g: g)
        let s3 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertTrue(s3.contains { $0.code == "guge" })

        // 4. 准确居中的正常输入不触发纠错
        tc.clear()
        tap(tc, "g", g: g); tap(tc, "u", g: g); tap(tc, "g", g: g); tap(tc, "e", g: g)
        XCTAssertTrue(tc.suggest(rimeCandidateTexts: ["谷歌"], geometry: g).isEmpty)

        // 5. 合法单字不触发纠错
        tc.clear()
        tap(tc, "n", g: g); tap(tc, "i", dx: 0.45, g: g)
        XCTAssertTrue(tc.suggest(rimeCandidateTexts: [], geometry: g).isEmpty)

        // 6. 回删信号（popLast）保持触点序列同步
        tc.clear()
        tap(tc, "g", g: g); tap(tc, "i", g: g)
        tc.popLast()
        tap(tc, "u", g: g); tap(tc, "g", g: g); tap(tc, "e", g: g)
        XCTAssertEqual(tc.typedString(), "guge")
    }

    func testFullPinyinTypoCorrectionAndSegmentation() throws {
        try XCTSkipUnless(Self.realGlide.isReady(.pinyin), "RimeData pinyin dict not found")
        let g = Self.makeQwertyGeometry()
        let tc = makeCorrector(mode: .pinyin)

        // 音节切分
        XCTAssertEqual(tc.pinyinSyllableCount("zhongguo"), 2)
        XCTAssertEqual(tc.pinyinSyllableCount("nihso"), -1)
        XCTAssertEqual(tc.pinyinSyllableCount("zhongg", allowPartialLast: true), 0)
        XCTAssertEqual(tc.pinyinSyllableCount("nihso", allowPartialLast: true), -1)

        // 单处误触破坏音节：nihso -> nihao 置顶
        for ch in "nih" { tap(tc, ch, g: g) }
        tap(tc, "s", dx: -0.42, g: g)
        tap(tc, "o", g: g)
        let s1 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertEqual(s1.first?.code, "nihao")
        XCTAssertEqual(s1.first?.promotePrimary, true)

        // 长词两处误触：zhonfgui -> zhongguo
        tc.clear()
        for ch in "zhon" { tap(tc, ch, g: g) }
        tap(tc, "f", dx: 0.42, g: g)
        for ch in "gu" { tap(tc, ch, g: g) }
        tap(tc, "i", dx: 0.42, g: g)
        let s2 = tc.suggest(rimeCandidateTexts: [], geometry: g)
        XCTAssertTrue(s2.contains { $0.code == "zhongguo" })

        // 干净词与正在打的半截音节不打扰
        tc.clear()
        for ch in "nihao" { tap(tc, ch, g: g) }
        XCTAssertTrue(tc.suggest(rimeCandidateTexts: ["你好"], geometry: g).isEmpty)

        tc.clear()
        for ch in "zhongg" { tap(tc, ch, g: g) }
        XCTAssertTrue(tc.suggest(rimeCandidateTexts: ["中"], geometry: g).isEmpty)
    }

    // MARK: - 5. 触摸习惯学习、限幅、JSON 持久化与云同步合并（对齐安卓 TypoCorrectorSyncTest）

    func testOnlineLearningClampingAndEngineCandidateReverseLookup() throws {
        try XCTSkipUnless(Self.realGlide.isReady(.flypy), "RimeData flypy dict not found")
        let g = Self.makeQwertyGeometry()
        let tc = makeCorrector(mode: .flypy)

        // 1. 纠错选中学习 u 键偏右习惯
        for _ in 0..<5 {
            tap(tc, "g", g: g); tap(tc, "i", dx: -0.40, g: g); tap(tc, "g", g: g); tap(tc, "e", g: g)
            tc.onCorrectionSelected(code: "guge")
        }
        let after = tc.dumpOffsets().split(separator: ",").compactMap { Float($0) }
        XCTAssertEqual(after.count, 52)
        XCTAssertGreaterThan(after[Int(Character("u").asciiValue! - 97)], 0.05)

        // 2. 限幅防漂移：极端重复偏移不能突破 MAX_OFFSET (0.32)
        for _ in 0..<200 {
            tap(tc, "g", dx: 0.85, g: g); tap(tc, "u", g: g); tap(tc, "g", g: g); tap(tc, "e", g: g)
            tc.onCorrectionSelected(code: "guge")
        }
        let clamped = tc.snapshot()
        XCTAssertLessThanOrEqual(clamped.offX[Int(Character("g").asciiValue! - 97)], TypoCorrector.maxOffset + 1e-5)

        // 3. Rime 候选反查真实编码（打错 gige，Rime 返回「谷歌」并选中，学到 u 键而非 i 键）
        tc.resetOffsetsForTest()
        tc.clear()
        tap(tc, "g", g: g); tap(tc, "i", dx: -0.35, g: g); tap(tc, "g", g: g); tap(tc, "e", g: g)
        tc.onEngineCandidateSelected(word: "谷歌")
        let snap = tc.snapshot()
        XCTAssertGreaterThan(abs(snap.offX[Int(Character("u").asciiValue! - 97)]), 0.005)
        XCTAssertEqual(snap.offX[Int(Character("i").asciiValue! - 97)], 0, accuracy: 0.0001)
    }

    func testTouchModelJsonFormatAndSyncMergeAndDiskPersistence() throws {
        var x = [Float](repeating: 0, count: 26)
        var y = [Float](repeating: 0, count: 26)
        x[Int(Character("g").asciiValue! - 97)] = 0.145
        x[Int(Character("u").asciiValue! - 97)] = -0.092
        y[Int(Character("g").asciiValue! - 97)] = -0.05
        let src = TypoCorrector.SyncPayload(
            version: 1,
            updatedAt: 1763150000000,
            resetAt: 12345,
            samples: 42,
            offX: x,
            offY: y
        )
        let json = TypoCorrector.serializePayload(src)
        XCTAssertTrue(json.contains("\"version\":1"))
        XCTAssertTrue(json.contains("\"updatedAt\":1763150000000"))
        XCTAssertTrue(json.contains("\"resetAt\":12345"))
        XCTAssertTrue(json.contains("\"samples\":42"))
        XCTAssertTrue(json.contains("\"offsets\":\""))

        let parsed = try XCTUnwrap(TypoCorrector.parsePayload(json))
        XCTAssertEqual(parsed.samples, 42)
        XCTAssertEqual(parsed.updatedAt, 1763150000000)
        XCTAssertEqual(parsed.resetAt, 12345)
        XCTAssertEqual(parsed.offX[Int(Character("g").asciiValue! - 97)], 0.145, accuracy: 0.001)
        XCTAssertEqual(parsed.offX[Int(Character("u").asciiValue! - 97)], -0.092, accuracy: 0.001)
        XCTAssertEqual(parsed.offY[Int(Character("g").asciiValue! - 97)], -0.05, accuracy: 0.001)

        // 合并规则：新设备拉取云端 & 本地重置优先于旧远端 & 双端独立更新加权融合
        var xCloud = [Float](repeating: 0, count: 26)
        xCloud[0] = 0.12
        let remote = TypoCorrector.SyncPayload(version: 1, updatedAt: 2000, resetAt: 0, samples: 60, offX: xCloud, offY: [Float](repeating: 0, count: 26))
        let freshLocal = TypoCorrector.SyncPayload(version: 1, updatedAt: 0, resetAt: 0, samples: 0, offX: [Float](repeating: 0, count: 26), offY: [Float](repeating: 0, count: 26))
        let pullRes = TypoCorrector.mergePayloads(local: freshLocal, remote: remote, lastSyncedRemoteAt: 0)
        XCTAssertEqual(pullRes.outcome, .updatedLocal)
        XCTAssertEqual(pullRes.merged.samples, 60)
        XCTAssertEqual(pullRes.merged.offX[0], 0.12, accuracy: 0.001)

        let resetLocal = TypoCorrector.SyncPayload(version: 1, updatedAt: 3000, resetAt: 3000, samples: 0, offX: [Float](repeating: 0, count: 26), offY: [Float](repeating: 0, count: 26))
        let resetRes = TypoCorrector.mergePayloads(local: resetLocal, remote: remote, lastSyncedRemoteAt: 2000)
        XCTAssertEqual(resetRes.outcome, .pushLocal)
        XCTAssertTrue(resetRes.pushNeeded)

        var xLocal = [Float](repeating: 0, count: 26); xLocal[0] = 0.20
        var xRemote2 = [Float](repeating: 0, count: 26); xRemote2[0] = 0.00
        let localB = TypoCorrector.SyncPayload(version: 1, updatedAt: 5000, resetAt: 0, samples: 50, offX: xLocal, offY: [Float](repeating: 0, count: 26))
        let remoteB = TypoCorrector.SyncPayload(version: 1, updatedAt: 6000, resetAt: 0, samples: 50, offX: xRemote2, offY: [Float](repeating: 0, count: 26))
        let blendRes = TypoCorrector.mergePayloads(local: localB, remote: remoteB, lastSyncedRemoteAt: 1000, nowMs: 7000)
        XCTAssertEqual(blendRes.outcome, .updatedLocal)
        XCTAssertTrue(blendRes.pushNeeded)
        XCTAssertEqual(blendRes.merged.offX[0], 0.10, accuracy: 0.002)

        // 本地 _touch_model/touch_model.json 落盘与回读
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("ifb_touch_test_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let fileURL = tmpDir.appendingPathComponent("_touch_model/touch_model.json")
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(json.utf8).write(to: fileURL)

        let diskTC = TypoCorrector(glide: Self.realGlide)
        diskTC.reloadFromStorage(baseDirectory: tmpDir)
        let loadedSnap = diskTC.snapshot()
        XCTAssertEqual(loadedSnap.samples, 42)
        XCTAssertEqual(loadedSnap.offX[Int(Character("g").asciiValue! - 97)], 0.145, accuracy: 0.001)

        // 实例级 mergeFromSyncJson：合并远端更新并原子落盘
        var remoteOffX = [Float](repeating: 0, count: 26)
        remoteOffX[Int(Character("g").asciiValue! - 97)] = 0.045
        let remotePayload = TypoCorrector.SyncPayload(
            version: 1,
            updatedAt: 1763160000000,
            resetAt: 0,
            samples: 42,
            offX: remoteOffX,
            offY: [Float](repeating: 0, count: 26)
        )
        let mergeOutcome = diskTC.mergeFromSyncJson(
            TypoCorrector.serializePayload(remotePayload),
            lastSyncedRemoteAt: 1763140000000,
            nowMs: 1763170000000
        )
        XCTAssertEqual(mergeOutcome.outcome, .updatedLocal)
        XCTAssertNotNil(mergeOutcome.toPushJson)
        XCTAssertEqual(mergeOutcome.syncedRemoteAt, 1763170000000)
        // 验证落盘后重新加载一致（(0.145 + 0.045) / 2 = 0.095）
        let diskTC2 = TypoCorrector(glide: Self.realGlide)
        diskTC2.reloadFromStorage(baseDirectory: tmpDir)
        XCTAssertEqual(diskTC2.snapshot().offX[Int(Character("g").asciiValue! - 97)], 0.095, accuracy: 0.003)
    }
}
