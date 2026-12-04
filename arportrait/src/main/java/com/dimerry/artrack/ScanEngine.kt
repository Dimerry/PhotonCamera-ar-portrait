package com.dimerry.artrack

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Photon Camera 侧的扫描引擎：复用 ar-portrait 的 TargetStore / FeatureMatcher / TrackerEngine，
 * 只接收 Photon Camera 预览管线里的 Y 平面帧，不另开相机。
 */
class ScanEngine(
    context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onReady()
        fun onStatus(text: String)
        fun onResult(result: FeatureMatcher.ScanResult?, matcherReady: Boolean)
    }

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
    private val engineLock = Any()
    private val preferred = AtomicInteger(-1)

    /** 最新分析帧的平均亮度，视频叠加层用它做曝光匹配。 */
    @Volatile var sceneLuma: Float = 0f
        private set

    @Volatile private var matcher: FeatureMatcher? = null
    @Volatile private var engine: TrackerEngine? = null
    @Volatile private var matcherLoading = true
    @Volatile private var matcherLoadDone = 0
    @Volatile private var matcherLoadTotal = 0
    @Volatile private var matcherGen = 0

    private val worker = Thread({ runWorker() }, "photon-scan-engine").apply { isDaemon = true }
    private val builderThread = Thread({ buildLibrary() }, "photon-scan-library").apply { isDaemon = true }

    fun start() {
        worker.start()
        builderThread.start()
    }

    fun offer(y: ByteArray, width: Int, height: Int, rotation: Int, tsMs: Long) {
        if (!ready.get() || width <= 0 || height <= 0) return
        queue.poll()
        queue.offer(Frame(y, width, height, rotation, tsMs))
    }

    fun setPreferred(idx: Int) {
        preferred.set(idx)
        engine?.matcher()?.let { /* keep API parity; preferred is applied per frame */ }
    }

    fun targetCount(): Int = matcher?.targetCount() ?: 0

    fun targetName(idx: Int): String = try { store.name(idx) } catch (_: Throwable) { "" }

    fun videoFile(idx: Int): String? = try { store.videoFile(idx) } catch (_: Throwable) { null }

    fun remoteId(idx: Int): String? = try { store.remoteId(idx) } catch (_: Throwable) { null }

    fun reloadLibrary() {
        if (matcherLoading) return
        builderThread.interrupt()
        // 重新走一次构建流程；旧线程会在 gen 校验后自行退出。
        matcherGen++
        matcherLoading = true
        matcherLoadDone = 0
        matcherLoadTotal = store.size()
        Thread({ buildLibrary() }, "photon-scan-library-reload").apply { isDaemon = true }.start()
    }

    fun release() {
        running.set(false)
        matcherGen++
        worker.interrupt()
        builderThread.interrupt()
        queue.clear()
        try {
            worker.join(800)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        synchronized(engineLock) {
            val m = matcher
            if (m != null) {
                try { m.clearTargets() } catch (_: Throwable) {}
            }
            engine?.release()
            matcher = null
            engine = null
        }
    }

    private fun runWorker() {
        while (running.get()) {
            val frame = try {
                queue.take()
            } catch (_: InterruptedException) {
                break
            }
            if (!ready.get()) continue
            try {
                process(frame)
            } catch (t: Throwable) {
                Log.w(TAG, "scan frame failed", t)
            }
        }
    }

    private fun process(frame: Frame) {
        synchronized(engineLock) {
            processLocked(frame)
        }
    }

    private fun processLocked(frame: Frame) {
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

        val en = engine ?: return
        val src = Mat(frame.height, frame.width, CvType.CV_8UC1)
        try {
            src.put(0, 0, frame.y)
            val maxSide = maxOf(frame.width, frame.height)
            if (maxSide > 960) {
                val scale = 960.0 / maxSide
                val dst = Mat()
                try {
                    Imgproc.resize(src, dst, org.opencv.core.Size(), scale, scale, Imgproc.INTER_AREA)
                    val sr = en.process(dst, frame.rotation, frame.tsMs, preferred.get(),
                        en.searchBudget(preferred.get(), frame.tsMs))
                    deliver(sr)
                } finally {
                    dst.release()
                }
            } else {
                val sr = en.process(src, frame.rotation, frame.tsMs, preferred.get(),
                    en.searchBudget(preferred.get(), frame.tsMs))
                deliver(sr)
            }
        } finally {
            src.release()
        }
    }

    private fun deliver(sr: FeatureMatcher.ScanResult) {
        if (sr.storeIdx >= 0) preferred.set(sr.storeIdx)
        listener.onResult(sr, true)
    }

    private fun buildLibrary() {
        try {
            if (!OpenCVLoader.initLocal()) {
                listener.onStatus("OpenCV 初始化失败")
                return
            }
            val gen = ++matcherGen
            // 云端已登录时先补齐本地目标库；离线/未登录就直接用本地已有目标。
            try {
                val cloud = Backend(appContext)
                if (cloud.loggedIn()) {
                    listener.onStatus("同步云端目标库…")
                    TargetSync.sync(appContext, cloud, store, TargetSync.albumDir(appContext)) { done, total ->
                        listener.onStatus("同步目标 $done/$total")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "target cloud sync failed", t)
            }
            if (!running.get()) return
            store.reload()
            val n = store.size()
            val tp = TrackParams()
            tp.idleAfterMs = 0
            val fm = FeatureMatcher(tp)
            val en = TrackerEngine(tp, fm)
            matcher = fm
            engine = en
            matcherLoadTotal = n
            matcherLoadDone = 0
            matcherLoading = true
            listener.onStatus(if (n == 0) "目标库为空 · 请先同步云端作品" else "目标加载 0/$n")
            if (n == 0) {
                matcherLoading = false
                ready.set(true)
                listener.onReady()
                return
            }
            val cacheKey = TargetCache.key(fm.params())
            val order = buildLoadOrder(n)
            val next = AtomicInteger()
            val done = AtomicInteger()
            val bad = AtomicInteger()
            val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, 3).coerceAtMost(3)
            val latch = CountDownLatch(workers)
            repeat(workers) {
                Thread({
                    val builder = fm.newBuilder()
                    try {
                        while (gen == matcherGen && running.get()) {
                            val pos = next.getAndIncrement()
                            if (pos >= order.size) break
                            val idx = order[pos]
                            var target: FeatureMatcher.Target? = null
                            val src = store.fileFor(idx)
                            val cache = src?.let { store.orbCacheFile(it.name) }
                            if (src != null && cache != null) {
                                target = TargetCache.load(cache, src, cacheKey)
                                if (target == null) {
                                    val bmp: Bitmap? = store.loadForMatcher(idx)
                                    if (bmp != null) {
                                        val gray = Mats.gray(bmp, 960)
                                        bmp.recycle()
                                        if (gray != null) {
                                            target = builder.build(gray)
                                            gray.release()
                                            if (target != null) TargetCache.save(cache, src, cacheKey, target)
                                        }
                                    }
                                }
                            }
                            if (target != null) {
                                fm.addBuilt(target, store.name(idx), idx)
                            } else {
                                bad.incrementAndGet()
                            }
                            val d = done.incrementAndGet()
                            matcherLoadDone = d
                            listener.onStatus("目标加载 $d/$n")
                        }
                    } catch (_: InterruptedException) {
                    } catch (t: Throwable) {
                        Log.w(TAG, "target build failed", t)
                    } finally {
                        builder.release()
                        latch.countDown()
                    }
                }, "photon-scan-target-$it").apply { isDaemon = true }.start()
            }
            latch.await()
            if (!running.get() || gen != matcherGen) return
            fm.setRecent(store.recentIndices())
            store.pruneOrbCache()
            matcherLoading = false
            matcherLoadTotal = 0
            ready.set(true)
            if (bad.get() > 0) {
                listener.onStatus("目标加载完成 · ${fm.targetCount()} 个可用")
            }
            listener.onReady()
        } catch (t: Throwable) {
            Log.e(TAG, "scan engine init failed", t)
            matcherLoading = false
            listener.onStatus("扫描引擎初始化失败")
        }
    }

    private fun buildLoadOrder(n: Int): IntArray {
        val order = IntArray(n)
        val used = BooleanArray(n)
        var k = 0
        val cur = preferred.get()
        if (cur in 0 until n) {
            order[k++] = cur
            used[cur] = true
        }
        for (idx in store.recentIndices()) {
            if (idx in 0 until n && !used[idx]) {
                order[k++] = idx
                used[idx] = true
            }
        }
        for (i in 0 until n) {
            if (!used[i]) order[k++] = i
        }
        return order
    }

    companion object {
        private const val TAG = "PhotonScan"
    }
}
