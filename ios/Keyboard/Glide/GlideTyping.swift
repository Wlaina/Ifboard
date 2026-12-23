/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard iOS: 高精度 Gboard 风格滑行输入解码器（Banded DTW + 单调键序对齐 + 轨迹覆盖度），
 * 逐条移植自安卓 `GlideTyping.kt`，全部常量、权重与阈值与安卓保持一致。
 */
import Foundation

/// 滑行输入解码引擎（线程安全，词典加载与解码均在后台队列执行）
public final class GlideTyping {
    public static let shared = GlideTyping()

    public enum Mode: String, Hashable, CaseIterable {
        case pinyin
        case flypy
        case english
    }

    public struct Result: Equatable {
        public let code: String
        public let output: String
        public let score: Float

        public init(code: String, output: String, score: Float) {
            self.code = code
            self.output = output
            self.score = score
        }
    }

    public final class IdealPath {
        public let keys: [Int]
        public let kpts: [Float]
        public let iLen: Float
        public let minX: Float
        public let maxX: Float
        public let minY: Float
        public let maxY: Float
        /// 理想路径中间的拐点（≥ 45°）坐标，键宽为单位；用来和手指实际的拐点对照
        public let turnX: [Float]
        public let turnY: [Float]

        init(keys: [Int], kpts: [Float], iLen: Float, minX: Float, maxX: Float, minY: Float, maxY: Float, turnX: [Float], turnY: [Float]) {
            self.keys = keys
            self.kpts = kpts
            self.iLen = iLen
            self.minX = minX
            self.maxX = maxX
            self.minY = minY
            self.maxY = maxY
            self.turnX = turnX
            self.turnY = turnY
        }

        // 下面三个只有进入第二轮（≤ 120 个候选）才用得到，用到时再算：第一轮要过几千个词，都算都存太费内存
        public var soft: [Float] {
            let L = keys.count
            var s = kpts
            if L > 2 {
                for j in 1..<(L - 1) {
                    s[2 * j] = 0.84 * kpts[2 * j] + 0.08 * (kpts[2 * (j - 1)] + kpts[2 * (j + 1)])
                    s[2 * j + 1] = 0.84 * kpts[2 * j + 1] + 0.08 * (kpts[2 * (j - 1) + 1] + kpts[2 * (j + 1) + 1])
                }
            }
            return s
        }
        public var us: [Float] { GlideTyping.resample(soft, count: keys.count) }
        public var un: [Float] { GlideTyping.normalize(us, minSide: 1.5) }
    }

    /// 键盘字母键中心坐标（index 0..25 = a..z）与典型键宽/键高（单位：pt）
    public final class Geometry {
        public let cx: [Float]
        public let cy: [Float]
        public let present: [Bool]
        public let keyW: Float
        public let keyH: Float
        public let hRatio: Float
        public let normCx: [Float]
        public let normCy: [Float]

        private let cacheLock = NSLock()
        private var cache: [String: IdealPath] = [:]
        private static let maxCacheEntries = 6000

        public init(cx: [Float], cy: [Float], present: [Bool], keyW: Float, keyH: Float) {
            self.cx = cx
            self.cy = cy
            self.present = present
            self.keyW = keyW
            self.keyH = keyH
            self.hRatio = keyW > 0 ? keyH / keyW : 1.35
            let denom = max(keyW, 1.0)
            var ncx = [Float](repeating: 0, count: 26)
            var ncy = [Float](repeating: 0, count: 26)
            for i in 0..<26 {
                ncx[i] = cx[i] / denom
                ncy[i] = cy[i] / denom
            }
            self.normCx = ncx
            self.normCy = ncy
        }

        func cachedIdealPath(for code: String) -> IdealPath? {
            cacheLock.lock()
            let hit = cache[code]
            cacheLock.unlock()
            return hit
        }

        func storeIdealPath(_ path: IdealPath, for code: String) {
            cacheLock.lock()
            if cache.count >= Self.maxCacheEntries {
                cache.removeAll(keepingCapacity: true)
            }
            cache[code] = path
            cacheLock.unlock()
        }

        public func clearCache() {
            cacheLock.lock()
            cache.removeAll(keepingCapacity: false)
            cacheLock.unlock()
        }
    }

    public final class Dict {
        public let codes: [String]
        public let outputs: [String]
        public let freq: [Float]
        public let index: [Int: [Int32]]
        public let codeToIdx: [String: Int]?
        public let validSyllables: Set<String>?
        /// 全拼模式下 `codes` 本身按字典序排好序，直接用于前缀二分查找（零额外数组内存）
        public let codesAreSorted: Bool

        private let userLock = NSLock()
        private var _user: [Float]?
        /// 个人习惯加分（与 `freq` 同单位，按词 id 对齐）；nil 表示没有
        public var user: [Float]? {
            get { userLock.lock(); defer { userLock.unlock() }; return _user }
            set { userLock.lock(); _user = newValue; userLock.unlock() }
        }

        public init(
            codes: [String],
            outputs: [String],
            freq: [Float],
            index: [Int: [Int32]],
            codeToIdx: [String: Int]? = nil,
            validSyllables: Set<String>? = nil,
            codesAreSorted: Bool = false
        ) {
            self.codes = codes
            self.outputs = outputs
            self.freq = freq
            self.index = index
            self.codeToIdx = codeToIdx
            self.validSyllables = validSyllables
            self.codesAreSorted = codesAreSorted
        }
    }

    /// 精排阶段权重（与安卓 GlideBenchmarkTest 离线调优结果完全一致）
    public struct Weights: Equatable {
        public var loc: Float = 1.0
        public var shp: Float = 1.0
        public var trace: Float = 2.8
        public var miss: Float = 3.2
        public var end: Float = 1.65
        public var len: Float = 2.4
        public var freqFlypy: Float = 0.34
        public var freqPinyin: Float = 0.32
        public var freqEnglish: Float = 0.60
        public var coarseLimit: Int = 120
        public var coarseFreq: Float = 0.30
        /// 拐弯次数对不上时每个差一次的扣分（候选多出的拐弯；手指多出的按 0.6 倍）
        public var turnCount: Float = 1.0
        /// 拐弯次数一致时，各拐点位置偏差（平方，键为单位）平均值的权重
        public var turnPos: Float = 2.0
        /// 不在拐点上的中间键（直线路过的字母）每个的扣分
        public var free: Float = 0.3
        /// 按拐点读出的编码（词表里没有时的兜底）的先验：只有词典候选都明显不贴合时才会胜出
        public var literal: Float = 7.0

        public init() {}
    }

    public var weights = Weights()
    public var priorCap: Float = 14.5

    public static let sampleCount = 28     // M = 28
    public static let dtwBand = 5          // DTW_BAND = 5
    public static let nearRadius: Float = 1.65 // NEAR = 1.65f

    private let stateLock = NSLock()
    private var pinyinDict: Dict?
    private var flypyDictStorage: Dict?
    private var englishDict: Dict?
    private var loadingModes: Set<Mode> = []
    private var readyCallbacks: [Mode: [() -> Void]] = [:]

    private let loaderQueue = DispatchQueue(label: "io.github.wlaina.ifboard.glide.dict", qos: .utility)

    /// 滑行学到的个人习惯
    public let learned = GlideUserStore()

    public init() {
        learned.glide = self
    }

    func freqWeight(for mode: Mode) -> Float {
        switch mode {
        case .flypy: return weights.freqFlypy
        case .pinyin: return weights.freqPinyin
        case .english: return weights.freqEnglish
        }
    }

    public func dict(for mode: Mode) -> Dict? {
        stateLock.lock()
        defer { stateLock.unlock() }
        switch mode {
        case .pinyin: return pinyinDict
        case .flypy: return flypyDictStorage
        case .english: return englishDict
        }
    }

    public func isReady(_ mode: Mode) -> Bool {
        dict(for: mode) != nil
    }

    public func setDict(_ dict: Dict?, for mode: Mode) {
        stateLock.lock()
        switch mode {
        case .pinyin: pinyinDict = dict
        case .flypy: flypyDictStorage = dict
        case .english: englishDict = dict
        }
        stateLock.unlock()
    }

    /// 内存吃紧时释放非当前模式的滑行词典，保护键盘扩展不触发 Jetsam
    public func evictInactiveDictionaries(keeping activeMode: Mode?) {
        stateLock.lock()
        if activeMode != .pinyin { pinyinDict = nil }
        if activeMode != .flypy { flypyDictStorage = nil }
        if activeMode != .english { englishDict = nil }
        stateLock.unlock()
    }

    /// 全拼和双拼只会用其中一个：切到一个时丢掉另一个（各约 5 MB）；英文词典中英切换常用，保留
    public func evictOtherChineseDictionary(keeping activeMode: Mode) {
        stateLock.lock()
        if activeMode == .pinyin { flypyDictStorage = nil }
        if activeMode == .flypy { pinyinDict = nil }
        stateLock.unlock()
    }

    /// 后台预加载词典（优先读 `RimeSharedData/glide/glide_*.tsv` 预编译精简表，缺失时退回原始词典）
    public func prepare(mode: Mode, sharedDataDir: URL) {
        if isReady(mode) { return }
        stateLock.lock()
        if loadingModes.contains(mode) {
            stateLock.unlock()
            return
        }
        loadingModes.insert(mode)
        stateLock.unlock()

        loaderQueue.async { [weak self] in
            guard let self else { return }
            let loaded = self.loadDictionary(mode: mode, sharedDataDir: sharedDataDir)
            self.stateLock.lock()
            if let loaded {
                switch mode {
                case .pinyin: self.pinyinDict = loaded
                case .flypy: self.flypyDictStorage = loaded
                case .english: self.englishDict = loaded
                }
            }
            self.loadingModes.remove(mode)
            let callbacks = self.readyCallbacks.removeValue(forKey: mode) ?? []
            let ready = (loaded != nil)
            self.stateLock.unlock()

            if ready {
                self.learned.apply(mode)
                for cb in callbacks {
                    cb()
                }
            }
        }
    }

    /// 词典就绪后在后台队列回调（若已就绪则立即异步执行）
    public func whenReady(mode: Mode, sharedDataDir: URL, completion: @escaping () -> Void) {
        stateLock.lock()
        let already: Bool
        switch mode {
        case .pinyin: already = (pinyinDict != nil)
        case .flypy: already = (flypyDictStorage != nil)
        case .english: already = (englishDict != nil)
        }
        if already {
            stateLock.unlock()
            loaderQueue.async { completion() }
            return
        }
        readyCallbacks[mode, default: []].append(completion)
        stateLock.unlock()
        prepare(mode: mode, sharedDataDir: sharedDataDir)
    }

    /// 同步加载词典（优先紧凑 TSV，否则退回原始 rime-ice 词典；单元测试也可直接调用）
    @discardableResult
    public func loadBlocking(mode: Mode, sharedDataDir: URL, enFreqFile: URL? = nil) -> Bool {
        guard let loaded = loadDictionary(mode: mode, sharedDataDir: sharedDataDir, enFreqFile: enFreqFile) else {
            return false
        }
        setDict(loaded, for: mode)
        learned.apply(mode)
        return true
    }

    private func loadDictionary(mode: Mode, sharedDataDir: URL, enFreqFile: URL? = nil) -> Dict? {
        let compactFileName: String
        switch mode {
        case .pinyin: compactFileName = "glide_pinyin.tsv"
        case .flypy: compactFileName = "glide_flypy.tsv"
        case .english: compactFileName = "glide_en.tsv"
        }
        let compactURL = sharedDataDir.appendingPathComponent("glide", isDirectory: true).appendingPathComponent(compactFileName)
        if FileManager.default.fileExists(atPath: compactURL.path),
           let text = try? String(contentsOf: compactURL, encoding: .utf8) {
            return Self.parseCompactTSV(text, mode: mode)
        }
        return loadFromRawRimeData(mode: mode, rimeDataDir: sharedDataDir, enFreqFile: enFreqFile)
    }

    // MARK: - 小鹤双拼映射（与安卓 GlideTyping.flypy 完全一致）

    private static let flypyFinals: [String: String] = [
        "a": "a", "o": "o", "e": "e", "i": "i", "u": "u", "v": "v",
        "ai": "d", "ei": "w", "ui": "v", "ao": "c", "ou": "z", "iu": "q",
        "ie": "p", "ve": "t", "ue": "t", "er": "r", "an": "j", "en": "f",
        "in": "b", "un": "y", "vn": "y", "ang": "h", "eng": "g", "ing": "k",
        "ong": "s", "ia": "x", "ua": "x", "uo": "o", "iao": "n", "ian": "m",
        "uan": "r", "van": "r", "uai": "k", "iang": "l", "uang": "l", "iong": "s",
    ]

    private static let flypyZero: [String: String] = [
        "a": "aa", "o": "oo", "e": "ee", "ai": "ai", "ei": "ei", "ao": "ao",
        "ou": "ou", "an": "an", "en": "en", "ang": "ah", "eng": "eg", "er": "er",
    ]

    private static let flypyInitialChars: Set<Character> = Set("bpmfdtnlgkhjqxrzcsyw")

    /// 全拼音节 -> 小鹤双拼两键编码
    public static func flypy(_ s: String) -> String? {
        if let zero = flypyZero[s] { return zero }
        guard !s.isEmpty else { return nil }
        let ini: String
        let fin: String
        if s.hasPrefix("zh") {
            ini = "v"
            fin = String(s.dropFirst(2))
        } else if s.hasPrefix("ch") {
            ini = "i"
            fin = String(s.dropFirst(2))
        } else if s.hasPrefix("sh") {
            ini = "u"
            fin = String(s.dropFirst(2))
        } else if let first = s.first, flypyInitialChars.contains(first) {
            ini = String(first)
            fin = String(s.dropFirst())
        } else {
            return nil
        }
        guard let mapped = flypyFinals[fin] else { return nil }
        return ini + mapped
    }

    // MARK: - 紧凑 TSV 与原始 Rime 词典加载

    /// 解析 `build-glide-dicts.py` 生成的紧凑 TSV（每行 `code\tword\tprior`，首行可选 `#S\tsyl1,syl2,...`）
    public static func parseCompactTSV(_ content: String, mode: Mode) -> Dict {
        var codes: [String] = []
        var outputs: [String] = []
        var freqs: [Float] = []
        var syllables = Set<String>()
        let estimated = mode == .english ? 60000 : 52000
        codes.reserveCapacity(estimated)
        outputs.reserveCapacity(estimated)
        freqs.reserveCapacity(estimated)

        var isSorted = true
        var prevCode = ""

        content.enumerateLines { line, _ in
            if line.isEmpty { return }
            if line.hasPrefix("#S\t") {
                let rawSyls = line.dropFirst(3)
                for s in rawSyls.split(separator: ",") {
                    syllables.insert(String(s))
                }
                return
            }
            if line.hasPrefix("#") { return }
            guard let t1 = line.firstIndex(of: "\t") else { return }
            let after1 = line.index(after: t1)
            guard after1 < line.endIndex, let t2 = line[after1...].firstIndex(of: "\t") else { return }
            let code = String(line[..<t1])
            let word = String(line[after1..<t2])
            let prStr = line[line.index(after: t2)...]
            guard !code.isEmpty, let pr = Float(prStr) else { return }

            if isSorted && !prevCode.isEmpty && code < prevCode {
                isSorted = false
            }
            prevCode = code
            codes.append(code)
            outputs.append(word)
            freqs.append(pr)
        }

        if mode == .pinyin && !isSorted {
            let order = codes.indices.sorted { codes[$0] < codes[$1] }
            codes = order.map { codes[$0] }
            outputs = order.map { outputs[$0] }
            freqs = order.map { freqs[$0] }
            isSorted = true
        }

        let needLookup = (mode != .english)
        var codeToIdx: [String: Int]? = nil
        if needLookup {
            var map: [String: Int] = Dictionary(minimumCapacity: codes.count)
            for i in 0..<codes.count {
                map[codes[i]] = i
            }
            codeToIdx = map
        }
        return buildDict(
            codes: codes,
            outputs: outputs,
            freq: freqs,
            codeToIdx: codeToIdx,
            validSyllables: syllables.isEmpty ? nil : syllables,
            codesAreSorted: (mode == .pinyin) && isSorted
        )
    }

    private static let commonEnglishWords: [String] = (
        "the of and to a in is it you that he was for on are with as i his they be at one have " +
        "this from or had by not word but what some we can out other were all there when up use your how said an " +
        "each she which do their time if will way about many then them write would like so these her long make " +
        "thing see him two has look more day could go come did number sound no most people my over know water " +
        "than call first who may down side been now find any new work part take get place made live where after " +
        "back little only round man year came show every good me give our under name very through just form " +
        "sentence great think say help low line differ turn cause much mean before move right boy old too same " +
        "tell does set three want air well also play small end put home read hand port large spell add even land " +
        "here must big high such follow act why ask men change went light kind off need house picture try us " +
        "again animal point mother world near build self earth father hello thanks thank yes okay ok love happy " +
        "sorry please really today tomorrow night morning going doing being got nice sure maybe " +
        "translate google keyboard android message phone search friend school family"
    ).split(separator: " ").map(String.init)

    private func rimePrior(weight: Int64, rank: Int, isSingle: Bool) -> Float {
        if isSingle {
            return 12.8 - 0.80 * log(1.0 + Float(rank) / 35.0)
        }
        var base = log(Float(max(weight, 1)) + 1.0)
        if weight > 500_000 {
            base += 0.42 * log(1.0 + Float(weight - 500_000) / 120.0)
        }
        return min(base, priorCap)
    }

    private static func forEachYamlEntry(at url: URL, _ bodyBlock: ([Substring]) -> Void) {
        guard let content = try? String(contentsOf: url, encoding: .utf8) else { return }
        var inBody = false
        for line in content.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline) {
            if !inBody {
                if line.hasPrefix("...") { inBody = true }
                continue
            }
            if line.isEmpty || line.first == "#" { continue }
            bodyBlock(line.split(separator: "\t", omittingEmptySubsequences: false))
        }
    }

    public static func englishCode(_ word: String) -> String {
        var out = ""
        out.reserveCapacity(word.count)
        for ch in word.lowercased() {
            if ch >= "a" && ch <= "z" {
                out.append(ch)
            }
        }
        return out
    }

    /// 直接从原始 `rime-ice` 词典加载（用于单元测试及紧凑表缺失时的兜底）
    public func loadFromRawRimeData(mode: Mode, rimeDataDir: URL, enFreqFile: URL? = nil) -> Dict? {
        switch mode {
        case .pinyin:
            return loadRawPinyin(rimeDataDir: rimeDataDir, doublePinyin: false)
        case .flypy:
            return loadRawPinyin(rimeDataDir: rimeDataDir, doublePinyin: true)
        case .english:
            return loadRawEnglish(rimeDataDir: rimeDataDir, enFreqFile: enFreqFile)
        }
    }

    private func loadRawPinyin(rimeDataDir: URL, doublePinyin: Bool) -> Dict? {
        let singleURL = rimeDataDir.appendingPathComponent("cn_dicts/8105.dict.yaml")
        let baseURL = rimeDataDir.appendingPathComponent("cn_dicts/base.dict.yaml")
        guard FileManager.default.fileExists(atPath: singleURL.path),
              FileManager.default.fileExists(atPath: baseURL.path) else {
            return nil
        }

        struct Entry {
            let weight: Int64
            let word: String
            let syllables: [String]
        }
        var singles: [Entry] = []
        singles.reserveCapacity(12000)
        Self.forEachYamlEntry(at: singleURL) { p in
            if p.count >= 3 {
                let w = Int64(p[2].trimmingCharacters(in: .whitespaces)) ?? 0
                singles.append(Entry(
                    weight: w,
                    word: p[0].trimmingCharacters(in: .whitespaces),
                    syllables: [p[1].trimmingCharacters(in: .whitespaces)]
                ))
            }
        }

        var words: [Entry] = []
        words.reserveCapacity(400000)
        Self.forEachYamlEntry(at: baseURL) { p in
            guard p.count >= 3 else { return }
            let sy = p[1].split(separator: " ").map(String.init)
            guard sy.count >= 2 && sy.count <= 4 else { return }
            let w = Int64(p[2].trimmingCharacters(in: .whitespaces)) ?? 0
            words.append(Entry(
                weight: w,
                word: p[0].trimmingCharacters(in: .whitespaces),
                syllables: sy
            ))
        }

        singles.sort { $0.weight > $1.weight }
        words.sort { $0.weight > $1.weight }

        var bestPrior: [String: Float] = Dictionary(minimumCapacity: 64000)
        var bestWord: [String: String] = Dictionary(minimumCapacity: 64000)
        var syllables = Set<String>()

        func add(_ list: [Entry], limit: Int, isSingle: Bool) {
            let maxN = min(limit, list.count)
            for rank in 0..<maxN {
                let item = list[rank]
                let pr = rimePrior(weight: item.weight, rank: rank, isSingle: isSingle)
                let code: String
                if doublePinyin {
                    var built = ""
                    built.reserveCapacity(item.syllables.count * 2)
                    var ok = true
                    for s in item.syllables {
                        guard let fp = Self.flypy(s) else { ok = false; break }
                        syllables.insert(fp)
                        built.append(fp)
                    }
                    if !ok || built.count != item.syllables.count * 2 { continue }
                    code = built
                } else {
                    let c = item.syllables.joined()
                    guard c.count >= 2 && c.count <= 18 else { continue }
                    if c.unicodeScalars.contains(where: { $0.value < 97 || $0.value > 122 }) { continue }
                    for s in item.syllables { syllables.insert(s) }
                    code = c
                }
                if let prev = bestPrior[code], prev >= pr { continue }
                bestPrior[code] = pr
                bestWord[code] = item.word
            }
        }

        add(singles, limit: 4000, isSingle: true)
        add(words, limit: 60000, isSingle: false)

        let codes: [String]
        if doublePinyin {
            codes = Array(bestPrior.keys)
        } else {
            codes = bestPrior.keys.sorted()
        }
        let outputs = codes.map { bestWord[$0] ?? $0 }
        let freqs = codes.map { bestPrior[$0] ?? 0 }
        var codeToIdx: [String: Int] = Dictionary(minimumCapacity: codes.count)
        for (i, c) in codes.enumerated() {
            codeToIdx[c] = i
        }
        return Self.buildDict(
            codes: codes,
            outputs: outputs,
            freq: freqs,
            codeToIdx: codeToIdx,
            validSyllables: syllables,
            codesAreSorted: !doublePinyin
        )
    }

    private func loadRawEnglish(rimeDataDir: URL, enFreqFile: URL?) -> Dict? {
        var outputs: [String: String] = Dictionary(minimumCapacity: 64000)
        var prior: [String: Float] = Dictionary(minimumCapacity: 64000)
        var hasFreq = false

        let freqURL = enFreqFile ?? rimeDataDir.appendingPathComponent("en_dicts/ifb_en_freq.tsv")
        if FileManager.default.fileExists(atPath: freqURL.path),
           let content = try? String(contentsOf: freqURL, encoding: .utf8) {
            content.enumerateLines { line, _ in
                if line.isEmpty || line.first == "#" { return }
                guard let tab = line.firstIndex(of: "\t"), tab > line.startIndex else { return }
                let w = String(line[..<tab])
                let fStr = line[line.index(after: tab)...].trimmingCharacters(in: .whitespaces)
                guard let f = Int(fStr) else { return }
                let code = Self.englishCode(w)
                guard code.count >= 2 else { return }
                let pr: Float = 5.5 + 9.0 * Float(f) / 255.0
                if let old = prior[code], old >= pr { return }
                prior[code] = pr
                outputs[code] = w
            }
            hasFreq = true
        }

        var rank: [String: Int] = [:]
        for (i, w) in Self.commonEnglishWords.enumerated() {
            if rank[w] == nil { rank[w] = i }
        }

        let enDictURL = rimeDataDir.appendingPathComponent("en_dicts/en.dict.yaml")
        if FileManager.default.fileExists(atPath: enDictURL.path) {
            Self.forEachYamlEntry(at: enDictURL) { p in
                guard let first = p.first else { return }
                let w = first.trimmingCharacters(in: .whitespaces)
                let code = Self.englishCode(w)
                guard code.count >= 2 else { return }
                if hasFreq {
                    if prior[code] == nil {
                        outputs[code] = w
                        prior[code] = 5.0 - 0.10 * Float(code.count)
                    }
                } else {
                    let old = outputs[code]
                    if old == nil || (w == w.lowercased() && old != old?.lowercased()) {
                        outputs[code] = w
                    }
                }
            }
        }

        guard !outputs.isEmpty else { return nil }
        let codes = Array(outputs.keys)
        let outArr = codes.map { outputs[$0]! }
        let freqArr: [Float] = codes.map { c in
            if let p = prior[c] { return p }
            if let r = rank[c] {
                return 13.0 - 3.5 * Float(r) / Float(Self.commonEnglishWords.count)
            }
            return 8.5 - 0.12 * Float(c.count)
        }
        return Self.buildDict(codes: codes, outputs: outArr, freq: freqArr)
    }

    public static func buildDict(
        codes: [String],
        outputs: [String],
        freq: [Float],
        codeToIdx: [String: Int]? = nil,
        validSyllables: Set<String>? = nil,
        codesAreSorted: Bool = false
    ) -> Dict {
        var buckets: [Int: [Int32]] = Dictionary(minimumCapacity: 676)
        for i in 0..<codes.count {
            let utf8 = codes[i].utf8
            guard let first = utf8.first, let last = utf8.last,
                  first >= 97, first <= 122, last >= 97, last <= 122 else {
                continue
            }
            let key = Int(first - 97) * 26 + Int(last - 97)
            buckets[key, default: []].append(Int32(i))
        }
        return Dict(
            codes: codes,
            outputs: outputs,
            freq: freq,
            index: buckets,
            codeToIdx: codeToIdx,
            validSyllables: validSyllables,
            codesAreSorted: codesAreSorted
        )
    }

    // MARK: - 几何与序列算法（严格对齐安卓 GlideTyping.kt）

    @inline(__always)
    private static func dist(_ dx: Float, _ dy: Float) -> Float {
        sqrt(dx * dx + dy * dy)
    }

    public static func pathLength(_ xy: [Float], count n: Int) -> Float {
        guard n >= 2 else { return 0 }
        var total: Float = 0
        for i in 1..<n {
            let dx = xy[2 * i] - xy[2 * i - 2]
            let dy = xy[2 * i + 1] - xy[2 * i - 1]
            total += dist(dx, dy)
        }
        return total
    }

    public static func resample(_ xy: [Float], count n: Int) -> [Float] {
        let m = sampleCount
        var out = [Float](repeating: 0, count: 2 * m)
        let total = pathLength(xy, count: n)
        if n < 2 || total <= 0 {
            let x0 = n > 0 ? xy[0] : 0
            let y0 = n > 0 ? xy[1] : 0
            for i in 0..<m {
                out[2 * i] = x0
                out[2 * i + 1] = y0
            }
            return out
        }
        let step = total / Float(m - 1)
        out[0] = xy[0]
        out[1] = xy[1]
        var k = 1
        var acc: Float = 0
        var px = xy[0]
        var py = xy[1]
        var i = 1
        while i < n && k < m {
            let qx = xy[2 * i]
            let qy = xy[2 * i + 1]
            let d = dist(qx - px, qy - py)
            if d > 0 && acc + d >= step {
                let t = (step - acc) / d
                px += t * (qx - px)
                py += t * (qy - py)
                out[2 * k] = px
                out[2 * k + 1] = py
                k += 1
                acc = 0
            } else {
                acc += d
                px = qx
                py = qy
                i += 1
            }
        }
        while k < m {
            out[2 * k] = xy[2 * n - 2]
            out[2 * k + 1] = xy[2 * n - 1]
            k += 1
        }
        return out
    }

    public static func normalize(_ p: [Float], minSide: Float = 1.5) -> [Float] {
        let m = sampleCount
        var sx: Float = 0
        var sy: Float = 0
        var x0 = Float.greatestFiniteMagnitude
        var x1 = -Float.greatestFiniteMagnitude
        var y0 = Float.greatestFiniteMagnitude
        var y1 = -Float.greatestFiniteMagnitude
        for i in 0..<m {
            let x = p[2 * i]
            let y = p[2 * i + 1]
            sx += x
            sy += y
            if x < x0 { x0 = x }
            if x > x1 { x1 = x }
            if y < y0 { y0 = y }
            if y > y1 { y1 = y }
        }
        let cx = sx / Float(m)
        let cy = sy / Float(m)
        let s = max(max(x1 - x0, y1 - y0), minSide)
        var out = [Float](repeating: 0, count: 2 * m)
        for i in 0..<m {
            out[2 * i] = (p[2 * i] - cx) / s
            out[2 * i + 1] = (p[2 * i + 1] - cy) / s
        }
        return out
    }

    public static func keysOf(_ code: String, geometry g: Geometry) -> [Int]? {
        var keys: [Int] = []
        keys.reserveCapacity(code.utf8.count)
        for b in code.utf8 {
            guard b >= 97 && b <= 122 else { return nil }
            let k = Int(b - 97)
            guard g.present[k] else { return nil }
            if keys.isEmpty || keys[keys.count - 1] != k {
                keys.append(k)
            }
        }
        return (keys.count >= 2 && keys.count <= 32) ? keys : nil
    }

    public static func buildIdealPath(_ code: String, geometry g: Geometry) -> IdealPath? {
        guard let keys = keysOf(code, geometry: g) else { return nil }
        let L = keys.count
        var kpts = [Float](repeating: 0, count: 2 * L)
        var minX = Float.greatestFiniteMagnitude
        var maxX = -Float.greatestFiniteMagnitude
        var minY = Float.greatestFiniteMagnitude
        var maxY = -Float.greatestFiniteMagnitude
        for j in 0..<L {
            let kx = g.normCx[keys[j]]
            let ky = g.normCy[keys[j]]
            kpts[2 * j] = kx
            kpts[2 * j + 1] = ky
            if kx < minX { minX = kx }
            if kx > maxX { maxX = kx }
            if ky < minY { minY = ky }
            if ky > maxY { maxY = ky }
        }
        // 理想路径的拐点：和 observedTurnKeys 一样，纵向按键高归一后算夹角
        var tx: [Float] = []
        var ty: [Float] = []
        if L > 2 {
            for j in 1..<(L - 1) {
                let ax = kpts[2 * j] - kpts[2 * j - 2]
                let ay = (kpts[2 * j + 1] - kpts[2 * j - 1]) / g.hRatio
                let bx = kpts[2 * j + 2] - kpts[2 * j]
                let by = (kpts[2 * j + 3] - kpts[2 * j + 1]) / g.hRatio
                if let deg = angle(ax, ay, bx, by), deg >= turnDegrees {
                    tx.append(kpts[2 * j])
                    ty.append(kpts[2 * j + 1])
                }
            }
        }
        return IdealPath(
            keys: keys,
            kpts: kpts,
            iLen: pathLength(kpts, count: L),
            minX: minX,
            maxX: maxX,
            minY: minY,
            maxY: maxY,
            turnX: tx,
            turnY: ty
        )
    }

    // MARK: - 拐点（小鹤双拼）

    /// 夹角超过多少度算拐弯（理想路径和手指轨迹用同一个阈值）
    private static let turnDegrees: Float = 45
    /// 急转时往回看几个点（每个约 0.36 键宽）
    private static let overshootPoints = 2

    private static func angle(_ ax: Float, _ ay: Float, _ bx: Float, _ by: Float) -> Float? {
        let la = dist(ax, ay)
        let lb = dist(bx, by)
        guard la >= 1e-4, lb >= 1e-4 else { return nil }
        let c = min(1, max(-1, (ax * bx + ay * by) / (la * lb)))
        return acosf(c) * 180 / .pi
    }

    /// keys：起点 + 各拐点 + 终点的键（去重）；cx/cy：中间各拐点坐标（键宽为单位）；
    /// before：急转（> 100°，常见于折返）时拐点前约 0.4 / 0.7 键宽处的点 —— 手指折返时会冲过头，想按的键往往在拐点之前
    struct Turns {
        let keys: [Int]
        let cx: [Float]
        let cy: [Float]
        let sharp: [Bool]
        let before: [[(x: Float, y: Float)]]
    }

    /// 从轨迹（键宽为单位）读出「起点键 + 各个明显拐点的键 + 终点键」
    static func observedTurnKeys(_ pts: [Float], count n: Int, geometry g: Geometry) -> Turns? {
        let h = g.hRatio
        let total = pathLength(pts, count: n)
        guard total >= 0.9 else { return nil }
        // 按弧长每 0.12 键宽取一个点
        let m = min(600, max(8, Int(total / 0.12)))
        var rs = [Float](repeating: 0, count: 2 * m)
        rs[0] = pts[0]
        rs[1] = pts[1]
        let seg = total / Float(m - 1)
        var k = 1
        var acc: Float = 0
        var px = pts[0]
        var py = pts[1]
        var i = 1
        while i < n && k < m {
            let qx = pts[2 * i]
            let qy = pts[2 * i + 1]
            let d = dist(qx - px, qy - py)
            if d > 0 && acc + d >= seg {
                let t = (seg - acc) / d
                px += t * (qx - px)
                py += t * (qy - py)
                rs[2 * k] = px
                rs[2 * k + 1] = py
                k += 1
                acc = 0
            } else {
                acc += d
                px = qx
                py = qy
                i += 1
            }
        }
        while k < m {
            rs[2 * k] = pts[2 * n - 2]
            rs[2 * k + 1] = pts[2 * n - 1]
            k += 1
        }
        // 每个点前后各约 0.36 键宽的方向夹角
        let win = 3
        var angles = [Float](repeating: 0, count: m)
        for i in win..<(m - win) {
            angles[i] = angle(
                rs[2 * i] - rs[2 * (i - win)], (rs[2 * i + 1] - rs[2 * (i - win) + 1]) / h,
                rs[2 * (i + win)] - rs[2 * i], (rs[2 * (i + win) + 1] - rs[2 * i + 1]) / h
            ) ?? 0
        }
        // 夹角超过阈值的一段里取最大的那个点
        var corners: [Int] = []
        i = win
        while i < m - win {
            if angles[i] >= turnDegrees {
                var best = i
                while i < m - win && angles[i] >= turnDegrees {
                    if angles[i] > angles[best] { best = i }
                    i += 1
                }
                corners.append(best)
            } else {
                i += 1
            }
        }
        if corners.count > 12 { return nil }

        func nearestKey(_ x: Float, _ y: Float) -> Int {
            var bestK = -1
            var bestD = Float.greatestFiniteMagnitude
            for k in 0..<26 where g.present[k] {
                let dx = g.normCx[k] - x
                let dy = (g.normCy[k] - y) / h
                let d = dx * dx + dy * dy
                if d < bestD { bestD = d; bestK = k }
            }
            return bestK
        }
        var keys: [Int] = []
        for j in [0] + corners + [m - 1] {
            let key = nearestKey(rs[2 * j], rs[2 * j + 1])
            if key < 0 { return nil }
            if keys.last != key { keys.append(key) }
        }
        if keys.count < 2 { return nil }
        return Turns(
            keys: keys,
            cx: corners.map { rs[2 * $0] },
            cy: corners.map { rs[2 * $0 + 1] },
            sharp: corners.map { angles[$0] > 100 },
            before: corners.map { ci in
                (0..<overshootPoints).map { q in
                    let j = max(0, ci - (q + 1) * 3)
                    return (x: rs[2 * j], y: rs[2 * j + 1])
                }
            }
        )
    }

    /// 拐弯次数对不上、或拐点位置偏了，扣多少分
    private static func turnPenalty(_ ideal: IdealPath, _ seen: Turns, _ h: Float, _ w: Weights) -> Float {
        let diff = Float(ideal.turnX.count - seen.cx.count)
        var pen = w.turnCount * (diff > 0 ? diff : -0.6 * diff)
        guard diff == 0, !ideal.turnX.isEmpty else { return pen }
        var e: Float = 0
        for t in ideal.turnX.indices {
            func d2(_ x: Float, _ y: Float) -> Float {
                let dx = ideal.turnX[t] - x
                let dy = (ideal.turnY[t] - y) / h
                return dx * dx + dy * dy
            }
            var d = d2(seen.cx[t], seen.cy[t])
            if seen.sharp[t] {
                for p in seen.before[t] { d = min(d, d2(p.x, p.y)) }
            }
            e += min(d, 4)
        }
        pen += w.turnPos * e / Float(ideal.turnX.count)
        return pen
    }

    /// 拐点读出的键数是偶数、且每两键都是合法音节时，当作一个编码
    static func literalFlypyCode(_ turns: Turns?, dict: Dict) -> String? {
        guard let valid = dict.validSyllables, let keys = turns?.keys, keys.count >= 2, keys.count % 2 == 0 else { return nil }
        let code = String(decoding: keys.map { UInt8(97 + $0) }, as: UTF8.self)
        let bytes = Array(code.utf8)
        for p in stride(from: 0, to: bytes.count, by: 2) where !valid.contains(String(decoding: bytes[p..<(p + 2)], as: UTF8.self)) {
            return nil
        }
        return code
    }

    @inline(__always)
    private static func pointToSegDist2(
        _ px: Float, _ py: Float,
        _ ax: Float, _ ay: Float,
        _ bx: Float, _ by: Float
    ) -> Float {
        let vx = bx - ax
        let vy = by - ay
        let l2 = vx * vx + vy * vy
        if l2 <= 1e-6 {
            let dx = px - ax
            let dy = py - ay
            return dx * dx + dy * dy
        }
        var t = ((px - ax) * vx + (py - ay) * vy) / l2
        if t < 0 { t = 0 } else if t > 1 { t = 1 }
        let dx = px - (ax + t * vx)
        let dy = py - (ay + t * vy)
        return dx * dx + dy * dy
    }

    private static func traceToIdealErr(_ gs: [Float], _ segPts: [Float], _ L: Int, step: Int) -> Float {
        let m = sampleCount
        var sum: Float = 0
        var cnt = 0
        var gi = 0
        while gi < m {
            let px = gs[2 * gi]
            let py = gs[2 * gi + 1]
            var m2 = Float.greatestFiniteMagnitude
            for seg in 0..<(L - 1) {
                let d2 = pointToSegDist2(
                    px, py,
                    segPts[2 * seg], segPts[2 * seg + 1],
                    segPts[2 * seg + 2], segPts[2 * seg + 3]
                )
                if d2 < m2 { m2 = d2 }
            }
            sum += sqrt(m2)
            cnt += 1
            gi += step
        }
        return cnt > 0 ? sum / Float(cnt) : 0
    }

    /// 顺序受限动态规划：强制候选字母按顺序贴近滑行轨迹，避免乱序假阳性
    private static func monotonicMiss(
        _ kpts: [Float],
        _ L: Int,
        _ gs: [Float],
        _ h: Float,
        _ freeR: Float,
        _ dpCur: inout [Float],
        _ dpNext: inout [Float]
    ) -> Float {
        let m = sampleCount
        let kx0 = kpts[0]
        let ky0 = kpts[1]
        for i in 0..<m { dpCur[i] = 1e9 }
        for i in 0..<min(3, m) {
            let d = dist(gs[2 * i] - kx0, (gs[2 * i + 1] - ky0) / h)
            let ex = max(0, d - freeR)
            dpCur[i] = ex * ex
        }
        if L > 2 {
            for j in 1..<(L - 1) {
                let kx = kpts[2 * j]
                let ky = kpts[2 * j + 1]
                var rmin: Float = 1e9
                for i in 0..<m {
                    if dpCur[i] < rmin { rmin = dpCur[i] }
                    if rmin < 1e8 {
                        let d = dist(gs[2 * i] - kx, (gs[2 * i + 1] - ky) / h)
                        let ex = max(0, d - freeR)
                        dpNext[i] = rmin + ex * ex
                    } else {
                        dpNext[i] = 1e9
                    }
                }
                for i in 0..<m { dpCur[i] = dpNext[i] }
            }
        }
        let kxl = kpts[2 * L - 2]
        let kyl = kpts[2 * L - 1]
        var best: Float = 1e9
        var pmin: Float = 1e9
        for i in 0..<m {
            if dpCur[i] < pmin { pmin = dpCur[i] }
            if i >= m - 3 && pmin < 1e8 {
                let d = dist(gs[2 * i] - kxl, (gs[2 * i + 1] - kyl) / h)
                let ex = max(0, d - freeR)
                let cost = pmin + ex * ex
                if cost < best { best = cost }
            }
        }
        return best
    }

    /// 弹性时间规整（Banded DTW）：消除转角弧度导致的速度相位漂移
    private static func bandedDtw(
        _ a: [Float],
        _ b: [Float],
        _ dpPrev: inout [Float],
        _ dpCur: inout [Float]
    ) -> Float {
        let m = sampleCount
        let band = dtwBand
        for j in 0..<m { dpPrev[j] = 1e9 }
        let ax0 = a[0]
        let ay0 = a[1]
        for j in 0..<min(m, band + 1) {
            let d = dist(ax0 - b[2 * j], ay0 - b[2 * j + 1])
            dpPrev[j] = (j == 0) ? d : (dpPrev[j - 1] + d)
        }
        for i in 1..<m {
            for j in 0..<m { dpCur[j] = 1e9 }
            let j0 = max(0, i - band)
            let j1 = min(m - 1, i + band)
            let ax = a[2 * i]
            let ay = a[2 * i + 1]
            for j in j0...j1 {
                let cost = dist(ax - b[2 * j], ay - b[2 * j + 1])
                var best = dpPrev[j]
                if j > j0 && dpCur[j - 1] < best { best = dpCur[j - 1] }
                if j > 0 && dpPrev[j - 1] < best { best = dpPrev[j - 1] }
                dpCur[j] = best + cost
            }
            for j in 0..<m { dpPrev[j] = dpCur[j] }
        }
        return dpPrev[m - 1] / Float(m)
    }

    // MARK: - 解码主入口

    private struct Coarse {
        let id: Int
        let ideal: IdealPath
        let endPen: Float
        let coarseScore: Float
    }

    /// 轻量数组小顶堆（保留分数最高的 K 项）
    private struct MinHeap<T> {
        private(set) var items: [T] = []
        let capacity: Int
        let score: (T) -> Float

        init(capacity: Int, score: @escaping (T) -> Float) {
            self.capacity = max(1, capacity)
            self.score = score
            self.items.reserveCapacity(self.capacity)
        }

        mutating func offer(_ value: T) {
            if items.count < capacity {
                items.append(value)
                siftUp(items.count - 1)
            } else if score(value) > score(items[0]) {
                items[0] = value
                siftDown(0)
            }
        }

        private mutating func siftUp(_ idx: Int) {
            var i = idx
            while i > 0 {
                let parent = (i - 1) >> 1
                if score(items[i]) < score(items[parent]) {
                    items.swapAt(i, parent)
                    i = parent
                } else {
                    break
                }
            }
        }

        private mutating func siftDown(_ idx: Int) {
            var i = idx
            let n = items.count
            while true {
                let left = (i << 1) + 1
                let right = left + 1
                var smallest = i
                if left < n && score(items[left]) < score(items[smallest]) {
                    smallest = left
                }
                if right < n && score(items[right]) < score(items[smallest]) {
                    smallest = right
                }
                if smallest == i { break }
                items.swapAt(i, smallest)
                i = smallest
            }
        }
    }

    /// 从轨迹点序列解码候选词（`xy` 为交替存储的 `[x0, y0, x1, y1, ...]`，`n` 为点数）
    public func decode(xy: [Float], count n: Int, geometry g: Geometry, mode: Mode, limit: Int = 5) -> [Result] {
        guard let dict = dict(for: mode) else { return [] }
        let main = decode(xy: xy, count: n, geometry: g, mode: mode, dict: dict, limit: limit)
        guard let extra = learned.extraDict(for: mode) else { return main }
        let mine = decode(xy: xy, count: n, geometry: g, mode: mode, dict: extra, limit: limit)
        if mine.isEmpty { return main }
        let codes = Set(mine.map(\.code))
        return Array((mine + main.filter { !codes.contains($0.code) }).sorted { $0.score > $1.score }.prefix(limit))
    }

    func decode(xy: [Float], count n: Int, geometry g: Geometry, mode: Mode, dict: Dict, limit: Int) -> [Result] {
        let user = dict.user
        guard n >= 2, xy.count >= 2 * n else { return [] }
        let unit = g.keyW
        guard unit > 0 else { return [] }
        let h = g.hRatio

        var pts = [Float](repeating: 0, count: 2 * n)
        for i in 0..<(2 * n) {
            pts[i] = xy[i] / unit
        }
        let gLen = Self.pathLength(pts, count: n)
        guard gLen >= 0.25 else { return [] }

        let gs = Self.resample(pts, count: n)
        let gn = Self.normalize(gs, minSide: 1.5)

        var gx0 = Float.greatestFiniteMagnitude
        var gx1 = -Float.greatestFiniteMagnitude
        var gy0 = Float.greatestFiniteMagnitude
        var gy1 = -Float.greatestFiniteMagnitude
        for i in 0..<n {
            let px = pts[2 * i]
            let py = pts[2 * i + 1]
            if px < gx0 { gx0 = px }
            if px > gx1 { gx1 = px }
            if py < gy0 { gy0 = py }
            if py > gy1 { gy1 = py }
        }
        gx0 -= 1.7
        gx1 += 1.7
        gy0 -= 1.7 * h
        gy1 += 1.7 * h

        let sx0 = pts[0]
        let sy0 = pts[1]
        let ex0 = pts[2 * n - 2]
        let ey0 = pts[2 * n - 1]
        var starts = [Int](repeating: 0, count: 26)
        var startD2 = [Float](repeating: 0, count: 26)
        var sCnt = 0
        var ends = [Int](repeating: 0, count: 26)
        var endD2 = [Float](repeating: 0, count: 26)
        var eCnt = 0
        let near2 = Self.nearRadius * Self.nearRadius

        for k in 0..<26 {
            guard g.present[k] else { continue }
            let dsx = g.normCx[k] - sx0
            let dsy = (g.normCy[k] - sy0) / h
            let d2s = dsx * dsx + dsy * dsy
            if d2s <= near2 {
                starts[sCnt] = k
                startD2[sCnt] = d2s
                sCnt += 1
            }
            let dex = g.normCx[k] - ex0
            let dey = (g.normCy[k] - ey0) / h
            let d2e = dex * dex + dey * dey
            if d2e <= near2 {
                ends[eCnt] = k
                endD2[eCnt] = d2e
                eCnt += 1
            }
        }

        var dpCur = [Float](repeating: 0, count: Self.sampleCount)
        var dpNext = [Float](repeating: 0, count: Self.sampleCount)
        let w = self.weights
        var coarseHeap = MinHeap<Coarse>(capacity: w.coarseLimit) { $0.coarseScore }

        // Pass 1：外接框 + 长度 + 粗粒度轨迹覆盖 + 单调键序剪枝
        for si in 0..<sCnt {
            let sK = starts[si]
            let d2s = startD2[si]
            for ei in 0..<eCnt {
                let eK = ends[ei]
                guard let ids = dict.index[sK * 26 + eK] else { continue }
                let endPen = d2s + endD2[ei]
                for rawId in ids {
                    let id = Int(rawId)
                    let code = dict.codes[id]
                    let ideal: IdealPath
                    if let cached = g.cachedIdealPath(for: code) {
                        ideal = cached
                    } else if let built = Self.buildIdealPath(code, geometry: g) {
                        g.storeIdealPath(built, for: code)
                        ideal = built
                    } else {
                        continue
                    }
                    let iLen = ideal.iLen
                    if iLen > 1.90 * gLen + 1.4 || iLen < 0.42 * gLen - 1.2 { continue }
                    if ideal.minX < gx0 || ideal.maxX > gx1 || ideal.minY < gy0 || ideal.maxY > gy1 { continue }
                    let L = ideal.keys.count
                    let traceCoarse = Self.traceToIdealErr(gs, ideal.kpts, L, step: 2)
                    if traceCoarse > 1.35 { continue }
                    let mono = Self.monotonicMiss(ideal.kpts, L, gs, h, 0.30, &dpCur, &dpNext)
                    let avgMono = mono / Float(max(L - 1, 1))
                    let lenRatio = abs(iLen - gLen) / max(gLen, 1.5)
                    let score1 = -2.2 * avgMono
                        - 2.4 * traceCoarse * traceCoarse
                        - 1.8 * endPen
                        - 1.8 * lenRatio * lenRatio
                        + w.coarseFreq * (dict.freq[id] + (user?[id] ?? 0))
                    coarseHeap.offer(Coarse(id: id, ideal: ideal, endPen: endPen, coarseScore: score1))
                }
            }
        }

        // Pass 2：高精度 Banded DTW + 完整轨迹覆盖度 + 单调键序精排
        var fineHeap = MinHeap<Result>(capacity: max(1, limit)) { $0.score }
        let freqW = freqWeight(for: mode)

        // 手指实际的拐点：拐了几次、在哪里拐（拐点必须是词里的键）
        // 只用于小鹤双拼（按真实轨迹校准过）；全拼 / 英文的编码里直线路过的字母很多
        let turns = mode == .flypy ? Self.observedTurnKeys(pts, count: n, geometry: g) : nil

        for c in coarseHeap.items {
            let ideal = c.ideal
            let L = ideal.keys.count
            let soft = ideal.soft
            let us = Self.resample(soft, count: L)
            let dtwLoc = Self.bandedDtw(gs, us, &dpCur, &dpNext)
            let dtwShp = Self.bandedDtw(gn, Self.normalize(us, minSide: 1.5), &dpCur, &dpNext)
            let traceErr = Self.traceToIdealErr(gs, soft, L, step: 1)
            let missAvg = Self.monotonicMiss(ideal.kpts, L, gs, h, 0.45, &dpCur, &dpNext) / Float(max(L - 1, 1))

            var chordDev: Float = 0
            if L == 2 && gLen > 1.8 {
                let ax = ideal.kpts[0]
                let ay = ideal.kpts[1]
                let bx = ideal.kpts[2]
                let by = ideal.kpts[3]
                var maxD2: Float = 0
                var gi = 0
                while gi < Self.sampleCount {
                    let d2 = Self.pointToSegDist2(gs[2 * gi], gs[2 * gi + 1], ax, ay, bx, by)
                    if d2 > maxD2 { maxD2 = d2 }
                    gi += 2
                }
                let maxD = sqrt(maxD2)
                if maxD > 0.65 {
                    let diff = maxD - 0.65
                    chordDev = 4.0 * diff * diff
                }
            }

            let iLen = max(ideal.iLen, 0.5)
            let lenMis = max(gLen / iLen, iLen / max(gLen, 0.5)) - 1.0
            let a = dtwLoc / 0.50
            let b = dtwShp / 0.17
            let rawCode = dict.codes[c.id]

            // 抑制“多键叠在两键上”造成的伪 2 键词（如 ddde/uuuh/niii 抢占 de 的 / uh 上 / ni 你）
            let repeatPen: Float
            if mode != .english {
                let repeats = rawCode.count - L
                if L == 2 && rawCode.count >= 4 {
                    repeatPen = 4.5
                } else if repeats > 0 {
                    repeatPen = 0.85 * Float(repeats)
                } else {
                    repeatPen = 0
                }
            } else {
                repeatPen = 0
            }

            var turnPen: Float = 0
            if mode == .flypy {
                if let turns { turnPen = Self.turnPenalty(ideal, turns, h, w) }
                // 直线路过的中间键越多，越像「碰巧沿路经过」的长词
                turnPen += w.free * Float(max(0, L - 2 - ideal.turnX.count))
            }

            var score: Float = -w.loc * a * a - w.shp * b * b - w.trace * traceErr * traceErr
            score -= w.miss * missAvg + w.end * c.endPen + w.len * lenMis * lenMis
            score -= chordDev + repeatPen + turnPen
            score += freqW * (dict.freq[c.id] + (user?[c.id] ?? 0))

            fineHeap.offer(Result(code: rawCode, output: dict.outputs[c.id], score: score))
        }

        var sorted = fineHeap.items.sorted { $0.score > $1.score }

        // 小鹤双拼：按起点、拐点、终点直接读出一串键（u→f→l→e 读出 ufle）。词典里没有、词典候选又都贴合得不好时，
        // 交给 Rime 自己组词（ufle → 神了）；输出留空，字由 Rime 给
        if mode == .flypy, let code = Self.literalFlypyCode(turns, dict: dict),
           dict.codeToIdx?[code] == nil, !sorted.contains(where: { $0.code == code }),
           let ideal = Self.buildIdealPath(code, geometry: g) {
            let L = ideal.keys.count
            let soft = ideal.soft
            let us = Self.resample(soft, count: L)
            let a = Self.bandedDtw(gs, us, &dpCur, &dpNext) / 0.50
            let b = Self.bandedDtw(gn, Self.normalize(us, minSide: 1.5), &dpCur, &dpNext) / 0.17
            let traceErr = Self.traceToIdealErr(gs, soft, L, step: 1)
            let missAvg = Self.monotonicMiss(ideal.kpts, L, gs, h, 0.45, &dpCur, &dpNext) / Float(max(L - 1, 1))
            let iLen = max(ideal.iLen, 0.5)
            let lenMis = max(gLen / iLen, iLen / max(gLen, 0.5)) - 1.0
            let k0 = ideal.keys[0]
            let k1 = ideal.keys[L - 1]
            let dsx = g.normCx[k0] - sx0
            let dsy = (g.normCy[k0] - sy0) / h
            let dex = g.normCx[k1] - ex0
            let dey = (g.normCy[k1] - ey0) / h
            let endPen = dsx * dsx + dsy * dsy + dex * dex + dey * dey
            var score = -w.loc * a * a - w.shp * b * b - w.trace * traceErr * traceErr
            score -= w.miss * missAvg + w.end * endPen + w.len * lenMis * lenMis
            score += freqW * w.literal
            if sorted.isEmpty || score > sorted[0].score {
                sorted.insert(Result(code: code, output: "", score: score), at: 0)
                if sorted.count > limit { sorted.removeLast() }
            }
        }
        return sorted
    }
}
