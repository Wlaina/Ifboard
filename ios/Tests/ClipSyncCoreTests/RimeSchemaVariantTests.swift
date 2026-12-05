import Foundation
import XCTest
@testable import ClipSyncCore

/// 校验模糊音与双拼原始/全拼展开变体解析，以及双拼滑行预览格式化
final class RimeSchemaVariantTests: XCTestCase {
    func testDefaultFuzzyOptionsMatchUserHabit() {
        let def = FuzzyPinyinOptions.default
        XCTAssertFalse(def.zhChSh)
        XCTAssertTrue(def.enEng)
        XCTAssertTrue(def.inIng)
        XCTAssertTrue(def.isAnyEnabled)
        XCTAssertEqual(def.variantSuffix, "_f011")
        XCTAssertEqual(def.shortSummary, "en/eng·in/ing")

        XCTAssertFalse(FuzzyPinyinOptions.none.isAnyEnabled)
        XCTAssertEqual(FuzzyPinyinOptions.none.variantSuffix, "")
        XCTAssertEqual(FuzzyPinyinOptions.none.shortSummary, "关")
    }

    func testResolveAll24SchemaVariantsAndNormalizeBack() {
        let all = RimeSchemaVariant.allPrecompiledSchemaIds
        XCTAssertEqual(all.count, 24)
        XCTAssertEqual(Set(all).count, 24)

        // 默认冷启动首选变体（全拼 + en/eng + in/ing）
        XCTAssertEqual(
            RimeSchemaVariant.resolveSchemaId(
                baseSchemaId: "rime_ice",
                fuzzy: .default,
                flypyShowRawCode: true
            ),
            "rime_ice_f011"
        )
        XCTAssertEqual(RimeSchemaVariant.defaultFirstSchemaId, "rime_ice_f011")

        // 双拼默认显示原始字母
        XCTAssertEqual(
            RimeSchemaVariant.resolveSchemaId(
                baseSchemaId: "double_pinyin_flypy",
                fuzzy: .default,
                flypyShowRawCode: true
            ),
            "double_pinyin_flypy_f011"
        )
        // 双拼关闭原始字母 -> 共享 prism 的 _exp 变体
        XCTAssertEqual(
            RimeSchemaVariant.resolveSchemaId(
                baseSchemaId: "double_pinyin_flypy",
                fuzzy: .default,
                flypyShowRawCode: false
            ),
            "double_pinyin_flypy_exp_f011"
        )
        // 模糊音全关
        XCTAssertEqual(
            RimeSchemaVariant.resolveSchemaId(
                baseSchemaId: "double_pinyin_flypy",
                fuzzy: .none,
                flypyShowRawCode: true
            ),
            "double_pinyin_flypy"
        )
        XCTAssertEqual(
            RimeSchemaVariant.resolveSchemaId(
                baseSchemaId: "double_pinyin_flypy",
                fuzzy: .none,
                flypyShowRawCode: false
            ),
            "double_pinyin_flypy_exp"
        )
        // 全部变体都能准确还原为逻辑方案名（不污染状态面板显示）
        for sid in all {
            let base = RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: sid)
            if sid.hasPrefix("double_pinyin_flypy") {
                XCTAssertEqual(base, "double_pinyin_flypy")
            } else {
                XCTAssertEqual(base, "rime_ice")
            }
        }
    }

    func testFlypyGlidePreviewFormattingRawAndExpanded() {
        // 原始模式：直接按双拼两键分隔显示原始字母
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "ksjm", showRawCode: true), "ks jm")
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "nihc", showRawCode: true), "ni hc")
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "ksj", showRawCode: true), "ks j")

        // 展开全拼模式：与 double_pinyin_flypy.schema.yaml preedit_format 对齐
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "ksjm", showRawCode: false), "kong jian")
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "nihc", showRawCode: false), "ni hao")
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "vsgo", showRawCode: false), "zhong guo")
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "aaah", showRawCode: false), "a ang")
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "vbug", showRawCode: false), "zhin sheng")
        XCTAssertEqual(FlypyPreeditFormatter.formatGlidePreview(code: "", showRawCode: true), "")
    }
}
