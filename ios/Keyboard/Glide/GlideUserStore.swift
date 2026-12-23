/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard iOS: 滑行学到的东西（对某个词的偏好、词典里没有的词），移植自安卓 `GlideTyping.kt` 的个人习惯部分。
 * 只存在这台手机上：`_glide_learn/glide_user.txt`、`_glide_learn/glide_words.txt`。
 */
import Foundation

public final class GlideUserStore: GlideLearnerSink {
    public typealias Mode = GlideTyping.Mode

    /// 每教一次至少加的先验；加得多，路径相近的另一个词就滑不出来了
    private static let step: Float = 0.6
    private static let maxBoost: Float = 10
    /// 教一次后要比原来的结果高出多少
    private static let lead: Float = 0.6
    /// 平时点打的词：每次加一点，封顶低得多
    private static let typedStep: Float = 0.25
    private static let typedMax: Float = 2
    private static let maxBoostEntries = 4000
    private static let maxWordEntries = 1500
    /// 词典里没有的词，点打过几次才加进来
    private static let wordMinCount = 3
    private static let saveEvery = 12
    /// 路径分比当时给出的词差这么多以内，才相信用户想滑的是它
    private static let fitGap: Float = 6
    private static let fitFloor: Float = -14

    public static let directoryName = "_glide_learn"
    private static let boostFile = "glide_user.txt"
    private static let wordsFile = "glide_words.txt"

    private struct UserWord {
        var word: String
        var count: Int
    }

    weak var glide: GlideTyping?
    private let lock = NSLock()
    private let queue = DispatchQueue(label: "io.github.wlaina.ifboard.glide.learn", qos: .utility)
    private var directory: URL?
    /// 上次读写时文件在不在：主 App 里清空后文件没了，这边也要忘掉
    private var hadFile = false
    private var boost: [Mode: [String: Float]] = [:]
    private var words: [Mode: [String: UserWord]] = [:]
    /// 用户自己的词单独一份小词表，和主词表一起解码
    private var extra: [Mode: GlideTyping.Dict] = [:]
    private var unsaved = 0

    // MARK: - 读写

    /// 每次弹出键盘都调用；第一次读文件，之后只看是不是被主 App 清空了
    public func configure(baseDirectory: URL) {
        let dir = baseDirectory.appendingPathComponent(Self.directoryName, isDirectory: true)
        queue.async { [weak self] in self?.load(dir) }
    }

    /// 主 App 设置页和单测用
    public func configureBlocking(baseDirectory: URL) {
        let dir = baseDirectory.appendingPathComponent(Self.directoryName, isDirectory: true)
        queue.sync { load(dir) }
    }

    /// 等后台的学习和存盘做完（单测用）
    public func waitUntilIdle() { queue.sync {} }

    private func load(_ dir: URL) {
        let exists = FileManager.default.fileExists(atPath: dir.appendingPathComponent(Self.boostFile).path)
        lock.lock()
        let same = directory == dir
        let cleared = same && hadFile && !exists
        lock.unlock()
        if same && !cleared { return }

        var newBoost: [Mode: [String: Float]] = [:]
        var newWords: [Mode: [String: UserWord]] = [:]
        if exists {
            for p in Self.rows(dir.appendingPathComponent(Self.boostFile)) where p.count == 3 {
                guard let m = Mode(rawValue: p[0]), let v = Float(p[2]) else { continue }
                newBoost[m, default: [:]][p[1]] = min(max(v, 0), Self.maxBoost)
            }
            for p in Self.rows(dir.appendingPathComponent(Self.wordsFile)) where p.count == 4 {
                guard let m = Mode(rawValue: p[0]), let c = Int(p[3]) else { continue }
                newWords[m, default: [:]][p[1]] = UserWord(word: p[2], count: c)
            }
        }
        lock.lock()
        directory = dir
        hadFile = exists
        boost = newBoost
        words = newWords
        unsaved = 0
        rebuildExtraLocked()
        lock.unlock()
        Mode.allCases.forEach(apply)
    }

    private static func rows(_ url: URL) -> [[String]] {
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return text.split(separator: "\n").map { $0.split(separator: "\t", omittingEmptySubsequences: false).map(String.init) }
    }

    private func save() {
        lock.lock()
        guard let dir = directory else { lock.unlock(); return }
        unsaved = 0
        var boostText = ""
        var wordText = ""
        for m in Mode.allCases {
            // 记太多时先忘掉影响最小的
            if let map = boost[m], map.count > Self.maxBoostEntries {
                for (code, _) in map.sorted(by: { $0.value < $1.value }).prefix(map.count - Self.maxBoostEntries) { boost[m]?[code] = nil }
            }
            if let map = words[m], map.count > Self.maxWordEntries {
                for (code, _) in map.sorted(by: { $0.value.count < $1.value.count }).prefix(map.count - Self.maxWordEntries) { words[m]?[code] = nil }
            }
            for (code, v) in boost[m] ?? [:] { boostText += "\(m.rawValue)\t\(code)\t\(v)\n" }
            for (code, w) in words[m] ?? [:] { wordText += "\(m.rawValue)\t\(code)\t\(w.word)\t\(w.count)\n" }
        }
        hadFile = true
        lock.unlock()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try? Data(wordText.utf8).write(to: dir.appendingPathComponent(Self.wordsFile), options: .atomic)
        try? Data(boostText.utf8).write(to: dir.appendingPathComponent(Self.boostFile), options: .atomic)
    }

    /// 键盘收起时把还没写的存下来
    public func flush() {
        queue.async { [weak self] in
            guard let self else { return }
            self.lock.lock()
            let dirty = self.unsaved > 0
            self.lock.unlock()
            if dirty {
                Mode.allCases.forEach(self.apply)
                self.save()
            }
        }
    }

    /// 学到了多少：给设置页看
    public var learnedCount: Int {
        lock.lock()
        defer { lock.unlock() }
        return boost.values.reduce(0) { $0 + $1.values.filter { $0 > 0 }.count }
            + words.values.reduce(0) { $0 + $1.values.filter { $0.count >= Self.wordMinCount }.count }
    }

    /// 清空并删掉文件；键盘那边下次弹出时发现文件没了也会忘掉
    public func clear() {
        queue.sync {
            lock.lock()
            boost = [:]
            words = [:]
            extra = [:]
            unsaved = 0
            hadFile = false
            let dir = directory
            lock.unlock()
            Mode.allCases.forEach(apply)
            guard let dir else { return }
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(Self.boostFile))
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(Self.wordsFile))
        }
    }

    // MARK: - 用到解码里

    func extraDict(for mode: Mode) -> GlideTyping.Dict? {
        lock.lock()
        defer { lock.unlock() }
        return extra[mode]
    }

    private func rebuildExtraLocked() {
        extra = [:]
        for (m, map) in words {
            let list = map.filter { $0.value.count >= Self.wordMinCount }.sorted { $0.key < $1.key }
            if list.isEmpty { continue }
            extra[m] = GlideTyping.buildDict(
                codes: list.map { $0.key },
                outputs: list.map { $0.value.word },
                freq: list.map { 10.5 + 0.35 * Float(min($0.value.count, 8)) }
            )
        }
    }

    /// 把学到的加分对到词典的每一条上；词典重新载入后也要再来一次
    func apply(_ mode: Mode) {
        guard let glide else { return }
        lock.lock()
        let map = boost[mode] ?? [:]
        let mine = extra[mode]
        lock.unlock()
        for d in [glide.dict(for: mode), mine].compactMap({ $0 }) {
            if map.isEmpty { d.user = nil; continue }
            var arr = [Float](repeating: 0, count: d.codes.count)
            var any = false
            if let index = d.codeToIdx {
                for (code, v) in map { if let i = index[code] { arr[i] = v; any = true } }
            } else {
                for i in d.codes.indices { if let v = map[d.codes[i]] { arr[i] = v; any = true } }
            }
            d.user = any ? arr : nil
        }
    }

    // MARK: - 学习

    /// 只看路径，不看词频：`code` 和这条手势有多像。对不上返回 nil
    private func pathScore(_ g: GlideLearner.Gesture, _ code: String) -> Float? {
        guard let glide, code.count >= 2, code.allSatisfy({ $0 >= "a" && $0 <= "z" }) else { return nil }
        let one = GlideTyping.buildDict(codes: [code], outputs: [code], freq: [0])
        return glide.decode(xy: g.xy, count: g.count, geometry: g.geometry, mode: g.mode, dict: one, limit: 1).first?.score
    }

    public func fits(_ g: GlideLearner.Gesture, code: String) -> Bool {
        guard let s = pathScore(g, code) else { return false }
        let best = pathScore(g, g.best) ?? 0
        return s >= Self.fitFloor && s >= best - Self.fitGap
    }

    public func missed(_ g: GlideLearner.Gesture, code: String, word: String) {
        queue.async { [weak self] in
            guard let self, self.isConfigured else { return }
            self.learnMissed(g, code: code, word: word)
            self.apply(g.mode)
            self.save()
        }
    }

    public func typed(mode: Mode, code: String, word: String) {
        queue.async { [weak self] in
            guard let self, self.isConfigured else { return }
            if self.noteTyped(mode, code: code, word: word) {
                self.apply(mode)
                self.save()
            }
        }
    }

    private var isConfigured: Bool {
        lock.lock()
        defer { lock.unlock() }
        return directory != nil
    }

    private static func contains(_ d: GlideTyping.Dict, _ code: String) -> Bool {
        d.codeToIdx.map { $0[code] != nil } ?? d.codes.contains(code)
    }

    /// 加到下次同样的手势能排第一为止
    private func learnMissed(_ g: GlideLearner.Gesture, code: String, word: String) {
        guard let glide else { return }
        let mode = g.mode
        if !word.isEmpty, let d = glide.dict(for: mode), !Self.contains(d, code) {
            lock.lock()
            let count = words[mode]?[code]?.count ?? 0
            words[mode, default: [:]][code] = UserWord(word: word, count: max(count + 1, Self.wordMinCount))
            rebuildExtraLocked()
            lock.unlock()
        }
        let w = glide.freqWeight(for: mode)
        let now = glide.decode(xy: g.xy, count: g.count, geometry: g.geometry, mode: mode, limit: 12)
        let top = now.first { $0.code != code }
        let mine: Float
        if let hit = now.first(where: { $0.code == code }) {
            mine = hit.score
        } else if let path = pathScore(g, code) {
            mine = path + w * 8
        } else {
            return
        }
        let need = top.map { ($0.score - mine) / w + Self.lead } ?? 0
        lock.lock()
        let old = boost[mode]?[code] ?? 0
        boost[mode, default: [:]][code] = min(old + max(Self.step, need), Self.maxBoost)
        lock.unlock()
    }

    /// 点打出来的词。返回真表示攒够了，该让它生效并存盘
    private func noteTyped(_ mode: Mode, code: String, word: String) -> Bool {
        guard let d = glide?.dict(for: mode) else { return false }
        let known = Self.contains(d, code)
        lock.lock()
        defer { lock.unlock() }
        if known {
            let v = boost[mode]?[code] ?? 0
            if v < Self.typedMax { boost[mode, default: [:]][code] = min(v + Self.typedStep, Self.typedMax) }
        } else {
            let fine = mode == .english
                ? (3...16).contains(code.count)
                : (2...4).contains(word.count) && word.unicodeScalars.allSatisfy { $0.value >= 0x4E00 && $0.value <= 0x9FFF }
            if !fine { return false }
            let count = (words[mode]?[code]?.count ?? 0) + 1
            words[mode, default: [:]][code] = UserWord(word: word, count: count)
            if count == Self.wordMinCount { rebuildExtraLocked() }
        }
        unsaved += 1
        return unsaved >= Self.saveEvery
    }
}
