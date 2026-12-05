package com.hinnka.mycamera.scan

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import com.dimerry.artrack.Backend
import com.dimerry.artrack.FeatureMatcher
import com.dimerry.artrack.GyroPredictor
import com.dimerry.artrack.Homog
import com.dimerry.artrack.QuadSmoother
import com.dimerry.artrack.RotationMath
import com.dimerry.artrack.ScanEngine
import com.dimerry.artrack.VideoGlView
import com.dimerry.artrack.VideoOverlay
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.PreviewYuvFrameChannel
import com.hinnka.mycamera.stabilization.StabilizationImageReader
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.Arrays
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
    /** 识别内点少：独立小红点，不再拼进状态文字里改变胶囊宽度。 */
    val weakSignal: Boolean = false,
    /** 追踪框三态：关闭时不画框；仅追踪框时只画框不叠视频。 */
    val showBorder: Boolean = true,
    val borderOnly: Boolean = false,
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
    private val smoother = QuadSmoother()
    private var hasSmoothed = false
    private var lastOkTs = 0L
    private var videoCandidateIdx = -1
    private var videoCandidateFrames = 0

    private val prefs = context.getSharedPreferences("artrack", Context.MODE_PRIVATE)
    @Volatile private var gyroPredict = prefs.getBoolean("gyro_predict", true)
    @Volatile private var predSpanMs = prefs.getInt("predict_span_ms", 40)
    @Volatile private var borderMode = readBorderMode()
    private val gyro = GyroPredictor()
    private var renderLoop = false
    private var predBase: FloatArray? = null
    private var predBaseRef: FloatArray? = null
    private val predDelta = FloatArray(8)
    private var lastPredQuad: FloatArray? = null
    private var predS = 1f
    private var predDx = 0f
    private var predDy = 0f
    private var predRawW = 0
    private var predRawH = 0
    private var predRot = 0
    private var predTsNs = 0L
    private var kUnrot: DoubleArray? = null
    private var sceneGain = 1f

    private val renderCallback = Choreographer.FrameCallback { frameTimeNs -> onRenderFrame(frameTimeNs) }

    fun start() {
        refreshRuntimePrefs()
        ui.value = ScanUiState(
            active = true,
            status = "正在启动扫描…",
            showBorder = borderMode != 0,
            borderOnly = borderMode == 2,
        )
        channel.setScanTap(::onFrame)
        engine.start()
        if (gyroPredict) gyro.start(context)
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
        gyro.stop()
        stopVideo()
    }

    fun resume() {
        refreshRuntimePrefs()
        if (gyroPredict && !gyro.isRunning()) {
            gyro.start(context)
        }
        videoView?.setDirectMode(false)
        videoView?.ensureEngine()
    }

    fun release() {
        released = true
        stopRenderLoop()
        gyro.stop()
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
        refreshRuntimePrefs()
        val sr = result
        val ok = sr != null && sr.result != null && sr.result.ok &&
            sr.storeIdx >= 0 && sr.frameW > 0 && sr.frameH > 0
        val nowMs = SystemClock.elapsedRealtime()
        if (!ok) {
            missFrames++
            if (missFrames >= 8) {
                // 目标离开画面后回到全库扫描，否则会一直只比对上一个目标。
                engine.setPreferred(-1)
            }
            // 偶发丢一帧不要把框和视频立刻收掉：保持 260ms，避免识别/视频在
            // “有→无→有”之间来回跳。超过 120ms 先停视频，只留框。
            if (smoother.isInited() && lastOkTs > 0 && nowMs - lastOkTs < HOLD_MS) {
                return
            }
            // 框最多保持 260ms；视频单独留 2.5s 的“隐藏但不停解码”窗口。
            // 这样丢帧时画面不会残留，重新命中时也不会从第 0 帧重启造成跳变。
            val keepVideo = videoIdx >= 0 && lastOkTs > 0 && nowMs - lastOkTs < VIDEO_HOLD_MS
            if (keepVideo) {
                videoView?.showVideo(false)
                videoOverlay?.setMuted(true)
            } else {
                stopVideo()
            }
            engine.setPreferred(-1)
            smoother.reset()
            hasSmoothed = false
            lastOkTs = 0L
            missFrames = 0
            videoCandidateIdx = -1
            videoCandidateFrames = 0
            stopRenderLoop()
            ui.value = ui.value.copy(
                status = statusText(sr),
                quad = emptyList(),
                hit = false,
                inliers = 0,
                targetName = "",
                weakSignal = false,
                showBorder = borderMode != 0,
                borderOnly = borderMode == 2,
            )
            return
        }
        lastOkTs = nowMs
        missFrames = 0
        val corners = sr!!.result.corners
        val viewW = videoView?.width ?: 0
        val viewH = videoView?.height ?: 0
        val scale = if (viewW > 0 && viewH > 0) {
            maxOf(viewW.toFloat() / sr.frameW, viewH.toFloat() / sr.frameH)
        } else {
            1f
        }
        val dx = if (viewW > 0) (viewW - sr.frameW * scale) / 2f else 0f
        val dy = if (viewH > 0) (viewH - sr.frameH * scale) / 2f else 0f
        val qPx = FloatArray(8)
        for (i in 0 until 4) {
            var x = corners[i * 2]
            if (frontCamera) x = sr.frameW - x
            val y = corners[i * 2 + 1]
            if (viewW > 0 && viewH > 0) {
                qPx[i * 2] = (x * scale + dx).coerceIn(0f, viewW.toFloat())
                qPx[i * 2 + 1] = (y * scale + dy).coerceIn(0f, viewH.toFloat())
            } else {
                qPx[i * 2] = x.coerceIn(0f, sr.frameW.toFloat())
                qPx[i * 2 + 1] = y.coerceIn(0f, sr.frameH.toFloat())
            }
        }
        // QuadSmoother 的门限/死区都是像素单位；之前直接用归一化坐标做 EMA，
        // 平滑几乎不起作用，识别帧和预测帧交替时整框就会来回跳。
        val sampleMs = if (sr.tsMs > 0) sr.tsMs else nowMs
        val quality = (sr.result.inliers / 40f).coerceIn(0.25f, 1f)
        val weight = if (sr.tracked) 0.9f else (sr.result.inliers / 50f).coerceIn(0.5f, 1f)
        val smoothPx = (if (sr.tracked) {
            smoother.follow(qPx, quality, sampleMs)
        } else {
            smoother.update(qPx, weight, sampleMs)
        }).clone()
        hasSmoothed = true
        val q = ArrayList<Float>(8)
        if (viewW > 0 && viewH > 0) {
            for (i in 0 until 8) {
                q.add((smoothPx[i] / if (i % 2 == 0) viewW else viewH).coerceIn(0f, 1f))
            }
        } else {
            for (i in 0 until 8) q.add((smoothPx[i] / if (i % 2 == 0) sr.frameW else sr.frameH).coerceIn(0f, 1f))
        }
        val name = engine.targetName(sr.storeIdx)
        ui.value = ui.value.copy(
            status = "自动识别 · $name",
            quad = q,
            hit = true,
            inliers = sr.result.inliers,
            targetName = name,
            weakSignal = sr.result.inliers < 30,
            showBorder = borderMode != 0,
            borderOnly = borderMode == 2,
        )
        // 刚回前台时 VideoGlView 可能还没量出尺寸；此时 smoothPx 还是分析帧
        // 坐标，直接塞给 GL 会把视频放大到整屏。等下一帧有尺寸后再设。
        if (viewW > 0 && viewH > 0) setVideoQuadPx(smoothPx)
        videoView?.let { it.setTargetAspect(sr.targetAspect) }
        if (sr.storeIdx == videoCandidateIdx) {
            videoCandidateFrames++
        } else {
            videoCandidateIdx = sr.storeIdx
            videoCandidateFrames = 1
        }
        if (!ui.value.borderOnly) {
            if (videoIdx == sr.storeIdx && videoOverlay?.isPlaying == true) {
                // 短暂丢失时只是隐藏/静音，重新命中直接显示，不重启解码。
                videoView?.showVideo(true)
                videoOverlay?.setMuted(false)
            } else if (videoCandidateFrames >= 4) {
                // 新目标连续确认后再换视频，偶发误匹配不会把正在播的视频重启。
                startVideoIfNeeded(sr.storeIdx)
            }
        }
        updateVideoGain()

        // 记录这一帧的位姿，渲染循环按陀螺仪增量把框推到上屏时刻。
        if (viewW > 0 && viewH > 0) {
            predBase = smoothPx
            predS = scale
            predDx = dx
            predDy = dy
            predRawW = sr.rawW
            predRawH = sr.rawH
            predRot = sr.rotation
            predTsNs = if (sr.tsMs > 0) sr.tsMs * 1_000_000L else SystemClock.elapsedRealtimeNanos()
            predBaseRef = null
            kUnrot = null
            Arrays.fill(predDelta, 0f)
            lastPredQuad = null
            startRenderLoop()
        }
    }

    /** 设置页可能在本控制器存活期间改陀螺/边框模式，不能只在构造时读一次。 */
    private fun refreshRuntimePrefs() {
        val wantGyro = prefs.getBoolean("gyro_predict", true)
        predSpanMs = prefs.getInt("predict_span_ms", predSpanMs)
        if (wantGyro != gyroPredict) {
            gyroPredict = wantGyro
            if (wantGyro) {
                if (!gyro.isRunning()) gyro.start(context)
            } else {
                gyro.stop()
                stopRenderLoop()
            }
        }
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

    private fun readBorderMode(): Int {
        val p = context.getSharedPreferences("artrack", Context.MODE_PRIVATE)
        return if (p.contains("border_mode")) {
            p.getInt("border_mode", 0)
        } else {
            if (p.getBoolean("border_with_video", false)) 1 else 0
        }
    }

    private fun startRenderLoop() {
        if (renderLoop || !gyroPredict || !gyro.isRunning() || !gyro.available()) return
        renderLoop = true
        Choreographer.getInstance().postFrameCallback(renderCallback)
    }

    private fun stopRenderLoop() {
        renderLoop = false
        predBase = null
        predBaseRef = null
        Arrays.fill(predDelta, 0f)
        lastPredQuad = null
    }

    /**
     * 每个 vsync 把上一帧位姿按陀螺仪实测转角推到当前时刻。
     * 预测量是"测量"出来的，不是速度外推，避免像纯速度预测那样冲过头。
     */
    private fun onRenderFrame(frameTimeNs: Long) {
        val view = videoView
        if (!renderLoop || !hasSmoothed || predBase == null || released || view == null) {
            stopRenderLoop()
            return
        }
        val nowNs = SystemClock.elapsedRealtimeNanos()
        // 太新（离采集不到 6ms）时预测意义不大，等下一帧。
        if (nowNs - predTsNs >= 6_000_000L) {
            val q = predictQuad(nowNs)
            if (q != null && isConvexQuad(q) && movedEnough(q, lastPredQuad)) {
                lastPredQuad = q
                val vw = view.width.toFloat()
                val vh = view.height.toFloat()
                if (vw > 0 && vh > 0) {
                    val nq = ArrayList<Float>(8)
                    for (i in 0 until 4) {
                        nq.add((q[i * 2] / vw).coerceIn(0f, 1f))
                        nq.add((q[i * 2 + 1] / vh).coerceIn(0f, 1f))
                    }
                    ui.value = ui.value.copy(quad = nq)
                    if (videoPlaying()) setVideoQuadPx(q)
                }
            }
        }
        Choreographer.getInstance().postFrameCallback(renderCallback)
    }

    private fun predictQuad(nowNs: Long): FloatArray? {
        if (!gyroPredict || !gyro.available()) return null
        val base = predBase ?: return null
        if (predRawW <= 0 || predRawH <= 0) return null
        return try {
            if (kUnrot == null) {
                val info = state().availableCameras.firstOrNull {
                    it.cameraId == state().currentCameraId
                }
                val f35 = info?.focalLength35mmEquivalent ?: 0f
                val f = if (f35 > 0f) f35 * predRawW / 36.0 else predRawW * 1.2
                kUnrot = RotationMath.cameraK(f, predRawW / 2.0, predRawH / 2.0)
            }
            // 结果稀疏时（跟踪/校验帧之间可能隔 100~300ms），固定“采集+span”
            // 会让框冻结在那一帧。这里按当前时刻补到预览帧，最多外推 150ms。
            val previewLagNs = predSpanMs.coerceIn(0, 60) * 1_000_000L
            val targetNs = minOf(
                nowNs - previewLagNs,
                predTsNs + 150_000_000L
            )
            if (targetNs <= predTsNs) return null
            val h = gyro.predictionHomography(
                predTsNs, targetNs, predRot, kUnrot, predRawW, predRawH
            ) ?: return null
            val sv = doubleArrayOf(
                predS.toDouble(), 0.0, predDx.toDouble(),
                0.0, predS.toDouble(), predDy.toDouble(),
                0.0, 0.0, 1.0
            )
            val svi = RotationMath.invert3(sv) ?: return null
            val hv = RotationMath.mul3(RotationMath.mul3(sv, h), svi)
            val out = FloatArray(8)
            val pt = FloatArray(2)
            for (i in 0 until 4) {
                if (!Homog.apply(hv, base[i * 2].toDouble(), base[i * 2 + 1].toDouble(), pt)) return null
                if (abs(pt[0] - base[i * 2]) > 90 || abs(pt[1] - base[i * 2 + 1]) > 90) {
                    return null
                }
                out[i * 2] = pt[0]
                out[i * 2 + 1] = pt[1]
            }
            var maxD = 0f
            for (i in 0 until 8) {
                val d = abs(out[i] - base[i])
                if (d > maxD) maxD = d
            }
            if (maxD < PRED_DEAD_PX) {
                Arrays.fill(predDelta, 0f)
                return null
            }
            val a = if (base !== predBaseRef) 1f else PRED_SMOOTH
            for (i in 0 until 8) {
                predDelta[i] += (out[i] - base[i] - predDelta[i]) * a
                out[i] = base[i] + predDelta[i]
            }
            predBaseRef = base
            out
        } catch (t: Throwable) {
            null
        }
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
        private const val PRED_DEAD_PX = 1.6f
        private const val PRED_SMOOTH = 0.55f
        /** 偶发丢帧保持时长：与旧 AR 客户端一致，避免框/视频闪烁。 */
        private const val HOLD_MS = 260L
        private const val VIDEO_HOLD_MS = 2_500L
    }
}
