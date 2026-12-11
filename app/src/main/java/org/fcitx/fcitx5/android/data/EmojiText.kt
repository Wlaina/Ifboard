package org.fcitx.fcitx5.android.data

import android.icu.lang.UCharacter
import android.icu.lang.UProperty

/** 判断一段文字是不是「一个或几个 emoji」（含肤色、ZWJ 组合、国旗、键帽），用于把候选栏里的 emoji 记进最近使用 */
object EmojiText {
    fun isEmoji(text: String): Boolean {
        if (text.isEmpty() || text.length > 32) return false
        var hasPictographic = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == 0x200D || cp == 0xFE0F || cp == 0xFE0E || cp == 0x20E3 -> {}
                cp in 0xE0020..0xE007F -> {} // 旗帜标签序列
                cp in 0x1F1E6..0x1F1FF -> hasPictographic = true // 区域指示符（国旗）
                UCharacter.hasBinaryProperty(cp, UProperty.EMOJI_MODIFIER) -> {}
                UCharacter.hasBinaryProperty(cp, UProperty.EMOJI_PRESENTATION) -> hasPictographic = true
                UCharacter.hasBinaryProperty(cp, UProperty.EMOJI) -> {
                    // 数字、#、* 等也带 EMOJI 属性，单独出现时不算 emoji；非 ASCII 的（如 ❤ ☺）算
                    if (cp > 0x7F) hasPictographic = true
                }
                else -> return false
            }
        }
        return hasPictographic
    }
}
