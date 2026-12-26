/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.data

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.FcitxApplication
import timber.log.Timber

class RecentlyUsed private constructor(val type: String, var limit: Int) {

    companion object {
        // for backwords compatibility only
        const val DIR_NAME = "recently_used"
        const val PREFERENCE_NAME = "picker_recently_used"

        /** 表情面板的「最近使用」键名（= PickerWindow.Key.Emoji.name） */
        const val EMOJI = "Emoji"

        private val instances = HashMap<String, RecentlyUsed>()

        /**
         * 同一类型只保留一个实例：表情面板和候选栏（点了联想出来的 emoji）写的是同一份「最近使用」，
         * 否则各自内存里的列表互相覆盖。
         */
        @Synchronized
        fun of(type: String, limit: Int): RecentlyUsed {
            val existing = instances[type]
            if (existing != null) {
                // 面板给出的容量为准（0 表示调用方不关心容量，比如候选栏）
                if (limit > 0 && limit != existing.limit) {
                    existing.limit = limit
                    if (existing.trim()) existing.save()
                }
                return existing
            }
            return RecentlyUsed(type, limit).also { instances[type] = it }
        }

        /** 候选栏选中的文字如果是 emoji，记进表情面板的「最近使用」 */
        fun recordEmojiCandidate(text: String) {
            if (!EmojiText.isEmoji(text)) return
            of(EMOJI, 0).insert(text)
        }
    }

    private val sharedPreferences = FcitxApplication.getInstance().directBootAwareContext
        .getSharedPreferences(PREFERENCE_NAME, Context.MODE_PRIVATE)

    private val map = LinkedHashMap<String, Boolean>(limit).apply {
        (migrate() ?: load()).forEach { put(it, true) }
    }

    val items: List<String> get() = map.keys.reversed()

    private fun load(): List<String> {
        val rawValue = sharedPreferences.getString(type, "") ?: ""
        if (rawValue.isEmpty()) {
            return emptyList()
        }
        return try {
            Json.decodeFromString<List<String>>(rawValue)
        } catch (_: Exception) {
            sharedPreferences.edit {
                remove(type)
            }
            emptyList()
        }
    }

    @Synchronized
    private fun save() {
        sharedPreferences.edit {
            putString(type, Json.encodeToString<List<String>>(map.keys.toList()))
        }
    }

    @Synchronized
    fun insert(item: String) {
        if (org.fcitx.fcitx5.android.ifboard.PrivateMode.active) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            map.putLast(item, true)
        } else {
            // LinkedHashMap's encounter order is not affected when `put` an existing key
            if (map.containsKey(item)) {
                map.remove(item)
            }
            map.put(item, true)
        }
        trim()
        save()
    }

    /** 只保留最近 limit 个（最早用过的先丢）；返回是否删掉了东西 */
    private fun trim(): Boolean {
        if (limit <= 0 || map.size <= limit) return false
        val it = map.keys.iterator()
        var extra = map.size - limit
        while (extra > 0 && it.hasNext()) {
            it.next()
            it.remove()
            extra--
        }
        return true
    }

    fun migrate(): List<String>? {
        val dir = FcitxApplication.getInstance().directBootAwareContext.filesDir.resolve(DIR_NAME)
        val file = dir.resolve(type)
        if (file.exists()) {
            try {
                val lines = file.readLines()
                // save to sharedPreferences before deleting old file
                sharedPreferences.edit {
                    putString(type, Json.encodeToString<List<String>>(lines))
                }
                file.delete()
                if (dir.list()?.isEmpty() == true) {
                    dir.delete()
                }
                return lines
            } catch (e: Exception) {
                Timber.w("Failed to migrate RecentlyUsed(type=$type)")
                Timber.w(e)
                return null
            }
        }
        return null
    }
}