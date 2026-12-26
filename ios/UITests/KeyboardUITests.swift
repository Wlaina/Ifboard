import XCTest

/// 在模拟器里用真的 Ifboard 键盘打字。键盘先由 ios-ui.yml 写进系统的键盘列表。
final class KeyboardUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() {
        continueAfterFailure = true
    }

    // MARK: 工具

    @discardableResult
    private func open(_ settings: String = "", kind: String = "text", completions: String? = nil) -> XCUIElement {
        app.terminate()
        var env = ["IFB_TYPING": kind, "IFB_SET": settings]
        if let completions { env["IFB_COMPLETIONS"] = completions }
        app.launchEnvironment = env
        app.launch()
        let field = self.field
        XCTAssertTrue(field.waitForExistence(timeout: 30), "输入框没出来")
        if kind == "web" { field.tap() } // 网页里的输入框要点了才弹键盘
        // 刚装好第一次弹出时，系统会先顶上自带键盘，它也有「空格」；中英切换键只有 Ifboard 有
        if !ours.waitForExistence(timeout: 20) {
            field.tap()
            if !ours.waitForExistence(timeout: 10) {
                app.terminate()
                app.launch()
                XCTAssertTrue(ours.waitForExistence(timeout: 30), "Ifboard 键盘没弹出来")
            }
        }
        usleep(1_200_000)
        return field
    }

    private var field: XCUIElement { app.descendants(matching: .any)["typing"].firstMatch }
    private var ours: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label IN {'切换到英文', '切换到中文'}")).firstMatch
    }
    private var text: String { (field.value as? String) ?? "" }

    private func key(_ name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", name)).firstMatch
    }

    /// 同名的键全部列出来，从左到右（分开后有两个 G、两个 V）
    private func keys(_ name: String) -> [XCUIElement] {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", name)).allElementsBoundByIndex
            .sorted { $0.frame.minX < $1.frame.minX }
    }

    private func tap(_ names: String...) {
        for n in names {
            let k = key(n)
            guard k.waitForExistence(timeout: 4) else { XCTFail("没有这个键：\(n)"); return }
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

    /// 候选栏单次点按应立刻上屏，不需要点两下或等一会
    func testSingleTapCandidateCommitsImmediately() {
        open()
        type("nihao")
        let cand = app.staticTexts["你好"].firstMatch
        XCTAssertTrue(cand.waitForExistence(timeout: 4), "候选栏没出现「你好」")
        cand.tap()
        expect("你好", "点一下候选词就应该立刻上屏")
    }

    /// 快捷短语（个人补全词条）在全拼、双拼、九键与英文模式下打出触发字母都应出现在候选栏
    func testPersonalCompletionsAcrossModes() {
        let entries = "mail = user01@example.com\\ndz = 北京市朝阳区\\n"

        // 全拼
        open("", completions: entries)
        type("mail")
        let emailCand = app.staticTexts["user01@example.com"].firstMatch
        XCTAssertTrue(emailCand.waitForExistence(timeout: 4), "全拼输入 mail 没出现快捷短语")
        emailCand.tap()
        expect("user01@example.com", "全拼点选快捷短语应原样上屏")

        // 小鹤双拼
        open("ifboard.rime.schema_id=double_pinyin_flypy", completions: entries)
        type("dz")
        let addrCand = app.staticTexts["北京市朝阳区"].firstMatch
        XCTAssertTrue(addrCand.waitForExistence(timeout: 4), "双拼输入 dz 没出现快捷短语")
        addrCand.tap()
        expect("北京市朝阳区", "双拼点选快捷短语应上屏")

        // 九键（39 -> dz）
        open("ifboard.rime.schema_id=t9", completions: entries)
        tap("3，DEF", "9，WXYZ")
        let t9Cand = app.staticTexts["北京市朝阳区"].firstMatch
        XCTAssertTrue(t9Cand.waitForExistence(timeout: 4), "九键输入 39 没出现 dz 快捷短语")
        t9Cand.tap()
        expect("北京市朝阳区", "九键点选快捷短语应上屏")

        // 英文模式（即便输入框关闭了 autocorrectionType 也应提示快捷短语）
        open("ifboard.rime.ascii_mode=true", completions: entries)
        type("mail")
        let enCand = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'user01@example.com'")).firstMatch
        XCTAssertTrue(enCand.waitForExistence(timeout: 4), "英文模式输入 mail 没出现快捷短语")
        enCand.tap()
        expect("user01@example.com", "英文模式点选快捷短语应替换触发字母并原样上屏")
    }

    /// 九键按键形状：默认方角，切换圆角 / 大圆角后正常显示与打字
    func testT9GridKeyShapes() {
        for (shape, label) in [("square", "方角"), ("rounded", "圆角"), ("round", "大圆角")] {
            open("ifboard.rime.schema_id=t9|ifboard.theme.grid_key_shape=\(shape)")
            shot("九键-\(label)")
            tap("6，MNO", "4，GHI", "4，GHI", "2，ABC", "6，MNO")
            usleep(600_000)
            tap("空格")
            expect("你好", "九键\(label)下应正常打字")
        }
    }

    /// 每种字母键盘：键在不在、能不能打出字，并留一张截图
    private func board(_ schema: String, _ keys: [String], want: String, line: UInt = #line) {
        open("ifboard.rime.schema_id=\(schema)")
        shot("\(schema)-空")
        for k in keys { tap(k) }
        usleep(800_000)
        shot("\(schema)-输入中")
        if text != want { tap("空格") }
        expect(want, schema, line: line)
    }

    func testT9() {
        board("t9", ["6，MNO", "4，GHI", "4，GHI", "2，ABC", "6，MNO"], want: "你好")
        // 左列点选音节：94664 → zhong
        tap("9，WXYZ", "4，GHI", "6，MNO", "6，MNO", "4，GHI")
        usleep(600_000)
        tap("zhong")
        usleep(600_000)
        shot("t9-选了音节")
        tap("重输")
        expect("你好", "重输应该清掉编码")
    }

    /// 从九键换到别的方案以后，还能再换回来，换几次都行
    func testT9StaysInSwitchList() {
        open("ifboard.rime.schema_id=t9|ifboard.kb.lang_switch_behavior=toggle_schema")
        let t9 = "6，MNO"
        for round in 1...2 {
            XCTAssertTrue(key(t9).waitForExistence(timeout: 4), "第 \(round) 轮：没回到九键")
            for _ in 0..<3 {
                ours.tap()
                usleep(900_000)
                if key(t9).exists { break }
                XCTAssertTrue(key("q").exists, "第 \(round) 轮：应该是 26 键")
            }
        }
        XCTAssertTrue(key(t9).exists, "九键从切换列表里消失了")
    }

    func testPinyin14() { board("ifb_pinyin_14", ["BN", "UI", "GH", "AS", "OP"], want: "你好") }
    func testPinyin18() { board("ifb_pinyin_18", ["BN", "IO", "H", "A", "IO"], want: "你好") }
    func testZhuyin() { board("bopomofo", ["ㄋ", "ㄧ", "ˇ", "ㄏ", "ㄠ", "ˇ"], want: "你好") }
    func testCangjie() { board("cangjie5", ["日", "月"], want: "明") }
    func testWubi() { board("wubi86", ["w", "q", "v", "b"], want: "你好") }
    func testStroke() { board("stroke", ["横"], want: "一") }
    func testJyutping() { board("jyut6ping3", ["n", "e", "i", "h", "o", "u"], want: "你好") }
    func testMoqi() { board("ifb_moqi_xh", ["n", "i", "h", "c"], want: "你好") }
    func testLuna() { board("luna_pinyin", ["n", "i", "h", "a", "o"], want: "你好") }

    // MARK: 手势和自动补全

    /// 从一个键按住滑到旁边（点数），再松手
    private func drag(_ name: String, dx: CGFloat, dy: CGFloat = 0) {
        let a = key(name).coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        a.press(forDuration: 0.03, thenDragTo: a.withOffset(CGVector(dx: dx, dy: dy)))
    }

    /// 在键上按偏一点；0.5 是正中，超过 1 就按到旁边的键上了
    private func tap(_ name: String, at x: CGFloat) {
        key(name).coordinate(withNormalizedOffset: CGVector(dx: x, dy: 0.5)).tap()
    }

    /// 按住空格移过光标以后，接着打拼音，候选栏要照常出来、点得上
    func testCandidatesAfterCursorPad() {
        func pad(_ dx: CGFloat, hold: TimeInterval = 0.9) {
            let a = key("空格").coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            a.press(forDuration: hold, thenDragTo: a.withOffset(CGVector(dx: dx, dy: 0)))
        }
        func check(_ note: String, _ word: String? = "你") {
            usleep(700_000)
            shot(note)
            print("光标后候选 \(note)：输入框=\(text)")
            let menu = key("打开功能面板")
            XCTAssertFalse(menu.exists && menu.isHittable, "\(note)：候选栏没了")
            guard let word else { return }
            let c = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", word)).firstMatch
            XCTAssertTrue(c.waitForExistence(timeout: 3), "\(note)：候选栏里没有「\(word)」")
        }
        for kind in ["text", "web"] {
            let flypy = "ifboard.rime.schema_id=double_pinyin_flypy"
            // 没在打字时移光标，马上接着打
            open(flypy, kind: kind)
            type("nihc ")
            pad(-24)
            type("ni")
            check("\(kind) 移到中间再打")
            type(" ")
            // 按住了但没滑
            pad(0)
            type("ni")
            check("\(kind) 只按住不滑")
            type(" ")
            // 不按住，直接在空格上划
            pad(-24, hold: 0.03)
            type("ni")
            check("\(kind) 直接划空格再打")
            // 打完就往右划：引擎的方向键到了末尾会绕回最前面，候选就空了
            for n in 1...2 {
                open(flypy, kind: kind)
                type("nihc")
                pad(CGFloat(10 * n + 4))
                check("\(kind) 打字中右移 \(n) 格", "你好")
                type("wo")
                check("\(kind) 打字中右移 \(n) 格再打", "我")
            }
            // 正在打字时一格一格往左，再接着打
            for n in 1...5 {
                open(flypy, kind: kind)
                type("nihc")
                pad(CGFloat(-10 * n - 4))
                check("\(kind) 打字中左移 \(n) 格")
                type("ni")
                check("\(kind) 打字中左移 \(n) 格再打", nil)
            }
        }
    }

    /// 按住空格上下滑：长句子（自动折行）和有换行的都要能动
    func testCursorPadUpDown() {
        func pad(_ dy: CGFloat) {
            let a = key("空格").coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            a.press(forDuration: 0.9, thenDragTo: a.withOffset(CGVector(dx: 0, dy: dy)))
            usleep(800_000)
        }
        open("ifboard.rime.schema_id=double_pinyin_flypy")
        tap("切换到英文")
        let long = "abcde abcde abcde abcde abcde abcde abcde abcde abcde "
        type(long)
        pad(-30)
        type("x")
        shot("长句上移一行")
        print("上下移动 长句：\(text)")
        let x = text.firstIndex(of: "x").map { text.distance(from: text.startIndex, to: $0) } ?? -1
        XCTAssertTrue(x > 5 && x < long.count - 10, "长句子里没有往上走一行：\(text)")

        open()
        type("ni ")
        tap("回车")
        type("ta ")
        pad(-30)
        type("wo ")
        shot("上一段")
        print("上下移动 换行：\(text)")
        XCTAssertTrue(text.split(separator: "\n").first?.contains("我") == true, "没有移到上一段：\(text)")
        // 往下回到下一段
        pad(30)
        type("wo ")
        print("上下移动 再往下：\(text)")
        XCTAssertTrue(text.split(separator: "\n").last?.contains("我") == true, "没有移到下一段：\(text)")
    }

    func testSlideOnSpacePicksCandidate() {
        open("ifboard.kb.candidate_slide=space")
        type("nihao")
        usleep(800_000)
        drag("空格", dx: 60)
        usleep(500_000)
        shot("空格右滑")
        XCTAssertFalse(text.isEmpty, "松手要上屏")
        XCTAssertNotEqual(text, "你好", "滑到后面的词就不该是第一个")
        XCTAssertNil(text.range(of: "[a-z]", options: .regularExpression), "上屏的是词不是字母：\(text)")
    }

    func testAutoPair() {
        open("ifboard.kb.auto_pair=true")
        tap("符号", "(")
        expect("()", "补上右括号")
        tap("返回字母键盘")
        usleep(300_000)
        type("nihao ")
        expect("(你好)", "光标在中间")
        tap("符号", ")")
        expect("(你好)", "右括号已经有了，跳过去")
        tap("(")
        expect("(你好)()", "再补一对")
        tap("退格")
        expect("(你好)", "空的一对一起删")
    }

    /// 打了 nih，手指落在 a 和 s 之间偏 s 的地方：想打的是 a
    func testSmartTarget() {
        for (level, want) in [("standard", true), ("off", false)] {
            open("ifboard.kb.smart_target=\(level)")
            type("n")
            sleep(2) // 第一次要在后台算接续概率
            tap("退格")
            type("nih")
            tap("a", at: 1.13)
            type("o")
            usleep(800_000)
            shot("盲打纠正-\(level)")
            type(" ")
            usleep(500_000)
            if want { XCTAssertEqual(text, "你好", "应该猜成 a") }
        }
    }

    func testBackspaceTrustsTheFinger() {
        open("ifboard.kb.smart_target=strong")
        tap("切换到英文")
        type("th")
        let before = text
        // 接续概率在后台算，算好之前不猜；等到开始猜为止
        var guessed = ""
        for _ in 0..<10 {
            tap("e", at: 1.13)
            usleep(400_000)
            guessed = text
            if guessed.hasSuffix("e") { break }
            tap("退格")
            sleep(1)
        }
        XCTAssertTrue(guessed.hasSuffix("e"), "th 后面按在 e 和 r 之间应该猜成 e：\(guessed)")
        tap("退格")
        tap("e", at: 1.13)
        usleep(300_000)
        XCTAssertTrue(guessed.hasPrefix(before))
        XCTAssertTrue(text.hasSuffix("r"), "退格重打要照手指按到的来：\(guessed) → \(text)")
    }

    // MARK: 外观

    func testLooks() {
        open("ifboard.theme.key_corner_radius=-1|ifboard.theme.key_pill=false|ifboard.kb.letter_scale=130|ifboard.kb.side_padding=20")
        shot("方角-大字母-留白")
        type("nihao ")
        expect("你好", "改了外观也要能打字")
        tap("符号")
        usleep(400_000)
        shot("方角-符号")
        tap("数字键盘")
        usleep(400_000)
        shot("方角-数字")
    }

    /// 数字键盘：从字母键盘打开跟字母键盘的圆角，从九键打开跟九键；逗号、句号的宽度可以换回去
    func testNumberPad() {
        let t9 = "ifboard.rime.schema_id=t9|ifboard.theme.grid_key_shape="
        for (set, label) in [("", "从26键"), (t9 + "square", "从九键-方角"), (t9 + "rounded", "从九键-圆角")] {
            open(set + "|ifboard.theme.number_pad_wide_punct=true")
            tap("符号", "数字键盘")
            usleep(400_000)
            shot("数字键盘-\(label)")
            tap("3", ".", "5", "0", "退格", "空格", "8")
            expect("3.5 8", "\(label)：数字、句号、退格、空格都在")
            // 逗号、句号和数字键一样宽，好按
            XCTAssertEqual(key(".").frame.width, key("9").frame.width, accuracy: 1)
            XCTAssertLessThan(key("退格").frame.maxY, key(".").frame.minY - 40, "退格要离句号远一点")
        }
        // 默认不加宽
        open()
        tap("符号", "数字键盘")
        usleep(400_000)
        shot("数字键盘-窄标点")
        tap("3", ".", "5", "0", "退格", "=", "8")
        expect("3.5=8", "默认的底排有等号")
        XCTAssertLessThan(key(".").frame.width, key("9").frame.width * 0.6)
    }

    /// 按键形状、间距、角标、流光、候选样式、藏起来的磁贴
    func testMoreLooks() {
        open("ifboard.theme.letter_key_shape=round|ifboard.theme.grid_key_shape=square|ifboard.theme.key_h_margin=1|ifboard.theme.key_v_margin=3|ifboard.theme.punctuation_position=top_right_all|ifboard.theme.key_font=system|ifboard.theme.beam=true|ifboard.theme.beam_mode=always|ifboard.theme.beam_color=rainbow|ifboard.kb.candidate_fill=auto|ifboard.kb.expanded_candidate_style=flow")
        shot("大圆角-窄间距-流光")
        sleep(3)
        shot("流光-过几秒")
        type("nihao")
        usleep(600_000)
        shot("改了外观-候选")
        tap("空格")
        expect("你好", "改了外观也要能打字")
        open("ifboard.theme.punctuation_position=bottom|ifboard.theme.letter_key_shape=square|ifboard.theme.beam=true|ifboard.theme.beam_mode=dim")
        shot("方角-底部角标-淡流光")
    }

    /// 软件和键盘用同一个颜色：换主色，按键跟着变；关掉后主色管不到按键
    func testUnifiedColor() {
        /// 中英切换键的底色偏红还是偏绿
        func redness(_ settings: String, _ name: String) -> CGFloat {
            open(settings)
            shot(name)
            let f = ours.frame, screen = app.frame
            guard let c = pixel(x: (f.minX + f.width * 0.5) / screen.width, y: (f.minY + f.height * 0.16) / screen.height) else { return 0 }
            return c[0] - c[1]
        }
        let red = redness("ifboard.theme.unified_color=true|ifboard.theme.accent=berry", "同一个颜色-莓紫")
        let green = redness("ifboard.theme.unified_color=true|ifboard.theme.accent=green", "同一个颜色-松绿")
        XCTAssertGreaterThan(red, green + 8, "换了主色，按键没跟着变")
        // 系统自带的灰本来就偏蓝，不能和 0 比：两种主色下按键一样，才是真的分开了
        let split = "ifboard.theme.unified_color=false|ifboard.theme.style=native_neutral|ifboard.theme.accent="
        let apartRed = redness(split + "berry", "分开-无色-莓紫")
        let apartGreen = redness(split + "green", "分开-无色-松绿")
        XCTAssertEqual(apartRed, apartGreen, accuracy: 1, "关掉以后按键还跟着主色变")
        // 字母键只是很淡地带一点主色，新款 iPhone 上红绿只差 7
        XCTAssertLessThan(apartRed, red - 3, "关掉以后按键还带着主色")
    }

    /// 聊天软件里的样子：回车键换成发送箭头
    func testSendKey() {
        open(kind: "send")
        shot("发送键")
        type("nihao ")
        expect("你好", "发送框里打字")
    }

    /// 系统切到深色后再跑（ios-ui.yml 用 simctl 切：XCUIDevice.appearance 说切好了，画面其实没变）
    func testDark() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["DARK"] == "1", "只在深色那一轮跑")
        open(kind: "send")
        type("nihao")
        usleep(800_000)
        shot("深色-打字")
        XCTAssertLessThan(brightness(x: 0.5, y: 0.5), 0.25, "页面不是深色，后面等于没测")
        XCTAssertLessThan(brightness(x: 0.005, y: 0.8), 0.4, "键盘没跟着变深")
        open("ifboard.kb.expand_toolbar_by_default=true")
        tap("剪贴板")
        usleep(900_000)
        shot("深色-剪贴板")
        openSettings()
        shot("深色-设置首页")
        XCTAssertLessThan(brightness(x: 0.01, y: 0.5), 0.25, "设置首页没变深")
        openPage("主题与颜色")
        shot("深色-主题与颜色")
    }

    /// 屏幕上某一点的亮度，0 黑 1 白
    private func brightness(x: CGFloat, y: CGFloat) -> CGFloat {
        guard let c = pixel(x: x, y: y) else { return -1 }
        return (c[0] + c[1] + c[2]) / 765
    }

    /// 屏幕上一点的红绿蓝，位置按比例给
    private func pixel(x: CGFloat, y: CGFloat) -> [CGFloat]? {
        guard let image = XCUIScreen.main.screenshot().image.cgImage else { return nil }
        let at = CGRect(x: CGFloat(image.width) * x, y: CGFloat(image.height) * y, width: 1, height: 1).integral
        guard let dot = image.cropping(to: at) else { return nil }
        var c = [UInt8](repeating: 0, count: 4)
        let space = CGColorSpaceCreateDeviceRGB()
        guard let ctx = CGContext(data: &c, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: space,
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        ctx.draw(dot, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        return c.prefix(3).map { CGFloat($0) }
    }

    /// 几个面板都能打开、能回到键盘，回来以后照样打字
    func testPanels() {
        open("ifboard.kb.expand_toolbar_by_default=true")
        for name in ["表情", "剪贴板"] {
            tap(name)
            usleep(900_000)
            shot("面板-\(name)")
            XCTAssertFalse(key("q").isHittable, "\(name)面板没打开")
            tap(name == "表情" ? "返回键盘" : "关闭面板")
            usleep(500_000)
            XCTAssertTrue(key("q").isHittable, "从\(name)面板回不到键盘")
        }
        tap("打开功能面板")
        usleep(900_000)
        shot("面板-功能")
        tap("关闭面板")
        usleep(500_000)
        type("nihao ")
        expect("你好", "关掉面板以后打字")
    }

    func testLandscapeSplit() {
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        sleep(1)
        open("ifboard.kb.landscape_split=true|ifboard.ipad.split_keyboard=true")
        XCTAssertGreaterThan(app.frame.width, app.frame.height, "没有横过来，后面等于没测")
        shot("横屏分开")
        XCTAssertGreaterThan(key("y").frame.minX - key("t").frame.maxX, 80, "中间要空出来")
        type("nihao ")
        expect("你好", "横屏分开打字")
        // 两边都有 G 和 V，按哪个都一样
        var words: [String] = []
        for side in 0..<2 {
            open("ifboard.kb.landscape_split=true|ifboard.ipad.split_keyboard=true|ifboard.kb.smart_target=strong")
            let all = keys("g")
            XCTAssertEqual(all.count, 2, "左右各一个 G")
            XCTAssertEqual(keys("v").count, 2, "左右各一个 V")
            guard all.count == 2 else { return }
            all[side].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            type("uo ")
            usleep(500_000)
            words.append(text)
        }
        XCTAssertEqual(words[0], words[1], "左右两个 G 打出来要一样")
        XCTAssertNil(words[0].range(of: "[a-z]", options: .regularExpression), "要打出字来：\(words[0])")
        open()
        shot("横屏")
        XCTAssertLessThan(key("y").frame.minX - key("t").frame.maxX, 30, "默认不分开")
    }

    /// 用户关掉的方案，换来换去也不能自己回到列表里
    func testTurnedOffSchemaStaysOff() {
        open("ifboard.rime.schema_id=rime_ice|ifboard.rime.picker_schemas=t9,double_pinyin_flypy|ifboard.kb.lang_switch_behavior=toggle_schema")
        let t9 = key("6，MNO")
        for round in 1...6 {
            ours.tap()
            usleep(900_000)
            XCTAssertEqual(t9.exists, round % 2 == 1, "第 \(round) 次：只该在九键和小鹤之间换")
        }
    }

    /// iPad 和系统键盘一样的排法
    func testPadLayout() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "只有 iPad 有")
        for side in [UIDeviceOrientation.portrait, .landscapeLeft] {
            XCUIDevice.shared.orientation = side
            sleep(1)
            open()
            let note = side == .portrait ? "竖屏" : "横屏"
            shot("iPad-\(note)-字母")
            XCTAssertEqual(key("退格").frame.midY, key("p").frame.midY, accuracy: 2, "退格在第一行")
            XCTAssertGreaterThan(key("退格").frame.minX, key("p").frame.maxX)
            XCTAssertEqual(key("回车").frame.midY, key("l").frame.midY, accuracy: 2, "回车在第二行")
            XCTAssertEqual(key("退格").frame.maxX, key("回车").frame.maxX, accuracy: 2, "右边对齐")
            type("nihao ")
            expect("你好", note)
            tap("退格")
            expect("你", "退格")
            tap("符号")
            usleep(400_000)
            shot("iPad-\(note)-符号")
            tap("!", "返回字母键盘")
            usleep(300_000)
        }
        XCUIDevice.shared.orientation = .portrait
        sleep(1)
        tap("收起键盘")
        sleep(1)
        XCTAssertFalse(ours.exists, "没收起来")
        open("ifboard.ipad.native_layout=false")
        shot("iPad-手机排法")
        XCTAssertGreaterThan(key("退格").frame.minY, key("p").frame.maxY, "关掉开关还是手机那样排")
    }

    /// 收起以后，点输入框或重开应用，键盘都要回得来
    func testHideAndReturn() {
        open()
        var notes: [String] = []
        func hide(_ note: String) {
            tap("收起键盘")
            sleep(1)
            if ours.exists { notes.append("\(note)：没收起来"); XCTFail("\(note)：没收起来") }
        }
        for round in 1...6 {
            hide("第 \(round) 次")
            field.tap()
            let back = ours.waitForExistence(timeout: 8)
            notes.append("点输入框 \(round)：\(back)")
            if !back { shot("点了没回来-\(round)") }
            XCTAssertTrue(back, "第 \(round) 次收起后，点输入框没弹回来")
            usleep(600_000)
        }
        let pad = UIDevice.current.userInterfaceIdiom == .pad
        for round in 1...4 {
            if pad {
                XCUIDevice.shared.orientation = .landscapeLeft
                sleep(2)
                XCUIDevice.shared.orientation = .portrait
                sleep(1)
            }
            hide("重开 \(round)")
            app.terminate()
            app.launch()
            let auto = ours.waitForExistence(timeout: 15)
            var back = auto
            if !auto {
                shot("重开没自动弹出-\(round)")
                field.tap()
                back = ours.waitForExistence(timeout: 8)
                if !back { shot("重开后点了没弹出-\(round)") }
            }
            notes.append("重开 \(round)：自动 \(auto)，点过以后 \(back)")
            XCTAssertTrue(back, "第 \(round) 次重开应用，点了输入框也没弹出来")
            usleep(600_000)
        }
        // 对照：密码框里系统只给自带键盘，看它收起后重开会不会自己出来。只记录，不算对错
        if pad {
            for round in 1...4 {
                app.terminate()
                app.launchEnvironment = ["IFB_TYPING": "password", "IFB_SET": ""]
                app.launch()
                let shown = app.keyboards.firstMatch.waitForExistence(timeout: 15)
                let hideKey = app.keyboards.buttons.matching(NSPredicate(format: "label IN {'Hide keyboard', 'Dismiss', '隐藏键盘', '收起键盘'}")).firstMatch
                let canHide = hideKey.exists
                if canHide { hideKey.tap(); sleep(1) }
                notes.append("自带键盘 \(round)：出来 \(shown)，点了收起 \(canHide)")
                if round == 1 || !shown { shot("自带键盘-\(round)") }
            }
        }
        let a = XCTAttachment(string: notes.joined(separator: "\n"))
        a.name = "收起与弹回"
        a.lifetime = .keepAlways
        add(a)
        print("收起与弹回\n" + notes.joined(separator: "\n"))
    }

    /// 主屏幕下拉搜索里也要能用 Ifboard
    func testHomeSearch() {
        let home = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let search = XCUIApplication(bundleIdentifier: "com.apple.Spotlight")
        func ourKey() -> Bool {
            [search, home].contains {
                $0.descendants(matching: .any).matching(NSPredicate(format: "label IN {'切换到英文', '切换到中文'}")).firstMatch.exists
            }
        }
        // 刚装好或更新后，一直在后台的搜索还记着旧的安装编号，第一次叫不出第三方键盘
        // （系统日志：no such plugin (uuid not found)），再进一次就好。第二次还没有才算坏
        var ok = false
        for round in 1...2 where !ok {
            open()
            XCUIDevice.shared.press(.home)
            sleep(2)
            let from = home.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35))
            from.press(forDuration: 0.05, thenDragTo: home.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.75)))
            sleep(3)
            shot("下拉搜索-\(round)-1")
            for i in 2...3 where !ourKey() {
                for host in [search, home] {
                    let globe = host.buttons.matching(NSPredicate(format: "identifier == 'Next keyboard' OR label IN {'Next keyboard', '下一个键盘'}")).firstMatch
                    if globe.exists { globe.tap(); break }
                }
                sleep(2)
                shot("下拉搜索-\(round)-\(i)")
            }
            ok = ourKey()
            print("下拉搜索 第 \(round) 次：\(ok)")
        }
        let tree = XCTAttachment(string: search.debugDescription)
        tree.name = "搜索界面"
        tree.lifetime = .keepAlways
        add(tree)
        XCTAssertTrue(ok, "下拉搜索里没有 Ifboard")
    }

    // MARK: 翻译

    func testTranslate() throws {
        open("ifboard.kb.expand_toolbar_by_default=true|ifboard.translate.langs=zh-CN,en,it")
        tap("翻译")
        usleep(600_000)
        type("nihao ")
        // 各家译文不一样：hello、hi……出来的是英文就算翻成了
        let english = { self.text.range(of: "^[A-Za-z]", options: .regularExpression) != nil }
        for _ in 0..<16 where !english() { usleep(500_000) }
        shot("翻译")
        let label = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH '现在用的方案'")).firstMatch
        XCTAssertTrue(label.exists)
        // 云端机器偶尔连不上外网，这时应该写着原因，而不是什么都没有
        if !english() { throw XCTSkip("没翻出来：\(text)，\(label.exists ? label.label : "")") }
        XCTAssertTrue(label.label.contains("谷歌") || label.label.contains("微软"), label.label)
    }

    func testCustomApiNotSetUp() {
        open("ifboard.kb.expand_toolbar_by_default=true|ifboard.translate.source=custom|ifboard.translate.service=deepl")
        tap("翻译")
        usleep(600_000)
        type("nihao ")
        sleep(2)
        shot("翻译-没设置")
        XCTAssertFalse(text.contains("还没设置"), "提示不能写进输入框")
    }

    // MARK: 设置页

    private func openSettings() {
        app.terminate()
        app.launchEnvironment = [:]
        app.launchArguments = ["-ifboard.onboarding.sync_done", "YES"] // 不要弹首次引导
        app.launch()
        XCTAssertTrue(homeRow("输入方案与语言").waitForExistence(timeout: 20), "首页没出来")
    }

    /// 首页的一行：标题后面跟着说明，整行念成一句
    private func homeRow(_ title: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label MATCHES %@", "(If[,，、] ?)?" + title + "([,，、].*)?")).firstMatch
    }

    @discardableResult
    private func openPage(_ title: String, line: UInt = #line) -> Bool {
        let row = homeRow(title)
        for _ in 0..<6 where !row.isHittable { app.scrollViews.firstMatch.swipeUp() }
        guard row.isHittable else {
            shot("没找到-\(title)")
            XCTFail("首页没有「\(title)」", line: line)
            return false
        }
        row.tap()
        usleep(900_000)
        return true
    }

    private var isPad: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    /// 每个分类都点进去看一眼，长的页面往下翻一次
    func testSettingsPages() {
        openSettings()
        shot("设置-首页")
        app.scrollViews.firstMatch.swipeUp()
        shot("设置-首页2")
        app.scrollViews.firstMatch.swipeDown()
        var pages = ["键盘已就绪", "输入方案与语言", "词库与联想", "候选与表情", "翻译", "滑行与手势", "按键与纠错", "声音与振动",
                     "菜单栏与面板", "密码与自动填充", "主题与颜色", "按键样式", "键盘大小", "剪贴板", "同步与传输",
                     "备份与恢复", "兼容与排查", "关于与帮助"]
        if isPad { pages.insert("平板", at: 10) }
        for page in pages {
            guard openPage(page) else { continue }
            shot("设置-\(page)")
            app.swipeUp()
            usleep(500_000)
            shot("设置-\(page)2")
            if !isPad {
                app.navigationBars.buttons.firstMatch.tap()
                usleep(600_000)
                XCTAssertTrue(app.staticTexts["Ifboard"].firstMatch.exists, "从「\(page)」回不到首页")
            }
        }
    }

    /// 换主色以后整个界面和键盘都跟着换；搜索能带到对应的那一行
    func testAccentAndSearch() {
        openSettings()
        guard openPage("主题与颜色") else { return }
        let more = app.buttons["更多颜色"].firstMatch
        for _ in 0..<5 where !more.isHittable { app.swipeUp() }
        guard more.isHittable else { shot("没找到更多颜色"); return XCTFail("没有「更多颜色」") }
        more.tap()
        usleep(600_000)
        let blue = app.buttons["靛蓝"].firstMatch
        for _ in 0..<4 where !blue.isHittable { app.swipeUp() }
        blue.tap()
        usleep(600_000)
        shot("主色-靛蓝")
        XCTAssertTrue(blue.isSelected)
        let unified = app.switches.matching(NSPredicate(format: "label BEGINSWITH '软件和键盘用同一个颜色'")).firstMatch
        for _ in 0..<4 where !unified.isHittable { app.swipeUp() }
        XCTAssertTrue(unified.exists, "没有「软件和键盘用同一个颜色」")
        XCTAssertFalse(app.staticTexts["预设颜色"].exists, "跟着主色时，键盘不用另外选色")
        XCTAssertFalse(app.switches.matching(NSPredicate(format: "label BEGINSWITH '键盘菜单用主色'")).firstMatch.exists, "整块键盘都跟着主色，用不着这个开关")
        shot("主色-同一个颜色")
        if !isPad { app.navigationBars.buttons.firstMatch.tap() }
        usleep(800_000)
        shot("主色-靛蓝-首页")
        let search = app.textFields.firstMatch
        for _ in 0..<4 where !search.isHittable { app.scrollViews.firstMatch.swipeDown() }
        search.tap()
        // 装好后第一次弹键盘，系统会先放出自带键盘，干等不会换：再点一次输入框，还不行就重开应用
        if !ours.waitForExistence(timeout: 30) {
            search.tap()
            if !ours.waitForExistence(timeout: 20) {
                openSettings()
                search.tap()
                XCTAssertTrue(ours.waitForExistence(timeout: 60), "Ifboard 键盘没出来")
            }
        }
        tap("切换到英文")
        type("mhy")
        usleep(800_000)
        shot("设置-搜索")
        let hit = app.buttons.matching(NSPredicate(format: "label CONTAINS '模糊音'")).firstMatch
        XCTAssertTrue(hit.exists, "搜 mhy 找不到模糊音")
        if hit.exists { hit.tap() }
        sleep(1)
        shot("设置-搜索-定位")
    }

    /// 连一次真的自建中继（工作流里在本机跑着 server/）：验证服务器 → 验证密钥 → 同步词库
    func testSelfHostedRelay() throws {
        guard let url = ProcessInfo.processInfo.environment["RELAY"], !url.isEmpty else { throw XCTSkip("没有测试服务器") }
        func start() {
            app.terminate()
            app.launchEnvironment = [:]
            // 地址用启动参数给，等于「以前存过」，不用在键盘上打 64 位密钥
            app.launchArguments = ["-ifboard.onboarding.sync_done", "YES", "-ifboard.clip.self_hosted_url", url]
            app.launch()
        }
        func scrollTo(_ e: XCUIElement) {
            for _ in 0..<8 where !(e.exists && e.isHittable) { app.swipeUp() }
        }
        start()
        guard openPage("同步与传输") else { return }
        let change = app.buttons.matching(NSPredicate(format: "label CONTAINS '更换同步方式'")).firstMatch
        scrollTo(change)
        change.tap()
        usleep(900_000)
        shot("自建中继-1选方式")
        app.buttons.matching(NSPredicate(format: "label CONTAINS '自建中继服务器'")).firstMatch.tap()
        let verify = app.buttons["selfHostedVerify"]
        XCTAssertTrue(verify.waitForExistence(timeout: 5))
        shot("自建中继-2服务器")
        verify.tap()
        let save = app.buttons["selfHostedSave"]
        let passed = save.waitForExistence(timeout: 20)
        shot("自建中继-3密钥")
        XCTAssertTrue(passed, "服务器没通过验证")
        guard passed else { return }
        save.tap()
        let done = app.staticTexts["当前主同步：自建中继服务器"].waitForExistence(timeout: 20)
        shot("自建中继-4完成")
        XCTAssertTrue(done, "密钥没通过验证")
        guard done else { return }

        start()
        guard openPage("同步与传输") else { return }
        shot("自建中继-5设置页")
        XCTAssertTrue(app.staticTexts["自建中继服务器"].firstMatch.exists)
        let now = app.buttons["立即同步"].firstMatch
        scrollTo(now)
        XCTAssertTrue(now.exists, "没有「立即同步」")
        now.tap()
        let result = app.staticTexts.matching(NSPredicate(format: "label CONTAINS '经 自建中继，上传词库'")).firstMatch
        // iPad 上这个按钮正好在屏幕最底下，结果写在它下面一行：没看到就慢慢往上拖一段再等
        if !result.waitForExistence(timeout: 10) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.8))
                .press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.4)))
        }
        let synced = result.waitForExistence(timeout: 90)
        shot("自建中继-6同步后")
        XCTAssertTrue(synced, "词库没有经自建中继同步")
    }

    func testTranslateSettings() {
        app.launchEnvironment = [:]
        app.launchArguments = ["-ifboard.onboarding.sync_done", "YES"] // 不要弹首次引导
        app.launch()
        sleep(3)
        shot("主页")
        guard openPage("翻译") else { return }
        usleep(900_000)
        shot("设置-翻译")
        app.staticTexts["翻译栏里的语言"].firstMatch.tap()
        usleep(900_000)
        shot("设置-语言")
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS '匈牙利语'")).firstMatch.exists)
    }
}
