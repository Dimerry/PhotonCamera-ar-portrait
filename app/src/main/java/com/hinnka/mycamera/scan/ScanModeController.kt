package com.hinnka.mycamera.scan

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import com.dimerry.artrack.Backend
import com.dimerry.artrack.MultiVideoGlView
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
    val status: String = "正在启动扫描…",
    /** 最近一个锁定目标的显示方向归一化四角；多目标时只画一个框。 */
    val quad: List<Float> = emptyList(),
    /** 识别质量低：独立小红点。 */
    val weakSignal: Boolean = false,
    val showBorder: Boolean = true,
    val borderOnly: Boolean = false,
)

/**
 * TraceAR 多目标扫描：最多 6 个目标同时识别、同时播放。
 *
 * <p>每个目标固定占一个 VideoGlView / VideoOverlay；分析帧只更新 6DoF 位姿，
 * 渲染循环按显示时刻逐个目标外推投影，互不影响。</p>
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
        override fun onReady() { if (!released) publishStatus() }
        override fun onStatus(text: String) {
            if (!released) ui.value = ui.value.copy(status = text)
        }
        override fun onResults(results: List<ScanEngine.ScanResult>) {
            if (!resultPending.compareAndSet(false, true)) return
            mainHandler.post {
                resultPending.set(false)
                handleResults(results)
            }
        }
    })

    private val backend = Backend(context.applicationContext)
    private var container: MultiVideoGlView? = null
    private val overlays = arrayOfNulls<VideoOverlay>(MultiVideoGlView.MAX_TARGETS)
    private val slots = LinkedHashMap<Int, Slot>()
    private val videoSeq = AtomicInteger()
    @Volatile private var frontCamera = false
    @Volatile private var released = false
    @Volatile private var lastRotation = -1
    private var targetAspect = 0f

    private val prefs = context.getSharedPreferences("artrack", Context.MODE_PRIVATE)
    @Volatile private var borderMode = readBorderMode()
    private var renderLoop = false
    private val renderQuad = FloatArray(8)
    private val sceneGain = FloatArray(MultiVideoGlView.MAX_TARGETS) { 1f }

    private val renderCallback = Choreographer.FrameCallback { onRenderFrame(it) }

    private class Slot(val idx: Int, val viewIndex: Int) {
        var lastSeen = 0L
        var candidate = 0
        var aspect = 0f
        var playing = false
        var lookupPending = false
        var lookupSeq = 0
        var lastQuad: FloatArray? = null
        var lastArea = 0f
    }

    fun start() {
        refreshBorderMode()
        ui.value = ScanUiState(
            status = "正在启动扫描…",
            showBorder = borderMode != 0,
            borderOnly = borderMode == 2,
        )
        channel.setScanTap(::onFrame)
        engine.start()
    }

    fun attachVideoContainer(view: MultiVideoGlView) {
        if (container === view) return
        stopAllVideos()
        slots.clear()
        overlays.forEach { it?.stop() }
        overlays.fill(null)
        container = view
        for (i in 0 until MultiVideoGlView.MAX_TARGETS) {
            val v = view.view(i) ?: continue
            v.setDirectMode(false)
            v.showVideo(false)
            v.setViewSize(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1))
            overlays[i] = VideoOverlay().also { it.attach(v) }
        }
        view.post {
            for (i in 0 until MultiVideoGlView.MAX_TARGETS) {
                view.view(i)?.let { v ->
                    v.setViewSize(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1))
                }
            }
        }
    }

    fun pause() {
        stopRenderLoop()
        stopAllVideos()
    }

    fun resume() {
        refreshBorderMode()
        container?.let { c ->
            for (i in 0 until MultiVideoGlView.MAX_TARGETS) {
                c.view(i)?.setDirectMode(false)
                c.view(i)?.ensureEngine()
            }
        }
    }

    fun release() {
        released = true
        stopRenderLoop()
        channel.setScanTap(null)
        engine.release()
        stopAllVideos()
        overlays.forEach { it?.stop() }
        overlays.fill(null)
        container = null
        slots.clear()
        ui.value = ScanUiState(status = "")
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
            val rotation = if (frontCamera) (sensor + device) % 360
            else (sensor - device + 360) % 360
            if (lastRotation in 0..359 && rotation != lastRotation) {
                lastRotation = rotation
                mainHandler.post {
                    if (released) return@post
                    engine.resetPose()
                    stopRenderLoop()
                    stopAllVideos()
                    slots.clear()
                    ui.value = ui.value.copy(quad = emptyList(), weakSignal = false)
                }
            } else {
                lastRotation = rotation
            }
            val ts = if (frame.timestampNs > 0) frame.timestampNs / 1_000_000L
            else SystemClock.elapsedRealtime()
            engine.offer(y, width, height, rotation, ts)
        } catch (t: Throwable) {
            Log.w(TAG, "scan frame copy failed", t)
        } finally {
            frame.close()
        }
    }

    /**
     * 取或建一个目标的槽位。所有视图都已被占用时，先收回「本帧没有命中且已过
     * 短时保持窗口」的最旧槽位。保持窗口内的目标不能抢，否则一次瞬时丢帧就会
     * 把正在播放的视频换掉；超出窗口的目标已经由 [handleResults] 收掉播放器，
     * 这里只做槽位交接。
     */
    private fun allocateSlot(storeIdx: Int, now: Long): Slot? {
        slots[storeIdx]?.let { return it }
        var viewIndex = (0 until MultiVideoGlView.MAX_TARGETS).firstOrNull { i ->
            slots.values.none { it.viewIndex == i }
        }
        if (viewIndex == null) {
            val expired = slots.values
                .filter { now - it.lastSeen > HOLD_MS }
                .minByOrNull { it.lastSeen }
            if (expired != null) {
                viewIndex = expired.viewIndex
                stopSlotVideo(expired)
                slots.remove(expired.idx)
            }
        }
        val free = viewIndex ?: return null
        return Slot(storeIdx, free).also { slots[storeIdx] = it }
    }

    private fun handleResults(results: List<ScanEngine.ScanResult>) {
        if (released) return
        refreshBorderMode()
        val now = SystemClock.elapsedRealtime()
        val valid = results.filter { it.engineReady && it.storeIdx >= 0 && it.poseValid }
        val seen = HashSet<Int>()
        valid.forEach { seen.add(it.storeIdx) }
        // 先把本帧命中的已有槽位记成最新，再给新目标腾位；否则同一帧里先处理的
        // 新目标会把后面才处理、但本帧其实还有结果的旧目标槽位抢走。
        valid.forEach { r -> slots[r.storeIdx]?.lastSeen = now }
        for (r in valid) {
            val slot = allocateSlot(r.storeIdx, now) ?: continue
            slot.lastSeen = now
            slot.aspect = r.targetAspect
            slot.candidate++
            if (!ui.value.borderOnly) {
                if (slot.playing) {
                    // 目标短暂移出画面后回来：解码器还在，直接恢复显示，不能等
                    // 2.5s 后才重新起播，否则会明显卡住。
                    val v = container?.view(slot.viewIndex)
                    v?.showVideo(true)
                    v?.ensureEngine()
                    overlays[slot.viewIndex]?.setMuted(false)
                } else if (slot.candidate >= 2) {
                    startVideoIfNeeded(slot)
                }
            }
        }
        // 没出现在本帧的目标：先隐藏/静音，超过 2.5s 再收掉播放器。
        // 超过视频保持窗口的槽位必须从表里移除并归还 viewIndex，否则扫描过的
        // 目标会永久占住视图，后续新目标无论识别成功多少次都分不到叠加层。
        val expired = ArrayList<Int>()
        slots.values.forEach { slot ->
            if (!seen.contains(slot.idx) && now - slot.lastSeen > HOLD_MS) {
                slot.lastQuad = null
                if (now - slot.lastSeen > VIDEO_HOLD_MS) {
                    stopSlotVideo(slot)
                    expired.add(slot.idx)
                } else {
                    container?.view(slot.viewIndex)?.showVideo(false)
                    overlays[slot.viewIndex]?.setMuted(true)
                }
            }
        }
        for (idx in expired) slots.remove(idx)
        val active = slots.values.count { now - it.lastSeen <= HOLD_MS }
        ui.value = ui.value.copy(
            status = if (active > 0) "自动识别 · $active 个目标" else statusText(),
            weakSignal = valid.any { it.weak },
            showBorder = borderMode != 0,
            borderOnly = borderMode == 2,
        )
        if (active > 0) startRenderLoop()
        else {
            stopRenderLoop()
            ui.value = ui.value.copy(quad = emptyList())
        }
    }

    private fun startVideoIfNeeded(slot: Slot) {
        if (ui.value.borderOnly || slot.playing || slot.lookupPending) return
        val idx = slot.idx
        val videoFile = engine.videoFile(idx)
        if (videoFile != null) {
            val f = File(videoFile)
            if (f.exists() && f.length() > 0) {
                playFile(slot, f)
                return
            }
        }
        val rid = engine.remoteId(idx) ?: return
        if (!backend.loggedIn()) return
        val seq = videoSeq.incrementAndGet()
        slot.lookupSeq = seq
        slot.lookupPending = true
        Thread({
            var name: String? = null
            try { name = backend.videoNameOf(rid) } catch (t: Throwable) {
                Log.w(TAG, "video lookup failed", t)
            }
            val vn = name
            mainHandler.post {
                if (released || seq != slot.lookupSeq || slots[slot.idx] !== slot) return@post
                slot.lookupPending = false
                if (vn.isNullOrBlank()) return@post
                val ext = if (vn.contains('.')) vn.substring(vn.lastIndexOf('.')) else ".mp4"
                val cache = File(engine.store.videosDir(), "$rid$ext")
                playStream(slot, backend.absolute("/f/$vn"), cache)
            }
        }, "photon-scan-video").start()
    }

    private fun playFile(slot: Slot, file: File) {
        val view = container?.view(slot.viewIndex) ?: return
        val overlay = overlays[slot.viewIndex] ?: return
        slot.playing = true
        view.setTargetAspect(slot.aspect)
        view.showVideo(true)
        view.ensureEngine()
        view.reset()
        overlay.play(context, VideoOverlay.Source.ofFile(file)) { msg ->
            Log.w(TAG, "video play failed: $msg")
        }
    }

    private fun playStream(slot: Slot, url: String, cache: File) {
        val view = container?.view(slot.viewIndex) ?: return
        val overlay = overlays[slot.viewIndex] ?: return
        slot.playing = true
        view.setTargetAspect(slot.aspect)
        view.showVideo(true)
        view.ensureEngine()
        view.reset()
        overlay.play(context, VideoOverlay.Source.streaming(url, backend.cookieHeader(), cache)) { msg ->
            Log.w(TAG, "video stream failed: $msg")
        }
    }

    private fun stopSlotVideo(slot: Slot) {
        slot.lastQuad = null
        slot.lastArea = 0f
        slot.playing = false
        slot.lookupPending = false
        slot.lookupSeq++
        overlays[slot.viewIndex]?.stop()
        container?.view(slot.viewIndex)?.clearQuad()
        container?.view(slot.viewIndex)?.showVideo(false)
    }

    private fun stopAllVideos() {
        slots.values.forEach { stopSlotVideo(it) }
        overlays.forEach { it?.stop() }
    }

    private fun refreshBorderMode() {
        val want = readBorderMode()
        if (want != borderMode) {
            borderMode = want
            ui.value = ui.value.copy(showBorder = want != 0, borderOnly = want == 2)
            if (want == 2) {
                stopAllVideos()
                container?.let { c ->
                    for (i in 0 until MultiVideoGlView.MAX_TARGETS) {
                        c.view(i)?.clearQuad()
                        c.view(i)?.showVideo(false)
                    }
                }
            }
        }
    }

    private fun statusText(): String {
        if (engine.targetCount() == 0) return "目标库为空 · 请先同步云端作品"
        return "扫描中 · 库内 ${engine.targetCount()} 个目标"
    }

    private fun publishStatus() { ui.value = ui.value.copy(status = statusText()) }

    private fun startRenderLoop() {
        if (renderLoop || released || !engine.isAnyPoseValid()) return
        renderLoop = true
        Choreographer.getInstance().postFrameCallback(renderCallback)
    }

    private fun stopRenderLoop() {
        renderLoop = false
    }

    private fun onRenderFrame(frameTimeNs: Long) {
        if (!renderLoop || released) return
        val now = SystemClock.elapsedRealtime()
        val active = ArrayList<Slot>()
        val current = HashMap<Int, FloatArray>()
        for (slot in slots.values) {
            if (now - slot.lastSeen > HOLD_MS) continue
            val view = container?.view(slot.viewIndex) ?: continue
            if (view.width <= 0 || view.height <= 0) continue
            if (!engine.project(slot.idx, now, view.width, view.height, frontCamera, renderQuad)) continue
            if (!isConvexQuad(renderQuad)) continue
            active.add(slot)
            current[slot.idx] = renderQuad.clone()
        }

        // 以「上一帧面积最大且当前仍可见」的目标作为稳定参照。
        val ref = active.maxByOrNull { if (it.lastArea > 1f) it.lastArea else QuadMath.area(current[it.idx]!!) }
        val refH = if (ref != null) {
            val prev = ref.lastQuad
            val cur = current[ref.idx]
            if (prev != null && cur != null) QuadMath.homography(prev, cur) else null
        } else null

        var firstQuad: List<Float>? = null
        for (slot in active) {
            val view = container?.view(slot.viewIndex) ?: continue
            val measured = current[slot.idx] ?: continue
            var accepted = measured
            if (refH != null && slot !== ref) {
                val prev = slot.lastQuad
                if (prev != null) {
                    val predicted = QuadMath.applyQuad(refH, prev)
                    val diag = Math.hypot(
                        (measured[4] - measured[0]).toDouble(),
                        (measured[5] - measured[1]).toDouble()
                    ).toFloat().coerceAtLeast(1f)
                    val err = QuadMath.meanCornerError(measured, predicted)
                    accepted = if (err > diag * 0.10f) {
                        // 大目标平稳、小目标突然偏离：以参照运动预测值兜底。
                        predicted
                    } else {
                        // 正常帧也做一点预测融合，压掉小目标的高频抖动。
                        FloatArray(8) { i -> measured[i] * 0.75f + predicted[i] * 0.25f }
                    }
                }
            }
            slot.lastQuad = accepted.copyOf()
            slot.lastArea = QuadMath.area(accepted)
            if (slot.playing) setVideoQuadPx(slot, accepted)
            if (firstQuad == null) {
                val vw = view.width.toFloat()
                val vh = view.height.toFloat()
                val nq = ArrayList<Float>(8)
                for (i in 0 until 4) {
                    nq.add((accepted[i * 2] / vw).coerceIn(0f, 1f))
                    nq.add((accepted[i * 2 + 1] / vh).coerceIn(0f, 1f))
                }
                firstQuad = nq
            }
        }

        // 短时丢失：用参照目标的帧间运动继续预测，保持视频贴在纸面上，
        // 避免目标数在 2↔3 之间跳时视频突然消失。
        if (refH != null) {
            for (slot in slots.values) {
                if (active.contains(slot)) continue
                if (now - slot.lastSeen > HOLD_MS) continue
                val prev = slot.lastQuad ?: continue
                val predicted = QuadMath.applyQuad(refH, prev)
                slot.lastQuad = predicted
                slot.lastArea = QuadMath.area(predicted)
                if (slot.playing) {
                    val view = container?.view(slot.viewIndex) ?: continue
                    if (view.width <= 0 || view.height <= 0) continue
                    view.showVideo(true)
                    setVideoQuadPx(slot, predicted)
                }
            }
        }

        if (firstQuad != null) ui.value = ui.value.copy(quad = firstQuad)
        if (active.isNotEmpty()) {
            Choreographer.getInstance().postFrameCallback(renderCallback)
        } else {
            renderLoop = false
        }
    }

    private fun setVideoQuadPx(slot: Slot, px: FloatArray) {
        val view = container?.view(slot.viewIndex) ?: return
        val q = px.copyOf()
        val cx = (q[0] + q[2] + q[4] + q[6]) / 4f
        val cy = (q[1] + q[3] + q[5] + q[7]) / 4f
        for (i in 0 until 4) {
            q[i * 2] = cx + (q[i * 2] - cx) * 1.02f
            q[i * 2 + 1] = cy + (q[i * 2 + 1] - cy) * 1.02f
        }
        view.setQuad(q)
        updateVideoGain(slot, view)
    }

    private fun updateVideoGain(slot: Slot, view: VideoGlView) {
        if (!slot.playing) return
        val luma = engine.sceneLuma
        if (luma <= 1f) return
        val target = 118f
        val raw = (luma / target).coerceIn(0.35f, 1f)
        val g = 1f - (1f - raw) / 3f
        val i = slot.viewIndex
        sceneGain[i] += (g - sceneGain[i]) * 0.06f
        view.setBrightness(sceneGain[i])
    }

    private fun isConvexQuad(q: FloatArray): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val x0 = q[i * 2]; val y0 = q[i * 2 + 1]
            val x1 = q[((i + 1) % 4) * 2]; val y1 = q[((i + 1) % 4) * 2 + 1]
            val x2 = q[((i + 2) % 4) * 2]; val y2 = q[((i + 2) % 4) * 2 + 1]
            val cross = (x1 - x0) * (y2 - y1) - (y1 - y0) * (x2 - x1)
            val s = if (cross > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    private fun readBorderMode(): Int {
        if (prefs.contains("border_mode")) return prefs.getInt("border_mode", 0)
        return if (prefs.getBoolean("border_with_video", false)) 1 else 0
    }

    companion object {
        private const val TAG = "PhotonScanMode"
        private const val HOLD_MS = 600L
        private const val VIDEO_HOLD_MS = 10_000L
    }
}
