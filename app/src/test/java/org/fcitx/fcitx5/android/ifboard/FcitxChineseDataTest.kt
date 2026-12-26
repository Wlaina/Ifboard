/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FcitxChineseDataTest {
    @Test
    fun findsUsersOfBundledPinyin() {
        fun profile(vararg names: String) = names.joinToString("\n") { "[Groups/0/Items/0]\nName=$it\nLayout=\n" }
        assertTrue(FcitxChineseData.uses(profile("rime", "wbx")))
        assertTrue(FcitxChineseData.uses(profile("pinyin")))
        assertFalse(FcitxChineseData.uses(profile("rime", "keyboard-us", "anthy")))
        assertFalse(FcitxChineseData.uses("[Groups/0]\nName=Default\nDefaultIM=pinyin\n"))
        assertFalse(FcitxChineseData.uses(""))
    }

    @Test
    fun storageKnowsTheFiles() {
        fun c(path: String) = StorageClassifier.classify(StorageRoot.EXTERNAL_FILES, path)
        assertEquals(StorageClassifier.SUB_FCITX_CHINESE, c("data/libime/zh_CN.lm").subKey)
        assertEquals(StorageClassifier.SUB_FCITX_CHINESE, c("data/table/wbx.main.dict").subKey)
        // 下到一半的可以清，自己导入的码表不能混进来
        assertTrue(c("data/table/wbx.main.dict.part").isTempCache)
        assertEquals(StorageClassifier.SUB_TABLE_IM, c("data/table/my.main.dict").subKey)
    }
}
