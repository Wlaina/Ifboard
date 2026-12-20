import PhotosUI
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// 系统分享表包装。不用 `ShareLink`：它要 iOS 16，还会让程序依赖 iOS 15 没有的 CoreTransferable
struct ActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

/// 从相册选中的照片 / 视频，已导出为临时文件
struct PickedMediaFile {
    let fileURL: URL
    let fileName: String
    let mimeType: String

    /// 系统给的临时文件在回调返回后就会被删掉，所以要在回调里立刻复制；按文件复制，不把大视频整块读进内存
    static func copyToTemp(_ src: URL, defaultExt: String, mime: String) throws -> PickedMediaFile {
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

    static func load(from provider: NSItemProvider) async -> PickedMediaFile? {
        let kinds: [(type: UTType, ext: String, mime: String)] = [
            (.movie, "mov", "video/quicktime"),
            (.image, "jpg", "image/jpeg"),
            (.data, "bin", "application/octet-stream"),
        ]
        guard let kind = kinds.first(where: { provider.hasItemConformingToTypeIdentifier($0.type.identifier) }) else {
            return nil
        }
        return await withCheckedContinuation { continuation in
            _ = provider.loadFileRepresentation(forTypeIdentifier: kind.type.identifier) { url, _ in
                continuation.resume(returning: url.flatMap {
                    try? copyToTemp($0, defaultExt: kind.ext, mime: kind.mime)
                })
            }
        }
    }
}

/// 系统相册选择器：不需要相册权限
struct PhotoPickerSheet: UIViewControllerRepresentable {
    let onPicked: ([NSItemProvider]) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onPicked: onPicked)
    }

    func makeUIViewController(context: Context) -> PHPickerViewController {
        var config = PHPickerConfiguration()
        config.selectionLimit = 20
        config.filter = .any(of: [.images, .videos])
        let controller = PHPickerViewController(configuration: config)
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ uiViewController: PHPickerViewController, context: Context) {}

    final class Coordinator: NSObject, PHPickerViewControllerDelegate {
        private let onPicked: ([NSItemProvider]) -> Void

        init(onPicked: @escaping ([NSItemProvider]) -> Void) {
            self.onPicked = onPicked
        }

        func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
            onPicked(results.map(\.itemProvider))
        }
    }
}
