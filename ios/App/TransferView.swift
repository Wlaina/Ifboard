import PhotosUI
import QuickLook
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// 通过 `PhotosPicker` 流式导出相册照片/视频为临时文件，不把大视频整块读进内存
private struct PickedMediaFile: Transferable {
    let fileURL: URL
    let fileName: String
    let mimeType: String

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .movie) { received in
            try Self.copyToTemp(received.file, defaultExt: "mov", mime: "video/quicktime")
        }
        FileRepresentation(importedContentType: .image) { received in
            try Self.copyToTemp(received.file, defaultExt: "jpg", mime: "image/jpeg")
        }
        FileRepresentation(importedContentType: .data) { received in
            try Self.copyToTemp(received.file, defaultExt: "bin", mime: "application/octet-stream")
        }
    }

    private static func copyToTemp(_ src: URL, defaultExt: String, mime: String) throws -> PickedMediaFile {
        let dir = SharedSettings.shared.transferCacheDirectory()
            .appendingPathComponent("picked", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)

        let rawName = src.lastPathComponent.isEmpty ? "media.\(defaultExt)" : src.lastPathComponent
        let clean = FileTransferProtocol.safeFileName(rawName)
        let ext = src.pathExtension.isEmpty ? defaultExt : src.pathExtension
        let dst = dir.appendingPathComponent("\(UUID().uuidString).\(ext)")
        try FileManager.default.copyItem(at: src, to: dst)
        let effectiveMime = FileTransferProtocol.mimeType(forFileName: clean)
        return PickedMediaFile(
            fileURL: dst,
            fileName: clean,
            mimeType: effectiveMime == "application/octet-stream" ? mime : effectiveMime
        )
    }
}

/// 系统 QuickLook 预览包装（用于直接打开收到的文档、图片、视频、音频等）
private struct QuickLookPreviewSheet: UIViewControllerRepresentable {
    let url: URL

    func makeCoordinator() -> Coordinator {
        Coordinator(url: url)
    }

    func makeUIViewController(context: Context) -> UINavigationController {
        let controller = QLPreviewController()
        controller.dataSource = context.coordinator
        return UINavigationController(rootViewController: controller)
    }

    func updateUIViewController(_ uiViewController: UINavigationController, context: Context) {}

    final class Coordinator: NSObject, QLPreviewControllerDataSource {
        let url: URL
        init(url: URL) { self.url = url }

        func numberOfPreviewItems(in controller: QLPreviewController) -> Int { 1 }
        func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> QLPreviewItem {
            url as NSURL
        }
    }
}

/// 系统分享表包装（用于把收到的文件分享给其他 App）
private struct ActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

private struct IdentifiableURL: Identifiable {
    let id = UUID()
    let url: URL
}

/// 主 App「传输文件」页（路由：`ifboard://transfer`）：
/// - 保持前台局域网长连接（`xfer=1`），自动接收电脑或安卓经电脑转发的文件；
/// - 登录 OneDrive 时自动轮询云端发给本机的加密文件，不在局域网时自动经 OneDrive 发送；
/// - 支持从「文件」App 或相册多选发送、接收 Share Extension 交接的文件、查看进度/速度/取消、以及预览/分享/删除已收文件。
struct TransferView: View {
    @ObservedObject private var manager = FileTransferManager.shared
    @State private var showFileImporter = false
    @State private var photoSelection: [PhotosPickerItem] = []
    @State private var isLoadingPhotos = false

    @State private var renameTargetId: String? = nil
    @State private var renameTargetTitle: String = ""
    @State private var renameInput: String = ""
    @State private var showRenameAlert = false

    @State private var previewItem: IdentifiableURL? = nil
    @State private var shareItem: IdentifiableURL? = nil
    @State private var pendingDeleteFile: ReceivedFileItem? = nil

    var body: some View {
        Form {
            if !FeatureAvailability.transferEnabled {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Label("文件传输已关闭", systemImage: "slash.circle")
                            .font(.headline)
                            .foregroundStyle(.secondary)
                        Text("你已在「同步与传输」中关闭了文件传输开关。关闭期间不会发送也不会接收任何文件，重新开启后即可继续使用。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 6)
                }
            } else {
                statusSection
                devicesSection
                sendSection
                if !manager.tasks.isEmpty {
                    tasksSection
                }
                receivedFilesSection
            }
        }
        .warmFormStyle()
        .navigationTitle("传输文件")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button {
                    manager.refreshConnectionAndCloud()
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .accessibilityLabel("刷新连接与文件")
            }
        }
        .onAppear {
            manager.onTransferPageAppear()
        }
        .onDisappear {
            manager.onTransferPageDisappear()
        }
        .fileImporter(
            isPresented: $showFileImporter,
            allowedContentTypes: [.item],
            allowsMultipleSelection: true
        ) { result in
            handleImportedFiles(result)
        }
        .onChange(of: photoSelection) { newItems in
            guard !newItems.isEmpty else { return }
            loadPickedPhotos(newItems)
        }
        .alert(renameTargetTitle, isPresented: $showRenameAlert) {
            TextField("留空恢复默认名字", text: $renameInput)
            Button("确定") {
                guard let id = renameTargetId else { return }
                let newName = renameInput
                Task {
                    if let err = await manager.renameDevice(id: id, newName: newName) {
                        manager.bannerNotice = err
                    } else {
                        manager.bannerNotice = "已发送改名请求，正在同步到所有设备"
                    }
                }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("新名字会经电脑同步到所有设备。")
        }
        .alert("删除已收到的文件？", isPresented: Binding(
            get: { pendingDeleteFile != nil },
            set: { if !$0 { pendingDeleteFile = nil } }
        )) {
            Button("删除", role: .destructive) {
                if let file = pendingDeleteFile {
                    manager.deleteReceivedFile(file)
                }
                pendingDeleteFile = nil
            }
            Button("取消", role: .cancel) {
                pendingDeleteFile = nil
            }
        } message: {
            Text(pendingDeleteFile?.fileName ?? "")
        }
        .sheet(item: $previewItem) { item in
            QuickLookPreviewSheet(url: item.url)
                .ignoresSafeArea()
        }
        .sheet(item: $shareItem) { item in
            ActivityShareSheet(items: [item.url])
        }
    }

    // MARK: Sections

    private var statusSection: some View {
        Section {
            HStack(spacing: 10) {
                Circle()
                    .fill(manager.isLanConnected ? Color.green : ((manager.hasCloudRelay || OneDriveClient.shared.isLoggedIn) ? Color.blue : Color.orange))
                    .frame(width: 10, height: 10)
                VStack(alignment: .leading, spacing: 3) {
                    Text(manager.statusMessage)
                        .font(.subheadline)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("iOS 仅在前台打开 Ifboard 时接收文件；不在局域网时优先经云中转收发（单文件 ≤ 100 MB），超限时可自动回落 OneDrive。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            if let notice = manager.bannerNotice, !notice.isEmpty {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "info.circle.fill")
                        .foregroundStyle(.blue)
                    Text(notice)
                        .font(.caption)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer()
                    Button {
                        manager.bannerNotice = nil
                    } label: {
                        Image(systemName: "xmark")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                }
            }

            HStack {
                Text("本机名称")
                Spacer()
                Text(manager.myDisplayName)
                    .foregroundStyle(.secondary)
                Button("改名") {
                    renameTargetId = ClipSyncManager.shared.deviceId
                    renameTargetTitle = "给本机改名"
                    renameInput = manager.myDisplayName
                    showRenameAlert = true
                }
                .font(.caption)
                .disabled(!manager.isLanConnected)
            }

            HStack {
                Text("云中转跨网络")
                Spacer()
                Text(manager.hasCloudRelay ? (ClipSyncManager.shared.isRelayConnected ? "已连接（单文件 ≤ 100 MB）" : "已启用（单文件 ≤ 100 MB）") : "未配置")
                    .font(.caption)
                    .foregroundStyle(manager.hasCloudRelay ? .green : .secondary)
            }

            HStack {
                Text("OneDrive 跨网络")
                Spacer()
                Text(OneDriveClient.shared.isLoggedIn ? "已登录（\(OneDriveClient.shared.account ?? "OneDrive")）" : "未登录")
                    .font(.caption)
                    .foregroundStyle(OneDriveClient.shared.isLoggedIn ? .green : .secondary)
            }
        } header: {
            Text("连接状态")
        }
    }

    private var devicesSection: some View {
        Section {
            if manager.peers.isEmpty {
                Text("还没有发现目标设备：请确认已开启「剪贴板同步」并完成配对，在同一局域网连上电脑一次后，这里会列出电脑和其他手机；或配置云中转 / 登录 OneDrive 跨网络发现设备。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                ForEach(manager.peers) { peer in
                    let isSelected = (manager.selectedTargetId == peer.id)
                    HStack(spacing: 10) {
                        Circle()
                            .fill(peer.online ? Color.green : Color.secondary.opacity(0.45))
                            .frame(width: 9, height: 9)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(peer.name)
                                .font(.body)
                                .fontWeight(isSelected ? .semibold : .regular)
                            Text(peerSubtitle(peer))
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if isSelected {
                            Image(systemName: "checkmark.circle.fill")
                                .foregroundStyle(Color.accentColor)
                        }
                    }
                    .contentShape(Rectangle())
                    .onTapGesture {
                        manager.selectedTargetId = peer.id
                    }
                    .contextMenu {
                        if manager.isLanConnected {
                            Button("给 \(peer.name) 改名") {
                                renameTargetId = peer.id
                                renameTargetTitle = "给 \(peer.name) 改名"
                                renameInput = peer.name
                                showRenameAlert = true
                            }
                        }
                    }
                }
            }
        } header: {
            Text("发给谁")
        } footer: {
            if !manager.peers.isEmpty {
                Text("长按设备可改名（连着电脑时同步到所有设备）。发给其他手机时经电脑转发，不在局域网时优先经云中转加密发送，超限时回落 OneDrive。")
            }
        }
    }

    private var sendSection: some View {
        Section("发送文件") {
            if !manager.stagedFiles.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("待发送队列（\(manager.stagedFiles.count) 个）")
                            .font(.subheadline)
                            .fontWeight(.medium)
                        Spacer()
                        Button("清空", role: .destructive) {
                            manager.clearStagedFiles()
                        }
                        .font(.caption)
                    }
                    ForEach(manager.stagedFiles) { item in
                        HStack {
                            Image(systemName: "doc")
                                .foregroundStyle(.secondary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.fileName)
                                    .font(.footnote)
                                    .lineLimit(1)
                                Text(FileTransferProtocol.formatByteCount(item.sizeBytes))
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Button {
                                manager.removeStagedFile(id: item.id)
                            } label: {
                                Image(systemName: "minus.circle")
                                    .foregroundStyle(.secondary)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    Button {
                        manager.sendStagedFiles()
                    } label: {
                        HStack {
                            Spacer()
                            Label("立即发送到 \(selectedTargetName)", systemImage: "paperplane.fill")
                                .fontWeight(.semibold)
                            Spacer()
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .padding(.top, 4)
                }
                .padding(.vertical, 4)
            }

            Button {
                showFileImporter = true
            } label: {
                Label("从「文件」App 选择文件发送", systemImage: "folder")
            }

            PhotosPicker(
                selection: $photoSelection,
                maxSelectionCount: 20,
                matching: .any(of: [.images, .videos]),
                photoLibrary: .shared()
            ) {
                HStack {
                    Label("从相册选择照片 / 视频发送", systemImage: "photo.on.rectangle.angled")
                    if isLoadingPhotos {
                        Spacer()
                        ProgressView()
                    }
                }
            }
            .disabled(isLoadingPhotos)
        }
    }

    private var tasksSection: some View {
        Section {
            ForEach(manager.tasks) { task in
                TransferTaskRow(task: task) {
                    manager.cancelTask(id: task.id)
                } onOpenFile: { url in
                    previewItem = IdentifiableURL(url: url)
                }
            }
        } header: {
            HStack {
                Text("收发进度")
                Spacer()
                if manager.tasks.contains(where: { !$0.isActive }) {
                    Button("清除已完成") {
                        manager.clearFinishedTasks()
                    }
                    .font(.caption)
                    .textCase(nil)
                }
            }
        }
    }

    private var receivedFilesSection: some View {
        Section {
            if manager.receivedFiles.isEmpty {
                Text("还没有收到文件。收到的文件会保存在本 App 的 Documents 目录，可在系统「文件 → 我的 iPhone → Ifboard」中随时访问。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                ForEach(manager.receivedFiles) { file in
                    HStack(spacing: 10) {
                        Button {
                            previewItem = IdentifiableURL(url: file.url)
                        } label: {
                            HStack(spacing: 10) {
                                Image(systemName: iconName(for: file.fileName))
                                    .foregroundStyle(Color.accentColor)
                                    .frame(width: 24)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(file.fileName)
                                        .font(.subheadline)
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                    Text("\(FileTransferProtocol.formatByteCount(file.sizeBytes)) · \(formatDate(file.modifiedAt))")
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                        .buttonStyle(.plain)

                        Spacer()

                        Button {
                            shareItem = IdentifiableURL(url: file.url)
                        } label: {
                            Image(systemName: "square.and.arrow.up")
                                .font(.body)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("分享 \(file.fileName)")

                        Button(role: .destructive) {
                            pendingDeleteFile = file
                        } label: {
                            Image(systemName: "trash")
                                .font(.body)
                                .foregroundStyle(.red)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("删除 \(file.fileName)")
                    }
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        Button(role: .destructive) {
                            pendingDeleteFile = file
                        } label: {
                            Label("删除", systemImage: "trash")
                        }
                    }
                }
            }
        } header: {
            Text("已收到的文件（\(manager.receivedFiles.count)）")
        } footer: {
            Text("文件保存在「文件 → 我的 iPhone → Ifboard」。点文件名可预览，点分享按钮可转存到其他应用。")
        }
    }

    // MARK: Actions & Helpers

    private var selectedTargetPeer: FileTransferProtocol.Peer? {
        manager.peers.first(where: { $0.id == manager.selectedTargetId })
            ?? manager.peers.first(where: { $0.hub })
            ?? manager.peers.first
    }

    private var selectedTargetName: String {
        selectedTargetPeer?.name ?? "电脑"
    }

    private func peerSubtitle(_ peer: FileTransferProtocol.Peer) -> String {
        let kind = peer.platformLabel
        let state: String
        if peer.online {
            state = peer.hub ? "局域网直连在线" : "在线 · 经电脑转发"
        } else if manager.hasCloudRelay {
            state = peer.hub ? "不在局域网 · 经云中转收发" : "离线 · 经云中转发送，对方联网后自动接收"
        } else if peer.hub && OneDriveClient.shared.isLoggedIn {
            state = "不在局域网 · 经 OneDrive 收发"
        } else if peer.hub {
            state = "未连接"
        } else if OneDriveClient.shared.isLoggedIn {
            state = "离线 · 经 OneDrive 发送，对方联网后自动下载"
        } else {
            state = "离线 · 电脑会先收下，对方上线后转发"
        }
        return "\(kind) · \(state)"
    }

    private func handleImportedFiles(_ result: Result<[URL], Error>) {
        switch result {
        case .failure(let error):
            manager.bannerNotice = "选择文件失败：\(error.localizedDescription)"
        case .success(let urls):
            guard !urls.isEmpty else { return }
            var outgoing: [TransferOutgoingFile] = []
            for url in urls {
                let scoped = url.startAccessingSecurityScopedResource()
                let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
                let size = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
                if scoped { url.stopAccessingSecurityScopedResource() }
                outgoing.append(TransferOutgoingFile(
                    url: url,
                    fileName: url.lastPathComponent,
                    sizeBytes: size,
                    isTemporaryCopy: false,
                    needsSecurityScope: true
                ))
            }
            manager.sendFiles(outgoing, to: selectedTargetPeer)
        }
    }

    private func loadPickedPhotos(_ items: [PhotosPickerItem]) {
        isLoadingPhotos = true
        Task {
            defer {
                isLoadingPhotos = false
                photoSelection = []
            }
            var outgoing: [TransferOutgoingFile] = []
            for item in items {
                if let picked = try? await item.loadTransferable(type: PickedMediaFile.self) {
                    outgoing.append(TransferOutgoingFile(
                        url: picked.fileURL,
                        fileName: picked.fileName,
                        mimeType: picked.mimeType,
                        isTemporaryCopy: true,
                        needsSecurityScope: false
                    ))
                }
            }
            if outgoing.isEmpty {
                manager.bannerNotice = "未能读取选中的照片或视频"
            } else {
                manager.sendFiles(outgoing, to: selectedTargetPeer)
            }
        }
    }

    private func iconName(for fileName: String) -> String {
        let ext = FileTransferProtocol.splitFileName(fileName).ext.lowercased()
        switch ext {
        case ".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic", ".heif":
            return "photo"
        case ".mp4", ".mov", ".m4v", ".mkv":
            return "film"
        case ".mp3", ".m4a", ".wav", ".flac":
            return "music.note"
        case ".pdf":
            return "doc.richtext"
        case ".zip", ".7z", ".rar", ".tar", ".gz":
            return "doc.zipper"
        default:
            return "doc"
        }
    }

    private func formatDate(_ date: Date) -> String {
        let df = DateFormatter()
        df.dateFormat = "MM-dd HH:mm"
        return df.string(from: date)
    }
}

private struct TransferTaskRow: View {
    let task: TransferTaskItem
    let onCancel: () -> Void
    let onOpenFile: (URL) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                Image(systemName: task.outgoing ? "arrow.up.circle.fill" : "arrow.down.circle.fill")
                    .foregroundStyle(iconColor)
                VStack(alignment: .leading, spacing: 2) {
                    Text(task.fileName)
                        .font(.subheadline)
                        .fontWeight(.medium)
                        .lineLimit(1)
                    Text("\(task.outgoing ? "发给" : "来自") \(task.peerName) · \(task.channel.rawValue)")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                if task.isActive {
                    Button("取消") {
                        onCancel()
                    }
                    .font(.caption)
                    .buttonStyle(.bordered)
                    .tint(.red)
                } else if let url = task.savedURL {
                    Button("打开") {
                        onOpenFile(url)
                    }
                    .font(.caption)
                    .buttonStyle(.bordered)
                }
            }

            if task.isActive {
                ProgressView(value: task.progress)
                HStack {
                    let pct = Int((task.progress * 100).rounded())
                    Text("\(FileTransferProtocol.formatByteCount(task.transferredBytes)) / \(FileTransferProtocol.formatByteCount(task.totalBytes)) (\(pct)%)")
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                    Spacer()
                    let speedText = FileTransferProtocol.formatSpeed(task.bytesPerSecond)
                    if !speedText.isEmpty {
                        Text(speedText)
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    } else if let note = task.note {
                        Text(note)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
            } else if let note = task.note, !note.isEmpty {
                Text(note)
                    .font(.caption)
                    .foregroundStyle(task.state == .failed ? .red : .secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.vertical, 2)
    }

    private var iconColor: Color {
        switch task.state {
        case .running: return .blue
        case .done: return .green
        case .relayed: return .teal
        case .failed: return .red
        case .cancelled: return .orange
        }
    }
}
