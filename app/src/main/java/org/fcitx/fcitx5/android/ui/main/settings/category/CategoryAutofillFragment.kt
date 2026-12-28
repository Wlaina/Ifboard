/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「密码与自动填充」分类页（系统内嵌自动填充 + WebDAV KeePass 密码库）
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.vault.VaultRepository
import org.fcitx.fcitx5.android.ifboard.vault.VaultSettings
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.R

class CategoryAutofillFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryAutofill>()

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("自动填充") {
            addManaged(kb, "inline_suggestions", "ifb_inline_suggestions_compact", "ifb_inline_suggestions_place")
        }
        screen.addSection("密码框") {
            addManaged(kb, "toolbar_num_row_on_password")
        }

        buildVaultSection(screen)
    }

    private fun buildVaultSection(screen: PreferenceScreen) {
        val ctx = requireContext()
        val sp = VaultSettings.prefs(ctx)

        val cat = PreferenceCategory(ctx)
        cat.title = ctx.getString(R.string.ifb_vault_settings_category)
        cat.isIconSpaceReserved = false
        screen.addPreference(cat)

        fun stringPref(key: String, title: String, hint: String) {
            cat.addPreference(EditTextPreference(ctx).apply {
                this.key = "vault_pref_$key"
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = true
                this.title = title
                dialogTitle = title
                val cur = sp.getString(key, "").orEmpty()
                text = cur
                summary = cur.ifBlank { hint }
                setOnPreferenceChangeListener { _, newValue ->
                    val v = newValue.toString().trim()
                    sp.edit().putString(key, v).apply()
                    text = v
                    summary = v.ifBlank { hint }
                    VaultSettings.clearSessionCacheMeta(ctx)
                    true
                }
            })
        }

        cat.addPreference(SwitchPreferenceCompat(ctx).apply {
            key = "vault_pref_switch_enabled"
            isPersistent = false
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_enable_title)
            summary = ctx.getString(R.string.ifb_vault_pref_enable_summary)
            isChecked = sp.getBoolean(VaultSettings.KEY_ENABLED, false)
            setOnPreferenceChangeListener { _, newValue ->
                val v = newValue as Boolean
                sp.edit().putBoolean(VaultSettings.KEY_ENABLED, v).apply()
                if (!v) VaultRepository.lock()
                true
            }
        })

        stringPref(VaultSettings.KEY_URL, ctx.getString(R.string.ifb_vault_pref_url_title), ctx.getString(R.string.ifb_vault_pref_url_hint))
        stringPref(VaultSettings.KEY_USER, ctx.getString(R.string.ifb_vault_pref_user_title), ctx.getString(R.string.ifb_vault_pref_user_hint))
        stringPref(VaultSettings.KEY_PATH, ctx.getString(R.string.ifb_vault_pref_path_title), ctx.getString(R.string.ifb_vault_pref_path_hint))

        cat.addPreference(Preference(ctx).apply {
            key = "vault_pref_password"
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_pass_title)
            summary = if (VaultSettings.webdavPassword(ctx).isNotBlank()) ctx.getString(R.string.ifb_vault_pref_pass_set) else ctx.getString(R.string.ifb_vault_pref_pass_unset)
            setOnPreferenceClickListener {
                showVaultPasswordDialog { text ->
                    VaultSettings.passwordDataStore(ctx).putString("password", text)
                    this.summary = if (text.isNotBlank()) ctx.getString(R.string.ifb_vault_pref_pass_set) else ctx.getString(R.string.ifb_vault_pref_pass_unset)
                    VaultSettings.clearSessionCacheMeta(ctx)
                }
                true
            }
        })

        cat.addPreference(Preference(ctx).apply {
            key = "vault_pref_copy_sync"
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_copy_sync_title)
            summary = ctx.getString(R.string.ifb_vault_pref_copy_sync_summary)
            setOnPreferenceClickListener {
                if (VaultSettings.copyFromSyncAccount(ctx)) {
                    refreshVaultSummaries(cat)
                    Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_pref_copy_sync_ok), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_pref_copy_sync_missing), Toast.LENGTH_LONG).show()
                }
                true
            }
        })

        cat.addPreference(Preference(ctx).apply {
            key = "vault_pref_test_download"
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_test_title)
            summary = ctx.getString(R.string.ifb_vault_pref_test_summary)
            setOnPreferenceClickListener {
                testVaultDownload()
                true
            }
        })

        cat.addPreference(SwitchPreferenceCompat(ctx).apply {
            key = "vault_pref_switch_bio"
            isPersistent = false
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_bio_title)
            summary = ctx.getString(R.string.ifb_vault_pref_bio_summary)
            isChecked = sp.getBoolean(VaultSettings.KEY_BIOMETRIC, true)
            setOnPreferenceChangeListener { _, newValue ->
                val v = newValue as Boolean
                sp.edit().putBoolean(VaultSettings.KEY_BIOMETRIC, v).apply()
                true
            }
        })

        cat.addPreference(ListPreference(ctx).apply {
            key = "vault_pref_timeout"
            isPersistent = false
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_timeout_title)
            val cur = sp.getString(VaultSettings.KEY_TIMEOUT_MIN, "30") ?: "30"
            fun desc(v: String) = if (v == "0") {
                ctx.getString(R.string.ifb_vault_timeout_forever_desc)
            } else ctx.getString(R.string.ifb_vault_timeout_minutes_desc, v)
            summary = ctx.getString(R.string.ifb_vault_timeout_current, desc(cur))
            dialogTitle = ctx.getString(R.string.ifb_vault_pref_timeout_title)
            entries = arrayOf(ctx.getString(R.string.ifb_vault_minutes_unit, 5), ctx.getString(R.string.ifb_vault_minutes_unit, 15), ctx.getString(R.string.ifb_vault_minutes_unit, 30), ctx.getString(R.string.ifb_vault_minutes_unit, 60), ctx.getString(R.string.ifb_vault_timeout_forever_short))
            entryValues = arrayOf("5", "15", "30", "60", "0")
            value = cur
            setOnPreferenceChangeListener { _, newValue ->
                val v = newValue.toString()
                sp.edit().putString(VaultSettings.KEY_TIMEOUT_MIN, v).apply()
                summary = ctx.getString(R.string.ifb_vault_timeout_current, desc(v))
                true
            }
        })

        cat.addPreference(Preference(ctx).apply {
            key = "vault_pref_a11y"
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_a11y_title)
            fun a11ySummary(): String = if (org.fcitx.fcitx5.android.ifboard.vault.VaultUrlAccessibilityService.isAccessibilityServiceEnabled(ctx)) {
                ctx.getString(R.string.ifb_vault_a11y_on_summary)
            } else {
                ctx.getString(R.string.ifb_vault_a11y_off_summary, ctx.getString(R.string.ifb_vault_a11y_label))
            }
            summary = a11ySummary()
            setOnPreferenceClickListener {
                runCatching {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_a11y_open_toast, ctx.getString(R.string.ifb_vault_a11y_label)), Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_a11y_open_failed_toast), Toast.LENGTH_LONG).show()
                }
                true
            }
        })

        cat.addPreference(Preference(ctx).apply {
            key = "vault_pref_usage_help"
            isIconSpaceReserved = false
            title = ctx.getString(R.string.ifb_vault_pref_help_title)
            summary = ctx.getString(R.string.ifb_vault_usage_help, ctx.getString(R.string.ifb_vault_share_label), ctx.getString(R.string.ifb_vault_a11y_label))
        })
    }

    override fun onResume() {
        super.onResume()
        val ctx = context ?: return
        val p = findPreference<Preference>("vault_pref_a11y")
        if (p != null) {
            p.summary = if (org.fcitx.fcitx5.android.ifboard.vault.VaultUrlAccessibilityService.isAccessibilityServiceEnabled(ctx)) {
                ctx.getString(R.string.ifb_vault_a11y_on_summary)
            } else {
                ctx.getString(R.string.ifb_vault_a11y_off_summary, ctx.getString(R.string.ifb_vault_a11y_label))
            }
        }
    }

    private fun refreshVaultSummaries(cat: PreferenceGroup) {
        val ctx = requireContext()
        val sp = VaultSettings.prefs(ctx)
        for (i in 0 until cat.preferenceCount) {
            val p = cat.getPreference(i) ?: continue
            when (p.key) {
                "vault_pref_${VaultSettings.KEY_URL}" -> p.summary = sp.getString(VaultSettings.KEY_URL, "").orEmpty().ifBlank { ctx.getString(R.string.ifb_vault_pref_url_hint) }
                "vault_pref_${VaultSettings.KEY_USER}" -> p.summary = sp.getString(VaultSettings.KEY_USER, "").orEmpty().ifBlank { ctx.getString(R.string.ifb_vault_pref_user_hint) }
                "vault_pref_${VaultSettings.KEY_PATH}" -> p.summary = sp.getString(VaultSettings.KEY_PATH, "").orEmpty().ifBlank { ctx.getString(R.string.ifb_vault_pref_path_hint) }
                "vault_pref_password" -> p.summary =
                    if (VaultSettings.webdavPassword(ctx).isNotBlank()) ctx.getString(R.string.ifb_vault_pref_pass_set) else ctx.getString(R.string.ifb_vault_pref_pass_unset)
            }
        }
    }

    private fun showVaultPasswordDialog(onConfirm: (String) -> Unit) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(VaultSettings.webdavPassword(ctx))
            hint = ctx.getString(R.string.ifb_vault_pref_pass_dialog_hint)
        }
        AlertDialog.Builder(ctx)
            .setTitle(ctx.getString(R.string.ifb_vault_pref_pass_dialog_title))
            .setView(input)
            .setPositiveButton(ctx.getString(R.string.ifb_vault_pref_save)) { _, _ -> onConfirm(input.text.toString()) }
            .setNegativeButton(ctx.getString(R.string.ifb_vault_cancel), null)
            .show()
    }

    private fun testVaultDownload() {
        val ctx = requireContext()
        if (VaultSettings.webdavUrl(ctx).isBlank() || VaultSettings.kdbxPath(ctx).isBlank()) {
            Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_pref_test_missing_toast), Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_pref_testing_toast), Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            VaultRepository.testDownload(ctx).fold(
                { okMsg -> Toast.makeText(ctx, okMsg, Toast.LENGTH_LONG).show() },
                { err -> Toast.makeText(ctx, ctx.getString(R.string.ifb_vault_pref_connect_failed, err.message ?: err.toString()), Toast.LENGTH_LONG).show() }
            )
        }
    }
}
