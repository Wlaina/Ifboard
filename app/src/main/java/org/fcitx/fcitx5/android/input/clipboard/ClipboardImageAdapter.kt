/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Gboard-style image entries for the clipboard panel:
 * recent screenshots (MediaStore) and the image currently on the system clipboard.
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.TextUtils
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.MimeTypeMap
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.KeyboardPopupMenu
import org.fcitx.fcitx5.android.input.keyboardMenuContext
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.item
import org.fcitx.fcitx5.android.utils.styledColorCompat
import splitties.dimensions.dp
import timber.log.Timber
import java.io.File

data class ClipboardImage(val uri: Uri, val mime: String, val fromClipboard: Boolean, val timestamp: Long)

object ClipboardImages {

    private const val MAX_SCREENSHOTS = 20
    private const val PREF_CLEARED_AT = "ifb_clip_img_cleared_at"
    private const val PREF_CLEARED_URI = "ifb_clip_img_cleared_uri"
    private const val PREF_DISMISSED_URIS = "ifb_clip_img_dismissed_uris"

    data class DismissState(
        val clearedAt: Long,
        val clearedUri: String?,
        val dismissedUris: Set<String> = emptySet()
    )

    internal data class DismissImageMeta(
        val uri: String,
        val fromClipboard: Boolean,
        val timestamp: Long
    )

    internal fun shouldFilterImage(
        uriString: String,
        timestamp: Long,
        isFromClipboard: Boolean,
        state: DismissState
    ): Boolean {
        if (!isFromClipboard && timestamp <= state.clearedAt) return true
        if (uriString == state.clearedUri) return true
        return uriString in state.dismissedUris
    }

    internal fun computeDismissOneState(current: DismissState, targetUri: String): DismissState {
        return current.copy(dismissedUris = current.dismissedUris + targetUri)
    }

    internal fun computeDismissAllState(
        current: DismissState,
        displayed: List<DismissImageMeta>,
        nowMs: Long
    ): DismissState {
        val maxTs = maxOf(
            nowMs,
            displayed.filter { !it.fromClipboard }.maxOfOrNull { it.timestamp } ?: 0L
        )
        // 清空全部图片时，非剪贴板截图已被 maxTs 统一屏蔽，仅需在集合中保留当前系统剪贴板图片 URI 以防膨胀
        val clipUris = displayed.filter { it.fromClipboard }.mapTo(LinkedHashSet()) { it.uri }
        current.clearedUri?.takeIf { displayed.any { d -> d.fromClipboard && d.uri == it } }
            ?.let { clipUris.add(it) }
        return DismissState(
            clearedAt = maxTs,
            clearedUri = clipUris.firstOrNull(),
            dismissedUris = clipUris
        )
    }

    private fun readDismissState(sp: SharedPreferences): DismissState {
        val clearedAt = sp.getLong(PREF_CLEARED_AT, 0L)
        val clearedUri = sp.getString(PREF_CLEARED_URI, null)
        // 复制 StringSet，避免 SharedPreferences 返回可变引用导致后续修改异常
        val dismissedUris = sp.getStringSet(PREF_DISMISSED_URIS, null)?.toSet().orEmpty()
        return DismissState(clearedAt, clearedUri, dismissedUris)
    }

    private fun writeDismissState(sp: SharedPreferences, state: DismissState) {
        sp.edit()
            .putLong(PREF_CLEARED_AT, state.clearedAt)
            .apply {
                if (state.clearedUri != null) putString(PREF_CLEARED_URI, state.clearedUri)
                else remove(PREF_CLEARED_URI)
                if (state.dismissedUris.isNotEmpty()) putStringSet(PREF_DISMISSED_URIS, state.dismissedUris.toSet())
                else remove(PREF_DISMISSED_URIS)
            }
            .apply()
    }

    fun dismissOne(ctx: Context, target: ClipboardImage): DismissState {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val prev = readDismissState(sp)
        val next = computeDismissOneState(prev, target.uri.toString())
        writeDismissState(sp, next)
        return prev
    }

    fun dismissAll(ctx: Context, displayed: List<ClipboardImage>): DismissState {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val prev = readDismissState(sp)
        val meta = displayed.map { DismissImageMeta(it.uri.toString(), it.fromClipboard, it.timestamp) }
        val next = computeDismissAllState(prev, meta, System.currentTimeMillis())
        writeDismissState(sp, next)
        return prev
    }

    fun restoreDismiss(ctx: Context, state: DismissState) {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        writeDismissState(sp, state)
    }

    private fun shotUri(id: Long): Uri =
        Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())

    /** must be called off the main thread */
    fun load(ctx: Context): List<ClipboardImage> {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val dismissState = readDismissState(sp)
        val result = mutableListOf<ClipboardImage>()
        val seenUris = HashSet<String>()
        // 1. image on system clipboard (仅收录当前可读的图片 URI，避免跨端协同剪贴板等不可读 URI 渲染为空白灰块)
        runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = cm.primaryClip
            if (clip != null) {
                val now = System.currentTimeMillis()
                for (i in 0 until clip.itemCount) {
                    val uri = clip.getItemAt(i).uri ?: continue
                    val uriStr = uri.toString()
                    if (shouldFilterImage(uriStr, now, isFromClipboard = true, dismissState)) continue
                    if (!seenUris.add(uriStr)) continue
                    val mime = ctx.contentResolver.getType(uri)
                        ?: clip.description.let { d -> (0 until d.mimeTypeCount).map { d.getMimeType(it) } }
                            .firstOrNull { it.startsWith("image/") }
                        ?: continue
                    if (!mime.startsWith("image/")) continue
                    val readable = runCatching {
                        ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                    }.getOrDefault(false)
                    if (readable) {
                        result.add(ClipboardImage(uri, mime, true, now))
                    }
                }
            }
        }.onFailure { Timber.w(it, "Failed to read clipboard image") }
        // 2. recent screenshots
        if (Screenshots.wanted(ctx)) runCatching {
            // 和文字记录用同一个「保留多久」；一直保留时只看最近 MAX_SCREENSHOTS 张
            val since = (org.fcitx.fcitx5.android.data.prefs.AppPrefs.getInstance().clipboard.clipboardKeep.getValue()
                .cutoff(System.currentTimeMillis()) ?: 0L) / 1000
            Screenshots.query(ctx, since)?.use { c ->
                var n = 0
                while (c.moveToNext() && n < MAX_SCREENSHOTS) {
                    val ts = c.getLong(2) * 1000
                    val uri = shotUri(c.getLong(0))
                    val uriStr = uri.toString()
                    if (shouldFilterImage(uriStr, ts, isFromClipboard = false, dismissState)) continue
                    if (!seenUris.add(uriStr)) continue
                    result.add(ClipboardImage(uri, c.getString(1) ?: "image/png", false, ts))
                    n++
                }
            }
        }.onFailure { Timber.w(it, "Failed to query screenshots") }
        // 3. 别的设备同步过来的图片
        runCatching {
            val keepSince = org.fcitx.fcitx5.android.data.prefs.AppPrefs.getInstance().clipboard.clipboardKeep.getValue()
                .cutoff(System.currentTimeMillis()) ?: 0L
            org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.syncedImages().forEach { (f, ts) ->
                if (ts < keepSince) return@forEach
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.clipimage", f)
                if (shouldFilterImage(uri.toString(), ts, isFromClipboard = false, dismissState)) return@forEach
                if (!seenUris.add(uri.toString())) return@forEach
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "image/png"
                result.add(ClipboardImage(uri, mime, false, ts))
            }
        }.onFailure { Timber.w(it, "Failed to list synced images") }
        // 4. 别的手机同步过来的截图
        File(ctx.cacheDir, "clip_images").listFiles { f -> f.name.startsWith("shot_") }?.forEach { f ->
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.clipimage", f)
            if (shouldFilterImage(uri.toString(), f.lastModified(), isFromClipboard = false, dismissState)) return@forEach
            if (!seenUris.add(uri.toString())) return@forEach
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension) ?: "image/png"
            result.add(ClipboardImage(uri, mime, false, f.lastModified()))
        }
        return result.sortedWith(compareByDescending<ClipboardImage> { it.fromClipboard }.thenByDescending { it.timestamp })
    }

    /** [sinceMs] 之后的截图，从旧到新，最多最近 [max] 张（必须在非主线程调用） */
    fun screenshotsSince(ctx: Context, sinceMs: Long, max: Int): List<ClipboardImage> {
        return runCatching {
            val out = ArrayList<ClipboardImage>()
            Screenshots.query(ctx, sinceMs / 1000, newerOnly = true)?.use { c ->
                while (c.moveToNext() && out.size < max) out += ClipboardImage(
                    shotUri(c.getLong(0)), c.getString(1) ?: "image/png", false, c.getLong(2) * 1000L
                )
            }
            out.asReversed().toList()
        }.onFailure { Timber.w(it, "Failed to query new screenshots") }.getOrDefault(emptyList())
    }

    fun interface OnScreenshotListener {
        fun onScreenshot(image: ClipboardImage)
    }

    private val screenshotListeners = org.fcitx.fcitx5.android.utils.WeakHashSet<OnScreenshotListener>()

    @Volatile
    var lastDetectedScreenshot: ClipboardImage? = null
        private set

    @Volatile
    private var dismissedQuickUri: String? = null

    fun addOnScreenshotListener(l: OnScreenshotListener) {
        synchronized(screenshotListeners) { screenshotListeners.add(l) }
    }

    fun removeOnScreenshotListener(l: OnScreenshotListener) {
        synchronized(screenshotListeners) { screenshotListeners.remove(l) }
    }

    fun markQuickSuggestedUsed(uri: Uri) {
        dismissedQuickUri = uri.toString()
    }

    fun isQuickSuggestionAvailable(uri: Uri): Boolean =
        dismissedQuickUri != uri.toString()

    /** 仅查询最新一张未过期、已落盘且未被屏蔽的截屏（供工具栏快捷粘贴用，必须在非主线程调用） */
    fun queryLatestScreenshot(ctx: Context, maxAgeMs: Long = 5 * 60_000L): ClipboardImage? {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val dismissState = readDismissState(sp)
        return runCatching {
            Screenshots.query(ctx, (System.currentTimeMillis() - maxAgeMs) / 1000)?.use { c ->
                while (c.moveToNext()) {
                    val ts = c.getLong(2) * 1000L
                    val uri = shotUri(c.getLong(0))
                    if (shouldFilterImage(uri.toString(), ts, isFromClipboard = false, dismissState)) continue
                    val readable = runCatching {
                        ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                    }.getOrDefault(false)
                    if (!readable) continue
                    return@runCatching ClipboardImage(uri, c.getString(1) ?: "image/png", false, ts)
                }
                null
            }
        }.onFailure { Timber.w(it, "Failed to query latest screenshot") }.getOrNull()
    }

    /** 媒体库变化后检查新截屏并通知工具栏（必须在非主线程调用） */
    fun checkAndNotifyScreenshot(ctx: Context, maxAgeMs: Long = 90_000L) {
        val img = queryLatestScreenshot(ctx, maxAgeMs) ?: return
        if (org.fcitx.fcitx5.android.ifboard.PrivateMode.run { active || covers(img.timestamp) }) return
        val uriStr = img.uri.toString()
        if (lastDetectedScreenshot?.uri == img.uri || dismissedQuickUri == uriStr) return
        // 发给别的设备有自己的开关，和放不放进这台的剪贴板无关
        org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.syncScreenshots()
        if (!Screenshots.wanted(ctx)) return
        lastDetectedScreenshot = img
        val snapshot = synchronized(screenshotListeners) { screenshotListeners.toList() }
        snapshot.forEach {
            runCatching { it.onScreenshot(img) }.onFailure { t -> Timber.w(t) }
        }
    }

    /** 离屏加载指定尺寸的缩略图（必须在非主线程调用） */
    fun loadThumbnailBitmap(ctx: Context, uri: Uri, sizePx: Int = 96): Bitmap? = runCatching {
        val qThumb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { ctx.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null) }.getOrNull()
        } else {
            null
        }
        qThumb ?: ctx.contentResolver.openInputStream(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(
                it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }
            )
        }
    }.onFailure { Timber.w(it, "thumbnail decode failed") }.getOrNull()

    /** 复制一份给别的应用读，类型照文件内容来：来源应用报的常常只写 image 加星号，有的还是错的 */
    private fun shareable(ctx: Context, src: Uri, claimed: String): Pair<Uri, String> {
        val dir = File(ctx.cacheDir, "clip_images").apply { mkdirs() }
        val expire = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        // 只清以前复制出来的：同一个文件夹里还放着别的设备同步来的图，要发的可能正是其中一张
        dir.listFiles()?.forEach { if (it.name.startsWith("image_") && it.lastModified() < expire) it.delete() }
        val name = "image_${System.currentTimeMillis()}"
        val raw = File(dir, name)
        ctx.contentResolver.openInputStream(src)!!.use { input ->
            raw.outputStream().use { input.copyTo(it) }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(raw.path, bounds)
        var mime = bounds.outMimeType ?: claimed.takeIf { '*' !in it } ?: "image/png"
        if (mime in PHONE_ONLY_TYPES && toJpeg(raw, bounds)) mime = "image/jpeg"
        val file = File(dir, "$name.${MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"}")
        if (!raw.renameTo(file)) error("rename failed")
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.clipimage", file) to mime
    }

    /** 手机相册自己用的格式，网页和很多应用的服务器不认 */
    private val PHONE_ONLY_TYPES = setOf("image/heic", "image/heif", "image/avif")

    /** 就地转成 JPEG；太大的缩小一些，免得内存不够 */
    private fun toJpeg(file: File, bounds: BitmapFactory.Options): Boolean = runCatching {
        var sample = 1
        while (bounds.outWidth.toLong() * bounds.outHeight / (sample * sample) > MAX_JPEG_PIXELS) sample *= 2
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        // 用它解码会照拍摄方向摆正
        val upright = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetSampleSize(sample)
        }
        val tmp = File(file.path + ".tmp")
        val ok = tmp.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        upright.recycle()
        ok && tmp.renameTo(file)
    }.onFailure { Timber.w(it, "Failed to convert image") }.getOrDefault(false)

    private const val MAX_JPEG_PIXELS = 25_000_000L

    /**
     * Send image to the current editor like Gboard does (commitContent);
     * if the editor does not accept images, put it on the system clipboard instead.
     */
    fun send(service: FcitxInputMethodService, scope: CoroutineScope, image: ClipboardImage, onDone: () -> Unit) {
        scope.launch {
            val (uri, mime) = runCatching {
                withContext(Dispatchers.IO) { shareable(service, image.uri, image.mime) }
            }.getOrElse {
                Timber.w(it, "Failed to copy image")
                Toast.makeText(service, "无法读取这张图片", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val info = service.currentInputEditorInfo
            val ic = service.currentInputConnection
            val accepted = info != null && EditorInfoCompat.getContentMimeTypes(info)
                .any { ClipDescription.compareMimeTypes(mime, it) }
            // 随图片附带的授权要对方来申请，放手就失效；上传慢的应用读到一半会失败，所以直接给它这一张的读取权
            if (accepted) runCatching {
                service.grantUriPermission(info!!.packageName, uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val committed = accepted && ic != null && InputConnectionCompat.commitContent(
                ic, info,
                InputContentInfoCompat(uri, ClipDescription("image", arrayOf(mime)), null),
                InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null
            )
            if (!committed) {
                val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(ClipData.newUri(service.contentResolver, "image", uri))
                Toast.makeText(service, "此处不支持直接发送图片，已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
            onDone()
        }
    }

    /** 将图片写入系统剪贴板并主动触发剪贴板同步（用于长按菜单「复制」） */
    fun copyToClipboard(ctx: Context, scope: CoroutineScope, image: ClipboardImage) {
        scope.launch {
            val (uri, mime) = runCatching {
                withContext(Dispatchers.IO) { shareable(ctx, image.uri, image.mime) }
            }.getOrElse {
                Timber.w(it, "Failed to copy image to clipboard")
                Toast.makeText(ctx, "无法读取这张图片", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val copied = runCatching {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(ClipData.newUri(ctx.contentResolver, "image", uri))
            }.onFailure { Timber.w(it, "setPrimaryClip image failed") }.isSuccess
            if (!copied) {
                Toast.makeText(ctx, "复制失败", Toast.LENGTH_SHORT).show()
                return@launch
            }
            // shareable 产出的 clipimage URI 会被 ClipboardManager 忽略，这里主动触发一次同步，避免双发也不会回传
            org.fcitx.fcitx5.android.ifboard.clipsync.ClipSync.onLocalImage(uri, mime, force = true)
            Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
        }
    }
}

class ClipboardImageAdapter(
    private val theme: Theme,
    private val radius: Float,
    private val scope: CoroutineScope,
    private val onClick: (ClipboardImage) -> Unit,
    private val onCopy: (ClipboardImage) -> Unit,
    private val onDelete: (ClipboardImage) -> Unit
) : RecyclerView.Adapter<ClipboardImageAdapter.ViewHolder>() {

    class ViewHolder(val image: ImageView) : RecyclerView.ViewHolder(image)

    var items: List<ClipboardImage> = emptyList()
        private set

    private val thumbCache = object : LruCache<Uri, Bitmap>(THUMB_CACHE_MAX_BYTES) {
        override fun sizeOf(key: Uri, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    private val loadJobs = HashMap<ImageView, Job>()
    private var popupMenu: PopupMenu? = null

    fun submit(list: List<ClipboardImage>) {
        items = list
        @Suppress("NotifyDataSetChanged")
        notifyDataSetChanged()
    }

    fun onDetached() {
        popupMenu?.dismiss()
        popupMenu = null
        loadJobs.values.forEach { it.cancel() }
        loadJobs.clear()
        thumbCache.evictAll()
    }

    override fun onViewRecycled(holder: ViewHolder) {
        loadJobs.remove(holder.image)?.cancel()
        super.onViewRecycled(holder)
    }

    override fun getItemCount() = items.size

    override fun getItemViewType(position: Int) = 0x1A6E

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val ctx = parent.context
        val view = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(CARD_HEIGHT_DP)
            )
            background = GradientDrawable().apply {
                cornerRadius = radius
                setColor(theme.clipboardEntryColor)
            }
            foreground = RippleDrawable(
                ColorStateList.valueOf(theme.keyPressHighlightColor), null,
                GradientDrawable().apply { cornerRadius = radius; setColor(Color.WHITE) }
            )
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
            isClickable = true
            isLongClickable = true
        }
        return ViewHolder(view)
    }

    private fun showItemPopup(view: View, item: ClipboardImage) {
        val ctx = view.context
        val menuContext = ctx.keyboardMenuContext()
        val popup = KeyboardPopupMenu(ctx, view)
        val iconTint = menuContext.styledColorCompat(android.R.attr.colorControlNormal)
        popup.menu.item(android.R.string.copy, R.drawable.ic_baseline_content_copy_24, iconTint) {
            onCopy(item)
        }
        popup.menu.item(R.string.delete, R.drawable.ic_baseline_delete_24, iconTint) {
            onDelete(item)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !DeviceUtil.isSamsungOneUI && !DeviceUtil.isFlyme) {
            popup.setForceShowIcon(true)
        }
        popup.setOnDismissListener {
            if (it === popupMenu) popupMenu = null
        }
        popupMenu?.dismiss()
        popupMenu = popup
        popup.show()
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val view = holder.image
        view.tag = item.uri
        view.contentDescription = if (item.fromClipboard) "已复制的图片" else "屏幕截图"
        view.setOnClickListener { onClick(item) }
        view.setOnLongClickListener {
            showItemPopup(view, item)
            true
        }
        loadJobs.remove(view)?.cancel()
        val ctx = view.context
        val w = cardWidth(ctx)
        val h = ctx.dp(CARD_HEIGHT_DP)
        val cached = thumbCache.get(item.uri)
        view.setImageBitmap(cached)
        // 卡片变宽了（转屏、少了一列）就重新解一张，先用旧的垫着；图本来就小的不用
        if (cached != null && (cached.width >= w * 4 / 5 || item.uri in smallImages)) return
        loadJobs[view] = scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decodeCard(ctx, item.uri, w, h) else null
                }.getOrNull() ?: runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        runCatching {
                            ctx.contentResolver.loadThumbnail(item.uri, Size(THUMB_TARGET_PX, THUMB_TARGET_PX), null)
                        }.getOrNull() ?: decodeSampledThumbnail(ctx, item.uri, THUMB_TARGET_PX)
                    } else {
                        decodeSampledThumbnail(ctx, item.uri, THUMB_TARGET_PX)
                    }
                }
                    .onFailure { Timber.w(it, "thumbnail failed") }
                    .getOrNull()
            }
            loadJobs.remove(view)
            if (bmp == null) return@launch
            thumbCache.put(item.uri, bmp)
            if (bmp.width < w * 4 / 5) smallImages += item.uri
            if (view.tag == item.uri) view.setImageBitmap(bmp)
        }
    }

    private var list: RecyclerView? = null
    private val smallImages = HashSet<Uri>()

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        list = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        list = null
    }

    private fun cardWidth(ctx: Context): Int {
        val total = list?.width?.takeIf { it > 0 } ?: (ctx.resources.displayMetrics.widthPixels / 2)
        return total / ((list?.layoutManager as? StaggeredGridLayoutManager)?.spanCount ?: 1)
    }

    /** 只解出卡片上看得见的中间那一块，大小正好：清楚，又不占内存 */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun decodeCard(ctx: Context, uri: Uri, w: Int, h: Int): Bitmap =
        android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
        ) { decoder, info, _ ->
            val (tw, th) = coverSize(info.size.width, info.size.height, w, h)
            val cw = minOf(tw, w)
            val ch = minOf(th, h)
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(tw, th)
            decoder.crop = android.graphics.Rect((tw - cw) / 2, (th - ch) / 2, (tw + cw) / 2, (th + ch) / 2)
        }

    private fun decodeSampledThumbnail(ctx: Context, uri: Uri, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            var halfW = bounds.outWidth / 2
            var halfH = bounds.outHeight / 2
            while (halfW / sample >= targetPx && halfH / sample >= targetPx) {
                sample *= 2
            }
        } else {
            sample = 4
        }
        return ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }

    companion object {
        private const val THUMB_CACHE_MAX_BYTES = 16 * 1024 * 1024
        private const val THUMB_TARGET_PX = 320
        private const val CARD_HEIGHT_DP = 120

        /** 等比缩到刚好盖满 [w]×[h]；原图不够大时不放大 */
        internal fun coverSize(srcW: Int, srcH: Int, w: Int, h: Int): Pair<Int, Int> {
            val s = maxOf(w.toFloat() / srcW, h.toFloat() / srcH).coerceAtMost(1f)
            return (srcW * s).toInt().coerceIn(1, srcW) to (srcH * s).toInt().coerceIn(1, srcH)
        }
    }
}

/** Full-width section title ("最近" / "已固定" / "截图") like Gboard's clipboard */
class SectionHeaderAdapter(
    private val theme: Theme,
    private val title: String,
    private val actionText: String? = null,
    private val actionIconRes: Int = 0,
    private val actionContentDescription: String? = null,
    private val onActionClick: (() -> Unit)? = null
) : RecyclerView.Adapter<SectionHeaderAdapter.VH>() {

    class VH(root: View, val tv: TextView) : RecyclerView.ViewHolder(root)

    var visible = false
        set(value) {
            if (field == value) return
            field = value
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

    override fun getItemCount() = if (visible) 1 else 0

    override fun getItemViewType(position: Int) = 0x5EC7

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val tv = TextView(ctx).apply {
            textSize = 13f
            setTextColor(theme.candidateCommentColor)
        }
        val actionCallback = onActionClick
        if (actionCallback == null) {
            tv.setPadding(ctx.dp(6), ctx.dp(8), ctx.dp(6), ctx.dp(4))
            tv.layoutParams = RecyclerView.LayoutParams(-1, -2)
            return VH(tv, tv)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(6), ctx.dp(4), ctx.dp(2), ctx.dp(2))
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        tv.setPadding(0, ctx.dp(4), ctx.dp(4), ctx.dp(2))
        row.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
        val actionBtn = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = actionContentDescription ?: actionText
            setPadding(ctx.dp(6), ctx.dp(4), ctx.dp(6), ctx.dp(4))
            background = RippleDrawable(
                ColorStateList.valueOf(theme.keyPressHighlightColor),
                null,
                GradientDrawable().apply {
                    cornerRadius = ctx.dp(12).toFloat()
                    setColor(Color.WHITE)
                }
            )
            if (actionIconRes != 0) {
                addView(
                    ImageView(ctx).apply {
                        setImageResource(actionIconRes)
                        imageTintList = ColorStateList.valueOf(theme.candidateCommentColor)
                    },
                    LinearLayout.LayoutParams(ctx.dp(16), ctx.dp(16))
                )
            }
            if (!actionText.isNullOrEmpty()) {
                addView(
                    TextView(ctx).apply {
                        text = actionText
                        textSize = 12f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(theme.candidateCommentColor)
                    },
                    LinearLayout.LayoutParams(-2, -2).apply {
                        if (actionIconRes != 0) marginStart = ctx.dp(3)
                    }
                )
            }
            setOnClickListener { actionCallback() }
        }
        row.addView(actionBtn, LinearLayout.LayoutParams(-2, -2))
        return VH(row, tv)
    }

    override fun onViewAttachedToWindow(holder: VH) {
        super.onViewAttachedToWindow(holder)
        // 两列瀑布流模式下，分组标题占满整行宽度
        (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.tv.text = title
    }
}
