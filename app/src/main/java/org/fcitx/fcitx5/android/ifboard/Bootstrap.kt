/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard first-run import: copies the bundled personal setup (assets folder "ifboard")
 * into the external files dir, without touching files the user already has.
 *   ifboard/rime   -> files/data/rime   (Rime user dir: patches, phrases, sync snapshots)
 *   ifboard/config -> files/config      (fcitx profile, global config, addon conf)
 */
package org.fcitx.fcitx5.android.ifboard

import android.content.Context
import timber.log.Timber
import java.io.File

object Bootstrap {
    private const val ROOT = "ifboard"
    private const val MARKER = ".ifboard_imported"

    fun run(ctx: Context) {
        val ext = ctx.getExternalFilesDir(null) ?: return
        ensureSharedLunarDb(ctx, ext)
        try {
            importOnUpdate(ctx, ext)
        } finally {
            // 自学习新词 / 个人补全词条（ifb_learn.lua）：每次启动都检查（在首次导入之后，
            // 免得抢先建出只有一行的补丁文件），同步回来的配置缺了也会补上
            if (RimeSchemas.autoPatch(ctx)) {
                ensureLearnFilter(File(ext, "data/rime"))
                ensureZhuyinCommits(File(ext, "data/rime"))
                dropEngineCorrection(File(ext, "data/rime"))
            }
        }
    }

    private fun importOnUpdate(ctx: Context, ext: File) {
        val marker = File(ext, MARKER)
        val stamp = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString() }
            .getOrDefault("0")
        if (marker.exists() && marker.readText() == stamp) return
        runCatching {
            // 用户自己维护方案配置时，不再补任何 *.custom.yaml
            if (RimeSchemas.autoPatch(ctx)) {
                copyTree(ctx, ROOT + "/rime", File(ext, "data/rime"))
            }
            copyTree(ctx, ROOT + "/config", File(ext, "config"))
            // readable Rime device id for dictionary sync, e.g. "Android-device"
            val inst = File(ext, "data/rime/installation.yaml")
            if (!inst.exists()) {
                inst.parentFile?.mkdirs()
                inst.writeText("installation_id: \"Android-${android.os.Build.DEVICE}\"\n")
            }
            marker.writeText(stamp)
        }.onFailure { Timber.w(it, "Ifboard bootstrap failed") }
    }

    /**
     * 官方注音方案是给电脑键盘做的：选了字先留着，整句按回车才上屏。手机上点了候选就该上屏。
     * 用户自己写过 bopomofo.custom.yaml 的不动。
     */
    internal fun ensureZhuyinCommits(rimeDir: File): Boolean {
        val patch = File(rimeDir, "bopomofo.custom.yaml")
        if (!File(rimeDir, "bopomofo.schema.yaml").isFile || patch.exists()) return false
        return writeZhuyinPatch(patch, "")
    }

    private fun writeZhuyinPatch(patch: File, script: String) = runCatching {
        SettingsSync.writeAtomically(
            patch, ("${SettingsSync.ANDROID_DEFAULT_MARKER}\npatch:\n" +
                "  \"engine/processors/@last\": express_editor\n" +
                "  \"editor/bindings/Return\": commit_composition\n" +
                script).toByteArray(), 0L
        )
    }.onFailure { Timber.w(it, "patch bopomofo failed") }.isSuccess

    /** 第 3 个开关是「傳統漢字 / 简化字 / 香港 / 臺灣」四选一，每次打开键盘都从第 2 个开始 */
    private const val ZHUYIN_SIMPLIFIED = "  \"switches/@2/reset\": 1\n"
    /** 关掉时要写明回到繁体：只删掉上面那行的话，引擎还留着刚才的简体 */
    private const val ZHUYIN_TRADITIONAL = "  \"switches/@2/reset\": 0\n"

    /** 注音打出简体还是繁体；null 表示用户自己写了配置，或者方案里没有这个开关，这里不管 */
    fun zhuyinSimplified(rimeDir: File): Boolean? = runCatching {
        val switches = File(rimeDir, "bopomofo.schema.yaml").readText()
            .substringAfter("\nswitches:").substringBefore("\nengine:").split(Regex("\n  - ")).drop(1)
        if ("zh_hans" !in switches.getOrElse(2) { "" }) return null
        val patch = File(rimeDir, "bopomofo.custom.yaml")
        if (!patch.exists()) return false
        val text = patch.readText()
        if (SettingsSync.ANDROID_DEFAULT_MARKER in text) ZHUYIN_SIMPLIFIED in text else null
    }.getOrNull()

    fun setZhuyinSimplified(rimeDir: File, on: Boolean): Boolean =
        zhuyinSimplified(rimeDir) != null && writeZhuyinPatch(
            File(rimeDir, "bopomofo.custom.yaml"), if (on) ZHUYIN_SIMPLIFIED else ZHUYIN_TRADITIONAL
        )

    private const val CORRECTION_DROPPED = ".ifboard_correction_v2"
    private const val CORRECTION_LINE = "  translator/enable_correction: true"

    /**
     * 1.2.5～1.5 给两个方案打开过 Rime 自带的邻键纠错。它不看手指落在哪，准准打出的 ceyi（侧翼）
     * 也会被常用的「测试」（ceui）顶掉；现在有按落点算的纠错，老用户文件里我们加的那行要收回来。
     * 那行会跟着设置同步到别的手机，所以不看是不是这台加的；每台设备只收一次，以后用户自己加回去就不再动。
     */
    internal fun dropEngineCorrection(rimeDir: File): Boolean {
        val done = File(rimeDir, CORRECTION_DROPPED)
        if (done.exists()) return false
        var changed = false
        runCatching {
            for (schema in listOf("rime_ice", "double_pinyin_flypy")) {
                val f = File(rimeDir, "$schema.custom.yaml")
                if (!f.isFile) continue
                val old = f.readText()
                val updated = old.replace(Regex("(?m)^" + Regex.escape(CORRECTION_LINE) + "[ \\t]*\\r?\\n?"), "")
                if (updated == old) continue
                SettingsSync.writeAtomically(f, updated.toByteArray(), System.currentTimeMillis())
                changed = true
            }
            done.writeText("1")
        }.onFailure { Timber.w(it, "drop engine correction failed") }
        return changed
    }

    private const val LEARN_FILTER = "lua_filter@*ifb_learn"
    private const val FORGET_LINE = "  engine/processors/@before 0: lua_processor@*ifb_forget\n"

    /**
     * 在方案的补丁里挂上 ifb_learn 过滤器（学英文新词 + 个人补全词条）和 ifb_forget（长按忘记词库里的词）。
     * 已经有 engine/filters/+ 列表的就插进列表里，否则补一行；只处理常规的「patch:」写法。
     * @return 是否改了文件（改了的话 Rime 下次启动会自己重新部署）
     */
    internal fun ensureLearnFilter(rimeDir: File): Boolean {
        var changed = false
        runCatching {
            rimeDir.mkdirs()
            WordLearner.ensureManualPlaceholder(rimeDir)
            // 两个自带方案一定要有；其它方案只给已经挂了 ifb_learn 的补上忘记词
            val own = listOf("rime_ice", "double_pinyin_flypy").map { "$it.custom.yaml" }
            val others = rimeDir.listFiles { f -> f.isFile && f.name.endsWith(".custom.yaml") && f.name !in own }
                .orEmpty().filter { LEARN_FILTER in it.readText() }
            for (f in own.map { File(rimeDir, it) } + others) {
                val old = if (f.exists()) f.readText() else ""
                val updated = addLearn(old) ?: continue
                if (updated == old) continue
                SettingsSync.writeAtomically(f, updated.toByteArray(), 0L)
                changed = true
            }
        }.onFailure { Timber.w(it, "enable ifb_learn failed") }
        return changed
    }

    /** @return 补好的全文；不是常规写法、没法安全修改时返回 null */
    internal fun addLearn(old: String): String? {
        if (old.isBlank()) return "patch:\n  engine/filters/+: [ $LEARN_FILTER ]\n$FORGET_LINE"
        var text = old
        val block = Regex("(?m)^patch:[ \\t]*\\r?$").containsMatchIn(text)
        if (LEARN_FILTER !in text) {
            val list = Regex("(?m)^(\\s*engine/filters/\\+:\\s*\\[)\\s*").find(text)
            text = when {
                list != null -> text.replaceRange(list.range, list.groupValues[1] + " $LEARN_FILTER, ")
                block -> text.ensureNewline() + "  engine/filters/+: [ $LEARN_FILTER ]\n"
                else -> return null
            }
        }
        // 用户自己已经在最前面插了处理器的，不去动它
        if ("ifb_forget" !in text && "engine/processors/@before 0" !in text && block) text = text.ensureNewline() + FORGET_LINE
        return text
    }

    private fun String.ensureNewline() = if (endsWith("\n")) this else this + "\n"

    // lunar.lua uses ReverseDb("lua/lunar.db"), which librime resolves inside Rime's user data dir
    private fun ensureSharedLunarDb(ctx: Context, ext: File) {
        val target = File(ext, "data/rime/lua/lunar.db")
        if (target.isFile && target.length() > 0) return
        runCatching {
            target.parentFile?.mkdirs()
            ctx.assets.open("usr/share/rime-data/lua/lunar.db").use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
        }.onFailure { Timber.w(it, "Copy lunar.db failed") }
    }

    private fun copyTree(ctx: Context, assetPath: String, dest: File) {
        val children = ctx.assets.list(assetPath) ?: return
        if (children.isEmpty()) {
            // a file
            if (dest.exists()) return
            dest.parentFile?.mkdirs()
            ctx.assets.open(assetPath).use { input -> dest.outputStream().use { input.copyTo(it) } }
            return
        }
        dest.mkdirs()
        children.forEach { copyTree(ctx, "$assetPath/$it", File(dest, it)) }
    }
}
