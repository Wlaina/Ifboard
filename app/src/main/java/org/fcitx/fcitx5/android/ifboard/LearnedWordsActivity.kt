/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 管理自动学到的词（查看、单个删除或全部清除；删除后写入共享屏蔽表 ifb_learn_block.txt）。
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

    private val items = ArrayList<WordLearner.LearnedWord>()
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

        val hintView = TextView(this).apply {
            text = "平时在英文或中文里多打几次的新词会自动学进来（打过 2 次以上参与补全）。\n" +
                "删除后会加入共享屏蔽表（ifb_learn_block.txt），其他设备同步后也不会再恢复。"
            textSize = 13.5f
            setTextColor(p.textSecondary)
            setLineSpacing(0f, 1.25f)
            setPadding(dp(20f), dp(8f), dp(20f), dp(6f))
        }

        summaryView = TextView(this).apply {
            textSize = 12.5f
            setTextColor(p.muted)
            setPadding(dp(20f), dp(2f), dp(20f), dp(10f))
            text = "正在读取…"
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
            text = "还没有学到的词\n平时在英文或中文里常打的新词（如 Ifboard）会自动记录在这里"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(p.muted)
            setLineSpacing(0f, 1.35f)
            setPadding(dp(32f), dp(48f), dp(32f), dp(48f))
            visibility = View.GONE
        }

        listContainer.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        listContainer.addView(emptyView, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        column.addView(hintView)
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

        reload()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        clearMenuItem = menu.add(0, MENU_CLEAR_ALL, 0, "全部清除").apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            isVisible = items.isNotEmpty()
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

    private fun reload() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                WordLearner.listLearned(this@LearnedWordsActivity)
            }
            items.clear()
            items.addAll(loaded)
            adapter.notifyDataSetChanged()
            renderState()
        }
    }

    private fun renderState() {
        val empty = items.isEmpty()
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        recycler.visibility = if (empty) View.GONE else View.VISIBLE
        summaryView.text = if (empty) "当前没有可管理的学词条目" else "共 ${items.size} 个词 · 按使用次数排序"
        clearMenuItem?.isVisible = !empty
    }

    private fun deleteItem(position: Int) {
        val item = items.getOrNull(position) ?: return
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { WordLearner.deleteLearned(this@LearnedWordsActivity, item.word) }.isSuccess
            }
            if (ok) {
                val idx = items.indexOfFirst { it.word.equals(item.word, ignoreCase = true) }
                if (idx >= 0) {
                    items.removeAt(idx)
                    adapter.notifyItemRemoved(idx)
                }
                renderState()
                IfboardSync.requestLightPush(this@LearnedWordsActivity)
                Toast.makeText(this@LearnedWordsActivity, "已删除「${item.word}」并加入屏蔽表", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@LearnedWordsActivity, "删除失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirmClearAll() {
        if (items.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("清除全部学到的词？")
            .setMessage("这会把当前列出的 ${items.size} 个词全部加入共享屏蔽表，并清空本机英文学词记录。会马上同步到其他设备。")
            .setPositiveButton("全部清除") { _, _ ->
                lifecycleScope.launch {
                    val removed = withContext(Dispatchers.IO) {
                        runCatching { WordLearner.clearAllLearned(this@LearnedWordsActivity) }.getOrDefault(-1)
                    }
                    if (removed >= 0) {
                        items.clear()
                        adapter.notifyDataSetChanged()
                        renderState()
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
                setTextColor(p.error)
                setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
                background = WarmPaperUi.pillRipple(
                    ctx,
                    fillColor = (p.error and 0x00FFFFFF) or 0x1A000000,
                    strokeColor = (p.error and 0x00FFFFFF) or 0x4D000000,
                    strokeDp = 1f
                )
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
            val source = when {
                item.fromLocal && item.fromSync -> "英文键盘 · 已同步"
                item.fromLocal -> "英文键盘"
                else -> "同步词库"
            }
            holder.metaTv.text = "使用 ${item.count} 次 · $source"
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
