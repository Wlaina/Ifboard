import CoreGraphics
import Foundation
import XCTest
@testable import ClipSyncCore

/// 覆盖 1.7.7 Batch 1 补齐项与 Batch 2 全部纯逻辑策略单元测试
final class Batch1And2PoliciesTests: XCTestCase {

    // MARK: - Batch 1: #5 剪贴板 4 档列表模式

    func testClipboardListLayoutsMatchFourModes() {
        let auto = ClipboardListLayout.make(mode: .auto, panelWidth: 393)
        XCTAssertEqual(auto.columns, 2)
        XCTAssertEqual(auto.textLines, 4)
        XCTAssertFalse(auto.pinCentered)
        XCTAssertFalse(auto.fixedHeight)
        XCTAssertNil(auto.fixedTextHeight)

        let single = ClipboardListLayout.make(mode: .single, panelWidth: 393)
        XCTAssertEqual(single.columns, 1)
        XCTAssertEqual(single.textLines, 4)
        XCTAssertFalse(single.pinCentered)
        XCTAssertFalse(single.fixedHeight)

        let compact = ClipboardListLayout.make(mode: .compact, panelWidth: 393)
        XCTAssertEqual(compact.columns, 1)
        XCTAssertEqual(compact.textLines, 2)
        XCTAssertTrue(compact.pinCentered)
        XCTAssertTrue(compact.fixedHeight)
        XCTAssertEqual(compact.fixedTextHeight, 52)

        // 手机竖屏 3 列 3 行，横屏 / 平板按宽度自动增多列（最多 6 列）
        let gridPhone = ClipboardListLayout.make(mode: .compactGrid, panelWidth: 393)
        XCTAssertEqual(gridPhone.columns, 3)
        XCTAssertEqual(gridPhone.textLines, 3)
        XCTAssertFalse(gridPhone.pinCentered)
        XCTAssertTrue(gridPhone.fixedHeight)
        XCTAssertEqual(gridPhone.fixedTextHeight, 66)

        let gridWide = ClipboardListLayout.make(mode: .compactGrid, panelWidth: 844)
        XCTAssertGreaterThanOrEqual(gridWide.columns, 4)
        XCTAssertLessThanOrEqual(gridWide.columns, 6)

        // 面板未完成布局（宽度为 0）时单项宽度依然为正
        XCTAssertGreaterThan(gridPhone.itemWidth(panelWidth: 0), 0)
        XCTAssertGreaterThan(single.itemWidth(panelWidth: 393), auto.itemWidth(panelWidth: 393))
    }

    // MARK: - Batch 1: 1.7.6 上滑退格动作与九键回车位置

    func testBackspaceSwipeUpPrioritizesPinyinBeforeClearingField() {
        XCTAssertEqual(
            BackspaceSwipeUpAction.decide(hasPendingKeys: true, isComposing: false, hasTranslateContent: true),
            .clearPendingKeys
        )
        XCTAssertEqual(
            BackspaceSwipeUpAction.decide(hasPendingKeys: false, isComposing: true, hasTranslateContent: true),
            .clearComposing
        )
        XCTAssertEqual(
            BackspaceSwipeUpAction.decide(hasPendingKeys: false, isComposing: false, hasTranslateContent: true),
            .clearTranslate
        )
        XCTAssertEqual(
            BackspaceSwipeUpAction.decide(hasPendingKeys: false, isComposing: false, hasTranslateContent: false),
            .clearField
        )
        XCTAssertEqual(T9ReturnPosition.allCases, [.bottomRight, .row3])
    }

    // MARK: - Batch 1: #14 远端截图与补发策略

    func testRemoteClipApplyPolicyHandlesScreenshotsAndReplays() {
        let now: Int64 = 1_700_000_000_000
        let lastTs: Int64 = now - 60_000

        // 1. 新截图（非补发、2 分钟内、较新、开关开）-> 面板 + 系统剪贴板
        XCTAssertEqual(
            RemoteClipApplyPolicy.decide(
                isScreenshot: true,
                isReplay: false,
                isQuiet: false,
                clipTs: now - 10_000,
                lastClipTs: lastTs,
                nowMs: now,
                screenshotToClipboardEnabled: true,
                allowWritePasteboard: true
            ),
            .panelAndPasteboard
        )

        // 2. 开关关闭 -> 截图只进面板
        XCTAssertEqual(
            RemoteClipApplyPolicy.decide(
                isScreenshot: true,
                isReplay: false,
                isQuiet: false,
                clipTs: now - 10_000,
                lastClipTs: lastTs,
                nowMs: now,
                screenshotToClipboardEnabled: false,
                allowWritePasteboard: true
            ),
            .panelOnly
        )

        // 3. 超过 2 分钟的截图 -> 只进面板，不覆写系统剪贴板
        XCTAssertEqual(
            RemoteClipApplyPolicy.decide(
                isScreenshot: true,
                isReplay: false,
                isQuiet: false,
                clipTs: now - RemoteClipApplyPolicy.screenshotFreshWindowMs - 5_000,
                lastClipTs: now - 600_000,
                nowMs: now,
                screenshotToClipboardEnabled: true,
                allowWritePasteboard: true
            ),
            .panelOnly
        )

        // 4. 补发的截图 -> 即使较新也只进面板
        XCTAssertEqual(
            RemoteClipApplyPolicy.decide(
                isScreenshot: true,
                isReplay: true,
                isQuiet: false,
                clipTs: now - 5_000,
                lastClipTs: lastTs,
                nowMs: now,
                screenshotToClipboardEnabled: true,
                allowWritePasteboard: true
            ),
            .panelOnly
        )

        // 5. 补发旧内容（30 分钟内且 clipTs <= lastClipTs）-> 只进面板不丢弃
        XCTAssertEqual(
            RemoteClipApplyPolicy.decide(
                isScreenshot: false,
                isReplay: true,
                isQuiet: false,
                clipTs: lastTs - 30_000,
                lastClipTs: lastTs,
                nowMs: now,
                screenshotToClipboardEnabled: true,
                allowWritePasteboard: true
            ),
            .panelOnly
        )

        // 6. 超过 30 分钟有效期 -> 忽略
        XCTAssertEqual(
            RemoteClipApplyPolicy.decide(
                isScreenshot: false,
                isReplay: false,
                isQuiet: false,
                clipTs: now - 31 * 60 * 1000,
                lastClipTs: 0,
                nowMs: now,
                screenshotToClipboardEnabled: true,
                allowWritePasteboard: true
            ),
            .ignore
        )

        // 7. 批量复制中的非最后一条（quiet）-> 只进面板
        XCTAssertEqual(
            RemoteClipApplyPolicy.decide(
                isScreenshot: false,
                isReplay: false,
                isQuiet: true,
                clipTs: now - 1_000,
                lastClipTs: lastTs,
                nowMs: now,
                screenshotToClipboardEnabled: true,
                allowWritePasteboard: true
            ),
            .panelOnly
        )
    }

    // MARK: - Batch 2: #10–#12 更新提醒红点/横幅/跳过版本

    func testUpdateReminderPolicyComparisonAndSkipVersion() {
        XCTAssertTrue(UpdateReminderPolicy.compareSemVer("v1.7.8", isNewerThan: "1.7.7"))
        XCTAssertTrue(UpdateReminderPolicy.compareSemVer("1.8.0", isNewerThan: "1.7.9"))
        XCTAssertFalse(UpdateReminderPolicy.compareSemVer("1.7.7", isNewerThan: "1.7.7"))
        XCTAssertFalse(UpdateReminderPolicy.compareSemVer("1.7.6", isNewerThan: "1.7.7"))

        // 新版本且未跳过 -> 返回展示版本号
        XCTAssertEqual(
            UpdateReminderPolicy.visibleVersion(
                foundVersion: "v1.7.8",
                currentVersion: "1.7.7",
                skippedVersion: "",
                autoCheckEnabled: true
            ),
            "1.7.8"
        )
        // 用户跳过了 1.7.8 -> 不再提示
        XCTAssertNil(
            UpdateReminderPolicy.visibleVersion(
                foundVersion: "1.7.8",
                currentVersion: "1.7.7",
                skippedVersion: "v1.7.8",
                autoCheckEnabled: true
            )
        )
        // 发布更新版本 1.7.9 -> 自动重新提示
        XCTAssertEqual(
            UpdateReminderPolicy.visibleVersion(
                foundVersion: "1.7.9",
                currentVersion: "1.7.7",
                skippedVersion: "1.7.8",
                autoCheckEnabled: true
            ),
            "1.7.9"
        )
        // 关闭自动检查更新 -> 不提示
        XCTAssertNil(
            UpdateReminderPolicy.visibleVersion(
                foundVersion: "1.7.9",
                currentVersion: "1.7.7",
                skippedVersion: "",
                autoCheckEnabled: false
            )
        )
        XCTAssertEqual(
            UpdateReminderPolicy.releaseURLString(for: "v1.7.8"),
            "https://github.com/Wlaina/Ifboard/releases/tag/v1.7.8"
        )
    }

    // MARK: - Batch 2: 候选字号与粗细

    func testCandidateFontMetricsClampingAndDefaults() {
        XCTAssertEqual(CandidateFontMetrics.clampedSize(8), CandidateFontMetrics.minSize)
        XCTAssertEqual(CandidateFontMetrics.clampedSize(40), CandidateFontMetrics.maxSize)
        XCTAssertEqual(CandidateFontMetrics.clampedSize(20), 20)
        // 默认 20pt 保持老用户 11pt 注释与 42pt 网格行高不变
        XCTAssertEqual(CandidateFontMetrics.commentSize(for: 20), 11)
        XCTAssertEqual(CandidateFontMetrics.gridRowHeight(for: 20), 42)
        // 大字号时展开网格自动增高避免裁切
        XCTAssertGreaterThan(CandidateFontMetrics.gridRowHeight(for: 26), 42)
        XCTAssertEqual(CandidateFontWeight.allCases, [.light, .regular, .medium, .semibold])
    }

    // MARK: - Batch 2: 拆分符号/数字键与 #9 形状

    func testSplitSymbolNumberOrderAndCornerShapes() {
        let defOrder = SplitSymbolNumberLayout.order(swapped: false)
        XCTAssertEqual(defOrder.left, .symbols)
        XCTAssertEqual(defOrder.right, .numbers)
        XCTAssertEqual(defOrder.left.label, "符")
        XCTAssertEqual(defOrder.right.label, "123")

        let swapped = SplitSymbolNumberLayout.order(swapped: true)
        XCTAssertEqual(swapped.left, .numbers)
        XCTAssertEqual(swapped.right, .symbols)

        // 跟随圆角与胶囊形
        XCTAssertEqual(SplitKeyShape.follow.cornerSpec(isLeftKey: true).isPill, false)
        XCTAssertNil(SplitKeyShape.follow.cornerSpec(isLeftKey: true).mask)
        XCTAssertEqual(SplitKeyShape.pill.cornerSpec(isLeftKey: true).isPill, true)
        XCTAssertEqual(SplitKeyShape.pill.cornerSpec(isLeftKey: false).isPill, true)

        // #9 仅左圆 / 仅外侧底角圆
        XCTAssertEqual(SplitKeyShape.leftRounded.cornerSpec(isLeftKey: true).mask, [.topLeft, .bottomLeft])
        XCTAssertEqual(SplitKeyShape.leftRounded.cornerSpec(isLeftKey: false).mask, [])
        XCTAssertEqual(SplitKeyShape.outerBottomRounded.cornerSpec(isLeftKey: true).mask, [.bottomLeft])
        XCTAssertEqual(SplitKeyShape.outerBottomRounded.cornerSpec(isLeftKey: false).mask, [])
    }

    // MARK: - Batch 2: 美/英紧凑布局 (#21) 与外语词典备用源

    func testCompactEnglishLayoutsAndDictBackupMirrors() {
        let usCompact = KeyboardCatalog.findLayout("en_compact")
        let ukCompact = KeyboardCatalog.findLayout("en_gb_compact")
        XCTAssertNotNil(usCompact)
        XCTAssertNotNil(ukCompact)
        XCTAssertEqual(usCompact?.isCompact, true)
        XCTAssertEqual(ukCompact?.isCompact, true)
        XCTAssertEqual(KeyboardCatalog.findLayout("en_qwerty")?.isCompact, false)
        XCTAssertTrue(KeyboardCatalog.isEnglishLayout("en_compact"))
        XCTAssertTrue(KeyboardCatalog.isEnglishLayout("en_gb_compact"))

        let esPack = LanguageDictManager.packs["es"]
        XCTAssertNotNil(esPack)
        XCTAssertGreaterThanOrEqual(esPack?.urls.count ?? 0, 4)
        XCTAssertTrue(esPack?.urls.contains(where: { $0.contains("raw.githubusercontent.com") }) == true)
        XCTAssertTrue(esPack?.urls.contains(where: { $0.contains("cdn.jsdelivr.net") }) == true)
        XCTAssertTrue(esPack?.urls.contains(where: { $0.contains("fastly.jsdelivr.net") }) == true)
        XCTAssertTrue(esPack?.urls.contains(where: { $0.contains("gcore.jsdelivr.net") }) == true)
    }

    // MARK: - Batch 2: 模糊音「原音优先」

    func testFuzzyExactFirstPromotesExactMatchesOnlyWhenEnabled() {
        let raw: [FuzzyExactFirstPolicy.Candidate] = [
            .init(text: "认证", fullPinyin: "ren zheng"),
            .init(text: "认真", fullPinyin: "ren zhen"),
            .init(text: "人证", fullPinyin: "ren zheng"),
            .init(text: "任真", fullPinyin: "ren zhen"),
        ]
        // 默认关闭：原顺序不变
        XCTAssertEqual(
            FuzzyExactFirstPolicy.reorderFullPinyin(raw, typedRaw: "renzhen", enabled: false).map(\.text),
            ["认证", "认真", "人证", "任真"]
        )
        // 开启后：原音「ren zhen」提到模糊音「ren zheng」之前，且各自内部顺序保持不变
        XCTAssertEqual(
            FuzzyExactFirstPolicy.reorderFullPinyin(raw, typedRaw: "renzhen", enabled: true).map(\.text),
            ["认真", "任真", "认证", "人证"]
        )
    }
}
