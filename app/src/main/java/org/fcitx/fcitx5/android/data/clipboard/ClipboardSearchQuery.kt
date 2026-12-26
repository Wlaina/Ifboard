/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.data.clipboard

/**
 * 剪贴板搜索查询与输入文本辅助（纯逻辑，便于单元测试）。
 */
object ClipboardSearchQuery {

    const val MAX_TOKENS = 4

    /**
     * 将单条关键词转义为 SQLite `LIKE ... ESCAPE '\'` 模式。
     * 转义 `\`、`%`、`_`，避免通配符导致误匹配。
     */
    fun escapeLikeToken(token: String): String {
        val sb = StringBuilder(token.length + 2)
        sb.append('%')
        for (ch in token) {
            if (ch == '\\' || ch == '%' || ch == '_') {
                sb.append('\\')
            }
            sb.append(ch)
        }
        sb.append('%')
        return sb.toString()
    }

    /**
     * 将用户输入的搜索词按空白拆分为最多 [MAX_TOKENS] 个 `LIKE` 模式；
     * 若输入全为空白则返回空列表。超出上限时把剩余部分合并进最后一个词。
     */
    fun buildLikePatterns(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parts = ArrayList<String>(MAX_TOKENS)
        var i = 0
        val n = trimmed.length
        while (i < n) {
            while (i < n && trimmed[i].isWhitespace()) i++
            if (i >= n) break
            if (parts.size == MAX_TOKENS - 1) {
                parts.add(trimmed.substring(i))
                break
            }
            val start = i
            while (i < n && !trimmed[i].isWhitespace()) i++
            parts.add(trimmed.substring(start, i))
        }
        return parts.map(::escapeLikeToken)
    }

    /**
     * 从末尾安全删除一个完整 Unicode 码点（兼容中文、ASCII 及 Emoji 代理对）。
     * @return true 表示删除了字符，false 表示本就为空。
     */
    fun deleteLastCodePoint(buffer: StringBuilder): Boolean {
        if (buffer.isEmpty()) return false
        val cp = Character.codePointBefore(buffer, buffer.length)
        val count = Character.charCount(cp)
        buffer.delete(buffer.length - count, buffer.length)
        return true
    }
}
