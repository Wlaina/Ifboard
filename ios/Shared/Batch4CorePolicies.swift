import CryptoKit
import Foundation

// MARK: - 1. Rime 自定义短语无损文档模型（custom_phrase.txt / custom_phrase_double.txt）

/// 词库管理：Rime 自定义短语文档（`tabledb` 格式：`文本<Tab>编码[<Tab>权重]`）。
/// - 完整保留文件头部 `#` 注释与非空注释行，绝不破坏用户原有注释或未识别行；
/// - 仅通过原子写入修改自定义短语文本文件，绝不自动清理或触碰任何 `.userdb` 用户词库。
public struct CustomPhraseDocument: Equatable {
    public enum Kind: String, CaseIterable, Identifiable, Equatable {
        case fullPinyin = "custom_phrase.txt"
        case doublePinyin = "custom_phrase_double.txt"

        public var id: String { rawValue }
        public var fileName: String { rawValue }

        public var displayName: String {
            switch self {
            case .fullPinyin: return "全拼自定义短语"
            case .doublePinyin: return "双拼自定义短语"
            }
        }

        public var defaultHeaderLines: [String] {
            [
                "# Rime table",
                "# coding: utf-8",
                "#@/db_name\t\(fileName)",
                "#@/db_type\ttabledb",
                "#",
                "# 以 Tab 分隔：文本<Tab>编码[<Tab>权重]",
            ]
        }
    }

    public struct Item: Identifiable, Equatable, Hashable {
        public let id: UUID
        public var text: String
        public var code: String
        public var weight: Int?

        public init(id: UUID = UUID(), text: String, code: String, weight: Int? = nil) {
            self.id = id
            self.text = text
            self.code = code
            self.weight = weight
        }

        /// 渲染为标准 Rime 自定义短语行（`文本\t编码` 或 `文本\t编码\t权重`）
        public func renderLine() -> String {
            let cleanText = text.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanCode = code.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !cleanText.isEmpty, !cleanCode.isEmpty else { return "" }
            if let weight {
                return "\(cleanText)\t\(cleanCode)\t\(weight)"
            }
            return "\(cleanText)\t\(cleanCode)"
        }

        /// 表单与导入校验（合法返回 nil，非法返回中文错误提示）
        public static func validate(text: String, code: String, weightText: String = "") -> String? {
            let cleanText = text.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanCode = code.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if cleanText.isEmpty {
                return "请输入短语内容"
            }
            if cleanText.contains("\t") || cleanText.contains("\n") || cleanText.contains("\r") {
                return "短语内容不能包含制表符或换行"
            }
            if cleanCode.isEmpty {
                return "请输入触发编码（如邮箱缩写或字母编码）"
            }
            if cleanCode.count > 48 {
                return "编码长度不能超过 48 个字符"
            }
            let validCode = cleanCode.unicodeScalars.allSatisfy { s in
                (s.value >= 97 && s.value <= 122)
                    || (s.value >= 48 && s.value <= 57)
                    || s.value == 59 // ';' 兼容微软/搜狗/紫光双拼
                    || s.value == 39 // '\'' 分词符
            }
            if !validCode {
                return "编码仅支持英文字母、数字、分号或分词符"
            }
            let cleanWeight = weightText.trimmingCharacters(in: .whitespacesAndNewlines)
            if !cleanWeight.isEmpty {
                guard let w = Int(cleanWeight), w >= 0, w <= 999_999_999 else {
                    return "权重需为 0 以上的整数，或留空"
                }
            }
            return nil
        }
    }

    public var headerLines: [String]
    public var items: [Item]
    /// 保留用户文件中未按标准 2/3 列解析的原始行，防止保存时意外丢失手写内容
    public var preservedExtraLines: [String]

    public init(
        headerLines: [String] = [],
        items: [Item] = [],
        preservedExtraLines: [String] = []
    ) {
        self.headerLines = headerLines
        self.items = items
        self.preservedExtraLines = preservedExtraLines
    }

    public static func parse(_ rawText: String, kind: Kind = .fullPinyin) -> CustomPhraseDocument {
        let normalized = rawText
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        var headerLines: [String] = []
        var items: [Item] = []
        var extraLines: [String] = []
        var sawDataSection = false

        for rawLine in normalized.components(separatedBy: "\n") {
            let trimmed = rawLine.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty {
                continue
            }
            if trimmed.hasPrefix("#") {
                if !sawDataSection {
                    headerLines.append(rawLine)
                } else {
                    extraLines.append(rawLine)
                }
                continue
            }
            sawDataSection = true
            let parts = rawLine.split(separator: "\t", omittingEmptySubsequences: false)
            if parts.count >= 2 {
                let text = String(parts[0]).trimmingCharacters(in: .whitespaces)
                let code = String(parts[1]).trimmingCharacters(in: .whitespaces).lowercased()
                let weight: Int?
                if parts.count >= 3 {
                    let rawW = String(parts[2]).trimmingCharacters(in: .whitespaces)
                    weight = rawW.isEmpty ? nil : Int(rawW)
                } else {
                    weight = nil
                }
                if !text.isEmpty && !code.isEmpty {
                    items.append(Item(text: text, code: code, weight: weight))
                    continue
                }
            }
            extraLines.append(rawLine)
        }

        if headerLines.isEmpty {
            headerLines = kind.defaultHeaderLines
        }
        return CustomPhraseDocument(
            headerLines: headerLines,
            items: items,
            preservedExtraLines: extraLines
        )
    }

    public func serialize(kind: Kind = .fullPinyin) -> String {
        var lines: [String] = headerLines.isEmpty ? kind.defaultHeaderLines : headerLines
        if !items.isEmpty || !preservedExtraLines.isEmpty {
            lines.append("")
        }
        for item in items {
            let rendered = item.renderLine()
            if !rendered.isEmpty {
                lines.append(rendered)
            }
        }
        for extra in preservedExtraLines where !extra.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            lines.append(extra)
        }
        return lines.joined(separator: "\n") + "\n"
    }

    /// 批量导入标准 Rime 自定义短语文本（支持 `文本<Tab>编码[<Tab>权重]`），按 `(text, code)` 去重且不覆盖已有条目
    @discardableResult
    public mutating func mergeImportedText(_ rawText: String) -> Int {
        let parsed = Self.parse(rawText)
        var existingKeys = Set(items.map { "\($0.text)\u{0000}\($0.code.lowercased())" })
        var added = 0
        for item in parsed.items {
            guard Item.validate(
                text: item.text,
                code: item.code,
                weightText: item.weight.map(String.init) ?? ""
            ) == nil else {
                continue
            }
            let key = "\(item.text)\u{0000}\(item.code.lowercased())"
            if existingKeys.insert(key).inserted {
                items.append(Item(text: item.text, code: item.code.lowercased(), weight: item.weight))
                added += 1
            }
        }
        return added
    }

    public static func load(kind: Kind, in rimeDir: URL) -> CustomPhraseDocument {
        let url = rimeDir.appendingPathComponent(kind.fileName)
        guard let raw = try? String(contentsOf: url, encoding: .utf8) else {
            return CustomPhraseDocument(headerLines: kind.defaultHeaderLines)
        }
        return parse(raw, kind: kind)
    }

    public static func save(_ doc: CustomPhraseDocument, kind: Kind, in rimeDir: URL) throws {
        try FileManager.default.createDirectory(at: rimeDir, withIntermediateDirectories: true)
        let url = rimeDir.appendingPathComponent(kind.fileName)
        let text = doc.serialize(kind: kind)
        try RimeSettingsSync.writeAtomically(data: Data(text.utf8), to: url)
    }
}

// MARK: - 2. 词库与用户数据只读盘点模型（严禁任何自动清理）

/// 词库管理只读盘点：汇总本机用户词库、同步快照、自定义短语、语法模型与外语词典占用。
/// 全部方法只执行只读扫描，绝不删除、重置或改写任何用户词库文件。
public enum DictionaryInventory {
    public static let grammarModelFileName = "wanxiang-lts-zh-hans.gram"

    public struct InstalledLanguageDict: Equatable, Identifiable {
        public var id: String { dictCode }
        public let dictCode: String
        public let sizeBytes: Int64
        public let wordCount: Int

        public init(dictCode: String, sizeBytes: Int64, wordCount: Int) {
            self.dictCode = dictCode
            self.sizeBytes = sizeBytes
            self.wordCount = wordCount
        }
    }

    public struct Snapshot: Equatable {
        public let userDbNames: [String]
        public let userDbTotalBytes: Int64
        public let syncSnapshotCount: Int
        public let syncSnapshotBytes: Int64
        public let chineseLearnedWordCount: Int
        public let englishLearnedWordCount: Int
        public let forgottenWordCount: Int
        public let personalCompletionCount: Int
        public let fullCustomPhraseCount: Int
        public let doubleCustomPhraseCount: Int
        public let grammarModelInstalled: Bool
        public let grammarModelBytes: Int64
        public let installedLanguageDicts: [InstalledLanguageDict]

        public var userDbCount: Int { userDbNames.count }
        public var totalInstalledLanguageDictBytes: Int64 {
            installedLanguageDicts.reduce(0) { $0 + $1.sizeBytes }
        }

        public init(
            userDbNames: [String] = [],
            userDbTotalBytes: Int64 = 0,
            syncSnapshotCount: Int = 0,
            syncSnapshotBytes: Int64 = 0,
            chineseLearnedWordCount: Int = 0,
            englishLearnedWordCount: Int = 0,
            forgottenWordCount: Int = 0,
            personalCompletionCount: Int = 0,
            fullCustomPhraseCount: Int = 0,
            doubleCustomPhraseCount: Int = 0,
            grammarModelInstalled: Bool = false,
            grammarModelBytes: Int64 = 0,
            installedLanguageDicts: [InstalledLanguageDict] = []
        ) {
            self.userDbNames = userDbNames
            self.userDbTotalBytes = userDbTotalBytes
            self.syncSnapshotCount = syncSnapshotCount
            self.syncSnapshotBytes = syncSnapshotBytes
            self.chineseLearnedWordCount = chineseLearnedWordCount
            self.englishLearnedWordCount = englishLearnedWordCount
            self.forgottenWordCount = forgottenWordCount
            self.personalCompletionCount = personalCompletionCount
            self.fullCustomPhraseCount = fullCustomPhraseCount
            self.doubleCustomPhraseCount = doubleCustomPhraseCount
            self.grammarModelInstalled = grammarModelInstalled
            self.grammarModelBytes = grammarModelBytes
            self.installedLanguageDicts = installedLanguageDicts
        }
    }

    public static func inspect(
        rimeDir: URL,
        languageDictDir: URL?,
        installationId: String? = nil
    ) -> Snapshot {
        let fm = FileManager.default

        // 1. 只读扫描 *.userdb 目录体积
        var userDbNames: [String] = []
        var userDbBytes: Int64 = 0
        if let entries = try? fm.contentsOfDirectory(
            at: rimeDir,
            includingPropertiesForKeys: [.isDirectoryKey],
            options: [.skipsHiddenFiles]
        ) {
            for entry in entries {
                let name = entry.lastPathComponent
                let isDir = (try? entry.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) ?? false
                if isDir && name.hasSuffix(".userdb") && !name.hasPrefix(".") {
                    userDbNames.append(name)
                    userDbBytes += directorySizeBytes(entry)
                }
            }
        }
        userDbNames.sort()

        // 2. 只读扫描本机同步快照与中文学词数
        var syncSnapCount = 0
        var syncSnapBytes: Int64 = 0
        var chineseCount = 0
        if let ownSyncDir = ChineseUserDict.ownSyncDir(rimeDir: rimeDir, installationId: installationId),
           let files = try? fm.contentsOfDirectory(at: ownSyncDir, includingPropertiesForKeys: [.fileSizeKey]) {
            for file in files where RimeSyncLayout.isUserDbSnapshotFile(file.lastPathComponent) {
                syncSnapCount += 1
                syncSnapBytes += fileSizeBytes(file)
            }
            chineseCount = ChineseUserDict.list(in: ownSyncDir).count
        }

        // 3. 英文学词、已忘记词、个人补全与自定义短语条数
        let learner = WordLearner()
        let englishCount = learner.listLearned(in: rimeDir).count
        let forgottenCount = WordLearner.readBlocked(in: rimeDir).count
        let manualText = WordLearner.readManualText(in: rimeDir)
        let manualCount = WordLearner.parseManual(manualText).count
        let fullCustomCount = CustomPhraseDocument.load(kind: .fullPinyin, in: rimeDir).items.count
        let doubleCustomCount = CustomPhraseDocument.load(kind: .doublePinyin, in: rimeDir).items.count

        // 4. 万象语法模型状态（只读）
        let gramURL = rimeDir.appendingPathComponent(grammarModelFileName)
        let gramBytes = fileSizeBytes(gramURL)

        // 5. 已安装外语词典（只读）
        var installedLangs: [InstalledLanguageDict] = []
        if let languageDictDir {
            for code in LanguageDictManager.packs.keys.sorted() {
                let url = LanguageDictManager.dictFileURL(dictCode: code, in: languageDictDir)
                let size = fileSizeBytes(url)
                if size > 0 {
                    let count = countNonEmptyLines(at: url)
                    installedLangs.append(InstalledLanguageDict(dictCode: code, sizeBytes: size, wordCount: count))
                }
            }
        }

        return Snapshot(
            userDbNames: userDbNames,
            userDbTotalBytes: userDbBytes,
            syncSnapshotCount: syncSnapCount,
            syncSnapshotBytes: syncSnapBytes,
            chineseLearnedWordCount: chineseCount,
            englishLearnedWordCount: englishCount,
            forgottenWordCount: forgottenCount,
            personalCompletionCount: manualCount,
            fullCustomPhraseCount: fullCustomCount,
            doubleCustomPhraseCount: doubleCustomCount,
            grammarModelInstalled: gramBytes > 0,
            grammarModelBytes: gramBytes,
            installedLanguageDicts: installedLangs
        )
    }

    private static func fileSizeBytes(_ url: URL) -> Int64 {
        ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.int64Value ?? 0
    }

    private static func directorySizeBytes(_ dir: URL) -> Int64 {
        let fm = FileManager.default
        guard let enumerator = fm.enumerator(
            at: dir,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        var total: Int64 = 0
        for case let fileURL as URL in enumerator {
            guard let vals = try? fileURL.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
                  vals.isRegularFile == true,
                  let sz = vals.fileSize else { continue }
            total += Int64(sz)
        }
        return total
    }

    private static func countNonEmptyLines(at url: URL) -> Int {
        guard let data = try? Data(contentsOf: url), !data.isEmpty else { return 0 }
        var lines = 0
        var hasContentInLine = false
        for byte in data {
            if byte == 0x0A { // '\n'
                if hasContentInLine { lines += 1 }
                hasContentInLine = false
            } else if byte != 0x0D && byte != 0x20 && byte != 0x09 {
                hasContentInLine = true
            }
        }
        if hasContentInLine { lines += 1 }
        return lines
    }
}

// MARK: - 3. 词库下载备用源与严格校验策略

/// 词库多源下载与严格校验策略（仅允许 HTTPS，下载后必须同时通过字节数与 SHA-256 核对）。
public enum DictionaryMirrorPolicy {
    public enum VerificationResult: Equatable {
        case valid
        case sizeMismatch(expected: Int64, actual: Int64)
        case sha256Mismatch(expected: String, actual: String)
    }

    /// 规范化并去重下载候选地址（过滤非 HTTPS 链接，保持主源 → CDN → 备用镜像顺序）
    public static func sanitizedHTTPSURLs(_ rawURLs: [String]) -> [URL] {
        var seen = Set<String>()
        var out: [URL] = []
        for raw in rawURLs {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let url = URL(string: trimmed),
                  url.scheme?.lowercased() == "https",
                  let host = url.host, !host.isEmpty else {
                continue
            }
            if seen.insert(url.absoluteString).inserted {
                out.append(url)
            }
        }
        return out
    }

    /// 对下载的词库字节执行大小与 SHA-256 严格核对
    public static func verify(
        data: Data,
        expectedSize: Int64,
        expectedSha256: String
    ) -> VerificationResult {
        let actualSize = Int64(data.count)
        if expectedSize > 0 && actualSize != expectedSize {
            return .sizeMismatch(expected: expectedSize, actual: actualSize)
        }
        let digest = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        let expectedLower = expectedSha256.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if digest != expectedLower {
            return .sha256Mismatch(expected: expectedLower, actual: digest)
        }
        return .valid
    }
}

// MARK: - 4. 西班牙语内置基础词典与变音辅助核心

/// 西班牙语离线内置核心词典（轻量高频词 + 重音/ñ 还原词表，约 280 词，零网络与零 App Group 依赖）。
/// - 当用户已下载 50k 完整西班牙语词典（`es_50k.txt`）时，优先使用完整 50k 词典；
/// - 当尚未下载或免费签名未启用 App Group 时，自动回落到本内置词典，确保切到西班牙语即刻支持变音与前缀补全（如 `manana`→`mañana`、`espanol`→`español`、`cancion`→`canción`、`pinguino`→`pingüino`）。
public enum SpanishDictionaryCore {
    public static let dictCode = "es"

    /// 西班牙语高频与重音/ñ/ü 常用词表（`词\t相对词频`，均为公开通用语言词汇）
    public static let coreTsv: String = """
    que\t900000
    de\t880000
    no\t860000
    la\t850000
    el\t840000
    es\t830000
    en\t820000
    lo\t800000
    un\t790000
    por\t780000
    qué\t770000
    me\t760000
    una\t750000
    te\t740000
    los\t730000
    se\t720000
    con\t710000
    para\t700000
    mi\t690000
    está\t680000
    si\t670000
    sí\t665000
    pero\t660000
    las\t650000
    bien\t640000
    yo\t630000
    su\t620000
    eso\t610000
    aquí\t600000
    más\t595000
    como\t590000
    cómo\t585000
    estoy\t580000
    todo\t570000
    esta\t565000
    vamos\t560000
    muy\t555000
    hay\t550000
    ahora\t545000
    algo\t540000
    tengo\t535000
    nos\t530000
    tú\t525000
    nada\t520000
    cuando\t515000
    cuándo\t510000
    él\t505000
    sólo\t500000
    estás\t495000
    así\t490000
    puedo\t485000
    quiero\t480000
    hola\t475000
    gracias\t470000
    bueno\t465000
    buena\t460000
    buenos\t455000
    buenas\t450000
    días\t445000
    día\t440000
    noche\t435000
    noches\t430000
    tarde\t425000
    tardes\t420000
    mañana\t420000
    español\t415000
    española\t410000
    españoles\t405000
    España\t400000
    también\t395000
    después\t390000
    dónde\t385000
    donde\t380000
    quién\t375000
    quien\t370000
    porque\t365000
    porqué\t360000
    están\t355000
    será\t350000
    serán\t345000
    había\t340000
    tenía\t335000
    podría\t330000
    debería\t325000
    todavía\t320000
    además\t315000
    quizás\t310000
    ojalá\t305000
    aún\t300000
    allí\t295000
    ahí\t290000
    adiós\t285000
    perdón\t280000
    señor\t275000
    señora\t270000
    señorita\t265000
    niño\t260000
    niña\t255000
    niños\t250000
    año\t248000
    años\t245000
    sueño\t240000
    pequeño\t235000
    pequeña\t230000
    otoño\t225000
    cumpleaños\t220000
    compañero\t215000
    compañía\t210000
    montaña\t205000
    enseñar\t200000
    baño\t195000
    daño\t190000
    dueño\t185000
    país\t182000
    países\t180000
    canción\t178000
    corazón\t176000
    información\t174000
    educación\t172000
    comunicación\t170000
    situación\t168000
    solución\t166000
    decisión\t164000
    dirección\t162000
    estación\t160000
    habitación\t158000
    atención\t156000
    relación\t154000
    ocasión\t152000
    opción\t150000
    opinión\t148000
    razón\t146000
    región\t144000
    reunión\t142000
    acción\t140000
    elección\t138000
    lección\t136000
    nación\t134000
    pasión\t132000
    posición\t130000
    producción\t128000
    profesión\t126000
    protección\t124000
    reacción\t122000
    sección\t120000
    selección\t118000
    sesión\t116000
    televisión\t114000
    tradición\t112000
    versión\t110000
    visión\t108000
    teléfono\t106000
    número\t104000
    música\t102000
    página\t100000
    película\t98000
    periódico\t96000
    público\t94000
    médico\t92000
    código\t90000
    rápido\t88000
    rápida\t86000
    fácil\t84000
    difícil\t82000
    último\t80000
    última\t78000
    próximo\t76000
    próxima\t74000
    sábado\t72000
    miércoles\t70000
    inglés\t68000
    francés\t66000
    alemán\t64000
    japonés\t62000
    portugués\t60000
    café\t58000
    sofá\t56000
    menú\t54000
    árbol\t52000
    azúcar\t50000
    cámara\t49000
    carácter\t48000
    crédito\t47000
    económico\t46000
    eléctrico\t45000
    energía\t44000
    época\t43000
    éxito\t42000
    fábrica\t41000
    fantástico\t40000
    fútbol\t39000
    galería\t38000
    garantía\t37000
    geografía\t36000
    héroe\t35000
    histórico\t34000
    índice\t33000
    interés\t32000
    jardín\t31000
    jóvenes\t30000
    kilómetro\t29000
    lámpara\t28000
    lápiz\t27000
    línea\t26000
    lógica\t25000
    máquina\t24000
    matemáticas\t23000
    método\t22000
    millón\t21000
    mínimo\t20000
    océano\t19500
    pájaro\t19000
    pantalón\t18500
    plástico\t18000
    policía\t17500
    política\t17000
    práctica\t16500
    príncipe\t16000
    propósito\t15500
    psicología\t15000
    ratón\t14500
    república\t14000
    río\t13500
    salón\t13000
    según\t12500
    semáforo\t12000
    sillón\t11500
    símbolo\t11000
    síntoma\t10500
    técnica\t10000
    teoría\t9500
    término\t9000
    tío\t8800
    tía\t8600
    título\t8400
    tráfico\t8200
    trámite\t8000
    pingüino\t7800
    vergüenza\t7600
    bilingüe\t7400
    antigüedad\t7200
    tiempo\t70000
    trabajo\t69000
    amigo\t68000
    amigos\t67000
    familia\t66000
    ciudad\t65000
    mundo\t64000
    vida\t63000
    agua\t62000
    comida\t61000
    casa\t60000
    escuela\t59000
    dinero\t58000
    problema\t57000
    pregunta\t56000
    respuesta\t55000
    historia\t54000
    ejemplo\t53000
    momento\t52000
    persona\t51000
    nombre\t50000
    verdad\t49000
    siempre\t48000
    nunca\t47000
    entonces\t46000
    mucho\t45000
    mucha\t44000
    muchos\t43000
    poco\t42000
    grande\t41000
    nuevo\t40000
    nueva\t39000
    mejor\t38000
    peor\t37000
    hacer\t36000
    tener\t35000
    poder\t34000
    decir\t33000
    querer\t32000
    saber\t31000
    venir\t30000
    hablar\t29000
    comer\t28000
    vivir\t27000
    escribir\t26000
    leer\t25000
    trabajar\t24000
    estudiar\t23000
    ayudar\t22000
    necesitar\t21000
    esperar\t20000
    encontrar\t19000
    pensar\t18000
    creer\t17000
    sentir\t16000
    llamar\t15000
    llegar\t14000
    pasar\t13000
    volver\t12000
    tomar\t11000
    conocer\t10000
    empezar\t9500
    terminar\t9000
    comprar\t8500
    buscar\t8000
    guardar\t7500
    enviar\t7000
    recibir\t6500
    escuchar\t6000
    viajar\t5500
    dormir\t5000
    """

    public static let builtInDict: LanguageDictManager.LoadedDict = {
        LanguageDictManager.parseCleanedTsv(dictCode: dictCode, text: coreTsv)
    }()

    /// 判断给定单词是否精确存在于西班牙语词典（已安装 50k 词典优先，未安装时查内置核心词典）
    public static func isKnownWord(
        _ word: String,
        installedDict: LanguageDictManager.LoadedDict? = nil
    ) -> Bool {
        let trimmed = word.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 2 else { return false }
        let lower = trimmed.lowercased(with: Locale(identifier: "es-ES"))
        let folded = LanguageDictManager.foldDiacritics(lower)
        guard !folded.isEmpty else { return false }

        func check(in dict: LanguageDictManager.LoadedDict) -> Bool {
            let pool: [LanguageDictManager.DictEntry]
            if folded.count == 1, let first = folded.first {
                pool = dict.buckets1[first] ?? []
            } else {
                pool = dict.buckets2[String(folded.prefix(2))] ?? []
            }
            return pool.contains { $0.word.lowercased(with: Locale(identifier: "es-ES")) == lower }
        }

        if let installedDict, check(in: installedDict) {
            return true
        }
        return check(in: builtInDict)
    }

    /// 如果用户输入了去掉重音/ñ 的西班牙语词（如 `manana`、`espanol`、`cancion`），
    /// 且词典里存在唯一的重音形式（不与无重音词冲突，如 `esta`/`está` 保持用户原意不强制替换），返回还原后的词。
    public static func unambiguousAccentRestoration(
        for word: String,
        installedDict: LanguageDictManager.LoadedDict? = nil
    ) -> String? {
        let trimmed = word.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 3 else { return nil }
        let locale = Locale(identifier: "es-ES")
        let lower = trimmed.lowercased(with: locale)
        let folded = LanguageDictManager.foldDiacritics(lower)
        // 如果本身已经带重音符/ñ，不做替换
        guard lower == folded, folded.count >= 3 else { return nil }

        let dict = installedDict ?? builtInDict
        let pool = dict.buckets2[String(folded.prefix(2))] ?? []
        let exactMatches = pool.filter { $0.folded == folded }
        guard !exactMatches.isEmpty else { return nil }

        // 若无重音版本本身也是合法词（例如 `esta` vs `está`、`como` vs `cómo`），不强制自动改写
        if exactMatches.contains(where: { $0.word.lowercased(with: locale) == lower }) {
            return nil
        }

        guard let top = exactMatches.first else { return nil }
        let lettersOnly = trimmed.filter(\.isLetter)
        if lettersOnly.count >= 2 && lettersOnly.allSatisfy(\.isUppercase) {
            return top.word.uppercased(with: locale)
        }
        if trimmed.first?.isUppercase == true, let first = top.word.first {
            return KeyboardCatalog.uppercaseChar(String(first), locale: locale) + top.word.dropFirst()
        }
        return top.word
    }
}
