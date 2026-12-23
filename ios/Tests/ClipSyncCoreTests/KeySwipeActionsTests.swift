import Foundation
import XCTest
@testable import ClipSyncCore

/// 校验按键下滑动作的序列化往返、转义字符、坏数据忽略与总开关行为
final class KeySwipeActionsTests: XCTestCase {
    func testSerializeAndParseRoundTripCommandsAndEscapedText() {
        let input: [Character: KeySwipeBinding] = [
            "z": .command(.undo),
            "x": .command(.cut),
            "c": .command(.copy),
            "v": .command(.paste),
            "a": .command(.lineStart),
            "e": .command(.lineEnd),
            "t": .command(.toggleAscii),
            "q": .text("第一行\n第二行\\带反斜杠=和text:前缀"),
            "w": .text("hello@example.com"),
        ]

        let raw = KeySwipeActions.serialize(input)
        // 序列化必须按字母升序排列
        let lines = raw.split(separator: "\n")
        XCTAssertEqual(lines.count, input.count)
        XCTAssertTrue(lines[0].hasPrefix("a="))
        XCTAssertTrue(lines.last?.hasPrefix("z=") == true)

        let parsed = KeySwipeActions.parse(raw)
        XCTAssertEqual(parsed, input)

        // 兼容 CRLF 换行
        let crlfRaw = raw.replacingOccurrences(of: "\n", with: "\r\n")
        XCTAssertEqual(KeySwipeActions.parse(crlfRaw), input)

        // 自定义文字里粘贴进来的 CRLF 也要能存下来，统一成 \n
        XCTAssertEqual(
            KeySwipeActions.parse(KeySwipeActions.serialize(["q": .text("甲\r\n乙")])),
            ["q": .text("甲\n乙")]
        )
    }

    func testKeysWithoutActionCanDoNothing() {
        let map: [Character: KeySwipeBinding] = ["c": .command(.copy)]
        XCTAssertNil(KeySwipeActions.effectiveBinding(for: "q", enabled: true, bindings: map))
        XCTAssertEqual(KeySwipeActions.effectiveBinding(for: "q", enabled: true, bindings: map, restSilent: true), .command(.none))
        XCTAssertEqual(KeySwipeActions.effectiveBinding(for: "c", enabled: true, bindings: map, restSilent: true), .command(.copy))
        XCTAssertNil(KeySwipeActions.effectiveBinding(for: "q", enabled: false, bindings: map, restSilent: true))
    }

    func testAllCommandsRoundTripIndividually() {
        let letters = Array("abcdefghijklmnopqrstuvwxyz")
        var map: [Character: KeySwipeBinding] = [:]
        for (idx, cmd) in KeySwipeCommand.allCases.enumerated() {
            map[letters[idx]] = .command(cmd)
        }
        let parsed = KeySwipeActions.parse(KeySwipeActions.serialize(map))
        XCTAssertEqual(parsed, map)
    }

    func testParseIgnoresUnknownCommandsAndMalformedLinesSafely() {
        let badRaw = """
        # comment line
        a=select_all
        f=floating
        v=voice
        c=copy
        z=undo
        q=text:
        A=paste
        1=copy
        ab=copy
        noequals
        x=
        k=unknown_future_action_v99
        m=text:ok\\nline2
        """

        let parsed = KeySwipeActions.parse(badRaw)
        XCTAssertEqual(parsed.count, 3)
        XCTAssertEqual(parsed["c"], .command(.copy))
        XCTAssertEqual(parsed["z"], .command(.undo))
        XCTAssertEqual(parsed["m"], .text("ok\nline2"))
        // iOS 不支持的平台专属命令必须被忽略
        XCTAssertNil(parsed["a"])
        XCTAssertNil(parsed["f"])
        XCTAssertNil(parsed["v"])
        XCTAssertNil(parsed["q"])
        XCTAssertNil(parsed["k"])
    }

    func testDisabledMasterSwitchPreservesMapButDisablesEffectiveBindings() {
        let bindings = KeySwipeActions.recommended
        XCTAssertFalse(bindings.isEmpty)
        XCTAssertEqual(KeySwipeActions.parse(KeySwipeActions.serialize(bindings)), bindings)

        // 总开关关闭时，所有字母键均返回 nil（照旧输入默认符号）
        for (letter, _) in bindings {
            XCTAssertNil(KeySwipeActions.effectiveBinding(for: letter, enabled: false, bindings: bindings))
        }
        // 总开关打开时生效（大小写无关）
        XCTAssertEqual(
            KeySwipeActions.effectiveBinding(for: "C", enabled: true, bindings: bindings),
            .command(.copy)
        )
        XCTAssertEqual(
            KeySwipeActions.effectiveBinding(for: "v", enabled: true, bindings: bindings),
            .command(.paste)
        )
        XCTAssertNil(KeySwipeActions.effectiveBinding(for: "p", enabled: true, bindings: bindings))
    }

    func testShortDisplayTextTruncationAndDefaultSymbols() {
        XCTAssertEqual(KeySwipeBinding.command(.copy).short, "复制")
        XCTAssertEqual(KeySwipeBinding.text("哈哈").short, "哈哈")
        XCTAssertEqual(KeySwipeBinding.text("1234").short, "1234")
        XCTAssertEqual(KeySwipeBinding.text("12345").short, "123…")
        XCTAssertEqual(KeySwipeBinding.text("第一行\n第二行超长文本").short, "第一行")

        // 默认符号表覆盖全部 26 个字母
        XCTAssertEqual(KeySwipeActions.defaultSymbols.count, 26)
        for c in "abcdefghijklmnopqrstuvwxyz" {
            XCTAssertNotNil(KeySwipeActions.defaultSymbols[c])
        }
    }
}
