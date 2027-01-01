/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 管理自动学到的词，以及忘记过的词（长按候选忘记的、在这里删掉的英文词）。中文来自 Rime 用户词库（[ChineseUserDict]），英文来自 [WordLearner]（删除后写入共享屏蔽表）。
 */
package org.fcitx.fcitx5.android.ifboard

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.MonetBackgroundView
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm

class LearnedWordsActivity : AppCompatActivity() {

    private class Item(
        val word: String,
        val meta: String,
        val recoverable: DictLearnManager.DeletedCandidate? = null
    )

    private enum class Tab(val label: String) { Chinese("中文"), English("英文"), Forgotten("已忘记") }

    private var tab = Tab.Chinese
    private val chinese get() = tab == Tab.Chinese
    private var all: List<Item> = emptyList()
    private val items = ArrayList<Item>()
    private var loadJob: kotlinx.coroutines.Job? = null
    private var deleting = false
    private lateinit var hintView: TextView
    private lateinit var searchView: EditText
    private lateinit var tabs: List<TextView>
    private lateinit var adapter: WordAdapter
    private lateinit var summaryView: TextView
    private lateinit var emptyView: TextView
    private lateinit var recycler: RecyclerView
    private var clearMenuItem: MenuItem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Ifboard_Page)
        super.onCreate(savedInstanceState)
        WarmPaperUi.enableEdgeToEdge(this)
        val p = WarmPaperUi.palette(this)
        fun dp(v: Float) = WarmPaperUi.dp(this, v)

        val root = FrameLayout(this)
        root.addView(MonetBackgroundView(this), FrameLayout.LayoutParams(-1, -1))

        val toolbar = Toolbar(this).apply {
            elevation = 0f
            setTitleTextAppearance(this@LearnedWordsActivity, R.style.TextAppearance_Ifboard_Title)
        }

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        hintView = TextView(this).apply {
            textSize = 13.5f
            setTextColor(p.textSecondary)
            setLineSpacing(0f, 1.25f)
            setPadding(dp(20f), dp(8f), dp(20f), dp(6f))
        }

        summaryView = TextView(this).apply {
            textSize = 12.5f
            setTextColor(p.muted)
            setPadding(dp(20f), dp(2f), dp(20f), dp(10f))
        }

        val listContainer = FrameLayout(this)
        adapter = WordAdapter(p)
        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@LearnedWordsActivity)
            this.adapter = this@LearnedWordsActivity.adapter
            clipToPadding = false
            setPadding(dp(16f), dp(2f), dp(16f), dp(16f))
        }

        emptyView = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(p.muted)
            setLineSpacing(0f, 1.35f)
            setPadding(dp(32f), dp(48f), dp(32f), dp(48f))
            visibility = View.GONE
        }

        listContainer.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        listContainer.addView(emptyView, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        tabs = Tab.entries.map { t ->
            TextView(this).apply {
                text = t.label
                textSize = 14.5f
                gravity = Gravity.CENTER
                setPadding(0, dp(9f), 0, dp(9f))
                setOnClickListener { switchTab(t) }
            }
        }
        val segment = LinearLayout(this).apply {
            background = WarmPaperUi.pillDrawable(this@LearnedWordsActivity, p.brandSoft)
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
            tabs.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        }
        searchView = EditText(this).apply {
            hint = "搜索"
            textSize = 15f
            isSingleLine = true
            setTextColor(p.text)
            setHintTextColor(p.muted)
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = WarmPaperUi.pillDrawable(this@LearnedWordsActivity, p.cardBg, p.borderStrong, 0.8f)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) = applyFilter()
            })
        }
        fun side(top: Float) = LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16f); rightMargin = dp(16f); topMargin = dp(top)
        }
        column.addView(segment, side(8f))
        column.addView(hintView)
        column.addView(searchView, side(0f).apply { bottomMargin = dp(8f) })
        column.addView(summaryView)
        column.addView(listContainer, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        root.addView(toolbar, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            toolbar.setPadding(bars.left, bars.top, bars.right, 0)
            toolbar.post {
                column.setPadding(bars.left, toolbar.height, bars.right, bars.bottom)
            }
            insets
        }

        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "学到的词"
        WarmPaperUi.styleGlassToolbar(toolbar)

        switchTab(Tab.Chinese)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        clearMenuItem = menu.add(0, MENU_CLEAR_ALL, 0, "全部清除").apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            isVisible = tab == Tab.English && all.isNotEmpty()
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == MENU_CLEAR_ALL) {
            confirmClearAll()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun switchTab(to: Tab) {
        tab = to
        val p = WarmPaperUi.palette(this)
        tabs.forEachIndexed { i, view ->
            val on = i == to.ordinal
            view.background = if (on) WarmPaperUi.pillDrawable(this, p.surface, p.borderStrong, 0.8f) else null
            view.setTextColor(if (on) p.brandInk else p.textSecondary)
        }
        hintView.text = when (to) {
            Tab.Chinese -> "打过的词会越用越靠前。删掉以后不再优先出现，其他设备同步后也会删掉；以后再打会重新学。"
            Tab.English -> "英文和字母数字词打过 2 次就会出现在补全里。删掉以后不再学习，其他设备同步后也一样。"
            Tab.Forgotten -> "长按候选词可屏蔽，选择「恢复」可取消屏蔽。"
        }
        all = emptyList()
        applyFilter()
        reload()
    }

    private fun reload() {
        loadJob?.cancel()
        val now = tab
        val zh = now == Tab.Chinese
        summaryView.text = "正在读取…"
        emptyView.visibility = View.GONE
        loadJob = lifecycleScope.launch {
            val ctx = this@LearnedWordsActivity
            all = withContext(Dispatchers.IO) { load(now) }
            applyFilter()
            // 刚打的词还在引擎手里：先显示已有的，再让引擎导出一次
            if (zh && withContext(Dispatchers.IO) { ChineseUserDict.stale(ctx) }) {
                summaryView.text = "正在整理最近打的词…"
                all = withContext(Dispatchers.IO) { IfboardSync.rimeSync(); load(now) }
                applyFilter()
            }
        }
    }

    private fun load(t: Tab): List<Item> = when (t) {
        Tab.Chinese -> ChineseUserDict.list(this).map { Item(it.text, "用过 ${it.count} 次") }
        Tab.English -> WordLearner.listLearned(this).map {
            Item(it.word, "用过 ${it.count} 次" + if (it.fromSync) " · 已同步" else "")
        }
        Tab.Forgotten -> {
            val dir = WordLearner.rimeDir(this)
            val history = DictLearnManager.readDeletedHistory(dir)
            val blockedHistory = history
                .filter { it.kind != DictLearnManager.DeletedKind.RIME_USERDB }
                .associateBy { it.text.lowercase() }
            val userDbItems = history
                .filter { it.kind == DictLearnManager.DeletedKind.RIME_USERDB }
                .map { Item(it.text, "已清除词频 · 可恢复", recoverable = it) }
            val blockedItems = WordLearner.readBlocked(dir).sorted().map { w ->
                val hit = blockedHistory[w]
                Item(hit?.text ?: w, "", recoverable = hit)
            }
            userDbItems + blockedItems
        }
    }

    private fun applyFilter() {
        val q = searchView.text.toString().trim()
        items.clear()
        items.addAll(if (q.isEmpty()) all else all.filter { it.word.contains(q, ignoreCase = true) })
        adapter.notifyDataSetChanged()
        renderState()
    }

    private fun renderState() {
        val empty = items.isEmpty()
        emptyView.text = if (all.isNotEmpty()) "没有找到" else when (tab) {
            Tab.Chinese -> "暂无已学习的中文词"
            Tab.English -> "暂无已学习的英文词"
            Tab.Forgotten -> "没有忘记过的词"
        }
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        recycler.visibility = if (empty) View.GONE else View.VISIBLE
        summaryView.text = if (empty) "" else "共 ${items.size} 个词" + if (tab == Tab.Forgotten) "" else "，常用的在前"
        clearMenuItem?.isVisible = tab == Tab.English && all.isNotEmpty()
    }

    private fun deleteItem(position: Int) {
        val item = items.getOrNull(position) ?: return
        if (deleting) return
        deleting = true
        val now = tab
        val zh = now == Tab.Chinese
        if (zh) summaryView.text = "正在删除「${item.word}」…"
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val ctx = this@LearnedWordsActivity
                    when (now) {
                        Tab.Chinese -> ChineseUserDict.delete(ctx, item.word)
                        Tab.English -> { WordLearner.deleteLearned(ctx, item.word); true }
                        Tab.Forgotten -> {
                            val rec = item.recoverable
                            if (rec != null) {
                                DictLearnManager.restoreCandidate(ctx, rec)
                            } else {
                                WordLearner.unblock(WordLearner.rimeDir(ctx), item.word)
                            }
                        }
                    }
                }.getOrDefault(false)
            }
            deleting = false
            if (ok && !zh) IfboardSync.requestLightPush(this@LearnedWordsActivity)
            if (now == tab) {
                if (ok) all = all.filter { it !== item }
                val idx = items.indexOf(item)
                if (ok && idx >= 0) {
                    items.removeAt(idx)
                    adapter.notifyItemRemoved(idx)
                }
                renderState()
            }
            Toast.makeText(this@LearnedWordsActivity, when {
                !ok -> "没有成功，请稍后再试"
                now == Tab.Forgotten -> "已恢复「${item.word}」"
                else -> "已删除「${item.word}」"
            }, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmClearAll() {
        if (tab != Tab.English || all.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("清除全部英文词？")
            .setMessage("这 ${all.size} 个词以后都不再学习和补全，并会同步到其他设备。中文词不受影响。")
            .setPositiveButton("全部清除") { _, _ ->
                lifecycleScope.launch {
                    val removed = withContext(Dispatchers.IO) {
                        runCatching { WordLearner.clearAllLearned(this@LearnedWordsActivity) }.getOrDefault(-1)
                    }
                    if (removed >= 0) {
                        all = emptyList()
                        applyFilter()
                        IfboardSync.requestLightPush(this@LearnedWordsActivity)
                        Toast.makeText(
                            this@LearnedWordsActivity,
                            "已清除 $removed 个词，正在同步到其他设备",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(this@LearnedWordsActivity, "清除失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .create()
            .showWarm(destructive = true)
    }

    private inner class WordAdapter(private val p: WarmPaperUi.Palette) : RecyclerView.Adapter<WordHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): WordHolder {
            val ctx = parent.context
            fun dp(v: Float) = WarmPaperUi.dp(ctx, v)

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(12f), dp(12f), dp(12f))
                background = GradientDrawable().apply {
                    cornerRadius = WarmPaperUi.dpf(ctx, 18f)
                    setColor(p.cardBg)
                    setStroke(dp(1f), p.glassBorder)
                }
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8f)
                }
            }

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            val wordTv = TextView(ctx).apply {
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(p.text)
                isSingleLine = true
            }
            val metaTv = TextView(ctx).apply {
                textSize = 12.5f
                setTextColor(p.muted)
                isSingleLine = true
            }
            textCol.addView(wordTv)
            textCol.addView(metaTv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2f) })

            val deleteBtn = TextView(ctx).apply {
                text = "删除"
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
                isClickable = true
                isFocusable = true
            }

            card.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(12f) })
            card.addView(deleteBtn, LinearLayout.LayoutParams(-2, -2))
            return WordHolder(card, wordTv, metaTv, deleteBtn)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: WordHolder, position: Int) {
            val item = items[position]
            holder.wordTv.text = item.word
            holder.metaTv.text = item.meta
            holder.metaTv.visibility = if (item.meta.isEmpty()) View.GONE else View.VISIBLE
            val restore = tab == Tab.Forgotten
            holder.deleteBtn.text = if (restore) "恢复" else "删除"
            val tint = if (restore) p.brandInk else p.error
            holder.deleteBtn.setTextColor(tint)
            holder.deleteBtn.background = WarmPaperUi.pillRipple(
                holder.deleteBtn.context,
                fillColor = (tint and 0x00FFFFFF) or 0x1A000000,
                strokeColor = (tint and 0x00FFFFFF) or 0x4D000000,
                strokeDp = 1f
            )
            holder.deleteBtn.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) deleteItem(pos)
            }
        }
    }

    private class WordHolder(
        root: View,
        val wordTv: TextView,
        val metaTv: TextView,
        val deleteBtn: TextView
    ) : RecyclerView.ViewHolder(root)

    companion object {
        private const val MENU_CLEAR_ALL = 1
    }
}
