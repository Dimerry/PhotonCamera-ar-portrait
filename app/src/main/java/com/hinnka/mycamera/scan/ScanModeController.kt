package com.hinnka.mycamera.scan

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.dimerry.artrack.Backend
import com.dimerry.artrack.FeatureMatcher
import com.dimerry.artrack.ScanEngine
import com.dimerry.artrack.VideoGlView
import com.dimerry.artrack.VideoOverlay
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.PreviewYuvFrameChannel
import com.hinnka.mycamera.stabilization.StabilizationImageReader
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ScanUiState(
    val active: Boolean = false,
    val status: String = "正在启动扫描…",
    /** 显示方向归一化四角，TL,TR,BR,BL；空表示没有锁定。 */
    val quad: List<Float> = emptyList(),
    val hit: Boolean = false,
    val inliers: Int = 0,
    val targetName: String = "",
) {
    val hasQuad: Boolean get() = quad.size == 8
}

/**
 * 把 ar-portrait 的识别引擎接到 Photon Camera 的预览 YUV 管线上。
 * 帧由 Camera2Controller 的 previewYuvChannel 复制一份租约过来，不额外开相机。
 */
class ScanModeController(
    private val context: Context,
    private val channel: PreviewYuvFrameChannel,
    private val state: () -> CameraState,
    private val ui: MutableStateFlow<ScanUiState>,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val resultPending = AtomicBoolean(false)

    private val engine = ScanEngine(context.applicationContext, object : ScanEngine.Listener {
        override fun onReady() {
            if (!released) publishStatus()
        }

        override fun onStatus(text: String) {
            if (released) return
            ui.value = ui.value.copy(active = true, status = text)
        }

        override fun onResult(result: FeatureMatcher.ScanResult?, matcherReady: Boolean) {
            // 识别在引擎线程；四边形、视频起播和 GL 视图都必须回主线程。
            if (!resultPending.compareAndSet(false, true)) return
            mainHandler.post {
                resultPending.set(false)
                handleResult(result, matcherReady)
            }
        }
    })

    private val backend = Backend(context.applicationContext)
    private var videoView: VideoGlView? = null
    private var videoOverlay: VideoOverlay? = null
    private var videoIdx = -1
    private var videoLookupIdx = -1
    private val videoSeq = AtomicInteger()
    @Volatile private var frontCamera = false
    @Volatile private var released = false
    private var missFrames = 0
    private var smoothed = FloatArray(8)
    private var hasSmoothed = false

    fun start() {
        ui.value = ScanUiState(active = true, status = "正在启动扫描…")
        channel.setScanTap(::onFrame)
        engine.start()
    }

    fun attachVideoView(view: VideoGlView) {
        if (videoView === view) return
        videoView = view
        view.showVideo(false)
        if (videoOverlay == null) {
            videoOverlay = VideoOverlay().also { it.attach(view) }
        }
        view.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            view.setViewSize((r - l).coerceAtLeast(1), (b - t).coerceAtLeast(1))
            ui.value.quad.takeIf { it.size == 8 }?.let { setVideoQuad(it) }
        }
    }

    /** 宿主退到后台时先收掉视频声音/画面，识别引擎保留，回前台继续。 */
    fun pause() {
        stopVideo()
    }

    fun release() {
        released = true
        channel.setScanTap(null)
        engine.release()
        stopVideo()
        ui.value = ScanUiState(active = false, status = "")
    }

    private fun onFrame(frame: StabilizationImageReader.AcquiredImage) {
        try {
            if (released) return
            val image = frame.image
            val plane = image.planes[0]
            val buffer = plane.buffer
            buffer.rewind()
            val width = image.width
            val height = image.height
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            // 整行拷贝，缩放交给引擎线程；逐像素取样会拖慢相机回调。
            val y = ByteArray(width * height)
            if (pixelStride == 1 && rowStride == width) {
                buffer.get(y, 0, minOf(buffer.limit(), y.size))
            } else {
                for (row in 0 until height) {
                    val base = row * rowStride
                    if (base >= buffer.limit()) break
                    if (pixelStride == 1) {
                        buffer.position(base)
                        buffer.get(y, row * width, minOf(width, buffer.remaining()))
                    } else {
                        for (col in 0 until width) {
                            val pos = base + col * pixelStride
                            if (pos >= buffer.limit()) break
                            y[row * width + col] = buffer.get(pos)
                        }
                    }
                }
            }
            val s = state()
            val info = s.availableCameras.firstOrNull { it.cameraId == s.currentCameraId }
            frontCamera = info?.lensFacing == CameraCharacteristics.LENS_FACING_FRONT
            val sensor = info?.sensorOrientation ?: 0
            val device = s.deviceRotation
            val rotation = if (frontCamera) {
                (sensor + device) % 360
            } else {
                (sensor - device + 360) % 360
            }
            val ts = if (frame.timestampNs > 0) frame.timestampNs / 1_000_000L else SystemClock.elapsedRealtime()
            engine.offer(y, width, height, rotation, ts)
        } catch (t: Throwable) {
            Log.w(TAG, "scan frame copy failed", t)
        } finally {
            frame.close()
        }
    }

    private fun handleResult(result: FeatureMatcher.ScanResult?, matcherReady: Boolean) {
        if (released) return
        val sr = result
        val ok = sr != null && sr.result != null && sr.result.ok &&
            sr.storeIdx >= 0 && sr.frameW > 0 && sr.frameH > 0
        if (!ok) {
            missFrames++
            if (missFrames >= 8) {
                // 目标离开画面后回到全库扫描，否则会一直只比对上一个目标。
                engine.setPreferred(-1)
            }
            hasSmoothed = false
            ui.value = ui.value.copy(
                status = statusText(sr),
                quad = emptyList(),
                hit = false,
                inliers = 0,
                targetName = "",
            )
            stopVideo()
            return
        }
        val corners = sr!!.result.corners
        val q = ArrayList<Float>(8)
        for (i in 0 until 4) {
            var x = corners[i * 2] / sr.frameW
            val y = corners[i * 2 + 1] / sr.frameH
            if (frontCamera) x = 1f - x
            q.add(x.coerceIn(0f, 1f))
            q.add(y.coerceIn(0f, 1f))
        }
        missFrames = 0
        // 轻量低通，压掉逐帧 ORB 抖动；目标丢失时立刻重置。
        if (hasSmoothed) {
            for (i in 0 until 8) q[i] = smoothed[i] * 0.6f + q[i] * 0.4f
        }
        for (i in 0 until 8) smoothed[i] = q[i]
        hasSmoothed = true
        val name = engine.targetName(sr.storeIdx)
        ui.value = ui.value.copy(
            status = "自动识别 · $name" + if (sr.result.inliers < 30) " · 信号弱" else "",
            quad = q,
            hit = true,
            inliers = sr.result.inliers,
            targetName = name,
        )
        setVideoQuad(q)
        videoView?.let { it.setTargetAspect(sr.targetAspect) }
        startVideoIfNeeded(sr.storeIdx)
    }

    private fun statusText(sr: FeatureMatcher.ScanResult?): String {
        if (engine.targetCount() == 0) return "目标库为空 · 请先同步云端作品"
        return "扫描中 · 库内 ${engine.targetCount()} 个目标"
    }

    private fun publishStatus() {
        ui.value = ui.value.copy(active = true, status = statusText(null))
    }

    private fun setVideoQuad(normalized: List<Float>) {
        val view = videoView ?: return
        if (view.width <= 0 || view.height <= 0 || normalized.size != 8) return
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        val q = FloatArray(8)
        for (i in 0 until 4) {
            q[i * 2] = normalized[i * 2] * w
            q[i * 2 + 1] = normalized[i * 2 + 1] * h
        }
        // 视频四角略微外扩，避免解码器/GL 采样边缘漏出底色。
        val cx = (q[0] + q[2] + q[4] + q[6]) / 4f
        val cy = (q[1] + q[3] + q[5] + q[7]) / 4f
        for (i in 0 until 4) {
            q[i * 2] = cx + (q[i * 2] - cx) * 1.02f
            q[i * 2 + 1] = cy + (q[i * 2 + 1] - cy) * 1.02f
        }
        view.setQuad(q)
    }

    private fun startVideoIfNeeded(idx: Int) {
        if (idx < 0) return
        if (idx == videoIdx) return
        if (idx == videoLookupIdx) return
        val videoFile = engine.videoFile(idx)
        if (videoFile != null) {
            val f = File(videoFile)
            if (f.exists() && f.length() > 0) {
                playFile(idx, f)
                return
            }
        }
        val rid = engine.remoteId(idx) ?: run {
            stopVideo()
            return
        }
        if (!backend.loggedIn()) {
            stopVideo()
            return
        }
        videoLookupIdx = idx
        val seq = videoSeq.incrementAndGet()
        Thread({
            var name: String? = null
            var status: String? = null
            try {
                name = backend.videoNameOf(rid)
                if (name != null) status = backend.statusOf(rid)
            } catch (t: Throwable) {
                Log.w(TAG, "video lookup failed", t)
            }
            val vn = name
            val st = status
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (released || seq != videoSeq.get() || videoLookupIdx != idx) return@post
                videoLookupIdx = -1
                if (vn.isNullOrBlank()) {
                    stopVideo()
                    return@post
                }
                val ext = if (vn.contains('.')) vn.substring(vn.lastIndexOf('.')) else ".mp4"
                val cache = File(engine.store.videosDir(), "$rid$ext")
                playStream(idx, backend.absolute("/f/$vn"), cache)
            }
        }, "photon-scan-video").start()
    }

    private fun playFile(idx: Int, file: File) {
        val overlay = videoOverlay ?: return
        videoIdx = idx
        videoView?.showVideo(true)
        videoView?.ensureEngine()
        videoView?.reset()
        overlay.play(context, VideoOverlay.Source.ofFile(file)) { msg ->
            Log.w(TAG, "video play failed: $msg")
        }
    }

    private fun playStream(idx: Int, url: String, cache: File) {
        val overlay = videoOverlay ?: return
        videoIdx = idx
        videoView?.showVideo(true)
        videoView?.ensureEngine()
        videoView?.reset()
        overlay.play(
            context,
            VideoOverlay.Source.streaming(url, backend.cookieHeader(), cache),
        ) { msg ->
            Log.w(TAG, "video stream failed: $msg")
        }
    }

    private fun stopVideo() {
        if (videoIdx != -1 || videoOverlay?.isPlaying == true) {
            videoIdx = -1
            videoOverlay?.stop()
            videoView?.clearQuad()
            videoView?.showVideo(false)
        }
        videoLookupIdx = -1
    }

    companion object {
        private const val TAG = "PhotonScanMode"
    }
}
