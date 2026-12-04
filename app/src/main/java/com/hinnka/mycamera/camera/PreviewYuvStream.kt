package com.hinnka.mycamera.camera

import com.hinnka.mycamera.stabilization.StabilizationImageReader
import java.util.concurrent.atomic.AtomicReference

/** Latest-frame-wins preview lease from the shared photo/video YUV input. */
class PreviewYuvFrameChannel {
    private val latest = AtomicReference<StabilizationImageReader.AcquiredImage?>(null)

    private val listener = AtomicReference<(() -> Unit)?>(null)
    var onFrameAvailable: (() -> Unit)?
        get() = listener.get()
        set(value) { listener.set(value) }

    /** 扫描模式额外租一份最新帧；回调方负责 close()，不能影响预览消费者。 */
    private val scanTap = AtomicReference<((StabilizationImageReader.AcquiredImage) -> Unit)?>(null)

    internal fun setScanTap(tap: ((StabilizationImageReader.AcquiredImage) -> Unit)?) {
        scanTap.set(tap)
    }

    internal fun clearListener(expected: () -> Unit): Boolean = listener.compareAndSet(expected, null)

    internal fun publish(frame: StabilizationImageReader.AcquiredImage) {
        latest.getAndSet(frame)?.close()
        // 先租一份给扫描，再通知预览消费者；否则预览可能在本回调返回前就把当前帧关掉。
        val tap = scanTap.get()
        val leased = if (tap != null) {
            try {
                frame.retain()
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        onFrameAvailable?.invoke()
        if (tap != null && leased != null) {
            try {
                tap(leased)
            } catch (_: Throwable) {
                leased.close()
            }
        }
    }

    /** The caller owns the returned frame and must close it. */
    internal fun take(): StabilizationImageReader.AcquiredImage? = latest.getAndSet(null)

    internal fun discardFrom(owner: StabilizationImageReader) {
        val frame = latest.get() ?: return
        if (frame.owner === owner && latest.compareAndSet(frame, null)) frame.close()
    }
}
