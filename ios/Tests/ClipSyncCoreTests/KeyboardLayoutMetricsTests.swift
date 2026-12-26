import CoreGraphics
import Foundation
import XCTest
@testable import ClipSyncCore

/// 校验键盘横竖屏/缩放几何度量、长按气泡四边防裁切、超长候选宽度上限及状态面板列数适配
final class KeyboardLayoutMetricsTests: XCTestCase {
    func testPortraitAndLandscapeMetricsAndHeightScale() {
        // 竖屏 100% 保持原真机校准尺寸
        let p100 = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 100)
        XCTAssertEqual(p100.rowHeight, 45)
        XCTAssertEqual(p100.rowGap, 9)
        XCTAssertEqual(p100.totalHeight, 249)
        XCTAssertEqual(4 * p100.numberRowHeight + 3 * p100.numberRowGap, p100.keyAreaTotalHeight, accuracy: 0.01)

        // 横屏收敛高度，避免挤占宿主输入框
        let l100 = KeyboardLayoutMetrics.metrics(isLandscape: true, heightScalePercent: 100)
        XCTAssertEqual(l100.rowHeight, 36)
        XCTAssertEqual(l100.rowGap, 5)
        XCTAssertEqual(l100.totalHeight, 201, accuracy: 0.001)
        XCTAssertLessThan(l100.totalHeight, p100.totalHeight)
        XCTAssertEqual(4 * l100.numberRowHeight + 3 * l100.numberRowGap, l100.keyAreaTotalHeight, accuracy: 0.01)

        // 翻译栏展开（让出顶部 72pt）：总高严格不变，按键压矮；横屏最多让出键区的 40%
        for land in [false, true] {
            let base = KeyboardLayoutMetrics.metrics(isLandscape: land, heightScalePercent: 100)
            let open = KeyboardLayoutMetrics.metrics(isLandscape: land, heightScalePercent: 100, reservedTop: 72)
            XCTAssertEqual(open.totalHeight, base.totalHeight, accuracy: 0.001)
            XCTAssertGreaterThan(open.reservedTop, 0)
            XCTAssertLessThan(open.rowHeight, base.rowHeight)
            XCTAssertGreaterThanOrEqual(open.keyAreaTotalHeight, base.keyAreaTotalHeight * 0.6 - 0.001)
            XCTAssertEqual(base.keyContentScale, 1)
            XCTAssertEqual(open.keyContentScale, open.rowHeight / base.rowHeight, accuracy: 0.001)
            XCTAssertEqual(4 * open.numberRowHeight + 3 * open.numberRowGap, open.keyAreaTotalHeight, accuracy: 0.01)
        }
        // 只调高度缩放、不压矮时，键帽内容不缩放
        XCTAssertEqual(KeyboardLayoutMetrics.metrics(isLandscape: true, heightScalePercent: 85).keyContentScale, 1)

        // 高度缩放范围 85% ~ 115% 与边界夹紧
        let p85 = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 50)
        XCTAssertEqual(p85.heightScalePercent, 85)
        XCTAssertLessThan(p85.totalHeight, p100.totalHeight)

        let p115 = KeyboardLayoutMetrics.metrics(isLandscape: false, heightScalePercent: 150)
        XCTAssertEqual(p115.heightScalePercent, 115)
        XCTAssertGreaterThan(p115.totalHeight, p100.totalHeight)
    }

    func testPopupPlacementNeverClipsAcrossScreenSizesAndEdges() {
        // iPhone mini 375pt, 普通 393pt, Pro Max 430pt, 单手模式 mini 307pt, 横屏 844x201
        let canvases: [CGRect] = [
            CGRect(x: 0, y: 0, width: 375, height: 249),
            CGRect(x: 0, y: 0, width: 393, height: 249),
            CGRect(x: 0, y: 0, width: 430, height: 249),
            CGRect(x: 0, y: 0, width: 307, height: 249),
            CGRect(x: 0, y: 0, width: 844, height: 201),
        ]

        for bounds in canvases {
            let triggers: [CGRect] = [
                // 左上角 Q 键
                CGRect(x: 6.7, y: 36, width: 31, height: 45),
                // 右上角 P 键
                CGRect(x: bounds.width - 37.7, y: 36, width: 31, height: 45),
                // 底行句号键（右侧）
                CGRect(x: bounds.width - 96, y: bounds.height - 45, width: 31, height: 45),
                // 顶栏撤销键（minY < 16 触发下方弹出）
                CGRect(x: 90, y: 0, width: 36, height: 32),
            ]
            for trigger in triggers {
                // 模拟 2 行声调气泡（宽 202, 高 96）与 8×2 句号面板（宽 316, 高 92）
                for (bw, bh) in [(CGFloat(202), CGFloat(96)), (CGFloat(316), CGFloat(92))] {
                    let placement = KeyboardLayoutMetrics.popupPlacement(
                        bubbleWidth: bw,
                        bubbleHeight: bh,
                        focusCenterX: bw / 2,
                        triggerFrame: trigger,
                        in: bounds
                    )
                    let f = placement.frame
                    XCTAssertGreaterThanOrEqual(f.minX, 4, "left clipped in \(bounds)")
                    XCTAssertLessThanOrEqual(f.maxX, bounds.width - 4 + 0.5, "right clipped in \(bounds)")
                    XCTAssertGreaterThanOrEqual(f.minY, 2, "top clipped in \(bounds)")
                    XCTAssertLessThanOrEqual(f.maxY, bounds.height - 2 + 0.5, "bottom clipped in \(bounds)")
                }

                let preview = KeyboardLayoutMetrics.previewBubbleFrame(keyFrame: trigger, in: bounds)
                XCTAssertGreaterThanOrEqual(preview.minX, 2)
                XCTAssertLessThanOrEqual(preview.maxX, bounds.width - 2 + 0.5)
                XCTAssertGreaterThanOrEqual(preview.minY, 2)
                XCTAssertLessThanOrEqual(preview.maxY, bounds.height - 2 + 0.5)
            }
        }
    }

    func testLongCandidateWidthClampingAndStatusColumns() {
        // 普通短词保持最小 40pt
        XCTAssertEqual(KeyboardLayoutMetrics.candidateBarItemWidth(rawWidth: 24, containerWidth: 350), 40)
        // 中等词原样展示
        XCTAssertEqual(KeyboardLayoutMetrics.candidateBarItemWidth(rawWidth: 120, containerWidth: 350), 120)
        // 超长候选（如长句或 URL）限制在候选栏宽度 72% 内，不独占整栏
        XCTAssertEqual(KeyboardLayoutMetrics.candidateBarItemWidth(rawWidth: 680, containerWidth: 350), 252)
        // 窄单手模式下至少保留 160pt 可读宽度
        XCTAssertEqual(KeyboardLayoutMetrics.candidateBarItemWidth(rawWidth: 500, containerWidth: 200), 160)

        // 状态面板列数：竖屏 2 列，横屏 >= 540pt 为 3 列
        XCTAssertEqual(KeyboardLayoutMetrics.statusPanelColumns(forWidth: 307), 2)
        XCTAssertEqual(KeyboardLayoutMetrics.statusPanelColumns(forWidth: 430), 2)
        XCTAssertEqual(KeyboardLayoutMetrics.statusPanelColumns(forWidth: 667), 3)
        XCTAssertEqual(KeyboardLayoutMetrics.statusPanelColumns(forWidth: 844), 3)
    }

    func testVerticalChoiceMenuPlacementMatchesAndroidAndNeverClips() {
        // 翻译面板展开后的竖屏（375×331）与横屏（844×283）
        let canvases: [CGRect] = [
            CGRect(x: 0, y: 0, width: 375, height: 331),
            CGRect(x: 0, y: 0, width: 393, height: 331),
            CGRect(x: 0, y: 0, width: 430, height: 331),
            CGRect(x: 0, y: 0, width: 844, height: 283),
        ]
        for bounds in canvases {
            // 原语言 / 目标语言胶囊位于翻译面板顶部第一行
            let srcTrigger = CGRect(x: bounds.midX - 96, y: 4, width: 64, height: 30)
            let dstTrigger = CGRect(x: bounds.midX + 32, y: 4, width: 64, height: 30)
            for trigger in [srcTrigger, dstTrigger] {
                let p = KeyboardLayoutMetrics.verticalChoiceMenuPlacement(
                    itemCount: 9,
                    maxTextWidth: 56,
                    triggerFrame: trigger,
                    in: bounds
                )
                XCTAssertTrue(p.belowTrigger)
                XCTAssertGreaterThanOrEqual(p.rowHeight, 24)
                XCTAssertLessThanOrEqual(p.rowHeight, 32)
                XCTAssertGreaterThanOrEqual(p.frame.minX, 4)
                XCTAssertLessThanOrEqual(p.frame.maxX, bounds.width - 4 + 0.5)
                XCTAssertGreaterThanOrEqual(p.frame.minY, trigger.maxY + 4 - 0.5)
                XCTAssertLessThanOrEqual(p.frame.maxY, bounds.height - 4 + 0.5)
            }
        }
    }

    func testSidePaddingOnlyMovesTheSides() {
        let base = KeyboardLayoutMetrics.metrics(isLandscape: false)
        let padded = KeyboardLayoutMetrics.metrics(isLandscape: false, sidePadding: 12)
        XCTAssertEqual(padded.sideInset, base.sideInset + 12)
        XCTAssertEqual(padded.numberSideInset, base.numberSideInset + 12)
        XCTAssertEqual(padded.totalHeight, base.totalHeight)
        XCTAssertEqual(KeyboardLayoutMetrics.metrics(isLandscape: false, sidePadding: 999).sideInset, base.sideInset + 40)
    }

    func testLanguageMenuStaysInsideTheKeyboard() {
        for h in [CGFloat(201), 249] {
            for n in 2...10 {
                let b = CGRect(x: 0, y: 0, width: 375, height: h)
                let p = KeyboardLayoutMetrics.verticalChoiceMenuPlacement(
                    itemCount: n, maxTextWidth: 60, triggerFrame: CGRect(x: 60, y: 6, width: 70, height: 28), in: b
                )
                XCTAssertTrue(b.contains(p.frame), "\(n) 种语言，键盘高 \(h)：\(p.frame)")
                XCTAssertGreaterThanOrEqual(p.rowHeight, 17)
            }
        }
    }

    func testT9AndNumberGridCornerRadiusRulesMatchAndroid() {
        // 九键默认方角（gridRadiusOverride = -1）：普通键、?123/回车（noPill）与左侧竖条均为 0，不受 26 键设置影响
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .t9, isPill: false, keyPillShape: true,
                letterRadiusOverride: 12, gridRadiusOverride: -1, keyHeight: 48, keyboardWidth: 393
            ),
            0
        )
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .t9, isPill: true, keyPillShape: true,
                letterRadiusOverride: 12, gridRadiusOverride: -1, keyHeight: 48, keyboardWidth: 393
            ),
            0
        )
        XCTAssertEqual(KeyboardLayoutMetrics.gridStripCornerRadius(gridRadiusOverride: -1, keyboardWidth: 393), 0)

        // 九键选「圆角」（gridRadiusOverride = 0）：所有键（含 ?123/回车）与左侧竖条统一 7pt（窄屏 <380 为 6pt）
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .t9, isPill: true, keyPillShape: true,
                letterRadiusOverride: -1, gridRadiusOverride: 0, keyHeight: 48, keyboardWidth: 393
            ),
            7
        )
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .t9, isPill: false, keyPillShape: true,
                letterRadiusOverride: -1, gridRadiusOverride: 0, keyHeight: 48, keyboardWidth: 375
            ),
            6
        )
        XCTAssertEqual(KeyboardLayoutMetrics.gridStripCornerRadius(gridRadiusOverride: 0, keyboardWidth: 393), 7)
        XCTAssertEqual(KeyboardLayoutMetrics.gridStripCornerRadius(gridRadiusOverride: 0, keyboardWidth: 375), 6)

        // 九键选「大圆角」（gridRadiusOverride = 12）：所有键（含 ?123/回车）与左侧竖条统一 12pt
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .t9, isPill: true, keyPillShape: true,
                letterRadiusOverride: -1, gridRadiusOverride: 12, keyHeight: 48, keyboardWidth: 393
            ),
            12
        )
        XCTAssertEqual(KeyboardLayoutMetrics.gridStripCornerRadius(gridRadiusOverride: 12, keyboardWidth: 393), 12)

        // 九宫格数字（对齐安卓 NumberKeyboard）：方角时返回/回车也是方角；圆角/大圆角时保留胶囊
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .numbers, isPill: true, keyPillShape: true,
                letterRadiusOverride: 0, gridRadiusOverride: -1, keyHeight: 48, keyboardWidth: 393
            ),
            0
        )
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .numbers, isPill: true, keyPillShape: true,
                letterRadiusOverride: 0, gridRadiusOverride: 0, keyHeight: 48, keyboardWidth: 393
            ),
            24
        )
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .numbers, isPill: false, keyPillShape: true,
                letterRadiusOverride: 0, gridRadiusOverride: 12, keyHeight: 48, keyboardWidth: 393
            ),
            12
        )

        // 26 键仍跟随 letterRadiusOverride 与 keyPillShape
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .regular, isPill: true, keyPillShape: true,
                letterRadiusOverride: 0, gridRadiusOverride: -1, keyHeight: 45, keyboardWidth: 393
            ),
            22.5
        )
        XCTAssertEqual(
            KeyboardLayoutMetrics.keyCornerRadius(
                surface: .regular, isPill: false, keyPillShape: true,
                letterRadiusOverride: 12, gridRadiusOverride: -1, keyHeight: 45, keyboardWidth: 393
            ),
            12
        )
    }
}
