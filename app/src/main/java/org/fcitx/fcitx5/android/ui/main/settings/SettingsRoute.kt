/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.settings

import android.net.Uri
import android.os.Parcelable
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.createGraph
import androidx.navigation.fragment.fragment
import androidx.savedstate.SavedState
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.data.quickphrase.QuickPhrase
import org.fcitx.fcitx5.android.ui.main.AboutFragment
import org.fcitx.fcitx5.android.ui.main.DeveloperFragment
import org.fcitx.fcitx5.android.ui.main.FaqFragment
import org.fcitx.fcitx5.android.ui.main.LicensesFragment
import org.fcitx.fcitx5.android.ui.main.MainFragment
import org.fcitx.fcitx5.android.ui.main.PluginFragment
import org.fcitx.fcitx5.android.ui.main.PrivacyFragment
import org.fcitx.fcitx5.android.ui.main.settings.addon.AddonConfigFragment
import org.fcitx.fcitx5.android.ui.main.settings.addon.AddonListFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.AdvancedSettingsFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.CandidatesSettingsFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.ClipboardSettingsFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.KeyboardSettingsFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.SymbolSettingsFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryAboutFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryAdvancedFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryAppearanceFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryCandidatesFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryCommonFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryDictionaryFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryClipboardFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryFeedbackFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryHandwritingFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryKeysFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryLanguagesFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryAiFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryTranslateFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryVoiceFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategorySyncFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryTabletFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryGesturesFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryToolbarFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryAutofillFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryPhysicalFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryKeyStyleFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategorySizeFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.CategoryBackupFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.FuzzyFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.BottomRowFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.KeySwipeFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.EmailSuffixFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.LongPressFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.KeyboardStoreFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.QuickActionFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.SchemaFragment
import org.fcitx.fcitx5.android.ui.main.settings.category.StorageUsageFragment
import org.fcitx.fcitx5.android.ui.main.settings.global.GlobalConfigFragment
import org.fcitx.fcitx5.android.ui.main.settings.im.InputMethodConfigFragment
import org.fcitx.fcitx5.android.ui.main.settings.im.InputMethodListFragment
import org.fcitx.fcitx5.android.ui.main.settings.theme.ThemeFragment
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor
import org.fcitx.fcitx5.android.utils.parcelable
import kotlin.reflect.typeOf

@Parcelize
sealed class SettingsRoute : Parcelable {

    /* ========== Index ========== */

    @Serializable
    data object Index : SettingsRoute()

    /* ========== Ifboard categories ========== */

    @Serializable
    data class CategoryCommon(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryLanguages(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryVoice(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryHandwriting(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryTranslate(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryAi(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryFeedback(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryClipboard(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryKeys(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryCandidates(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryAppearance(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategorySync(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryDictionary(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryAdvanced(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryAbout(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryGestures(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryToolbar(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryAutofill(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryPhysical(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryKeyStyle(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategorySize(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryBackup(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data class CategoryTablet(val highlightKey: String? = null) : SettingsRoute()

    @Serializable
    data object KeySwipe : SettingsRoute()

    @Serializable
    data object BottomRow : SettingsRoute()

    @Serializable
    data object LongPress : SettingsRoute()

    @Serializable
    data object EmailSuffix : SettingsRoute()

    @Serializable
    data object QuickActions : SettingsRoute()

    @Serializable
    data object Schemas : SettingsRoute()

    @Serializable
    data object Fuzzy : SettingsRoute()

    @Serializable
    data object KeyboardStore : SettingsRoute()

    @Serializable
    data class KeyboardLanguageDetail(
        val languageCode: String,
        val highlightKey: String? = null
    ) : SettingsRoute()

    @Serializable
    data object StorageUsage : SettingsRoute()

    /* ========== Fcitx ========== */

    @Serializable
    data object GlobalConfig : SettingsRoute()

    @Serializable
    data object InputMethodList : SettingsRoute()

    @Serializable
    data class InputMethodConfig(val name: String, val uniqueName: String) : SettingsRoute()

    @Serializable
    data object AddonList : SettingsRoute()

    @Serializable
    data class AddonConfig(val name: String, val uniqueName: String) : SettingsRoute()

    /* ========== Android ========== */

    @Serializable
    data class Theme(
        /** 先给哪一种外观选：light / dark；不写就按手机现在的 */
        val slot: String? = null
    ) : SettingsRoute()

    @Serializable
    data object VirtualKeyboard : SettingsRoute()

    @Serializable
    data object CandidatesWindow : SettingsRoute()

    @Serializable
    data object Clipboard : SettingsRoute()

    @Serializable
    data object Symbol : SettingsRoute()

    @Serializable
    data object Plugin : SettingsRoute()

    @Serializable
    data object Advanced : SettingsRoute()

    @Serializable
    data object Developer : SettingsRoute()

    @Serializable
    data object Faq : SettingsRoute()

    @Serializable
    data object Privacy : SettingsRoute()

    @Serializable
    data object License : SettingsRoute()

    @Serializable
    data object About : SettingsRoute()

    /* ========== External ========== */

    @Serializable
    data class ListConfig(val params: Params) : SettingsRoute() {
        @Parcelize
        @Serializable
        data class Params(val cfg: RawConfig, val desc: ConfigDescriptor<*, *>) : Parcelable {
            companion object {
                // https://developer.android.com/guide/navigation/design/kotlin-dsl#custom-types
                val NavType = object : NavType<Params>(isNullableAllowed = false) {
                    override fun put(bundle: SavedState, key: String, value: Params) {
                        bundle.putParcelable(key, value)
                    }

                    override fun get(bundle: SavedState, key: String): Params? {
                        return bundle.parcelable<Params>(key)
                    }

                    override fun serializeAsValue(value: Params): String {
                        // Serialized values must always be Uri encoded
                        return Uri.encode(Json.encodeToString(value))
                    }

                    override fun parseValue(value: String): Params {
                        // Navigation decodes the string before passing it to parseValue()
                        return Json.decodeFromString(value)
                    }
                }
            }
        }

        constructor(cfg: RawConfig, desc: ConfigDescriptor<*, *>) : this(Params(cfg, desc))

        val desc: ConfigDescriptor<*, *>
            get() = params.desc
        val cfg: RawConfig
            get() = params.cfg
    }

    @Serializable
    data class PinyinDict(val uri: String? = null) : SettingsRoute() {
        constructor(uri: Uri) : this(uri.toString())
    }

    @Serializable
    data class Punctuation(val title: String, val lang: String? = null) : SettingsRoute()

    @Serializable
    data object QuickPhraseList : SettingsRoute()

    @Serializable
    data class QuickPhraseEdit(val param: Param) : SettingsRoute() {
        constructor(quickPhrase: QuickPhrase) : this(Param(quickPhrase))

        @Serializable
        @Parcelize
        data class Param(val quickPhrase: QuickPhrase) : Parcelable {
            companion object {
                val NavType = object : NavType<Param>(isNullableAllowed = false) {
                    override fun put(bundle: SavedState, key: String, value: Param) {
                        bundle.putParcelable(key, value)
                    }

                    override fun get(bundle: SavedState, key: String): Param? {
                        return bundle.parcelable<Param>(key)
                    }

                    override fun serializeAsValue(value: Param): String {
                        return Uri.encode(Json.encodeToString(value))
                    }

                    override fun parseValue(value: String): Param {
                        return Json.decodeFromString(value)
                    }
                }
            }
        }
    }

    @Serializable
    data object TableInputMethods : SettingsRoute()

    @Serializable
    data object PinyinCustomPhrase : SettingsRoute()

    companion object {
        fun createGraph(controller: NavController) = controller.createGraph(Index) {
            val ctx = controller.context

            /* ========== Index ========== */

            fragment<MainFragment, Index> {
                label = ctx.getString(R.string.app_name)
            }

            /* ========== Ifboard categories ========== */

            fragment<CategoryCommonFragment, CategoryCommon> {
                label = ctx.getString(R.string.ifb_cat_common)
            }
            fragment<CategoryLanguagesFragment, CategoryLanguages> {
                label = ctx.getString(R.string.ifb_cat_languages)
            }
            fragment<CategoryVoiceFragment, CategoryVoice> {
                label = ctx.getString(R.string.ifb_cat_voice)
            }
            fragment<CategoryHandwritingFragment, CategoryHandwriting> {
                label = ctx.getString(R.string.ifb_cat_handwriting)
            }
            fragment<CategoryTranslateFragment, CategoryTranslate> {
                label = ctx.getString(R.string.ifb_cat_translate)
            }
            fragment<CategoryAiFragment, CategoryAi> {
                label = ctx.getString(R.string.ifb_cat_ai)
            }
            fragment<CategoryFeedbackFragment, CategoryFeedback> {
                label = ctx.getString(R.string.ifb_cat_feedback)
            }
            fragment<CategoryClipboardFragment, CategoryClipboard> {
                label = ctx.getString(R.string.ifb_cat_clipboard)
            }
            fragment<CategoryKeysFragment, CategoryKeys> {
                label = ctx.getString(R.string.ifb_cat_keys)
            }
            fragment<CategoryCandidatesFragment, CategoryCandidates> {
                label = ctx.getString(R.string.ifb_cat_candidates)
            }
            fragment<CategoryAppearanceFragment, CategoryAppearance> {
                label = ctx.getString(R.string.ifb_cat_appearance)
            }
            fragment<CategorySyncFragment, CategorySync> {
                label = ctx.getString(R.string.ifb_cat_sync)
            }
            fragment<CategoryDictionaryFragment, CategoryDictionary> {
                label = ctx.getString(R.string.ifb_cat_dictionary)
            }
            fragment<CategoryAdvancedFragment, CategoryAdvanced> {
                label = ctx.getString(R.string.ifb_cat_advanced)
            }
            fragment<CategoryAboutFragment, CategoryAbout> {
                label = ctx.getString(R.string.ifb_cat_about)
            }

            fragment<CategoryGesturesFragment, CategoryGestures> {
                label = ctx.getString(R.string.ifb_cat_gestures)
            }
            fragment<CategoryToolbarFragment, CategoryToolbar> {
                label = ctx.getString(R.string.ifb_cat_toolbar)
            }
            fragment<CategoryAutofillFragment, CategoryAutofill> {
                label = ctx.getString(R.string.ifb_cat_autofill)
            }
            fragment<CategoryPhysicalFragment, CategoryPhysical> {
                label = ctx.getString(R.string.ifb_cat_physical)
            }
            fragment<CategoryKeyStyleFragment, CategoryKeyStyle> {
                label = ctx.getString(R.string.ifb_cat_keystyle)
            }
            fragment<CategorySizeFragment, CategorySize> {
                label = ctx.getString(R.string.ifb_cat_size)
            }
            fragment<CategoryBackupFragment, CategoryBackup> {
                label = ctx.getString(R.string.ifb_cat_backup)
            }

            fragment<CategoryTabletFragment, CategoryTablet> {
                label = ctx.getString(R.string.ifb_cat_tablet)
            }

            fragment<KeySwipeFragment, KeySwipe> {
                label = ctx.getString(R.string.ifb_route_swipe_actions)
            }
            fragment<LongPressFragment, LongPress> {
                label = ctx.getString(R.string.ifb_route_long_press)
            }
            fragment<EmailSuffixFragment, EmailSuffix> {
                label = ctx.getString(R.string.ifb_route_email_suffix)
            }
            fragment<BottomRowFragment, BottomRow> {
                label = ctx.getString(R.string.ifb_route_bottom_row)
            }
            fragment<QuickActionFragment, QuickActions> {
                label = ctx.getString(R.string.ifb_route_quick_actions)
            }
            fragment<SchemaFragment, Schemas> {
                label = ctx.getString(R.string.ifb_route_schemas)
            }
            fragment<FuzzyFragment, Fuzzy> {
                label = ctx.getString(R.string.ifb_route_fuzzy)
            }
            fragment<KeyboardStoreFragment, KeyboardStore> {
                label = ctx.getString(R.string.ifb_route_add_language)
            }
            fragment<KeyboardStoreFragment, KeyboardLanguageDetail> {
                label = ctx.getString(R.string.ifb_route_add_language)
            }
            fragment<StorageUsageFragment, StorageUsage> {
                label = ctx.getString(R.string.ifb_route_storage_usage)
            }

            /* ========== Fcitx ========== */

            fragment<GlobalConfigFragment, GlobalConfig>()
            fragment<InputMethodListFragment, InputMethodList> {
                label = ctx.getString(R.string.input_methods)
            }
            fragment<InputMethodConfigFragment, InputMethodConfig>()
            fragment<AddonListFragment, AddonList> {
                label = ctx.getString(R.string.addons)
            }
            fragment<AddonConfigFragment, AddonConfig>()

            /* ========== Android ========== */

            fragment<ThemeFragment, Theme> {
                label = ctx.getString(R.string.ifb_keyboard_skin)
            }
            fragment<KeyboardSettingsFragment, VirtualKeyboard> {
                label = ctx.getString(R.string.virtual_keyboard)
            }
            fragment<CandidatesSettingsFragment, CandidatesWindow> {
                label = ctx.getString(R.string.candidates_window)
            }
            fragment<ClipboardSettingsFragment, Clipboard> {
                label = ctx.getString(R.string.clipboard)
            }
            fragment<SymbolSettingsFragment, Symbol> {
                label = ctx.getString(R.string.emoji_and_symbols)
            }
            fragment<PluginFragment, Plugin> {
                label = ctx.getString(R.string.plugins)
            }
            fragment<AdvancedSettingsFragment, Advanced> {
                label = ctx.getString(R.string.advanced)
            }
            fragment<DeveloperFragment, Developer> {
                label = ctx.getString(R.string.developer)
            }
            fragment<FaqFragment, Faq> {
                label = ctx.getString(R.string.faq)
            }
            fragment<PrivacyFragment, Privacy> {
                label = ctx.getString(R.string.privacy_policy)
            }
            fragment<LicensesFragment, License> {
                label = ctx.getString(R.string.license)
            }
            fragment<AboutFragment, About> {
                label = ctx.getString(R.string.about)
            }

            /* ========== External ========== */

            fragment<ListFragment, ListConfig>(
                typeMap = mapOf(typeOf<ListConfig.Params>() to ListConfig.Params.NavType)
            )
            fragment<PinyinDictionaryFragment, PinyinDict> {
                label = ctx.getString(R.string.pinyin_dict)
            }
            fragment<PunctuationEditorFragment, Punctuation>()
            fragment<QuickPhraseListFragment, QuickPhraseList> {
                label = ctx.getString(R.string.quickphrase_editor)
            }
            fragment<QuickPhraseEditFragment, QuickPhraseEdit>(
                typeMap = mapOf(typeOf<QuickPhraseEdit.Param>() to QuickPhraseEdit.Param.NavType)
            )
            fragment<TableInputMethodFragment, TableInputMethods> {
                label = ctx.getString(R.string.table_im)
            }
            fragment<PinyinCustomPhraseFragment, PinyinCustomPhrase>()
        }
    }
}
