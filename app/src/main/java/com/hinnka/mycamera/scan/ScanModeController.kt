package com.hinnka.mycamera.scan

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import com.dimerry.artrack.Backend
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
import kotlin.math.abs

data class ScanUiState(
    val active: Boolean = false,
    val status: String = "正在启动扫描…",
    /** 显示方向归一化四角，TL,TR,BR,BL；空表示没有锁定。 */
    val quad: List<Float> = emptyList(),
    val hit: Boolean = false,
    val inliers: Int = 0,
    val targetName: String = "",
    /** 识别质量低：独立小红点，不再拼进状态文字里改变胶囊宽度。 */
    val weakSignal: Boolean = false,
    /** 追踪框三态：关闭时不画框；仅追踪框时只画框不叠视频。 */
    val showBorder: Boolean = true,
    val borderOnly: Boolean = false,
) {
    val hasQuad: Boolean get() = quad.size == 8
}

/**
 * 把 ar-portrait 的 TraceAR 识别引擎接到 Photon Camera 的预览 YUV 管线上。
 * 帧由 Camera2Controller 的 previewYuvChannel 复制一份租约过来，不额外开相机。
 *
 * <p>分析帧只负责更新 6DoF 位姿；渲染循环每个 vsync 按显示时刻外推并投影一次，
 * 追踪框和叠加视频都吃这同一组四角。旧的 QuadSmoother / 陀螺仪预测 / 单应四边形
 * 平滑链路已移除。</p>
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

        override fun onResult(result: ScanEngine.ScanResult?) {
            // 场景光斑/位姿都在引擎线程算完，UI、视频起播和 GL 视图必须回主线程。
            if (!resultPending.compareAndSet(false, true)) return
            mainHandler.post {
                resultPending.set(false)
                handleResult(result)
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
    @Volatile private var lastRotation = -1
    private var lastOkTs = 0L
    private var videoCandidateIdx = -1
    private var videoCandidateFrames = 0
    private var targetAspect = 0f

    private val prefs = context.getSharedPreferences("artrack", Context.MODE_PRIVATE)
    @Volatile private var borderMode = readBorderMode()
    private var renderLoop = false
    private val renderQuad = FloatArray(8)
    private var lastRenderQuad: FloatArray? = null
    private var sceneGain = 1f

    private val renderCallback = Choreographer.FrameCallback { frameTimeNs -> onRenderFrame(frameTimeNs) }

    fun start() {
        refreshBorderMode()
        ui.value = ScanUiState(
            active = true,
            status = "正在启动扫描…",
            showBorder = borderMode != 0,
            borderOnly = borderMode == 2,
        )
        channel.setScanTap(::onFrame)
        engine.start()
    }

    fun attachVideoView(view: VideoGlView) {
        if (videoView === view) return
        // 设置页/回前台后 Compose 可能重建 VideoGlView。旧 overlay 不能继续
        // 往已销毁的旧 TextureView 里解码，否则新视图永远是黑的。
        stopVideo()
        view.setDirectMode(false)
        videoView = view
        view.showVideo(false)
        if (videoOverlay == null) {
            videoOverlay = VideoOverlay().also { it.attach(view) }
        } else {
            videoOverlay!!.attach(view)
        }
        view.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            view.setViewSize((r - l).coerceAtLeast(1), (b - t).coerceAtLeast(1))
            ui.value.quad.takeIf { it.size == 8 }?.let { setVideoQuad(it) }
        }
    }

    /** 宿主退到后台时先收掉视频声音/画面，识别引擎保留，回前台继续。 */
    fun pause() {
        stopRenderLoop()
        stopVideo()
    }

    fun resume() {
        refreshBorderMode()
        videoView?.setDirectMode(false)
        videoView?.ensureEngine()
    }

    fun release() {
        released = true
        stopRenderLoop()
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
            // 整行拷贝，旋转/缩放交给引擎；逐像素取样会拖慢相机回调。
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
            // 横竖屏切换后旧的位姿坐标系已失效：清掉框/视频，等下一帧重新锁定。
            if (lastRotation in 0..359 && rotation != lastRotation) {
                lastRotation = rotation
                mainHandler.post {
                    if (released) return@post
                    engine.resetPose()
                    stopRenderLoop()
                    stopVideo()
                    ui.value = ui.value.copy(
                        quad = emptyList(),
                        hit = false,
                        inliers = 0,
                        targetName = "",
                        weakSignal = false,
                    )
                }
            } else {
                lastRotation = rotation
            }
            val ts = if (frame.timestampNs > 0) frame.timestampNs / 1_000_000L else SystemClock.elapsedRealtime()
            engine.offer(y, width, height, rotation, ts)
        } catch (t: Throwable) {
            Log.w(TAG, "scan frame copy failed", t)
        } finally {
            frame.close()
        }
    }

    private fun handleResult(result: ScanEngine.ScanResult?) {
        if (released) return
        refreshBorderMode()
        if (result == null || !result.engineReady) {
            // 目标库还在编译/为空：不要按「丢失」累计，状态文字由引擎的 onStatus 维护。
            stopVideo()
            clearTracked()
            return
        }
        val nowMs = SystemClock.elapsedRealtime()
        val ok = result.storeIdx >= 0 && result.status > 0 && result.poseValid && engine.isPoseValid()
        if (!ok) {
            // 偶发丢一帧不要把框和视频立刻收掉：保持 260ms，避免识别/视频在
            // “有→无→有”之间来回跳。超过 120ms 先停视频，只留框。
            if (lastOkTs > 0 && nowMs - lastOkTs < HOLD_MS) return
            // 框最多保持 260ms；视频单独留 2.5s 的“隐藏但不停解码”窗口。
            // 这样丢帧时画面不会残留，重新命中时也不会从第 0 帧重启造成跳变。
            val keepVideo = videoIdx >= 0 && lastOkTs > 0 && nowMs - lastOkTs < VIDEO_HOLD_MS
            if (keepVideo) {
                videoView?.showVideo(false)
                videoOverlay?.setMuted(true)
            } else {
                stopVideo()
            }
            clearTracked()
            ui.value = ui.value.copy(status = statusText())
            return
        }
        lastOkTs = nowMs
        val name = engine.targetName(result.storeIdx)
        targetAspect = result.targetAspect
        ui.value = ui.value.copy(
            status = "自动识别 · $name",
            hit = true,
            inliers = result.inliers,
            targetName = name,
            weakSignal = result.weak,
            showBorder = borderMode != 0,
            borderOnly = borderMode == 2,
        )
        if (targetAspect > 0f) videoView?.setTargetAspect(targetAspect)
        if (result.storeIdx == videoCandidateIdx) {
            videoCandidateFrames++
        } else {
            videoCandidateIdx = result.storeIdx
            videoCandidateFrames = 1
        }
        if (!ui.value.borderOnly) {
            if (videoIdx == result.storeIdx && videoOverlay?.isPlaying == true) {
                // 短暂丢失时只是隐藏/静音，重新命中直接显示，不重启解码。
                videoView?.showVideo(true)
                videoOverlay?.setMuted(false)
            } else if (videoCandidateFrames >= 4) {
                // 新目标连续确认后再换视频，偶发误匹配不会把正在播的视频重启。
                startVideoIfNeeded(result.storeIdx)
            }
        }
        updateVideoGain()
        // 分析帧里不额外投影：每个 vsync 只调用一次 poseAt，否则半程 slerp
        // 会在 30Hz 分析帧上多走一步，形成周期性抖动。
        startRenderLoop()
    }

    /** 设置页可能在本控制器存活期间改边框模式，不能只在构造时读一次。 */
    private fun refreshBorderMode() {
        val wantBorder = readBorderMode()
        if (wantBorder != borderMode) {
            borderMode = wantBorder
            ui.value = ui.value.copy(
                showBorder = wantBorder != 0,
                borderOnly = wantBorder == 2,
            )
            if (wantBorder == 2) {
                videoView?.showVideo(false)
                videoView?.clearQuad()
                stopVideo()
            }
        }
    }

    private fun statusText(): String {
        if (engine.targetCount() == 0) return "目标库为空 · 请先同步云端作品"
        return "扫描中 · 库内 ${engine.targetCount()} 个目标"
    }

    private fun publishStatus() {
        ui.value = ui.value.copy(active = true, status = statusText())
    }

    private fun clearTracked() {
        lastOkTs = 0L
        videoCandidateIdx = -1
        videoCandidateFrames = 0
        targetAspect = 0f
        engine.resetPose()
        stopRenderLoop()
        ui.value = ui.value.copy(
            quad = emptyList(),
            hit = false,
            inliers = 0,
            targetName = "",
            weakSignal = false,
            showBorder = borderMode != 0,
            borderOnly = borderMode == 2,
        )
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
        setVideoQuadPx(q)
    }

    private fun setVideoQuadPx(px: FloatArray) {
        val view = videoView ?: return
        // 视频四角略微外扩，避免解码器/GL 采样边缘漏出底色。
        val q = px.copyOf()
        val cx = (q[0] + q[2] + q[4] + q[6]) / 4f
        val cy = (q[1] + q[3] + q[5] + q[7]) / 4f
        for (i in 0 until 4) {
            q[i * 2] = cx + (q[i * 2] - cx) * 1.02f
            q[i * 2 + 1] = cy + (q[i * 2 + 1] - cy) * 1.02f
        }
        view.setQuad(q)
    }

    private fun startVideoIfNeeded(idx: Int) {
        if (idx < 0 || ui.value.borderOnly) return
        if (idx == videoIdx) {
            if (videoOverlay?.isPlaying == true) return
            videoIdx = -1
        }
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
            try {
                name = backend.videoNameOf(rid)
            } catch (t: Throwable) {
                Log.w(TAG, "video lookup failed", t)
            }
            val vn = name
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

    private fun readBorderMode(): Int {
        val p = context.getSharedPreferences("artrack", Context.MODE_PRIVATE)
        return if (p.contains("border_mode")) {
            p.getInt("border_mode", 0)
        } else {
            if (p.getBoolean("border_with_video", false)) 1 else 0
        }
    }

    private fun startRenderLoop() {
        if (renderLoop || released || !engine.isPoseValid()) return
        renderLoop = true
        Choreographer.getInstance().postFrameCallback(renderCallback)
    }

    private fun stopRenderLoop() {
        renderLoop = false
        lastRenderQuad = null
    }

    /**
     * 每个 vsync 把分析帧缓存下来的 6DoF 位姿按显示时刻外推一次，投影成取景器四角。
     * 追踪框与叠加视频共用这一组四角；不做任何四边形平滑。
     */
    private fun onRenderFrame(frameTimeNs: Long) {
        if (!renderLoop || released) return
        val nowMs = SystemClock.elapsedRealtime()
        if (lastOkTs <= 0 || nowMs - lastOkTs > HOLD_MS) {
            stopRenderLoop()
            return
        }
        val view = videoView
        if (view == null || view.width <= 0 || view.height <= 0) {
            stopRenderLoop()
            return
        }
        if (!engine.project(nowMs, view.width, view.height, frontCamera, renderQuad)) {
            stopRenderLoop()
            return
        }
        if (isConvexQuad(renderQuad) && movedEnough(renderQuad, lastRenderQuad)) {
            lastRenderQuad = renderQuad.clone()
            val vw = view.width.toFloat()
            val vh = view.height.toFloat()
            val nq = ArrayList<Float>(8)
            for (i in 0 until 4) {
                nq.add((renderQuad[i * 2] / vw).coerceIn(0f, 1f))
                nq.add((renderQuad[i * 2 + 1] / vh).coerceIn(0f, 1f))
            }
            ui.value = ui.value.copy(quad = nq)
            if (videoPlaying()) setVideoQuadPx(renderQuad)
        }
        Choreographer.getInstance().postFrameCallback(renderCallback)
    }

    private fun isConvexQuad(q: FloatArray): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val x0 = q[i * 2]
            val y0 = q[i * 2 + 1]
            val x1 = q[((i + 1) % 4) * 2]
            val y1 = q[((i + 1) % 4) * 2 + 1]
            val x2 = q[((i + 2) % 4) * 2]
            val y2 = q[((i + 2) % 4) * 2 + 1]
            val cross = (x1 - x0) * (y2 - y1) - (y1 - y0) * (x2 - x1)
            val s = if (cross > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    private fun movedEnough(q: FloatArray, last: FloatArray?): Boolean {
        if (last == null) return true
        for (i in 0 until 8) {
            if (abs(q[i] - last[i]) > 0.3f) return true
        }
        return false
    }

    private fun updateVideoGain() {
        val view = videoView ?: return
        if (!videoPlaying()) return
        val luma = engine.sceneLuma
        if (luma <= 1f) return
        val target = 118f
        val raw = (luma / target).coerceIn(0.35f, 1f)
        val g = 1f - (1f - raw) / 3f
        sceneGain += (g - sceneGain) * 0.06f
        view.setBrightness(sceneGain)
    }

    private fun videoPlaying(): Boolean {
        return videoIdx >= 0 && videoOverlay?.isPlaying == true
    }

    companion object {
        private const val TAG = "PhotonScanMode"
        /** 偶发丢帧保持时长：与旧 AR 客户端一致，避免框/视频闪烁。 */
        private const val HOLD_MS = 260L
        private const val VIDEO_HOLD_MS = 2_500L
    }
}