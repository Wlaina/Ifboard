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
            modelPref = addKeyedPreference("ifb_handwriting_model", "手写识别模型") { onModel() }
        }
        if (HandwritingPrefs.stylusSupported) screen.addSection("手写笔") {
            addManaged(kb, "ifb_handwriting_stylus", "ifb_handwriting_scribble", "ifb_handwriting_pen_bar")
            // 打开时还没有认字文件，就顺手问要不要下载
            findPreference<Preference>("ifb_handwriting_stylus")?.setOnPreferenceChangeListener { _, on ->
                if (on == true && !HandwritingModel.ready && !HandwritingModel.busy) onModel(ask = true)
                true
            }
            addKeyedPreference("ifb_handwriting_gestures", "手势示例", "练习删除、选择、插入、分隔和换行") {
                PenGestureGuide.show(requireContext())
            }
        }
        screen.addSection("写字") {
            addManaged(kb, "ifb_handwriting_pause", "ifb_handwriting_pen", "ifb_handwriting_space")
        }
        screen.addSection("手写面板") {
            addKeyedPreference(
                "ifb_handwriting_about", "启用方式",
                "在键盘菜单中选择「手写」，支持手指和手写笔。可在「菜单栏与面板」中添加快捷入口。" +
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
            !HandwritingEngine.supported -> "当前版本不支持手写"
            s is HandwritingModel.State.Downloading -> "正在下载 ${HandwritingModel.mb(s.done)} / $size，点按可取消"
            s is HandwritingModel.State.Failed -> "下载失败：${s.message}。点击继续下载"
            s == HandwritingModel.State.Ready -> "支持中英文混写，笔迹仅在本机识别\n已下载（$size），点击删除"
            else -> "支持中英文混写，笔迹仅在本机识别\n未下载，点击下载（$size）"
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
                .setMessage("删除后手写功能将停用，可重新下载。")
                .setPositiveButton("删除") { _, _ -> HandwritingModel.delete() }
                .setNegativeButton("取消", null).create().showWarm(destructive = true)
            else -> UpdateUi.confirmDownload(
                ctx, "下载手写识别模型", HandwritingModel.SIZE, "模型来自百度 PaddleOCR，下载后自动校验。", alreadyConfirmedSize = !ask
            ) { HandwritingModel.start() }
        }
    }
}
