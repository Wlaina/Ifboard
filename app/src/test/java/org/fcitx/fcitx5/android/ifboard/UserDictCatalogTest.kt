/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UserDictCatalogTest {

    private lateinit var tempDir: File

    private val parser = UserDictText.from(
        sequenceOf(
            "你\tni\t100", "好\thao\t100",
            "阿\ta\t100", "莫\tmo\t100", "西\txi\t100", "林\tlin\t100", "胶\tjiao\t100", "囊\tnang\t100"
        )
    )

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("ifb-dict-cat").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun resolvesDefaultAndCustomCategories() {
        assertEquals(
            UserDictCatalog.CATEGORY_PINYIN,
            UserDictCatalog.resolveCategory(false, wordCount = 120, codeCount = 0, customCategory = null)
        )
        assertEquals(
            UserDictCatalog.CATEGORY_CUSTOM_CODE,
            UserDictCatalog.resolveCategory(false, wordCount = 0, codeCount = 50, customCategory = null)
        )
        assertEquals(
            UserDictCatalog.CATEGORY_MIXED,
            UserDictCatalog.resolveCategory(false, wordCount = 80, codeCount = 20, customCategory = null)
        )
        assertEquals(
            UserDictCatalog.CATEGORY_BUILTIN,
            UserDictCatalog.resolveCategory(true, wordCount = 500, codeCount = 0, customCategory = "专业术语")
        )
        assertEquals(
            "医学药品",
            UserDictCatalog.resolveCategory(false, wordCount = 120, codeCount = 0, customCategory = "医学药品")
        )
    }

    @Test
    fun filtersByQueryAndCategoryAndAggregatesCounts() {
        val items = listOf(
            UserDictCatalog.DictItem("药品名称", false, enabled = true, wordCount = 300, codeCount = 0, customCategory = "专业术语"),
            UserDictCatalog.DictItem("临床术语", false, enabled = false, wordCount = 200, codeCount = 0, customCategory = "专业术语"),
            UserDictCatalog.DictItem("小鹤音形单字", false, enabled = true, wordCount = 0, codeCount = 4000),
            UserDictCatalog.DictItem("常用词库", false, enabled = true, wordCount = 500, codeCount = 25),
            UserDictCatalog.DictItem("base", true, enabled = true, wordCount = 10000, codeCount = 0)
        )

        val categories = UserDictCatalog.availableCategories(items)
        assertEquals(
            listOf(
                UserDictCatalog.CATEGORY_ALL,
                UserDictCatalog.CATEGORY_CUSTOM_CODE,
                UserDictCatalog.CATEGORY_MIXED,
                UserDictCatalog.CATEGORY_PROFESSIONAL,
                UserDictCatalog.CATEGORY_BUILTIN
            ),
            categories
        )

        val allGroups = UserDictCatalog.filterAndGroup(items)
        assertEquals(4, allGroups.size)
        val profGroup = allGroups.first { it.category == UserDictCatalog.CATEGORY_PROFESSIONAL }
        assertEquals(2, profGroup.items.size)
        assertEquals(1, profGroup.enabledCount)
        assertEquals(500, profGroup.totalEntries)

        val searchDisabled = UserDictCatalog.filterAndGroup(items, query = "专业 已停用")
        assertEquals(listOf("临床术语"), searchDisabled.flatMap { it.items }.map { it.name })

        val searchCode = UserDictCatalog.filterAndGroup(items, query = "自定义编码")
        assertEquals(listOf("小鹤音形单字", "常用词库"), searchCode.flatMap { it.items }.map { it.name })

        val catOnly = UserDictCatalog.filterAndGroup(items, selectedCategory = UserDictCatalog.CATEGORY_CUSTOM_CODE)
        assertEquals(listOf("小鹤音形单字"), catOnly.flatMap { it.items }.map { it.name })
    }

    @Test
    fun metaStoreCachesCountsPreservesLegacyAndDetectsChanges() {
        val metaFile = File(tempDir, UserDictCatalog.META_FILE)
        val store = UserDictCatalog.MetaStore(metaFile)

        // 旧数据没有元数据文件时返回空而不报错
        assertTrue(store.readAll().isEmpty())

        val dictFile = File(tempDir, "药品.dict").apply { writeText("v1") }
        val codesFile = File(tempDir, "药品.codes").apply { writeText("aaod\t1\t0.0\t腌\n") }

        store.setCustomCategory("药品", "医学药品")
        store.putCounts("药品", wordCount = 128, codeCount = 1, dictFile = dictFile, codesFile = codesFile)

        val meta = store.get("药品")
        assertEquals(128, meta?.wordCount)
        assertEquals(1, meta?.codeCount)
        assertEquals("医学药品", meta?.customCategory)
        assertTrue(store.isFresh(meta, dictFile, codesFile))

        // 文件变动后缓存失效
        codesFile.appendText("yx\t1\t0.0\tme@example.com\n")
        assertFalse(store.isFresh(meta, dictFile, codesFile))

        // 重置分类回自动后仍保留条数缓存
        store.setCustomCategory("药品", null)
        assertNull(store.get("药品")?.customCategory)
        assertEquals(128, store.get("药品")?.wordCount)

        // 损坏的元数据文件也能安全降级
        metaFile.writeText("{broken-json")
        assertTrue(store.readAll().isEmpty())

        // 删除清理
        store.setCustomCategory("药品", "专业术语")
        store.remove("药品")
        assertNull(store.get("药品"))
    }

    @Test
    fun formatsCountsAndImportMessagesWithSkippedCount() {
        assertEquals("正在统计条数…", UserDictCatalog.formatCountSummary(0, 0, countsLoaded = false))
        assertEquals("1,234 条拼音词", UserDictCatalog.formatCountSummary(1234, 0))
        assertEquals("56 条自定义编码", UserDictCatalog.formatCountSummary(0, 56))
        assertEquals("1,234 条拼音词 · 56 条自定义编码", UserDictCatalog.formatCountSummary(1234, 56))

        assertEquals(
            "已导入「药品」：120 条拼音词，跳过 5 条无法识别",
            UserDictCatalog.formatImportMessage("药品", UserDictText.Report(words = 120, bad = 5, codes = 0))
        )
        assertEquals(
            "已导入「音形」：40 条自定义编码",
            UserDictCatalog.formatImportMessage("音形", UserDictText.Report(words = 0, bad = 0, codes = 40))
        )
    }

    @Test
    fun exportTextAndZipBundleRoundTripPreservesDrugsCodesAndCategories() {
        val textOut = ByteArrayOutputStream()
        val exportReport = UserDictCatalog.writeExportText(
            name = "药品与短语",
            words = sequenceOf(
                UserDictText.Entry("阿莫西林胶囊(0.25g)", listOf("a", "mo", "xi", "lin", "jiao", "nang")),
                UserDictText.Entry("你好", listOf("ni", "hao"))
            ),
            codes = sequenceOf(
                UserDictText.Coded("aaod", "腌", 1, 0.0),
                UserDictText.Coded("hcnz", "好", 0, 20.0)
            ),
            out = textOut,
            parser = parser
        )
        assertEquals(2, exportReport.words)
        assertEquals(2, exportReport.codes)

        val reWords = ArrayList<UserDictText.Entry>()
        val reCodes = ArrayList<UserDictText.Coded>()
        val reReport = parser.convert(
            textOut.toString(Charsets.UTF_8.name()).lineSequence(),
            reCodes::add,
            reWords::add
        )
        assertEquals(2, reReport.words)
        assertEquals(2, reReport.codes)
        assertEquals(0, reReport.bad)
        assertEquals("阿莫西林胶囊(0.25g)", reWords[0].word)
        assertEquals(listOf("aaod", "hcnz"), reCodes.map { it.code })

        // 批量 ZIP 导出再导入，保留自定义分类
        val zipOut = ByteArrayOutputStream()
        val exportedCount = UserDictCatalog.writeExportZip(
            sources = listOf(
                UserDictCatalog.ExportSource("药品词库", "专业术语", true) { out ->
                    UserDictCatalog.writeExportText(
                        "药品词库",
                        sequenceOf(UserDictText.Entry("阿莫西林胶囊(0.25g)", listOf("a", "mo", "xi", "lin", "jiao", "nang"))),
                        emptySequence(),
                        out,
                        parser
                    )
                },
                UserDictCatalog.ExportSource("小鹤单字", null, false) { out ->
                    UserDictCatalog.writeExportText(
                        "小鹤单字",
                        emptySequence(),
                        sequenceOf(UserDictText.Coded("aaod", "腌", 1, 0.0)),
                        out,
                        parser
                    )
                }
            ),
            out = zipOut
        )
        assertEquals(2, exportedCount)

        val extractDir = File(tempDir, "unzipped")
        val extracted = UserDictCatalog.extractImportZip(
            input = ByteArrayInputStream(zipOut.toByteArray()),
            destDir = extractDir,
            isSupportedFile = { it.endsWith(".txt") },
            nameOfFile = { it.substringBeforeLast('.') }
        )
        assertEquals(2, extracted.size)
        assertEquals("药品词库", extracted[0].dictName)
        assertEquals("专业术语", extracted[0].customCategory)
        assertTrue(extracted[0].enabled)
        assertEquals("小鹤单字", extracted[1].dictName)
        assertFalse(extracted[1].enabled)
        assertNull(extracted[1].customCategory)
    }

    @Test
    fun extractImportZipBlocksTraversalAndIgnoresUnsupportedEntries() {
        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { z ->
            z.putNextEntry(ZipEntry("__MACOSX/._hidden.txt"))
            z.write("junk".toByteArray())
            z.closeEntry()

            z.putNextEntry(ZipEntry("../../outside.txt"))
            z.write("你好\tni hao\n".toByteArray())
            z.closeEntry()

            z.putNextEntry(ZipEntry("readme.md"))
            z.write("ignore".toByteArray())
            z.closeEntry()
        }

        val extractDir = File(tempDir, "safe")
        val extracted = UserDictCatalog.extractImportZip(
            input = ByteArrayInputStream(zipOut.toByteArray()),
            destDir = extractDir,
            isSupportedFile = { it.endsWith(".txt") },
            nameOfFile = { it.substringBeforeLast('.') }
        )
        assertEquals(1, extracted.size)
        assertEquals("outside", extracted[0].dictName)
        assertEquals(extractDir.canonicalPath, extracted[0].file.parentFile!!.canonicalPath)
    }
}
