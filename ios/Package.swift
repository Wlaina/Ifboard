// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "IfboardClipSyncCore",
    platforms: [
        .macOS(.v13),
        .iOS(.v16),
    ],
    products: [
        .library(name: "ClipSyncCore", targets: ["ClipSyncCore"]),
        .library(name: "GlideTypoCore", targets: ["GlideTypoCore"]),
    ],
    targets: [
        .target(
            name: "ClipSyncCore",
            path: "Shared",
            exclude: [
                "SharedSettings.swift",
                "PairingKeychain.swift",
                "WebDavClient.swift",
                "OneDriveClient.swift",
                "LanClipClient.swift",
                "LanDiagnostics.swift",
                "ClipSyncManager.swift",
                "CloudStoreAccess.swift",
                "RimeDictSyncManager.swift",
                "MaterialColorHct.swift",
                "KeyboardPerfMonitor.swift",
                "ShareHandoffStore.swift",
                "LanFileSession.swift",
                "FileTransferManager.swift",
            ],
            sources: [
                "ClipSyncCrypto.swift",
                "ClipboardStore.swift",
                "CloudStore.swift",
                "CloudXfer.swift",
                "EmojiModifier.swift",
                "EnglishLayout.swift",
                "FileTransferProtocol.swift",
                "InputUndoManager.swift",
                "KeySwipeActions.swift",
                "KeyboardLayoutMetrics.swift",
                "LanAddressUtils.swift",
                "RelayClient.swift",
                "RimeInstallation.swift",
                "RimeSchemaVariant.swift",
                "RimeSettingsSync.swift",
            ]
        ),
        .target(
            name: "GlideTypoCore",
            path: "Keyboard/Glide"
        ),
        .testTarget(
            name: "ClipSyncCoreTests",
            dependencies: ["ClipSyncCore"],
            path: "Tests/ClipSyncCoreTests"
        ),
        .testTarget(
            name: "GlideTypoCoreTests",
            dependencies: ["GlideTypoCore"],
            path: "Tests/GlideTypoCoreTests"
        ),
    ]
)
