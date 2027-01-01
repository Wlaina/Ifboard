/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 下滑动作和滑行输入各自多容易触发。
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import kotlin.math.hypot

enum class SwipeDistance(override val stringRes: Int, val dp: Float) : ManagedPreferenceEnum {
    Short(R.string.ifb_level_short, 24f),
    Standard(R.string.ifb_level_standard, 36f),
    Long(R.string.ifb_level_long, 50f)
}

/** [scale] 越大，手指要划得越远才算滑行 */
enum class GlideSensitivity(override val stringRes: Int, val scale: Float) : ManagedPreferenceEnum {
    Low(R.string.ifb_level_low, 1.6f),
    Standard(R.string.ifb_level_standard, 1f),
    High(R.string.ifb_level_high, 0.8f)
}

/** 判断一次还没定性的划动是不是该当成滑行输入。长度单位都是像素 */
internal object GlideGate {
    /**
     * @param dx 到起点的横向距离（取绝对值）
     * @param along 沿下滑动作方向走了多远；往反方向为负，这个键没有下滑动作时为 0
     * @param overOther 手指已经到了别的字母键上
     * @param custom 这个键设了自定义下滑动作：纵向划动要让给它
     * @param lastRow 沿动作方向已经没有别的字母了（底排往下滑），不可能是在滑行
     * @param busy 刚点过字母，正在快打：1 为刚松手，350 毫秒后降到 0
     */
    fun starts(
        dx: Float, along: Float, path: Float, elapsed: Long, overOther: Boolean,
        keyW: Float, keyH: Float, custom: Boolean, level: GlideSensitivity,
        lastRow: Boolean = false, busy: Float = 0f
    ): Boolean {
        // 首键没有前一次抬手时间。短促的横向回撤和相同幅度的轻触共用容差。
        if (path <= quickTapSlack(elapsed, keyW)) return false
        val k = level.scale
        // 一直走直线就还是下滑，多慢多长都算；拐了弯才可能是滑行
        val straight = path <= 1.12f * hypot(dx, along)
        val flick = when {
            along <= 0f -> false
            // 基本朝着动作方向、又快又短的一划：松手时由按键自己处理
            lastRow -> dx <= along && (straight || path <= 2.3f * keyH)
            custom -> dx <= 0.6f * along && (straight || path <= 2.3f * keyH && elapsed < 420L)
            else -> dx <= 0.35f * keyW && path <= 1.45f * keyH
        }
        if (flick) return false
        // 灵敏度低时，滑到隔壁键还不算，要再走一段
        if (overOther && path > (minPath(level) + 0.9f * busy) * keyW) return true
        return dx > (0.42f * k + 0.5f * busy) * keyW || path > (1.55f * k + 0.5f * busy) * keyW
    }

    fun quickTapSlack(elapsed: Long, keyW: Float): Float =
        if (elapsed in 0L..75L) 0.68f * keyW else 0f

    /** 滑到隔壁键后至少要走过多少个键宽 */
    private fun minPath(level: GlideSensitivity) = when (level) {
        GlideSensitivity.Low -> 1.15f
        GlideSensitivity.Standard -> 0.45f
        GlideSensitivity.High -> 0f
    }

    /** 没成滑行、手指只滑开这么一点（键宽的倍数）时，仍算点了原来的键，不丢字母 */
    fun tapSlack(level: GlideSensitivity, busy: Float): Float = 0.42f * level.scale + 0.5f * busy

    /** 快打忙碌度（0..1）：刚抬过字母或两指正在交叠时都视为快打，避免首字母容差过窄 */
    fun typingBusy(eventTime: Long, lastTapUp: Long, overlapping: Boolean): Float = when {
        overlapping -> 1f
        lastTapUp <= 0L -> 0f
        else -> (1f - (eventTime - lastTapUp) / 350f).coerceIn(0f, 1f)
    }

    /** 刚进入滑行不久且轨迹仍很短时，另一根手指落在别的字母键上：判定为快速双指重叠打字而非滑行 */
    fun shouldRecoverAsOverlapTap(
        pathLen: Float,
        elapsed: Long,
        keyW: Float,
        secondOnOtherLetter: Boolean
    ): Boolean = secondOnOtherLetter && keyW > 0f && elapsed in 0L..180L && pathLen <= 1.45f * keyW
}
