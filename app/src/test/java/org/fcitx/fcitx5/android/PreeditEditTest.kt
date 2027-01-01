package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.ifboard.Bootstrap
import org.fcitx.fcitx5.android.input.preedit.PreeditEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PreeditEditTest {
    @Test
    fun `点在哪个音节里`() {
        val p = "ni hao ma"
        assertEquals(PreeditEdit.Syllable("ni", 0, 2, 5), PreeditEdit.syllableAt(p, 0))
        assertEquals(PreeditEdit.Syllable("ni", 0, 2, 5), PreeditEdit.syllableAt(p, 2))
        assertEquals(PreeditEdit.Syllable("hao", 3, 6, 2), PreeditEdit.syllableAt(p, 4))
        assertEquals(PreeditEdit.Syllable("ma", 7, 9, 0), PreeditEdit.syllableAt(p, 99))
    }

    @Test
    fun `数字和已经选好的字不能改`() {
        assertNull(PreeditEdit.syllableAt("", 0))
        assertNull(PreeditEdit.syllableAt("你hao", 1))
        assertNull(PreeditEdit.syllableAt("934 74", 1))
    }

    @Test
    fun `换音节是先记字母再一次换上`() {
        assertEquals(
            listOf(0x0F020000 + 'g'.code, 0x0F020000 + 'a'.code, 0x0F030003),
            PreeditEdit.replaceAt(3, "ga").map { it.sym }
        )
        assertEquals(0x0F040002, PreeditEdit.replaceTail(2, "ni").last().sym)
        assertEquals(
            "bu'gao|ni".map { 0x0F020000 + it.code } + 0x0F060005,
            PreeditEdit.pinTail(5, "bu'gao", "ni").map { it.sym }
        )
        assertEquals(
            "bu|bu".map { 0x0F020000 + it.code } + 0x0F050000,
            PreeditEdit.pinAt(0, "bu", "bu").map { it.sym }
        )
    }

    @Test
    fun `识别拼音编辑扩展键值`() {
        assertTrue(PreeditEdit.isEditOp(PreeditEdit.caret(2)))
        assertTrue(PreeditEdit.isEditOp(PreeditEdit.caretToEnd()))
        assertTrue(PreeditEdit.replaceAt(3, "ga").all(PreeditEdit::isEditOp))
        assertTrue(PreeditEdit.replaceTail(2, "ni").all(PreeditEdit::isEditOp))
        assertTrue(PreeditEdit.pinAt(0, "bu", "bu").all(PreeditEdit::isEditOp))
        assertTrue(PreeditEdit.pinTail(2, "bu", "ni").all(PreeditEdit::isEditOp))
        assertFalse(PreeditEdit.isEditOp(KeySym(FcitxKeyMapping.FcitxKey_space)))
        assertFalse(PreeditEdit.isEditOp(KeySym(FcitxKeyMapping.FcitxKey_BackSpace)))
        assertFalse(PreeditEdit.isEditOp(KeySym(FcitxKeyMapping.FcitxKey_Left)))
        assertFalse(PreeditEdit.isEditOp(KeySym('a'.code)))
    }

    @Test
    fun `引擎里的拼音显示位置搬到设置`() {
        val f = File.createTempFile("rime", ".conf")
        var on = 0
        f.writeText("PreeditMode=\"Composing text\"\nInputState=All\n")
        Bootstrap.moveEnginePreedit(f) { on++ }
        assertEquals("PreeditMode=\"Do not show\"\nInputState=All\n", f.readText())
        Bootstrap.moveEnginePreedit(f) { on++ }
        f.writeText("# PreeditMode=\"Do not show\"\n")
        Bootstrap.moveEnginePreedit(f) { on++ }
        f.writeText("PreeditMode=\"Commit preview\"\n")
        Bootstrap.moveEnginePreedit(f) { on++ }
        assertEquals("PreeditMode=\"Commit preview\"\n", f.readText())
        assertEquals(1, on)
        f.delete()
    }
}
