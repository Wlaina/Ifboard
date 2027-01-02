import AVFoundation
import CoreImage
import SwiftUI
import UIKit

/// 纯 CoreImage 生成高清黑白二维码（iOS 15+，零第三方依赖）
enum QRCodeRenderer {
    private static let context = CIContext()

    static func image(for text: String, size: CGFloat = 220) -> UIImage? {
        guard let data = text.data(using: .utf8),
              let filter = CIFilter(name: "CIQRCodeGenerator") else {
            return nil
        }
        filter.setValue(data, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter.outputImage else { return nil }
        let extent = output.extent.integral
        guard extent.width > 0, extent.height > 0 else { return nil }
        let scale = max(1, floor(size / max(extent.width, extent.height)))
        let scaled = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        guard let cgImage = context.createCGImage(scaled, from: scaled.extent) else { return nil }
        return UIImage(cgImage: cgImage)
    }
}

/// 展示二维码的 SwiftUI 卡片视图
struct QRCodeCardView: View {
    let payload: String
    let caption: String
    var size: CGFloat = 200

    var body: some View {
        VStack(spacing: 8) {
            if let uiImage = QRCodeRenderer.image(for: payload, size: size * 2) {
                Image(uiImage: uiImage)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .frame(width: size, height: size)
                    .padding(12)
                    .background(Color.white, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .stroke(Color.black.opacity(0.08), lineWidth: 1)
                    )
            } else {
                Text("二维码生成失败，请改用复制文字")
                    .font(.caption)
                    .foregroundStyle(Color.secondary)
            }
            Text(caption)
                .font(.caption)
                .foregroundStyle(Color.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 6)
    }
}

/// AVFoundation 相机扫码弹窗（iOS 15+，自动处理权限拒绝、无相机/模拟器降级提示）
struct QRScannerSheetView: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    let hint: String
    let onScanned: (String) -> Void

    @State private var authState: CameraState = .checking
    @State private var didScan = false

    enum CameraState: Equatable {
        case checking
        case ready
        case unavailable(String)
    }

    var body: some View {
        CompatNavigationStack {
            ZStack {
                switch authState {
                case .checking:
                    ProgressView("正在打开相机…")
                case .ready:
                    CameraQRPreviewView { code in
                        guard !didScan else { return }
                        didScan = true
                        onScanned(code)
                        dismiss()
                    }
                    .ignoresSafeArea(edges: .bottom)
                    .overlay(alignment: .center) {
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                            .stroke(Color.white.opacity(0.85), lineWidth: 2.5)
                            .frame(width: 230, height: 230)
                            .allowsHitTesting(false)
                    }
                    .overlay(alignment: .bottom) {
                        Text(hint)
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(Color.white)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .background(Color.black.opacity(0.6), in: Capsule())
                            .padding(.bottom, 28)
                    }
                case .unavailable(let reason):
                    VStack(spacing: 14) {
                        Image(systemName: "camera.fill")
                            .font(.largeTitle)
                            .foregroundStyle(Color.secondary)
                        Text(reason)
                            .font(.subheadline)
                            .foregroundStyle(Color.secondary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 28)
                        Button("打开系统设置") {
                            if let url = URL(string: UIApplication.openSettingsURLString) {
                                UIApplication.shared.open(url)
                            }
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .onAppear {
                checkCameraAvailability()
            }
        }
    }

    private func checkCameraAvailability() {
        guard AVCaptureDevice.default(for: .video) != nil else {
            authState = .unavailable("当前设备没有可用相机，请改用「粘贴」填入。")
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            authState = .ready
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                DispatchQueue.main.async {
                    authState = granted
                        ? .ready
                        : .unavailable("未开启相机权限，请在系统设置中允许 Ifboard 访问相机，或改用「粘贴」填入。")
                }
            }
        case .denied, .restricted:
            authState = .unavailable("未开启相机权限，请在系统设置中允许 Ifboard 访问相机，或改用「粘贴」填入。")
        @unknown default:
            authState = .unavailable("无法访问相机，请改用「粘贴」填入。")
        }
    }
}

private struct CameraQRPreviewView: UIViewControllerRepresentable {
    let onCode: (String) -> Void

    func makeUIViewController(context: Context) -> CameraQRPreviewController {
        let vc = CameraQRPreviewController()
        vc.onCode = onCode
        return vc
    }

    func updateUIViewController(_ uiViewController: CameraQRPreviewController, context: Context) {
        uiViewController.onCode = onCode
    }
}

private final class CameraQRPreviewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var onCode: ((String) -> Void)?

    private let session = AVCaptureSession()
    private let sessionQueue = DispatchQueue(label: "io.github.wlaina.ifboard.qr.camera")
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private var isConfigured = false
    private var hasDelivered = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        previewLayer = layer

        sessionQueue.async { [weak self] in
            self?.configureSessionIfNeeded()
        }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        hasDelivered = false
        sessionQueue.async { [weak self] in
            guard let self, self.isConfigured, !self.session.isRunning else { return }
            self.session.startRunning()
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        sessionQueue.async { [weak self] in
            guard let self, self.session.isRunning else { return }
            self.session.stopRunning()
        }
    }

    private func configureSessionIfNeeded() {
        guard !isConfigured else { return }
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device),
              session.canAddInput(input) else {
            return
        }
        session.addInput(input)

        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else { return }
        session.addOutput(output)
        output.setMetadataObjectsDelegate(self, queue: DispatchQueue.main)
        if output.availableMetadataObjectTypes.contains(.qr) {
            output.metadataObjectTypes = [.qr]
        }
        isConfigured = true
        session.startRunning()
    }

    func metadataOutput(
        _ output: AVCaptureMetadataOutput,
        didOutput metadataObjects: [AVMetadataObject],
        from connection: AVCaptureConnection
    ) {
        guard !hasDelivered else { return }
        for obj in metadataObjects {
            if let readable = obj as? AVMetadataMachineReadableCodeObject,
               let text = readable.stringValue,
               !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                hasDelivered = true
                let gen = UINotificationFeedbackGenerator()
                gen.notificationOccurred(.success)
                sessionQueue.async { [weak self] in
                    self?.session.stopRunning()
                }
                onCode?(text)
                return
            }
        }
    }
}
