import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// 供 SwiftUI `.fileExporter` 导出的备份文档（支持明文 `.zip` 与加密 `.ifbbackup`）
struct ZipBackupFileDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.zip, .data] }
    var data: Data

    init(data: Data) {
        self.data = data
    }

    init(configuration: ReadConfiguration) throws {
        self.data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

struct CloudBackupItem: Identifiable, Equatable {
    var id: String { fileName }
    let fileName: String

    var isEncryptedFileName: Bool {
        fileName.lowercased().hasSuffix(".\(EncryptedBackupEnvelope.fileExtension)")
    }
}

enum BackupServiceError: Error, LocalizedError {
    case exceedsCloudLimit(actualMB: Double)
    case cloudUnavailable
    case emptyArchive
    case downloadFailed
    case passwordRequired

    var errorDescription: String? {
        switch self {
        case .exceedsCloudLimit(let mb):
            return String(format: "备份包大小为 %.1f MB，超过云端备份 20 MB 上限，请改用「导出到本地文件」进行本地备份。", mb)
        case .cloudUnavailable:
            return "当前未配置支持云端备份的主同步方式（请先在「同步与传输」中启用 Cloudflare、自建中继、WebDAV 或 OneDrive）。"
        case .emptyArchive:
            return "备份包里没有可恢复的设置或词库内容。"
        case .downloadFailed:
            return "下载云端备份失败，请检查网络后重试。"
        case .passwordRequired:
            return "这是一份加密备份，请输入备份密码后恢复。"
        }
    }
}

/// 本地与云端备份打包/恢复服务（仅主 App 使用，严格对齐三端规格 D）
enum BackupService {
    private static let rimeFilesToBackup: [String] = [
        WordLearner.manualFile,
        WordLearner.blockFile,
        WordLearner.learnFile,
        "custom_phrase.txt",
        "custom_phrase_double.txt",
        "touch_model.json",
    ]

    static var platformTag: String {
        SharedSettings.isPadDevice ? "ipados" : "ios"
    }

    static var deviceShortName: String {
        ClipSyncManager.shared.rawSystemDeviceName
    }

    static func buildBackupArchive(password: String? = nil) throws -> (fileName: String, data: Data, itemCount: Int, encrypted: Bool) {
        let s = SharedSettings.shared
        let rimeDir = s.rimeUserDataDirectory()
        var entries: [SimpleZipArchive.Entry] = []

        // 1. 过滤后的用户偏好（严格不含设备号、配对密钥、WebDAV 密码、OneDrive 令牌、同步进度）
        let rawPrefs = s.exportBackupPreferences()
        let cleanPrefs = BackupPolicy.filterBackupPreferences(rawPrefs)
        let prefsData = try JSONSerialization.data(withJSONObject: cleanPrefs, options: [.prettyPrinted, .sortedKeys])
        entries.append(SimpleZipArchive.Entry(path: "prefs.json", data: prefsData))

        // 2. 用户词条、屏蔽表、自定义短语、触摸模型与英文学词（不含 installation.yaml、同步状态、大模型或外语词典）
        for name in rimeFilesToBackup where BackupPolicy.isAllowedBackupRimeFile(name) {
            let url = rimeDir.appendingPathComponent(name)
            if let data = try? Data(contentsOf: url), !data.isEmpty {
                entries.append(SimpleZipArchive.Entry(path: "rime/\(name)", data: data))
            }
        }

        // 2b. 常用语（支持多行与顺序）
        QuickPhraseStore.shared.reloadIfChanged()
        if let qpData = try? Data(contentsOf: QuickPhraseStore.shared.fileURL), !qpData.isEmpty {
            entries.append(SimpleZipArchive.Entry(path: QuickPhraseStore.fileName, data: qpData))
        }

        // 3. 本机导出的中文词库快照（sync/<self>/*.userdb.txt），不包含 installation.yaml
        let instId = s.dictSyncInstallationId
        if let ownDir = ChineseUserDict.ownSyncDir(rimeDir: rimeDir, installationId: instId),
           let files = try? FileManager.default.contentsOfDirectory(at: ownDir, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles]) {
            for f in files where RimeSyncLayout.isUserDbSnapshotFile(f.lastPathComponent) {
                if let data = try? Data(contentsOf: f), !data.isEmpty {
                    entries.append(SimpleZipArchive.Entry(path: "userdb/\(f.lastPathComponent)", data: data))
                }
            }
        }

        // 4. 清单元数据（不含任何敏感信息）
        let appVersion = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "?"
        let manifest: [String: Any] = [
            "format": 1,
            "platform": platformTag,
            "appVersion": appVersion,
            "createdAtMs": ClipboardStore.nowMs(),
        ]
        let manifestData = try JSONSerialization.data(withJSONObject: manifest, options: [.prettyPrinted, .sortedKeys])
        entries.append(SimpleZipArchive.Entry(path: "manifest.json", data: manifestData))

        let zipData = SimpleZipArchive.pack(entries)
        let pwd = password?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let payloadData: Data
        let isEncrypted: Bool
        if !pwd.isEmpty {
            payloadData = try EncryptedBackupEnvelope.encrypt(plainData: zipData, password: pwd)
            isEncrypted = true
        } else {
            payloadData = zipData
            isEncrypted = false
        }
        let fileName = BackupPolicy.makeBackupFileName(
            platform: platformTag,
            deviceName: deviceShortName,
            encrypted: isEncrypted
        )
        return (fileName, payloadData, entries.count, isEncrypted)
    }

    static func restoreBackupArchive(_ rawData: Data, password: String? = nil) throws -> String {
        // 先在内存中完成解密与解包校验；密码错误或文件损坏绝不修改任何本地文件与用户库
        let zipData: Data
        if EncryptedBackupEnvelope.isEncrypted(rawData) {
            let pwd = password?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !pwd.isEmpty else { throw BackupServiceError.passwordRequired }
            zipData = try EncryptedBackupEnvelope.decrypt(encryptedData: rawData, password: pwd)
        } else {
            zipData = rawData
        }
        let entries = try SimpleZipArchive.unpack(zipData)
        guard !entries.isEmpty else { throw BackupServiceError.emptyArchive }

        let s = SharedSettings.shared
        let rimeDir = s.rimeUserDataDirectory()
        let fm = FileManager.default
        try fm.createDirectory(at: rimeDir, withIntermediateDirectories: true)

        var restoredPrefs = 0
        var restoredFiles = 0
        var restoredUserDbs = 0
        var restoredQuickPhrases = false

        let hasLocalSyncCreds = OneDriveClient.shared.isLoggedIn
            || (PairingKeychain.shared.loadString(for: .webDavPassword)?.isEmpty == false)

        for entry in entries {
            if entry.path == "prefs.json" {
                if let obj = try? JSONSerialization.jsonObject(with: entry.data, options: []) as? [String: Any] {
                    restoredPrefs = s.applyBackupPreferences(obj, hasLocalSyncCredentials: hasLocalSyncCreds)
                }
            } else if entry.path == QuickPhraseStore.fileName {
                if QuickPhraseStore.shared.importJSONData(entry.data) {
                    restoredQuickPhrases = true
                } else if !QuickPhraseStore.shared.allItems().isEmpty {
                    restoredQuickPhrases = true
                }
                if !s.isAppGroupAvailable, let json = QuickPhraseStore.shared.exportJSONString() {
                    s.quickPhrasesBridgeJSON = json
                }
            } else if entry.path.hasPrefix("rime/") {
                let name = String(entry.path.dropFirst("rime/".count))
                guard !name.contains("/"), BackupPolicy.isAllowedBackupRimeFile(name) else { continue }
                let target = rimeDir.appendingPathComponent(name)
                try RimeSettingsSync.writeAtomically(data: entry.data, to: target)
                restoredFiles += 1
            } else if entry.path.hasPrefix("userdb/") {
                let name = String(entry.path.dropFirst("userdb/".count))
                guard !name.contains("/"), RimeSyncLayout.isUserDbSnapshotFile(name) else { continue }
                let importDir = RimeSyncLayout.localDeviceSyncDir(userDataDir: rimeDir, installationId: "backup_import")
                try fm.createDirectory(at: importDir, withIntermediateDirectories: true)
                let target = importDir.appendingPathComponent(name)
                try RimeSettingsSync.writeAtomically(data: entry.data, to: target)
                restoredUserDbs += 1
            }
        }

        guard restoredPrefs > 0 || restoredFiles > 0 || restoredUserDbs > 0 || restoredQuickPhrases else {
            throw BackupServiceError.emptyArchive
        }

        // 规格 D：清空本机同步进度，保留本机设备号/密钥/凭证，并在导入后首次同步前询问冲突策略
        s.clearSyncProgressForBackupImport()
        s.rimeDataReloadToken += 1
        SettingsBridge.shared.sync()

        let qpNote = restoredQuickPhrases ? "、常用语" : ""
        return "已恢复 \(restoredPrefs) 项设置、\(restoredFiles) 个词条/短语文件、\(restoredUserDbs) 份词库快照\(qpNote)。本机设备号与账号凭证已保留；下次同步前会询问以云端还是以备份为准。"
    }

    static func backupToCloud(password: String? = nil) async throws -> String {
        guard let handle = RimeDictSyncManager.shared.activePrimaryBackupHandle() else {
            throw BackupServiceError.cloudUnavailable
        }
        let built = try buildBackupArchive(password: password)
        if built.data.count > BackupPolicy.maxCloudBackupBytes {
            let mb = Double(built.data.count) / (1024.0 * 1024.0)
            throw BackupServiceError.exceedsCloudLimit(actualMB: mb)
        }
        let dirPath = "\(RimeSyncLayout.normalizedBaseDir(handle.baseDir))/\(BackupPolicy.cloudBackupsDirName)"
        try await handle.store.mkcol(dirPath)
        let remotePath = "\(dirPath)/\(built.fileName)"
        let mime = built.encrypted ? "application/octet-stream" : "application/zip"
        try await handle.store.put(remotePath, data: built.data, contentType: mime)

        // 每台设备最多留 3 份，自动清理多余旧备份
        let prefix = BackupPolicy.devicePrefix(platform: platformTag, deviceName: deviceShortName)
        let allEntries = (try? await handle.store.list(dirPath)) ?? []
        let pruned = BackupPolicy.filesToPrune(allNames: allEntries, devicePrefix: prefix)
        for oldName in pruned {
            try? await handle.deletePath("\(dirPath)/\(oldName)")
        }
        let sizeText = LanguageDictManager.formatSize(Int64(built.data.count))
        let encTag = built.encrypted ? "（已加密）" : ""
        return "已备份到 \(handle.label)：\(built.fileName)（\(sizeText)）\(encTag)"
    }

    static func listCloudBackups() async throws -> (label: String, items: [CloudBackupItem]) {
        guard let handle = RimeDictSyncManager.shared.activePrimaryBackupHandle() else {
            throw BackupServiceError.cloudUnavailable
        }
        let dirPath = "\(RimeSyncLayout.normalizedBaseDir(handle.baseDir))/\(BackupPolicy.cloudBackupsDirName)"
        let entries = (try? await handle.store.list(dirPath)) ?? []
        let files = entries
            .filter { BackupPolicy.isBackupFileName($0) }
            .sorted(by: >)
            .map { CloudBackupItem(fileName: $0) }
        return (handle.label, files)
    }

    static func downloadCloudBackup(fileName: String) async throws -> Data {
        guard let handle = RimeDictSyncManager.shared.activePrimaryBackupHandle() else {
            throw BackupServiceError.cloudUnavailable
        }
        let dirPath = "\(RimeSyncLayout.normalizedBaseDir(handle.baseDir))/\(BackupPolicy.cloudBackupsDirName)"
        let remotePath = "\(dirPath)/\(fileName)"
        guard let data = try await handle.store.get(remotePath), !data.isEmpty else {
            throw BackupServiceError.downloadFailed
        }
        return data
    }

    static func restoreFromCloud(fileName: String, password: String? = nil) async throws -> String {
        let data = try await downloadCloudBackup(fileName: fileName)
        return try restoreBackupArchive(data, password: password)
    }
}

/// 备份与恢复页面（规格 D：本地导出/导入 + 云端备份/恢复）
struct BackupRestoreView: View {
    @ObservedObject var store: SettingsStore
    let onRestored: () -> Void

    @State private var exportDocument: ZipBackupFileDocument?
    @State private var exportFileName: String = "ifboard-backup.zip"
    @State private var exportIsEncrypted: Bool = false
    @State private var showExporter = false
    @State private var showImporter = false

    // 备份加密密码（仅存于内存）
    @State private var encryptBackup: Bool = false
    @State private var backupPassword: String = ""
    @State private var backupPasswordConfirm: String = ""
    @State private var pendingEncryptedRestore: PendingEncryptedRestore?

    // 扫码搬设置（基于既有 BackupPolicy 安全过滤，iOS 端互通）
    @State private var transferQRPayload: SettingsTransferPayload.EncodedResult?
    @State private var showTransferScanner: Bool = false

    @State private var isCloudBusy = false
    @State private var cloudBackups: [CloudBackupItem] = []
    @State private var cloudBackendLabel: String = ""
    @State private var statusMessage: String?
    @State private var errorMessage: String?
    @State private var pendingRestoreCloudItem: CloudBackupItem?

    private struct PendingEncryptedRestore: Identifiable {
        let id = UUID()
        let label: String
        let data: Data
    }

    var body: some View {
        Form {
            Section {
                Toggle("用密码加密本次备份", isOn: $encryptBackup)
                    .warmCardRow()

                if encryptBackup {
                    SecureField("设置备份密码（至少 4 位）", text: $backupPassword)
                        .textContentType(.newPassword)
                        .warmCardRow()
                    SecureField("再次输入备份密码", text: $backupPasswordConfirm)
                        .textContentType(.newPassword)
                        .warmCardRow()
                }
            } header: {
                Text("备份加密（可选）")
            } footer: {
                Text("开启后会用 PBKDF2-SHA256 + AES-256-GCM 加密备份包（.ifbbackup），本地导出和云端备份均生效；恢复时需输入同一密码，密码错误不会改动本机任何数据。")
            }

            Section {
                Button {
                    startLocalExport()
                } label: {
                    Label(
                        encryptBackup ? "导出加密备份（.ifbbackup）" : "导出到本地文件（.zip）",
                        systemImage: encryptBackup ? "lock.doc" : "square.and.arrow.up"
                    )
                    .font(.body.weight(.medium))
                }
                .warmCardRow()

                Button {
                    showImporter = true
                } label: {
                    Label("从本地文件导入恢复（支持 .zip / .ifbbackup）", systemImage: "square.and.arrow.down")
                }
                .warmCardRow()
            } header: {
                Text("本地备份")
            } footer: {
                Text("支持标准 .zip 与加密 .ifbbackup 备份包。导入后会保留本机设备号、配对密钥与账号密码，并清空同步进度以免旧内容盖掉云端新数据。")
            }

            Section {
                Button {
                    startCloudBackup()
                } label: {
                    HStack {
                        Label(isCloudBusy ? "正在处理云端备份…" : "备份到云端", systemImage: "icloud.and.arrow.up")
                            .font(.body.weight(.medium))
                        if isCloudBusy {
                            Spacer()
                            ProgressView()
                        }
                    }
                }
                .disabled(isCloudBusy || !FeatureAvailability.syncEnabled)
                .warmCardRow()

                Button {
                    loadCloudBackupList()
                } label: {
                    Label("刷新云端备份列表", systemImage: "arrow.clockwise")
                }
                .disabled(isCloudBusy || !FeatureAvailability.syncEnabled)
                .warmCardRow()

                if !cloudBackups.isEmpty {
                    ForEach(cloudBackups) { item in
                        Button {
                            pendingRestoreCloudItem = item
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: 4) {
                                        if item.isEncryptedFileName {
                                            Image(systemName: "lock.fill")
                                                .font(.caption2)
                                                .foregroundStyle(AppTheme.brand)
                                        }
                                        Text(item.fileName)
                                            .font(.system(.subheadline, design: .monospaced))
                                            .foregroundStyle(Color.primary)
                                            .lineLimit(1)
                                    }
                                    Text(item.isEncryptedFileName
                                         ? "加密备份 · 点击从 \(cloudBackendLabel) 恢复"
                                         : "点击从 \(cloudBackendLabel) 恢复此备份")
                                        .font(.caption2)
                                        .foregroundStyle(Color.secondary)
                                }
                                Spacer()
                                Image(systemName: "icloud.and.arrow.down")
                                    .foregroundStyle(AppTheme.brand)
                            }
                        }
                        .warmCardRow()
                    }
                } else if !cloudBackendLabel.isEmpty {
                    Text("\(cloudBackendLabel) 的 _backups 目录中暂无备份文件")
                        .font(.caption)
                        .foregroundStyle(Color.secondary)
                        .warmCardRow()
                }
            } header: {
                Text("云端备份（存放在当前主同步的 _backups/）")
            } footer: {
                Text("每台设备最多保留最近 3 份；超过 20 MB 时会提示改用本地备份。")
            }

            if let ok = statusMessage {
                Section("操作结果") {
                    Text(ok)
                        .font(.caption)
                        .foregroundStyle(AppTheme.sage)
                        .fixedSize(horizontal: false, vertical: true)
                        .warmCardRow()
                }
            }

            if let err = errorMessage {
                Section("提示") {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .fixedSize(horizontal: false, vertical: true)
                        .warmCardRow()
                }
            }

            Section {
                Button {
                    generateTransferPayload()
                } label: {
                    Label("生成本机设置二维码", systemImage: "qrcode")
                }
                .warmCardRow()

                if let transfer = transferQRPayload {
                    if transfer.fitsInQRCode {
                        QRCodeCardView(
                            payload: transfer.payload,
                            caption: "已打包 \(transfer.keyCount) 项安全设置（不含密钥、密码与设备号），用另一台 iOS 设备扫描即可搬设置"
                        )
                        .warmCardRow()
                    } else {
                        Text("当前设置项较多（\(transfer.keyCount) 项，超出单个二维码安全容量），请复制迁移码或改用本地备份。")
                            .font(.caption)
                            .foregroundStyle(Color.secondary)
                            .warmCardRow()
                    }

                    Button {
                        UIPasteboard.general.string = transfer.payload
                        ClipSyncManager.shared.noteSelfPasteboardWrite()
                        statusMessage = "已复制设置迁移码（\(transfer.keyCount) 项设置）"
                        errorMessage = nil
                    } label: {
                        Label("复制设置迁移码", systemImage: "doc.on.doc")
                    }
                    .warmCardRow()
                }

                Button {
                    showTransferScanner = true
                } label: {
                    Label("扫码接收设置", systemImage: "qrcode.viewfinder")
                }
                .warmCardRow()

                Button {
                    importTransferPayloadFromPasteboard()
                } label: {
                    Label("从剪贴板粘贴迁移码", systemImage: "doc.on.clipboard")
                }
                .warmCardRow()
            } header: {
                Text("扫码搬设置（iOS 设备间）")
            } footer: {
                Text("只搬运键盘外观、手感、手势与输入偏好，绝不包含设备号、配对密钥或账号密码；若本机已配好同步会完整保留本机同步配置。词库与常用语请使用上方备份包迁移。")
            }

            Section("备份包含与排除说明") {
                VStack(alignment: .leading, spacing: 6) {
                    Text("• 包含：个人设置、常用语、个人补全词条、屏蔽词表、自定义短语、触摸习惯模型、本机学到的词与词库快照。")
                    Text("• 不带：本机设备号、同步进度记录、配对密钥、WebDAV 密码、OneDrive 登录令牌、可重新下载的语言词典。")
                }
                .font(.caption)
                .foregroundStyle(Color.secondary)
                .padding(.vertical, 2)
                .warmCardRow()
            }
        }
        .warmFormStyle()
        .navigationTitle("备份与恢复")
        .navigationBarTitleDisplayMode(.inline)
        .fileExporter(
            isPresented: $showExporter,
            document: exportDocument,
            contentType: exportIsEncrypted ? .data : .zip,
            defaultFilename: exportFileName
        ) { result in
            switch result {
            case .success:
                errorMessage = nil
                statusMessage = "本地备份已导出：\(exportFileName)"
            case .failure(let err):
                errorMessage = "导出失败：\(err.localizedDescription)"
            }
        }
        .fileImporter(
            isPresented: $showImporter,
            allowedContentTypes: [.zip, .data],
            allowsMultipleSelection: false
        ) { result in
            handleLocalImport(result)
        }
        .sheet(item: $pendingEncryptedRestore) { pending in
            BackupPasswordPromptSheet(label: pending.label) { password in
                do {
                    let summary = try BackupService.restoreBackupArchive(pending.data, password: password)
                    errorMessage = nil
                    statusMessage = summary
                    pendingEncryptedRestore = nil
                    onRestored()
                    return nil
                } catch {
                    return error.localizedDescription
                }
            }
        }
        .sheet(isPresented: $showTransferScanner) {
            QRScannerSheetView(
                title: "扫码接收设置",
                hint: "扫描另一台 iOS 设备生成的 Ifboard 设置二维码"
            ) { scanned in
                applySettingsTransferPayload(scanned)
            }
        }
        .confirmationDialog(
            "确认从此云端备份恢复？",
            isPresented: Binding(
                get: { pendingRestoreCloudItem != nil },
                set: { if !$0 { pendingRestoreCloudItem = nil } }
            ),
            titleVisibility: .visible
        ) {
            if let item = pendingRestoreCloudItem {
                Button("下载并恢复「\(item.fileName)」") {
                    startCloudRestore(item)
                }
            }
            Button("取消", role: .cancel) {
                pendingRestoreCloudItem = nil
            }
        } message: {
            Text("会恢复备份里的设置与词条，保留本机设备号与密码凭证；下次同步前会询问以云端还是以备份为准。")
        }
    }

    private func validatedExportPassword() -> String? {
        guard encryptBackup else { return "" }
        let pwd = backupPassword.trimmingCharacters(in: .whitespacesAndNewlines)
        guard pwd.count >= 4 else {
            errorMessage = "加密备份密码至少需要 4 位。"
            return nil
        }
        guard pwd == backupPasswordConfirm.trimmingCharacters(in: .whitespacesAndNewlines) else {
            errorMessage = "两次输入的备份密码不一致。"
            return nil
        }
        return pwd
    }

    private func startLocalExport() {
        guard let pwd = validatedExportPassword() else { return }
        do {
            let built = try BackupService.buildBackupArchive(password: pwd.isEmpty ? nil : pwd)
            exportDocument = ZipBackupFileDocument(data: built.data)
            exportFileName = built.fileName
            exportIsEncrypted = built.encrypted
            errorMessage = nil
            showExporter = true
        } catch {
            errorMessage = "打包备份失败：\(error.localizedDescription)"
        }
    }

    private func handleLocalImport(_ result: Result<[URL], Error>) {
        switch result {
        case .failure(let err):
            errorMessage = "选择文件失败：\(err.localizedDescription)"
        case .success(let urls):
            guard let url = urls.first else { return }
            let accessed = url.startAccessingSecurityScopedResource()
            defer { if accessed { url.stopAccessingSecurityScopedResource() } }
            do {
                let data = try Data(contentsOf: url)
                if EncryptedBackupEnvelope.isEncrypted(data) {
                    errorMessage = nil
                    pendingEncryptedRestore = PendingEncryptedRestore(label: url.lastPathComponent, data: data)
                    return
                }
                let summary = try BackupService.restoreBackupArchive(data)
                errorMessage = nil
                statusMessage = summary
                onRestored()
            } catch {
                errorMessage = "恢复失败：\(error.localizedDescription)"
            }
        }
    }

    private func startCloudBackup() {
        guard !isCloudBusy else { return }
        guard let pwd = validatedExportPassword() else { return }
        isCloudBusy = true
        errorMessage = nil
        statusMessage = encryptBackup ? "正在加密并上传备份到云端…" : "正在打包并上传备份到云端…"
        let effectivePwd = pwd.isEmpty ? nil : pwd
        Task {
            do {
                let summary = try await BackupService.backupToCloud(password: effectivePwd)
                let listRes = try? await BackupService.listCloudBackups()
                await MainActor.run {
                    self.isCloudBusy = false
                    self.statusMessage = summary
                    if let listRes {
                        self.cloudBackendLabel = listRes.label
                        self.cloudBackups = listRes.items
                    }
                }
            } catch {
                await MainActor.run {
                    self.isCloudBusy = false
                    self.statusMessage = nil
                    self.errorMessage = error.localizedDescription
                }
            }
        }
    }

    private func loadCloudBackupList() {
        guard !isCloudBusy else { return }
        isCloudBusy = true
        errorMessage = nil
        Task {
            do {
                let res = try await BackupService.listCloudBackups()
                await MainActor.run {
                    self.isCloudBusy = false
                    self.cloudBackendLabel = res.label
                    self.cloudBackups = res.items
                    self.statusMessage = "已读取 \(res.label) 上的 \(res.items.count) 份云端备份"
                }
            } catch {
                await MainActor.run {
                    self.isCloudBusy = false
                    self.errorMessage = error.localizedDescription
                }
            }
        }
    }

    private func startCloudRestore(_ item: CloudBackupItem) {
        pendingRestoreCloudItem = nil
        guard !isCloudBusy else { return }
        isCloudBusy = true
        errorMessage = nil
        statusMessage = "正在从云端下载 \(item.fileName)…"
        Task {
            do {
                let data = try await BackupService.downloadCloudBackup(fileName: item.fileName)
                if EncryptedBackupEnvelope.isEncrypted(data) {
                    await MainActor.run {
                        self.isCloudBusy = false
                        self.statusMessage = nil
                        self.pendingEncryptedRestore = PendingEncryptedRestore(label: item.fileName, data: data)
                    }
                    return
                }
                let summary = try BackupService.restoreBackupArchive(data)
                await MainActor.run {
                    self.isCloudBusy = false
                    self.statusMessage = summary
                    self.onRestored()
                }
            } catch {
                await MainActor.run {
                    self.isCloudBusy = false
                    self.statusMessage = nil
                    self.errorMessage = error.localizedDescription
                }
            }
        }
    }

    private func generateTransferPayload() {
        do {
            let encoded = try SettingsTransferPayload.encode(rawPrefs: SharedSettings.shared.exportBackupPreferences())
            transferQRPayload = encoded
            errorMessage = nil
            statusMessage = "已生成设置迁移信息（\(encoded.keyCount) 项）"
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func importTransferPayloadFromPasteboard() {
        guard let raw = UIPasteboard.general.string, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            errorMessage = "剪贴板里没有设置迁移码。"
            return
        }
        applySettingsTransferPayload(raw)
    }

    private func applySettingsTransferPayload(_ raw: String) {
        guard let prefs = SettingsTransferPayload.decode(raw), !prefs.isEmpty else {
            errorMessage = "未识别到有效的 Ifboard 设置迁移码或二维码。"
            return
        }
        let hasLocalSyncCreds = OneDriveClient.shared.isLoggedIn
            || (PairingKeychain.shared.loadString(for: .webDavPassword)?.isEmpty == false)
        let applied = SharedSettings.shared.applyBackupPreferences(prefs, hasLocalSyncCredentials: hasLocalSyncCreds)
        SettingsBridge.shared.sync()
        errorMessage = nil
        statusMessage = "已接收并应用 \(applied) 项设置（本机设备号、密钥与现有同步配置已保留）。"
        onRestored()
    }
}

/// 恢复加密备份时的密码输入弹窗（解密失败原地报错，绝不修改本地数据）
private struct BackupPasswordPromptSheet: View {
    @Environment(\.dismiss) private var dismiss
    let label: String
    let onSubmit: (String) -> String?

    @State private var password: String = ""
    @State private var errorText: String?

    var body: some View {
        CompatNavigationStack {
            Form {
                Section {
                    Text("备份文件「\(label)」已加密，请输入备份时设置的密码。")
                        .font(.footnote)
                        .foregroundStyle(Color.secondary)
                        .warmCardRow()

                    SecureField("输入备份密码", text: $password)
                        .warmCardRow()

                    if let err = errorText {
                        Text(err)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .warmCardRow()
                    }
                } header: {
                    Text("解密备份")
                } footer: {
                    Text("密码校验完全在内存中完成，密码错误不会改动本机任何设置或词库。")
                }
            }
            .warmFormStyle()
            .navigationTitle("输入备份密码")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("解密并恢复") {
                        if let err = onSubmit(password) {
                            errorText = err
                        } else {
                            dismiss()
                        }
                    }
                    .disabled(password.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }
}

/// 一键检查更新与同步页面（规格 E：iOS 词库随 App 一起更新，只列软件更新、已下载的语言词典和同步，不出现做不到的项目）
struct OneClickCheckView: View {
    @ObservedObject var dictSyncVM: DictSyncViewModel
    let onRefreshAll: () -> Void

    struct CheckRow: Identifiable, Equatable {
        enum Status: Equatable {
            case idle
            case checking
            case upToDate
            case updateAvailable
            case warning
            case failed
        }
        let id: String
        let title: String
        var detail: String
        var status: Status
    }

    @State private var isChecking = false
    @State private var isUpdatingAll = false
    @State private var rows: [CheckRow] = [
        CheckRow(id: "app", title: "软件更新", detail: "等待检查", status: .idle),
        CheckRow(id: "dicts", title: "已下载的语言词典", detail: "等待检查", status: .idle),
        CheckRow(id: "sync", title: "多设备同步", detail: "等待检查", status: .idle),
    ]
    @State private var latestReleaseURL: URL?
    @State private var latestVersionFound: String?
    @State private var skippedVersionNotice: String?
    @State private var dictsToReinstall: [String] = []

    private var hasUpdatableItems: Bool {
        latestReleaseURL != nil || !dictsToReinstall.isEmpty
    }

    var body: some View {
        Form {
            Section {
                Button {
                    runAllChecks()
                } label: {
                    HStack {
                        Label(isChecking ? "正在逐项检查…" : "检查更新与同步", systemImage: "arrow.triangle.2.circlepath.circle")
                            .font(.body.weight(.semibold))
                        if isChecking {
                            Spacer()
                            ProgressView()
                        }
                    }
                }
                .buttonStyle(.borderedProminent)
                .disabled(isChecking || isUpdatingAll)
                .warmCardRow()

                if hasUpdatableItems {
                    Button {
                        runUpdateAll()
                    } label: {
                        HStack {
                            Label(isUpdatingAll ? "正在更新…" : "全部更新", systemImage: "arrow.down.circle.fill")
                                .font(.body.weight(.semibold))
                            if isUpdatingAll {
                                Spacer()
                                ProgressView()
                            }
                        }
                    }
                    .buttonStyle(.bordered)
                    .disabled(isChecking || isUpdatingAll)
                    .warmCardRow()
                }
            } footer: {
                Text("雾凇和万象两份拼音词库随安装包一起更新，不单独下载；此处只检查软件更新、已下载的语言词典和多设备同步。")
            }

            Section("检查结果") {
                ForEach(rows) { row in
                    HStack(alignment: .top, spacing: 10) {
                        statusIcon(row.status)
                            .padding(.top, 2)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(row.title)
                                .font(.subheadline.weight(.medium))
                            Text(row.detail)
                                .font(.caption)
                                .foregroundStyle(Color.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                            if row.id == "app", let url = latestReleaseURL {
                                HStack(spacing: 14) {
                                    Link("前往 GitHub 发布页查看新版本", destination: url)
                                        .font(.caption.weight(.medium))
                                    if let ver = latestVersionFound {
                                        Button(skippedVersionNotice == ver ? "已跳过此版本" : "跳过此版本") {
                                            UpdateCheck.skipVersion(ver)
                                            skippedVersionNotice = ver
                                            onRefreshAll()
                                        }
                                        .font(.caption.weight(.medium))
                                        .foregroundStyle(AppTheme.muted)
                                        .disabled(skippedVersionNotice == ver)
                                    }
                                }
                                .padding(.top, 2)
                            }
                        }
                    }
                    .padding(.vertical, 2)
                    .warmCardRow()
                }
            }
        }
        .warmFormStyle()
        .navigationTitle("检查更新与同步")
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder
    private func statusIcon(_ status: CheckRow.Status) -> some View {
        switch status {
        case .idle:
            Image(systemName: "circle.dashed").foregroundStyle(Color.secondary)
        case .checking:
            ProgressView().controlSize(.small)
        case .upToDate:
            Image(systemName: "checkmark.circle.fill").foregroundStyle(AppTheme.sage)
        case .updateAvailable:
            Image(systemName: "arrow.down.circle.fill").foregroundStyle(AppTheme.brand)
        case .warning:
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(AppTheme.amber)
        case .failed:
            Image(systemName: "xmark.circle.fill").foregroundStyle(.red)
        }
    }

    @MainActor
    private func updateRow(id: String, detail: String, status: CheckRow.Status) {
        if let idx = rows.firstIndex(where: { $0.id == id }) {
            rows[idx].detail = detail
            rows[idx].status = status
        }
    }

    @MainActor
    private func runAllChecks() {
        guard !isChecking else { return }
        isChecking = true
        latestReleaseURL = nil
        latestVersionFound = nil
        skippedVersionNotice = nil
        dictsToReinstall = []
        updateRow(id: "app", detail: "正在检查最新版本…", status: .checking)
        updateRow(id: "dicts", detail: "等待检查", status: .idle)
        updateRow(id: "sync", detail: "等待检查", status: .idle)

        Task { @MainActor in
            // 1. 软件更新
            await checkSoftwareUpdate()

            // 2. 已下载的语言词典
            updateRow(id: "dicts", detail: "正在核对已下载的语言词典…", status: .checking)
            checkLanguageDicts()

            // 3. 多设备同步
            updateRow(id: "sync", detail: "正在执行同步…", status: .checking)
            await runSyncCheck()

            self.isChecking = false
            self.onRefreshAll()
        }
    }

    private func checkSoftwareUpdate() async {
        let currentVersion = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "0"
        guard let url = URL(string: "https://api.github.com/repos/Wlaina/Ifboard/releases/latest") else {
            await MainActor.run { updateRow(id: "app", detail: "当前版本 \(currentVersion)", status: .upToDate) }
            return
        }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 10
        cfg.timeoutIntervalForResource = 12
        let session = URLSession(configuration: cfg)
        defer { session.invalidateAndCancel() }
        do {
            var req = URLRequest(url: url)
            req.setValue("Ifboard-iOS", forHTTPHeaderField: "User-Agent")
            let (data, resp) = try await session.data(for: req)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            guard (200...299).contains(code),
                  let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let tag = json["tag_name"] as? String else {
                await MainActor.run {
                    updateRow(id: "app", detail: "当前版本 \(currentVersion)（检查失败，HTTP \(code)）", status: .failed)
                }
                return
            }
            let latest = UpdateReminderPolicy.normalizeVersion(tag)
            let htmlUrl = (json["html_url"] as? String).flatMap(URL.init(string:))
            let hasNewer = Self.compareSemVer(latest, isNewerThan: currentVersion)
            SharedSettings.shared.lastUpdateCheck = Date().timeIntervalSince1970
            SharedSettings.shared.foundVersion = latest
            SettingsBridge.shared.syncInBackground()
            await MainActor.run {
                if hasNewer {
                    self.latestVersionFound = latest
                    self.latestReleaseURL = htmlUrl ?? URL(string: UpdateReminderPolicy.releaseURLString(for: latest))
                    updateRow(id: "app", detail: "发现新版本 \(latest)（当前 \(currentVersion)）", status: .updateAvailable)
                } else {
                    updateRow(id: "app", detail: "已是最新版本（\(currentVersion)）", status: .upToDate)
                }
            }
        } catch {
            await MainActor.run {
                updateRow(id: "app", detail: "当前版本 \(currentVersion)（网络不可用：\(error.localizedDescription)）", status: .failed)
            }
        }
    }

    @MainActor
    private func checkLanguageDicts() {
        guard SharedSettings.shared.isAppGroupAvailable,
              let dir = SharedSettings.shared.sharedLanguageDictDirectory() else {
            updateRow(id: "dicts", detail: "当前签名未启用 App Group，未使用按需下载的外语词典", status: .upToDate)
            return
        }
        let recorded = SharedSettings.shared.downloadedDictLanguages
        var installed: [String] = []
        var broken: [String] = []
        for code in recorded {
            if LanguageDictManager.isInstalled(dictCode: code, in: dir) {
                installed.append(code)
            } else if LanguageDictManager.packs[code] != nil {
                broken.append(code)
            }
        }
        dictsToReinstall = broken
        if !broken.isEmpty {
            updateRow(id: "dicts", detail: "发现 \(broken.count) 份已记录词典缺失或待重新下载（\(broken.joined(separator: "、"))）", status: .updateAvailable)
        } else if installed.isEmpty {
            updateRow(id: "dicts", detail: "未下载额外语言词典（可在「语言与键盘布局」按需下载）", status: .upToDate)
        } else {
            let names = installed.map { code in
                KeyboardCatalog.languages.first(where: { $0.dictCode == code })?.zhName ?? code
            }
            updateRow(id: "dicts", detail: "已下载 \(installed.count) 份语言词典（\(names.joined(separator: "、"))），均为最新清单", status: .upToDate)
        }
    }

    private func runSyncCheck() async {
        guard FeatureAvailability.syncEnabled else {
            await MainActor.run {
                updateRow(id: "sync", detail: "「同步」总开关已关闭，已跳过", status: .warning)
            }
            return
        }
        if SharedSettings.shared.backupPendingSyncConflict {
            await MainActor.run {
                updateRow(id: "sync", detail: "刚刚恢复了备份：请前往「同步与传输」点「立即同步」选择以云端还是以备份为准", status: .warning)
            }
            return
        }
        guard RimeDictSyncManager.shared.isSyncConfigured else {
            await MainActor.run {
                updateRow(id: "sync", detail: "尚未配置云同步通道（当前：\(SharedSettings.shared.syncMethod.displayName)）", status: .warning)
            }
            return
        }
        do {
            let res = try await RimeDictSyncManager.shared.syncFromMainApp()
            await MainActor.run {
                dictSyncVM.reload()
                updateRow(id: "sync", detail: "同步完成：\(res.summaryText)", status: .upToDate)
            }
        } catch {
            await MainActor.run {
                updateRow(id: "sync", detail: error.localizedDescription, status: .failed)
            }
        }
    }

    private func runUpdateAll() {
        guard !isUpdatingAll else { return }
        isUpdatingAll = true
        let toRepair = dictsToReinstall
        let dir = SharedSettings.shared.sharedLanguageDictDirectory()
        Task { @MainActor in
            for code in toRepair {
                try? await LanguageDictManager.shared.downloadAndInstall(dictCode: code, into: dir)
            }
            self.dictsToReinstall = []
            self.checkLanguageDicts()
            self.isUpdatingAll = false
            if let url = self.latestReleaseURL {
                await UIApplication.shared.open(url)
            }
        }
    }

    static func compareSemVer(_ a: String, isNewerThan b: String) -> Bool {
        UpdateReminderPolicy.compareSemVer(a, isNewerThan: b)
    }
}
