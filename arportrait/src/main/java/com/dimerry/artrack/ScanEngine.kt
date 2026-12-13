package com.dimerry.artrack

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Photon Camera 侧的扫描引擎：复用 ar-portrait 的 TargetStore / TracearScanner /
 * TracearPose，只接收 Photon Camera 预览管线里的 Y 平面帧，不另开相机。
 *
 * <p>识别、跟踪与 6DoF 位姿全部在 TraceAR 的 Rust 核心里完成（JNI），
 * 这里只做「目标库编译 → 一帧进、一帧结果出 → 位姿投影」的胶水。
 * 旧的 OpenCV / ORB / LK / QuadSmoother / 陀螺仪链路已移除。</p>
 */
class ScanEngine(
    context: Context,
    private val listener: Listener,
    /** 分析帧被消费/丢弃后归还 Y 缓冲，调用方可以复用，避免每帧分配 2 MB。 */
    private val onFrameDone: ((ByteArray) -> Unit)? = null,
) {
    interface Listener {
        fun onReady()
        fun onStatus(text: String)
        fun onResults(results: List<ScanResult>)
    }

    /** 供 UI 消费的一帧结果；位姿细节留在引擎内部，渲染通过 [project] 取四角。 */
    data class ScanResult(
        val storeIdx: Int,
        val status: Int,
        val weak: Boolean,
        val targetAspect: Float,
        val engineReady: Boolean,
        val poseValid: Boolean,
        /** TraceAR 质量（跟踪：存活 patch × NCC；检测：inliers/40）。 */
        val quality: Float = 0f,
        /** 位姿深度（相机坐标系 z，标记宽 = 1）；无位姿时为 0。 */
        val depth: Float = 0f,
        /** 当前焦距估计 f / 帧长边。 */
        val focalRatio: Float = 0f,
        /** 分析帧尺寸（H 四边形所在坐标系）。 */
        val frameW: Int = 0,
        val frameH: Int = 0,
        /** H 直接投影的标记四角（分析帧坐标，TL,TR,BR,BL）。 */
        val hCorners: FloatArray? = null,
    )

    private data class Frame(
        val y: ByteArray,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val tsMs: Long,
    )

    val store: TargetStore = TargetStore.get(context)
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(true)
    private val ready = AtomicBoolean(false)
    private val queue = ArrayBlockingQueue<Frame>(1)
    private val poseLock = Any()
    private val scanner = TracearScanner(store)
    /** 每个目标一份 pose；key = TargetStore 下标。 */
    private val poses = HashMap<Int, TracearPose>()
    private val poseSeen = HashMap<Int, Long>()

    /** 最新分析帧的平均亮度，视频叠加层用它做曝光匹配。 */
    @Volatile var sceneLuma: Float = 0f
        private set

    @Volatile private var buildDone = 0
    @Volatile private var buildTotal = 0
    @Volatile private var buildGen = 0

    private val worker = Thread({ runWorker() }, "photon-scan-engine").apply { isDaemon = true }
    private val builderThread = Thread({ buildLibrary() }, "photon-scan-library").apply { isDaemon = true }

    fun start() {
        worker.start()
        builderThread.start()
    }

    fun offer(y: ByteArray, width: Int, height: Int, rotation: Int, tsMs: Long): Boolean {
        if (!ready.get() || width <= 0 || height <= 0) return false
        queue.poll()?.let { onFrameDone?.invoke(it.y) }
        return queue.offer(Frame(y, width, height, rotation, tsMs))
    }

    fun targetCount(): Int = scanner.markerCount()

    /** 锁定焦距（f / 长边）；<=0 恢复自标定。返回 false 表示 native 下发失败。 */
    fun setFocalRatio(ratio: Float): Boolean = scanner.setFocalRatio(ratio)

    /**
     * ROI 数字变焦自动跟随：每一帧按目标在全帧里的投影四边形重算裁切区域，
     * 检测/跟踪始终在放大后的目标上。markerIndex < 0 时跟随画面里所有已找到
     * 目标（并集，适合多目标扫描）；>= 0 时只跟该引擎下标。
     */
    fun setRoiFollow(enabled: Boolean, markerIndex: Int = -1): Boolean =
        scanner.setRoiFollow(enabled, markerIndex)

    fun roiFollowing(): Boolean = scanner.roiFollowing()

    /** 手动归一化 ROI；会关闭跟随。返回 false 表示参数越界。 */
    fun setRoi(x: Double, y: Double, w: Double, h: Double): Boolean =
        scanner.setRoi(x, y, w, h)

    fun clearRoi() = scanner.clearRoi()

    fun targetName(idx: Int): String = try { store.name(idx) } catch (_: Throwable) { "" }

    fun videoFile(idx: Int): String? = try { store.videoFile(idx) } catch (_: Throwable) { null }

    fun remoteId(idx: Int): String? = try { store.remoteId(idx) } catch (_: Throwable) { null }

    fun isPoseValid(idx: Int): Boolean = synchronized(poseLock) {
        val p = poses[idx] ?: return false
        val seen = poseSeen[idx] ?: 0L
        p.isValid() && SystemClock.elapsedRealtime() - seen < 3_000L
    }

    fun isAnyPoseValid(): Boolean = synchronized(poseLock) {
        val now = SystemClock.elapsedRealtime()
        poses.any { (idx, p) -> p.isValid() && now - (poseSeen[idx] ?: 0L) < 3_000L }
    }

    fun resetPose() {
        synchronized(poseLock) {
            poses.values.forEach { it.reset() }
            poses.clear()
            poseSeen.clear()
        }
    }

    /**
     * 把当前 6DoF 位姿按显示时刻外推，再投影成 View 坐标四角（TL,TR,BR,BL）。
     * 每个 vsync 只调用一次，和 ar-portrait 的 `poseAt` 语义一致。
     */
    fun project(idx: Int, nowMs: Long, viewW: Int, viewH: Int, mirror: Boolean, out: FloatArray): Boolean {
        if (out.size < 8) return false
        synchronized(poseLock) {
            val pose = poses[idx] ?: return false
            if (!pose.isValid()) return false
            val fw = pose.frameW()
            val fh = pose.frameH()
            if (fw <= 0 || fh <= 0 || viewW <= 0 || viewH <= 0) return false
            val scale = maxOf(viewW.toFloat() / fw, viewH.toFloat() / fh)
            val dx = (viewW - fw * scale) / 2f
            val dy = (viewH - fh * scale) / 2f
            return pose.project(nowMs, scale, dx, dy, mirror, out)
        }
    }

    fun release() {
        running.set(false)
        buildGen++
        worker.interrupt()
        builderThread.interrupt()
        queue.clear()
        try {
            worker.join(2000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        synchronized(poseLock) {
            poses.values.forEach { it.reset() }
            poses.clear()
            poseSeen.clear()
        }
        if (worker.isAlive) {
            // 分析线程还卡在 native 里时不要销毁句柄，宁可泄漏到进程结束也不要 use-after-free。
            Log.w(TAG, "worker still alive; skip tracear release")
        } else {
            scanner.release()
        }
    }

    private fun runWorker() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        var frameCount = 0
        while (running.get()) {
            val frame = try {
                queue.take()
            } catch (_: InterruptedException) {
                break
            }
            if (!ready.get()) continue
            try {
                scanner.ensureBuilt()
                if (scanner.isBuilding() && frameCount % 15 == 0) {
                    buildDone = scanner.buildDone()
                    buildTotal = scanner.buildTotal()
                    listener.onStatus("目标加载 $buildDone/$buildTotal")
                }
                process(frame)
                frameCount++
            } catch (t: Throwable) {
                Log.w(TAG, "scan frame failed", t)
            } finally {
                onFrameDone?.invoke(frame.y)
            }
        }
    }

    private fun process(frame: Frame) {
        var sum = 0L
        var count = 0
        val lumaStep = maxOf(1, frame.y.size / 4096)
        var li = 0
        while (li < frame.y.size) {
            sum += (frame.y[li].toInt() and 0xFF)
            count++
            li += lumaStep
        }
        if (count > 0) sceneLuma = sum.toFloat() / count

        // 交付时刻取分析帧开始处理时刻，与 ar-portrait 的 msg.timestamp 语义一致；
        // TracearPose 以它为时间节点做速度 EMA 与渲染期外推。
        val poseMs = SystemClock.elapsedRealtime()
        val results = scanner.scanY(frame.y, frame.width, frame.height, frame.rotation, frame.tsMs)
        if (results.isEmpty()) {
            listener.onResults(emptyList())
            return
        }
        val now = SystemClock.elapsedRealtime()
        val current = ArrayList<ScanResult>(results.size)
        synchronized(poseLock) {
            for (sr in results) {
                if (!sr.engineReady || sr.storeIdx < 0) continue
                sr.poseMs = poseMs
                if (sr.poseValid) {
                    val p = poses.getOrPut(sr.storeIdx) { TracearPose() }
                    p.update(sr)
                    poseSeen[sr.storeIdx] = now
                }
                current.add(
                    ScanResult(
                        storeIdx = sr.storeIdx,
                        status = sr.status,
                        weak = sr.quality < WEAK_QUALITY,
                        targetAspect = sr.targetAspect,
                        engineReady = sr.engineReady,
                        poseValid = sr.poseValid,
                        quality = sr.quality,
                        depth = if (sr.poseValid) sr.poseT[2].toFloat() else 0f,
                        focalRatio = sr.focalRatio.toFloat(),
                        frameW = sr.frameW,
                        frameH = sr.frameH,
                        hCorners = sr.result.corners.copyOf(),
                    ),
                )
            }
            val stale = poseSeen.entries.filter { now - it.value > 3_000L }.map { it.key }
            for (idx in stale) { poseSeen.remove(idx); poses.remove(idx)?.reset() }
        }
        listener.onResults(current)
    }

    private fun buildLibrary() {
        if (!TracearScanner.available()) {
            listener.onStatus("TraceAR native 未加载")
            return
        }
        val gen = ++buildGen
        try {
            // 云端已登录时先补齐本地目标库；离线/未登录就直接用本地已有目标。
            try {
                val cloud = Backend(appContext)
                if (cloud.loggedIn()) {
                    listener.onStatus("同步云端目标库…")
                    // 退出扫描/重建目标库时立刻取消这次同步，避免旧线程在后台继续下载、
                    // 和下一次同步并行把同一张照片重复入库。
                    val cancel = TargetSync.Cancel { !running.get() || gen != buildGen }
                    TargetSync.sync(
                        appContext,
                        cloud,
                        store,
                        TargetSync.albumDir(appContext),
                        { done, total -> listener.onStatus("同步目标 $done/$total") },
                        cancel,
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "target cloud sync failed", t)
            }
            if (!running.get() || gen != buildGen) return
            store.reload()
            scanner.setHotOrder(ScanHistory.recent(appContext))
            scanner.invalidate()
            scanner.ensureBuilt()
            var lastStatus = ""
            while (running.get() && gen == buildGen) {
                if (scanner.isReady()) {
                    buildDone = scanner.buildDone()
                    buildTotal = scanner.buildTotal()
                    ready.set(true)
                    listener.onReady()
                    return
                }
                if (scanner.isBuilding()) {
                    buildDone = scanner.buildDone()
                    buildTotal = scanner.buildTotal()
                    val text = "目标加载 $buildDone/$buildTotal"
                    if (text != lastStatus) {
                        lastStatus = text
                        listener.onStatus(text)
                    }
                } else {
                    // 编译已结束但没有可用标记（空库/目标图全部解码失败）：
                    // 停在稳定态，等目标库版本变化再重建，避免原地反复重试。
                    buildDone = scanner.buildDone()
                    buildTotal = scanner.buildTotal()
                    ready.set(true)
                    listener.onReady()
                    return
                }
                Thread.sleep(100)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            Log.e(TAG, "scan engine init failed", t)
            listener.onStatus("扫描引擎初始化失败")
        }
    }

    companion object {
        private const val TAG = "PhotonScan"
        /** TraceAR 的 quality（n_good/n_total 的滤波值）低于此值点亮弱信号红点。 */
        private const val WEAK_QUALITY = 0.35f
    }
}