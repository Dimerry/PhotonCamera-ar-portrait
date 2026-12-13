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
import com.dimerry.artrack.ScanHistory
import com.dimerry.artrack.Trace
import com.dimerry.artrack.VideoGlView
import com.dimerry.artrack.VideoOverlay
import com.hinnka.mycamera.camera.CameraInfo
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
 * TraceAR 多目标扫描：5 路目标同时播放，第 6 个视图固定留作干净换乘位。
 *
 * <p>每个在场目标占一个 VideoGlView / VideoOverlay。目标丢失超过 260ms 后，
 * 若第 6 个目标已经连续命中 2 帧，就把最久未命中的旧目标连视图一起退休：
 * 新目标在干净换乘位上起播，旧视图摘除并在后台重建，永远不会把旧 SurfaceTexture
 * 和旧解码队列交给新目标。</p>
 */
class ScanModeController(
    private val context: Context,
    private val channel: PreviewYuvFrameChannel,
    private val state: () -> CameraState,
    private val ui: MutableStateFlow<ScanUiState>,
    /** 扫描目标 3A：中心 x/y、尺寸、分析帧宽高比（均归一化）。 */
    private val onScanTarget: ((Float, Float, Float, Float) -> Unit)? = null,
    /** 目标丢失 / 退出扫描：恢复相机默认 AF/AE。 */
    private val onScanTargetLost: (() -> Unit)? = null,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val resultPending = AtomicBoolean(false)

    /** 分析帧 Y 缓冲池：相机线程取、扫描线程归还，最多保留 2 个，避免每帧分配 2 MB。 */
    private val yPool = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()

    private fun takeY(size: Int): ByteArray {
        while (true) {
            val b = yPool.poll() ?: return ByteArray(size)
            if (b.size == size) return b
        }
    }

    private fun recycleY(buf: ByteArray) {
        if (yPool.size < 2) yPool.offer(buf)
    }

    private val engine = ScanEngine(context.applicationContext, object : ScanEngine.Listener {
        override fun onReady() { if (!released) { syncFocalPin(force = true); publishStatus() } }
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
    }, ::recycleY)

    private val backend = Backend(context.applicationContext)
    private var container: MultiVideoGlView? = null
    private val overlays = arrayOfNulls<VideoOverlay>(MultiVideoGlView.MAX_TARGETS)
    private val slots = LinkedHashMap<Int, Slot>()
    /** 已命中但还没有视图可给的新目标；视图全满时先在这里累计命中。 */
    private val pending = LinkedHashMap<Int, Pending>()
    /** 被换乘位收回的目标：保存播放位置，再命中时从这里续播。 */
    private val resumePositions = LinkedHashMap<Int, Resum>()
    /** 正在退休/重建的物理视图，不可分配给任何目标。 */
    private val viewRetiring = BooleanArray(MultiVideoGlView.MAX_TARGETS)
    private val videoSeq = AtomicInteger()
    @Volatile private var frontCamera = false
    @Volatile private var released = false
    @Volatile private var paused = false
    @Volatile private var lastRotation = -1
    private var targetAspect = 0f

    private val prefs = context.getSharedPreferences("artrack", Context.MODE_PRIVATE)
    @Volatile private var borderMode = readBorderMode()
    /** 已下发给引擎的 ROI 跟随状态，避免每帧重复下发。 */
    private var roiFollowApplied = false
    /** 扫描目标 3A 的节流与平滑状态。 */
    private var meterAt = 0L
    private var meterTarget: FloatArray? = null
    private var renderLoop = false
    private val renderQuad = FloatArray(8)
    private val sceneGain = FloatArray(MultiVideoGlView.MAX_TARGETS) { 1f }

    private val renderCallback = Choreographer.FrameCallback { onRenderFrame(it) }

    /** 本次扫描已写过热列表的目标：每目标只写一次，避免每帧写偏好。 */
    private val touchedTargets = HashSet<Int>()
    /** 调试：最近一次焦距 / 参照目标，用于发现跳变。 */
    private var lastFocalRatio = 0f
    private var lastRefIdx = -1
    private var lastRefLogAt = 0L
    private val jumpLogAt = LongArray(MultiVideoGlView.MAX_TARGETS)
    /** 最近一次成功下发的焦距键（cameraId × zoom × fMm × 有效传感器长边）。 */
    private val focalLock = Any()
    private var focalKey: String? = null
    private var focalPin = 0f
    /** 最近一帧分析帧的宽高比；未知时为 0。 */
    private var frameAspect = 0f

    private class Slot(val idx: Int, val viewIndex: Int) {
        var lastSeen = 0L
        var candidate = 0
        var aspect = 0f
        var playing = false
        var lookupPending = false
        var lookupSeq = 0
        var lastQuad: FloatArray? = null
        var lastArea = 0f
        /** 最近一帧 core 返回的状态：1 = Detected，2 = Tracked。 */
        var status = 0
        /** 最近一帧的质量 / 深度 / 焦距，调试跳变时一并记录。 */
        var quality = 0f
        var depth = 0f
        var focal = 0f
        /** H 直接投影所需的分析帧尺寸与四角（帧坐标）。 */
        var frameW = 0
        var frameH = 0
        var hCorners: FloatArray? = null
    }

    private class Pending(var hits: Int, var lastSeen: Long, var aspect: Float, var status: Int)

    private class Resum(val positionUs: Long, val savedAt: Long)

    fun start() {
        refreshBorderMode()
        refreshRoiFollow()
        syncFocalPin(force = true)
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
        val oldOverlays = overlays.copyOf()
        val oldContainer = container
        overlays.fill(null)
        slots.clear()
        pending.clear()
        resumePositions.clear()
        viewRetiring.fill(false)
        container = view
        if (oldOverlays.any { it != null } || oldContainer != null) {
            // 停解码、退出 GL 线程都是阻塞操作，放到后台，避免切扫描时卡主线程。
            Thread({
                oldOverlays.forEach { it?.shutdown() }
                if (oldContainer != null) {
                    for (i in 0 until MultiVideoGlView.MAX_TARGETS) oldContainer.view(i)?.shutdown()
                }
            }, "photon-scan-retire").apply { isDaemon = true }.start()
        }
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
        paused = true
        stopRenderLoop()
        // 先收 UI 状态，再在后台真正停止解码（stop() 会 join 解码线程，不能在主线程做）。
        for (slot in slots.values) {
            slot.lastQuad = null
            slot.lastArea = 0f
            slot.playing = false
            slot.lookupPending = false
            slot.lookupSeq++
            container?.view(slot.viewIndex)?.clearQuad()
            container?.view(slot.viewIndex)?.showVideo(false)
        }
        for (i in overlays.indices) if (overlays[i] != null) stopVideoAsync(i)
    }

    fun resume() {
        paused = false
        refreshBorderMode()
        refreshRoiFollow()
        container?.let { c ->
            // 只为当前有目标的视图建引擎；6 个全建 EGL 上下文在手机上开销明显。
            for (slot in slots.values) {
                c.view(slot.viewIndex)?.setDirectMode(false)
            }
        }
    }

    fun release() {
        released = true
        onScanTargetLost?.invoke()
        stopRenderLoop()
        channel.setScanTap(null)
        val oldOverlays = overlays.copyOf()
        overlays.fill(null)
        val oldContainer = container
        container = null
        slots.clear()
        pending.clear()
        resumePositions.clear()
        viewRetiring.fill(false)
        ui.value = ScanUiState(status = "")
        // engine.release() 会 join 分析线程，overlay/GL 的 shutdown 也会 join；
        // 全部放到后台，退出扫描时不阻塞主线程。
        Thread({
            engine.release()
            oldOverlays.forEach { it?.shutdown() }
            if (oldContainer != null) {
                for (i in 0 until MultiVideoGlView.MAX_TARGETS) oldContainer.view(i)?.shutdown()
            }
        }, "photon-scan-release").apply { isDaemon = true }.start()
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
            val y = takeY(width * height)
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
                    pending.clear()
                    resumePositions.clear()
                    ui.value = ui.value.copy(quad = emptyList(), weakSignal = false)
                }
            } else {
                lastRotation = rotation
            }
            val ts = if (frame.timestampNs > 0) frame.timestampNs / 1_000_000L
            else SystemClock.elapsedRealtime()
            if (!engine.offer(y, width, height, rotation, ts)) recycleY(y)
        } catch (t: Throwable) {
            Log.w(TAG, "scan frame copy failed", t)
        } finally {
            frame.close()
        }
    }

    /** 找一个干净、未被绑定、也未被退休的物理视图。 */
    private fun cleanViewIndex(): Int? {
        val c = container ?: return null
        for (i in 0 until MultiVideoGlView.MAX_TARGETS) {
            if (viewRetiring[i]) continue
            if (c.view(i) == null) continue
            if (slots.values.none { it.viewIndex == i }) return i
        }
        return null
    }

    /** 只在已过 260ms 保持窗口的槽位里选；优先已经停播的目标。 */
    private fun pickVictim(now: Long): Slot? {
        val stale = slots.values.filter { now - it.lastSeen > HOLD_MS }
        if (stale.isEmpty()) return null
        val stopped = stale.filter { !it.playing }
        return (if (stopped.isNotEmpty()) stopped else stale).minByOrNull { it.lastSeen }
    }

    /**
     * 把一个旧目标从视图上退休：先隐藏并摘除视图，再异步停解码、重建一个全新
     * VideoGlView。当前可用的是别的干净备用位，新目标不会拿到这个 viewIndex，
     * 直到重建完成且 [viewRetiring] 清零。
     */
    private fun detachSlot(slot: Slot, now: Long) {
        val idx = slot.idx
        val vi = slot.viewIndex
        val oldOverlay = overlays[vi]
        val pos = oldOverlay?.playheadUs() ?: 0L
        if (pos > 0L) resumePositions[idx] = Resum(pos, now)
        slots.remove(idx)
        slot.lastQuad = null
        slot.lastArea = 0f
        slot.playing = false
        slot.lookupPending = false
        slot.lookupSeq++
        overlays[vi] = null
        viewRetiring[vi] = true
        sceneGain[vi] = 1f
        container?.view(vi)?.showVideo(false)
        val oldView = container?.detachView(vi)
        val rebuild = Runnable {
            Thread({
                oldOverlay?.shutdown()
                oldView?.shutdown()
                mainHandler.post {
                    if (released) return@post
                    val c = container ?: return@post
                    if (c !== container) return@post
                    if (c.view(vi) == null) c.attachFreshView(vi)
                    viewRetiring[vi] = false
                    pumpPending(SystemClock.elapsedRealtime())
                }
            }, "photon-view-retire").apply { isDaemon = true }.start()
        }
        if (oldOverlay != null) oldOverlay.stopThen(rebuild) else rebuild.run()
    }

    /** 从 pending 里给一个目标发干净视图；没有干净视图就保留 pending。 */
    private fun allocatePending(storeIdx: Int, p: Pending, now: Long): Boolean {
        val viewIndex = cleanViewIndex() ?: return false
        val slot = Slot(storeIdx, viewIndex)
        slot.lastSeen = p.lastSeen
        slot.aspect = p.aspect
        slot.candidate = p.hits
        slot.status = p.status
        slots[storeIdx] = slot
        pending.remove(storeIdx)
        if (slot.candidate >= 2 && slot.status == 2 && !ui.value.borderOnly) {
            startVideoIfNeeded(slot)
        }
        return true
    }

    /**
     * 把 pending 目标送上视图：
     * - 槽位未满且有空闲视图：直接发；
     * - 已满 5 路：必须等 pending 连续命中 2 帧，选一个超过 260ms 未命中的旧槽位退休，
     *   新目标立刻用干净备用位起播，旧目标的 viewIndex 进入后台重建。
     */
    private fun pumpPending(now: Long) {
        while (!released) {
            val canAdd = slots.size < MultiVideoGlView.MAX_LIVE && cleanViewIndex() != null
            val toStart = pending.entries
                .filter { now - it.value.lastSeen <= HOLD_MS && (canAdd || it.value.hits >= 2) }
                .maxByOrNull { it.value.lastSeen }
                ?: return
            if (canAdd) {
                if (allocatePending(toStart.key, toStart.value, now)) continue
                return
            }
            if (cleanViewIndex() == null) return
            val victim = pickVictim(now) ?: return
            detachSlot(victim, now)
            if (!allocatePending(toStart.key, toStart.value, now)) return
        }
    }

    private fun handleResults(results: List<ScanEngine.ScanResult>) {
        if (released) return
        val first = results.firstOrNull()
        syncFocalPin(frameW = first?.frameW ?: 0, frameH = first?.frameH ?: 0)
        refreshBorderMode()
        refreshRoiFollow()
        updateScanMetering(results)
        val now = SystemClock.elapsedRealtime()
        val valid = results.filter { it.engineReady && it.storeIdx >= 0 && it.poseValid }
        val seen = HashSet<Int>()
        valid.forEach { seen.add(it.storeIdx) }
        // 先把本帧命中的已有槽位记成最新，再给新目标腾位；否则同一帧里先处理的
        // 新目标会把后面才处理、但本帧其实还有结果的旧目标槽位抢走。
        valid.forEach { r -> slots[r.storeIdx]?.lastSeen = now }
        for (r in valid) {
            // 热列表：每目标每次扫描只记一次，建库时常用的照片会排在前面。
            if (touchedTargets.add(r.storeIdx)) {
                val rid = engine.remoteId(r.storeIdx)
                if (rid != null && rid.isNotEmpty()) ScanHistory.touch(context, rid)
            }
            // 焦距是全局估计、按里程碑步进；它是“瞬间缩放”的头号嫌疑，变化就打一行。
            if (r.focalRatio > 0f) {
                if (lastFocalRatio > 0f &&
                    kotlin.math.abs(r.focalRatio - lastFocalRatio) > lastFocalRatio * 0.002f
                ) {
                    Trace.log(
                        "ScanFocal",
                        "f=${fmt(lastFocalRatio)}->${fmt(r.focalRatio)} idx=${r.storeIdx} st=${r.status}",
                    )
                }
                lastFocalRatio = r.focalRatio
            }
            val slot = slots[r.storeIdx]
            if (slot != null) {
                slot.lastSeen = now
                slot.aspect = r.targetAspect
                slot.status = r.status
                slot.quality = r.quality
                slot.depth = r.depth
                slot.focal = r.focalRatio
                slot.frameW = r.frameW
                slot.frameH = r.frameH
                slot.hCorners = r.hCorners
                slot.candidate++
                if (!ui.value.borderOnly) {
                    if (slot.playing) {
                        // 目标短暂移出画面后回来：解码器还在，直接恢复显示，原位置续播。
                        val v = container?.view(slot.viewIndex)
                        v?.showVideo(true)
                        v?.ensureEngine()
                    } else if (slot.candidate >= 2 && r.status == 2) {
                        // 视频四边形只由 Tracked 位姿起播；Detected 只负责建槽。
                        startVideoIfNeeded(slot)
                    }
                }
                continue
            }
            val p = pending.getOrPut(r.storeIdx) { Pending(0, now, r.targetAspect, r.status) }
            p.hits++
            p.lastSeen = now
            p.aspect = r.targetAspect
            p.status = r.status
            if (slots.size < MultiVideoGlView.MAX_LIVE && cleanViewIndex() != null) {
                allocatePending(r.storeIdx, p, now)
            }
        }
        // 没出现在本帧的目标：先隐藏/静音；超过视频保持窗口停解码但保留槽位，
        // 回来时仍可从保存位置续播；只有容量不足时才把整槽退休并重建视图。
        slots.values.forEach { slot ->
            if (!seen.contains(slot.idx) && now - slot.lastSeen > HOLD_MS) {
                slot.lastQuad = null
                if (now - slot.lastSeen > VIDEO_HOLD_MS) {
                    if (slot.playing) {
                        val pos = overlays[slot.viewIndex]?.playheadUs() ?: 0L
                        if (pos > 0L) resumePositions[slot.idx] = Resum(pos, now)
                        stopSlotVideo(slot)
                    }
                } else {
                    container?.view(slot.viewIndex)?.showVideo(false)
                    overlays[slot.viewIndex]?.setMuted(true)
                }
            }
        }
        val deadPending = pending.filter { now - it.value.lastSeen > HOLD_MS }.keys
        for (idx in deadPending) pending.remove(idx)
        val oldResume = resumePositions.filter { now - it.value.savedAt > RESUME_HOLD_MS }.keys
        for (idx in oldResume) resumePositions.remove(idx)
        pumpPending(now)
        updateAudio()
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

    private fun ensureOverlay(idx: Int): VideoOverlay? {
        overlays[idx]?.let { return it }
        val view = container?.view(idx) ?: return null
        return VideoOverlay().also { it.attach(view); overlays[idx] = it }
    }

    /**
     * 同一时刻最多只让一路视频出声：正好一个目标在播时开它的声音，
     * 多路同时播放时全部静音，避免 5 段视频的声音叠在一起。
     */
    private var audioOwner = -1

    /** 正在后台停止的视图：停止完成前不能给这个视图起新的播放（stop 会杀掉新播放）。 */
    private val stoppingViews = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    private fun stopVideoAsync(viewIndex: Int) {
        val ov = overlays[viewIndex] ?: return
        if (stoppingViews.putIfAbsent(viewIndex, true) != null) return
        Thread({
            try {
                ov.stop()
            } finally {
                stoppingViews.remove(viewIndex)
            }
        }, "photon-video-stop").apply { isDaemon = true }.start()
    }

    private fun updateAudio() {
        val playing = slots.values.filter { it.playing }
        val want = if (playing.size == 1) playing[0].viewIndex else -1
        if (want == audioOwner) return
        audioOwner = want
        for (i in overlays.indices) overlays[i]?.setMuted(i != want)
    }

    private fun startVideoIfNeeded(slot: Slot) {
        if (paused || stoppingViews.containsKey(slot.viewIndex) || ui.value.borderOnly
            || slot.playing || slot.lookupPending || slot.status != 2) return
        val idx = slot.idx
        val startUs = resumePositions[idx]?.positionUs ?: 0L
        val videoFile = engine.videoFile(idx)
        if (videoFile != null) {
            val f = File(videoFile)
            if (f.exists() && f.length() > 0) {
                playFile(slot, f, startUs)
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
                playStream(slot, backend.absolute("/f/$vn"), cache, startUs)
            }
        }, "photon-scan-video").start()
    }

    private fun playFile(slot: Slot, file: File, startUs: Long) {
        val view = container?.view(slot.viewIndex) ?: return
        val overlay = ensureOverlay(slot.viewIndex) ?: return
        resumePositions.remove(slot.idx)
        slot.playing = true
        view.setTargetAspect(slot.aspect)
        view.showVideo(false)
        view.ensureEngine()
        view.reset()
        overlay.play(context, VideoOverlay.Source.ofFile(file), { msg ->
            Log.w(TAG, "video play failed: $msg")
        }, null, startUs)
        view.showVideo(true)
    }

    private fun playStream(slot: Slot, url: String, cache: File, startUs: Long) {
        val view = container?.view(slot.viewIndex) ?: return
        val overlay = ensureOverlay(slot.viewIndex) ?: return
        resumePositions.remove(slot.idx)
        slot.playing = true
        view.setTargetAspect(slot.aspect)
        view.showVideo(false)
        view.ensureEngine()
        view.reset()
        overlay.play(context, VideoOverlay.Source.streaming(url, backend.cookieHeader(), cache), { msg ->
            Log.w(TAG, "video stream failed: $msg")
        }, null, startUs)
        view.showVideo(true)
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

    /**
     * 扫描模式 3A：把 AF/AE 区域指向质量最高的已跟踪目标。
     * 300ms 节流 + EMA 平滑 + 滞回，避免对焦/曝光抽动。
     */
    private fun updateScanMetering(results: List<ScanEngine.ScanResult>) {
        // 检测（st=1）阶段也把 3A 指过去：远距离目标常常先只检测到，
        // 曝光/对焦跟不上就永远进不了跟踪（st=2）。
        val tracked = results
            .filter {
                it.status >= 1 && it.quality >= 0.3f &&
                    it.frameW > 0 && it.frameH > 0 && it.hCorners != null
            }
            .maxWithOrNull(compareBy({ it.status }, { it.quality }))
        val now = SystemClock.elapsedRealtime()
        if (tracked == null) {
            if (meterTarget != null && now - meterAt > 500L) {
                meterTarget = null
                meterAt = now
                onScanTargetLost?.invoke()
                Trace.log("Scan3A", "target lost; restore metering")
            }
            return
        }
        if (now - meterAt < 300L) return
        val corners = tracked.hCorners!!
        var minX = corners[0]
        var maxX = corners[0]
        var minY = corners[1]
        var maxY = corners[1]
        for (i in 1 until 4) {
            val x = corners[i * 2]
            val y = corners[i * 2 + 1]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val fw = tracked.frameW.toFloat()
        val fh = tracked.frameH.toFloat()
        val cx = ((minX + maxX) * 0.5f / fw).coerceIn(0f, 1f)
        val cy = ((minY + maxY) * 0.5f / fh).coerceIn(0f, 1f)
        val size = (maxOf(maxX - minX, maxY - minY) / maxOf(fw, fh)).coerceIn(0.02f, 1f)
        val prev = meterTarget
        val sx = prev?.let { it[0] + 0.5f * (cx - it[0]) } ?: cx
        val sy = prev?.let { it[1] + 0.5f * (cy - it[1]) } ?: cy
        val ss = prev?.let { it[2] + 0.5f * (size - it[2]) } ?: size
        if (prev != null &&
            abs(sx - prev[0]) < 0.01f &&
            abs(sy - prev[1]) < 0.01f &&
            abs(ss - prev[2]) < 0.02f
        ) return
        meterAt = now
        meterTarget = floatArrayOf(sx, sy, ss)
        onScanTarget?.invoke(sx, sy, ss, fw / fh)
        Trace.log(
            "Scan3A",
            String.format(java.util.Locale.US, "target cx=%.3f cy=%.3f size=%.3f", sx, sy, ss),
        )
    }

    /** 远距离目标放大（ROI 自动跟随）；设置页改动后下一帧生效。 */
    private fun refreshRoiFollow() {
        val on = prefs.getBoolean("roi_follow", false)
        if (on == roiFollowApplied) return
        roiFollowApplied = on
        engine.setRoiFollow(on, -1)
        Trace.log("ScanMode", "roi follow = $on")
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
        val refIdx = ref?.idx ?: -1
        if (refIdx != lastRefIdx && now - lastRefLogAt > 300L) {
            lastRefLogAt = now
            Trace.log("ScanRef", "ref=${lastRefIdx}->${refIdx} active=${active.size}")
            lastRefIdx = refIdx
        }

        var firstQuad: List<Float>? = null
        for (slot in active) {
            val view = container?.view(slot.viewIndex) ?: continue
            val measured = current[slot.idx] ?: continue
            var accepted = measured
            var predicted: FloatArray? = null
            if (refH != null && slot !== ref) {
                val prev = slot.lastQuad
                if (prev != null) {
                    predicted = QuadMath.applyQuad(refH, prev)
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
            logQuadJump(slot, measured, predicted, accepted, now, view.width, view.height)
            slot.lastQuad = accepted.copyOf()
            slot.lastArea = QuadMath.area(accepted)
            // 视频四边形只跟 Tracked 位姿走；Detected 帧只用于建槽和画追踪框。
            if (slot.playing && slot.status == 2) setVideoQuadPx(slot, accepted)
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
                    if (slot.status == 2) setVideoQuadPx(slot, predicted)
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

    /**
     * 调试：四边形单帧跳变超过对角线 5% 时，把关键状态写进 Trace。
     * Trace 只有 96KB 滚动空间，所以只在异常时记录，并做每槽 800ms 冷却。
     */
    private fun logQuadJump(
        slot: Slot,
        measured: FloatArray,
        predicted: FloatArray?,
        accepted: FloatArray,
        now: Long,
        viewW: Int,
        viewH: Int,
    ) {
        val prev = slot.lastQuad ?: return
        if (now - jumpLogAt[slot.viewIndex] < 800L) return
        val diag = Math.hypot(
            (measured[4] - measured[0]).toDouble(),
            (measured[5] - measured[1]).toDouble(),
        ).toFloat().coerceAtLeast(1f)
        val err = QuadMath.meanCornerError(accepted, prev)
        if (err <= diag * 0.05f) return
        jumpLogAt[slot.viewIndex] = now
        // H 直接投影 vs pose 投影：两者一致说明 H 本身在跳；
        // H 稳而 pose 跳，说明问题在位姿分解/滤波/外推。
        val hq = hQuadToView(slot, viewW, viewH)
        val hScale = if (hq != null) {
            Math.sqrt(
                (QuadMath.area(hq) / QuadMath.area(measured).coerceAtLeast(1f)).toDouble()
            ).toFloat()
        } else 0f
        val hErr = if (hq != null) QuadMath.meanCornerError(hq, measured) else 0f
        Trace.log(
            "ScanJump",
            "idx=${slot.idx} vi=${slot.viewIndex} st=${slot.status} q=${fmt(slot.quality)}" +
                " z=${fmt(slot.depth)} f=${fmt(slot.focal)} err=${fmt(err)} diag=${fmt(diag)}" +
                " hScale=${fmt(hScale)} hErr=${fmt(hErr)}" +
                " pred=${predicted?.let(::quadText) ?: "-"}" +
                " meas=${quadText(measured)} prev=${quadText(prev)} acc=${quadText(accepted)}" +
                " hq=${hq?.let(::quadText) ?: "-"}",
        )
    }

    /**
     * 把 H 直接投影的四角从分析帧坐标换到 View 坐标，和 engine.project
     * 使用同一套 cover 变换（含前置摄像头镜像），便于与 pose 四边形对比。
     */
    private fun hQuadToView(slot: Slot, viewW: Int, viewH: Int): FloatArray? {
        val src = slot.hCorners ?: return null
        val fw = slot.frameW
        val fh = slot.frameH
        if (fw <= 0 || fh <= 0 || viewW <= 0 || viewH <= 0) return null
        val scale = maxOf(viewW.toFloat() / fw, viewH.toFloat() / fh)
        val dx = (viewW - fw * scale) / 2f
        val dy = (viewH - fh * scale) / 2f
        val out = FloatArray(8)
        for (i in 0 until 4) {
            var u = src[i * 2]
            val v = src[i * 2 + 1]
            if (frontCamera) u = fw - u
            out[i * 2] = u * scale + dx
            out[i * 2 + 1] = v * scale + dy
        }
        return out
    }

    /**
     * 用当前镜头的物理焦距 × 当前 zoom 锁定焦距（f / 长边）。
     *
     * `zoomRatio` 是直接下发给当前打开相机的 CONTROL_ZOOM_RATIO，已相对当前
     * 镜头；`intrinsicZoomRatio` 只是相对主摄的显示倍率，不能再乘一次。
     * 只有相机、内参或 zoom 变化时才重新下发；拿不到内参时显式解锁，
     * 避免切到没有物理尺寸的镜头后还沿用上一颗镜头的焦距。
     */
    private fun syncFocalPin(force: Boolean = false, frameW: Int = 0, frameH: Int = 0) {
        synchronized(focalLock) {
            if (frameW > 0 && frameH > 0) {
                frameAspect = maxOf(frameW, frameH).toFloat() / minOf(frameW, frameH).toFloat()
            }
            val st = state()
            val cam = st.getCurrentCameraInfo()
            val zoom = st.zoomRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
            val fMm = cam?.focalLength ?: 0f
            val sensorLong = effectiveSensorLong(cam)
            if (!fMm.isFinite() || fMm <= 0f || !sensorLong.isFinite() || sensorLong <= 0f) {
                if (focalPin != 0f && engine.setFocalRatio(0f)) {
                    focalPin = 0f
                    Trace.log("ScanFocalPin", "no hardware intrinsics; unlock estimator")
                }
                focalKey = null
                return
            }
            val key = String.format(
                java.util.Locale.US,
                "%s:%.4f:%.4f:%.4f",
                cam?.cameraId ?: "?",
                zoom,
                fMm,
                sensorLong,
            )
            if (!force && key == focalKey) return
            val pin = fMm * zoom / sensorLong
            if (engine.setFocalRatio(pin)) {
                focalKey = key
                focalPin = pin
                Trace.log(
                    "ScanFocalPin",
                    "f=${fmt(pin)} zoom=${fmt(zoom)} fMm=${fmt(fMm)} sensor=${fmt(sensorLong)} " +
                        "aspect=${fmt(frameAspect)} cam=${cam?.cameraId}",
                )
            } else {
                focalKey = null
            }
        }
    }

    /**
     * 实际画面用到的传感器长边（mm）。传感器物理尺寸是完整像素阵列；
     * 分析帧若裁成不同宽高比，长边会被裁短，焦距比也要跟着用有效长边。
     */
    private fun effectiveSensorLong(cam: CameraInfo?): Float {
        val pw = cam?.sensorPhysicalWidth ?: 0f
        val ph = cam?.sensorPhysicalHeight ?: 0f
        if (pw <= 0f || ph <= 0f) return 0f
        val sensorLong = maxOf(pw, ph)
        val sensorShort = minOf(pw, ph)
        val aa = cam?.activeArraySize
        val sensorAspect = if (aa != null && aa.width() > 0 && aa.height() > 0) {
            maxOf(aa.width(), aa.height()).toFloat() / minOf(aa.width(), aa.height()).toFloat()
        } else {
            sensorLong / sensorShort
        }
        val aspect = if (frameAspect > 0f) frameAspect else sensorAspect
        return if (aspect >= sensorAspect) sensorLong else sensorShort * aspect
    }

    private fun quadText(q: FloatArray): String =
        (0 until 8).joinToString(",") { Math.round(q[it]).toString() }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.2f", v)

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
        private const val HOLD_MS = 260L
        private const val VIDEO_HOLD_MS = 10_000L
        /** 被收回目标的续播位置记忆时长。 */
        private const val RESUME_HOLD_MS = 60_000L
    }
}
