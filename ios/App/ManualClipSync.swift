import SwiftUI
import UIKit

/// 控制中心按钮、快捷指令、长按桌面图标、`ifboard://clip/…` 触发的手动同步：
/// 做完在底部给一张卡片，说清楚发了什么、收到什么。
@MainActor
final class ManualClipSync: ObservableObject {
    static let shared = ManualClipSync()

    enum Phase: Equatable {
        case idle
        case running(ClipSyncManager.ManualAction)
        case done(ClipSyncManager.ManualResult)
    }

    @Published private(set) var phase: Phase = .idle
    private var hideTask: Task<Void, Never>?

    /// 有手动动作在排队或正在做：回到前台时的自动同步先让一让，免得抢着读剪贴板
    var isBusy: Bool {
        if case .running = phase { return true }
        return ClipActionInbox.pending != nil
    }

    private init() {}

    /// 有排着队的动作就做
    func runPending() {
        guard let raw = ClipActionInbox.take(), let action = ClipSyncManager.ManualAction(rawValue: raw) else { return }
        run(action)
    }

    func run(_ action: ClipSyncManager.ManualAction) {
        if case .running = phase { return }
        hideTask?.cancel()
        phase = .running(action)
        Task {
            // 前台激活完成之前读不到剪贴板
            for _ in 0..<20 where UIApplication.shared.applicationState != .active {
                try? await Task.sleep(nanoseconds: 100_000_000)
            }
            let result = await ClipSyncManager.shared.runManual(action)
            PinSyncManager.shared.sync(minGapMs: 0)
            UINotificationFeedbackGenerator().notificationOccurred(result.ok ? .success : .warning)
            phase = .done(result)
            hideTask = Task {
                try? await Task.sleep(nanoseconds: 8_000_000_000)
                if !Task.isCancelled { phase = .idle }
            }
        }
    }

    func dismiss() {
        hideTask?.cancel()
        phase = .idle
    }
}

/// 底部结果卡片
struct ManualClipSyncCard: View {
    @ObservedObject var model: ManualClipSync

    var body: some View {
        VStack {
            Spacer()
            if model.phase != .idle {
                card
                    .padding(.horizontal, 16)
                    .padding(.bottom, 12)
                    .frame(maxWidth: 520)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.spring(response: 0.36, dampingFraction: 0.86), value: model.phase)
    }

    @ViewBuilder
    private var card: some View {
        HStack(alignment: .top, spacing: 14) {
            switch model.phase {
            case .idle:
                EmptyView()
            case .running(let action):
                ProgressView()
                    .tint(AppTheme.brand)
                    .frame(width: 38, height: 38)
                VStack(alignment: .leading, spacing: 4) {
                    Text(action.runningTitle)
                        .font(.headline)
                    Text("系统问「允许粘贴吗」时，请选允许")
                        .font(.footnote)
                        .foregroundStyle(Color.secondary)
                }
                Spacer(minLength: 0)
            case .done(let r):
                CategoryIconBadge(
                    systemName: r.ok ? "checkmark" : "exclamationmark",
                    tint: r.ok ? AppTheme.sage : AppTheme.amber,
                    background: r.ok ? AppTheme.sageSoft : AppTheme.amberSoft,
                    size: 38
                )
                VStack(alignment: .leading, spacing: 4) {
                    Text(r.title)
                        .font(.headline)
                    if let preview = r.preview {
                        Text(preview)
                            .font(.subheadline)
                            .lineLimit(2)
                    }
                    if let detail = r.detail {
                        Text(detail)
                            .font(.footnote)
                            .foregroundStyle(Color.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                Spacer(minLength: 0)
                Button {
                    model.dismiss()
                } label: {
                    Image(systemName: "xmark")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Color.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .padding(.top, -6)
                .padding(.trailing, -10)
                .accessibilityLabel("关闭")
            }
        }
        .padding(18)
        .background(AppTheme.card, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(AppTheme.border))
        .shadow(color: .black.opacity(0.10), radius: 18, y: 6)
        .accessibilityElement(children: .contain)
    }
}

/// 长按桌面图标的快捷操作（所有系统版本都有）
final class IfboardAppDelegate: NSObject, UIApplicationDelegate {
    #if DEBUG
    /// App 在 iPhone 上只有竖屏；云端测试要让输入框横过来，才看得到横屏键盘
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        DebugTyping.kind != nil || UIDevice.current.userInterfaceIdiom == .pad ? .all : .portrait
    }
    #endif

    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        if let item = options.shortcutItem { ClipQuickActions.handle(item) }
        let config = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        config.delegateClass = IfboardSceneDelegate.self
        return config
    }
}

final class IfboardSceneDelegate: NSObject, UIWindowSceneDelegate {
    func windowScene(
        _ windowScene: UIWindowScene,
        performActionFor shortcutItem: UIApplicationShortcutItem,
        completionHandler: @escaping (Bool) -> Void
    ) {
        completionHandler(ClipQuickActions.handle(shortcutItem))
    }
}

enum ClipQuickActions {
    private static let prefix = "ifboard.clip."

    @MainActor @discardableResult
    static func handle(_ item: UIApplicationShortcutItem) -> Bool {
        guard item.type.hasPrefix(prefix) else { return false }
        ClipActionInbox.post(String(item.type.dropFirst(prefix.count)))
        return true
    }

    /// 剪贴板同步没开就不放，免得点了没用
    @MainActor static func refresh() {
        let mgr = ClipSyncManager.shared
        guard mgr.isEnabled, mgr.isPaired else {
            UIApplication.shared.shortcutItems = []
            return
        }
        UIApplication.shared.shortcutItems = ClipSyncManager.ManualAction.allCases.map { a in
            UIApplicationShortcutItem(
                type: prefix + a.rawValue, localizedTitle: a.title, localizedSubtitle: nil,
                icon: UIApplicationShortcutIcon(systemImageName: a.systemImage), userInfo: nil
            )
        }
    }
}

/// 「放到控制中心」的说明，按系统版本给对应的办法
struct ControlCenterGuide: View {
    private var steps: [String] {
        if #available(iOS 18.0, *) {
            return [
                "从屏幕右上角下滑打开控制中心，按住空白处",
                "点最下面的「添加控制」，搜索 Ifboard",
                "选「同步剪贴板」",
            ]
        } else if #available(iOS 16.0, *) {
            return [
                "打开「快捷指令」，新建一个，搜索 Ifboard",
                "选「同步剪贴板」，再添加到主屏幕",
                "也可以在「设置 → 辅助功能 → 触控 → 轻点背面」里选它",
            ]
        }
        return ["按住桌面上的 Ifboard 图标，选「同步剪贴板」"]
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(Array(steps.enumerated()), id: \.offset) { i, step in
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Text("\(i + 1)")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(AppTheme.brandInk)
                        .frame(width: 22, height: 22)
                        .background(AppTheme.brandSoft, in: Circle())
                    Text(step)
                        .font(.subheadline)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            if #available(iOS 16.0, *) {
                Text("按住桌面上的 Ifboard 图标也有「同步剪贴板」。")
                    .font(.footnote)
                    .foregroundStyle(Color.secondary)
            }
        }
        .padding(.vertical, 6)
    }
}
