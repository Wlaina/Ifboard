/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 「手写」分类页
 */
package org.fcitx.fcitx5.android.ui.main.settings.category

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ifboard.UpdateUi
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingEngine
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingModel
import org.fcitx.fcitx5.android.ifboard.handwriting.HandwritingPrefs
import org.fcitx.fcitx5.android.ui.common.showWarm
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.lazyRoute

class CategoryHandwritingFragment : CategoryPreferenceFragment(AppPrefs.getInstance().keyboard) {

    private val args by lazyRoute<SettingsRoute.CategoryHandwriting>()
    private var modelPref: Preference? = null

    override fun highlightTargetKey(): String? = args.highlightKey

    override fun buildPreferenceScreen(screen: PreferenceScreen) {
        val kb = AppPrefs.getInstance().keyboard
        screen.addSection("认字") {
            modelPref = addKeyedPreference("ifb_handwriting_model", "认字文件") { onModel() }
        }
        if (HandwritingPrefs.stylusSupported) screen.addSection("手写笔") {
            addManaged(kb, "ifb_handwriting_stylus", "ifb_handwriting_scribble", "ifb_handwriting_pen_bar")
            // 打开时还没有认字文件，就顺手问要不要下载
            findPreference<Preference>("ifb_handwriting_stylus")?.setOnPreferenceChangeListener { _, on ->
                if (on == true && !HandwritingModel.ready && !HandwritingModel.busy) onModel(ask = true)
                true
            }
            addKeyedPreference("ifb_handwriting_gestures", "笔势怎么画", "删除、选中、插入、分开、换行，可以马上试") {
                PenGestureGuide.show(requireContext())
            }
        }
        screen.addSection("写字") {
            addManaged(kb, "ifb_handwriting_pause", "ifb_handwriting_pen", "ifb_handwriting_space")
        }
        screen.addSection("手写面板") {
            addKeyedPreference(
                "ifb_handwriting_about", "怎么打开",
                "键盘菜单里点「手写」，用手指或笔写都行。想随手就能点到，可以在「菜单栏与面板」里把它摆到菜单栏上" +
                        if (HandwritingPrefs.stylusSupported) "" else "\n手写笔直接写在输入框上，要安卓 14 或更新的系统"
            )
            addManaged(kb, "ifb_handwriting_stay")
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { HandwritingModel.state.collect(::render) }
        }
    }

    private fun render(s: HandwritingModel.State) {
        val size = HandwritingModel.sizeText
        modelPref?.summary = when {
            !HandwritingEngine.supported -> "这个安装包不带手写"
            s is HandwritingModel.State.Downloading -> "正在下载 ${HandwritingModel.mb(s.done)} / $size，点按可取消"
            s is HandwritingModel.State.Failed -> "下载失败：${s.message}。点按重试（会接着上次的进度）"
            s == HandwritingModel.State.Ready -> "中英文混着写也行，认字都在手机上，笔迹不会上传\n已下载（$size），点按可删除"
            else -> "中英文混着写也行，认字都在手机上，笔迹不会上传\n未下载，点按下载（$size）"
        }
    }

    /** @param ask 从别的开关过来的，还没看到要下多大，不管什么网络都先问一声 */
    private fun onModel(ask: Boolean = false) {
        val ctx = requireContext()
        when {
            !HandwritingEngine.supported -> {}
            HandwritingModel.busy -> HandwritingModel.cancel()
            HandwritingModel.ready -> AlertDialog.Builder(ctx)
                .setTitle("删除认字文件？")
                .setMessage("删除后不能手写，需要时可以重新下载。")
                .setPositiveButton("删除") { _, _ -> HandwritingModel.delete() }
                .setNegativeButton("取消", null).create().showWarm(destructive = true)
            else -> UpdateUi.confirmDownload(
                ctx, "下载认字文件", HandwritingModel.SIZE, "来自百度 PaddleOCR，下载后会核对文件。", alreadyConfirmedSize = !ask
            ) { HandwritingModel.start() }
        }
    }
}
