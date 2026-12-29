/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: kdbx 只读解析与条目匹配（纯 JVM 逻辑，不依赖 Android，方便单元测试）。
 */
package org.fcitx.fcitx5.android.ifboard.vault

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.io.InputStream
import java.util.UUID

data class VaultItem(
    val uuid: String,
    val title: String,
    val userName: String,
    val password: String,
    val url: String
)

object VaultCore {
    private const val MAX_KDBX_BYTES = 32L * 1024 * 1024

    fun openDatabase(inputStream: InputStream, masterPassword: CharArray): KeePassDatabase {
        val credentials = Credentials.from(EncryptedValue.fromString(String(masterPassword)))
        return inputStream.use { KeePassDatabase.decode(it, credentials) }
    }

    /** 提取非回收站条目到轻量列表（只保留标题、账号、密码、URL） */
    fun extractItems(db: KeePassDatabase): List<VaultItem> {
        val recycleBinUuid: UUID? = db.content.meta.recycleBinUuid
        val out = ArrayList<VaultItem>()
        fun walk(group: Group) {
            if (recycleBinUuid != null && group.uuid == recycleBinUuid) return
            for (e in group.entries) out.add(toItem(e))
            for (g in group.groups) walk(g)
        }
        walk(db.content.group)
        return out
    }

    private fun toItem(e: Entry): VaultItem = VaultItem(
        uuid = e.uuid.toString(),
        title = e.fields.title?.content.orEmpty().trim(),
        userName = e.fields.userName?.content.orEmpty(),
        password = e.fields.password?.content.orEmpty(),
        url = e.fields.url?.content.orEmpty().trim()
    )

    /** 多关键字（空格分隔）搜索，按匹配相关度排序，最多返回 limit 条 */
    fun search(items: List<VaultItem>, rawQuery: String, limit: Int = 60): List<VaultItem> {
        val tokens = rawQuery.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return items.take(limit)
        val matched = items.mapNotNull { item ->
            val title = item.title.lowercase()
            val user = item.userName.lowercase()
            val url = item.url.lowercase()
            val haystack = "$title\n$user\n$url"
            if (!tokens.all { it in haystack }) return@mapNotNull null
            val query = tokens.joinToString(" ")
            val rank = when {
                title.startsWith(tokens.first()) -> 0
                title.contains(tokens.first()) -> 1
                user.startsWith(tokens.first()) -> 2
                user.contains(tokens.first()) -> 3
                query in title || title.contains(tokens.last()) -> 4
                else -> 5
            }
            (rank to item)
        }
        return matched.sortedWith(compareBy({ it.first }, { it.second.title })).take(limit).map { it.second }
    }

    /** 按当前应用包名匹配条目 URL（支持 KeePass 常用的 androidapp://包名 或直接写包名） */
    fun matchForPackage(items: List<VaultItem>, packageName: String, limit: Int = 5): List<VaultItem> {
        if (packageName.isBlank()) return emptyList()
        val target = packageName.lowercase()
        return items.filter { item ->
            val url = item.url.lowercase()
            url == "androidapp://$target" || url.contains(target)
        }.sortedBy { it.title.lowercase() }.take(limit)
    }

    // ---- 网址 / 主域匹配 ----

    private val COMMON_MULTI_PART_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk",
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
        "com.hk", "org.hk", "com.tw", "org.tw", "com.sg", "com.au", "net.au", "org.au",
        "co.jp", "ne.jp", "or.jp", "co.kr", "co.in", "co.nz", "com.br", "com.tr"
    )

    /** 从 URL 或域名文本中提取小写主机名；非 http(s)/域名输入返回空串 */
    fun extractHost(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("androidapp://", ignoreCase = true)) return ""
        // 去掉 scheme
        val schemeIdx = s.indexOf("://")
        if (schemeIdx >= 0) {
            s = s.substring(schemeIdx + 3)
        } else {
            // 若没有 scheme，拒绝明显的非网址文本（含空格且没有点等）
            s = s.removePrefix("//")
        }
        // 去掉用户信息（user:pass@）与路径/query/fragment
        val at = s.lastIndexOf('@')
        if (at >= 0) s = s.substring(at + 1)
        val endIdx = listOf(s.indexOf('/'), s.indexOf('?'), s.indexOf('#'), s.indexOf(' '))
            .filter { it >= 0 }.minOrNull() ?: s.length
        var host = s.substring(0, endIdx)
        // IPv6 方括号保留内部，普通主机去端口
        if (host.startsWith("[")) {
            val close = host.indexOf(']')
            if (close > 0) host = host.substring(0, close + 1)
        } else {
            host = host.substringBefore(':')
        }
        host = host.lowercase().trim().removeSuffix(".")
        if (host.isBlank() || '.' !in host) {
            // 允许 IP 地址（形如 1.2.3.4 有点，localhost 无点不算）
            return ""
        }
        return host
    }

    /** 从共享文本中提取第一个 http(s):// URL（用于浏览器分享文本里夹带标题的情况） */
    fun firstHttpUrl(text: String): String? {
        val m = Regex("""https?://[^\s，。、）)"'<>]+""", RegexOption.IGNORE_CASE).find(text)
        return m?.value?.trimEnd('，', '。', ',', '.', ';', '；')?.takeIf { extractHost(it).isNotEmpty() }
    }

    /** 可注册主域（近似 PSL）：github.com / login.github.com -> github.com；example.co.uk 特殊处理 */
    fun registrableDomain(host: String): String {
        val h = host.lowercase().removePrefix("www.").trim('.')
        if (h.isBlank() || h.startsWith("[")) return h
        val parts = h.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        val lastTwo = parts.takeLast(2).joinToString(".")
        return if (lastTwo in COMMON_MULTI_PART_SUFFIXES) {
            parts.takeLast(3).joinToString(".")
        } else {
            lastTwo
        }
    }

    /** 域名用于标题兜底的短词（如 github.com -> github） */
    private fun domainStem(host: String): String {
        val reg = registrableDomain(host)
        return reg.substringBefore('.').lowercase()
    }

    /**
     * 按当前网址 + 包名匹配并打分排序（分数越高越靠前）：
     * - URL 主机完全一致 100，同主域 85，边界子域包含 75；
     * - 包名精确匹配 androidapp://包名 110，条目 URL 包含 androidapp://包名 105；
     * - 若以上精确/主域匹配结果很少（<1），用 URL 主词/标题关键字兜底（如标题 GitHub 对应 github.com）。
     */
    fun scoreMatches(items: List<VaultItem>, packageName: String, url: String): List<Pair<VaultItem, Int>> {
        val pkg = packageName.trim().lowercase()
        val cleanUrl = when {
            url.isBlank() -> ""
            url.startsWith("http://", true) || url.startsWith("https://", true) -> url.trim()
            extractHost(url).isNotEmpty() -> "https://" + url.trim()
            else -> ""
        }
        val targetHost = extractHost(cleanUrl)
        val targetReg = if (targetHost.isNotEmpty()) registrableDomain(targetHost) else ""

        val scored = ArrayList<Pair<VaultItem, Int>>(items.size)
        for (item in items) {
            var best = 0
            val iurl = item.url.lowercase().trim()
            // 包名匹配
            if (pkg.isNotEmpty()) {
                when {
                    iurl == "androidapp://$pkg" -> best = maxOf(best, 110)
                    "androidapp://$pkg" in iurl -> best = maxOf(best, 105)
                }
            }
            // 网址匹配（优先于纯 App 包名泛匹配）
            val ihost = extractHost(iurl)
            if (targetHost.isNotEmpty() && ihost.isNotEmpty()) {
                val ireg = registrableDomain(ihost)
                val urlScore = when {
                    ihost == targetHost -> 100
                    ireg.isNotEmpty() && ireg == targetReg -> 85
                    ihost.endsWith(".$targetHost") || targetHost.endsWith(".$ihost") -> 75
                    else -> 0
                }
                if (urlScore > 0) {
                    // 子路径前缀相近再略加分（如 /login）
                    best = maxOf(best, urlScore)
                }
            }
            if (best > 0) scored.add(item to best)
        }

        if (scored.isNotEmpty()) {
            return scored.sortedWith(compareByDescending<Pair<VaultItem, Int>> { it.second }.thenBy { it.first.title.lowercase() })
        }

        // 兜底：没有 URL/包名直接匹配时，用域名主词或包名最后一段匹配标题（仅限不很短的主词，避免误匹配）
        val stem = when {
            targetReg.isNotEmpty() && domainStem(targetHost).length >= 3 -> domainStem(targetHost)
            pkg.isNotEmpty() && pkg.substringAfterLast('.').length >= 4 -> pkg.substringAfterLast('.')
            else -> ""
        }
        if (stem.isEmpty()) return emptyList()
        return items.filter { stem in it.title.lowercase() || stem in it.url.lowercase() }
            .map { it to 40 }
            .sortedBy { it.first.title.lowercase() }
    }

    fun matchForContext(items: List<VaultItem>, packageName: String, url: String, limit: Int = 20): List<VaultItem> =
        scoreMatches(items, packageName, url).take(limit).map { it.first }

    /** 从 EditorInfo extras / hint / label 等文本里探测浏览器或 WebView 提供的网址 */
    fun detectUrlFromCandidates(texts: List<String>): String {
        for (t in texts) {
            if (t.isBlank()) continue
            val direct = firstHttpUrl(t)
            if (direct != null) return direct
            val h = extractHost(t)
            if (h.isNotEmpty()) return "https://$h"
        }
        return ""
    }
}
