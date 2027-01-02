import Foundation
import XCTest
@testable import ClipSyncCore

/// 覆盖 1.7.7 Batch 3 (build 37) 全部纯逻辑策略单元测试：
/// - 符号键盘中文标点映射
/// - 邮箱后缀联想与自定义域名解析
/// - 常用语多行存储、排序、跨进程持久化与 JSON 桥接
/// - 剪贴板原子「粘贴并删除」(`consumeText`)
/// - 扫码配对载荷与安全搬设置载荷编解码
/// - 备份加密封包（PBKDF2-HMAC-SHA256 + AES-256-GCM）与错密码保护
final class Batch3PoliciesTests: XCTestCase {

    // MARK: - 1. 符号键盘中文标点策略

    func testSymbolChinesePunctuationPolicyMappingAndGuard() {
        // 仅当开关开启、非英文模式、且未开英文标点时生效
        XCTAssertTrue(
            SymbolChinesePunctuationPolicy.shouldUseChinesePunctuation(
                settingEnabled: true,
                isAsciiMode: false,
                rimeAsciiPunct: false
            )
        )
        XCTAssertFalse(
            SymbolChinesePunctuationPolicy.shouldUseChinesePunctuation(
                settingEnabled: false,
                isAsciiMode: false,
                rimeAsciiPunct: false
            )
        )
        XCTAssertFalse(
            SymbolChinesePunctuationPolicy.shouldUseChinesePunctuation(
                settingEnabled: true,
                isAsciiMode: true,
                rimeAsciiPunct: false
            )
        )
        XCTAssertFalse(
            SymbolChinesePunctuationPolicy.shouldUseChinesePunctuation(
                settingEnabled: true,
                isAsciiMode: false,
                rimeAsciiPunct: true
            )
        )

        XCTAssertEqual(SymbolChinesePunctuationPolicy.mappedSymbol(",", useChinese: true), "，")
        XCTAssertEqual(SymbolChinesePunctuationPolicy.mappedSymbol(".", useChinese: true), "。")
        XCTAssertEqual(SymbolChinesePunctuationPolicy.mappedSymbol("?", useChinese: true), "？")
        XCTAssertEqual(SymbolChinesePunctuationPolicy.mappedSymbol("(", useChinese: true), "（")
        XCTAssertEqual(SymbolChinesePunctuationPolicy.mappedSymbol("$", useChinese: true), "¥")
        XCTAssertEqual(SymbolChinesePunctuationPolicy.mappedSymbol(",", useChinese: false), ",")
        XCTAssertEqual(
            SymbolChinesePunctuationPolicy.mappedRow(["@", "$", "(", ")", ":"], useChinese: true),
            ["@", "¥", "（", "）", "："]
        )
    }

    // MARK: - 2. 邮箱后缀联想策略

    func testEmailSuffixMatchingAndCustomDomains() {
        // 自定义域名解析（支持 @ 前缀、逗号/换行分隔、大小写归一化与去重）
        let custom = EmailSuffixPolicy.parseCustomDomains("@Company.com, work.org\ncompany.com; invalid\n.bad.")
        XCTAssertEqual(custom, ["company.com", "work.org"])

        // 自定义域名排在内置域名之前
        let effective = EmailSuffixPolicy.effectiveDomains(customText: "mycorp.cn")
        XCTAssertEqual(effective.first, "mycorp.cn")
        XCTAssertTrue(effective.contains("qq.com"))

        // 刚打出 `alice@` -> 列出常见后缀
        let m1 = EmailSuffixPolicy.match(beforeCursor: "联系我 alice@", customText: "mycorp.cn", limit: 5)
        XCTAssertNotNil(m1)
        XCTAssertEqual(m1?.suggestions.first?.displayText, "@mycorp.cn")
        XCTAssertEqual(m1?.suggestions.first?.replaceLength, 1)
        XCTAssertEqual(m1?.suggestions.first?.replacement, "@mycorp.cn")

        // 英文模式下打出 `alice@gm` -> 精准过滤 `@gmail.com`，替换长度覆盖 `@gm` (3)
        let m2 = EmailSuffixPolicy.match(beforeCursor: "alice@gm", limit: 5)
        XCTAssertEqual(m2?.suggestions.map(\.domain), ["gmail.com"])
        XCTAssertEqual(m2?.suggestions.first?.replaceLength, 3)

        // 中文模式下已上屏 `alice@`，未上屏拼音 `q` -> 命中 `qq.com`，但已上屏替换长度只覆盖 `@` (1)
        let m3 = EmailSuffixPolicy.match(beforeCursor: "alice@", composingRaw: "q", limit: 5)
        XCTAssertEqual(m3?.suggestions.map(\.domain), ["qq.com"])
        XCTAssertEqual(m3?.suggestions.first?.replaceLength, 1)
        XCTAssertEqual(m3?.suggestions.first?.replacement, "@qq.com")

        // 已完整输入 `alice@gmail.com` 时不再重复提示自身
        XCTAssertNil(EmailSuffixPolicy.match(beforeCursor: "alice@gmail.com"))
        // 单独 `@` 前无用户名不触发
        XCTAssertNil(EmailSuffixPolicy.match(beforeCursor: " @"))
        // 后面跟空格退出邮箱联想
        XCTAssertNil(EmailSuffixPolicy.match(beforeCursor: "alice@ "))
    }

    // MARK: - 3. 常用语（多行 + 排序 + 持久化与桥接）

    func testQuickPhraseStoreMultiLineOrderingAndPersistence() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("ifb_qp_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let store = QuickPhraseStore(storageDirectory: dir)
        XCTAssertTrue(store.allItems().isEmpty)

        // 空白内容拒绝写入
        XCTAssertNil(store.add(title: "空", content: "   \n  "))

        // 多行文本保留换行（CRLF 自动归一化为 LF）
        let p1 = try XCTUnwrap(store.add(title: "收货地址", content: "上海市浦东新区\r\n张江高科技园区 88 号\r\n收件人：测试"))
        let p2 = try XCTUnwrap(store.add(title: "", content: "收到，马上处理"))
        let p3 = try XCTUnwrap(store.add(title: "签名", content: "祝好，\nIfboard"))

        XCTAssertEqual(p1.lineCount, 3)
        XCTAssertEqual(p1.content, "上海市浦东新区\n张江高科技园区 88 号\n收件人：测试")
        XCTAssertEqual(p2.displayTitle, "收到，马上处理")
        XCTAssertFalse(p2.hasCustomTitle)

        // 拖拽排序与置顶/上移
        XCTAssertTrue(store.moveUp(id: p3.id))
        XCTAssertEqual(store.allItems().map(\.id), [p1.id, p3.id, p2.id])

        XCTAssertTrue(store.moveToTop(id: p2.id))
        XCTAssertEqual(store.allItems().map(\.id), [p2.id, p1.id, p3.id])

        store.move(fromOffsets: IndexSet(integer: 0), toOffset: 3)
        XCTAssertEqual(store.allItems().map(\.id), [p1.id, p3.id, p2.id])

        // JSON 导出 + 新实例恢复验证顺序与多行内容完整
        let json = try XCTUnwrap(store.exportJSONString())
        let dir2 = FileManager.default.temporaryDirectory.appendingPathComponent("ifb_qp2_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir2) }
        let store2 = QuickPhraseStore(storageDirectory: dir2)
        XCTAssertTrue(store2.importJSONData(Data(json.utf8)))
        XCTAssertEqual(store2.allItems().map(\.content), [p1.content, p3.content, p2.content])

        // 编辑与删除
        XCTAssertTrue(store2.update(id: p2.id, title: "回复", content: "好的\n稍后回复"))
        XCTAssertEqual(store2.allItems().last?.lineCount, 2)
        XCTAssertTrue(store2.delete(id: p1.id))
        XCTAssertEqual(store2.allItems().count, 2)
    }

    // MARK: - 4. 剪贴板「粘贴并删除」

    func testClipboardStoreConsumeTextRemovesItemAtomically() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("ifb_clip_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let store = ClipboardStore(storageDirectory: dir)
        let item = try XCTUnwrap(store.addText("一次性验证码 482910"))
        XCTAssertEqual(store.recentItems().count, 1)

        let consumed = store.consumeText(id: item.id)
        XCTAssertEqual(consumed, "一次性验证码 482910")
        XCTAssertTrue(store.recentItems().isEmpty)
        // 再次消费同一条返回 nil
        XCTAssertNil(store.consumeText(id: item.id))
    }

    // MARK: - 5. 扫码配对与搬设置载荷

    func testSyncQRPayloadAndSettingsTransferFilterSecrets() throws {
        let secret = PairingCode.generate()
        let code = PairingCode.format(secret)
        let invite = SyncInvite.format(code: code, relay: "https://relay.example.com")

        // 直接配对信息
        if case .syncInvite(let parsed) = SyncQRPayload.parse(invite) {
            XCTAssertEqual(PairingCode.parse(parsed.code), secret)
            XCTAssertEqual(parsed.relay, "https://relay.example.com")
        } else {
            XCTFail("应识别标准配对信息")
        }

        // ifboard://pair?... 链接形式
        let urlPayload = "ifboard://pair?code=\(code)&relay=relay.example.com"
        if case .syncInvite(let parsed) = SyncQRPayload.parse(urlPayload) {
            XCTAssertEqual(PairingCode.parse(parsed.code), secret)
            XCTAssertEqual(parsed.relay, "https://relay.example.com")
        } else {
            XCTFail("应识别 ifboard://pair 链接")
        }

        // 搬设置载荷：严格过滤设备号、密钥、密码、令牌与大文本桥接字段
        let rawPrefs: [String: Any] = [
            "ifboard.kb.candidate_font_size": 22,
            "ifboard.kb.symbol_chinese_punct": true,
            "ifboard.clip.device_id": "SECRET_DEV_ID",
            "ifboard.clip.self_hosted_url": "https://s.example.com/ifboard/deadbeef",
            "ifboard.webdav.password": "super-secret",
            "ifboard.kb.quick_phrases_json": "[{\"id\":\"1\"}]",
        ]
        let encoded = try SettingsTransferPayload.encode(rawPrefs: rawPrefs)
        XCTAssertTrue(encoded.payload.hasPrefix(SettingsTransferPayload.prefix))
        XCTAssertTrue(encoded.fitsInQRCode)

        if case .settingsTransfer(let p) = SyncQRPayload.parse(encoded.payload) {
            let decoded = try XCTUnwrap(SettingsTransferPayload.decode(p))
            XCTAssertEqual(decoded["ifboard.kb.candidate_font_size"] as? Int, 22)
            XCTAssertEqual(decoded["ifboard.kb.symbol_chinese_punct"] as? Bool, true)
            XCTAssertNil(decoded["ifboard.clip.device_id"])
            XCTAssertNil(decoded["ifboard.clip.self_hosted_url"])
            XCTAssertNil(decoded["ifboard.webdav.password"])
            XCTAssertNil(decoded["ifboard.kb.quick_phrases_json"])
        } else {
            XCTFail("应识别搬设置二维码载荷")
        }

        XCTAssertNil(SyncQRPayload.parse("https://example.com/unrelated"))
    }

    // MARK: - 6. 备份加密封包（PBKDF2-HMAC-SHA256 + AES-256-GCM）

    func testEncryptedBackupEnvelopeRoundTripWrongPasswordAndPBKDF2Vector() throws {
        // 标准 PBKDF2-HMAC-SHA256 测试向量（password="password", salt="salt", c=1, dkLen=32）
        let dk = EncryptedBackupEnvelope.pbkdf2SHA256(
            password: Data("password".utf8),
            salt: Data("salt".utf8),
            iterations: 1,
            keyLength: 32
        )
        XCTAssertEqual(
            ClipSyncCrypto.hexLower(dk),
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"
        )

        // 打包标准 ZIP 后加密，再验证正确密码解密、错密码与篡改均拒绝
        let plainZip = SimpleZipArchive.pack([
            SimpleZipArchive.Entry(path: "prefs.json", data: Data("{\"a\":1}".utf8)),
            SimpleZipArchive.Entry(path: QuickPhraseStore.fileName, data: Data("[]".utf8)),
        ])
        XCTAssertFalse(EncryptedBackupEnvelope.isEncrypted(plainZip))

        let sealed = try EncryptedBackupEnvelope.encrypt(
            plainData: plainZip,
            password: "test-pass-177",
            iterations: EncryptedBackupEnvelope.minIterations
        )
        XCTAssertTrue(EncryptedBackupEnvelope.isEncrypted(sealed))

        let opened = try EncryptedBackupEnvelope.decrypt(encryptedData: sealed, password: "test-pass-177")
        XCTAssertEqual(opened, plainZip)

        // 错误密码必须抛出 .wrongPasswordOrCorrupt
        XCTAssertThrowsError(
            try EncryptedBackupEnvelope.decrypt(encryptedData: sealed, password: "wrong-password")
        ) { err in
            XCTAssertEqual(err as? EncryptedBackupEnvelope.EnvelopeError, .wrongPasswordOrCorrupt)
        }

        // 篡改密文最后一个字节必须校验失败
        var tampered = sealed
        tampered[tampered.count - 1] ^= 0xFF
        XCTAssertThrowsError(
            try EncryptedBackupEnvelope.decrypt(encryptedData: tampered, password: "test-pass-177")
        ) { err in
            XCTAssertEqual(err as? EncryptedBackupEnvelope.EnvelopeError, .wrongPasswordOrCorrupt)
        }

        // BackupPolicy 命名与每设备保留 3 份兼容 .zip 与 .ifbbackup
        let encName = BackupPolicy.makeBackupFileName(
            platform: "ios",
            deviceName: "iPhone",
            date: Date(timeIntervalSince1970: 1_700_000_000),
            timeZone: TimeZone(secondsFromGMT: 0)!,
            encrypted: true
        )
        XCTAssertTrue(encName.hasSuffix(".ifbbackup"))
        XCTAssertTrue(BackupPolicy.isBackupFileName(encName))
        let pruned = BackupPolicy.filesToPrune(
            allNames: [
                "ios-iPhone-20270101-0800.zip",
                "ios-iPhone-20270101-0900.ifbbackup",
                "ios-iPhone-20270101-1000.zip",
                "ios-iPhone-20270101-1100.ifbbackup",
            ],
            devicePrefix: "ios-iPhone-"
        )
        XCTAssertEqual(pruned, ["ios-iPhone-20270101-0800.zip"])
    }
}
