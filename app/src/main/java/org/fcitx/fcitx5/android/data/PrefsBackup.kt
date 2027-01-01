/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 备份设置文件时，把只属于这台设备的内容（设备号、钥匙、登录、同步进度）挑出来。
 */
package org.fcitx.fcitx5.android.data

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** 直接处理 SharedPreferences 的 XML：导入时进程里的设置还是旧的，走 API 写回去会把刚恢复的盖掉 */
object PrefsBackup {
    private val keys = setOf(
        "ifb_self_hosted_url", "ifb_clip_pair_v3", "ifb_clip_sync_keys", "ifb_clip_sync_id", "ifb_clip_sync_peers",
        "ifb_clip_sync_pc_addrs", "ifb_clip_sync_last_pc", "ifb_clip_last_ts",
        "ifb_clip_gone", "ifb_clip_stamps",
        "ifb_webdav_password", "ifb_webdav_password_enc",
        "ifb_od_refresh", "ifb_od_account", "ifb_od_cid_used",
        "ifb_webdav_last", "ifb_sync_last_via", "ifb_sync_last_backup", "ifb_cf_store_migrated",
        "ifb_device_type", "ifb_tablet_split", "ifb_landscape_split", "ifb_glide_default", "ifb_glide_auto"
    ) + ImportedDictBackup.LOCAL_ONLY_PREF_KEYS

    /** 用哪种方式同步、地址和账号：要和本机的配对、密码对得上，所以是一整组 */
    private val syncKeys = setOf(
        "ifb_sync_method", "ifb_sync_backup", "ifb_relay_url",
        "ifb_webdav_url", "ifb_webdav_user", "ifb_webdav_dir", "ifb_od_client_id",
        "ifb_feature_sync", "ifb_clip_sync", "ifb_feature_transfer"
    )

    /** 本机有其中任何一项，就算设置过同步 */
    private val syncMarks = setOf("ifb_sync_method", "ifb_relay_url", "ifb_webdav_user", "ifb_od_refresh")

    /** 能随备份带走的私有项里，本来就是明文的那几个；配对码和 WebDAV 密码要先解密，另外处理 */
    val secretKeys = setOf("ifb_self_hosted_url", "ifb_od_refresh", "ifb_od_account", "ifb_od_cid_used")

    /** 连同步也换成备份里的时，本机还要留着自己的：设备号不能和原来那台一样，其余和这台的屏幕及导入词库开关有关 */
    private val deviceKeys = setOf(
        "ifb_clip_sync_id", "ifb_clip_last_ts",
        "ifb_device_type", "ifb_tablet_split", "ifb_landscape_split", "ifb_glide_default", "ifb_glide_auto"
    ) + ImportedDictBackup.LOCAL_ONLY_PREF_KEYS

    private val unsafeXmlDecl = Regex("<!\\s*(DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)

    fun isPrivate(key: String) = key in keys

    private fun parse(bytes: ByteArray): Document {
        if (bytes.size > ImportedDictBackup.MAX_PREFS_XML_BYTES) {
            throw SecurityException("设置文件超出大小限制")
        }
        val text = bytes.toString(Charsets.UTF_8)
        if (unsafeXmlDecl.containsMatchIn(text)) {
            throw SecurityException("设置文件包含不安全的 XML 声明")
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            // JAXP 默认关闭 XInclude。部分 Android 实现连显式设置 false 都会抛异常。
            runCatching { isXIncludeAware = false }
            isExpandEntityReferences = false
            runCatching { setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
        }
        val doc = factory.newDocumentBuilder().parse(bytes.inputStream())
        require(doc.documentElement?.tagName == "map") { "设置文件格式无效" }
        return doc
    }

    private fun Document.items(): List<Element> {
        val nodes = documentElement.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun Document.bytes(): ByteArray = ByteArrayOutputStream().also {
        val tf = TransformerFactory.newInstance().apply {
            runCatching { setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true) }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalStylesheet", "") }
        }
        tf.newTransformer().transform(DOMSource(this), StreamResult(it))
    }.toByteArray()

    private fun Document.dropPrivate() =
        items().filter { isPrivate(it.getAttribute("name")) }.forEach { documentElement.removeChild(it) }

    fun withoutPrivate(xml: ByteArray): ByteArray = parse(xml).apply { dropPrivate() }.bytes()

    private fun Document.put(name: String, value: String) {
        items().filter { it.getAttribute("name") == name }.forEach { documentElement.removeChild(it) }
        documentElement.appendChild(createElement("string").apply {
            setAttribute("name", name)
            textContent = value
        })
    }

    private fun marksSync(e: Element) = e.getAttribute("name") in syncMarks && e.textContent.isNotBlank()

    /** 这份设置里选过同步方式没有 */
    fun hasSync(xml: ByteArray): Boolean = parse(xml).items().any(::marksSync)

    /** 往设置文件里放几项文字，原来的其他内容不动 */
    fun withStrings(xml: ByteArray?, values: Map<String, String>): ByteArray =
        parse(xml ?: "<map />".toByteArray()).apply { values.forEach { (k, v) -> put(k, v) } }.bytes()

    /**
     * 备份里的设置 + 本机自己的私有项。
     * [sync] 不为空时，配对、登录和同步方式整组换成备份里的（[sync] 是其中加密过的那几项），本机只留设备号这些。
     * [dropSync]：本机现在的同步方式是上次恢复带来的，换回去时不留
     */
    fun merge(backup: ByteArray, local: ByteArray?, sync: Map<String, String>? = null, dropSync: Boolean = false): ByteArray {
        val doc = parse(backup)
        doc.dropPrivate()
        if (sync != null) {
            if (local != null) parse(local).items().filter { it.getAttribute("name") in deviceKeys }
                .forEach { doc.documentElement.appendChild(doc.importNode(it, true)) }
            sync.forEach { (k, v) -> doc.put(k, v) }
            return doc.bytes()
        }
        if (local != null) {
            val mine = parse(local).items()
            // 本机设置过同步就整组留本机的，否则地址会丢，或者账号和密码对不上；没设置过才用备份里的
            val keepSync = !dropSync && mine.any(::marksSync)
            if (keepSync) doc.items().filter { it.getAttribute("name") in syncKeys }
                .forEach { doc.documentElement.removeChild(it) }
            mine.filter { e -> e.getAttribute("name").let { isPrivate(it) || (keepSync && it in syncKeys) } }
                .forEach { doc.documentElement.appendChild(doc.importNode(it, true)) }
        }
        return doc.bytes()
    }
}
