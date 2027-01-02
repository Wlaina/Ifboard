// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "IfboardClipSyncCore",
    platforms: [
        .macOS(.v13),
        .iOS(.v15),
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
                "AppAccent.swift",
                "LookSettings.swift",
                "PairingKeychain.swift",
                "WebDavClient.swift",
                "OneDriveClient.swift",
                "LanClipClient.swift",
                "LanDiagnostics.swift",
                "ClipSyncManager.swift",
                "PinSyncManager.swift",
                "CloudStoreAccess.swift",
                "RimeDictSyncManager.swift",
                "MaterialColorHct.swift",
                "KeyboardPerfMonitor.swift",
                "ShareHandoffStore.swift",
                "LanFileSession.swift",
                "FileTransferManager.swift",
                "FeatureAvailability.swift",
                "SettingsBridge.swift",
                "Translator.swift",
            ],
            sources: [
                "AutoPair.swift",
                "BackupManager.swift",
                "Batch1CorePolicies.swift",
                "Batch2CorePolicies.swift",
                "Batch3CorePolicies.swift",
                "Batch4CorePolicies.swift",
                "BeamMath.swift",
                "CandidateGestures.swift",
                "ChineseUserDict.swift",
                "ClipSyncCrypto.swift",
                "ClipSyncOutbox.swift",
                "ClipboardStore.swift",
                "CloudStore.swift",
                "CloudXfer.swift",
                "CursorTrackpad.swift",
                "EmojiModifier.swift",
                "EnglishLayout.swift",
                "FileTransferProtocol.swift",
                "GrammarModel.swift",
                "InputUndoManager.swift",
                "KeySwipeActions.swift",
                "KeyboardCatalog.swift",
                "KeyboardLayoutMetrics.swift",
                "LanAddressUtils.swift",
                "LanguageDictManager.swift",
                "PinDoc.swift",
                "RelayClient.swift",
                "RimeInstallation.swift",
                "RimeSchemaVariant.swift",
                "RimeSettingsSync.swift",
                "SigningInfo.swift",
                "SyncConfig.swift",
                "SyncInvite.swift",
                "T9Syllables.swift",
                "Translate.swift",
                "UnifiedColorRule.swift",
                "WordLearner.swift",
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
