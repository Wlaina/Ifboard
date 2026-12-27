import Foundation
import XCTest
@testable import ClipSyncCore

final class ClipSyncOutboxTests: XCTestCase {
    private let baseNow: Int64 = 1_765_000_000_000
    private let freshWindowMs: Int64 = 30 * 60 * 1000

    func testOfflineCopyRecoveredWithSameIdAndTimestamp() {
        var outbox = ClipSyncOutbox()
        let data = Data("hello-a".utf8)
        let enqueued = outbox.enqueue(id: "id-1", mime: "text/plain", data: data, hash: "hash-a", timestampMs: baseNow)
        XCTAssertEqual(enqueued?.id, "id-1")
        XCTAssertEqual(enqueued?.timestampMs, baseNow)

        // 断网发送失败，记入第一级重试退避
        outbox.recordSendFailure(id: "id-1", nowMs: baseNow + 1_000, networkKey: "")
        XCTAssertFalse(outbox.shouldAutoRetryPending(nowMs: baseNow + 10_000, latestClipTs: baseNow))

        // 恢复连网且到重试时间（或刚连上），取出仍是同一条 id 和 ts
        outbox.onConnected()
        XCTAssertTrue(outbox.shouldAutoRetryPending(nowMs: baseNow + 10_000, latestClipTs: baseNow))
        let retry = outbox.pendingForSend(nowMs: baseNow + 10_000, latestClipTs: baseNow)
        XCTAssertEqual(retry?.id, "id-1")
        XCTAssertEqual(retry?.timestampMs, baseNow)
        XCTAssertEqual(retry?.data, data)

        // 送达后清空
        XCTAssertTrue(outbox.markDelivered(id: "id-1"))
        XCTAssertNil(outbox.pendingForSend(nowMs: baseNow + 11_000, latestClipTs: baseNow))
    }

    func testConsecutiveCopiesKeepOnlyLatest() {
        var outbox = ClipSyncOutbox()
        _ = outbox.enqueue(id: "id-a", mime: "text/plain", data: Data("first".utf8), hash: "hash-a", timestampMs: baseNow)
        outbox.recordSendFailure(id: "id-a", nowMs: baseNow + 1_000, networkKey: "en0:192.168.1.0/24")

        // 连续复制第二条：替换旧待发，且立刻可发
        _ = outbox.enqueue(id: "id-b", mime: "text/plain", data: Data("second".utf8), hash: "hash-b", timestampMs: baseNow + 5_000)
        XCTAssertEqual(outbox.pendingFailCount, 0)
        XCTAssertTrue(outbox.shouldAutoRetryPending(nowMs: baseNow + 5_000, latestClipTs: baseNow + 5_000))

        let pending = outbox.pendingForSend(nowMs: baseNow + 6_000, latestClipTs: baseNow + 5_000)
        XCTAssertEqual(pending?.id, "id-b")
        XCTAssertEqual(pending?.data, Data("second".utf8))
    }

    func testSameContentCopiedAgainLaterIsANewClip() {
        var outbox = ClipSyncOutbox()
        let data = Data("same".utf8)
        _ = outbox.enqueue(id: "id-1", mime: "text/plain", data: data, hash: "h", timestampMs: baseNow)
        // 读剪贴板后紧接着开始同步：同一条
        XCTAssertEqual(outbox.enqueue(id: "id-2", mime: "text/plain", data: data, hash: "h", timestampMs: baseNow + 200)?.id, "id-1")
        // 几分钟后又复制了一次：用新的编号和时间
        let again = outbox.enqueue(id: "id-3", mime: "text/plain", data: data, hash: "h", timestampMs: baseNow + 300_000)
        XCTAssertEqual(again?.id, "id-3")
        XCTAssertEqual(again?.timestampMs, baseNow + 300_000)
    }

    func testPendingClipNeverGoesIntoBackup() {
        XCTAssertTrue(BackupManager.forbiddenPreferenceKeys.contains("ifboard.clip.pending_outbox"))
    }

    func testExpiresAfterThirtyMinutes() {
        var outbox = ClipSyncOutbox()
        _ = outbox.enqueue(id: "id-exp", mime: "text/plain", data: Data("stale".utf8), hash: "hash-exp", timestampMs: baseNow)

        // 刚好 30 分钟时仍有效
        XCTAssertNotNil(outbox.pendingForSend(nowMs: baseNow + freshWindowMs, latestClipTs: baseNow))
        // 超过 30 分钟 1 毫秒则丢弃
        XCTAssertNil(outbox.pendingForSend(nowMs: baseNow + freshWindowMs + 1, latestClipTs: baseNow))
        XCTAssertNil(outbox.pending)
    }

    func testNewerRemoteDropsPendingAndOlderRemoteKeepsPending() {
        var outbox = ClipSyncOutbox()
        _ = outbox.enqueue(id: "id-cur", mime: "text/plain", data: Data("local".utf8), hash: "hash-cur", timestampMs: baseNow)

        // 远端更旧或相等时间：保留待发
        XCTAssertFalse(outbox.onRemoteReceived(ts: baseNow - 1_000))
        XCTAssertFalse(outbox.onRemoteReceived(ts: baseNow))
        XCTAssertNotNil(outbox.pendingForSend(nowMs: baseNow + 1_000, latestClipTs: baseNow))

        // 远端严格更新：丢掉待发
        XCTAssertTrue(outbox.onRemoteReceived(ts: baseNow + 1))
        XCTAssertNil(outbox.pending)

        // 通过 latestClipTs > pending.ts 同样丢弃
        _ = outbox.enqueue(id: "id-cur2", mime: "text/plain", data: Data("local2".utf8), hash: "hash-cur2", timestampMs: baseNow)
        XCTAssertNil(outbox.pendingForSend(nowMs: baseNow + 2_000, latestClipTs: baseNow + 500))
        XCTAssertNil(outbox.pending)
    }

    func testStaleFailureAndDeliveryDoNotOverwriteNewerPending() {
        var outbox = ClipSyncOutbox()
        _ = outbox.enqueue(id: "id-old", mime: "text/plain", data: Data("old".utf8), hash: "hash-old", timestampMs: baseNow)
        _ = outbox.enqueue(id: "id-new", mime: "text/plain", data: Data("new".utf8), hash: "hash-new", timestampMs: baseNow + 2_000)

        // 旧条目的失败回调不能给新条目加退避，也不能覆盖新条目
        outbox.recordSendFailure(id: "id-old", nowMs: baseNow + 3_000, networkKey: "en0:192.168.1.0/24")
        XCTAssertEqual(outbox.pending?.id, "id-new")
        XCTAssertEqual(outbox.pendingFailCount, 0)
        XCTAssertEqual(outbox.pendingNextRetryMs, 0)

        // 旧条目的延迟送达确认也不能清掉新条目
        XCTAssertFalse(outbox.markDelivered(id: "id-old"))
        XCTAssertEqual(outbox.pending?.id, "id-new")
    }

    func testRetryBackoffLadderAndNetworkChangeReset() {
        var outbox = ClipSyncOutbox()
        let netA = "en0:192.168.1.0/24"
        let netB = "en0:10.0.0.0/24"

        // 待发重发阶梯：15 -> 30 -> 60 -> 120 -> 120 秒封顶
        _ = outbox.enqueue(id: "id-r", mime: "text/plain", data: Data("retry".utf8), hash: "hash-r", timestampMs: baseNow)
        let expectedSteps: [Int64] = [15_000, 30_000, 60_000, 120_000, 120_000]
        var t = baseNow
        for step in expectedSteps {
            outbox.recordSendFailure(id: "id-r", nowMs: t, networkKey: netA)
            XCTAssertFalse(outbox.shouldAutoRetryPending(nowMs: t + step - 1, latestClipTs: baseNow))
            XCTAssertTrue(outbox.shouldAutoRetryPending(nowMs: t + step, latestClipTs: baseNow))
            t += step
        }

        // 局域网退避同样按 15 -> 30 -> 60 -> 120 秒封顶
        var lanTime = baseNow
        for step in expectedSteps {
            outbox.recordLanResult(connected: false, nowMs: lanTime, networkKey: netA)
            XCTAssertFalse(outbox.shouldAttemptLan(nowMs: lanTime + step - 1, force: false, networkKey: netA, hasLanInterface: true))
            XCTAssertTrue(outbox.shouldAttemptLan(nowMs: lanTime + step, force: false, networkKey: netA, hasLanInterface: true))
            lanTime += step
        }

        // 换网后待发退避和局域网退避都立刻清零
        outbox.recordSendFailure(id: "id-r", nowMs: t, networkKey: netA)
        outbox.recordLanResult(connected: false, nowMs: lanTime, networkKey: netA)
        XCTAssertTrue(outbox.noteNetwork(networkKey: netB))
        XCTAssertEqual(outbox.pendingFailCount, 0)
        XCTAssertEqual(outbox.lanFailCount, 0)
        XCTAssertTrue(outbox.shouldAutoRetryPending(nowMs: t + 1, latestClipTs: baseNow))
        XCTAssertTrue(outbox.shouldAttemptLan(nowMs: lanTime + 1, force: false, networkKey: netB, hasLanInterface: true))
    }

    func testCellularOnlySkipsLanAndNetworkSnapshotDetectsSubnetChange() {
        let cell = LanAddressUtils.makeSubnetInfo(interfaceName: "pdp_ip0", address: "10.20.30.40", netmask: "255.255.255.255")!
        let awdl = LanAddressUtils.makeSubnetInfo(interfaceName: "awdl0", address: "169.254.1.2", netmask: "255.255.0.0")!
        let wifiA = LanAddressUtils.makeSubnetInfo(interfaceName: "en0", address: "192.168.1.20", netmask: "255.255.255.0")!
        let wifiB = LanAddressUtils.makeSubnetInfo(interfaceName: "en0", address: "192.168.2.20", netmask: "255.255.255.0")!

        let snapCell = ClipSyncOutbox.networkSnapshot(from: [cell, awdl])
        XCTAssertFalse(snapCell.hasLan)

        let outbox = ClipSyncOutbox()
        XCTAssertFalse(outbox.shouldAttemptLan(nowMs: baseNow, force: false, networkKey: snapCell.networkKey, hasLanInterface: snapCell.hasLan))
        XCTAssertFalse(outbox.shouldAttemptLan(nowMs: baseNow, force: true, networkKey: snapCell.networkKey, hasLanInterface: snapCell.hasLan))

        let snapWifiA = ClipSyncOutbox.networkSnapshot(from: [wifiA, cell])
        let snapWifiB = ClipSyncOutbox.networkSnapshot(from: [wifiB, cell])
        XCTAssertTrue(snapWifiA.hasLan)
        XCTAssertTrue(snapWifiB.hasLan)
        XCTAssertNotEqual(snapWifiA.networkKey, snapWifiB.networkKey)
    }

    func testPersistenceEligibilityAndMemoryLimit() {
        let smallText = PendingOutgoingClip(
            id: "id-s",
            mime: "text/plain",
            data: Data(repeating: 0x61, count: PendingOutgoingClip.maxPersistTextBytes),
            hash: "h-s",
            timestampMs: baseNow
        )
        XCTAssertTrue(smallText.isPersistableText)
        let encoded = smallText.encoded()
        XCTAssertNotNil(encoded)
        XCTAssertEqual(encoded.flatMap(PendingOutgoingClip.decode), smallText)

        let largeText = PendingOutgoingClip(
            id: "id-l",
            mime: "text/plain",
            data: Data(repeating: 0x61, count: PendingOutgoingClip.maxPersistTextBytes + 1),
            hash: "h-l",
            timestampMs: baseNow
        )
        XCTAssertFalse(largeText.isPersistableText)

        let imageItem = PendingOutgoingClip(
            id: "id-img",
            mime: "image/png",
            data: Data(repeating: 0x01, count: 1024),
            hash: "h-img",
            timestampMs: baseNow
        )
        XCTAssertFalse(imageItem.isPersistableText)

        // 超过 4 MB 的内容不留在内存，且清掉旧待发避免旧内容盖掉新内容
        var outbox = ClipSyncOutbox()
        _ = outbox.enqueue(id: "id-s", mime: "text/plain", data: Data("a".utf8), hash: "h-a", timestampMs: baseNow)
        let oversized = Data(repeating: 0x02, count: ClipSyncOutbox.maxMemoryBytes + 1)
        XCTAssertNil(outbox.enqueue(id: "id-big", mime: "image/png", data: oversized, hash: "h-big", timestampMs: baseNow + 100))
        XCTAssertNil(outbox.pending)
    }
}
