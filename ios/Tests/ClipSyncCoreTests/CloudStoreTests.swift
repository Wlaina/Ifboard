import Foundation
import XCTest
@testable import ClipSyncCore

/// 校验 Cloudflare 文件存储协议（与安卓 CloudStore.kt、Windows CloudStore.cs、Node 向量逐字节一致）
final class CloudStoreTests: XCTestCase {
    private let secret = Data((0..<15).map { UInt8(($0 * 17 + 3) & 0xff) })

    private func unhex(_ string: String) -> Data {
        let chars = Array(string)
        var data = Data(capacity: chars.count / 2)
        var i = 0
        while i + 1 < chars.count {
            let byteStr = String(chars[i...(i + 1)])
            data.append(UInt8(byteStr, radix: 16)!)
            i += 2
        }
        return data
    }

    func testKeyDerivationVectors() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        XCTAssertEqual(keys.room, "57ce4094e169bdf37441538c8f2c4374a930478cf9491f942365a6ee3a647ccb")
        XCTAssertEqual(ClipSyncCrypto.hexLower(keys.store), "2b0317e10f5f14ce33792ca01cc96d44737daf07699c8483c9da6bdd68763148")
        XCTAssertEqual(keys.token, "9e993e188e56ae66c1a0369770f626fa47eca3ed0125d21e65efe2e7bb02ac13")
    }

    func testFileIdVectorAndPathNormalization() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let expected = "f1bc8d4b00d64288ff3ba66baa7363a7"
        XCTAssertEqual(
            CloudStore.fileId(store: keys.store, path: "/Ifboard/_settings/shared/custom_phrase.txt"),
            expected
        )
        XCTAssertEqual(
            CloudStore.fileId(store: keys.store, path: "Ifboard/_settings/shared/custom_phrase.txt"),
            expected
        )
        XCTAssertEqual(
            CloudStore.fileId(store: keys.store, path: "///Ifboard/_settings/shared/custom_phrase.txt///"),
            expected
        )
    }

    func testOpenNodeContentVectorAndTamperRejection() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let sealed = unhex(
            "070707070707070707070707249f3680df015a7336c5efc5c548d068387b8901a31ee79d7f91fb0e89c82a30133879cd8ced394b25cd6d3879"
        )
        let expectedPlain = Data(String(repeating: "词库 Ifboard userdb\n", count: 8).utf8)
        let opened = try XCTUnwrap(CloudStore.openContent(store: keys.store, sealed: sealed))
        XCTAssertEqual(opened, expectedPlain)
        XCTAssertEqual(
            CloudStore.sha256Hex(opened),
            "7e67abf89f00a85f817f0a3ff50b68c4a00485a5e5d058e5d47bd9e75a17ad71"
        )

        // 改动任意一个字节后必须解不开
        for i in 0..<sealed.count {
            var tampered = sealed
            tampered[i] ^= 0x01
            XCTAssertNil(CloudStore.openContent(store: keys.store, sealed: tampered), "byte \(i) tamper should fail")
        }

        // 用错误的钥匙也必须解不开
        let otherKeys = try ClipSyncKeys.fromSecret(PairingCode.generate())
        XCTAssertNil(CloudStore.openContent(store: otherKeys.store, sealed: sealed))
    }

    func testOpenWindowsContentVector() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let sealed = unhex(
            "0025166a259bc78f1ab220f4820db8ab0401aa4912a21e0e05d48a37f2d776a4e14f4d1e1f0b3f8a6e0cc453fbe0fd92b303ee31f7f62fe654"
        )
        let expectedPlain = Data(String(repeating: "词库 Ifboard userdb\n", count: 8).utf8)
        let opened = try XCTUnwrap(CloudStore.openContent(store: keys.store, sealed: sealed))
        XCTAssertEqual(opened, expectedPlain)
        XCTAssertEqual(
            CloudStore.sha256Hex(opened),
            "7e67abf89f00a85f817f0a3ff50b68c4a00485a5e5d058e5d47bd9e75a17ad71"
        )
    }

    func testOpenNodeMetaVector() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let metaB64 = "CQkJCQkJCQkJCQkJKZBbGohfjLKpzu6Epe8F/+ZScwC/Px4K08XrnkIC6UUYMgDPNbLT9Ef1g+Y8+ltRzF4vhOmMNIqYw77kn1EcQXcjz1vIXIvyn4DCunm7kAXejOHcQMWkBqY+xz+oW10ZirU="
        let meta = try XCTUnwrap(CloudStore.openMeta(store: keys.store, b64: metaB64))
        XCTAssertEqual(meta.path, "Ifboard/PC-X/rime_ice.userdb.txt")
        XCTAssertEqual(meta.mtime, 1_700_000_000_000)

        let otherKeys = try ClipSyncKeys.fromSecret(PairingCode.generate())
        XCTAssertNil(CloudStore.openMeta(store: otherKeys.store, b64: metaB64))
    }

    func testRoundTripEmptyOneByteAnd300KBRepeated() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)

        // 空数据：压缩不会更小 -> 标志 0
        let empty = Data()
        let packedEmpty = CloudStore.pack(empty)
        XCTAssertEqual(packedEmpty.first, 0)
        XCTAssertEqual(CloudStore.unpack(packedEmpty), empty)
        let sealedEmpty = try CloudStore.sealContent(store: keys.store, plain: empty)
        XCTAssertEqual(CloudStore.openContent(store: keys.store, sealed: sealedEmpty), empty)

        // 1 字节：压缩不会更小 -> 标志 0
        let oneByte = Data([0x42])
        let packedOne = CloudStore.pack(oneByte)
        XCTAssertEqual(packedOne.first, 0)
        XCTAssertEqual(CloudStore.unpack(packedOne), oneByte)
        let sealedOne = try CloudStore.sealContent(store: keys.store, plain: oneByte)
        XCTAssertEqual(CloudStore.openContent(store: keys.store, sealed: sealedOne), oneByte)

        // 30 万字节重复数据：应走 raw DEFLATE（标志 1）且大幅压缩
        let chunk = Data("词库 Ifboard userdb 1234567890\n".utf8)
        var large = Data()
        large.reserveCapacity(300_000)
        while large.count < 300_000 {
            large.append(chunk)
        }
        large = large.prefix(300_000)
        XCTAssertEqual(large.count, 300_000)

        let packedLarge = CloudStore.pack(large)
        XCTAssertEqual(packedLarge.first, 1)
        XCTAssertLessThan(packedLarge.count, 5_000)
        XCTAssertEqual(CloudStore.unpack(packedLarge), large)

        let sealedLarge = try CloudStore.sealContent(store: keys.store, plain: large)
        let openedLarge = try XCTUnwrap(CloudStore.openContent(store: keys.store, sealed: sealedLarge))
        XCTAssertEqual(openedLarge, large)
    }

    func testMetaRoundTripAndListResponseVerification() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let p1 = "Ifboard/PC-A/rime_ice.userdb.txt"
        let p2 = "Ifboard/_settings/shared/custom_phrase.txt"
        let id1 = CloudStore.fileId(store: keys.store, path: p1)
        let id2 = CloudStore.fileId(store: keys.store, path: p2)

        let m1 = try CloudStore.sealMeta(store: keys.store, path: p1, sha256: "aaaa", mtime: 12345, device: "PC-A", size: 100)
        let m2 = try CloudStore.sealMeta(store: keys.store, path: p2, sha256: "bbbb", mtime: 67890, device: "PC-A", size: 200)
        // 伪造条目：meta 里的路径和 id 对不上，必须被忽略
        let mMismatch = try CloudStore.sealMeta(store: keys.store, path: "Ifboard/fake/a.txt", sha256: "cccc", mtime: 1, device: "X", size: 1)

        let json: [String: Any] = [
            "used": 1024,
            "quota": 52_428_800,
            "files": [
                ["id": id1, "ver": 2, "ts": 1_700_000_001_000, "size": 50, "meta": m1],
                ["id": id2, "ver": 3, "ts": 1_700_000_002_000, "size": 80, "meta": m2],
                ["id": id1, "ver": 1, "ts": 1_700_000_003_000, "size": 10, "meta": mMismatch],
                ["id": "0123456789abcdef0123456789abcdef", "ver": 1, "ts": 1, "size": 10, "meta": "not-valid-base64!"],
            ],
        ]
        let payload = try JSONSerialization.data(withJSONObject: json, options: [])
        let parsed = try CloudStore.parseListResponse(store: keys.store, data: payload)
        XCTAssertEqual(parsed.used, 1024)
        XCTAssertEqual(parsed.quota, 52_428_800)
        XCTAssertEqual(parsed.entries.count, 2)
        XCTAssertEqual(parsed.entries[p1]?.sha256, "aaaa")
        XCTAssertEqual(parsed.entries[p2]?.sha256, "bbbb")

        // 目录列表与 WebDAV 保持一致：子目录带 "/"
        XCTAssertEqual(
            CloudStore.listDirectChildren(paths: parsed.entries.keys, in: "Ifboard"),
            ["PC-A/", "_settings/"]
        )
        XCTAssertEqual(
            CloudStore.listDirectChildren(paths: parsed.entries.keys, in: "/Ifboard/PC-A/"),
            ["rime_ice.userdb.txt"]
        )
        XCTAssertEqual(
            CloudStore.listDirectChildren(paths: parsed.entries.keys, in: "Ifboard/_settings"),
            ["shared/"]
        )
        XCTAssertEqual(
            CloudStore.listDirectChildren(paths: parsed.entries.keys, in: "Ifboard/_settings/shared"),
            ["custom_phrase.txt"]
        )
    }

    func testHttpsBaseConversionAndNotifySchedule() {
        XCTAssertEqual(
            CloudStoreAccess.httpsBase(fromRelayBase: "wss://relay.example.workers.dev/"),
            "https://relay.example.workers.dev"
        )
        XCTAssertEqual(
            CloudStoreAccess.httpsBase(fromRelayBase: "ws://127.0.0.1:8787"),
            "http://127.0.0.1:8787"
        )

        let now: Int64 = 1_765_000_000_000
        let fourHoursMs: Int64 = 4 * 60 * 60 * 1000
        // 首次收到 "files"：等待 15 秒
        XCTAssertEqual(RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: 0, nowMs: now), 15_000)
        // 刚同步完 5 分钟：需等到 4 小时冷却结束（还剩 235 分钟）
        XCTAssertEqual(
            RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: now - 5 * 60 * 1000, nowMs: now),
            235 * 60 * 1000
        )
        // 距离上次 3 小时 59 分 55 秒：冷却只剩 5 秒，仍需至少等 15 秒防抖
        XCTAssertEqual(
            RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: now - (fourHoursMs - 5_000), nowMs: now),
            15_000
        )
        // 超过 4 小时：等待 15 秒
        XCTAssertEqual(
            RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: now - (fourHoursMs + 60_000), nowMs: now),
            15_000
        )
        // 系统时钟往回调时封顶不超过 4 小时冷却时长
        XCTAssertEqual(
            RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: now + 24 * 60 * 60 * 1000, nowMs: now),
            fourHoursMs
        )
    }

    func testQuietHeaderOnCloudStoreRequests() throws {
        let keys = try ClipSyncKeys.fromSecret(secret)
        let access = CloudStoreAccess(
            baseUrl: "https://relay.example.workers.dev",
            room: keys.room,
            store: keys.store,
            token: keys.token,
            dev: "dev-a"
        )
        let normalStore = CloudStore(access: access)
        let normalPut = try normalStore.makeRequest(urlString: "https://relay.example.workers.dev/v1/\(keys.room)/f/abc", method: "PUT")
        let normalDel = try normalStore.makeRequest(urlString: "https://relay.example.workers.dev/v1/\(keys.room)/f/abc", method: "DELETE")
        XCTAssertNil(normalPut.value(forHTTPHeaderField: "X-Ifb-Quiet"))
        XCTAssertNil(normalDel.value(forHTTPHeaderField: "X-Ifb-Quiet"))

        let quietStore = CloudStore(access: access, quiet: true)
        let quietPut = try quietStore.makeRequest(urlString: "https://relay.example.workers.dev/v1/\(keys.room)/f/abc", method: "PUT")
        let quietDel = try quietStore.makeRequest(urlString: "https://relay.example.workers.dev/v1/\(keys.room)/f/abc", method: "DELETE")
        XCTAssertEqual(quietPut.value(forHTTPHeaderField: "X-Ifb-Quiet"), "1")
        XCTAssertEqual(quietDel.value(forHTTPHeaderField: "X-Ifb-Quiet"), "1")
    }
}
