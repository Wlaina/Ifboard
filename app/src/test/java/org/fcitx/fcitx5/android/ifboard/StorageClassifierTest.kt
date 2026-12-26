/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageClassifierTest {

    @Test
    fun classifyCoversAllRealAppPaths() {
        val catalogMap = StorageClassifier.buildCatalogFileMap(
            catalogFilesBySchemaId = listOf(
                "wubi86" to listOf("wubi86.schema.yaml", "wubi86.dict.yaml"),
                "wubi_pinyin" to listOf("wubi_pinyin.schema.yaml", "wubi86.dict.yaml"),
                "jyut6ping3" to listOf("jyut6ping3.schema.yaml", "opencc/HKVariantsFull.txt")
            ),
            installedSchemaIds = setOf("wubi86", "wubi_pinyin", "jyut6ping3")
        )

        fun cls(root: StorageRoot, path: String) =
            StorageClassifier.classify(root, path, catalogFileToSchemaId = catalogMap)

        // 1. 软件本身
        assertEquals(
            FileClassification(StorageCategory.APP_SELF, StorageClassifier.SUB_APK),
            cls(StorageRoot.APK, "base.apk")
        )
        assertEquals(
            FileClassification(StorageCategory.APP_SELF, StorageClassifier.SUB_BUILTIN_DATA),
            cls(StorageRoot.DEVICE_PROTECTED, "usr/share/rime-data/cn_dicts/base.dict.yaml")
        )
        assertEquals(
            FileClassification(StorageCategory.APP_SELF, StorageClassifier.SUB_BUILTIN_DATA),
            cls(StorageRoot.DEVICE_PROTECTED, "data_descriptor.json")
        )
        assertEquals(
            FileClassification(StorageCategory.APP_SELF, StorageClassifier.SUB_BUILTIN_DATA),
            cls(StorageRoot.INTERNAL_DATA, "usr/share/fcitx5/data/quickphrase.d/emoji.mb")
        )

        // 2. 中文词库和方案
        assertEquals(
            FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, StorageClassifier.SUB_RIME_BUILD),
            cls(StorageRoot.EXTERNAL_FILES, "data/rime/build/rime_ice.table.bin")
        )
        assertEquals(
            FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, StorageClassifier.SUB_WANXIANG_DICT),
            cls(StorageRoot.EXTERNAL_FILES, "data/rime/wanxiang_dicts/jichu.dict.yaml")
        )
        assertEquals(
            FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, StorageClassifier.SUB_RIME_ICE_UPDATE),
            cls(StorageRoot.EXTERNAL_FILES, "data/rime/cn_dicts/base.dict.yaml")
        )
        assertEquals(
            FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, "${StorageClassifier.PREFIX_SCHEMA}wubi86"),
            cls(StorageRoot.EXTERNAL_FILES, "data/rime/wubi86.dict.yaml")
        )
        assertEquals(
            FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, "${StorageClassifier.PREFIX_SCHEMA}jyut6ping3"),
            cls(StorageRoot.EXTERNAL_FILES, "data/rime/opencc/HKVariantsFull.txt")
        )
        assertEquals(
            FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, StorageClassifier.SUB_TABLE_IM),
            cls(StorageRoot.EXTERNAL_FILES, "data/table/wubi.dict")
        )
        assertEquals(
            FileClassification(StorageCategory.CHINESE_DICT_AND_SCHEMA, StorageClassifier.SUB_RIME_OTHER),
            cls(StorageRoot.EXTERNAL_FILES, "data/rime/default.custom.yaml")
        )

        // 3. 语法模型
        assertEquals(
            FileClassification(StorageCategory.GRAMMAR_MODEL, StorageClassifier.SUB_GRAMMAR),
            cls(StorageRoot.EXTERNAL_FILES, "data/rime/wanxiang-lts-zh-hans.gram")
        )

        // 4. 离线语音
        assertEquals(
            FileClassification(StorageCategory.OFFLINE_VOICE, StorageClassifier.SUB_VOICE_STREAMING),
            cls(
                StorageRoot.INTERNAL_DATA,
                "files/offline_voice/${StorageClassifier.DEFAULT_VOICE_STREAMING_DIR}/encoder.int8.onnx"
            )
        )
        assertEquals(
            FileClassification(StorageCategory.OFFLINE_VOICE, StorageClassifier.SUB_VOICE_PRECISE),
            cls(
                StorageRoot.INTERNAL_DATA,
                "files/offline_voice/${StorageClassifier.DEFAULT_VOICE_PRECISE_DIR}/encoder.int8.onnx"
            )
        )

        // 5. 离线翻译（按语言细分，含繁体 zh-TW）
        assertEquals(
            FileClassification(StorageCategory.OFFLINE_TRANSLATE, "${StorageClassifier.PREFIX_TRANSLATE}zh"),
            cls(StorageRoot.INTERNAL_DATA, "files/offline_translate/zh-en/model.bin")
        )
        assertEquals(
            FileClassification(StorageCategory.OFFLINE_TRANSLATE, "${StorageClassifier.PREFIX_TRANSLATE}zh"),
            cls(StorageRoot.INTERNAL_DATA, "files/offline_translate/en-zh/lex.bin")
        )
        assertEquals(
            FileClassification(StorageCategory.OFFLINE_TRANSLATE, "${StorageClassifier.PREFIX_TRANSLATE}zh-TW"),
            cls(StorageRoot.INTERNAL_DATA, "files/offline_translate/en-zh-TW/model.bin")
        )
        assertEquals(
            FileClassification(StorageCategory.OFFLINE_TRANSLATE, "${StorageClassifier.PREFIX_TRANSLATE}ja"),
            cls(StorageRoot.INTERNAL_DATA, "files/offline_translate/ja-en/vocab.spm")
        )

        // 6. 手写识别 / 日语词典 / 其他语言包
        assertEquals(
            FileClassification(StorageCategory.HANDWRITING, StorageClassifier.SUB_HANDWRITING),
            cls(StorageRoot.INTERNAL_DATA, "files/handwriting/ppocrv6-small-rec.onnx")
        )
        assertEquals(
            FileClassification(StorageCategory.JAPANESE_DICT, StorageClassifier.SUB_JAPANESE_DICT),
            cls(StorageRoot.EXTERNAL_FILES, "data/anthy/anthy.dic")
        )
        assertEquals(
            FileClassification(StorageCategory.JAPANESE_DICT, StorageClassifier.SUB_JAPANESE_DICT),
            cls(StorageRoot.EXTERNAL_FILES, "data/anthy/anthy-unicode.conf")
        )
        assertEquals(
            FileClassification(StorageCategory.LANGUAGE_PACKS, "${StorageClassifier.PREFIX_LANG_PACK}hu"),
            cls(StorageRoot.EXTERNAL_FILES, "data/lang_dicts/hu.tsv")
        )

        // 7. 学过的词和个人词库（受保护，不是临时缓存）
        val protectedSamples = listOf(
            StorageRoot.EXTERNAL_FILES to "data/rime/rime_ice.userdb/000010.ldb",
            StorageRoot.EXTERNAL_FILES to "data/rime/sync/Android-phone/rime_ice.userdb.txt",
            StorageRoot.EXTERNAL_FILES to "data/rime/ifb_learn_en.txt",
            StorageRoot.EXTERNAL_FILES to "data/rime/ifb_learn_block.txt",
            StorageRoot.EXTERNAL_FILES to "data/rime/ifb_completions.txt",
            StorageRoot.EXTERNAL_FILES to "data/rime/ifb_user.dict.yaml",
            StorageRoot.EXTERNAL_FILES to "data/rime/ifb_codes.txt",
            StorageRoot.EXTERNAL_FILES to "data/rime/custom_phrase.txt",
            StorageRoot.EXTERNAL_FILES to "data/pinyin/dictionaries/user.dict",
            StorageRoot.EXTERNAL_FILES to "data/data/quickphrase.d/mine.mb",
            StorageRoot.EXTERNAL_FILES to "data/anthy/last-record2_default.utf8",
            StorageRoot.INTERNAL_DATA to "files/glide_user.txt",
            StorageRoot.INTERNAL_DATA to "files/glide_words.txt"
        )
        for ((root, path) in protectedSamples) {
            val res = cls(root, path)
            assertEquals("path=$path", StorageCategory.LEARNED_AND_PERSONAL, res.category)
            assertFalse("path=$path", res.isTempCache)
        }

        // 8. 剪贴板记录和图片、同步收到的文件
        assertEquals(
            FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, StorageClassifier.SUB_CLIPBOARD_RECORDS),
            cls(StorageRoot.INTERNAL_DATA, "databases/clbdb")
        )
        assertEquals(
            FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, StorageClassifier.SUB_CLIPBOARD_RECORDS),
            cls(StorageRoot.INTERNAL_DATA, "databases/clbdb-wal")
        )
        assertEquals(
            FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, StorageClassifier.SUB_CLIPBOARD_RECORDS),
            cls(StorageRoot.INTERNAL_DATA, "files/ifboard_pins.json")
        )
        assertEquals(
            FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, StorageClassifier.SUB_CLIPBOARD_RECORDS),
            cls(StorageRoot.INTERNAL_DATA, "cache/clip_images/sync_abc_123_1.png")
        )
        assertEquals(
            FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, StorageClassifier.SUB_SYNCED_FILES),
            cls(StorageRoot.INTERNAL_DATA, "cache/clip_images/files_99/doc.pdf")
        )
        assertEquals(
            FileClassification(StorageCategory.CLIPBOARD_AND_SYNC, StorageClassifier.SUB_SYNCED_FILES),
            cls(StorageRoot.EXTERNAL_FILES, "Download/Ifboard/photo.jpg")
        )

        // 9. 主题图片、字体、皮肤
        assertEquals(
            FileClassification(StorageCategory.THEMES_AND_FONTS, StorageClassifier.SUB_THEMES),
            cls(StorageRoot.EXTERNAL_FILES, "theme/abc-cropped.png")
        )
        assertEquals(
            FileClassification(StorageCategory.THEMES_AND_FONTS, StorageClassifier.SUB_FONTS),
            cls(StorageRoot.EXTERNAL_FILES, "fonts/custom.ttf")
        )

        // 10. 临时缓存
        val tempSamples = listOf(
            StorageRoot.INTERNAL_DATA to "cache/wanxiang-dict.zip",
            StorageRoot.INTERNAL_DATA to "cache/xfer/x1.part",
            StorageRoot.INTERNAL_DATA to "cache/voice/hotwords.txt",
            StorageRoot.INTERNAL_DATA to "files/offline_voice/foo.staging/encoder.onnx",
            StorageRoot.INTERNAL_DATA to "files/offline_voice/foo.tar.bz2",
            StorageRoot.INTERNAL_DATA to "files/offline_translate/zh-en/model.bin.part",
            StorageRoot.INTERNAL_DATA to "files/offline_translate/zh-en.del12345/model.bin",
            StorageRoot.INTERNAL_DATA to "files/handwriting/ppocrv6-small-rec.onnx.part",
            StorageRoot.INTERNAL_DATA to "files/before_import.zip.tmp",
            StorageRoot.EXTERNAL_FILES to "data/rime/wanxiang-lts-zh-hans.gram.part",
            StorageRoot.EXTERNAL_FILES to "data/rime/wanxiang_dicts.part/zi.dict.yaml",
            StorageRoot.EXTERNAL_FILES to "data/rime/cn_dicts.bak/base.dict.yaml",
            StorageRoot.EXTERNAL_FILES to "data/rime/.temp.userdb/LOG",
            StorageRoot.EXTERNAL_FILES to "data/anthy/anthy.dic.part",
            StorageRoot.EXTERNAL_FILES to "data/lang_dicts/de.tsv.part",
            StorageRoot.EXTERNAL_CACHE to "fcitx_tmp.bin"
        )
        for ((root, path) in tempSamples) {
            val res = cls(root, path)
            assertEquals("path=$path", StorageCategory.TEMP_CACHE, res.category)
            assertTrue("path=$path", res.isTempCache)
        }

        // 11. 其他（兜底 + 恢复前备份不进临时缓存）
        assertEquals(
            FileClassification(StorageCategory.OTHER, StorageClassifier.SUB_OTHER_BACKUP_UNDO),
            cls(StorageRoot.INTERNAL_DATA, "files/before_import.zip")
        )
        assertEquals(
            FileClassification(StorageCategory.OTHER, StorageClassifier.SUB_OTHER_GENERAL),
            cls(StorageRoot.INTERNAL_DATA, "shared_prefs/io.github.wlaina.ifboard_preferences.xml")
        )
        assertEquals(
            FileClassification(StorageCategory.OTHER, StorageClassifier.SUB_OTHER_GENERAL),
            cls(StorageRoot.INTERNAL_DATA, "code_cache/shader.bin")
        )
        assertEquals(
            FileClassification(StorageCategory.OTHER, StorageClassifier.SUB_OTHER_GENERAL),
            cls(StorageRoot.EXTERNAL_FILES, "config/profile")
        )
    }

    @Test
    fun eachFileCountedOnlyOnceEvenWithDuplicatePathsOrCanonicalIds() {
        val files = listOf(
            // 同路径不同写法
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/rime/build/rime_ice.table.bin", 10_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "./data/rime/build/rime_ice.table.bin", 10_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data\\rime\\\\build\\rime_ice.table.bin", 10_000L),
            // 跨根同一 canonicalId（例如 API < 24 时 INTERNAL_DATA 与 DEVICE_PROTECTED 指向同一目录）
            ScannedFile(StorageRoot.INTERNAL_DATA, "usr/share/rime-data/a.yaml", 5_000L, canonicalId = "/data/user/0/pkg/usr/share/rime-data/a.yaml"),
            ScannedFile(StorageRoot.DEVICE_PROTECTED, "usr/share/rime-data/a.yaml", 5_000L, canonicalId = "/data/user/0/pkg/usr/share/rime-data/a.yaml"),
            // 正常独立文件
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/rime/wanxiang-lts-zh-hans.gram", 400_000L)
        )

        val summary = StorageClassifier.aggregate(files)

        assertEquals(3, summary.uniqueFileCount)
        assertEquals(415_000L, summary.totalBytes)
        assertEquals(summary.totalBytes, summary.categories.sumOf { it.bytes })
    }

    @Test
    fun categoryAndSubItemTotalsMatchGrandTotalAndAreSortedDescending() {
        val files = listOf(
            ScannedFile(StorageRoot.APK, "base.apk", 60_000_000L),
            ScannedFile(StorageRoot.DEVICE_PROTECTED, "usr/share/rime-data/cn_dicts/base.dict.yaml", 30_000_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/rime/wanxiang-lts-zh-hans.gram", 402_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "files/offline_voice/${StorageClassifier.DEFAULT_VOICE_STREAMING_DIR}/encoder.onnx", 130_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "files/offline_voice/${StorageClassifier.DEFAULT_VOICE_PRECISE_DIR}/encoder.onnx", 136_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "files/offline_translate/zh-en/model.bin", 54_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "files/offline_translate/en-zh/model.bin", 52_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "files/offline_translate/ja-en/model.bin", 55_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "files/handwriting/ppocrv6-small-rec.onnx", 21_000_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/anthy/anthy.dic", 20_000_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/lang_dicts/de.tsv", 660_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/lang_dicts/hu.tsv", 700_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/rime/wanxiang_dicts/jichu.dict.yaml", 110_000_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/rime/build/rime_ice.table.bin", 40_000_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "data/rime/rime_ice.userdb/001.ldb", 2_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "databases/clbdb", 1_500_000L),
            ScannedFile(StorageRoot.EXTERNAL_FILES, "theme/bg-cropped.png", 3_000_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "cache/old.zip", 800_000L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "shared_prefs/prefs.xml", 12_000L),
            // 0 字节和异常负值不应破坏加总
            ScannedFile(StorageRoot.INTERNAL_DATA, "cache/empty.tmp", 0L),
            ScannedFile(StorageRoot.INTERNAL_DATA, "shared_prefs/bad.xml", -50L)
        )

        val expectedTotal = files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val summary = StorageClassifier.aggregate(files)

        // 1. 总数与各项之和严格相等
        assertEquals(expectedTotal, summary.totalBytes)
        assertEquals(summary.totalBytes, summary.categories.sumOf { it.bytes })

        // 2. 每个大类的子项之和严格等于该大类大小，且所有大类和子项均为降序
        for (i in 1 until summary.categories.size) {
            assertTrue(
                "categories not sorted descending at $i",
                summary.categories[i - 1].bytes >= summary.categories[i].bytes
            )
        }
        for (cat in summary.categories) {
            assertEquals(cat.bytes, cat.subItems.sumOf { it.bytes })
            for (j in 1 until cat.subItems.size) {
                assertTrue(
                    "subItems not sorted descending in ${cat.category}",
                    cat.subItems[j - 1].bytes >= cat.subItems[j].bytes
                )
            }
        }

        // 3. 离线翻译按语言汇总正确（中文 106 MB > 日语 55 MB）
        val translate = summary.categories.first { it.category == StorageCategory.OFFLINE_TRANSLATE }
        assertEquals(161_000_000L, translate.bytes)
        assertEquals(2, translate.subItems.size)
        assertEquals("${StorageClassifier.PREFIX_TRANSLATE}zh", translate.subItems[0].subKey)
        assertEquals(106_000_000L, translate.subItems[0].bytes)
        assertEquals("${StorageClassifier.PREFIX_TRANSLATE}ja", translate.subItems[1].subKey)
        assertEquals(55_000_000L, translate.subItems[1].bytes)

        // 4. 离线语音子项汇总正确（精准 136 MB > 流式 130 MB）
        val voice = summary.categories.first { it.category == StorageCategory.OFFLINE_VOICE }
        assertEquals(266_000_000L, voice.bytes)
        assertEquals(StorageClassifier.SUB_VOICE_PRECISE, voice.subItems[0].subKey)
        assertEquals(StorageClassifier.SUB_VOICE_STREAMING, voice.subItems[1].subKey)
    }

    @Test
    fun extractTranslateLangAndFormatBytes() {
        assertEquals("zh", StorageClassifier.extractTranslateLang("zh-en"))
        assertEquals("zh", StorageClassifier.extractTranslateLang("en-zh"))
        assertEquals("zh-TW", StorageClassifier.extractTranslateLang("zh-TW-en"))
        assertEquals("zh-TW", StorageClassifier.extractTranslateLang("en-zh-TW"))
        assertNull(StorageClassifier.extractTranslateLang("zh-en.del12345"))
        assertNull(StorageClassifier.extractTranslateLang("unknown"))

        assertEquals("0 B", StorageClassifier.formatBytes(0L))
        assertEquals("512 B", StorageClassifier.formatBytes(512L))
        assertEquals("2 KB", StorageClassifier.formatBytes(2048L))
        assertEquals("1.5 MB", StorageClassifier.formatBytes(1572864L))
        assertEquals("402 MB", StorageClassifier.formatBytes(402L * 1024 * 1024))
        assertEquals("1.25 GB", StorageClassifier.formatBytes((1.25 * 1024 * 1024 * 1024).toLong()))
    }
}
