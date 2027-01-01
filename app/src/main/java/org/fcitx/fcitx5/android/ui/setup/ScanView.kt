/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * Ifboard: 扫二维码的取景框。直接用系统相机，画面只在内存里认码，不存也不上传。
 */
package org.fcitx.fcitx5.android.ui.setup

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import org.fcitx.fcitx5.android.ui.common.WarmPaperUi
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.max

/** 正方形、24dp 圆角。[onCode] 在主线程调用，同一个码只报一次 */
@SuppressLint("ViewConstructor")
class ScanView(
    context: Context,
    private val onCode: (String) -> Unit,
    private val onError: (String) -> Unit
) : FrameLayout(context), TextureView.SurfaceTextureListener {

    private val texture = TextureView(context)
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var surface: Surface? = null

    /** 不用 View.post：页面关掉以后它不会再执行，刚打开的相机就没人关了 */
    private val main = Handler(android.os.Looper.getMainLooper())
    private var reader: ImageReader? = null
    private var size = Size(1280, 720)
    private var sensor = 90
    private var wanted = false
    /** 每开一次加一，晚到的回调认得出自己过时了 */
    @Volatile
    private var round = 0
    private var lastText: String? = null

    init {
        contentDescription = "相机画面，把二维码放进来"
        val radius = WarmPaperUi.dpf(context, 24f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
        clipToOutline = true
        setBackgroundColor(WarmPaperUi.palette(context).cardBg)
        addView(texture, LayoutParams(-1, -1))
        texture.surfaceTextureListener = this
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = minOf(MeasureSpec.getSize(widthMeasureSpec), WarmPaperUi.dp(context, 420f))
        val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
        super.onMeasure(exact, exact)
    }

    /** 已经有相机权限时调用 */
    fun start() {
        wanted = true
        if (texture.isAvailable) open()
    }

    fun stop() {
        wanted = false
        round++
        runCatching { camera?.close() }
        camera = null
        // 关掉就收回画面的内存，扫码线程可能正在读：交给它读完自己关，不然整个应用会闪退
        reader?.let { r -> if (handler?.post { runCatching { r.close() } } != true) runCatching { r.close() } }
        reader = null
        surface?.release()
        surface = null
        thread?.quitSafely()
        thread = null
        handler = null
    }

    /** 上一个码不对，再扫到同样的也要报 */
    fun again() {
        lastText = null
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        if (!wanted || camera != null || thread != null) return
        val mine = ++round
        try {
            val ids = manager.cameraIdList
            fun facing(id: String) = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            val id = ids.firstOrNull { facing(it) == CameraCharacteristics.LENS_FACING_BACK } ?: ids.firstOrNull()
                ?: return onError("未检测到相机，请粘贴配对信息")
            val info = manager.getCameraCharacteristics(id)
            sensor = info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val sizes = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            // 一百多个字的码，1280 宽足够清楚，再大只会更慢
            size = sizes.minByOrNull { abs(it.width - 1280) + abs(it.height - 720) } ?: size
            val t = HandlerThread("ifb-scan").apply { start() }
            thread = t
            val h = Handler(t.looper)
            handler = h
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    main.post {
                        if (mine != round) return@post device.close()
                        camera = device
                        runCatching { preview(device, info, h, mine) }.onFailure { failed(it, mine) }
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    main.post { if (mine == round) { stop(); onError("相机正被其他应用占用，请稍后重试") } }
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    main.post { failed(IllegalStateException("camera error $error"), mine) }
                }
            }, h)
        } catch (e: Exception) {
            failed(e, mine)
        }
    }

    private fun failed(e: Throwable, mine: Int) {
        if (mine != round) return
        Timber.w(e, "scan: camera failed")
        stop()
        onError("无法打开相机，请检查占用情况或粘贴配对信息")
    }

    @Suppress("DEPRECATION") // 新的写法要安卓 9
    private fun preview(device: CameraDevice, info: CameraCharacteristics, h: Handler, mine: Int) {
        val st = texture.surfaceTexture ?: return
        st.setDefaultBufferSize(size.width, size.height)
        fit()
        val surface = Surface(st).also { this.surface = it }
        val images = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        reader = images
        var buffer = ByteArray(0)
        images.setOnImageAvailableListener({ r ->
            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            val text = try {
                val plane = img.planes[0]
                val n = plane.buffer.remaining()
                // 最后一行后面可能不补齐
                val need = plane.rowStride * img.height
                if (buffer.size < need) buffer = ByteArray(need)
                plane.buffer.get(buffer, 0, minOf(n, need))
                QrCode.decode(buffer, plane.rowStride, img.width, img.height)
            } catch (e: IllegalStateException) {
                null // 正在关
            } finally {
                img.close()
            }
            if (text != null) post {
                if (mine == round && text != lastText) {
                    lastText = text
                    onCode(text)
                }
            }
        }, h)
        device.createCaptureSession(listOf(surface, images.surface), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                runCatching {
                    val modes = info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
                    val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(surface)
                        addTarget(images.surface)
                        if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in modes)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }
                    session.setRepeatingRequest(req.build(), null, h)
                }.onFailure { e -> post { failed(e, mine) } }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                post { failed(IllegalStateException("configure failed"), mine) }
            }
        }, h)
    }

    /** 画面按屏幕方向转正，铺满正方形，多出来的裁掉 */
    private fun fit() {
        val w = texture.width.toFloat()
        val h = texture.height.toFloat()
        if (w == 0f || h == 0f) return
        val rotation = when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        // 系统已经按竖着拿的方向转过 sensor 度，横过来拿时再转回去
        val turned = sensor % 180 != 0
        val (bw, bh) = if (turned) size.height.toFloat() to size.width.toFloat() else size.width.toFloat() to size.height.toFloat()
        val scale = max(w / bw, h / bh)
        val m = Matrix()
        m.setRectToRect(RectF(0f, 0f, w, h), RectF((w - bw * scale) / 2, (h - bh * scale) / 2, (w + bw * scale) / 2, (h + bh * scale) / 2), Matrix.ScaleToFit.FILL)
        m.postRotate(-rotation.toFloat(), w / 2, h / 2)
        texture.setTransform(m)
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) = open()

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = fit()

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        val again = wanted
        stop()
        wanted = again
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
}
