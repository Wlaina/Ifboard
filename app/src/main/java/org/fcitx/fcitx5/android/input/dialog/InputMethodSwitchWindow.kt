/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.input.dialog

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
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.ifboard.WordLearner
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.GboardFont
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
        setTextColor(theme.altKeyTextColor)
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
                setColor(if (selected) theme.genericActiveBackgroundColor else theme.keyBackgroundColor.alpha(0.82f))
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
                setColor(theme.keyBackgroundColor.alpha(0.45f))
            }
        }
        container.addView(TextView(context).apply {
            text = "中文"
            textSize = 12f
            setTextColor(theme.altKeyTextColor)
            letterSpacing = 0.04f
            setPadding(dp(10), dp(2), dp(8), dp(4))
        })
        schemas.forEachIndexed { idx, schema ->
            val selected = currentIme == "rime" && schema.name == activeSchema
            val itemView = row(
                name = schema.name,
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
            for (attempt in 0 until 5) {
                val actions = runCatching { api.statusArea() }.getOrDefault(emptyArray())
                val latest = extractRimeSchemas(actions, latinLabel)
                if (!latest.isNullOrEmpty()) {
                    cachedRimeSchemas = latest
                    val hit = latest.firstOrNull { it.name == target.name }
                    if (hit != null) {
                        resolvedId = hit.actionId
                        break
                    }
                }
                if (attempt < 4) delay(30)
            }
            val finalId = if (resolvedId >= 0) resolvedId else target.actionId
            if (finalId >= 0) {
                api.activateAction(finalId)
            }
            lastRimeSchema = target.name
        }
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
            val isEnglish = e.uniqueName.startsWith("keyboard-")
            val isRime = e.uniqueName == "rime"
            if (isRime && rimeSchemas.size > 1) {
                addRow(rimeSchemaGroup(rimeSchemas, current, activeRimeSchema))
            } else {
                addRow(
                    row(
                        if (isRime) "中文" else e.name,
                        when {
                            isEnglish -> "英文键盘"
                            isRime -> activeRimeSchema.ifBlank {
                                lastRimeSchema.ifBlank { rimeSchemas.firstOrNull()?.name ?: "拼音" }
                            }
                            else -> null
                        },
                        e.uniqueName == current,
                        if (isEnglish) R.drawable.ic_baseline_keyboard_24 else R.drawable.ic_baseline_language_24
                    ) {
                        fcitx.launchOnReady { it.activateIme(e.uniqueName) }
                        windowManager.attachWindow(KeyboardWindow)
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
            if (!liveSchemas.isNullOrEmpty()) {
                cachedRimeSchemas = liveSchemas
            }
            val schemas = when {
                !liveSchemas.isNullOrEmpty() -> liveSchemas
                cachedRimeSchemas.isNotEmpty() -> cachedRimeSchemas
                entries.any { !it.ime && it.uniqueName == "rime" } ->
                    fallbackRimeSchemasFromDisk(WordLearner.rimeDir(service))
                else -> emptyList()
            }
            val activeSchema = if (current == "rime") {
                val fromSubMode = currentEntry.subMode.name.takeIf { it.isNotBlank() }
                val fromAction = actions.firstOrNull { it.name == RIME_IM_ACTION }?.shortText?.takeIf { it.isNotBlank() }
                val resolved = fromSubMode ?: fromAction ?: lastRimeSchema
                if (resolved.isNotBlank() && schemas.any { it.name == resolved }) {
                    lastRimeSchema = resolved
                    resolved
                } else {
                    lastRimeSchema
                }
            } else {
                lastRimeSchema
            }
            service.lifecycleScope.launch { build(entries, current, schemas, activeSchema) }
        }
    }

    override fun onDetached() {}

    data class RimeSchemaOption(val name: String, val actionId: Int)

    companion object {
        const val RIME_IM_ACTION = "fcitx-rime-im"

        private val LATIN_LABELS = setOf(
            "Latin Mode",
            "拉丁文模式",
            "西文模式",
            "拉丁模式",
            "英文模式"
        )

        private val DEFAULT_SCHEMA_NAMES = mapOf(
            "rime_ice" to "雾凇拼音",
            "double_pinyin_flypy" to "小鹤双拼"
        )

        /** 最近一次的 Rime 方案名（雾凇拼音 / 小鹤双拼），由键盘在切换输入法时记下 */
        @Volatile
        var lastRimeSchema: String = ""

        /** 最近一次从 Rime 状态栏动作里读到的方案列表（切到英文键盘后打开面板仍可列出） */
        @Volatile
        var cachedRimeSchemas: List<RimeSchemaOption> = emptyList()

        /**
         * 从 fcitx5-rime 的 statusArea actions 中提取 schema_list 对应的方案菜单项。
         * 返回 null 表示当前 actions 中没有 fcitx-rime-im（例如当前在英文键盘），调用方应保留缓存。
         */
        fun extractRimeSchemas(actions: Array<Action>, latinLabel: String? = null): List<RimeSchemaOption>? {
            val rimeIm = actions.firstOrNull { it.name == RIME_IM_ACTION } ?: return null
            val menu = rimeIm.menu ?: return emptyList()
            val beforeSeparator = menu.takeWhile { !it.isSeparator }
            if (beforeSeparator.isEmpty()) return emptyList()

            val firstText = beforeSeparator.first().shortText
            val skipFirst = firstText in LATIN_LABELS || (!latinLabel.isNullOrBlank() && firstText == latinLabel)
            val schemaActions = if (skipFirst) beforeSeparator.drop(1) else beforeSeparator
            return schemaActions
                .filter { it.shortText.isNotBlank() }
                .map { RimeSchemaOption(name = it.shortText, actionId = it.id) }
        }

        fun cacheRimeSchemasFromActions(actions: Array<Action>, latinLabel: String? = null) {
            val schemas = extractRimeSchemas(actions, latinLabel) ?: return
            if (schemas.isNotEmpty()) {
                cachedRimeSchemas = schemas
                val currentShort = actions.firstOrNull { it.name == RIME_IM_ACTION }?.shortText.orEmpty()
                if (currentShort.isNotBlank() && schemas.any { it.name == currentShort }) {
                    lastRimeSchema = currentShort
                }
            }
        }

        /** 冷启动尚未切换到 Rime 时，从 default.custom.yaml / default.yaml 读取 schema_list 兜底显示 */
        internal fun fallbackRimeSchemasFromDisk(rimeDir: File): List<RimeSchemaOption> {
            val ids = parseSchemaIds(File(rimeDir, "default.custom.yaml"))
                .ifEmpty { parseSchemaIds(File(rimeDir, "default.yaml")) }
            if (ids.isEmpty()) return emptyList()
            return ids.map { id ->
                val name = resolveSchemaName(rimeDir, id) ?: DEFAULT_SCHEMA_NAMES[id] ?: id
                RimeSchemaOption(name = name, actionId = -1)
            }
        }

        private fun parseSchemaIds(file: File): List<String> {
            if (!file.isFile) return emptyList()
            val out = ArrayList<String>()
            var inList = false
            runCatching {
                file.forEachLine { raw ->
                    val line = raw.trim()
                    if (line.startsWith("#") || line.isEmpty()) return@forEachLine
                    if (line.startsWith("schema_list:")) {
                        inList = true
                        return@forEachLine
                    }
                    if (inList) {
                        if (line.startsWith("- schema:")) {
                            val id = line.removePrefix("- schema:")
                                .substringBefore('#')
                                .trim()
                                .trim('"', '\'')
                            if (id.isNotEmpty() && id !in out) out.add(id)
                        } else if (!line.startsWith("-")) {
                            inList = false
                        }
                    }
                }
            }
            return out
        }

        private fun resolveSchemaName(rimeDir: File, schemaId: String): String? {
            val candidates = listOf(
                File(rimeDir, "$schemaId.schema.yaml"),
                File(rimeDir, "build/$schemaId.schema.yaml")
            )
            for (f in candidates) {
                if (!f.isFile) continue
                var inSchema = false
                var found: String? = null
                runCatching {
                    f.forEachLine { raw ->
                        if (found != null) return@forEachLine
                        val trimmed = raw.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachLine
                        if (raw == "schema:" || trimmed == "schema:") {
                            inSchema = true
                            return@forEachLine
                        }
                        if (inSchema) {
                            if (!raw[0].isWhitespace()) {
                                inSchema = false
                            } else if (trimmed.startsWith("name:")) {
                                found = trimmed.removePrefix("name:")
                                    .substringBefore('#')
                                    .trim()
                                    .trim('"', '\'')
                                    .takeIf { it.isNotEmpty() }
                            }
                        }
                    }
                }
                if (found != null) return found
            }
            return null
        }
    }
}
