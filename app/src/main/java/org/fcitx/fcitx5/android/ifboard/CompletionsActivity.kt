/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 编辑「个人补全词条」（ifb_completions.txt，安卓与电脑共用，随设置同步）。
 */
package org.fcitx.fcitx5.android.ifboard

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.MonetBackgroundView
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi

class CompletionsActivity : AppCompatActivity() {

    private lateinit var editor: EditText
    private var original = ""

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
            setTitleTextAppearance(this@CompletionsActivity, R.style.TextAppearance_Ifboard_Title)
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hintView = TextView(this).apply {
            text = "每行一条，打到前 4 个字母就会出现在候选里（邮箱、地址、常用链接……）。\n" +
                "也可以写「缩写 = 内容」，打出缩写就提示内容。\n" +
                "英文键盘和中文输入里都能用，电脑端 Ifboard 也会同步过去。"
            textSize = 13.5f
            setTextColor(p.textSecondary)
            setLineSpacing(0f, 1.25f)
            setPadding(dp(20f), dp(8f), dp(20f), dp(12f))
        }
        editor = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 15f
            setTextColor(p.text)
            setHintTextColor(p.muted)
            this.hint = "someone@example.com\nmail = someone@example.com"
            setHorizontallyScrolling(false)
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            background = GradientDrawable().apply {
                cornerRadius = WarmPaperUi.dpf(this@CompletionsActivity, 22f)
                setColor(p.glassBg)
                setStroke(dp(1f), p.glassBorder)
            }
        }
        column.addView(hintView)
        column.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            leftMargin = dp(16f); rightMargin = dp(16f); bottomMargin = dp(16f)
        })
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        root.addView(toolbar, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            toolbar.setPadding(bars.left, bars.top, bars.right, 0)
            toolbar.post {
                column.setPadding(bars.left, toolbar.height, bars.right, bars.bottom)
            }
            insets
        }

        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "个人补全词条"
        WarmPaperUi.styleGlassToolbar(toolbar)

        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { WordLearner.readManual(this@CompletionsActivity) }
            original = text
            editor.setText(text)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "保存").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) {
            save(finishAfter = true)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun save(finishAfter: Boolean) {
        val text = editor.text.toString()
        if (text == original) {
            if (finishAfter) finish()
            return
        }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { WordLearner.writeManual(this@CompletionsActivity, text) }.isSuccess
            }
            if (ok) {
                original = text
                IfboardSync.requestLightPush(this@CompletionsActivity)
                Toast.makeText(this@CompletionsActivity, "已保存，正在同步到其他设备", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@CompletionsActivity, "保存失败", Toast.LENGTH_SHORT).show()
            }
            if (finishAfter && ok) finish()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::editor.isInitialized && !isChangingConfigurations) save(finishAfter = false)
    }

    override fun onSupportNavigateUp(): Boolean {
        save(finishAfter = true)
        return true
    }
}
