import Foundation
import XCTest
@testable import ClipSyncCore

/// 5.6 重现测试：iPhone 收到云中转 `"files"` 通知后的自动同步冷却应与安卓 1.6.2+ 一致（4 小时 + 时钟回拨封顶）。
/// 当前代码仍是 30 分钟且未对时钟回拨做上限封顶，因此这些测试在修复前应全部失败。
final class NotifyAutoSyncReproTests: XCTestCase {
    private let fourHoursMs: Int64 = 4 * 60 * 60 * 1000
    private let fifteenSecMs: Int64 = 15 * 1000

    func testNotifyCooldownShouldBeFourHoursMatchingAndroid() {
        XCTAssertEqual(
            RimeSyncSchedule.defaultNotifyCooldownMs,
            fourHoursMs,
            "收到 \"files\" 通知后的自动同步冷却应为 4 小时，避免多设备每半小时互相触发"
        )
    }

    func testNotifySyncWaitsUntilFourHoursCooldownElapsed() {
        let now: Int64 = 1_765_000_000_000

        // 距上次通知同步刚过 30 分钟：按 4 小时冷却还应继续等 3.5 小时，不能只等 15 秒
        XCTAssertEqual(
            RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: now - 30 * 60 * 1000, nowMs: now),
            210 * 60 * 1000
        )

        // 距上次通知同步刚过 1 小时：还应继续等 3 小时
        XCTAssertEqual(
            RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: now - 60 * 60 * 1000, nowMs: now),
            180 * 60 * 1000
        )

        // 超过 4 小时：只等 15 秒防抖
        XCTAssertEqual(
            RimeSyncSchedule.notifySyncWaitMs(lastNotifySyncMs: now - fourHoursMs - 1_000, nowMs: now),
            fifteenSecMs
        )
    }

    func testNotifySyncWaitIsCappedWhenClockMovesBackward() {
        let now: Int64 = 1_765_000_000_000
        let futureLast: Int64 = now + 24 * 60 * 60 * 1000

        // 对齐安卓 IfboardSync.kt 的 coerceIn(NOTIFY_SYNC_DELAY_MS, NOTIFY_SYNC_COOLDOWN_MS)：
        // 手机时间往回调过时，等待时间不能无限拉长到几天
        let wait = RimeSyncSchedule.notifySyncWaitMs(
            lastNotifySyncMs: futureLast,
            nowMs: now,
            delayMs: fifteenSecMs,
            cooldownMs: fourHoursMs
        )
        XCTAssertLessThanOrEqual(wait, fourHoursMs)
        XCTAssertGreaterThanOrEqual(wait, fifteenSecMs)
    }
}
