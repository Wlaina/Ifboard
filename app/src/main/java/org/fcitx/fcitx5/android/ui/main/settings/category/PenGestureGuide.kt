/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「笔势怎么画」——五种笔势的小图示，下面可以马上试
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm

object PenGestureGuide {

    /** [d] 是笔画，横竖都按 0～100 算 */
    private class Row(val sample: String, val title: String, val how: String, val d: String)

    private val rows = listOf(
        Row("今天", "删除", "在字上来回涂几下，或者画一条波浪线", "20,30 80,38 20,46 80,54 20,62 80,70"),
        Row("今天", "选中", "把字圈起来", "50,14 22,24 14,50 22,78 50,88 78,78 86,50 78,24 52,14"),
        Row("今天", "插入", "在两个字中间画「^」，光标就过去，接着写", "36,90 50,58 64,90"),
        Row("今天", "分开或连上", "在两个字中间画一竖：没空格就加上，有空格就去掉", "50,8 50,92"),
        Row("今天", "换行", "在两个字中间画一竖再往左拐，后面的字到下一行", "54,8 54,80 18,80")
    )

    @SuppressLint("ViewConstructor")
    private class Sample(ctx: Context, private val row: Row, color: Int, ink: Int) : View(ctx) {
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textAlign = Paint.Align.CENTER
        }
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = ink
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = WarmPaperUi.dp(ctx, 2.5f).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            text.textSize = height * .42f
            canvas.drawText(row.sample, width / 2f, height / 2f - (text.ascent() + text.descent()) / 2, text)
            val path = Path()
            row.d.split(' ').forEachIndexed { i, p ->
                val (x, y) = p.split(',').map { it.toFloat() / 100 }
                if (i == 0) path.moveTo(x * width, y * height) else path.lineTo(x * width, y * height)
            }
            canvas.drawPath(path, pen)
        }
    }

    fun show(ctx: Context) {
        val c = WarmPaperUi.palette(ctx)
        fun dp(v: Float) = WarmPaperUi.dp(ctx, v)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(4f), dp(20f), dp(4f))
        }
        rows.forEach { r ->
            box.addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Sample(ctx, r, c.text, c.brand), LinearLayout.LayoutParams(dp(72f), dp(52f)))
                addView(TextView(ctx).apply {
                    text = "${r.title}\n${r.how}"
                    textSize = 14f
                    setTextColor(c.text)
                    setPadding(dp(12f), dp(4f), 0, dp(4f))
                }, LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        box.addView(EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            setText("今天天气真好 hello world")
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
        AlertDialog.Builder(ctx)
            .setTitle("笔势怎么画")
            .setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton("好", null)
            .create().showWarm()
    }
}
