/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.ifboard.clipsync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec

/** 期望值全部由 Windows 端 IfboardWin.Services.ClipSyncCrypto.cs 生成：两端必须逐字节一致 */
class ClipSyncCryptoTest {

    private val secret = ByteArray(15) { (it * 17 + 3).toByte() }
    private val keys = ClipSyncKeys.fromSecret(secret)

    private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun pairingCodeMatchesWindows() {
        val code = PairingCode.format(secret)
        assertEquals("0CA2-ADJ7-B1MQ-N2WW-NPZC-ZR7H", code)
        // 大小写、横线、空格、O/0 混用都能识别
        assertArrayEquals(secret, PairingCode.parse(code))
        assertArrayEquals(secret, PairingCode.parse(" 0ca2adj7 b1mqn2ww npzczr7h "))
        assertArrayEquals(secret, PairingCode.parse("OCA2-ADJ7-B1MQ-N2WW-NPZC-ZR7H"))
        assertNull(PairingCode.parse("0CA2-ADJ7-B1MQ-N2WW-NPZC"))
        assertNull(PairingCode.parse("0CA2-ADJ7-B1MQ-N2WW-NPZC-ZR7U"))
        // 随机生成的码也能往返
        repeat(50) {
            val s = PairingCode.generate()
            assertArrayEquals(s, PairingCode.parse(PairingCode.format(s)))
        }
    }

    @Test
    fun keysMatchWindows() {
        assertEquals("19980869ED74495FF209492E28400B29E40687836C6B9492957CB3AB29DFBBFB", hex(keys.enc))
        assertEquals("C9C57A9342236E4A8DDCACDF9EEF35D9C5ACAF5F78B8C7FC33EF6E870BE450F3", hex(keys.disc))
        assertEquals("04FB9F1857E575853BAE6D94FF04756BEEC2FE7EE8558FCE2AEADE7D683E539E", hex(keys.auth))
        assertEquals("24ae4794", keys.fingerprint)
        assertEquals("57ce4094e169bdf37441538c8f2c4374a930478cf9491f942365a6ee3a647ccb", keys.room)
        assertEquals("2B0317E10F5F14CE33792CA01CC96D44737DAF07699C8483C9DA6BDD68763148", hex(keys.store))
        assertEquals("9e993e188e56ae66c1a0369770f626fa47eca3ed0125d21e65efe2e7bb02ac13", keys.token)
        assertEquals("f1bc8d4b00d64288ff3ba66baa7363a7",
            org.fcitx.fcitx5.android.ifboard.CloudStore.fileId(keys.store, "Ifboard/_settings/shared/custom_phrase.txt"))
    }

    @Test
    fun handshakeMatchesWindows() {
        val a = ByteArray(ClipHandshake.A_LEN) { it.toByte() }
        val b = ByteArray(ClipHandshake.B_LEN) { (255 - it).toByte() }
        val z = ByteArray(32) { 0x11 }
        assertEquals(
            "636F2A469B298BD7D14DEE41596ADA475BDD0D5D378527B15A035F8F38F8BEA0",
            hex(ClipHandshake.macC(keys.auth, a, b.copyOf(85)))
        )
        assertEquals("2D7371C4286E545E4A1BBCFF545B12905B46CD4273DA12D221177B846CE82E08", hex(ClipHandshake.macS(keys.auth, a, b)))
        val (c2s, s2c) = ClipHandshake.sessionKeys(keys.auth, z, a, b)
        assertEquals("10EE877495DE2675CCFE4E93CC34123F50E733EE35D554D2CEB8DEDA03E06CD7", hex(c2s))
        assertEquals("1B755C348D971631F2E2C2957090DEFFC9374306139AA9324BE1343780F96727", hex(s2c))

        val ch = SecureChannel(c2s, s2c)
        assertEquals("C365DB63D0F7EB9E7D5F6C79395E16952D1557A808", hex(ch.seal("hello".toByteArray())))
        assertEquals("E7ACFBD7248AA23D7BD37D4C3694BDE64388BEE099", hex(ch.seal("world".toByteArray())))
        // 电脑那一侧（收发钥匙对调）按顺序能解开
        val pc = SecureChannel(s2c, c2s)
        assertEquals("hello", String(pc.open(unhex("C365DB63D0F7EB9E7D5F6C79395E16952D1557A808"))!!))
        assertEquals("world", String(pc.open(unhex("E7ACFBD7248AA23D7BD37D4C3694BDE64388BEE099"))!!))
    }

    @Test
    fun ecdhMatchesWindows() {
        val q1 = unhex("047630F47D3969DF8F8C2081829ED69C71CC9BEB4FCAE38A142655A8E9F307987060A06060ECD0EEBF4DDAF3AEEB3E555062A558EBCCA906DD2760D839932A1867")
        val q2 = unhex("04F5187FA9E7D602031B668D5AC675F23F57D9BBE70E9E53B428AF87E7FB6520C9A41E223DCFCA5F785B059520DE7D5C08F242E043DC76E5893ADF545B4E15D28D")
        val d1 = BigInteger(1, unhex("6F2EC9441E27825A6E3CDC02C3A2E20EC2CB27C54CF602316F8D3D1DBA80A914"))
        val params = (ClipHandshake.newKeyPair().public as ECPublicKey).params
        val kf = KeyFactory.getInstance("EC")
        val pub1 = kf.generatePublic(
            ECPublicKeySpec(ECPoint(BigInteger(1, q1.copyOfRange(1, 33)), BigInteger(1, q1.copyOfRange(33, 65))), params)
        )
        val kp1 = KeyPair(pub1, kf.generatePrivate(ECPrivateKeySpec(d1, params)))
        assertArrayEquals(q1, ClipHandshake.encodePub(kp1))
        assertEquals("58DBEF74D3CD2335A24EF7B2BF9ED84F21C9D755104B15F9A9F201B31861560D", hex(ClipHandshake.agree(kp1, q2)))
    }

    @Test
    fun channelRejectsReplayReorderAndTamper() {
        val k1 = ByteArray(32) { 1 }
        val k2 = ByteArray(32) { 2 }
        val phone = SecureChannel(k1, k2)
        val pc = SecureChannel(k2, k1)
        val f0 = phone.seal("a".toByteArray())
        val f1 = phone.seal("b".toByteArray())
        assertNull(pc.open(f1)) // 乱序
        assertNotNull(pc.open(f0))
        assertNull(pc.open(f0)) // 重放
        val bad = f1.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNull(pc.open(bad)) // 篡改
        assertNotNull(pc.open(f1))
        // 反方向用另一把钥匙：自己发的帧不能被反射回来当成对方的
        assertNull(SecureChannel(k1, k1).open(SecureChannel(k2, k1).seal("x".toByteArray())))
    }

    @Test
    fun cloudSealRoundTripAndTamper() {
        val body = ByteArray(5000) { (it % 251).toByte() }
        val msg = ClipMessage.of("clip", "id" to "x", "ts" to 42L, body = body)
        val sealed = ClipSyncCrypto.seal(keys.enc, msg.encode())
        val back = ClipMessage.decode(ClipSyncCrypto.open(keys.enc, sealed)!!)!!
        assertEquals(42L, back.long("ts"))
        assertArrayEquals(body, back.body)
        sealed[sealed.size / 2] = (sealed[sealed.size / 2].toInt() xor 1).toByte()
        assertNull(ClipSyncCrypto.open(keys.enc, sealed))
        val other = ClipSyncKeys.fromSecret(PairingCode.generate())
        assertNull(ClipSyncCrypto.open(other.enc, ClipSyncCrypto.seal(keys.enc, msg.encode())))
    }
}
