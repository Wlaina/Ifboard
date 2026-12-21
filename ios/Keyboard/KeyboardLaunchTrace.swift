import Darwin
import Foundation
import os
import UIKit

/// 键盘进程「启动足迹」：每个阶段（载入、搭好界面、将显示、已显示、引擎就绪、收起）记一笔，连同当时的内存占用。
/// 下一次键盘进程启动时，若上一次没走到「收起」就消失了（多半是被系统因内存结束 / 崩溃，系统随即换回别的键盘），
/// 就把上一次停在哪一步、当时用了多少内存写进「键盘几何诊断」，主 App「高级 → 键盘几何诊断」里能复制。
/// 用于排查「iPad 上只有在 Ifboard 里调得出键盘，别的 App 里调不出来」。只记阶段名和数字，不记任何输入内容。
enum KeyboardLaunchTrace {
    /// 存在键盘扩展自己的 UserDefaults 里（只给下一次启动的自己看，不跨进程）
    private static let key = "ifboard.diag.launch_trace"
    private static var reportedThisProcess = false

    /// 进程当前的物理内存占用（MB，即系统判定 Jetsam 用的 phys_footprint）
    static func footprintMB() -> Double {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let kr = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
            }
        }
        guard kr == KERN_SUCCESS else { return -1 }
        return Double(info.phys_footprint) / 1_048_576
    }

    /// 离系统给本进程的内存上限还剩多少（MB）
    static func availableMB() -> Double {
        Double(os_proc_available_memory()) / 1_048_576
    }

    /// 记录一个阶段。`load` 是新进程的第一笔：先检查上一次进程是不是半路消失了。
    static func mark(_ stage: String) {
        let d = UserDefaults.standard
        if stage == "load" && !reportedThisProcess {
            reportedThisProcess = true
            if let prev = d.string(forKey: key), !prev.hasPrefix("hidden|") {
                reportUnfinished(prev)
            }
        }
        let line = String(format: "%@|%.0f|%.1f|%.1f", stage, Date().timeIntervalSince1970, footprintMB(), availableMB())
        d.set(line, forKey: key)
    }

    private static func reportUnfinished(_ prev: String) {
        let parts = prev.split(separator: "|").map(String.init)
        guard parts.count >= 4 else { return }
        let stageName: String
        switch parts[0] {
        case "load": stageName = "刚开始载入"
        case "ui": stageName = "界面搭好、还没显示"
        case "appear": stageName = "正要显示"
        case "shown": stageName = "已显示（使用中）"
        case "engine": stageName = "引擎就绪"
        default: stageName = parts[0]
        }
        let when = Date(timeIntervalSince1970: Double(parts[1]) ?? 0)
        let df = ISO8601DateFormatter()
        let device = UIDevice.current
        let msg = "[启动足迹] 上一次键盘进程停在「\(stageName)」后就没有再报告（可能被系统结束或崩溃）"
            + "：时间 \(df.string(from: when))，占用 \(parts[2]) MB，离上限还剩 \(parts[3]) MB；"
            + "\(device.userInterfaceIdiom == .pad ? "iPad" : "iPhone") \(device.systemVersion)"
        var list = SharedSettings.shared.keyboardLayoutDiagnostics
        list.append(msg)
        if list.count > 12 { list.removeFirst(list.count - 12) }
        SharedSettings.shared.keyboardLayoutDiagnostics = list
    }
}
