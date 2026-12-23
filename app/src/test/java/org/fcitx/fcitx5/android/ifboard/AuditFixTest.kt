/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 词表清空、并发改动、配对信息等几处修复的单测
 */
package org.fcitx.fcitx5.android.ifboard

import org.fcitx.fcitx5.android.ifboard.clipsync.ClipRelay
import org.fcitx.fcitx5.android.ifboard.clipsync.PairingCode
import org.fcitx.fcitx5.android.ifboard.clipsync.SyncInvite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AuditFixTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Store : SettingsSync.RemoteStore {
        val files = linkedMapOf<String, SettingsSync.RemoteBlob>()
        var beforeGet: (String) -> Unit = {}
        override fun mkcol(path: String) = Unit
        override fun getWithMeta(path: String): SettingsSync.RemoteBlob? {
            beforeGet(path)
            return files[path.trim('/')]
        }
        override fun put(path: String, bytes: ByteArray, contentType: String) {
            files[path.trim('/')] = SettingsSync.RemoteBlob(bytes, System.currentTimeMillis())
        }
        override fun delete(path: String) { files.remove(path.trim('/')) }
        override fun list(path: String) = emptyList<String>()
    }

    private val store = Store()

    private inner class Device(val id: String) {
        val dir: File = tmp.newFolder(id)
        val state = File(tmp.root, "$id.json")
        val file = File(dir, WordLearner.BLOCK_FILE)
        fun sync() = SettingsSync.syncAll(dir, state, store, "Ifb", id, only = IfboardSync.LIGHT_FILES)
        fun words() = WordLearner.readBlocked(dir)
        fun set(vararg w: String) = WordLearner.writeBlocked(dir, w.toSet())
    }

    @Test
    fun clearing_a_word_list_reaches_the_other_device() {
        val a = Device("a")
        val b = Device("b")
        a.set("foo", "bar"); a.sync(); b.sync()
        assertEquals(setOf("foo", "bar"), b.words())
        a.set(); a.sync()
        assertTrue("清空后不能又从云端拿回来", a.words().isEmpty())
        b.sync()
        assertTrue(b.words().isEmpty())
        // 之后再加词，「已清空」那一行要消失
        b.set("new"); b.sync(); a.sync()
        assertEquals(setOf("new"), a.words())
        assertFalse(a.file.readText().contains(WordLearner.CLEARED_MARK))
    }

    @Test
    fun clearing_keeps_words_the_other_device_added_meanwhile() {
        val a = Device("a")
        val b = Device("b")
        a.set("foo"); a.sync(); b.sync()
        b.set("foo", "later"); b.sync()
        a.set(); a.sync(); b.sync()
        assertEquals(setOf("later"), a.words())
        assertEquals(setOf("later"), b.words())
    }

    @Test
    fun a_fresh_install_still_gets_the_cloud_list() {
        val a = Device("a")
        a.set("foo"); a.sync()
        val b = Device("b")
        b.file.writeText(WordLearner.BLOCK_HEADER)
        b.sync(); a.sync()
        assertEquals(setOf("foo"), b.words())
        assertEquals(setOf("foo"), a.words())
    }

    @Test
    fun an_edit_made_while_downloading_is_not_lost() {
        val a = Device("a")
        val b = Device("b")
        a.set("foo"); a.sync(); b.sync()
        b.set("foo", "cloud"); b.sync()
        store.beforeGet = { if (it.endsWith(WordLearner.BLOCK_FILE)) { store.beforeGet = {}; a.set("foo", "typed") } }
        a.sync()
        a.sync()
        assertEquals(setOf("foo", "cloud", "typed"), a.words())
    }

    @Test
    fun a_broken_sync_remembers_what_was_already_done() {
        val a = Device("a")
        a.set("foo")
        File(a.dir, WordLearner.MANUAL_FILE).writeText("${WordLearner.MANUAL_HEADER}hello world\n")
        store.beforeGet = { if (it.endsWith(WordLearner.BLOCK_FILE)) throw IOException("offline") }
        assertTrue(runCatching { a.sync() }.isFailure)
        assertNotNull(SettingsSync.loadState(a.state)["shared/${WordLearner.MANUAL_FILE}"])
    }

    @Test
    fun lines_ifboard_adds_by_itself_are_not_pushed_back() {
        val remote = "patch:\n  menu/page_size: 7\n"
        val local = Bootstrap.addLearn(remote)!!
        val rec = SettingsSync.LocalSyncRecord(SettingsSync.sha256Hex(remote.toByteArray()), 1, 1)
        fun decide(l: String) = SettingsSync.decide("rime_ice.custom.yaml", l.toByteArray(), 9, remote.toByteArray(), 1, rec)
        assertEquals(SettingsSync.Decision.SKIP, decide(local))
        assertEquals(SettingsSync.Decision.UPLOAD, decide(local.replace("7", "9")))
    }

    @Test
    fun learn_and_forget_are_added_once() {
        val once = Bootstrap.addLearn("patch:\n  engine/filters/+: [ lua_filter@*mine ]\n")!!
        assertTrue(once.contains("[ lua_filter@*ifb_learn, lua_filter@*mine ]"))
        assertEquals(1, Regex("ifb_forget").findAll(once).count())
        assertEquals(once, Bootstrap.addLearn(once))
        assertTrue(Bootstrap.addLearn("")!!.startsWith("patch:\n"))
        assertNull(Bootstrap.addLearn("patch: { a: 1 }\n"))
        assertTrue(SettingsSync.isPublicDefault("rime_ice.custom.yaml", Bootstrap.addLearn("")!!.toByteArray()))
    }

    @Test
    fun relay_addresses_are_forgiving() {
        val want = "wss://r.example.workers.dev"
        for (s in listOf("r.example.workers.dev", "Https://r.example.workers.dev/", "wss://r.example.workers.dev",
            " HTTPS://R.example.workers.dev/health ", "https://r.example.workers.dev:443")) assertEquals(s, want, ClipRelay.normalize(s))
        assertEquals("https://r.example.workers.dev", ClipRelay.web(want))
        assertEquals("ws://192.168.1.2:8787", ClipRelay.normalize("http://192.168.1.2:8787"))
        for (s in listOf("http://r.example.com", "ftp://r.example.com", "", "https://")) assertNull(s, ClipRelay.normalize(s))
    }

    @Test
    fun invites_survive_chat_apps() {
        val code = PairingCode.format(ByteArray(15) { it.toByte() })
        val noisy = "\u200B" + code.lowercase().replace('-', '\u2014') + "\uFF20Wss://r.example.workers.dev\uFEFF"
        assertEquals("https://r.example.workers.dev", SyncInvite.parse(noisy)?.relay)
        assertNotNull(PairingCode.parse(code.replace('-', '\uFF0D')))
    }

    @Test
    fun voice_model_is_only_preloaded_when_used_lately() {
        val now = 1_800_000_000_000L
        val w = 20 * 60_000L
        fun recent(last: Long) = org.fcitx.fcitx5.android.ifboard.voice.voiceUsedRecently(last, now, w)
        assertFalse(recent(0))
        assertTrue(recent(now - 60_000))
        assertFalse(recent(now - 24 * 3600_000L))
        // 手机时间被往回调过：当作没用过
        assertFalse(recent(now + 60_000))
    }
}
