package org.fcitx.fcitx5.android.data.prefs

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class ManagedPreferenceCacheTest {

    private enum class SampleMode { A, B }

    private class FakeSharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()
        var readCount = 0

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? {
            readCount++
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as String?
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            readCount++
            if (key == null || !data.containsKey(key)) return defValues
            return data[key] as MutableSet<String>?
        }

        override fun getInt(key: String?, defValue: Int): Int {
            readCount++
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as Int
        }

        override fun getLong(key: String?, defValue: Long): Long {
            readCount++
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as Long
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            readCount++
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as Float
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            readCount++
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as Boolean
        }

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearFlag = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = REMOVED }
            override fun clear() = apply { clearFlag = true }

            override fun commit(): Boolean {
                applyChanges()
                return true
            }

            override fun apply() {
                applyChanges()
            }

            private fun applyChanges() {
                val changedKeys = mutableListOf<String>()
                if (clearFlag) {
                    data.clear()
                }
                for ((k, v) in pending) {
                    if (v === REMOVED) {
                        if (data.remove(k) != null) changedKeys.add(k)
                    } else if (data[k] != v) {
                        data[k] = v
                        changedKeys.add(k)
                    }
                }
                val snapshot = listeners.toList()
                if (clearFlag) {
                    snapshot.forEach { it.onSharedPreferenceChanged(this@FakeSharedPreferences, null) }
                }
                for (k in changedKeys) {
                    snapshot.forEach { it.onSharedPreferenceChanged(this@FakeSharedPreferences, k) }
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            if (listener != null) listeners.add(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            if (listener != null) listeners.remove(listener)
        }

        companion object {
            private val REMOVED = Any()
        }
    }

    private class TestProvider(sp: SharedPreferences, codec: ManagedPreference.StringLikeCodec<SampleMode>) :
        ManagedPreferenceInternal(sp) {
        val flag = bool("flag", false)
        val count = int("count", 10)
        val ratio = float("ratio", 1.5f)
        val label = string("label", "init")
        val mode = stringLike("mode", codec, SampleMode.A)
    }

    @Test
    fun `cached reads hit memory and stay consistent across setValue, external edit, remove and clear`() {
        val sp = FakeSharedPreferences()
        var decodeCalls = 0
        val codec = object : ManagedPreference.StringLikeCodec<SampleMode> {
            override fun decode(raw: String): SampleMode = SampleMode.valueOf(raw).also { decodeCalls++ }
        }
        val provider = TestProvider(sp, codec)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null) provider.invalidateAllCaches() else provider.fireChange(key)
        }
        sp.registerOnSharedPreferenceChangeListener(listener)

        // Repeated reads hit in-memory cache
        assertEquals(false, provider.flag.getValue())
        assertEquals(false, provider.flag.getValue())
        assertEquals(1, sp.readCount)

        // Direct setValue updates cache immediately
        provider.flag.setValue(true)
        assertEquals(true, provider.flag.getValue())
        assertEquals(true, provider.flag.getValue())
        // setValue updated SharedPreferences + listener invalidated once -> 1 reload on next read, then cached
        val readsAfterSet = sp.readCount
        assertEquals(true, provider.flag.getValue())
        assertEquals(readsAfterSet, sp.readCount)

        // PStringLike caches decoded enum
        sp.edit().putString("mode", "B").apply()
        assertEquals(SampleMode.B, provider.mode.getValue())
        assertEquals(SampleMode.B, provider.mode.getValue())
        assertEquals(1, decodeCalls)

        // Provider-level OnChangeListener sees fresh value (cache invalidated BEFORE provider listeners)
        var observedInProviderListener: Int? = null
        val providerListener = ManagedPreferenceProvider.OnChangeListener { key ->
            if (key == "count") observedInProviderListener = provider.count.getValue()
        }
        provider.registerOnChangeListener(providerListener)
        assertEquals(10, provider.count.getValue())
        sp.edit().putInt("count", 42).apply()
        assertEquals(42, observedInProviderListener)
        assertEquals(42, provider.count.getValue())

        // Removing key invalidates cache and falls back to default
        sp.edit().remove("count").apply()
        assertEquals(10, provider.count.getValue())

        // Clearing SharedPreferences (key == null) invalidates all cached entries
        provider.label.setValue("custom")
        provider.ratio.setValue(3.25f)
        assertEquals("custom", provider.label.getValue())
        assertEquals(3.25f, provider.ratio.getValue(), 0.0001f)
        sp.edit().clear().apply()
        assertEquals("init", provider.label.getValue())
        assertEquals(1.5f, provider.ratio.getValue(), 0.0001f)
        assertEquals(false, provider.flag.getValue())
        assertEquals(SampleMode.A, provider.mode.getValue())
    }
}
