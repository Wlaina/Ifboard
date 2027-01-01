/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 备份和恢复要用到的几个弹窗
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.BackupSecrets
import org.fcitx.fcitx5.android.data.ImportedDictBackup
import org.fcitx.fcitx5.android.ifboard.Redownload
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.utils.toast

object BackupDialogs {

    private fun column(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val pad = WarmPaperUi.dp(ctx, 24f)
        setPadding(pad, WarmPaperUi.dp(ctx, 8f), pad, 0)
        minimumWidth = WarmPaperUi.dp(ctx, 320f)
    }

    private fun LinearLayout.note(text: String) = TextView(context).also { v ->
        v.text = text
        v.setTextColor(WarmPaperUi.palette(context).textSecondary)
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        v.setLineSpacing(WarmPaperUi.dpf(context, 2f), 1.05f)
        addView(v)
    }

    private fun LinearLayout.password(hintText: String) = EditText(context).also { v ->
        v.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        v.hint = hintText
        // 不让系统把打到一半的密码存进页面状态
        v.isSaveEnabled = false
        addView(v)
    }

    /**
     * 备份前问要不要带上密码这些，默认不带。[onReady] 拿到的是已经加密好的，null 是不带。
     * 这台手机上一样都没有时不用问
     */
    fun askSecrets(
        ctx: Context,
        scope: LifecycleCoroutineScope,
        includeImportedDicts: Boolean = ImportedDictBackup.DEFAULT_BACKUP_IMPORTED_DICTS,
        cloud: Boolean = false,
        onReady: (ByteArray?) -> Unit
    ) {
        scope.launch {
            val mine = withContext(Dispatchers.IO) { BackupSecrets.collect(ctx) }
            if (mine.isEmpty) return@launch onReady(null)
            val p = WarmPaperUi.palette(ctx)
            val box = column(ctx)
            val check = CheckBox(ctx).apply {
                text = "包含密码、配对、登录信息和接口密钥"
                setTextColor(p.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                buttonTintList = ColorStateList.valueOf(p.brand)
            }
            box.addView(check)
            box.note("以上信息使用备份密码加密。忘记密码将无法恢复这部分信息，其他内容不受影响。")
            box.note(ImportedDictBackup.exportDictNotice(includeImportedDicts, cloud)).apply {
                setPadding(0, WarmPaperUi.dp(ctx, 8f), 0, 0)
            }
            val fields = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, WarmPaperUi.dp(ctx, 8f), 0, 0)
                isVisible = false
            }
            val first = fields.password("设一个备份密码")
            val again = fields.password("再输一次")
            box.addView(fields)
            check.setOnCheckedChangeListener { _, on ->
                fields.isVisible = on
                if (on) first.requestFocus()
            }
            val dialog = AlertDialog.Builder(ctx)
                .setTitle("备份")
                .setView(box)
                .setPositiveButton("备份", null)
                .setNegativeButton("取消", null)
                .create()
            dialog.showWarm()
            val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ok.setOnClickListener {
                if (!check.isChecked) {
                    dialog.dismiss()
                    return@setOnClickListener onReady(null)
                }
                val pw = first.text.toString()
                if (pw.length < BackupSecrets.MIN_PASSWORD) {
                    first.error = "至少 ${BackupSecrets.MIN_PASSWORD} 个字"
                    first.requestFocus()
                    return@setOnClickListener
                }
                if (pw != again.text.toString()) {
                    again.error = "两次不一样"
                    again.requestFocus()
                    return@setOnClickListener
                }
                ok.isEnabled = false
                dialog.setCanceledOnTouchOutside(false)
                scope.launch {
                    val sealed = withContext(Dispatchers.Default) { BackupSecrets.seal(mine, pw) }
                    // 加密的这一两秒里点了取消
                    if (!dialog.isShowing) return@launch
                    dialog.dismiss()
                    onReady(sealed)
                }
            }
        }
    }

    /** 恢复时要备份密码。[onDone] 拿到 null 是跳过这部分，其他照常恢复 */
    fun askPassword(
        ctx: Context,
        scope: LifecycleCoroutineScope,
        blob: ByteArray,
        includesImportedDicts: Boolean? = null,
        onCancel: () -> Unit,
        onDone: (BackupSecrets.Payload?) -> Unit
    ) {
        val box = column(ctx)
        val dictHint = includesImportedDicts?.let { "\n\n" + ImportedDictBackup.restoreDictNotice(it) }.orEmpty()
        box.note("输入备份密码将覆盖本机密码、配对、登录信息和接口密钥。\n\n跳过后保留本机凭据，继续恢复其他内容。$dictHint")
        val edit = box.password("备份密码")
        val dialog = AlertDialog.Builder(ctx)
            .setTitle("输入备份密码")
            .setView(box)
            .setPositiveButton("恢复", null)
            .setNegativeButton("跳过") { _, _ -> onDone(null) }
            .setNeutralButton("取消") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.showWarm()
        val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        ok.setOnClickListener {
            val pw = edit.text.toString()
            if (pw.isEmpty()) return@setOnClickListener
            ok.isEnabled = false
            scope.launch {
                val opened = withContext(Dispatchers.Default) { runCatching { BackupSecrets.open(blob, pw) } }
                ok.isEnabled = true
                if (!dialog.isShowing) return@launch
                val payload = opened.getOrNull()
                if (payload == null) {
                    edit.error = if (opened.isSuccess) "密码不对" else "这部分已损坏，只能跳过"
                    return@launch
                }
                dialog.dismiss()
                onDone(payload)
            }
        }
        edit.requestFocus()
    }

    /** 原来那台手机上有、这台还没有的词库和模型，默认全选 */
    fun offerDownloads(ctx: Context, items: List<Redownload.Item>, onClosed: () -> Unit = {}): AlertDialog {
        val picked = BooleanArray(items.size) { true }
        return AlertDialog.Builder(ctx)
            .setTitle("这些没放进备份，要下载吗？")
            .setMultiChoiceItems(items.map { it.title }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("下载") { _, _ ->
                val chosen = items.filterIndexed { i, _ -> picked[i] }
                if (chosen.isNotEmpty()) {
                    Redownload.download(chosen)
                    ctx.toast("开始下载，会一个一个来")
                }
            }
            .setNegativeButton("以后再说") { _, _ -> ctx.toast("可稍后在「备份与恢复」中下载") }
            .setOnDismissListener { onClosed() }
            .create()
            .also { it.showWarm() }
    }
}
