/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.dialog

import org.fcitx.fcitx5.android.ifboard.WanxiangDict
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.ifboard.RimeSchemas
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
import org.fcitx.fcitx5.android.input.keyboard.ImeRef
import org.fcitx.fcitx5.android.input.keyboard.KeyboardCatalog
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.alpha
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.resources.drawable
import java.io.File

/**
 * 长按语言键 / 空格弹出的「切换输入法」面板（取代原来的系统对话框）。
 * 就在键盘里展开，背景沿用键盘本身的透光玻璃；上面是 Ifboard 里的输入法，下面是系统里的其他键盘。
 */
class InputMethodSwitchWindow : InputWindow.ExtendedInputWindow<InputMethodSwitchWindow>() {

    private val service by manager.inputMethodService()
    private val fcitx by manager.fcitx()
    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()

    override val title = "切换输入法"

    private val list by lazy {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(12))
        }
    }

    private val root by lazy {
        ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            // 透明：直接透出键盘的玻璃背景
            addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    override fun onCreateView(): View = root

    override val extendBehindNavBar = true

    override fun onBottomInsetChanged(bottomInset: Int) {
        root.setPadding(0, 0, 0, bottomInset)
    }

    private fun sectionTitle(text: String) = TextView(context).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(theme.altTextOnPanel)
        letterSpacing = 0.04f
        setPadding(dp(8), dp(10), dp(8), dp(6))
    }

    /** 一行：圆角卡片，左边图标，中间名称和说明，选中的那项右边打勾、底色高亮 */
    private fun row(name: String, subtitle: String?, selected: Boolean, icon: Int, onClick: () -> Unit): View {
        val fg = if (selected) theme.genericActiveForegroundColor else theme.keyTextColor
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            setPadding(dp(16), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20f)
                setColor(if (selected) theme.genericActiveBackgroundColor else theme.keyBackgroundColor.fainter(0.82f))
            }
            isClickable = true
            setOnClickListener { onClick() }
            addView(ImageView(context).apply {
                setImageDrawable(context.drawable(icon)?.mutate())
                imageTintList = ColorStateList.valueOf(fg)
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = name
                    textSize = 15.5f
                    setTextColor(fg)
                    isSingleLine = true
                    GboardFont.get(context)?.let { typeface = Typeface.create(it, if (selected) Typeface.BOLD else Typeface.NORMAL) }
                })
                if (!subtitle.isNullOrBlank()) addView(TextView(context).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(fg.alpha(0.7f))
                    isSingleLine = true
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
            if (selected) addView(ImageView(context).apply {
                setImageDrawable(context.drawable(R.drawable.ic_gb_check)?.mutate())
                imageTintList = ColorStateList.valueOf(fg)
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
        }
    }

    private fun addRow(v: View) {
        list.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6)
        })
    }

    /** Rime 多方案分组卡片：顶部显示「中文」，下面列出各个方案，点选即切到 Rime 并切换到该方案 */
    private fun rimeSchemaGroup(
        schemas: List<RimeSchemaOption>,
        currentIme: String,
        activeSchema: String
    ): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(22f)
                setColor(theme.keyBackgroundColor.fainter(0.45f))
            }
        }
        container.addView(TextView(context).apply {
            text = "中文"
            textSize = 12f
            setTextColor(theme.altTextOnPanel)
            letterSpacing = 0.04f
            setPadding(dp(10), dp(2), dp(8), dp(4))
        })
        schemas.forEachIndexed { idx, schema ->
            val selected = currentIme == "rime" && schemaNameMatches(schema.name, activeSchema)
            val itemView = row(
                name = WanxiangDict.schemaName(context, schema.name),
                subtitle = null,
                selected = selected,
                icon = R.drawable.ic_baseline_language_24
            ) {
                switchToRimeSchema(currentIme, schema)
            }
            container.addView(
                itemView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = context.dp(6)
                }
            )
        }
        return container
    }

    private fun switchToRimeSchema(currentIme: String, target: RimeSchemaOption) {
        windowManager.attachWindow(KeyboardWindow)
        activateRimeSchema(fcitx, currentIme, target)
    }

    private fun pill(text: String, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(theme.keyTextColor)
        setPadding(dp(14), 0, dp(14), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(20f)
            setStroke(dp(1), theme.keyTextColor.alpha(0.22f))
        }
        setOnClickListener { onClick() }
    }

    private fun build(
        entries: List<InputMethodData>,
        current: String,
        rimeSchemas: List<RimeSchemaOption>,
        activeRimeSchema: String
    ) {
        list.removeAllViews()
        val own = entries.filter { !it.ime }
        val others = entries.filter { it.ime }
        list.addView(sectionTitle("Ifboard"))
        own.forEach { e ->
            val isKeyboard = e.uniqueName.startsWith("keyboard-")
            val isRime = e.uniqueName == "rime"
            if (isRime && rimeSchemas.size > 1) {
                addRow(rimeSchemaGroup(rimeSchemas, current, activeRimeSchema))
            } else {
                val singleSchema = if (isRime) rimeSchemas.firstOrNull() else null
                addRow(
                    row(
                        if (isRime) "中文" else KeyboardCatalog.displayNameOf(e.uniqueName, e.name),
                        when {
                            isKeyboard -> KeyboardCatalog.findLanguageByUniqueName(e.uniqueName)?.let { lang ->
                                if (KeyboardCatalog.isEnglish(e.uniqueName)) "英文键盘" else lang.nativeName
                            }
                            isRime -> WanxiangDict.schemaName(
                                context,
                                singleSchema?.name ?: activeRimeSchema.ifBlank {
                                    lastRimeSchema.ifBlank { "拼音" }
                                }
                            )
                            else -> null
                        },
                        e.uniqueName == current,
                        if (isKeyboard) R.drawable.ic_baseline_keyboard_24 else R.drawable.ic_baseline_language_24
                    ) {
                        if (isRime && singleSchema != null &&
                            (current != "rime" || !schemaNameMatches(activeRimeSchema, singleSchema.name))
                        ) {
                            switchToRimeSchema(current, singleSchema)
                        } else {
                            fcitx.launchOnReady { it.activateIme(e.uniqueName) }
                            windowManager.attachWindow(KeyboardWindow)
                        }
                    }
                )
            }
        }
        if (others.isNotEmpty()) {
            list.addView(sectionTitle("其他键盘"))
            others.forEach { e ->
                addRow(row(e.name, null, false, R.drawable.ic_baseline_keyboard_24) {
                    windowManager.attachWindow(KeyboardWindow)
                    service.switchInputMethod(e.uniqueName)
                })
            }
        }
        // 底部两个设置入口
        list.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(pill("Ifboard 输入法设置") {
                windowManager.attachWindow(KeyboardWindow)
                AppUtil.launchMainToInputMethodList(context)
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(6) })
            addView(pill("系统键盘设置") {
                windowManager.attachWindow(KeyboardWindow)
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { leftMargin = dp(6) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(14)
        })
    }

    override fun onAttached() {
        fcitx.launchOnReady { api ->
            val entries = InputMethodData.resolve(api, service)
            val currentEntry = api.inputMethodEntryCached
            val current = currentEntry.uniqueName
            val latinLabel = runCatching { api.translate("Latin Mode", "fcitx5-rime") }.getOrNull()
            val actions = runCatching { api.statusArea() }.getOrElse { api.statusAreaActionsCached }
            val liveSchemas = extractRimeSchemas(actions, latinLabel)
            val schemas = if (entries.any { !it.ime && it.uniqueName == "rime" })
                pickRimeSchemas(liveSchemas, WordLearner.rimeDir(service), defaultSharedRimeDir()) else emptyList()
            val fromAction = actions.firstOrNull { it.name == RIME_IM_ACTION }?.shortText
            val activeSchema = resolveActiveRimeSchema(
                currentIme = current,
                subModeName = currentEntry.subMode.name,
                actionShortText = fromAction,
                schemas = schemas,
                latinLabel = latinLabel,
                updateLast = true
            )
            service.lifecycleScope.launch { build(entries, current, schemas, activeSchema) }
        }
    }

    override fun onDetached() {}

    data class RimeSchemaOption(val name: String, val actionId: Int, val id: String = "")

    internal data class SlidePickerEntry(
        val uniqueName: String,
        val displayName: String,
        val rimeSchema: RimeSchemaOption? = null
    )

    internal data class SlidePickerModel(
        val items: List<SlidePickerEntry>,
        val selectedIndex: Int
    )

    internal sealed class SwitchTarget {
        data object EnumerateFcitx : SwitchTarget()
        data class ActivateIme(val uniqueName: String) : SwitchTarget()
        data class ActivateRimeSchema(val schema: RimeSchemaOption) : SwitchTarget()
        data object ShowAddMorePrompt : SwitchTarget()
    }

    internal sealed class DiskSchemaPolicy {
        /** 磁盘明确指定了已启用 schema_list（顺序即配置顺序） */
        data class Explicit(val ids: List<String>) : DiskSchemaPolicy()
        /** 检测到 schema_list/+、schema_list/@、__include、__patch 等动态补丁，无法仅凭静态文件断言完整集合 */
        data object DynamicPatch : DiskSchemaPolicy()
        /** 磁盘未找到任何 schema_list 定义 */
        data object Absent : DiskSchemaPolicy()
    }

    companion object {
        const val RIME_IM_ACTION = "fcitx-rime-im"
        private const val RIME_SCHEMA_ACTION_PREFIX = "fcitx-rime-schema-"

        private val LATIN_LABELS = setOf(
            "Latin Mode",
            "拉丁文模式",
            "西文模式",
            "拉丁模式",
            "英文模式"
        )

        private val NON_SCHEMA_ACTION_NAMES = setOf(
            "fcitx-rime-latin",
            "fcitx-rime-deploy",
            "fcitx-rime-sync"
        )

        private val DEFAULT_SCHEMA_NAMES = mapOf(
            "rime_ice" to "雾凇拼音",
            "rime_frost" to "白霜拼音",
            "double_pinyin_flypy" to "小鹤双拼",
            "double_pinyin" to "自然码双拼",
            "double_pinyin_mspy" to "微软双拼",
            "double_pinyin_sogou" to "搜狗双拼",
            "double_pinyin_abc" to "智能ABC双拼",
            "double_pinyin_ziguang" to "紫光双拼",
            "double_pinyin_jiajia" to "拼音加加双拼",
            "t9" to "九键拼音",
            "ifb_pinyin_14" to "14键拼音",
            "ifb_pinyin_18" to "18键拼音",
            "ifb_moqi_xh" to "墨奇音形",
            "luna_pinyin" to "朙月拼音",
            "stroke" to "五笔画"
        )

        private val SCHEMA_LIST_HEAD = Regex("""^(\s*)["']?(?:patch/)?schema_list["']?:\s*(.*)$""")
        private val SCHEMA_LIST_ITEM = Regex("""^\s*(?:-\s*)?\{?\s*["']?schema["']?\s*:\s*["']?([^\s"'#,}\]]+)["']?""")
        private val INLINE_SCHEMA_ITEM = Regex("""(?:^|[{,\s])["']?schema["']?\s*:\s*["']?([^\s"'#,}\]]+)["']?""")
        private val INCREMENTAL_SCHEMA_PATCH = Regex("""(?m)^\s*["']?(?:patch/)?schema_list/(?:\+|-|@)""")
        private val DYNAMIC_INCLUDE_OR_PATCH = Regex("""(?m)^\s*["']?(?:patch/)?(?:__include|__patch)["']?\s*:""")
        private val SCHEMA_NAME_LINE = Regex("""^\s+name:\s*(.+?)\s*$""")

        fun defaultSharedRimeDir(): File? =
            runCatching { File(DataManager.dataDir, "usr/share/rime-data") }.getOrNull()

        internal fun isRimeStatusText(mode: String, latinLabel: String? = null): Boolean =
            mode.isBlank() ||
                mode == "\u231B" ||
                mode in LATIN_LABELS ||
                (!latinLabel.isNullOrBlank() && mode == latinLabel)

        internal fun schemaNameMatches(a: String, b: String): Boolean {
            if (a.isBlank() || b.isBlank()) return false
            return a == b || RimeSchemas.plainName(a) == RimeSchemas.plainName(b)
        }

        private fun matchesOption(candidate: RimeSchemaOption, target: RimeSchemaOption): Boolean {
            if (candidate.id.isNotBlank() && target.id.isNotBlank() && candidate.id == target.id) return true
            return schemaNameMatches(candidate.name, target.name)
        }

        /** 切到 Rime 的某个方案（面板里点选、长按地球键滑选、单语言中文轮换都用这个） */
        fun activateRimeSchema(
            fcitx: org.fcitx.fcitx5.android.daemon.FcitxConnection,
            currentIme: String,
            target: RimeSchemaOption
        ) {
            fcitx.launchOnReady { api ->
                val latinLabel = runCatching { api.translate("Latin Mode", "fcitx5-rime") }.getOrNull()
                if (currentIme != "rime") {
                    api.activateIme("rime")
                }
                if (currentIme == "rime" && target.actionId >= 0) {
                    api.activateAction(target.actionId)
                    lastRimeSchema = target.name
                    return@launchOnReady
                }
                var resolvedId = -1
                var alreadyActive = false
                for (attempt in 0 until 5) {
                    val actions = runCatching { api.statusArea() }.getOrDefault(emptyArray())
                    val currentShort = actions.firstOrNull { it.name == RIME_IM_ACTION }?.shortText.orEmpty()
                    val latest = extractRimeSchemas(actions, latinLabel)
                    if (!latest.isNullOrEmpty()) {
                        cachedLiveRimeSchemas = latest
                        if (!isRimeStatusText(currentShort, latinLabel) && schemaNameMatches(currentShort, target.name)) {
                            alreadyActive = true
                            break
                        }
                        val hit = latest.firstOrNull { matchesOption(it, target) }
                        if (hit != null) {
                            resolvedId = hit.actionId
                            break
                        }
                    }
                    if (attempt < 4) delay(30)
                }
                if (!alreadyActive) {
                    val finalId = if (resolvedId >= 0) resolvedId else target.actionId
                    if (finalId >= 0) {
                        api.activateAction(finalId)
                    }
                }
                lastRimeSchema = target.name
            }
        }

        /** 最近一次的 Rime 方案名（雾凇拼音 / 小鹤双拼），由键盘在切换输入法时记下 */
        @Volatile
        var lastRimeSchema: String = ""

        /** 引擎还没报出方案名时该显示哪个：刚才在用的；刚启动还不知道时取已启用的第一个 */
        fun knownRimeSchema(ctx: android.content.Context): String? {
            val enabled = runCatching {
                fallbackRimeSchemasFromDisk(WordLearner.rimeDir(ctx), defaultSharedRimeDir()).map { it.name }
            }.getOrDefault(emptyList())
            // 刚在设置里删掉 / 停用了正在用的方案（比如九键）：不能再沿用它，换成启用列表里的第一个
            val last = lastRimeSchema.takeIf { name ->
                name.isNotBlank() && (enabled.isEmpty() || enabled.any { schemaNameMatches(name, it) })
            }
            return (last ?: enabled.firstOrNull()).orEmpty().ifBlank { null }
        }

        /** 最近一次已过滤的 Rime 方案列表（对外保持兼容） */
        @Volatile
        var cachedRimeSchemas: List<RimeSchemaOption> = emptyList()

        /** 最近一次从 fcitx-rime-im 读到的原始菜单项，仅用于在非 Rime 键盘下补齐 actionId */
        @Volatile
        internal var cachedLiveRimeSchemas: List<RimeSchemaOption> = emptyList()

        internal fun resetCacheForTest() {
            lastRimeSchema = ""
            cachedRimeSchemas = emptyList()
            cachedLiveRimeSchemas = emptyList()
        }

        /**
         * 从 fcitx5-rime 的 statusArea actions 中提取 schema_list 对应的方案菜单项。
         * 返回 null 表示当前 actions 中没有 fcitx-rime-im（例如当前在英文键盘），调用方应保留缓存。
         */
        fun extractRimeSchemas(actions: Array<Action>, latinLabel: String? = null): List<RimeSchemaOption>? {
            val rimeIm = actions.firstOrNull { it.name == RIME_IM_ACTION } ?: return null
            val menu = rimeIm.menu ?: return emptyList()
            val beforeSeparator = menu.takeWhile { !it.isSeparator }
            if (beforeSeparator.isEmpty()) return emptyList()

            val first = beforeSeparator.first()
            val skipFirst = isLatinAction(first, latinLabel)
            val schemaActions = if (skipFirst) beforeSeparator.drop(1) else beforeSeparator
            val seen = HashSet<String>()
            val out = ArrayList<RimeSchemaOption>()
            for (act in schemaActions) {
                if (act.name in NON_SCHEMA_ACTION_NAMES || isLatinAction(act, latinLabel)) continue
                if (act.shortText.isBlank()) continue
                val id = act.name.takeIf { it.startsWith(RIME_SCHEMA_ACTION_PREFIX) }
                    ?.removePrefix(RIME_SCHEMA_ACTION_PREFIX)
                    .orEmpty()
                val dedupeKey = if (id.isNotEmpty()) "id:$id" else "name:${act.shortText}"
                if (seen.add(dedupeKey)) {
                    out += RimeSchemaOption(name = act.shortText, actionId = act.id, id = id)
                }
            }
            return out
        }

        private fun isLatinAction(act: Action, latinLabel: String?): Boolean =
            act.name == "fcitx-rime-latin" ||
                act.shortText in LATIN_LABELS ||
                (!latinLabel.isNullOrBlank() && act.shortText == latinLabel)

        /**
         * 过滤状态栏「输入方案」（fcitx-rime-im）的子菜单：
         * 仅在分隔符前的方案项中保留拉丁文模式与已启用中文方案，分隔符及其后的部署/同步等运维项原样保留。
         */
        fun filterRimeImMenu(
            menu: Array<Action>,
            rimeDir: File,
            sharedDir: File? = null,
            latinLabel: String? = null
        ): List<Action> {
            val sepIdx = menu.indexOfFirst { it.isSeparator }
            val head = if (sepIdx >= 0) menu.take(sepIdx) else menu.toList()
            val tail = if (sepIdx >= 0) menu.drop(sepIdx) else emptyList()
            val policy = parseDiskSchemaPolicy(rimeDir, sharedDir)
            if (policy !is DiskSchemaPolicy.Explicit) return menu.toList()

            val enabledEntries = policy.ids.map { id ->
                id to resolveSchemaNames(rimeDir, sharedDir, id)
            }
            val filteredHead = head.filter { act ->
                if (isLatinAction(act, latinLabel) || act.name in NON_SCHEMA_ACTION_NAMES) return@filter true
                val actId = act.name.takeIf { it.startsWith(RIME_SCHEMA_ACTION_PREFIX) }
                    ?.removePrefix(RIME_SCHEMA_ACTION_PREFIX)
                    .orEmpty()
                enabledEntries.any { (id, resolved) ->
                    (actId.isNotEmpty() && actId == id) ||
                        act.shortText in resolved.aliases ||
                        RimeSchemas.plainName(act.shortText) in resolved.aliases
                }
            }
            return filteredHead + tail
        }

        fun cacheRimeSchemasFromActions(
            actions: Array<Action>,
            latinLabel: String? = null,
            rimeDir: File? = null,
            sharedDir: File? = null
        ) {
            val live = extractRimeSchemas(actions, latinLabel) ?: return
            if (live.isNotEmpty()) {
                cachedLiveRimeSchemas = live
                val effective = if (rimeDir != null) pickRimeSchemas(live, rimeDir, sharedDir) else {
                    cachedRimeSchemas = live
                    live
                }
                val currentShort = actions.firstOrNull { it.name == RIME_IM_ACTION }?.shortText.orEmpty()
                if (!isRimeStatusText(currentShort, latinLabel) &&
                    effective.any { schemaNameMatches(it.name, currentShort) }
                ) {
                    lastRimeSchema = currentShort
                }
            }
        }

        /**
         * 计算当前实际可列/可轮换的已启用中文方案：
         * - 磁盘明确配置了 schema_list 时，严格以已启用列表为准并保持顺序（避免引擎未部署完或旧菜单把未启用方案带出来），
         *   同时从 live（或在非 Rime 键盘下从 cachedLiveRimeSchemas）补齐对应的 actionId。
         * - 磁盘使用了增量/动态 patch（schema_list/+、__include、__patch）或无配置时，回退使用 live / build/default.yaml / 缓存。
         */
        fun pickRimeSchemas(
            live: List<RimeSchemaOption>?,
            rimeDir: File,
            sharedDir: File? = null
        ): List<RimeSchemaOption> {
            if (!live.isNullOrEmpty()) {
                cachedLiveRimeSchemas = live
            }
            val actionSource = if (live != null) live else cachedLiveRimeSchemas
            return when (val policy = parseDiskSchemaPolicy(rimeDir, sharedDir)) {
                is DiskSchemaPolicy.Explicit -> {
                    val filtered = resolveOptionsForIds(policy.ids, rimeDir, sharedDir, actionSource)
                    cachedRimeSchemas = filtered
                    filtered
                }
                is DiskSchemaPolicy.DynamicPatch -> {
                    if (!live.isNullOrEmpty()) {
                        cachedRimeSchemas = live
                        live
                    } else {
                        val builtIds = parseExplicitSchemaIds(File(rimeDir, "build/default.yaml"))
                        if (builtIds.isNotEmpty()) {
                            resolveOptionsForIds(builtIds, rimeDir, sharedDir, cachedLiveRimeSchemas)
                        } else {
                            cachedRimeSchemas
                        }
                    }
                }
                is DiskSchemaPolicy.Absent -> {
                    if (!live.isNullOrEmpty()) {
                        cachedRimeSchemas = live
                        live
                    } else {
                        cachedRimeSchemas
                    }
                }
            }
        }

        private fun resolveOptionsForIds(
            ids: List<String>,
            rimeDir: File,
            sharedDir: File?,
            actionSource: List<RimeSchemaOption>
        ): List<RimeSchemaOption> = ids.map { id ->
            val resolved = resolveSchemaNames(rimeDir, sharedDir, id)
            val matched = actionSource.firstOrNull { opt ->
                (opt.id.isNotEmpty() && opt.id == id) ||
                    opt.name in resolved.aliases ||
                    RimeSchemas.plainName(opt.name) in resolved.aliases
            }
            RimeSchemaOption(
                name = matched?.name ?: resolved.primary,
                actionId = matched?.actionId ?: -1,
                id = id
            )
        }

        /** 解析当前选中的中文方案名；若引擎上报的是状态文字或已停用方案，回退到已启用列表首个方案 */
        internal fun resolveActiveRimeSchema(
            currentIme: String,
            subModeName: String?,
            actionShortText: String?,
            schemas: List<RimeSchemaOption>,
            latinLabel: String? = null,
            updateLast: Boolean = false
        ): String {
            if (currentIme != "rime") {
                return lastRimeSchema.takeIf { name ->
                    name.isNotBlank() && (schemas.isEmpty() || schemas.any { schemaNameMatches(it.name, name) })
                } ?: schemas.firstOrNull()?.name.orEmpty()
            }
            val fromSubMode = subModeName?.takeUnless { isRimeStatusText(it, latinLabel) }
            val fromAction = actionShortText?.takeUnless { isRimeStatusText(it, latinLabel) }
            val fromLast = lastRimeSchema.takeUnless { isRimeStatusText(it, latinLabel) }
            val candidates = listOfNotNull(fromSubMode, fromAction, fromLast)
            val matched = if (schemas.isNotEmpty()) {
                candidates.firstNotNullOfOrNull { cand ->
                    schemas.firstOrNull { schemaNameMatches(it.name, cand) }?.name
                } ?: schemas.first().name
            } else {
                candidates.firstOrNull().orEmpty()
            }
            if (updateLast && matched.isNotBlank()) {
                lastRimeSchema = matched
            }
            return matched
        }

        /** 构造长按地球键滑选列表条目与当前选中位置（纯函数，便于单测） */
        internal fun buildSlidePickerModel(
            ownEntries: List<InputMethodData>,
            currentIme: String,
            activeRimeSchema: String,
            enabledRimeSchemas: List<RimeSchemaOption>,
            formatRimeName: (String) -> String = { it },
            formatOtherName: (String, String) -> String = { _, fallback -> fallback }
        ): SlidePickerModel {
            val items = ArrayList<SlidePickerEntry>()
            var selected = 0
            ownEntries.forEach { e ->
                if (e.uniqueName == "rime" && enabledRimeSchemas.isNotEmpty()) {
                    enabledRimeSchemas.forEach { s ->
                        val isHit = currentIme == "rime" && (
                            enabledRimeSchemas.size == 1 || schemaNameMatches(s.name, activeRimeSchema)
                        )
                        if (isHit) selected = items.size
                        items += SlidePickerEntry(
                            uniqueName = "rime",
                            displayName = formatRimeName(s.name),
                            rimeSchema = s
                        )
                    }
                } else {
                    if (e.uniqueName == currentIme) selected = items.size
                    items += SlidePickerEntry(
                        uniqueName = e.uniqueName,
                        displayName = if (e.uniqueName == "rime") "中文" else formatOtherName(e.uniqueName, e.name)
                    )
                }
            }
            return SlidePickerModel(items, selected)
        }

        /**
         * 决策「轮换输入法」（Enumerate）的下一个目标：
         * - 启用多种语言时，按语言列表轮换（保持其他语言与默认中英切换体验）；切回中文时若当前方案未启用，纠偏到首个已启用中文方案。
         * - 仅启用中文且有多个已启用方案时，按序在已启用中文方案间轮换；若仅 1 个已启用方案（如白霜单方案），不轮换未启用方案。
         */
        internal fun resolveEnumerateSwitch(
            enabledImes: List<String>,
            currentIme: String,
            currentRimeSchema: String,
            lastEngineRimeSchema: String,
            enabledRimeSchemas: List<RimeSchemaOption>
        ): SwitchTarget {
            if (enabledImes.isEmpty()) return SwitchTarget.ShowAddMorePrompt
            if (enabledImes.size == 1) {
                if (enabledImes[0] == "rime" && enabledRimeSchemas.size > 1) {
                    val active = currentRimeSchema.ifBlank { lastEngineRimeSchema }
                    val idx = enabledRimeSchemas.indexOfFirst { schemaNameMatches(it.name, active) }
                    val next = enabledRimeSchemas[(idx + 1) % enabledRimeSchemas.size]
                    return SwitchTarget.ActivateRimeSchema(next)
                }
                return SwitchTarget.ShowAddMorePrompt
            }
            val idx = enabledImes.indexOf(currentIme)
            val nextIme = enabledImes[(idx + 1) % enabledImes.size]
            if (nextIme == "rime" && enabledRimeSchemas.isNotEmpty() && lastEngineRimeSchema.isNotBlank()) {
                val engineEnabled = enabledRimeSchemas.any { schemaNameMatches(it.name, lastEngineRimeSchema) }
                if (!engineEnabled) {
                    return SwitchTarget.ActivateRimeSchema(enabledRimeSchemas.first())
                }
            }
            return SwitchTarget.EnumerateFcitx
        }

        /**
         * 决策「最近两个输入法间切换」（LastUsed）的目标：
         * - 若上一次记录的是已停用的中文方案，忽略它并回退到合法轮换，绝不切回未启用方案。
         * - 其他语言（英文、日语、韩语、欧洲语言等）照常来回切换，不受影响。
         */
        internal fun resolveLastUsedSwitch(
            last: ImeRef?,
            enabledImes: List<String>,
            currentIme: String,
            currentRimeSchema: String,
            lastEngineRimeSchema: String,
            enabledRimeSchemas: List<RimeSchemaOption>
        ): SwitchTarget {
            val rimeEnabled = "rime" in enabledImes
            if (last != null && last.uniqueName == "rime" && rimeEnabled) {
                val targetSchema = enabledRimeSchemas.firstOrNull { schemaNameMatches(it.name, last.schema) }
                val sameAsCurrent = currentIme == "rime" &&
                    targetSchema != null &&
                    schemaNameMatches(currentRimeSchema, targetSchema.name)
                if (targetSchema != null && !sameAsCurrent) {
                    if (currentIme != "rime" &&
                        lastEngineRimeSchema.isNotBlank() &&
                        schemaNameMatches(lastEngineRimeSchema, targetSchema.name)
                    ) {
                        return SwitchTarget.ActivateIme("rime")
                    }
                    return SwitchTarget.ActivateRimeSchema(targetSchema)
                }
            }
            if (last != null &&
                last.uniqueName != "rime" &&
                last.uniqueName != currentIme &&
                last.uniqueName in enabledImes
            ) {
                return SwitchTarget.ActivateIme(last.uniqueName)
            }
            return resolveEnumerateSwitch(
                enabledImes = enabledImes,
                currentIme = currentIme,
                currentRimeSchema = currentRimeSchema,
                lastEngineRimeSchema = lastEngineRimeSchema,
                enabledRimeSchemas = enabledRimeSchemas
            )
        }

        internal fun fallbackRimeSchemasFromDisk(
            rimeDir: File,
            sharedDir: File? = null
        ): List<RimeSchemaOption> {
            val ids = when (val policy = parseDiskSchemaPolicy(rimeDir, sharedDir)) {
                is DiskSchemaPolicy.Explicit -> policy.ids
                is DiskSchemaPolicy.DynamicPatch -> parseExplicitSchemaIds(File(rimeDir, "build/default.yaml"))
                is DiskSchemaPolicy.Absent -> emptyList()
            }
            if (ids.isEmpty()) return emptyList()
            return ids.map { id ->
                val resolved = resolveSchemaNames(rimeDir, sharedDir, id)
                RimeSchemaOption(name = resolved.primary, actionId = -1, id = id)
            }
        }

        internal fun parseDiskSchemaPolicy(rimeDir: File, sharedDir: File? = null): DiskSchemaPolicy {
            val custom = File(rimeDir, "default.custom.yaml")
            if (custom.isFile) {
                val text = readYamlText(custom)
                if (text.isNotEmpty()) {
                    if (INCREMENTAL_SCHEMA_PATCH.containsMatchIn(text)) {
                        return DiskSchemaPolicy.DynamicPatch
                    }
                    val explicit = parseExplicitSchemaIds(text)
                    if (explicit.isNotEmpty()) {
                        return DiskSchemaPolicy.Explicit(explicit)
                    }
                    if (DYNAMIC_INCLUDE_OR_PATCH.containsMatchIn(text)) {
                        return DiskSchemaPolicy.DynamicPatch
                    }
                }
            }

            val userDefault = File(rimeDir, "default.yaml")
            if (userDefault.isFile) {
                val text = readYamlText(userDefault)
                if (text.isNotEmpty()) {
                    val explicit = parseExplicitSchemaIds(text)
                    if (explicit.isNotEmpty()) return DiskSchemaPolicy.Explicit(explicit)
                    if (DYNAMIC_INCLUDE_OR_PATCH.containsMatchIn(text)) return DiskSchemaPolicy.DynamicPatch
                }
            }

            val sharedDefault = sharedDir?.let { File(it, "default.yaml") }
            if (sharedDefault != null && sharedDefault.isFile) {
                val explicit = parseExplicitSchemaIds(readYamlText(sharedDefault))
                if (explicit.isNotEmpty()) return DiskSchemaPolicy.Explicit(explicit)
            }

            val builtDefault = File(rimeDir, "build/default.yaml")
            if (builtDefault.isFile) {
                val explicit = parseExplicitSchemaIds(readYamlText(builtDefault))
                if (explicit.isNotEmpty()) return DiskSchemaPolicy.Explicit(explicit)
            }

            return DiskSchemaPolicy.Absent
        }

        private fun readYamlText(file: File): String =
            runCatching {
                if (!file.isFile) "" else file.readText().removePrefix("\uFEFF").replace("\r\n", "\n")
            }.getOrDefault("")

        private fun parseExplicitSchemaIds(file: File): List<String> =
            parseExplicitSchemaIds(readYamlText(file))

        internal fun parseExplicitSchemaIds(text: String): List<String> {
            if (text.isBlank()) return emptyList()
            val lines = text.removePrefix("\uFEFF").replace("\r\n", "\n").lines()
            val out = ArrayList<String>()
            var i = 0
            while (i < lines.size) {
                val raw = lines[i]
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    i++
                    continue
                }
                val headMatch = SCHEMA_LIST_HEAD.find(raw)
                if (headMatch == null) {
                    i++
                    continue
                }
                val headIndent = headMatch.groupValues[1].length
                val rest = headMatch.groupValues[2].trim()
                if (rest.startsWith("[")) {
                    // 单行流式数组：schema_list: [ { schema: rime_frost }, ... ]
                    val flowText = rest.substringBefore('#')
                    INLINE_SCHEMA_ITEM.findAll(flowText).forEach { m ->
                        val id = m.groupValues[1].trim()
                        if (id.isNotEmpty() && id !in out) out.add(id)
                    }
                    if (out.isNotEmpty()) return out
                    i++
                    continue
                }
                if (rest.isNotEmpty() && !rest.startsWith("#")) {
                    i++
                    continue
                }
                // 块状列表
                i++
                while (i < lines.size) {
                    val itemRaw = lines[i]
                    val itemTrimmed = itemRaw.trim()
                    if (itemTrimmed.isEmpty() || itemTrimmed.startsWith("#")) {
                        i++
                        continue
                    }
                    val itemIndent = itemRaw.length - itemRaw.trimStart().length
                    if (itemIndent < headIndent || (itemIndent == headIndent && !itemTrimmed.startsWith("-"))) {
                        break
                    }
                    val m = SCHEMA_LIST_ITEM.find(itemRaw)
                    if (m != null) {
                        val id = m.groupValues[1].trim()
                        if (id.isNotEmpty() && id !in out) out.add(id)
                    }
                    i++
                }
                if (out.isNotEmpty()) return out
            }
            return out
        }

        private data class ResolvedSchemaNames(val primary: String, val aliases: Set<String>)

        private fun resolveSchemaNames(
            rimeDir: File,
            sharedDir: File?,
            schemaId: String
        ): ResolvedSchemaNames {
            val candidates = listOfNotNull(
                File(rimeDir, "$schemaId.schema.yaml"),
                File(rimeDir, "build/$schemaId.schema.yaml"),
                sharedDir?.let { File(it, "$schemaId.schema.yaml") }
            )
            val found = ArrayList<String>()
            for (f in candidates) {
                readSchemaName(f)?.let { if (it !in found) found += it }
            }
            val primary = found.firstOrNull() ?: DEFAULT_SCHEMA_NAMES[schemaId] ?: schemaId
            val aliases = LinkedHashSet<String>()
            found.forEach {
                aliases += it
                aliases += RimeSchemas.plainName(it)
            }
            DEFAULT_SCHEMA_NAMES[schemaId]?.let {
                aliases += it
                aliases += RimeSchemas.plainName(it)
            }
            aliases += primary
            aliases += RimeSchemas.plainName(primary)
            aliases += schemaId
            return ResolvedSchemaNames(primary, aliases)
        }

        private fun readSchemaName(file: File): String? {
            if (!file.isFile) return null
            var inSchema = false
            var found: String? = null
            runCatching {
                file.useLines { lines ->
                    for (rawLine in lines) {
                        val raw = rawLine.removePrefix("\uFEFF")
                        val trimmed = raw.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                        if (!raw[0].isWhitespace()) {
                            if (raw.startsWith("schema:")) {
                                inSchema = true
                                continue
                            } else if (inSchema) {
                                break
                            } else {
                                continue
                            }
                        }
                        if (inSchema) {
                            val m = SCHEMA_NAME_LINE.find(raw) ?: continue
                            found = parseYamlScalar(m.groupValues[1]).takeIf { it.isNotEmpty() }
                            if (found != null) break
                        }
                    }
                }
            }
            return found
        }

        private fun parseYamlScalar(raw: String): String {
            val v = raw.trim()
            if (v.isEmpty() || v[0] == '#') return ""
            if (v[0] == '"' || v[0] == '\'') return v.drop(1).substringBefore(v[0]).trim()
            return v.substringBefore(" #").substringBefore("\t#").trim()
        }
    }

    /** 按键底色本身可能就是半透明的，只能在它的基础上减淡，直接设透明度会变成一块亮灰 */
    private fun Int.fainter(ratio: Float) = alpha((this ushr 24) / 255f * ratio)
}
