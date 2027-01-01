/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: Rime 模糊音配置读写（纯 Kotlin，无 Android 依赖）。
 *
 * 与 Windows 端 RimeConfigService.cs 双向兼容：
 *  · 全拼（rime_ice）：使用 speller/algebra/+:，保留用户自己写的其他规则；
 *  · 小鹤双拼（double_pinyin_flypy）及另外 6 种双拼：
 *      - 若文件已有整张 speller/algebra:（如 Windows 端写的小鹤补丁），原地更新其中的模糊音行；
 *      - 否则使用 speller/algebra/@before N:，使模糊音在双拼键位 xform 之前生效，
 *        从而自动按各方案键位（含微软/搜狗/紫光分号键等）正确映射。
 *  · 遇到不认识的自定义写法（如单行 patch、行内列表、非标准 @after/@last 等）不改写并返回 Unsupported。
 */
package org.fcitx.fcitx5.android.ifboard

import java.io.File

object RimeFuzzy {

    enum class Category { INITIAL, FINAL }

    enum class Group(
        val key: String,
        val label: String,
        val example: String,
        val category: Category
    ) {
        Z_ZH("z_zh", "z / zh", "例：早 (zǎo) / 找 (zhǎo)", Category.INITIAL),
        C_CH("c_ch", "c / ch", "例：次 (cì) / 吃 (chī)", Category.INITIAL),
        S_SH("s_sh", "s / sh", "例：四 (sì) / 是 (shì)", Category.INITIAL),
        N_L("n_l", "n / l", "例：南 (nán) / 蓝 (lán)", Category.INITIAL),
        F_H("f_h", "f / h", "例：扶 (fú) / 湖 (hú)", Category.INITIAL),
        R_L("r_l", "r / l", "例：热 (rè) / 乐 (lè)", Category.INITIAL),
        AN_ANG("an_ang", "an / ang", "例：安 (ān) / 昂 (áng)", Category.FINAL),
        EN_ENG("en_eng", "en / eng", "例：真 (zhēn) / 争 (zhēng)", Category.FINAL),
        IN_ING("in_ing", "in / ing", "例：民 (mín) / 明 (míng)", Category.FINAL),
        IAN_IANG("ian_iang", "ian / iang", "例：连 (lián) / 良 (liáng)", Category.FINAL),
        UAN_UANG("uan_uang", "uan / uang", "例：关 (guān) / 光 (guāng)", Category.FINAL);

        companion object {
            fun fromKey(key: String): Group? = entries.firstOrNull { it.key == key }
        }
    }

    /** 支持模糊音的内置方案：全拼 + 小鹤 + 另外 6 种双拼 */
    const val RIME_ICE = "rime_ice"
    const val FLYPY = "double_pinyin_flypy"

    /** SharedPreferences 键：模糊音原音优先开关（默认关闭：自然排序，不强制降权） */
    const val PREF_PREFER_ORIGINAL = "ifb_fuzzy_prefer_original"

    /** 原音优先默认值：关闭 */
    const val DEFAULT_PREFER_ORIGINAL = false

    /** 与 ifb_fuzzy.lua 约定的 Rime 用户目录控制标记文件 */
    const val FLAG_PREFER_ORIGINAL = "ifb_fuzzy_prefer_original"

    val DOUBLE_PINYIN_SCHEMAS: Set<String> = linkedSetOf(
        FLYPY,
        "double_pinyin",
        "double_pinyin_mspy",
        "double_pinyin_sogou",
        "double_pinyin_abc",
        "double_pinyin_ziguang",
        "double_pinyin_jiajia"
    )

    /** 九键与 14 / 18 键：几个字母合在一个键上，模糊音同样要赶在合键之前生效 */
    val MERGED_KEY_SCHEMAS: Set<String> = linkedSetOf("t9", "ifb_pinyin_14", "ifb_pinyin_18")

    val SUPPORTED_SCHEMAS: List<String> = listOf(RIME_ICE) + DOUBLE_PINYIN_SCHEMAS + MERGED_KEY_SCHEMAS

    fun isSupportedSchema(schemaId: String): Boolean =
        schemaId in SUPPORTED_SCHEMAS

    /** 规则要插在方案自己的键位换算之前（@before），而不是接在最后 */
    private fun rulesGoFirst(schemaId: String): Boolean =
        schemaId in DOUBLE_PINYIN_SCHEMAS || schemaId in MERGED_KEY_SCHEMAS

    /** 写入单个 custom.yaml 的结果 */
    sealed class PatchResult {
        data class Updated(val content: String) : PatchResult()
        data class Unsupported(val reason: String) : PatchResult()
    }

    /** 批量写入目录的结果 */
    data class ApplyReport(
        val updatedSchemas: List<String>,
        val skippedSchemas: Map<String, String>
    )

    // ------------------------------------------------------------------ 规则生成与识别

    private const val RULE_ZCS_TO_FLAT = "derive/^([zcs])h/\$1/"
    private const val RULE_ZCS_TO_RETRO = "derive/^([zcs])([^h])/\$1h\$2/"

    private val SINGLE_GROUP_RULES: Map<Group, List<String>> = mapOf(
        Group.Z_ZH to listOf("derive/^zh/z/", "derive/^z([^h])/zh\$1/"),
        Group.C_CH to listOf("derive/^ch/c/", "derive/^c([^h])/ch\$1/"),
        Group.S_SH to listOf("derive/^sh/s/", "derive/^s([^h])/sh\$1/"),
        Group.N_L to listOf("derive/^l/n/", "derive/^n/l/"),
        Group.F_H to listOf("derive/^f/h/", "derive/^h/f/"),
        Group.R_L to listOf("derive/^l/r/", "derive/^r/l/"),
        // 避免 an/ang 意外派生出 ian/iang 和 uan/uang（它们有各自独立开关）
        Group.AN_ANG to listOf("derive/(^|[^iu])ang\$/\$1an/", "derive/(^|[^iu])an\$/\$1ang/"),
        // 与 Windows RimeConfigService.cs 精确一致
        Group.EN_ENG to listOf("derive/eng\$/en/", "derive/en\$/eng/"),
        Group.IN_ING to listOf("derive/ing\$/in/", "derive/in\$/ing/"),
        Group.IAN_IANG to listOf("derive/iang\$/ian/", "derive/ian\$/iang/"),
        // 只有 g k h zh ch sh 才既有 uan 又有 uang；不限定的话小鹤里 juan 会变成 jiang 的编码
        Group.UAN_UANG to listOf("derive/^([gkhzcs]h?)uang\$/\$1uan/", "derive/^([gkhzcs]h?)uan\$/\$1uang/")
    )

    /** 也识别常见的等价/旧写法（例如经典 rime_ice 注释里的 an/ang 写法） */
    private val LEGACY_AN_ANG_RULES = setOf("derive/ang\$/an/", "derive/an\$/ang/")
    private val LEGACY_UAN_UANG_RULES = setOf("derive/uang\$/uan/", "derive/uan\$/uang/")

    /** 所有受本模块管理的模糊音规则字符串集合 */
    private val ALL_MANAGED_RULES: Set<String> = buildSet {
        add(RULE_ZCS_TO_FLAT)
        add(RULE_ZCS_TO_RETRO)
        SINGLE_GROUP_RULES.values.forEach { addAll(it) }
        addAll(LEGACY_AN_ANG_RULES)
        addAll(LEGACY_UAN_UANG_RULES)
    }

    /**
     * 按选中的模糊音组生成 Rime derive 规则列表。
     * 当 z/zh、c/ch、s/sh 三个同时选中时，输出合并形式 `derive/^([zcs])h/$1/`，
     * 保证 Windows 端 RimeConfigService.cs 能直接识别为开启平翘舌模糊。
     */
    fun rulesFor(groups: Set<Group>): List<String> {
        if (groups.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val allZcs = Group.Z_ZH in groups && Group.C_CH in groups && Group.S_SH in groups
        if (allZcs) {
            out += RULE_ZCS_TO_FLAT
            out += RULE_ZCS_TO_RETRO
        } else {
            if (Group.Z_ZH in groups) out += SINGLE_GROUP_RULES.getValue(Group.Z_ZH)
            if (Group.C_CH in groups) out += SINGLE_GROUP_RULES.getValue(Group.C_CH)
            if (Group.S_SH in groups) out += SINGLE_GROUP_RULES.getValue(Group.S_SH)
        }
        val restOrder = listOf(
            Group.N_L, Group.F_H, Group.R_L,
            Group.AN_ANG, Group.EN_ENG, Group.IN_ING, Group.IAN_IANG, Group.UAN_UANG
        )
        for (g in restOrder) {
            if (g in groups) out += SINGLE_GROUP_RULES.getValue(g)
        }
        return out
    }

    /** 判断一条去掉注释与引号的规则文本是否为本模块管理的模糊音规则 */
    internal fun isManagedRule(ruleExpr: String): Boolean = normalizeRule(ruleExpr) in ALL_MANAGED_RULES

    private fun normalizeRule(raw: String): String {
        val noComment = stripYamlComment(raw).trim()
        return if (noComment.length >= 2 &&
            ((noComment.startsWith('"') && noComment.endsWith('"')) ||
                (noComment.startsWith('\'') && noComment.endsWith('\'')))
        ) {
            noComment.substring(1, noComment.length - 1).trim()
        } else {
            noComment
        }
    }

    private fun stripYamlComment(s: String): String {
        var inSingle = false
        var inDouble = false
        for (i in s.indices) {
            val ch = s[i]
            when {
                ch == '\'' && !inDouble -> inSingle = !inSingle
                ch == '"' && !inSingle -> inDouble = !inDouble
                ch == '#' && !inSingle && !inDouble && (i == 0 || s[i - 1].isWhitespace()) ->
                    return s.substring(0, i)
            }
        }
        return s
    }

    // ------------------------------------------------------------------ 解析已有配置

    private val PATCH_HEAD = Regex("^patch:\\s*(#.*)?$")
    private val ALGEBRA_APPEND_HEAD = Regex("^(\\s*)[\"']?speller/algebra/\\+[\"']?:\\s*(#.*)?$")
    private val ALGEBRA_REPLACE_HEAD = Regex("^(\\s*)[\"']?speller/algebra[\"']?:\\s*(#.*)?$")
    private val ALGEBRA_BEFORE_LINE = Regex("^(\\s*)[\"']?speller/algebra/@before\\s+(\\d+)[\"']?:\\s*(.+?)\\s*$")
    private val LIST_ITEM_LINE = Regex("^(\\s*)-\\s+(.+?)\\s*$")
    private val ANY_ALGEBRA_KEY = Regex("^\\s*[\"']?speller/algebra\\b")

    /** 从单个 custom.yaml 文本中解析已开启的模糊音组 */
    fun parseGroups(yamlText: String): Set<Group> {
        if (yamlText.isBlank()) return emptySet()
        val foundRules = LinkedHashSet<String>()
        val lines = yamlText.removePrefix("\uFEFF").replace("\r\n", "\n").split('\n')

        // 1. 提取 speller/algebra/@before N: <rule>
        for (line in lines) {
            val trimmed = line.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
            val m = ALGEBRA_BEFORE_LINE.find(line)
            if (m != null) {
                foundRules += normalizeRule(m.groupValues[3])
            }
        }

        // 2. 提取 speller/algebra: 或 speller/algebra/+: 块里的列表项
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val headMatch = ALGEBRA_APPEND_HEAD.find(line) ?: ALGEBRA_REPLACE_HEAD.find(line)
            if (headMatch != null) {
                val baseIndent = headMatch.groupValues[1].length
                i++
                while (i < lines.size) {
                    val cur = lines[i]
                    val t = cur.trim()
                    if (t.isEmpty() || t.startsWith('#')) {
                        i++
                        continue
                    }
                    val ind = cur.length - cur.trimStart().length
                    if (ind > baseIndent || (ind == baseIndent && t.startsWith('-'))) {
                        LIST_ITEM_LINE.find(cur)?.let { item ->
                            foundRules += normalizeRule(item.groupValues[2])
                        }
                        i++
                    } else {
                        break
                    }
                }
            } else {
                i++
            }
        }

        val result = LinkedHashSet<Group>()
        if (RULE_ZCS_TO_FLAT in foundRules || RULE_ZCS_TO_RETRO in foundRules) {
            result += Group.Z_ZH
            result += Group.C_CH
            result += Group.S_SH
        }
        for ((group, rules) in SINGLE_GROUP_RULES) {
            if (rules.any { it in foundRules }) result += group
        }
        if (LEGACY_AN_ANG_RULES.any { it in foundRules }) {
            result += Group.AN_ANG
        }
        if (LEGACY_UAN_UANG_RULES.any { it in foundRules }) {
            result += Group.UAN_UANG
        }
        return result
    }

    /** 检测一个 custom.yaml 是否包含本模块无法安全修改的写法 */
    private fun detectUnsupported(lines: List<String>, isDouble: Boolean): String? {
        val hasContent = lines.any { val t = it.trim(); t.isNotEmpty() && !t.startsWith('#') }
        if (!hasContent) return null

        val patchIdx = lines.indexOfFirst { PATCH_HEAD.matches(it) }
        if (patchIdx < 0) {
            return "未找到标准的 patch: 段落"
        }

        // 检查所有非注释的 speller/algebra 相关行
        var hasAppendHead = false
        var hasReplaceHead = false
        var hasBeforeLine = false
        for (line in lines) {
            val t = line.trimStart()
            if (t.isEmpty() || t.startsWith('#')) continue
            if (!ANY_ALGEBRA_KEY.containsMatchIn(line)) continue

            when {
                ALGEBRA_APPEND_HEAD.matches(line) -> {
                    if (isDouble) return "双拼配置包含 speller/algebra/+ 写法，请手动调整"
                    hasAppendHead = true
                }
                ALGEBRA_REPLACE_HEAD.matches(line) -> {
                    if (!isDouble) return "全拼配置覆盖了整张 speller/algebra，请手动调整"
                    hasReplaceHead = true
                }
                ALGEBRA_BEFORE_LINE.matches(line) -> {
                    if (!isDouble) return "全拼配置包含 speller/algebra/@before 写法，请手动调整"
                    val m = ALGEBRA_BEFORE_LINE.find(line)!!
                    if (!isManagedRule(m.groupValues[3])) {
                        return "配置中包含自定义 speller/algebra/@before 规则，请手动调整"
                    }
                    hasBeforeLine = true
                }
                else -> {
                    // 例如单行列表 speller/algebra: [...]、@after、@last、@next 等
                    return "配置包含自定义 speller/algebra 写法，请手动调整"
                }
            }
        }
        if (hasReplaceHead && hasBeforeLine) {
            return "配置同时包含 speller/algebra 与 @before 写法，请手动调整"
        }
        if (hasReplaceHead && hasAppendHead) {
            return "配置同时包含 speller/algebra 与 speller/algebra/+，请手动调整"
        }
        return null
    }

    // ------------------------------------------------------------------ 写回 custom.yaml

    /**
     * 把 [groups] 写进 [schemaId] 对应的 custom.yaml 内容，返回新内容或 Unsupported。
     * 保留文件原本的换行符、注释以及其他所有补丁项；开关打开后再关闭可干净恢复。
     */
    fun applyToYaml(schemaId: String, original: String, groups: Set<Group>): PatchResult {
        if (!isSupportedSchema(schemaId)) {
            return PatchResult.Unsupported("方案 $schemaId 不支持拼音模糊音")
        }
        val isDouble = rulesGoFirst(schemaId)
        val rules = rulesFor(groups)

        // 空文件处理
        if (original.isBlank()) {
            if (rules.isEmpty()) return PatchResult.Updated(original)
            val created = buildString {
                append("patch:\n")
                if (isDouble) {
                    rules.forEachIndexed { idx, r ->
                        append("  speller/algebra/@before ").append(beforeIndex(idx, rules.size)).append(": ").append(r).append('\n')
                    }
                } else {
                    append("  speller/algebra/+:\n")
                    rules.forEach { r -> append("    - ").append(r).append('\n') }
                }
            }
            return PatchResult.Updated(created)
        }

        val hasBom = original.startsWith("\uFEFF")
        val body = if (hasBom) original.substring(1) else original
        val nl = if (body.contains("\r\n")) "\r\n" else "\n"
        val endsWithNl = body.endsWith("\n")
        val rawLines = body.replace("\r\n", "\n").let {
            if (it.endsWith("\n")) it.dropLast(1) else it
        }.split('\n').toMutableList()

        detectUnsupported(rawLines, isDouble)?.let { return PatchResult.Unsupported(it) }

        val updatedLines = if (!isDouble) {
            applyToQuanpin(rawLines, rules)
        } else {
            val replaceHeadIdx = rawLines.indexOfFirst { ALGEBRA_REPLACE_HEAD.matches(it) }
            if (replaceHeadIdx >= 0) {
                applyToDoublePinyinFullList(rawLines, replaceHeadIdx, rules)
            } else {
                applyToDoublePinyinBefore(rawLines, rules)
            }
        }

        // 若关闭所有模糊音后整个文件只剩孤立的 patch: 且无任何注释与其他项，还原为空文本
        if (rules.isEmpty() && isBareEmptyPatch(updatedLines)) {
            return PatchResult.Updated("")
        }

        val outBody = if (updatedLines.isEmpty()) {
            ""
        } else {
            updatedLines.joinToString(nl) + if (endsWithNl) nl else ""
        }
        return PatchResult.Updated(if (hasBom) "\uFEFF$outBody" else outBody)
    }

    /** 找出 patch: 下一级条目的缩进（默认 2 空格） */
    private fun patchChildIndent(lines: List<String>, patchIdx: Int): String {
        for (i in patchIdx + 1 until lines.size) {
            val l = lines[i]
            val t = l.trim()
            if (t.isEmpty() || t.startsWith('#')) continue
            val ind = l.takeWhile { it == ' ' || it == '\t' }
            if (ind.isNotEmpty()) return ind
            break
        }
        return "  "
    }

    /** 找出 patch: 区块的末尾位置（下一个非空、非注释的顶层键之前，或文件末尾） */
    private fun patchInsertPosition(lines: List<String>, patchIdx: Int): Int {
        var lastContent = patchIdx
        for (i in patchIdx + 1 until lines.size) {
            val l = lines[i]
            val t = l.trim()
            if (t.isEmpty()) continue
            if (!t.startsWith('#') && !l[0].isWhitespace()) break
            lastContent = i
        }
        return lastContent + 1
    }

    /** 计算某个列表块的范围（包含标题行到最后一个属于该列表的非空非注释行） */
    private fun blockRange(lines: List<String>, headIdx: Int, baseIndent: Int): IntRange {
        var last = headIdx
        for (i in headIdx + 1 until lines.size) {
            val l = lines[i]
            val t = l.trim()
            if (t.isEmpty() || t.startsWith('#')) continue
            val ind = l.length - l.trimStart().length
            if (ind > baseIndent || (ind == baseIndent && t.startsWith('-'))) {
                last = i
            } else {
                break
            }
        }
        return headIdx..last
    }

    /** 全拼：管理 speller/algebra/+: 块里的模糊音项，保留用户的其他项 */
    private fun applyToQuanpin(lines: MutableList<String>, rules: List<String>): MutableList<String> {
        val headIdx = lines.indexOfFirst { ALGEBRA_APPEND_HEAD.matches(it) }
        if (headIdx >= 0) {
            val baseIndent = ALGEBRA_APPEND_HEAD.find(lines[headIdx])!!.groupValues[1]
            val range = blockRange(lines, headIdx, baseIndent.length)
            // 保留用户自己写的条目与块内注释，剔除旧的受管模糊音行
            val kept = ArrayList<String>()
            var itemIndent: String? = null
            var hasUserItems = false
            for (i in (range.first + 1)..range.last) {
                val cur = lines[i]
                val itemMatch = LIST_ITEM_LINE.find(cur)
                if (itemMatch != null) {
                    if (itemIndent == null) itemIndent = itemMatch.groupValues[1]
                    if (isManagedRule(itemMatch.groupValues[2])) continue
                    hasUserItems = true
                }
                kept += cur
            }
            val effectiveItemIndent = itemIndent ?: "$baseIndent  "
            repeat(range.last - range.first + 1) { lines.removeAt(range.first) }
            if (rules.isNotEmpty() || hasUserItems) {
                val block = ArrayList<String>()
                block += "${baseIndent}speller/algebra/+:"
                rules.forEach { block += "$effectiveItemIndent- $it" }
                block += kept
                lines.addAll(range.first, block)
            }
            return lines
        }

        if (rules.isEmpty()) return lines
        val patchIdx = lines.indexOfFirst { PATCH_HEAD.matches(it) }
        val indent = patchChildIndent(lines, patchIdx)
        val pos = patchInsertPosition(lines, patchIdx)
        val block = ArrayList<String>()
        block += "${indent}speller/algebra/+:"
        rules.forEach { block += "$indent  - $it" }
        lines.addAll(pos, block)
        return lines
    }

    /** Rime 按键名的字典序打补丁，「@before 10」会排在「@before 2」前面；超过 10 条时补成两位数 */
    private fun beforeIndex(idx: Int, count: Int): String =
        if (count > 10) idx.toString().padStart(2, '0') else idx.toString()

    private fun isBareEmptyPatch(lines: List<String>): Boolean {
        val nonBlank = lines.filter { it.isNotBlank() }
        return nonBlank.size == 1 && PATCH_HEAD.matches(nonBlank[0]) && !nonBlank[0].contains('#')
    }

    /** 双拼（已有整张 speller/algebra:，如 Windows 同步来的小鹤）：原地更新列表内的模糊音行 */
    private fun applyToDoublePinyinFullList(
        lines: MutableList<String>,
        headIdx: Int,
        rules: List<String>
    ): MutableList<String> {
        val headLine = lines[headIdx]
        val baseIndent = ALGEBRA_REPLACE_HEAD.find(headLine)!!.groupValues[1]
        val range = blockRange(lines, headIdx, baseIndent.length)
        var itemIndent: String? = null
        val kept = ArrayList<String>()
        for (i in (range.first + 1)..range.last) {
            val cur = lines[i]
            val m = LIST_ITEM_LINE.find(cur)
            if (m != null) {
                if (itemIndent == null) itemIndent = m.groupValues[1]
                if (isManagedRule(m.groupValues[2])) continue
            }
            kept += cur
        }
        val effectiveIndent = itemIndent ?: "$baseIndent  "
        // 插在 erase/^xx$/ 之后（与 Windows WriteFlypyCustomYaml 格式一致），没有则放在最前
        val eraseIdx = kept.indexOfFirst {
            val m = LIST_ITEM_LINE.find(it)
            m != null && normalizeRule(m.groupValues[2]) == "erase/^xx$/"
        }
        val insertAt = if (eraseIdx >= 0) eraseIdx + 1 else 0
        val ruleLines = rules.map { "$effectiveIndent- $it" }
        kept.addAll(insertAt, ruleLines)

        repeat(range.last - range.first + 1) { lines.removeAt(range.first) }
        lines.addAll(range.first, listOf(headLine) + kept)
        return lines
    }

    /** 双拼（标准补丁，使用 speller/algebra/@before N:） */
    private fun applyToDoublePinyinBefore(lines: MutableList<String>, rules: List<String>): MutableList<String> {
        var firstIdx = -1
        var existingIndent: String? = null
        var i = 0
        while (i < lines.size) {
            val m = ALGEBRA_BEFORE_LINE.find(lines[i])
            if (m != null && isManagedRule(m.groupValues[3])) {
                if (firstIdx < 0) {
                    firstIdx = i
                    existingIndent = m.groupValues[1]
                }
                lines.removeAt(i)
            } else {
                i++
            }
        }
        if (rules.isEmpty()) return lines
        val patchIdx = lines.indexOfFirst { PATCH_HEAD.matches(it) }
        val indent = existingIndent ?: patchChildIndent(lines, patchIdx)
        val insertAt = if (firstIdx >= 0) firstIdx else patchInsertPosition(lines, patchIdx)
        val newLines = rules.mapIndexed { idx, r ->
            "${indent}speller/algebra/@before ${beforeIndex(idx, rules.size)}: $r"
        }
        lines.addAll(insertAt, newLines)
        return lines
    }

    // ------------------------------------------------------------------ 目录级读写

    /**
     * 从 Rime 用户目录读取当前模糊音设置。
     * 按已启用的支持方案优先，再兜底扫描其他支持方案的 custom.yaml。
     */
    fun loadFromDir(rimeDir: File, enabledSchemas: List<String>): Set<Group> {
        val candidates = LinkedHashSet<String>()
        enabledSchemas.filter(::isSupportedSchema).forEach { candidates += it }
        candidates += RIME_ICE
        candidates += FLYPY
        SUPPORTED_SCHEMAS.forEach { candidates += it }

        for (id in candidates) {
            val f = File(rimeDir, "$id.custom.yaml")
            if (!f.isFile) continue
            val groups = parseGroups(f.readText())
            if (groups.isNotEmpty()) return groups
        }
        return emptySet()
    }

    /** 找出某个 Rime 目录下需要同步写入模糊音的目标方案列表 */
    fun targetSchemas(rimeDir: File, enabledSchemas: List<String>): List<String> {
        val targets = LinkedHashSet<String>()
        enabledSchemas.filter(::isSupportedSchema).forEach { targets += it }
        SUPPORTED_SCHEMAS.forEach { id ->
            if (File(rimeDir, "$id.custom.yaml").isFile) targets += id
        }
        if (targets.isEmpty()) targets += RIME_ICE
        return targets.toList()
    }

    /** 把模糊音配置写入目标方案的 *.custom.yaml（保留原文件其他内容；遇到不认识写法跳过并报告） */
    fun saveToDir(rimeDir: File, enabledSchemas: List<String>, groups: Set<Group>): ApplyReport {
        val targets = targetSchemas(rimeDir, enabledSchemas)
        val updated = ArrayList<String>()
        val skipped = LinkedHashMap<String, String>()
        for (id in targets) {
            val f = File(rimeDir, "$id.custom.yaml")
            val original = if (f.isFile) f.readText() else ""
            if (!f.isFile && groups.isEmpty()) continue
            when (val res = applyToYaml(id, original, groups)) {
                is PatchResult.Updated -> {
                    if (res.content != original) {
                        if (res.content.isEmpty() && !f.isFile) {
                            // no-op
                        } else {
                            writeAtomically(f, res.content)
                        }
                    }
                    updated += id
                }
                is PatchResult.Unsupported -> {
                    skipped[id] = res.reason
                }
            }
        }
        return ApplyReport(updated, skipped)
    }

    /** 检查 Rime 用户目录下「原音优先」运行时控制标记文件是否存在 */
    fun isPreferOriginalFlagPresent(rimeDir: File): Boolean =
        File(rimeDir, FLAG_PREFER_ORIGINAL).isFile

    /**
     * 同步「原音优先」运行时标记文件到 Rime 用户目录（与 ifb_fuzzy.lua 约定）。
     * 仅在开启原音优先且当前存在生效的模糊音组（[activeFuzzy]）时写入标记文件；
     * 关闭或无生效模糊音组时清理残留标记文件，避免旧配置或关闭总开关后遗留强制排序状态。
     */
    fun syncPreferOriginalFlag(
        rimeDir: File,
        preferOriginal: Boolean,
        activeFuzzy: Boolean = true
    ) {
        val active = preferOriginal && activeFuzzy
        val flag = File(rimeDir, FLAG_PREFER_ORIGINAL)
        if (active) {
            if (!flag.isFile) {
                writeAtomically(flag, "1")
            }
        } else if (flag.exists()) {
            flag.delete()
        }
    }

    /**
     * 按当前 Rime 目录中实际生效的模糊音组状态校准「原音优先」标记文件。
     * 用于应用启动、旧配置升级、备份恢复后重启及云同步拉取配置后的状态迁移与对齐。
     */
    fun syncPreferOriginalFlag(
        rimeDir: File,
        enabledSchemas: List<String>,
        preferOriginal: Boolean
    ) {
        val hasActiveFuzzy = loadFromDir(rimeDir, enabledSchemas).isNotEmpty()
        syncPreferOriginalFlag(rimeDir, preferOriginal = preferOriginal, activeFuzzy = hasActiveFuzzy)
    }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val bytes = content.toByteArray(Charsets.UTF_8)
        val tmp = File(target.parentFile, target.name + ".ifbtmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }
}
