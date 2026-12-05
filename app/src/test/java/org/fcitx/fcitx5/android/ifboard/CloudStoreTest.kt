package org.fcitx.fcitx5.android.ifboard

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 与 Windows（CloudStoreTests）、iOS（CloudStoreTests.swift）共用同一组向量 */
class CloudStoreTest {
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private val store = unhex("2b0317e10f5f14ce33792ca01cc96d44737daf07699c8483c9da6bdd68763148")

    @Test
    fun fileIdVector() {
        assertEquals("f1bc8d4b00d64288ff3ba66baa7363a7", CloudStore.fileId(store, "Ifboard/_settings/shared/custom_phrase.txt"))
        assertEquals("f1bc8d4b00d64288ff3ba66baa7363a7", CloudStore.fileId(store, "/Ifboard/_settings/shared/custom_phrase.txt/"))
    }

    @Test
    fun opensContentSealedByNode() {
        val sealed = unhex("070707070707070707070707249f3680df015a7336c5efc5c548d068387b8901a31ee79d7f91fb0e89c82a30133879cd8ced394b25cd6d3879")
        val plain = CloudStore.openContent(store, sealed)!!
        assertEquals("词库 Ifboard userdb\n".repeat(8), plain.toString(Charsets.UTF_8))
        assertEquals("7e67abf89f00a85f817f0a3ff50b68c4a00485a5e5d058e5d47bd9e75a17ad71", CloudStore.sha256Hex(plain))
        sealed[20] = (sealed[20].toInt() xor 1).toByte()
        assertNull(CloudStore.openContent(store, sealed))
    }

    @Test
    fun opensMetaSealedByNode() {
        val m = CloudStore.openMeta(store, "CQkJCQkJCQkJCQkJKZBbGohfjLKpzu6Epe8F/+ZScwC/Px4K08XrnkIC6UUYMgDPNbLT9Ef1g+Y8+ltRzF4vhOmMNIqYw77kn1EcQXcjz1vIXIvyn4DCunm7kAXejOHcQMWkBqY+xz+oW10ZirU=")!!
        assertEquals("Ifboard/PC-X/rime_ice.userdb.txt", (m["p"] as JsonPrimitive).content)
        assertEquals(1700000000000L, (m["m"] as JsonPrimitive).content.toLong())
    }

    @Test
    fun roundTrip() {
        for (plain in listOf(ByteArray(0), "x".toByteArray(), ByteArray(300_000) { (it % 7).toByte() }, java.util.Random(1).let { r -> ByteArray(5000).also(r::nextBytes) })) {
            assertArrayEquals(plain, CloudStore.openContent(store, CloudStore.sealContent(store, plain)))
        }
        val meta = CloudStore.sealMeta(store, "/a/b.txt", "00", 5, "dev", 1)
        assertEquals("a/b.txt", (CloudStore.openMeta(store, meta)!!["p"] as JsonPrimitive).content)
    }
}
