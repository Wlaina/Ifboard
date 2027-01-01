/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 个人补全词条（ifb_completions.txt）的纯 Kotlin 解析、校验、保留注释写回、批量导入与排序逻辑。
 */
package org.fcitx.fcitx5.android.ifboard

object CompletionsStore {

    const val MIN_ALIAS_LENGTH = 2
    const val MIN_DIRECT_TRIGGER_LENGTH = 4
    const val MIN_DIRECT_VALUE_LENGTH = 5

    /**
     * 内容里的换行在文件里存成这个字符（行分隔符），文件仍是一行一条，三端都认；
     * 读出来的 [Entry.value] 里是普通的换行。
     */
    private const val LINE_BREAK = '\u2028'

    fun decodeValue(stored: String): String = stored.replace(LINE_BREAK, '\n')

    private val anyNewline = Regex("\r\n|\r|\n")

    fun encodeValue(value: String): String = value.replace(anyNewline, LINE_BREAK.toString())

    /** 候选栏、列表里只有一行的地方 */
    fun singleLine(value: String): String = if ('\n' in value) value.replace("\n", " ⏎ ") else value

    enum class Separator { EQUALS, TAB }

    enum class SortMode(val label: String) {
        DEFAULT("默认顺序"),
        VALUE_ASC("按内容 A-Z"),
        TRIGGER_ASC("按触发字母"),
        USAGE_DESC("按使用次数")
    }

    data class Entry(
        val id: Long,
        val value: String,
        val trigger: String = "",
        val separator: Separator = Separator.EQUALS
    ) {
        val isAlias: Boolean get() = trigger.isNotEmpty()

        /** 实际用于匹配的触发前缀（小写） */
        val effectiveTrigger: String get() = (if (isAlias) trigger else value).lowercase()

        /** 候选栏中触发所需的示例输入前缀 */
        fun previewTyped(): String = if (isAlias) {
            trigger.lowercase()
        } else {
            value.take(MIN_DIRECT_TRIGGER_LENGTH).lowercase()
        }

        /** 序列化回 ifb_completions.txt 的单行格式（与 WordLearner / ifb_learn.lua 保持一致） */
        fun formatLine(): String {
            val stored = encodeValue(value)
            return if (!isAlias) stored else when (separator) {
                Separator.TAB -> "$trigger\t$stored"
                Separator.EQUALS -> "$trigger = $stored"
            }
        }
    }

    sealed class DocLine {
        /** 注释、空行或无法识别的自定义行，写回时原样保留 */
        data class Raw(val text: String) : DocLine()
        data class Item(val entry: Entry) : DocLine()
    }

    data class Document(
        val lines: List<DocLine>,
        val nextId: Long
    ) {
        val entries: List<Entry>
            get() = lines.mapNotNull { (it as? DocLine.Item)?.entry }

        fun serialize(): String {
            if (lines.isEmpty()) return WordLearner.MANUAL_HEADER
            val joined = lines.joinToString("\n") { line ->
                when (line) {
                    is DocLine.Raw -> line.text
                    is DocLine.Item -> line.entry.formatLine()
                }
            }
            return if (joined.endsWith("\n")) joined else "$joined\n"
        }

        fun upsert(entry: Entry): Document {
            val idx = lines.indexOfFirst { it is DocLine.Item && it.entry.id == entry.id }
            val next = lines.toMutableList()
            if (idx >= 0) {
                next[idx] = DocLine.Item(entry)
                return copy(lines = next)
            }
            val assigned = if (entry.id <= 0L) entry.copy(id = nextId) else entry
            next += DocLine.Item(assigned)
            return Document(next, maxOf(nextId + 1L, assigned.id + 1L))
        }

        fun removeByIds(ids: Set<Long>): Document {
            if (ids.isEmpty()) return this
            return copy(lines = lines.filterNot { it is DocLine.Item && it.entry.id in ids })
        }

        /** 把一条挪到 [afterId] 那条的后面（null 是最前面）；注释和认不出的行留在原处 */
        fun moveAfter(id: Long, afterId: Long?): Document {
            val order = entries.toMutableList()
            val moving = order.firstOrNull { it.id == id } ?: return this
            order.remove(moving)
            val at = if (afterId == null) 0 else order.indexOfFirst { it.id == afterId } + 1
            if (afterId != null && at == 0) return this
            order.add(at, moving)
            val next = order.iterator()
            return copy(lines = lines.map { if (it is DocLine.Item) DocLine.Item(next.next()) else it })
        }
    }

    sealed class Validation {
        data class Valid(val hint: String, val warning: String? = null) : Validation()
        data class Invalid(val error: String) : Validation()
    }

    data class BatchImportReport(
        val document: Document,
        val addedCount: Int,
        val duplicateCount: Int,
        val invalidCount: Int
    )

    /** 解析 ifb_completions.txt，保留所有注释、空行和不认识的行 */
    fun parse(text: String): Document {
        if (text.isBlank()) {
            val headerLines = WordLearner.MANUAL_HEADER.trimEnd('\n').split('\n').map { DocLine.Raw(it) }
            return Document(headerLines, 1L)
        }
        val normalized = text.removePrefix("\uFEFF").replace("\r\n", "\n").let {
            if (it.endsWith("\n")) it.dropLast(1) else it
        }
        val out = ArrayList<DocLine>()
        var nextId = 1L
        for (raw in normalized.split('\n')) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                out += DocLine.Raw(raw)
                continue
            }
            val tabIdx = trimmed.indexOf('\t')
            if (tabIdx >= 0) {
                val left = trimmed.substring(0, tabIdx).trim()
                val right = trimmed.substring(tabIdx + 1).trim()
                if (left.isEmpty() || right.isEmpty() || right.contains('\t')) {
                    // 不认识的多列或空列写法，原样保留
                    out += DocLine.Raw(raw)
                } else {
                    out += DocLine.Item(Entry(nextId++, value = decodeValue(right), trigger = left, separator = Separator.TAB))
                }
                continue
            }
            val eqIdx = trimmed.indexOf(" = ")
            if (eqIdx >= 0) {
                val left = trimmed.substring(0, eqIdx).trim()
                val right = trimmed.substring(eqIdx + 3).trim()
                if (left.isEmpty() || right.isEmpty()) {
                    out += DocLine.Raw(raw)
                } else {
                    out += DocLine.Item(Entry(nextId++, value = decodeValue(right), trigger = left, separator = Separator.EQUALS))
                }
                continue
            }
            // 以 "=" 开头或单独 "=" 的异常行按不认识保留
            if (trimmed.startsWith("=") || trimmed.endsWith(" =")) {
                out += DocLine.Raw(raw)
                continue
            }
            out += DocLine.Item(Entry(nextId++, value = decodeValue(trimmed), trigger = "", separator = Separator.EQUALS))
        }
        return Document(out, nextId)
    }

    private val header = WordLearner.BLOCK_HEADER.lines()

    /** 旧版两端的头部文字不一样，合并时会各留一份；先统一成现在的写法 */
    private fun normalizeHeader(line: String): String = when {
        !line.startsWith("#") -> line
        line.startsWith("# Ifboard 已屏蔽的") -> header[0]
        line.startsWith("# 每行一个词（不区分大小写），列入后不再") -> header[1]
        else -> line.replace("（电脑与安卓共用", "（安卓与电脑共用")
    }

    private fun parseNormalized(text: String) =
        parse(text.replace("\r\n", "\n").split('\n').joinToString("\n", transform = ::normalizeHeader))

    private fun isMark(line: DocLine) = line is DocLine.Raw && line.text.trim() == WordLearner.CLEARED_MARK

    /** 用户刚改完词表：一条不剩就写上「已清空」，有词就去掉这一行 */
    fun withClearedMark(text: String): String {
        val doc = parseNormalized(text)
        val lines = doc.lines.filterNotTo(ArrayList(), ::isMark)
        if (lines.none { it is DocLine.Item }) lines += DocLine.Raw(WordLearner.CLEARED_MARK)
        return Document(lines, 1L).serialize()
    }

    /** 是用户故意清空的词表（不是刚装好、还没有词） */
    fun isCleared(text: String): Boolean {
        val lines = parse(text).lines
        return lines.any(::isMark) && lines.none { it is DocLine.Item }
    }

    private fun mergeKey(line: DocLine): String? = when (line) {
        is DocLine.Raw -> line.text.trim().ifEmpty { null }?.let { "#\u0000$it" }
        is DocLine.Item -> "${line.entry.trigger.lowercase()}\u0000${line.entry.value}"
    }

    /**
     * 三方合并：[base] 是改动前的内容，[mine] 是改动后的，[current] 是磁盘（或云端）上现在的。
     * 两边各自的新增、删除、修改都保留；同一条两边改得不一样时两条都留下，不替用户丢东西。
     * [base] 为 null 表示不知道原来是什么样，这时只增不减。
     */
    fun merge(base: String?, mine: String, current: String): String {
        val baseKeys = if (base.isNullOrBlank()) emptySet() else parseNormalized(base).lines.mapNotNullTo(HashSet(), ::mergeKey)
        var mineDoc = parseNormalized(mine)
        var currentDoc = parseNormalized(current)
        // 只有对面拖过顺序：按对面的顺序来，不然会被这边没动过的顺序盖回去
        if (!base.isNullOrBlank()) {
            fun keys(doc: Document) = doc.lines.filterIsInstance<DocLine.Item>().mapNotNull(::mergeKey).distinct()
            val b = keys(parseNormalized(base)); val m = keys(mineDoc); val c = keys(currentDoc)
            val common = b.toSet() intersect m.toSet() intersect c.toSet()
            fun order(list: List<String>) = list.filter { it in common }
            if (order(m) == order(b) && order(c) != order(b)) {
                val t = mineDoc; mineDoc = currentDoc; currentDoc = t
            }
        }
        val mineKeys = mineDoc.lines.mapNotNullTo(HashSet(), ::mergeKey)
        val currentKeys = currentDoc.lines.mapNotNullTo(HashSet(), ::mergeKey)
        val out = mineDoc.lines.filterTo(ArrayList()) {
            val k = mergeKey(it)
            k == null || k in currentKeys || k !in baseKeys
        }
        currentDoc.lines.filterTo(out) {
            val k = mergeKey(it)
            k != null && k !in baseKeys && k !in mineKeys
        }
        if (out.any { it is DocLine.Item }) out.removeAll(::isMark)
        return Document(out, 1L).serialize()
    }

    /** 校验用户正在编辑或新增的一条词条，返回即时提示或错误原因 */
    fun validate(
        valueRaw: String,
        triggerRaw: String,
        existing: List<Entry>,
        editingId: Long? = null
    ): Validation {
        val value = valueRaw.trim()
        val trigger = triggerRaw.trim()

        if (value.isEmpty()) {
            return Validation.Invalid("请输入内容")
        }
        if (trigger.isEmpty() && value.contains('\n')) {
            return Validation.Invalid("多行内容需设置触发字母")
        }
        if (value.contains('\t')) {
            return Validation.Invalid("内容不能包含制表符（Tab）")
        }

        if (trigger.isNotEmpty()) {
            if (trigger.contains('\n') || trigger.contains('\r') || trigger.contains('\t')) {
                return Validation.Invalid("触发字母不能包含换行或制表符")
            }
            if (trigger.contains(" = ")) {
                return Validation.Invalid("触发字母中不能包含 \" = \"")
            }
            if (trigger.any { it.isWhitespace() }) {
                return Validation.Invalid("触发字母不能包含空格")
            }
            if (trigger.any { it.code > 0x7F || !it.isLetterOrDigit() }) {
                return Validation.Invalid("触发字符仅限英文字母和数字")
            }
            if (trigger.length < MIN_ALIAS_LENGTH) {
                return Validation.Invalid("触发字母太短，至少需要 $MIN_ALIAS_LENGTH 个字符")
            }
        } else {
            if (value.startsWith("#")) {
                return Validation.Invalid("# 开头的内容要填写触发字母，否则会被当成注释")
            }
            if (value.contains(" = ")) {
                return Validation.Invalid("内容含 \" = \" 时，请填写触发字母避免解析歧义")
            }
            if (value.length < MIN_DIRECT_VALUE_LENGTH) {
                return Validation.Invalid(
                    "不填触发字母时，内容至少需要 $MIN_DIRECT_VALUE_LENGTH 个字符（打前 4 个字母出现）；或填写 $MIN_ALIAS_LENGTH 位以上触发字母"
                )
            }
            val first4 = value.take(MIN_DIRECT_TRIGGER_LENGTH)
            if (first4.any { it.code > 0x7F || it.isWhitespace() }) {
                return Validation.Invalid("中文或含空格的内容请填写英文/数字触发字母（例如 dz、mail）")
            }
        }

        val others = existing.filter { editingId == null || it.id != editingId }
        val normalizedTrigger = (if (trigger.isNotEmpty()) trigger else value).lowercase()
        val exactDuplicate = others.any {
            it.effectiveTrigger == normalizedTrigger && it.value.equals(value, ignoreCase = false)
        }
        if (exactDuplicate) {
            return Validation.Invalid("已经有一条一样的了")
        }

        val sameTriggerWarning = if (trigger.isNotEmpty() && others.any { it.isAlias && it.effectiveTrigger == normalizedTrigger }) {
            "已有其他常用语使用「$normalizedTrigger」，候选栏会同时展示"
        } else {
            null
        }

        val hint = if (trigger.isNotEmpty()) {
            if (trigger.length == MIN_ALIAS_LENGTH) {
                "打出「$normalizedTrigger」时立即出现在候选栏"
            } else {
                "打到前 3 位「${normalizedTrigger.take(3)}」或完整「$normalizedTrigger」时出现在候选栏"
            }
        } else {
            "打到前 $MIN_DIRECT_TRIGGER_LENGTH 个字母「${value.take(MIN_DIRECT_TRIGGER_LENGTH).lowercase()}」时出现在候选栏"
        }
        return Validation.Valid(hint = hint, warning = sameTriggerWarning)
    }

    /** 批量导入：每行一条（支持「词条」或「缩写 = 内容」或「缩写<Tab>内容」），自动去重与校验 */
    fun batchImport(doc: Document, rawBlock: String): BatchImportReport {
        var cur = doc
        var added = 0
        var duplicates = 0
        var invalid = 0

        for (rawLine in rawBlock.replace("\r\n", "\n").split('\n')) {
            val s = rawLine.trim()
            if (s.isEmpty() || s.startsWith("#")) continue

            val parsedEntry = parseSingleImportLine(s)
            if (parsedEntry == null) {
                invalid++
                continue
            }
            val (trigger, value, sep) = parsedEntry
            when (validate(value, trigger, cur.entries, editingId = null)) {
                is Validation.Valid -> {
                    cur = cur.upsert(Entry(id = 0L, value = value, trigger = trigger, separator = sep))
                    added++
                }
                is Validation.Invalid -> {
                    val normTrig = (if (trigger.isNotEmpty()) trigger else value).lowercase()
                    val isDup = cur.entries.any { it.effectiveTrigger == normTrig && it.value == value }
                    if (isDup) duplicates++ else invalid++
                }
            }
        }
        return BatchImportReport(cur, added, duplicates, invalid)
    }

    private fun parseSingleImportLine(line: String): Triple<String, String, Separator>? {
        val tabIdx = line.indexOf('\t')
        if (tabIdx > 0) {
            val l = line.substring(0, tabIdx).trim()
            val r = line.substring(tabIdx + 1).trim()
            return if (l.isNotEmpty() && r.isNotEmpty()) Triple(l, decodeValue(r), Separator.TAB) else null
        }
        val eqIdx = line.indexOf(" = ")
        if (eqIdx > 0) {
            val l = line.substring(0, eqIdx).trim()
            val r = line.substring(eqIdx + 3).trim()
            return if (l.isNotEmpty() && r.isNotEmpty()) Triple(l, decodeValue(r), Separator.EQUALS) else null
        }
        return Triple("", decodeValue(line), Separator.EQUALS)
    }

    /** 导出全部词条为纯文本（适合复制分享或另存为文件） */
    fun exportEntries(entries: List<Entry>): String =
        entries.joinToString("\n") { it.formatLine() } + if (entries.isEmpty()) "" else "\n"

    /** 按搜索词过滤并排序 */
    fun filterAndSort(
        entries: List<Entry>,
        query: String,
        sortMode: SortMode,
        usageCounts: Map<String, Int> = emptyMap()
    ): List<Entry> {
        val q = query.trim()
        val filtered = if (q.isEmpty()) {
            entries
        } else {
            entries.filter {
                it.value.contains(q, ignoreCase = true) ||
                    it.trigger.contains(q, ignoreCase = true)
            }
        }
        return when (sortMode) {
            SortMode.DEFAULT -> filtered
            SortMode.VALUE_ASC -> filtered.sortedBy { it.value.lowercase() }
            SortMode.TRIGGER_ASC -> filtered.sortedWith(
                compareBy<Entry> { it.effectiveTrigger }.thenBy { it.value.lowercase() }
            )
            SortMode.USAGE_DESC -> filtered.sortedWith(
                compareByDescending<Entry> { usageCounts[it.value.lowercase()] ?: 0 }
                    .thenBy { it.id }
            )
        }
    }
}
