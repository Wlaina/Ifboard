import XCTest

/// 在模拟器里用真的 Ifboard 键盘打字。键盘先由 ios-ui.yml 写进系统的键盘列表。
final class KeyboardUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() {
        continueAfterFailure = true
    }

    // MARK: 工具

    @discardableResult
    private func open(_ settings: String = "", kind: String = "text") -> XCUIElement {
        app.terminate()
        app.launchEnvironment = ["IFB_TYPING": kind, "IFB_SET": settings]
        app.launch()
        let field = self.field
        XCTAssertTrue(field.waitForExistence(timeout: 30), "输入框没出来")
        if !key("空格").waitForExistence(timeout: 12) {
            field.tap()
            XCTAssertTrue(key("空格").waitForExistence(timeout: 12), "Ifboard 键盘没弹出来")
        }
        usleep(1_200_000)
        return field
    }

    private var field: XCUIElement { app.descendants(matching: .any)["typing"].firstMatch }
    private var text: String { (field.value as? String) ?? "" }

    private func key(_ name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", name)).firstMatch
    }

    private func tap(_ names: String...) {
        for n in names {
            let k = key(n)
            guard k.exists else { XCTFail("没有这个键：\(n)"); return }
            k.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        }
    }

    private func type(_ s: String) {
        for c in s { tap(c == " " ? "空格" : String(c)) }
    }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func expect(_ want: String, _ note: String, line: UInt = #line) {
        usleep(500_000)
        XCTAssertEqual(text, want, note, line: line)
    }

    // MARK: 用例

    func testDump() {
        app.launchEnvironment = ["IFB_TYPING": "text"]
        app.launch()
        sleep(6)
        field.tap()
        sleep(4)
        shot("dump")
        let a = XCTAttachment(string: app.debugDescription)
        a.name = "tree"
        a.lifetime = .keepAlways
        add(a)
        print(app.debugDescription)
    }

    func testPinyin() {
        open()
        type("nihao")
        usleep(800_000)
        shot("pinyin")
        type(" ")
        expect("你好", "全拼")
    }
}
