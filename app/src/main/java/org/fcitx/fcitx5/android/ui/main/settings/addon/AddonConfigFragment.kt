/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.addon

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.ui.main.settings.FcitxPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute

class AddonConfigFragment : FcitxPreferenceFragment() {
    private val args by lazyRoute<SettingsRoute.AddonConfig>()

    override fun getPageTitle(): String = args.name

    override suspend fun obtainConfig(fcitx: FcitxAPI): RawConfig {
        val addon = args.uniqueName
        val raw = fcitx.getAddonConfig(addon)
        if (addon == "table") {
            // append android specific "Manage Table Input Methods" to config of table addon
            raw.findByName("desc")?.findByName("TableGlobalConfig")?.let {
                it.subItems = (it.subItems ?: emptyArray()) + RawConfig(
                    "AndroidTable", subItems = arrayOf(
                        RawConfig("Type", "External"),
                        RawConfig("Description", getString(R.string.manage_table_im))
                    )
                )
            }
        }
        // 拼音写在哪儿由「候选与标点」里的「拼音显示在光标处」管，这里再放一个会互相打架；选了「上屏预览」的还能改回来
        if (addon == "rime" && raw.findByName("cfg")?.findByName("PreeditMode")?.value != "Commit preview") {
            raw.findByName("desc")?.subItems?.forEach { group ->
                group.subItems = group.subItems?.filterNot { it.name == "PreeditMode" || it.name == "PreeditCursorPositionAtBeginning" }?.toTypedArray()
            }
        }
        return raw
    }

    override suspend fun saveConfig(fcitx: FcitxAPI, newConfig: RawConfig) {
        fcitx.setAddonConfig(args.uniqueName, newConfig)
    }
}
