/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「键盘大小」分类页
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.KeyboardResize
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategorySizeFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard, AppPrefs.getInstance().advanced) {

    private val args by lazyRoute<SettingsRoute.CategorySize>()

    override val canTryKeyboard get() = true

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("高度") {
            addKeyedPreference("ifb_resize_drag", "拖动调整", "弹出键盘，拖着边改大小。菜单里的「键盘大小」也能打开") { dragToResize() }
            addManaged(kb, "keyboard_height_percent")
            addManaged(AppPrefs.getInstance().advanced, "keyboard_height_percent_base")
        }
        // 平板有自己的分体设置（「平板」分类）
        if (!org.fcitx.fcitx5.android.input.keyboard.DeviceType.isTablet) {
            screen.addSection("手机横过来时") {
                addManaged(kb, "ifb_landscape_split", "ifb_landscape_split_gesture", "ifb_landscape_gap", "ifb_split_twins")
            }
            screen.addSection("横屏数字区") {
                addManaged(kb, "ifb_side_pad", "ifb_side_pad_width", "ifb_side_pad_order")
            }
        }
        screen.addSection("留白") {
            addManaged(kb, "keyboard_side_padding", "keyboard_bottom_padding", "ifb_flush_bottom")
        }
    }

    private fun dragToResize() {
        val ctx = requireContext()
        if (!InputMethodUtil.isSelected()) {
            Toast.makeText(ctx, "请先切换至 Ifboard", Toast.LENGTH_SHORT).show()
            return
        }
        val editor = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "键盘测试"
        }
        val box = FrameLayout(ctx).apply {
            val pad = WarmPaperUi.dp(ctx, 20f)
            setPadding(pad, WarmPaperUi.dp(ctx, 8f), pad, 0)
            addView(editor)
        }
        KeyboardResize.requested = true
        val dialog = AlertDialog.Builder(ctx)
            .setTitle("调整键盘尺寸")
            .setView(box)
            .setPositiveButton("完成", null)
            .setOnDismissListener {
                KeyboardResize.requested = false
                // 高度、留白的数字跟着刷新
                listView?.adapter?.notifyDataSetChanged()
            }
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.showWarm()
        editor.requestFocus()
    }
}
