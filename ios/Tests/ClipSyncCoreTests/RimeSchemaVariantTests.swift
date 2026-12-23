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

    func testResolveAllSchemaVariantsAndNormalizeBackWithoutPrefixCollision() {
        let all = RimeSchemaVariant.allPrecompiledSchemaIds
        // 8 全拼 + 7 种双拼 × 16（8 原始 + 8 展开）+ 3 种合键 × 8 + 9 种没有变体的 = 153
        XCTAssertEqual(all.count, 153)
        XCTAssertEqual(Set(all).count, 153)
        XCTAssertEqual(RimeSchemaVariant.resolveSchemaId(baseSchemaId: "t9", fuzzy: .default, flypyShowRawCode: false), "t9_f011")
        XCTAssertEqual(RimeSchemaVariant.resolveSchemaId(baseSchemaId: "ifb_pinyin_14", fuzzy: .none, flypyShowRawCode: false), "ifb_pinyin_14")
        XCTAssertEqual(RimeSchemaVariant.resolveSchemaId(baseSchemaId: "wubi86", fuzzy: .default, flypyShowRawCode: false), "wubi86")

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

        // 全部 7 种双拼（重点覆盖自然码 double_pinyin 作为其余方案名前缀的边界情况）
        for base in RimeSchemaVariant.allDoublePinyinBases {
            XCTAssertEqual(
                RimeSchemaVariant.resolveSchemaId(baseSchemaId: base, fuzzy: .default, flypyShowRawCode: true),
                "\(base)_f011"
            )
            XCTAssertEqual(
                RimeSchemaVariant.resolveSchemaId(baseSchemaId: base, fuzzy: .default, flypyShowRawCode: false),
                "\(base)_exp_f011"
            )
            XCTAssertEqual(
                RimeSchemaVariant.resolveSchemaId(baseSchemaId: base, fuzzy: .none, flypyShowRawCode: true),
                base
            )
            XCTAssertEqual(
                RimeSchemaVariant.resolveSchemaId(baseSchemaId: base, fuzzy: .none, flypyShowRawCode: false),
                "\(base)_exp"
            )

            // 从原始/展开/模糊音任意变体还原，必须精准还原到各自 base，不能被 double_pinyin 前缀误伤
            XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: base), base)
            XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "\(base)_f011"), base)
            XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "\(base)_exp"), base)
            XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "\(base)_exp_f111"), base)
            XCTAssertTrue(RimeSchemaVariant.isDoublePinyin("\(base)_exp_f011"))
        }

        // 显式断言 double_pinyin 不会吞掉 double_pinyin_mspy / sogou / abc / ziguang / jiajia / flypy
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin"), "double_pinyin")
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_exp_f101"), "double_pinyin")
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_mspy_exp_f011"), "double_pinyin_mspy")
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_sogou_f100"), "double_pinyin_sogou")
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_abc_exp"), "double_pinyin_abc")
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_ziguang_f111"), "double_pinyin_ziguang")
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_jiajia_exp_f001"), "double_pinyin_jiajia")

        // 未知或拼错的方案 ID 安全退回全拼 rime_ice
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_unknown"), "rime_ice")
        XCTAssertEqual(RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: "double_pinyin_f999"), "rime_ice")
        XCTAssertFalse(RimeSchemaVariant.isDoublePinyin("rime_ice_f011"))

        // 全部预编译 ID 都能还原到合法的基础方案，再解析回去仍落在集合内
        let validBases = Set([RimeSchemaVariant.baseRimeIce] + RimeSchemaVariant.allDoublePinyinBases
            + RimeSchemaVariant.mergedKeyBases + RimeSchemaVariant.plainSchemas)
        let allSet = Set(all)
        for sid in all {
            let base = RimeSchemaVariant.normalizedBaseSchemaId(fromVariant: sid)
            XCTAssertTrue(validBases.contains(base), "Unexpected base \(base) for \(sid)")
            if sid.hasPrefix("rime_ice") {
                XCTAssertEqual(base, "rime_ice")
            } else {
                XCTAssertTrue(sid == base || sid.hasPrefix("\(base)_exp") || sid.hasPrefix("\(base)_f"))
            }
            XCTAssertTrue(allSet.contains(sid))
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
