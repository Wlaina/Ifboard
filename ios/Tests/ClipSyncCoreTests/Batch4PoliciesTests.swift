import CryptoKit
import Foundation
import XCTest
@testable import ClipSyncCore

/// 覆盖 1.7.7 Batch 4 (build 38) 词库管理、备用源校验与西班牙语词典单元测试（全部使用公开通用测试样本，零真实用户数据）。
final class Batch4PoliciesTests: XCTestCase {

    // MARK: - 1. 自定义短语无损文档管理（custom_phrase.txt / custom_phrase_double.txt）

    func testCustomPhraseDocumentPreservesCommentsValidatesAndRoundTrips() throws {
        let initial = """
        # Rime table
        # coding: utf-8
        #@/db_name\tcustom_phrase.txt
        #@/db_type\ttabledb
        # 自定义说明行
        示例词条\tslct\t99
        测试短语\tcsdy
        """

        var doc = CustomPhraseDocument.parse(initial, kind: .fullPinyin)
        XCTAssertEqual(doc.headerLines.count, 5)
        XCTAssertEqual(doc.items.count, 2)
        XCTAssertEqual(doc.items[0].text, "示例词条")
        XCTAssertEqual(doc.items[0].code, "slct")
        XCTAssertEqual(doc.items[0].weight, 99)
        XCTAssertNil(doc.items[1].weight)

        // 批量导入去重 + 跳过注释与非法编码
        let imported = doc.mergeImportedText("""
        # 注释跳过
        示例词条\tslct\t99
        新词条\txct\t10
        非法编码\t包含中文\t5
        """)
        XCTAssertEqual(imported, 1)
        XCTAssertEqual(doc.items.count, 3)

        // 表单校验
        XCTAssertNotNil(CustomPhraseDocument.Item.validate(text: "", code: "abc"))
        XCTAssertNotNil(CustomPhraseDocument.Item.validate(text: "含\t制表符", code: "abc"))
        XCTAssertNotNil(CustomPhraseDocument.Item.validate(text: "正常", code: "bad code"))
        XCTAssertNotNil(CustomPhraseDocument.Item.validate(text: "正常", code: "abc", weightText: "-1"))
        XCTAssertNil(CustomPhraseDocument.Item.validate(text: "正常短语", code: "m;", weightText: "50"))
        XCTAssertNil(CustomPhraseDocument.Item.validate(text: "正常短语", code: "csdy", weightText: ""))

        // 磁盘原子保存与重载（全拼 + 双拼独立存储）
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("ifb_cp_b4_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        try CustomPhraseDocument.save(doc, kind: .fullPinyin, in: dir)
        let reloaded = CustomPhraseDocument.load(kind: .fullPinyin, in: dir)
        XCTAssertTrue(reloaded.headerLines.contains("# 自定义说明行"))
        XCTAssertEqual(reloaded.items.map(\.text), ["示例词条", "测试短语", "新词条"])
        XCTAssertEqual(reloaded.items.map(\.code), ["slct", "csdy", "xct"])

        var dpDoc = CustomPhraseDocument(headerLines: CustomPhraseDocument.Kind.doublePinyin.defaultHeaderLines)
        dpDoc.items.append(CustomPhraseDocument.Item(text: "双拼测试", code: "upce", weight: 8))
        try CustomPhraseDocument.save(dpDoc, kind: .doublePinyin, in: dir)
        let reloadedDp = CustomPhraseDocument.load(kind: .doublePinyin, in: dir)
        XCTAssertEqual(reloadedDp.items.count, 1)
        XCTAssertEqual(reloadedDp.items[0].renderLine(), "双拼测试\tupce\t8")
    }

    // MARK: - 2. 词库与用户数据只读盘点（严禁自动删除/修改用户库）

    func testDictionaryInventoryInspectIsStrictlyReadOnly() throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("ifb_inv_b4_\(UUID().uuidString)", isDirectory: true)
        let rimeDir = root.appendingPathComponent("Rime", isDirectory: true)
        let langDir = root.appendingPathComponent("LanguageDicts", isDirectory: true)
        let userDbDir = rimeDir.appendingPathComponent("rime_ice.userdb", isDirectory: true)
        let syncDir = rimeDir.appendingPathComponent("sync/ifboard-ios-test01", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }

        try FileManager.default.createDirectory(at: userDbDir, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: syncDir, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: langDir, withIntermediateDirectories: true)

        let dbSentinel = userDbDir.appendingPathComponent("CURRENT")
        try Data("MANIFEST-000001\n".utf8).write(to: dbSentinel)
        let snapText = """
        # Rime user dictionary
        ni hao \t你好\tc=5 d=1 t=10
        ce shi \t测试词\tc=3 d=1 t=10
        """
        try Data(snapText.utf8).write(to: syncDir.appendingPathComponent("rime_ice.userdb.txt"))

        let learner = WordLearner()
        try learner.writeManualText("demo = example-value\n", in: rimeDir)
        try learner.writeBlocked(["badword"], in: rimeDir)
        try CustomPhraseDocument.save(
            CustomPhraseDocument(items: [CustomPhraseDocument.Item(text: "测试", code: "cs")]),
            kind: .fullPinyin,
            in: rimeDir
        )
        try Data("mañana\t420000\nespañol\t415000\n".utf8)
            .write(to: LanguageDictManager.dictFileURL(dictCode: "es", in: langDir))

        let snap = DictionaryInventory.inspect(
            rimeDir: rimeDir,
            languageDictDir: langDir,
            installationId: "ifboard-ios-test01"
        )
        XCTAssertEqual(snap.userDbNames, ["rime_ice.userdb"])
        XCTAssertGreaterThan(snap.userDbTotalBytes, 0)
        XCTAssertEqual(snap.syncSnapshotCount, 1)
        XCTAssertEqual(snap.chineseLearnedWordCount, 2)
        XCTAssertEqual(snap.forgottenWordCount, 1)
        XCTAssertEqual(snap.personalCompletionCount, 1)
        XCTAssertEqual(snap.fullCustomPhraseCount, 1)
        XCTAssertEqual(snap.doubleCustomPhraseCount, 0)
        XCTAssertFalse(snap.grammarModelInstalled)
        XCTAssertEqual(snap.installedLanguageDicts.map(\.dictCode), ["es"])
        XCTAssertEqual(snap.installedLanguageDicts.first?.wordCount, 2)

        // 核心安全断言：只读盘点绝不删除或修改任何 .userdb 文件
        XCTAssertTrue(FileManager.default.fileExists(atPath: dbSentinel.path))
        XCTAssertEqual(try String(contentsOf: dbSentinel, encoding: .utf8), "MANIFEST-000001\n")
    }

    // MARK: - 3. 词库多源镜像过滤与 SHA-256 严格校验

    func testDictionaryMirrorPolicyHTTPSFilterAndChecksumVerification() {
        let urls = DictionaryMirrorPolicy.sanitizedHTTPSURLs([
            "http://insecure.example.com/es.txt",
            "https://raw.githubusercontent.com/org/repo/es_50k.txt",
            "https://cdn.jsdelivr.net/gh/org/repo/es_50k.txt",
            "https://raw.githubusercontent.com/org/repo/es_50k.txt", // duplicate
            "not a url",
        ])
        XCTAssertEqual(urls.map(\.absoluteString), [
            "https://raw.githubusercontent.com/org/repo/es_50k.txt",
            "https://cdn.jsdelivr.net/gh/org/repo/es_50k.txt",
        ])

        let sample = Data("hola 1000\nmañana 800\n".utf8)
        let sha = SHA256.hash(data: sample).map { String(format: "%02x", $0) }.joined()

        XCTAssertEqual(
            DictionaryMirrorPolicy.verify(data: sample, expectedSize: Int64(sample.count), expectedSha256: sha),
            .valid
        )
        XCTAssertEqual(
            DictionaryMirrorPolicy.verify(data: sample, expectedSize: Int64(sample.count + 1), expectedSha256: sha),
            .sizeMismatch(expected: Int64(sample.count + 1), actual: Int64(sample.count))
        )
        if case .sha256Mismatch = DictionaryMirrorPolicy.verify(
            data: sample,
            expectedSize: Int64(sample.count),
            expectedSha256: String(repeating: "0", count: 64)
        ) {
            // expected
        } else {
            XCTFail("应拒绝 SHA-256 不匹配的词库文件")
        }
    }

    // MARK: - 4. 西班牙语词典（内置离线核心词典 + 50k 覆盖 + 变音还原与已知词保护）

    func testSpanishBuiltInCoreDictCompletionDiacriticsAndFallback() {
        // 1. 50k 包元数据与 4 路 HTTPS 镜像完整
        let esPack = LanguageDictManager.packs["es"]
        XCTAssertNotNil(esPack)
        XCTAssertEqual(esPack?.script, .latin)
        XCTAssertEqual(esPack?.sha256.count, 64)
        XCTAssertEqual(DictionaryMirrorPolicy.sanitizedHTTPSURLs(esPack?.urls ?? []).count, 4)
        XCTAssertTrue(LanguageDictManager.hasBuiltInFallback(dictCode: "es"))
        XCTAssertFalse(LanguageDictManager.hasBuiltInFallback(dictCode: "de"))

        // 2. 未下载 50k 词典（或无 App Group）时，离线内置西语词典立即生效并支持忽略重音/ñ/ü 前缀补全
        let mgr = LanguageDictManager()
        let esLocale = Locale(identifier: "es-ES")

        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "manana", limit: 3, locale: esLocale).first, "mañana")
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "espanol", limit: 3, locale: esLocale).first, "español")
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "nino", limit: 3, locale: esLocale).first, "niño")
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "cancion", limit: 3, locale: esLocale).first, "canción")
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "pinguino", limit: 3, locale: esLocale).first, "pingüino")
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "tambien", limit: 3, locale: esLocale).first, "también")

        // 大小写跟随
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "Manana", limit: 2, locale: esLocale).first, "Mañana")
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "ESPANOL", limit: 2, locale: esLocale).first, "ESPAÑOL")

        // 3. 已知词保护与无歧义重音还原（有歧义词 `esta`/`como` 不强改，无歧义词 `manana`/`espanol`/`cancion` 精准还原）
        XCTAssertTrue(mgr.containsKnownWord("hola", dictCode: "es"))
        XCTAssertTrue(mgr.containsKnownWord("mañana", dictCode: "es"))
        XCTAssertTrue(mgr.containsKnownWord("español", dictCode: "es"))
        XCTAssertFalse(mgr.containsKnownWord("manana", dictCode: "es"))
        XCTAssertFalse(mgr.containsKnownWord("xyzqwert", dictCode: "es"))

        XCTAssertEqual(SpanishDictionaryCore.unambiguousAccentRestoration(for: "manana"), "mañana")
        XCTAssertEqual(SpanishDictionaryCore.unambiguousAccentRestoration(for: "Espanol"), "Español")
        XCTAssertEqual(SpanishDictionaryCore.unambiguousAccentRestoration(for: "cancion"), "canción")
        XCTAssertNil(SpanishDictionaryCore.unambiguousAccentRestoration(for: "esta"))
        XCTAssertNil(SpanishDictionaryCore.unambiguousAccentRestoration(for: "como"))
        XCTAssertNil(SpanishDictionaryCore.unambiguousAccentRestoration(for: "mañana"))

        // 4. 加载 50k 外部词典后优先使用完整词典（能命中内置词典里没有的长尾词）
        let custom50k = LanguageDictManager.parseCleanedTsv(
            dictCode: "es",
            text: "murciélago\t5000\nmañana\t420000\n"
        )
        mgr.putLoadedForTest(custom50k)
        XCTAssertEqual(mgr.complete(dictCode: "es", prefix: "murcie", limit: 2, locale: esLocale).first, "murciélago")
        XCTAssertTrue(mgr.containsKnownWord("murciélago", dictCode: "es"))
    }
}
