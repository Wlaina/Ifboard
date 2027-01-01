package org.fcitx.fcitx5.android.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsBackupTest {
    private fun xml(vararg items: String) =
        "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n${items.joinToString("\n")}\n</map>".toByteArray()

    private val backup = xml(
        "<string name=\"ifb_sync_method\">webdav</string>",
        "<string name=\"ifb_clip_pair_v3\">OLD-PAIR</string>",
        "<string name=\"note\">一行&amp;两行&#10;中文</string>",
        "<boolean name=\"glide_typing\" value=\"false\" />"
    )

    @Test
    fun exported_settings_carry_no_keys() {
        val s = PrefsBackup.withoutPrivate(backup).decodeToString()
        assertFalse(s.contains("OLD-PAIR"))
        assertTrue(s.contains("webdav"))
        assertTrue(s.contains("glide_typing"))
    }

    @Test
    fun restoring_keeps_this_phones_own_keys() {
        val local = xml(
            "<string name=\"ifb_clip_pair_v3\">MY-PAIR</string>",
            "<string name=\"ifb_sync_method\">lan</string>",
            "<set name=\"other\"><string>x</string></set>"
        )
        val s = PrefsBackup.merge(backup, local).decodeToString()
        assertTrue(s.contains("MY-PAIR"))
        assertFalse(s.contains("OLD-PAIR"))
        // 本机设置过同步：方式、地址和账号整组留本机的，免得和本机的密码、配对对不上
        assertTrue(s.contains(">lan<"))
        assertFalse(s.contains("webdav"))
        assertTrue(s.contains("&amp;") && s.contains("中文"))
    }

    @Test
    fun sync_settings_come_from_the_backup_when_this_phone_has_none() {
        val local = xml(
            "<string name=\"ifb_relay_url\"></string>",
            "<string name=\"ifb_clip_pair_v3\">MY-PAIR</string>"
        )
        assertTrue(PrefsBackup.merge(backup, local).decodeToString().contains("webdav"))
    }

    @Test
    fun sync_settings_are_kept_as_a_whole_group() {
        val from = xml(
            "<string name=\"ifb_sync_method\">webdav</string>",
            "<string name=\"ifb_webdav_user\">someone-else</string>"
        )
        val s = PrefsBackup.merge(from, xml("<string name=\"ifb_relay_url\">https://mine.example</string>")).decodeToString()
        assertTrue(s.contains("mine.example"))
        assertFalse(s.contains("someone-else"))
    }

    @Test
    fun restoring_on_a_fresh_phone_leaves_keys_empty() {
        assertFalse(PrefsBackup.merge(backup, null).decodeToString().contains("ifb_clip_pair_v3"))
    }

    private val oldPhone = xml(
        "<string name=\"ifb_clip_pair_v3\">MY-PAIR</string>",
        "<string name=\"ifb_clip_sync_id\">my-device</string>",
        "<string name=\"ifb_clip_sync_peers\">my-peers</string>",
        "<string name=\"ifb_sync_method\">lan</string>",
        "<string name=\"ifb_webdav_password_enc\">my-webdav</string>",
        "<string name=\"ifb_device_type\">phone</string>"
    )

    @Test
    fun with_the_password_pairing_and_sync_come_from_the_backup() {
        val s = PrefsBackup.merge(backup, oldPhone, mapOf("ifb_clip_pair_v3" to "NEW<&PAIR", "ifb_od_refresh" to "T")).decodeToString()
        assertTrue(s.contains("NEW&lt;&amp;PAIR") && s.contains("ifb_od_refresh") && s.contains("webdav"))
        // 设备号留自己的，不然两台会被当成一台；旧配对剩下的一样都不留
        assertTrue(s.contains("my-device") && s.contains(">phone<"))
        for (old in listOf("MY-PAIR", "OLD-PAIR", "my-peers", ">lan<", "my-webdav")) assertFalse(old, s.contains(old))
    }

    @Test
    fun api_keys_are_added_without_touching_the_others() {
        val s = PrefsBackup.withStrings(xml("<string name=\"a\">1</string>", "<string name=\"b\">2</string>"), mapOf("b" to "3", "c" to "4")).decodeToString()
        assertTrue(s.contains(">1<") && s.contains(">3<") && s.contains(">4<"))
        assertFalse(s.contains(">2<"))
        assertTrue(PrefsBackup.withStrings(null, emptyMap()).decodeToString().contains("map"))
    }

    @Test
    fun undo_drops_the_sync_method_that_came_with_the_backup() {
        // 恢复以后本机的设置里有了备份带来的同步方式；换回去的那份里没有
        val before = xml("<string name=\"ifb_device_type\">phone</string>")
        val now = PrefsBackup.merge(backup, xml("<string name=\"ifb_clip_pair_v3\">MY-PAIR</string>"))
        assertFalse(PrefsBackup.hasSync(before))
        assertTrue(PrefsBackup.hasSync(now))
        assertTrue(PrefsBackup.merge(before, now).decodeToString().contains("webdav"))
        val undone = PrefsBackup.merge(before, now, dropSync = true).decodeToString()
        assertFalse(undone.contains("webdav"))
        assertTrue(undone.contains("MY-PAIR"))
    }

    @Test
    fun imported_dict_switches_and_signature_are_never_exported() {
        val raw = xml(
            "<boolean name=\"ifb_backup_imported_dicts\" value=\"true\" />",
            "<boolean name=\"ifb_sync_imported_dicts\" value=\"true\" />",
            "<string name=\"ifb_user_dicts_signature\">3|secret_medical:1234:5678:0</string>",
            "<boolean name=\"glide_typing\" value=\"true\" />"
        )
        val exported = PrefsBackup.withoutPrivate(raw).decodeToString()
        assertFalse(exported.contains("ifb_backup_imported_dicts"))
        assertFalse(exported.contains("ifb_sync_imported_dicts"))
        assertFalse(exported.contains("ifb_user_dicts_signature"))
        assertFalse(exported.contains("secret_medical"))
        assertTrue(exported.contains("glide_typing"))
    }

    @Test
    fun imported_dict_switches_are_never_overwritten_on_plain_or_secret_restore_or_undo() {
        val maliciousBackup = xml(
            "<boolean name=\"ifb_backup_imported_dicts\" value=\"true\" />",
            "<boolean name=\"ifb_sync_imported_dicts\" value=\"true\" />",
            "<string name=\"ifb_user_dicts_signature\">3|other_phone:99:100:0</string>",
            "<string name=\"ifb_sync_method\">webdav</string>",
            "<boolean name=\"glide_typing\" value=\"false\" />"
        )
        val local = xml(
            "<boolean name=\"ifb_backup_imported_dicts\" value=\"false\" />",
            "<boolean name=\"ifb_sync_imported_dicts\" value=\"false\" />",
            "<string name=\"ifb_user_dicts_signature\">3|my_dict:10:20:0</string>",
            "<string name=\"ifb_clip_sync_id\">dev-1</string>"
        )

        val plainMerged = PrefsBackup.merge(maliciousBackup, local).decodeToString()
        assertTrue(plainMerged.contains("name=\"ifb_backup_imported_dicts\" value=\"false\""))
        assertTrue(plainMerged.contains("name=\"ifb_sync_imported_dicts\" value=\"false\""))
        assertTrue(plainMerged.contains("3|my_dict:10:20:0"))
        assertFalse(plainMerged.contains("other_phone"))
        assertFalse(plainMerged.contains("name=\"ifb_backup_imported_dicts\" value=\"true\""))
        assertFalse(plainMerged.contains("name=\"ifb_sync_imported_dicts\" value=\"true\""))

        val secretMerged = PrefsBackup.merge(
            maliciousBackup,
            local,
            sync = mapOf("ifb_clip_pair_v3" to "NEW-PAIR")
        ).decodeToString()
        assertTrue(secretMerged.contains("name=\"ifb_backup_imported_dicts\" value=\"false\""))
        assertTrue(secretMerged.contains("name=\"ifb_sync_imported_dicts\" value=\"false\""))
        assertTrue(secretMerged.contains("3|my_dict:10:20:0"))
        assertTrue(secretMerged.contains("NEW-PAIR"))
        assertFalse(secretMerged.contains("other_phone"))
        assertFalse(secretMerged.contains("name=\"ifb_backup_imported_dicts\" value=\"true\""))
        assertFalse(secretMerged.contains("name=\"ifb_sync_imported_dicts\" value=\"true\""))

        val undoMerged = PrefsBackup.merge(maliciousBackup, local, dropSync = true).decodeToString()
        assertTrue(undoMerged.contains("name=\"ifb_backup_imported_dicts\" value=\"false\""))
        assertTrue(undoMerged.contains("name=\"ifb_sync_imported_dicts\" value=\"false\""))
        assertFalse(undoMerged.contains("other_phone"))
    }

    @Test
    fun fresh_phone_restore_does_not_enable_imported_dict_switches_from_backup() {
        val maliciousBackup = xml(
            "<boolean name=\"ifb_backup_imported_dicts\" value=\"true\" />",
            "<boolean name=\"ifb_sync_imported_dicts\" value=\"true\" />",
            "<string name=\"ifb_user_dicts_signature\">3|leaked:1:2:0</string>"
        )
        val merged = PrefsBackup.merge(maliciousBackup, null).decodeToString()
        assertFalse(merged.contains("ifb_backup_imported_dicts"))
        assertFalse(merged.contains("ifb_sync_imported_dicts"))
        assertFalse(merged.contains("ifb_user_dicts_signature"))
    }

    @Test
    fun xml_doctype_and_xxe_payloads_are_rejected() {
        val xxe = """
            <?xml version='1.0' encoding='utf-8'?>
            <!DOCTYPE map [ <!ENTITY secret SYSTEM "file:///etc/passwd"> ]>
            <map><string name="a">&secret;</string></map>
        """.trimIndent().toByteArray()
        assertThrows(SecurityException::class.java) { PrefsBackup.withoutPrivate(xxe) }
        assertThrows(SecurityException::class.java) { PrefsBackup.merge(xxe, null) }
        assertThrows(SecurityException::class.java) { PrefsBackup.hasSync(xxe) }
    }

    @Test
    fun invalid_root_element_and_oversized_xml_are_rejected() {
        val wrongRoot = "<?xml version='1.0' encoding='utf-8'?><evil><string name=\"a\">1</string></evil>".toByteArray()
        assertThrows(IllegalArgumentException::class.java) { PrefsBackup.withoutPrivate(wrongRoot) }

        val oversized = ByteArray(ImportedDictBackup.MAX_PREFS_XML_BYTES + 1) { ' '.code.toByte() }
        assertThrows(SecurityException::class.java) { PrefsBackup.withoutPrivate(oversized) }
    }
}
