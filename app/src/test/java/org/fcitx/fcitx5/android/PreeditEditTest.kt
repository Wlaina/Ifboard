package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.ifboard.Bootstrap
import org.fcitx.fcitx5.android.input.preedit.PreeditEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
