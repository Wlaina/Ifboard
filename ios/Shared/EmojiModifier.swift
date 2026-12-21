import Foundation
#if canImport(CoreText) && canImport(UIKit)
import CoreText
import UIKit
#endif

/// 对齐安卓 `input/popup/EmojiModifier.kt` 的 Emoji 肤色修饰引擎：
/// - 识别所有 `EMOJI_MODIFIER_BASE` 码位（Swift 标准库 `Unicode.Scalar.Properties.isEmojiModifierBase`）
/// - 特例 1：基字符无 `EMOJI_PRESENTATION` 且后续紧跟 `U+FE0F`（VS-16）时，套用肤色自动去掉 `U+FE0F`
/// - 特例 2：`🧑‍🤝‍🧑`（`U+1F9D1 ZWJ U+1F91D ZWJ U+1F9D1`）中跳过 `U+1F91D` 握手本身的肤色修饰
/// - 可修饰基字符数为 1 或 2 时才生成变体（避免多成员家庭组合溢出）
enum EmojiSkinTone: String, CaseIterable, Identifiable {
    case `default` = ""
    case type1_2 = "🏻"
    case type3 = "🏼"
    case type4 = "🏽"
    case type5 = "🏾"
    case type6 = "🏿"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .default: return "默认黄色"
        case .type1_2: return "浅肤色 🏻"
        case .type3: return "较浅肤色 🏼"
        case .type4: return "中等肤色 🏽"
        case .type5: return "较深肤色 🏾"
        case .type6: return "深肤色 🏿"
        }
    }
}

enum EmojiModifier {
    private static let variationSelector16: UInt32 = 0xFE0F
    /// 特例 2：`🧑‍🤝‍🧑`
    private static let specialCase2: [UInt32] = [0x1F9D1, 0x200D, 0x1F91D, 0x200D, 0x1F9D1]

    private static let skinToneScalars: Set<UInt32> = [0x1F3FB, 0x1F3FC, 0x1F3FD, 0x1F3FE, 0x1F3FF]

    /// 去掉已有肤色修饰符，还原基础序列（避免对带肤色的历史记录重复叠加肤色）
    static func stripSkinTone(from emoji: String) -> String {
        var out = String.UnicodeScalarView()
        for scalar in emoji.unicodeScalars where !skinToneScalars.contains(scalar.value) {
            out.append(scalar)
        }
        return String(out)
    }

    private static func shouldSkipVS16(_ scalar: Unicode.Scalar) -> Bool {
        scalar.properties.isEmojiModifierBase && !scalar.properties.isEmojiPresentation
    }

    private static func analyze(_ emoji: String) -> (scalars: [Unicode.Scalar], modifiable: [Bool]) {
        let scalars = Array(emoji.unicodeScalars)
        var modifiable = scalars.map { $0.properties.isEmojiModifierBase }
        if scalars.count == specialCase2.count {
            var match = true
            for i in 0..<scalars.count where scalars[i].value != specialCase2[i] {
                match = false
                break
            }
            if match {
                modifiable[2] = false
            }
        }
        return (scalars, modifiable)
    }

    private static func isModifiable(_ modifiable: [Bool]) -> Bool {
        let count = modifiable.reduce(0) { $0 + ($1 ? 1 : 0) }
        return count == 1 || count == 2
    }

    private static func buildEmoji(scalars: [Unicode.Scalar], modifiable: [Bool], tone: EmojiSkinTone) -> String {
        var out = String.UnicodeScalarView()
        var i = 0
        while i < scalars.count {
            let s = scalars[i]
            out.append(s)
            if modifiable[i] {
                if tone != .default {
                    for ts in tone.rawValue.unicodeScalars {
                        out.append(ts)
                    }
                    if i + 1 < scalars.count,
                       scalars[i + 1].value == variationSelector16,
                       shouldSkipVS16(s) {
                        i += 1
                    }
                }
            }
            i += 1
        }
        return String(out)
    }

    /// 检查当前系统 Apple Color Emoji 字体是否将该序列渲染为单个合成字形（非拆散/缺字豆腐块）
    static func isSupportedBySystem(_ emoji: String) -> Bool {
        supportLock.lock()
        if let hit = supportMemo[emoji] {
            supportLock.unlock()
            return hit
        }
        supportLock.unlock()
        let ok = probeSystemSupport(emoji)
        supportLock.lock()
        supportMemo[emoji] = ok
        supportLock.unlock()
        return ok
    }

    /// 探测结果缓存：每个序列只排版一次（以前默认肤色不是「默认」时，每次打开表情面板都要重排几百次）
    private static var supportMemo: [String: Bool] = [:]
    private static let supportLock = NSLock()
    private static var memoSeeded = false
    private static let memoDefaultsKey = "ifboard.emoji.support_memo"

    /// 系统版本没变时，字体支持哪些表情也不会变：把上次探测的结果存下来，下次键盘进程直接用，不再排版一千多次
    private static var osStamp: String { ProcessInfo.processInfo.operatingSystemVersionString }

    /// 读回上次存下的探测结果（同一系统版本才用）；可在任意线程调用，只读一次
    static func seedPersistedSupportIfNeeded() {
        supportLock.lock()
        if memoSeeded {
            supportLock.unlock()
            return
        }
        memoSeeded = true
        supportLock.unlock()
        guard let d = UserDefaults.standard.dictionary(forKey: memoDefaultsKey),
              (d["os"] as? String) == osStamp,
              let memo = d["memo"] as? [String: Bool] else { return }
        supportLock.lock()
        for (k, v) in memo where supportMemo[k] == nil { supportMemo[k] = v }
        supportLock.unlock()
    }

    /// 把探测结果存起来（后台调用）
    static func persistSupportMemo() {
        supportLock.lock()
        let copy = supportMemo
        supportLock.unlock()
        guard !copy.isEmpty else { return }
        UserDefaults.standard.set(["os": osStamp, "memo": copy], forKey: memoDefaultsKey)
    }

    /// 只查缓存，不排版：没探测过返回 nil
    static func cachedSupport(_ emoji: String) -> Bool? {
        supportLock.lock()
        defer { supportLock.unlock() }
        return supportMemo[emoji]
    }
    #if canImport(UIKit)
    private static let probeFont = UIFont.systemFont(ofSize: 28)
    #endif

    private static func probeSystemSupport(_ emoji: String) -> Bool {
        #if canImport(CoreText) && canImport(UIKit)
        let attr = NSAttributedString(
            string: emoji,
            attributes: [.font: probeFont]
        )
        let line = CTLineCreateWithAttributedString(attr)
        let runs = CTLineGetGlyphRuns(line)
        let runCount = CFArrayGetCount(runs)
        var totalGlyphs = 0
        for idx in 0..<runCount {
            let run = unsafeBitCast(CFArrayGetValueAtIndex(runs, idx), to: CTRun.self)
            let count = CTRunGetGlyphCount(run)
            totalGlyphs += count
            if totalGlyphs > 1 {
                return false
            }
            var glyph: CGGlyph = 0
            CTRunGetGlyphs(run, CFRange(location: 0, length: 1), &glyph)
            if glyph == 0 {
                return false
            }
        }
        return totalGlyphs == 1
        #else
        return !emoji.isEmpty
        #endif
    }

    /// 返回套用默认肤色后的展示/提交文本（不可修饰或当前系统不支持该变体时原样返回）
    static func preferredTone(for emoji: String, tone: EmojiSkinTone) -> String {
        guard tone != .default else { return emoji }
        let base = stripSkinTone(from: emoji)
        let (scalars, modifiable) = analyze(base)
        guard isModifiable(modifiable) else { return emoji }
        let candidate = buildEmoji(scalars: scalars, modifiable: modifiable, tone: tone)
        return isSupportedBySystem(candidate) ? candidate : emoji
    }

    /// 返回长按弹出的肤色变体列表；若该 Emoji 不支持肤色修饰返回 nil
    /// - Parameter includeDefaultFirst: true 时始终返回全部 6 种肤色供选择（将当前已展示肤色排在最前便于直观切换）
    static func produceSkinTones(for emoji: String, excluding excludedTone: EmojiSkinTone? = nil) -> [String]? {
        let base = stripSkinTone(from: emoji)
        let (scalars, modifiable) = analyze(base)
        guard isModifiable(modifiable) else { return nil }
        let candidates = EmojiSkinTone.allCases
            .filter { tone in
                if let excludedTone, tone == excludedTone { return false }
                return true
            }
            .map { buildEmoji(scalars: scalars, modifiable: modifiable, tone: $0) }
            .filter { isSupportedBySystem($0) }
        return candidates.count >= 2 ? candidates : nil
    }
}
