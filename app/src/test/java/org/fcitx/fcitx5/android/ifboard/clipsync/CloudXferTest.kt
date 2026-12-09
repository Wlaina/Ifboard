package org.fcitx.fcitx5.android.ifboard.clipsync

import org.fcitx.fcitx5.android.ifboard.CloudStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 云中转传文件格式向量（由 Node 生成）；Windows、iOS 用同一组向量 */
class CloudXferTest {
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private val store = unhex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
    private val xid = "00112233445566778899aabbccddeeff"

    @Test
    fun opensChunksSealedByNode() {
        val c0 = unhex("a0a1a2a3a4a5a6a7a8a9aaabaf7e1e4224b9669f0109e8a6635ab4ac11c22a76f7c5620ff47b48ed5f9b3270c4f8a90a917eded4d1df1d1610a4")
        assertEquals("Ifboard cloud transfer chunk 0", CloudStore.open(store, CloudXfer.chunkAad(xid, 0), c0)!!.toString(Charsets.UTF_8))
        assertNull("块号算进 AAD：换位置必须解不开", CloudStore.open(store, CloudXfer.chunkAad(xid, 1), c0))
        assertArrayEquals(ByteArray(0), CloudStore.open(store, CloudXfer.chunkAad(xid, 1), unhex("b0b1b2b3b4b5b6b7b8b9babb5274c77d77b04483c94653f32ed1b74d")))
    }

    @Test
    fun opensManifestSealedByNode() {
        val m = CloudXfer.openManifest(store, unhex("c0c1c2c3c4c5c6c7c8c9cacb7b6a51454d49ba7ce0b09980088ed8667d42d10d0fd12b8e1ff67d3c004a478e85aff6c610b92660ac29317c9fa247a5af0bbe17b7ef9a3b6290a5384d7215697558a911cbb515d607b7222fc47b3df52d278895e43414bd9b4dd125d07821f3a2b546c6723af8c93369a76c3cea2fafed64b64547d3d2872b48354c9a0f8220581533766de62bfb491757035d2fcc0f97411886e465a74a20ce335f4730d8c509269f1f11d48109ce65023d08c7c8c775b62f5eace672bec0e525827c7d07869ccb46976d9e9e9a7141867dab1d3eabb7fbb4f50e686e53677dcc1709822cb4141618c823ef16f827dd2d32e609be5385d7f42e11f7c99ac4e2511563496bbf6cc4249c46706e00cec82178363dad5d2ece6de5"))!!
        assertEquals(xid, m.xid)
        assertEquals("测试.txt", m.name)
        assertEquals(30L, m.size)
        assertEquals("9108ce6f421b46a463a2b5cd89f733202a88ce004e6ca854e189ebd107e88217", m.sha)
        assertEquals(2, m.chunks)
        assertEquals("ad0011223344", m.from)
        assertEquals("小米 14", m.fromName)
        assertEquals(listOf("pc01"), m.to)
        assertEquals(1796800000000L, m.ts)
    }

    @Test
    fun manifestRoundTripAndChunkCount() {
        val m = CloudXfer.Manifest(xid, "a b.zip", 5, "ab", "application/zip", 1, "me", "我", listOf("x", "y"), 7)
        assertEquals(m, CloudXfer.openManifest(store, CloudXfer.sealManifest(store, m)))
        assertEquals(1, CloudXfer.chunkCount(0))
        assertEquals(1, CloudXfer.chunkCount(CloudXfer.CHUNK.toLong()))
        assertEquals(2, CloudXfer.chunkCount(CloudXfer.CHUNK.toLong() + 1))
        assertEquals(25, CloudXfer.chunkCount(CloudXfer.MAX_FILE))
    }
}
