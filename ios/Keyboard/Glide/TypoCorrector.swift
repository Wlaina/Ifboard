/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard iOS: 邻键容错纠错（小鹤双拼 / 雾凇全拼；二维高斯空间模型 + 词频先验 + 用户触摸习惯自适应），
 * 逐条移植自安卓 `TypoCorrector.kt`，持久化格式与安卓 `_touch_model/touch_model.json` 完全一致。
 */
import Foundation

public final class TypoCorrector {
    public static let shared = TypoCorrector()

    public struct Tap: Equatable {
        public let ch: Character
        public let gx: Float
        public let gy: Float
        /// 手指实际按到的字母；和 `ch` 不同说明是盲打纠正猜的
        public let hit: Character
        /// 按键时间戳（毫秒，单调时钟或 0 表示未记录）；用于识别快打双拇指打反与误连击
        public let timestampMs: Int64

        public init(ch: Character, gx: Float, gy: Float, hit: Character? = nil, timestampMs: Int64 = 0) {
            self.ch = ch
            self.hit = hit ?? ch
            self.gx = gx
            self.gy = gy
            self.timestampMs = timestampMs
        }
    }

    /// 26 键快打纠错调优参数（兼容并增强既有空间模型，可由设置开关切换默认/保守档）
    public struct FastTypingTuning: Equatable {
        public var enabled: Bool
        /// 相邻两键间隔 <= 该毫秒数视为双拇指快速交替打反，降低换位惩罚
        public var fastSwapWindowMs: Int64
        public var fastSwapCost: Float
        /// 同键间隔 <= 该毫秒数视为快速误连击，降低删重惩罚
        public var fastDoubleTapWindowMs: Int64
        public var fastDoubleCost: Float
        /// 小鹤双拼奇数键误连击挽救（仅当前缀已出现非法音节时触发，不打扰正常多字输入）
        public var enableFlypyDoubleTapRescue: Bool
        /// 全拼 3 键短词非法音节换位/去重挽救（如 `hoa` → `hao`、`nni` → `ni`）
        public var enablePinyinShortEdit: Bool
        /// 全拼 >= 4 键重击去重挽救（仅当原串非词典词时尝试，如 `nihaao` → `nihao`）
        public var enablePinyinDoubleTapRescue: Bool

        public init(
            enabled: Bool = true,
            fastSwapWindowMs: Int64 = 120,
            fastSwapCost: Float = 3.2,
            fastDoubleTapWindowMs: Int64 = 140,
            fastDoubleCost: Float = 2.6,
            enableFlypyDoubleTapRescue: Bool = true,
            enablePinyinShortEdit: Bool = true,
            enablePinyinDoubleTapRescue: Bool = true
        ) {
            self.enabled = enabled
            self.fastSwapWindowMs = fastSwapWindowMs
            self.fastSwapCost = fastSwapCost
            self.fastDoubleTapWindowMs = fastDoubleTapWindowMs
            self.fastDoubleCost = fastDoubleCost
            self.enableFlypyDoubleTapRescue = enableFlypyDoubleTapRescue
            self.enablePinyinShortEdit = enablePinyinShortEdit
            self.enablePinyinDoubleTapRescue = enablePinyinDoubleTapRescue
        }

        public static let `default` = FastTypingTuning()
        public static let conservative = FastTypingTuning(enabled: false)
    }

    public struct Suggestion: Equatable {
        public let word: String
        public let code: String
        public let promotePrimary: Bool
        public let score: Float

        public init(word: String, code: String, promotePrimary: Bool, score: Float) {
            self.word = word
            self.code = code
            self.promotePrimary = promotePrimary
            self.score = score
        }
    }

    public struct TouchModelSnapshot: Equatable {
        public let samples: Int
        public let offX: [Float]
        public let offY: [Float]

        public init(samples: Int, offX: [Float], offY: [Float]) {
            self.samples = samples
            self.offX = offX
            self.offY = offY
        }

        /// 平均每键偏移幅度（单位：键宽/键高占比）
        public var averageOffsetRatio: Float {
            var sum: Float = 0
            for i in 0..<min(26, min(offX.count, offY.count)) {
                sum += sqrt(offX[i] * offX[i] + offY[i] * offY[i])
            }
            return sum / 26.0
        }
    }

    /// 与安卓 `_touch_model/touch_model.json` 逐字段一致的持久化与同步载荷
    public struct SyncPayload: Equatable {
        public let version: Int
        public let updatedAt: Int64
        public let resetAt: Int64
        public let samples: Int
        public let offX: [Float]
        public let offY: [Float]

        public init(version: Int, updatedAt: Int64, resetAt: Int64, samples: Int, offX: [Float], offY: [Float]) {
            self.version = version
            self.updatedAt = updatedAt
            self.resetAt = resetAt
            self.samples = samples
            self.offX = offX
            self.offY = offY
        }
    }

    public enum SyncMergeOutcome: Equatable {
        case noChange
        case updatedLocal
        case pushLocal
    }

    public struct PureMergeResult: Equatable {
        public let outcome: SyncMergeOutcome
        public let merged: SyncPayload
        public let pushNeeded: Bool

        public init(outcome: SyncMergeOutcome, merged: SyncPayload, pushNeeded: Bool) {
            self.outcome = outcome
            self.merged = merged
            self.pushNeeded = pushNeeded
        }
    }

    // MARK: - 空间模型常量（与安卓 TypoCorrector.kt 逐项一致）

    public static let sigmaX: Float = 0.30
    public static let sigmaY: Float = 0.27
    /// 原串里有猜出来的字母时，整词要比原串可能多少才顶到首位
    private static let guessedMinRatio: Float = 0
    private static let maxTapDrop: Float = 4.0
    public static let freqWeight: Float = 0.55
    private static let maxPairsPerSyllable = 8
    private static let flypyBeam = 400
    private static let pinyinBeam = 300

    public var sentencePrior: Float = 9.0
    public var insertMaxDrop: Float = 4.5
    public var insertMinRatio: Float = -0.5
    public var promoteMaxDrop: Float = 2.5
    public var promoteMinRatio: Float = 2.0

    /// 打反、漏打、多打各扣多少（对数似然）；同一个键连着多出一下更常见，扣得少
    private static let swapCost: Float = 4.5
    private static let missCost: Float = 6.5
    private static let extraCost: Float = 6.0
    private static let doubleCost: Float = 3.5

    public static let learnRate: Float = 0.06
    public static let maxOffset: Float = 0.32
    public static let maxTaps = 16

    public static let touchModelDirName = "_touch_model"
    public static let touchModelFileName = "touch_model.json"
    private static let declinedFileName = "declined.txt"
    private static let maxDeclined = 200

    // 标准 QWERTY 默认中心点（未拿到动态 Geometry 时兜底）
    private static let defaultGrid: ([Float], [Float]) = {
        var gx = [Float](repeating: 0, count: 26)
        var gy = [Float](repeating: 0, count: 26)
        let rows: [(String, Float, Float)] = [
            ("qwertyuiop", 0.5, 0.5),
            ("asdfghjkl", 1.0, 1.5),
            ("zxcvbnm", 2.0, 2.5),
        ]
        for (letters, startX, rowY) in rows {
            for (idx, ch) in letters.enumerated() {
                if let ascii = ch.asciiValue, ascii >= 97 && ascii <= 122 {
                    let i = Int(ascii - 97)
                    gx[i] = startX + Float(idx)
                    gy[i] = rowY
                }
            }
        }
        return (gx, gy)
    }()

    private let lock = NSLock()
    /// 反查表、音节前缀这两份只读缓存单独一把锁：后台第一次建反查表（几十毫秒）时，主线程按键用的 `lock` 不受牵连。
    /// 加锁顺序固定为 lock → cacheLock，反过来不允许
    private let cacheLock = NSLock()
    private let ioQueue = DispatchQueue(label: "io.github.wlaina.ifboard.touchmodel.io", qos: .utility)

    public let glide: GlideTyping
    /// 点打出来并上屏的词，也告诉滑行那边
    public var learner: GlideLearner = .shared

    private var _mode: GlideTyping.Mode = .flypy
    private var _fastTypingTuning: FastTypingTuning = .default
    private var offX = [Float](repeating: 0, count: 26)
    private var offY = [Float](repeating: 0, count: 26)
    private var learnedTotal: Int = 0
    private var updatedAt: Int64 = 0
    private var resetAt: Int64 = 0
    private var taps: [Tap] = []
    private var lastGeometry: GlideTyping.Geometry?
    private var storageFileURL: URL?
    private var hasLoadedFromDisk = false
    /// 刚才自动顶到首位的纠正：打的什么 → 改成了什么
    private var promoted: (typed: String, suggestion: Suggestion)?
    /// 顶上去却没被要的纠正；再遇到就只放在第二位，不再抢首位
    private var declined: [String] = []

    // 反查词典缓存（用于 Rime 候选选中时反查真实编码）与全拼音节前缀缓存
    private var reverseDictId: ObjectIdentifier?
    private var reverseDictMap: [String: [String]] = [:]
    private var prefixSyllablesCount: Int = -1
    private var syllablePrefixes: Set<String> = []

    public init(glide: GlideTyping = .shared) {
        self.glide = glide
        self.taps.reserveCapacity(Self.maxTaps)
    }

    public var mode: GlideTyping.Mode {
        lock.lock()
        defer { lock.unlock() }
        return _mode
    }

    public var fastTypingTuning: FastTypingTuning {
        get {
            lock.lock()
            defer { lock.unlock() }
            return _fastTypingTuning
        }
        set {
            lock.lock()
            _fastTypingTuning = newValue
            lock.unlock()
        }
    }

    /// 供键盘主线程记录按键节律的单调毫秒时间戳
    public static func monotonicTimeMillis() -> Int64 {
        Int64(ProcessInfo.processInfo.systemUptime * 1000.0)
    }

    /// 当前是否有未消费的触点记录（供主线程 O(1) 判断是否需要派发后台纠错）
    public var hasPendingTaps: Bool {
        lock.lock()
        let v = !taps.isEmpty
        lock.unlock()
        return v
    }

    /// 指向 `_touch_model/touch_model.json` 的本地文件位置并按需加载（同步版，供主 App 设置页或测试使用）
    public func configureStorage(baseDirectory: URL) {
        let fileURL = baseDirectory
            .appendingPathComponent(Self.touchModelDirName, isDirectory: true)
            .appendingPathComponent(Self.touchModelFileName)
        lock.lock()
        let changed = (storageFileURL != fileURL)
        storageFileURL = fileURL
        if changed {
            hasLoadedFromDisk = false
        }
        ensureLoadedLocked()
        lock.unlock()
    }

    /// 异步配置并从磁盘加载 `_touch_model/touch_model.json`（避免键盘扩展在主线程做同步文件读取）
    public func configureStorageAsync(baseDirectory: URL) {
        let fileURL = baseDirectory
            .appendingPathComponent(Self.touchModelDirName, isDirectory: true)
            .appendingPathComponent(Self.touchModelFileName)
        lock.lock()
        let needsLoad = (storageFileURL != fileURL) || !hasLoadedFromDisk
        storageFileURL = fileURL
        if !needsLoad {
            lock.unlock()
            return
        }
        hasLoadedFromDisk = true
        lock.unlock()

        ioQueue.async { [weak self] in
            guard let self else { return }
            let savedDeclined = Self.readDeclined(besides: fileURL)
            self.lock.lock()
            if self.storageFileURL == fileURL && self.declined.isEmpty { self.declined = savedDeclined }
            self.lock.unlock()
            guard let text = try? String(contentsOf: fileURL, encoding: .utf8),
                  let parsed = Self.parsePayload(text) else {
                return
            }
            self.lock.lock()
            // 仅当当前尚未被本次会话的新学习或重置覆盖时应用磁盘快照
            if self.storageFileURL == fileURL && self.learnedTotal == 0 && self.updatedAt == 0 && self.resetAt == 0 {
                self.offX = parsed.offX
                self.offY = parsed.offY
                self.learnedTotal = parsed.samples
                self.updatedAt = parsed.updatedAt
                self.resetAt = parsed.resetAt
            }
            self.lock.unlock()
        }
    }

    /// 重新从本地 `touch_model.json` 读取（供主 App 展示最新学习状态）
    public func reloadFromStorage(baseDirectory: URL) {
        let fileURL = baseDirectory
            .appendingPathComponent(Self.touchModelDirName, isDirectory: true)
            .appendingPathComponent(Self.touchModelFileName)
        lock.lock()
        storageFileURL = fileURL
        hasLoadedFromDisk = false
        ensureLoadedLocked()
        lock.unlock()
    }

    public func prepare(mode: GlideTyping.Mode, sharedDataDir: URL, storageBaseDir: URL? = nil) {
        if let storageBaseDir {
            configureStorageAsync(baseDirectory: storageBaseDir)
        }
        lock.lock()
        if _mode != mode {
            taps.removeAll(keepingCapacity: true)
            _mode = mode
        }
        lock.unlock()
        glide.prepare(mode: mode, sharedDataDir: sharedDataDir)
    }

    /// 测试或无磁盘模式切换方案
    public func setMode(_ mode: GlideTyping.Mode) {
        lock.lock()
        _mode = mode
        taps.removeAll(keepingCapacity: true)
        lock.unlock()
    }

    public func snapshot() -> TouchModelSnapshot {
        lock.lock()
        ensureLoadedLocked()
        let snap = TouchModelSnapshot(samples: learnedTotal, offX: offX, offY: offY)
        lock.unlock()
        return snap
    }

    /// 清空已学到的触摸习惯（内存与本机 `_touch_model/touch_model.json`）
    public func resetTouchModel(nowMs: Int64? = nil) {
        let now = nowMs ?? Self.currentTimeMillis()
        lock.lock()
        for i in 0..<26 {
            offX[i] = 0
            offY[i] = 0
        }
        learnedTotal = 0
        updatedAt = now
        resetAt = now
        declined.removeAll()
        let payload = currentPayloadLocked()
        let url = storageFileURL
        lock.unlock()
        persistDeclined([], besides: url)
        persistAsync(payload: payload, to: url)
    }

    public func resetOffsetsForTest() {
        lock.lock()
        for i in 0..<26 {
            offX[i] = 0
            offY[i] = 0
        }
        learnedTotal = 0
        updatedAt = 0
        resetAt = 0
        lock.unlock()
    }

    public func dumpOffsets() -> String {
        lock.lock()
        let x = offX
        let y = offY
        lock.unlock()
        return Self.formatOffsets(offX: x, offY: y)
    }

    public func typedString() -> String {
        lock.lock()
        let s = String(taps.map { $0.ch })
        lock.unlock()
        return s
    }

    /// 像素坐标下的落点似然，含学到的个人偏移；给按下瞬间的选键用
    func tapScore(x: Float, y: Float, key k: Int, geometry g: GlideTyping.Geometry) -> Float {
        lock.lock()
        let ox = offX[k], oy = offY[k]
        lock.unlock()
        let dx = ((x - g.cx[k]) / g.keyW - ox) / Self.sigmaX
        let dy = ((y - g.cy[k]) / g.keyH - oy) / Self.sigmaY
        return -0.5 * (dx * dx + dy * dy)
    }

    // MARK: - 触点记录与回删信号

    public func recordTap(
        ch: Character,
        rawX: Float,
        rawY: Float,
        geometry g: GlideTyping.Geometry?,
        hit: Character? = nil,
        timestampMs: Int64 = 0
    ) {
        guard let lower = ch.lowercased().first,
              let ascii = lower.asciiValue, ascii >= 97 && ascii <= 122 else {
            return
        }
        lock.lock()
        defer { lock.unlock() }
        if let g, g.keyW > 0, g.keyH > 0 {
            lastGeometry = g
        }
        let geom = g ?? lastGeometry
        if taps.count >= Self.maxTaps {
            taps.removeFirst()
        }
        let ki = Int(ascii - 97)
        let gx: Float
        let gy: Float
        if let geom, geom.keyW > 0, geom.keyH > 0, !rawX.isNaN, !rawY.isNaN {
            gx = rawX / geom.keyW
            gy = rawY / geom.keyH
        } else {
            let (cx, cy) = Self.center(ki, geometry: geom)
            gx = cx + offX[ki]
            gy = cy + offY[ki]
        }
        taps.append(Tap(ch: lower, gx: gx, gy: gy, hit: hit, timestampMs: timestampMs))
    }

    /// 退格信号：移除最后一个触点，保持与当前 Rime 组字对齐
    public func popLast() {
        lock.lock()
        if !taps.isEmpty {
            taps.removeLast()
        }
        lock.unlock()
    }

    public func clear() {
        lock.lock()
        taps.removeAll(keepingCapacity: true)
        lock.unlock()
    }

    /// 内存紧张时丢掉反查表（五万多条，几 MB），下次选词时再建
    public func releaseCaches() {
        cacheLock.lock()
        reverseDictId = nil
        reverseDictMap = [:]
        cacheLock.unlock()
    }

    // MARK: - 确认上屏学习（在线 EMA + 限幅防漂移）

    /// 异步版选词学习：在主线程仅做 O(1) 触点快照与截断（保证紧邻的下一键立即对齐），
    /// 将反查词典建表与 EMA 更新全部移至 `ioQueue`，避免首次选词阻塞主线程 10~30ms。
    public func onEngineCandidateSelectedAsync(word: String) {
        guard !word.isEmpty else { return }
        lock.lock()
        guard !taps.isEmpty else {
            lock.unlock()
            return
        }
        let snapshotTaps = taps
        let snapshotMode = _mode
        let snapshotGeom = lastGeometry
        if snapshotMode == .pinyin || word.count * 2 == taps.count {
            rememberDeclinedLocked(typed: typedNowLocked(), word: word)
        }
        if snapshotMode == .pinyin {
            taps.removeAll(keepingCapacity: true)
        } else {
            let drop = word.count * 2
            if drop >= taps.count {
                taps.removeAll(keepingCapacity: true)
            } else {
                taps.removeFirst(drop)
            }
        }
        lock.unlock()

        ioQueue.async { [weak self] in
            guard let self else { return }
            var payloadToPersist: (SyncPayload, URL?)? = nil
            // 第一次反查要把五万多条建成反查表（几十毫秒）：先在锁外建好，下面持锁时只是查表
            if let dict = self.glide.dict(for: snapshotMode == .pinyin ? .pinyin : .flypy) {
                _ = self.reverseMapLocked(dict)
            }
            self.lock.lock()
            let codeToLearn: String?
            if snapshotMode == .pinyin {
                let dict = self.glide.dict(for: .pinyin)
                let matched = self.findBestMatchingCodeLocked(
                    word: word,
                    len: snapshotTaps.count,
                    dict: dict,
                    customTaps: snapshotTaps,
                    geom: snapshotGeom
                )
                let typed = String(snapshotTaps.map { $0.ch })
                if let matched {
                    codeToLearn = matched
                } else if self.pinyinSyllableCountLocked(typed) == word.count {
                    codeToLearn = typed
                } else {
                    codeToLearn = nil
                }
            } else {
                let drop = word.count * 2
                if drop <= snapshotTaps.count {
                    let dict = self.glide.dict(for: .flypy)
                    let matched = self.findBestMatchingCodeLocked(
                        word: word,
                        len: drop,
                        dict: dict,
                        customTaps: snapshotTaps,
                        geom: snapshotGeom
                    )
                    codeToLearn = matched ?? self.validFlypyPrefixLocked(taps: snapshotTaps, len: drop)
                } else {
                    codeToLearn = nil
                }
            }
            if let codeToLearn {
                payloadToPersist = self.learnLocked(code: codeToLearn, customTaps: snapshotTaps, geom: snapshotGeom)
            }
            self.lock.unlock()
            if let codeToLearn { self.learner.onTyped(mode: snapshotMode, code: codeToLearn, word: word) }
            if let (payload, url) = payloadToPersist {
                self.persistAsync(payload: payload, to: url)
            }
        }
    }

    /// 选中了 Rime 原生候选：优先反查词典真实编码以兼容 Rime 自带纠错，再退回合法音节直学
    public func onEngineCandidateSelected(word: String) {
        var payloadToPersist: (SyncPayload, URL?)? = nil
        var typedCode: String?
        lock.lock()
        let mode = _mode
        if !word.isEmpty && !taps.isEmpty {
            if _mode == .pinyin || word.count * 2 == taps.count {
                rememberDeclinedLocked(typed: typedNowLocked(), word: word)
            }
            if _mode == .pinyin {
                let dict = glide.dict(for: .pinyin)
                let matched = findBestMatchingCodeLocked(word: word, len: taps.count, dict: dict)
                let typed = typedNowLocked()
                let codeToLearn: String?
                if let matched {
                    codeToLearn = matched
                } else if pinyinSyllableCountLocked(typed) == word.count {
                    codeToLearn = typed
                } else {
                    codeToLearn = nil
                }
                if let codeToLearn {
                    payloadToPersist = learnLocked(code: codeToLearn)
                }
                typedCode = codeToLearn
                taps.removeAll(keepingCapacity: true)
            } else {
                let drop = word.count * 2
                if drop <= taps.count {
                    let dict = glide.dict(for: .flypy)
                    let matched = findBestMatchingCodeLocked(word: word, len: drop, dict: dict)
                    let codeToLearn = matched ?? typedPrefixIfValidFlypyLocked(len: drop)
                    if let codeToLearn {
                        payloadToPersist = learnLocked(code: codeToLearn)
                    }
                    typedCode = codeToLearn
                }
                if drop >= taps.count {
                    taps.removeAll(keepingCapacity: true)
                } else {
                    taps.removeFirst(drop)
                }
            }
        }
        lock.unlock()
        if let typedCode { learner.onTyped(mode: mode, code: typedCode, word: word) }
        if let (payload, url) = payloadToPersist {
            persistAsync(payload: payload, to: url)
        }
    }

    /// 选中了纠错词条：按纠正后的编码学习（最高价值样本）
    public func onCorrectionSelected(code: String) {
        var payloadToPersist: (SyncPayload, URL?)? = nil
        lock.lock()
        if code.count == taps.count {
            payloadToPersist = learnLocked(code: code)
        }
        let key = Self.declinedKey(_mode, typedNowLocked(), code)
        if declined.contains(key) {
            declined.removeAll { $0 == key }
            persistDeclined(declined, besides: storageFileURL)
        }
        promoted = nil
        let mode = _mode
        taps.removeAll(keepingCapacity: true)
        lock.unlock()
        if !code.isEmpty, let dict = glide.dict(for: mode), let i = dict.codeToIdx?[code] {
            learner.onTyped(mode: mode, code: code, word: dict.outputs[i])
        }
        if let (payload, url) = payloadToPersist {
            persistAsync(payload: payload, to: url)
        }
    }

    /// 空格直接上屏 Rime 首选前调用
    public func onLiteralCommitted() {
        var payloadToPersist: (SyncPayload, URL?)? = nil
        lock.lock()
        if _mode == .pinyin {
            let typed = typedNowLocked()
            if taps.count >= 2 && pinyinSyllableCountLocked(typed) > 0 {
                payloadToPersist = learnLocked(code: typed)
            }
            taps.removeAll(keepingCapacity: true)
        } else {
            if taps.count >= 2 && taps.count <= Self.maxTaps && taps.count % 2 == 0 && literalAllValidLocked() {
                payloadToPersist = learnLocked(code: typedNowLocked())
            }
            taps.removeAll(keepingCapacity: true)
        }
        lock.unlock()
        if let (payload, url) = payloadToPersist {
            persistAsync(payload: payload, to: url)
        }
    }

    // MARK: - 纠错候选生成（小鹤双拼 + 全拼）

    /// 基于当前按键序列与落点计算邻键纠错建议；`rimeCandidateTexts` 为当前 Rime 候选文本列表
    public func suggest(rimeCandidateTexts: [String], geometry g: GlideTyping.Geometry? = nil) -> [Suggestion] {
        // 锁里只拷一份按键快照（微秒级），束搜索本身不持锁：以前整段搜索持锁 15~40 ms，主线程按键 recordTap 会被卡住
        lock.lock()
        let m = _mode
        let st = SearchState(
            taps: taps,
            geom: g ?? lastGeometry,
            offX: offX,
            offY: offY,
            mode: m,
            declined: declined,
            tuning: _fastTypingTuning
        )
        lock.unlock()
        let list = m == .pinyin
            ? suggestPinyin(st, rimeCandidateTexts: rimeCandidateTexts)
            : suggestFlypy(st, rimeCandidateTexts: rimeCandidateTexts)
        lock.lock()
        if let first = list.first, first.promotePrimary {
            promoted = (typed: st.typed, suggestion: first)
        } else {
            promoted = nil
        }
        lock.unlock()
        return list
    }

    /// 轻量 O(1) 判定：快打按下空格时若后台防抖任务尚未跑完，是否需要同步补算纠错避免漏纠。
    /// 正常无误输入返回 false（零额外延迟）；仅在音节非法、候选不完整、存在盲打猜键或快打重击时返回 true。
    public func shouldRunImmediateCommitCorrection(rimeCandidateTexts: [String]) -> Bool {
        lock.lock()
        let snapTaps = taps
        let m = _mode
        let tuning = _fastTypingTuning
        lock.unlock()

        let n = snapTaps.count
        guard n >= 2 else { return false }
        if snapTaps.contains(where: { $0.hit != $0.ch }) { return true }

        let typed = String(snapTaps.map { $0.ch })
        let topText = rimeCandidateTexts.first ?? ""

        if m == .flypy {
            guard let dict = glide.dict(for: .flypy),
                  let validSyl = dict.validSyllables else {
                return false
            }
            if tuning.enabled && tuning.enableFlypyDoubleTapRescue && (n == 5 || n == 7 || n == 9) {
                let bytes = Array(typed.utf8)
                let pairCount = (n - 1) / 2
                let hasBrokenPrefix = (0..<pairCount).contains {
                    !validSyl.contains(String(decoding: bytes[(2 * $0)..<(2 * $0 + 2)], as: UTF8.self))
                }
                if hasBrokenPrefix && (0..<(n - 1)).contains(where: { bytes[$0] == bytes[$0 + 1] }) {
                    return true
                }
                return false
            }
            guard n == 2 || n == 4 || n == 6 || n == 8 else { return false }
            let bytes = Array(typed.utf8)
            for k in 0..<(n / 2) {
                let syl = String(decoding: bytes[(2 * k)..<(2 * k + 2)], as: UTF8.self)
                if !validSyl.contains(syl) { return true }
            }
            if n >= 4 && (rimeCandidateTexts.isEmpty || Self.cjkCount(topText) < n / 2) {
                return true
            }
            return false
        } else {
            guard let dict = glide.dict(for: .pinyin),
                  let codeToIdx = dict.codeToIdx,
                  n <= 14 else {
                return false
            }
            let complete = pinyinSyllableCount(typed)
            if complete < 0 {
                return pinyinSyllableCount(typed, allowPartialLast: true) < 0
            }
            if complete == 1 { return false }
            if rimeCandidateTexts.isEmpty || Self.cjkCount(topText) < complete {
                return true
            }
            if tuning.enabled && tuning.enablePinyinDoubleTapRescue && n >= 4 && codeToIdx[typed] == nil {
                let bytes = Array(typed.utf8)
                if (0..<(n - 1)).contains(where: { bytes[$0] == bytes[$0 + 1] }) {
                    return true
                }
            }
            return false
        }
    }

    /// 推荐后台纠错防抖时间（毫秒）：音节已错或候选不完整时缩至 15ms 快速出纠错，正常连打保持 45ms 省电防抖
    public func recommendedDebounceMs(rimeCandidateTexts: [String]) -> Int {
        shouldRunImmediateCommitCorrection(rimeCandidateTexts: rimeCandidateTexts) ? 15 : 45
    }

    // MARK: - 用户否掉的纠正

    private static func declinedKey(_ mode: GlideTyping.Mode, _ typed: String, _ code: String) -> String {
        "\(mode.rawValue):\(typed)>\(code)"
    }

    private func rememberDeclinedLocked(typed: String, word: String) {
        guard let p = promoted else { return }
        promoted = nil
        guard p.typed == typed, p.suggestion.word != word else { return }
        let key = Self.declinedKey(_mode, typed, p.suggestion.code)
        declined.removeAll { $0 == key }
        declined.append(key)
        if declined.count > Self.maxDeclined { declined.removeFirst(declined.count - Self.maxDeclined) }
        persistDeclined(declined, besides: storageFileURL)
    }

    private func persistDeclined(_ list: [String], besides url: URL?) {
        guard let dir = url?.deletingLastPathComponent() else { return }
        ioQueue.async {
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try? Data(list.joined(separator: "\n").utf8).write(to: dir.appendingPathComponent(Self.declinedFileName), options: .atomic)
        }
    }

    private static func readDeclined(besides url: URL) -> [String] {
        let file = url.deletingLastPathComponent().appendingPathComponent(declinedFileName)
        return ((try? String(contentsOf: file, encoding: .utf8)) ?? "").split(separator: "\n").map(String.init)
    }

    private struct SearchState {
        let taps: [Tap]
        let geom: GlideTyping.Geometry?
        let offX: [Float]
        let offY: [Float]
        let mode: GlideTyping.Mode
        let declined: [String]
        let tuning: FastTypingTuning
        var typed: String { String(taps.map { $0.ch }) }
        /// 有字母是猜的时，手指实际按到的那一串；没有猜过是 nil
        var hitCode: String? { taps.contains { $0.hit != $0.ch } ? String(taps.map { $0.hit }) : nil }
    }

    /// 全拼串切分音节数；切不开返回 -1；`allowPartialLast` 时末段为合法音节真前缀返回 0
    public func pinyinSyllableCount(_ code: String, allowPartialLast: Bool = false) -> Int {
        lock.lock()
        defer { lock.unlock() }
        return pinyinSyllableCountLocked(code, allowPartialLast: allowPartialLast)
    }

    // MARK: - 持久化与同步格式（严格一致于安卓 `_touch_model/touch_model.json`）

    public static func serializePayload(_ p: SyncPayload) -> String {
        let offsets = formatOffsets(offX: p.offX, offY: p.offY)
        return "{\"version\":\(p.version),\"updatedAt\":\(p.updatedAt),\"resetAt\":\(p.resetAt),\"samples\":\(p.samples),\"offsets\":\"\(offsets)\"}"
    }

    public static func parsePayload(_ json: String) -> SyncPayload? {
        guard let data = json.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            return nil
        }
        let version = intFromAny(obj["version"]) ?? 1
        let uAt = int64FromAny(obj["updatedAt"]) ?? 0
        let rAt = int64FromAny(obj["resetAt"]) ?? 0
        let samples = max(0, intFromAny(obj["samples"]) ?? 0)
        let rawOffsets = (obj["offsets"] as? String) ?? ""
        var x = [Float](repeating: 0, count: 26)
        var y = [Float](repeating: 0, count: 26)
        let parts = rawOffsets.split(separator: ",", omittingEmptySubsequences: false)
        if parts.count == 52 {
            for i in 0..<26 {
                x[i] = clampOffset(Float(parts[i]) ?? 0)
                y[i] = clampOffset(Float(parts[26 + i]) ?? 0)
            }
        }
        return SyncPayload(version: version, updatedAt: uAt, resetAt: rAt, samples: samples, offX: x, offY: y)
    }

    /// 6 条规则与安卓 `TypoCorrector.mergePayloads` 逐条一致，供后续接入词库同步直接调用
    public static func mergePayloads(
        local: SyncPayload,
        remote: SyncPayload,
        lastSyncedRemoteAt: Int64,
        nowMs: Int64? = nil
    ) -> PureMergeResult {
        // 1. 本机在远端更新之后主动执行过重置，保留重置并通知上传清空云端
        if local.resetAt > remote.updatedAt && local.samples == 0 {
            return PureMergeResult(outcome: .pushLocal, merged: local, pushNeeded: true)
        }
        // 2. 远端在本地更新之后主动执行过重置，同步清空本机
        if remote.resetAt > local.updatedAt && remote.samples == 0 {
            return PureMergeResult(outcome: .updatedLocal, merged: remote, pushNeeded: false)
        }
        // 3. 一方为空、另一方有样本：无损继承非空一方
        if local.samples == 0 && remote.samples > 0 {
            return PureMergeResult(outcome: .updatedLocal, merged: remote, pushNeeded: false)
        }
        if local.samples > 0 && remote.samples == 0 {
            return PureMergeResult(outcome: .pushLocal, merged: local, pushNeeded: true)
        }
        if local.samples == 0 && remote.samples == 0 {
            return PureMergeResult(outcome: .noChange, merged: local, pushNeeded: false)
        }
        // 4. 远端自上次同步后未变化
        if remote.updatedAt <= lastSyncedRemoteAt {
            let needPush = local.updatedAt > remote.updatedAt || local.samples > remote.samples
            return PureMergeResult(
                outcome: needPush ? .pushLocal : .noChange,
                merged: local,
                pushNeeded: needPush
            )
        }
        // 5. 本地没有自上次同步以来新增学习（远端单向更新）
        if local.updatedAt <= lastSyncedRemoteAt {
            return PureMergeResult(outcome: .updatedLocal, merged: remote, pushNeeded: false)
        }
        // 6. 两端各自独立学习：按样本比重加权融合（clamp 0.2..0.8）
        let total = Float(max(local.samples + remote.samples, 1))
        let wRemote = min(0.8, max(0.2, Float(remote.samples) / total))
        let wLocal = 1.0 - wRemote
        var mx = [Float](repeating: 0, count: 26)
        var my = [Float](repeating: 0, count: 26)
        for i in 0..<26 {
            mx[i] = clampOffset(local.offX[i] * wLocal + remote.offX[i] * wRemote)
            my[i] = clampOffset(local.offY[i] * wLocal + remote.offY[i] * wRemote)
        }
        let merged = SyncPayload(
            version: 1,
            updatedAt: max(max(local.updatedAt, remote.updatedAt), nowMs ?? currentTimeMillis()),
            resetAt: max(local.resetAt, remote.resetAt),
            samples: max(local.samples, remote.samples),
            offX: mx,
            offY: my
        )
        return PureMergeResult(outcome: .updatedLocal, merged: merged, pushNeeded: true)
    }

    public func exportSyncJson() -> String {
        lock.lock()
        ensureLoadedLocked()
        let p = currentPayloadLocked()
        lock.unlock()
        return Self.serializePayload(p)
    }

    /// 与远端 `_touch_model/touch_model.json` 执行三方合并并落盘（对齐安卓 `TypoCorrector.mergeFromSyncJson`）：
    /// - 若合并结果更新了本地模型，立即更新内存并持久化到 `touch_model.json`；
    /// - 返回 `(outcome, toPushJson, syncedRemoteAt)` 供 `RimeDictSyncManager` 上传并记录已同步时间戳。
    public func mergeFromSyncJson(
        _ remoteJson: String,
        lastSyncedRemoteAt: Int64,
        nowMs: Int64? = nil
    ) -> (outcome: SyncMergeOutcome, toPushJson: String?, syncedRemoteAt: Int64?) {
        guard let remote = Self.parsePayload(remoteJson) else {
            return (.noChange, nil, nil)
        }
        lock.lock()
        ensureLoadedLocked()
        let local = currentPayloadLocked()
        let res = Self.mergePayloads(
            local: local,
            remote: remote,
            lastSyncedRemoteAt: lastSyncedRemoteAt,
            nowMs: nowMs
        )
        var persistPayload: SyncPayload?
        var persistURL: URL?
        if res.outcome == .updatedLocal {
            offX = res.merged.offX
            offY = res.merged.offY
            learnedTotal = res.merged.samples
            updatedAt = res.merged.updatedAt
            resetAt = res.merged.resetAt
            persistPayload = res.merged
            persistURL = storageFileURL
        }
        lock.unlock()

        if let payload = persistPayload, let url = persistURL {
            let json = Self.serializePayload(payload)
            let dir = url.deletingLastPathComponent()
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try? Data(json.utf8).write(to: url, options: .atomic)
        }

        let toPush = res.pushNeeded ? Self.serializePayload(res.merged) : nil
        let nextRemoteTs: Int64
        if res.pushNeeded {
            nextRemoteTs = res.merged.updatedAt
        } else if res.outcome == .updatedLocal {
            nextRemoteTs = remote.updatedAt
        } else {
            nextRemoteTs = max(lastSyncedRemoteAt, remote.updatedAt)
        }
        return (res.outcome, toPush, nextRemoteTs)
    }

    // MARK: - 内部实现

    private func ensureLoadedLocked() {
        guard !hasLoadedFromDisk else { return }
        hasLoadedFromDisk = true
        if let url = storageFileURL { declined = Self.readDeclined(besides: url) }
        guard let url = storageFileURL,
              let text = try? String(contentsOf: url, encoding: .utf8),
              let parsed = Self.parsePayload(text) else {
            return
        }
        offX = parsed.offX
        offY = parsed.offY
        learnedTotal = parsed.samples
        updatedAt = parsed.updatedAt
        resetAt = parsed.resetAt
    }

    private func currentPayloadLocked() -> SyncPayload {
        SyncPayload(
            version: 1,
            updatedAt: updatedAt,
            resetAt: resetAt,
            samples: learnedTotal,
            offX: offX,
            offY: offY
        )
    }

    private func persistAsync(payload: SyncPayload, to url: URL?) {
        guard let url else { return }
        let json = Self.serializePayload(payload)
        ioQueue.async {
            let dir = url.deletingLastPathComponent()
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try? Data(json.utf8).write(to: url, options: .atomic)
        }
    }

    private func typedNowLocked() -> String {
        String(taps.map { $0.ch })
    }

    private func typedPrefixIfValidFlypyLocked(len: Int) -> String? {
        validFlypyPrefixLocked(taps: taps, len: len)
    }

    private func validFlypyPrefixLocked(taps sourceTaps: [Tap], len: Int) -> String? {
        guard len > 0, len <= sourceTaps.count, len % 2 == 0,
              let valid = glide.dict(for: .flypy)?.validSyllables else {
            return nil
        }
        var out = ""
        out.reserveCapacity(len)
        for k in 0..<(len / 2) {
            let syl = "\(sourceTaps[2 * k].ch)\(sourceTaps[2 * k + 1].ch)"
            if !valid.contains(syl) { return nil }
            out.append(syl)
        }
        return out
    }

    private func reverseMapLocked(_ dict: GlideTyping.Dict) -> [String: [String]] {
        cacheLock.lock()
        defer { cacheLock.unlock() }
        let id = ObjectIdentifier(dict)
        if reverseDictId == id { return reverseDictMap }
        var map: [String: [String]] = Dictionary(minimumCapacity: dict.outputs.count)
        for i in 0..<dict.outputs.count {
            map[dict.outputs[i], default: []].append(dict.codes[i])
        }
        reverseDictId = id
        reverseDictMap = map
        return map
    }

    private func findBestMatchingCodeLocked(
        word: String,
        len: Int,
        dict: GlideTyping.Dict?,
        customTaps: [Tap]? = nil,
        geom customGeom: GlideTyping.Geometry? = nil
    ) -> String? {
        let sourceTaps = customTaps ?? taps
        guard let dict, len > 0, len <= sourceTaps.count,
              let codes = reverseMapLocked(dict)[word] else {
            return nil
        }
        let geom = customGeom ?? lastGeometry
        var bestCode: String? = nil
        var bestDist2 = Float.greatestFiniteMagnitude
        for c in codes {
            guard c.count == len else { continue }
            let bytes = Array(c.utf8)
            guard bytes.count == len else { continue }
            var sum2: Float = 0
            var valid = true
            for i in 0..<len {
                let b = bytes[i]
                guard b >= 97 && b <= 122 else { valid = false; break }
                let k = Int(b - 97)
                let (cx, cy) = Self.center(k, geometry: geom)
                let dx = sourceTaps[i].gx - cx
                let dy = sourceTaps[i].gy - cy
                if abs(dx) > 1.25 || abs(dy) > 1.25 {
                    valid = false
                    break
                }
                sum2 += dx * dx + dy * dy
            }
            if valid && sum2 < bestDist2 {
                bestDist2 = sum2
                bestCode = c
            }
        }
        return bestCode
    }

    private func pinyinSyllableCountLocked(_ code: String, allowPartialLast: Bool = false) -> Int {
        guard let syl = glide.dict(for: .pinyin)?.validSyllables else { return -1 }
        let bytes = Array(code.utf8)
        let n = bytes.count
        guard n > 0 else { return 0 }
        var best = [Int](repeating: -1, count: n + 1)
        best[0] = 0
        for i in 1...n {
            let maxLen = min(6, i)
            for len in 1...maxLen {
                let j = i - len
                if best[j] >= 0 {
                    let sub = String(decoding: bytes[j..<i], as: UTF8.self)
                    if syl.contains(sub) {
                        let c = best[j] + 1
                        if best[i] < 0 || c < best[i] {
                            best[i] = c
                        }
                    }
                }
            }
        }
        if best[n] >= 0 { return best[n] }
        if !allowPartialLast { return -1 }
        let prefixes = pinyinSyllablePrefixesLocked(syl)
        let lowerBound = max(0, n - 5)
        for j in stride(from: n - 1, through: lowerBound, by: -1) {
            if best[j] >= 0 {
                let sub = String(decoding: bytes[j..<n], as: UTF8.self)
                if prefixes.contains(sub) { return 0 }
            }
        }
        return -1
    }

    private func pinyinSyllablePrefixesLocked(_ syl: Set<String>) -> Set<String> {
        cacheLock.lock()
        defer { cacheLock.unlock() }
        if prefixSyllablesCount == syl.count && !syllablePrefixes.isEmpty {
            return syllablePrefixes
        }
        var out = Set<String>()
        out.reserveCapacity(1024)
        for x in syl {
            let bytes = Array(x.utf8)
            if bytes.count > 1 {
                for k in 1..<bytes.count {
                    out.insert(String(decoding: bytes[0..<k], as: UTF8.self))
                }
            }
        }
        prefixSyllablesCount = syl.count
        syllablePrefixes = out
        return out
    }

    private func literalAllValidLocked() -> Bool {
        guard let valid = glide.dict(for: .flypy)?.validSyllables,
              taps.count % 2 == 0 else {
            return false
        }
        for k in 0..<(taps.count / 2) {
            let syl = "\(taps[2 * k].ch)\(taps[2 * k + 1].ch)"
            if !valid.contains(syl) { return false }
        }
        return true
    }

    private func learnLocked(
        code: String,
        customTaps: [Tap]? = nil,
        geom customGeom: GlideTyping.Geometry? = nil
    ) -> (SyncPayload, URL?)? {
        let sourceTaps = customTaps ?? taps
        let geom = customGeom ?? lastGeometry
        let bytes = Array(code.utf8)
        let limit = min(bytes.count, sourceTaps.count)
        var changed = false
        for i in 0..<limit {
            let b = bytes[i]
            guard b >= 97 && b <= 122 else { continue }
            let k = Int(b - 97)
            let (cx, cy) = Self.center(k, geometry: geom)
            let dx = sourceTaps[i].gx - cx
            let dy = sourceTaps[i].gy - cy
            // 离谱落点不参与学习
            if abs(dx) > 0.9 || abs(dy) > 0.9 { continue }
            offX[k] = Self.clampOffset(offX[k] + Self.learnRate * (dx - offX[k]))
            offY[k] = Self.clampOffset(offY[k] + Self.learnRate * (dy - offY[k]))
            changed = true
        }
        guard changed else { return nil }
        learnedTotal += 1
        updatedAt = Self.currentTimeMillis()
        return (currentPayloadLocked(), storageFileURL)
    }

    private static func center(_ k: Int, geometry g: GlideTyping.Geometry?) -> (Float, Float) {
        if let g, g.present[k], g.keyW > 0, g.keyH > 0 {
            return (g.cx[k] / g.keyW, g.cy[k] / g.keyH)
        }
        return (defaultGrid.0[k], defaultGrid.1[k])
    }

    /// ln P(tap | key)（省略常数项），结合个人每键学习偏移 (offX[k], offY[k]) 实现命中中心修正
    private static func tapLogLik(_ t: Tap, key k: Int, _ st: SearchState) -> Float {
        let (cx, cy) = center(k, geometry: st.geom)
        let dx = (t.gx - cx - st.offX[k]) / sigmaX
        let dy = (t.gy - cy - st.offY[k]) / sigmaY
        return -0.5 * (dx * dx + dy * dy)
    }

    private struct KeyCand {
        let k: Int
        let ll: Float
    }

    private struct Partial {
        let code: String
        let ll: Float
    }

    private static func keyCandidates(_ t: Tap, _ st: SearchState) -> [KeyCand] {
        let g = st.geom
        var all: [KeyCand] = []
        all.reserveCapacity(26)
        var best = -Float.greatestFiniteMagnitude
        for k in 0..<26 {
            if let g, !g.present[k] { continue }
            let ll = tapLogLik(t, key: k, st)
            if ll > best { best = ll }
            all.append(KeyCand(k: k, ll: ll))
        }
        let cutoff = best - maxTapDrop
        return all.filter { $0.ll >= cutoff }.sorted { $0.ll > $1.ll }
    }

    private static func cjkCount(_ text: String) -> Int {
        var cnt = 0
        for s in text.unicodeScalars {
            if s.value >= 0x4E00 && s.value <= 0x9FFF { cnt += 1 }
        }
        return cnt
    }

    private static func effectiveSwapCost(taps: [Tap], index i: Int, tuning: FastTypingTuning) -> Float {
        guard tuning.enabled, i >= 0, i + 1 < taps.count else { return swapCost }
        let t0 = taps[i].timestampMs
        let t1 = taps[i + 1].timestampMs
        if t0 > 0 && t1 >= t0 && (t1 - t0) <= tuning.fastSwapWindowMs {
            return tuning.fastSwapCost
        }
        return swapCost
    }

    private static func effectiveDoubleCost(taps: [Tap], index i: Int, tuning: FastTypingTuning) -> Float {
        guard tuning.enabled, i >= 0, i < taps.count else { return doubleCost }
        if i > 0 && taps[i - 1].ch == taps[i].ch {
            let t0 = taps[i - 1].timestampMs
            let t1 = taps[i].timestampMs
            if t0 > 0 && t1 >= t0 && (t1 - t0) <= tuning.fastDoubleTapWindowMs {
                return tuning.fastDoubleCost
            }
        }
        if i + 1 < taps.count && taps[i + 1].ch == taps[i].ch {
            let t0 = taps[i].timestampMs
            let t1 = taps[i + 1].timestampMs
            if t0 > 0 && t1 >= t0 && (t1 - t0) <= tuning.fastDoubleTapWindowMs {
                return tuning.fastDoubleCost
            }
        }
        return doubleCost
    }

    private func suggestFlypy(_ st: SearchState, rimeCandidateTexts: [String]) -> [Suggestion] {
        let taps = st.taps
        guard let dict = glide.dict(for: .flypy),
              let codeToIdx = dict.codeToIdx,
              let validSyl = dict.validSyllables else {
            return []
        }
        let n = taps.count
        let typed = st.typed
        let typedBytes = Array(typed.utf8)

        // 快打双拼误连击挽救（如 5 键 `wffti` / `wftti` → `wfti` 问题）：
        // 仅当前 `n - 1` 键里已经出现非法音节时才触发，确保正常输入下一字（如 `nihcd`）零误触。
        if st.tuning.enabled && st.tuning.enableFlypyDoubleTapRescue && (n == 5 || n == 7 || n == 9) {
            let pairCount = (n - 1) / 2
            var hasBrokenPrefix = false
            for k in 0..<pairCount {
                let syl = String(decoding: typedBytes[(2 * k)..<(2 * k + 2)], as: UTF8.self)
                if !validSyl.contains(syl) {
                    hasBrokenPrefix = true
                    break
                }
            }
            guard hasBrokenPrefix else { return [] }

            var literalLl: Float = 0
            for i in 0..<n {
                literalLl += Self.tapLogLik(taps[i], key: Int(typedBytes[i] - 97), st)
            }
            var dedupBeam: [String: Float] = [:]
            for i in 0..<(n - 1) where typedBytes[i] == typedBytes[i + 1] {
                var c = typedBytes
                c.remove(at: i)
                let ok = (0..<pairCount).allSatisfy {
                    validSyl.contains(String(decoding: c[(2 * $0)..<(2 * $0 + 2)], as: UTF8.self))
                }
                if ok {
                    let candCode = String(decoding: c, as: UTF8.self)
                    if codeToIdx[candCode] != nil {
                        let cost = Self.effectiveDoubleCost(taps: taps, index: i, tuning: st.tuning)
                        dedupBeam[candCode] = max(dedupBeam[candCode] ?? -.greatestFiniteMagnitude, literalLl - cost)
                    }
                }
            }
            guard !dedupBeam.isEmpty else { return [] }
            let beam = dedupBeam.map { Partial(code: $0.key, ll: $0.value) }
            return decideLocked(
                st,
                rimeCandidateTexts: rimeCandidateTexts,
                promotePrimary: true,
                typed: typed,
                literalLl: literalLl,
                literalFreq: nil,
                beam: beam,
                dict: dict,
                hitCode: st.hitCode
            ) { $0.count == pairCount }
        }

        guard n == 2 || n == 4 || n == 6 || n == 8 else { return [] }

        var hasInvalidSyllable = false
        for k in 0..<(n / 2) {
            let syl = String(decoding: typedBytes[(2 * k)..<(2 * k + 2)], as: UTF8.self)
            if !validSyl.contains(syl) {
                hasInvalidSyllable = true
                break
            }
        }
        // 单字(2 键)仅当音节本身非法时才纠错
        let hitCode = st.hitCode
        if n == 2 && !hasInvalidSyllable && hitCode == nil { return [] }

        let expectedChars = n / 2
        let topText = rimeCandidateTexts.first ?? ""
        let rimeTopIncomplete = rimeCandidateTexts.isEmpty || Self.cjkCount(topText) < expectedChars
        let promotePrimary = hasInvalidSyllable || rimeTopIncomplete

        var literalLl: Float = 0
        for i in 0..<n {
            literalLl += Self.tapLogLik(taps[i], key: Int(typedBytes[i] - 97), st)
        }
        let literalFreq = codeToIdx[typed].map { dict.freq[$0] }

        let cands = (0..<n).map { Self.keyCandidates(taps[$0], st) }
        var beam = [Partial(code: "", ll: 0)]
        for s in 0..<expectedChars {
            var pairs: [Partial] = []
            for a in cands[2 * s] {
                let ca = UnicodeScalar(97 + a.k)!
                for b in cands[2 * s + 1] {
                    let cb = UnicodeScalar(97 + b.k)!
                    let syl = "\(ca)\(cb)"
                    if validSyl.contains(syl) {
                        pairs.append(Partial(code: syl, ll: a.ll + b.ll))
                    }
                }
            }
            pairs.sort { $0.ll > $1.ll }
            let top = pairs.prefix(Self.maxPairsPerSyllable)
            if top.isEmpty {
                beam = []
                break
            }
            var next: [Partial] = []
            next.reserveCapacity(beam.count * top.count)
            for p in beam {
                for q in top {
                    next.append(Partial(code: p.code + q.code, ll: p.ll + q.ll))
                }
            }
            next.sort { $0.ll > $1.ll }
            beam = Array(next.prefix(Self.flypyBeam))
        }
        if hasInvalidSyllable {
            // 相邻两键打反了（ju 打成 uj）：换过来就全是合法音节的才算；快打窗口内降低换位惩罚
            for i in 0..<(n - 1) where typedBytes[i] != typedBytes[i + 1] {
                var c = typedBytes
                c.swapAt(i, i + 1)
                let ok = (0..<expectedChars).allSatisfy { validSyl.contains(String(decoding: c[(2 * $0)..<(2 * $0 + 2)], as: UTF8.self)) }
                if ok {
                    let cost = Self.effectiveSwapCost(taps: taps, index: i, tuning: st.tuning)
                    beam.append(Partial(code: String(decoding: c, as: UTF8.self), ll: literalLl - cost))
                }
            }
        }

        return decideLocked(
            st,
            rimeCandidateTexts: rimeCandidateTexts,
            promotePrimary: promotePrimary,
            typed: typed,
            literalLl: literalLl,
            literalFreq: literalFreq,
            beam: beam,
            dict: dict,
            hitCode: hitCode
        ) { $0.count == expectedChars }
    }

    private func suggestPinyin(_ st: SearchState, rimeCandidateTexts: [String]) -> [Suggestion] {
        let taps = st.taps
        guard let dict = glide.dict(for: .pinyin),
              let codeToIdx = dict.codeToIdx,
              dict.codesAreSorted else {
            return []
        }
        let n = taps.count
        guard n >= 2 && n <= 14 else { return [] }
        let typed = st.typed
        let typedBytes = Array(typed.utf8)

        let complete = pinyinSyllableCountLocked(typed)
        let invalid = complete < 0 && pinyinSyllableCountLocked(typed, allowPartialLast: true) < 0
        // 还在打最后一个音节中途：不打扰
        if complete < 0 && !invalid { return [] }
        // 单个合法音节不纠
        let hitCode = st.hitCode
        if complete == 1 && hitCode == nil { return [] }

        let topText = rimeCandidateTexts.first ?? ""
        let rimeTopIncomplete = rimeCandidateTexts.isEmpty || (complete > 0 && Self.cjkCount(topText) < complete)
        let promotePrimary = invalid || rimeTopIncomplete

        var literalLl: Float = 0
        for i in 0..<n {
            literalLl += Self.tapLogLik(taps[i], key: Int(typedBytes[i] - 97), st)
        }
        let literalFreq = codeToIdx[typed].map { dict.freq[$0] }

        let cands = (0..<n).map { Self.keyCandidates(taps[$0], st) }
        var beam = [Partial(code: "", ll: 0)]
        let sorted = dict.codes
        for i in 0..<n {
            var next: [Partial] = []
            next.reserveCapacity(beam.count * 4)
            for p in beam {
                for kc in cands[i] {
                    let ch = Character(UnicodeScalar(97 + kc.k)!)
                    let code = p.code + String(ch)
                    if Self.hasPrefix(sorted, prefix: code) {
                        next.append(Partial(code: code, ll: p.ll + kc.ll))
                    }
                }
            }
            if next.isEmpty {
                beam = []
                break
            }
            next.sort { $0.ll > $1.ll }
            if next.count > Self.pinyinBeam {
                beam = Array(next.prefix(Self.pinyinBeam))
            } else {
                beam = next
            }
        }
        // 整串切不成拼音：除了按偏，还可能是两个字母打反、漏了一个或多打一个（快打开启时 3 键也允许换位/去重）
        if invalid && (n >= 4 || (st.tuning.enabled && st.tuning.enablePinyinShortEdit && n >= 3)) {
            beam += Self.editedCodes(
                typedBytes,
                taps: taps,
                sorted: sorted,
                literalLl: literalLl,
                tuning: st.tuning,
                allowInsert: n >= 4
            )
        } else if !invalid && st.tuning.enabled && st.tuning.enablePinyinDoubleTapRescue && n >= 4 && literalFreq == nil {
            // 原串虽凑巧能切分（如 `nihaao` → `ni+ha+ao`）但不在词典内：检查同键连击去重
            var dedup: [String: Float] = [:]
            for i in 0..<(n - 1) where typedBytes[i] == typedBytes[i + 1] {
                var c = typedBytes
                c.remove(at: i)
                let code = String(decoding: c, as: UTF8.self)
                if Self.isCode(sorted, code) {
                    let cost = Self.effectiveDoubleCost(taps: taps, index: i, tuning: st.tuning)
                    dedup[code] = max(dedup[code] ?? -.greatestFiniteMagnitude, literalLl - cost)
                }
            }
            for (code, ll) in dedup {
                beam.append(Partial(code: code, ll: ll))
            }
        }

        return decideLocked(
            st,
            rimeCandidateTexts: rimeCandidateTexts,
            promotePrimary: promotePrimary,
            typed: typed,
            literalLl: literalLl,
            literalFreq: literalFreq,
            beam: beam,
            dict: dict,
            hitCode: hitCode
        ) { _ in true }
    }

    /// 恰好改一处（打反 / 漏一个 / 多一个）后仍是词典编码的串
    private static func editedCodes(
        _ typed: [UInt8],
        taps: [Tap],
        sorted: [String],
        literalLl: Float,
        tuning: FastTypingTuning,
        allowInsert: Bool
    ) -> [Partial] {
        func text(_ b: [UInt8]) -> String { String(decoding: b, as: UTF8.self) }
        let n = typed.count
        // 先算出前缀最远能走到哪：改动点必须在它之前或正好在那里
        var reach = 0
        while reach < n && hasPrefix(sorted, prefix: text(Array(typed[0...reach]))) { reach += 1 }
        var out: [String: Float] = [:]
        func add(_ bytes: [UInt8], _ cost: Float) {
            let code = text(bytes)
            if isCode(sorted, code) { out[code] = max(out[code] ?? -.greatestFiniteMagnitude, literalLl - cost) }
        }
        for i in 0...min(reach, n) {
            if i < n - 1 && typed[i] != typed[i + 1] {
                var c = typed
                c.swapAt(i, i + 1)
                add(c, effectiveSwapCost(taps: taps, index: i, tuning: tuning))
            }
            if i < n {
                let twice = (i > 0 && typed[i - 1] == typed[i]) || (i < n - 1 && typed[i + 1] == typed[i])
                var c = typed
                c.remove(at: i)
                add(c, twice ? effectiveDoubleCost(taps: taps, index: i, tuning: tuning) : extraCost)
            }
            if allowInsert {
                let head = Array(typed[0..<i])
                for ch in UInt8(97)...UInt8(122) where hasPrefix(sorted, prefix: text(head + [ch])) {
                    var c = typed
                    c.insert(ch, at: i)
                    add(c, missCost)
                }
            }
        }
        return out.map { Partial(code: $0.key, ll: $0.value) }
    }

    private static func isCode(_ sorted: [String], _ code: String) -> Bool {
        var lo = 0
        var hi = sorted.count
        while lo < hi {
            let mid = (lo + hi) >> 1
            if sorted[mid] < code { lo = mid + 1 } else { hi = mid }
        }
        return lo < sorted.count && sorted[lo] == code
    }

    private static func hasPrefix(_ sorted: [String], prefix: String) -> Bool {
        var lo = 0
        var hi = sorted.count
        while lo < hi {
            let mid = (lo + hi) >> 1
            if sorted[mid] < prefix {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo < sorted.count && sorted[lo].hasPrefix(prefix)
    }

    private func decideLocked(
        _ st: SearchState,
        rimeCandidateTexts: [String],
        promotePrimary: Bool,
        typed: String,
        literalLl: Float,
        literalFreq: Float?,
        beam: [Partial],
        dict: GlideTyping.Dict,
        hitCode: String?,
        wordOk: (String) -> Bool
    ) -> [Suggestion] {
        guard let codeToIdx = dict.codeToIdx else { return [] }
        let user = dict.user
        var seenWords = Set<String>()
        for text in rimeCandidateTexts.prefix(promotePrimary ? 1 : 3) {
            seenWords.insert(text)
        }
        let literalPrior = literalFreq ?? sentencePrior
        var found: [Suggestion] = []
        found.reserveCapacity(8)
        // Rime 首选本来就是对的：别用别的词去顶它
        let topWord = rimeCandidateTexts.first
        var topScore = -Float.greatestFiniteMagnitude

        for item in beam {
            if item.code == typed { continue }
            guard let idx = codeToIdx[item.code] else { continue }
            let word = dict.outputs[idx]
            let freq = dict.freq[idx] + (user?[idx] ?? 0)
            if word == topWord { topScore = max(topScore, item.ll - literalLl + Self.freqWeight * (freq - literalPrior)) }
            if !wordOk(word) || seenWords.contains(word) { continue }
            let spatialDrop = literalLl - item.ll
            let logRatio = -spatialDrop + Self.freqWeight * (freq - literalPrior)

            let promote: Bool
            if promotePrimary {
                promote = spatialDrop <= 9.0
            } else if hitCode != nil && logRatio >= Self.guessedMinRatio {
                // 原串里有猜出来的字母：看到整词后更可能是别的，就听整词的
                promote = true
            } else if literalFreq == nil {
                promote = spatialDrop <= promoteMaxDrop && logRatio >= promoteMinRatio
            } else {
                promote = false
            }

            if !promote {
                if promotePrimary { continue }
                // 手指实际按到的那一串总要留一个位置，猜错了也能一下点回来
                if item.code != hitCode && (spatialDrop > insertMaxDrop || logRatio < insertMinRatio) { continue }
            }
            found.append(Suggestion(word: word, code: item.code, promotePrimary: promote, score: logRatio))
        }

        if found.isEmpty { return [] }
        for (i, s) in found.enumerated() where s.promotePrimary {
            if s.score <= topScore || st.declined.contains(Self.declinedKey(st.mode, typed, s.code)) {
                found[i] = Suggestion(word: s.word, code: s.code, promotePrimary: false, score: s.score)
            }
        }
        found.sort { a, b in
            if a.promotePrimary != b.promotePrimary { return a.promotePrimary && !b.promotePrimary }
            return a.score > b.score
        }
        let maxOut = found[0].promotePrimary ? 4 : 2
        var unique: [Suggestion] = []
        unique.reserveCapacity(maxOut)
        var addedWords = Set<String>()
        for s in found {
            if addedWords.insert(s.word).inserted {
                unique.append(s)
                if unique.count >= maxOut { break }
            }
        }
        if let hitCode, !unique.contains(where: { $0.code == hitCode }),
           let s = found.first(where: { $0.code == hitCode && !addedWords.contains($0.word) }) {
            if unique.count >= maxOut { unique.removeLast() }
            unique.append(s)
        }
        return unique
    }

    // MARK: - 格式化与工具

    private static func clampOffset(_ v: Float) -> Float {
        if v.isNaN || !v.isFinite { return 0 }
        return min(maxOffset, max(-maxOffset, v))
    }

    private static func formatOffsets(offX: [Float], offY: [Float]) -> String {
        let locale = Locale(identifier: "en_US_POSIX")
        var parts: [String] = []
        parts.reserveCapacity(52)
        for i in 0..<26 {
            let v = i < offX.count ? clampOffset(offX[i]) : 0
            parts.append(String(format: "%.4f", locale: locale, v))
        }
        for i in 0..<26 {
            let v = i < offY.count ? clampOffset(offY[i]) : 0
            parts.append(String(format: "%.4f", locale: locale, v))
        }
        return parts.joined(separator: ",")
    }

    private static func intFromAny(_ any: Any?) -> Int? {
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String { return Int(s) }
        return nil
    }

    private static func int64FromAny(_ any: Any?) -> Int64? {
        if let n = any as? NSNumber { return n.int64Value }
        if let s = any as? String { return Int64(s) }
        return nil
    }

    private static func currentTimeMillis() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000.0)
    }
}
