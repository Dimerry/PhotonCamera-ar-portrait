package com.dimerry.artrack;

import android.graphics.Bitmap;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * TraceAR 引擎的 Android 适配层。
 *
 * <p>把 {@link TargetStore} 里的目标照片编译成 TraceAR 的 {@code .tracear} 标记
 * （缓存到 {@code files/targets/.tracear/}），逐帧把相机 Y 平面交给 Rust 核心做
 * 「检测 ↔ 亚像素跟踪」。Rust 返回 6DoF pose、SE(3) 滤波后的速度/角速度/群延迟，
 * 渲染层（{@link TracearPose}）用它们做显示时刻的外推，不再经过旧的单应四边形
 * 平滑或陀螺仪链路。</p>
 */
final class TracearScanner {

    private static final String TAG = "TracearScanner";
    /** 编译标记时的长边。TraceAR 网页版默认 512，这里留一点余量给远距离目标。 */
    static final int MARKER_MAX_SIDE = 640;
    /** 运行时输出帧长边；和原 hi 帧 960 对齐，叠加坐标精度不变。 */
    private static final int FRAME_MAX_SIDE = 640;
    /** 自适应检测预算的初始值；运行中按锁定数和帧耗时调整。 */
    private static final int DEFAULT_PER_FRAME = 8;
    /** 同时跟踪的目标数上限；与 UI 的播放占用上限一致，第 6 个视图留作换乘。 */
    private static final int MAX_TRACKED = MultiVideoGlView.MAX_LIVE;
    /**
     * 标记的物理宽度（协议单位）。位姿渲染按「1 = 标记宽」投影：
     * TracearPose 的对象坐标固定用 [-0.5, 0.5]，这里必须与它保持一致。
     */
    private static final double MARKER_PHYS_WIDTH = 1.0;

    /** 一帧的结果，字段布局与 native 的 37 个 double 对齐。 */
    static final class Result {
        /** 本帧采集时刻的单应投影角点，仅用于对焦/诊断；渲染用 pose。 */
        final float[] corners = new float[8];
        boolean ok;
        int goodMatches;
        int inliers;
        /** Tracking: attempted patches (fine + optional coarse). Detection: total matches. */
        int matches;
        float ncc = -1f;
    }

    static final class Stats {
        float prepMs;
        float nativeMs;
    }

    static final class ScanResult {
        final Result result = new Result();
        final Stats stats = new Stats();
        int storeIdx = -1;
        /** Engine marker index (expanded order), for ROI follow-by-index. */
        int markerIdx = -1;
        /** false = 引擎还在构建/本帧没有可用结果，不要按「丢失」处理。 */
        boolean engineReady;
        boolean tracked;
        int status;
        float quality;
        int frameW;
        int frameH;
        int rawW;
        int rawH;
        int rotation;
        long tsMs;
        /** 分析帧交付时刻（elapsedRealtime），渲染期外推用它代替曝光时刻，
         *  和 Web SDK 的 msg.timestamp 语义一致（相机管线延迟不再被重复补偿）。 */
        long poseMs;
        long arriveMs;
        long latencyMs;
        int scanned;
        int total;
        float targetAspect;
        int targetW;
        int targetH;

        /** 6DoF：object(marker plane) -> OpenCV camera，x=marker 右，y=marker 下，z=前。 */
        boolean poseValid;
        final double[] poseQ = new double[4];   // x,y,z,w
        final double[] poseT = new double[3];
        final double[] rawQ = new double[4];
        final double[] rawT = new double[3];
        final double[] velocity = new double[3];
        final double[] angularVelocity = new double[3];
        double posLagS;
        double rotLagS;
        double focalRatio;
    }

    private final TargetStore store;
    private final Object lock = new Object();
    private final RoiFollow roiFollow = new RoiFollow();

    private long handle;
    private int adaptiveBudget = DEFAULT_PER_FRAME;
    private int adaptiveApplied = -1;
    /** 上一帧真正处于 Tracked 的目标数；Detected 不算锁定。 */
    private int adaptiveLocked = 0;
    private float adaptiveAvgMs = 0f;
    private long roiLogAt = 0L;
    private int[] storeIndices = new int[0];
    private int[] markerWidths = new int[0];
    private int[] markerHeights = new int[0];
    /** 建库顺序提示：最近扫描过的 remoteId 排在前面（ScanEngine 在重建前设置）。 */
    private volatile List<String> hotOrder = java.util.Collections.emptyList();
    /** 外部锁定焦距（f / 长边）：硬件内参 × 当前 zoom；<=0 表示继续自标定。 */
    private volatile float pendingFocalRatio = 0f;

    private volatile long attemptedVersion = -1;
    private volatile boolean ready;
    private volatile boolean building;
    private volatile boolean released;
    private volatile int buildDone;
    private volatile int buildTotal;

    TracearScanner(TargetStore store) {
        this.store = store;
    }

    static boolean available() {
        return TracearNative.available();
    }

    boolean isReady() {
        return ready && !released;
    }

    boolean isBuilding() {
        return building && !released;
    }

    /**
     * 锁定焦距（f / 长边）。传硬件内参 × 当前 zoom；<=0 恢复自标定。
     * 引擎还没建好时先记下，nativeCreate 后立即应用。
     *
     * @return false 表示 native 下发失败，调用方可以下一帧重试。
     */
    boolean setFocalRatio(float ratio) {
        pendingFocalRatio = ratio > 0f ? ratio : 0f;
        synchronized (lock) {
            if (handle == 0) return true;
            try {
                TracearNative.nativeSetFocalRatio(handle, pendingFocalRatio);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "setFocalRatio failed", t);
                return false;
            }
        }
    }

    int buildDone() {
        return buildDone;
    }

    int buildTotal() {
        return buildTotal;
    }

    /**
     * ROI digital-zoom auto-follow. {@code markerIndex >= 0} follows one engine
     * marker; a negative index follows every found target (union), which keeps
     * multi-target scanning working when the targets are spread out.
     */
    boolean setRoiFollow(boolean enabled, int markerIndex) {
        roiFollow.setEnabled(enabled, markerIndex);
        return true;
    }

    boolean roiFollowing() {
        return roiFollow.isEnabled();
    }

    /** Manual normalized ROI; disables follow. Returns false when invalid. */
    boolean setRoi(double x, double y, double width, double height) {
        if (!Double.isFinite(x) || !Double.isFinite(y)
                || !Double.isFinite(width) || !Double.isFinite(height)
                || x < 0 || y < 0 || width <= 0 || height <= 0
                || x + width > 1.0001 || y + height > 1.0001) {
            return false;
        }
        roiFollow.setRoi(x, y, width, height);
        return true;
    }

    void clearRoi() {
        roiFollow.clear();
    }

    int markerCount() {
        synchronized (lock) {
            return markerWidths.length;
        }
    }

    /** 建库顺序提示：最近扫描过的 remoteId 排在前面。 */
    void setHotOrder(List<String> ids) {
        hotOrder = ids == null ? java.util.Collections.emptyList() : ids;
    }

    /** 目标库版本变化时启动一次后台重建；分析线程每帧调用。 */
    void ensureBuilt() {
        if (!TracearNative.available() || released) return;
        long version = store.version();
        if (building) return;
        if (attemptedVersion == version) return;
        synchronized (lock) {
            if (building || released) return;
            if (attemptedVersion == version) return;
            building = true;
            attemptedVersion = version;
            ready = false;
            buildDone = 0;
            buildTotal = store.size();
        }
        Thread t = new Thread(this::build, "tracear-build");
        t.setDaemon(true);
        t.start();
    }

    /** 目标库被清空/删除后，允许下一次 ensureBuilt 重建。 */
    void invalidate() {
        synchronized (lock) {
            attemptedVersion = -1;
            ready = false;
        }
    }

    private void build() {
        final long version = store.version();
        final int n = store.size();
        long newHandle = 0;
        final List<Integer> indices = new ArrayList<>(n);
        final List<Integer> widths = new ArrayList<>(n);
        final List<Integer> heights = new ArrayList<>(n);
        boolean ok = false;
        String error = "";
        try {
            newHandle = TracearNative.nativeCreate();
            if (newHandle == 0) throw new IllegalStateException("nativeCreate returned 0");
            TracearNative.nativeSetMaxTracked(newHandle, MAX_TRACKED);
            TracearNative.nativeSetMaxPerFrame(newHandle, DEFAULT_PER_FRAME);
            if (pendingFocalRatio > 0f) {
                TracearNative.nativeSetFocalRatio(newHandle, pendingFocalRatio);
            }
            adaptiveApplied = DEFAULT_PER_FRAME;
            adaptiveLocked = 0;
            adaptiveAvgMs = 0f;

            int compiled = 0;
            // 热目标优先建库：检测轮转按下标走，常用的照片应该排在前面。
            final List<String> hot = hotOrder;
            final List<Integer> order = new ArrayList<>(n);
            for (int i = 0; i < n; i++) order.add(i);
            if (hot != null && !hot.isEmpty()) {
                final int[] rank = new int[n];
                for (int i = 0; i < n; i++) {
                    rank[i] = ScanHistory.rank(hot, store.remoteId(i));
                }
                order.sort((a, b) -> {
                    int c = Integer.compare(rank[a], rank[b]);
                    return c != 0 ? c : Integer.compare(a, b);
                });
            }
            for (int pos = 0; pos < n && !released; pos++) {
                final int i = order.get(pos);
                if (store.version() != version) {
                    error = "目标库在编译期间变化，稍后重试";
                    attemptedVersion = -1;
                    break;
                }
                File src = store.fileFor(i);
                if (src == null || !src.isFile()) {
                    buildDone = pos + 1;
                    continue;
                }
                File cache = store.tracearCacheFile(src.getName(), MARKER_MAX_SIDE);
                byte[] blob = readFile(cache);
                if (blob == null) {
                    blob = compileTarget(i);
                    if (blob != null) writeFile(cache, blob);
                }
                if (blob != null && blob.length >= 20) {
                    int mi = TracearNative.nativeAddMarker(newHandle, blob, MARKER_PHYS_WIDTH);
                    if (mi >= 0) {
                        int[] size = TracearNative.nativeMarkerSize(newHandle, mi);
                        int mw = size != null && size.length == 2 ? size[0] : 0;
                        int mh = size != null && size.length == 2 ? size[1] : 0;
                        if (mw > 0 && mh > 0) {
                            indices.add(i);
                            widths.add(mw);
                            heights.add(mh);
                            compiled++;
                        }
                    }
                }
                buildDone = pos + 1;
            }
            ok = compiled > 0 && store.version() == version && !released;
            if (!ok && error.isEmpty()) {
                error = n == 0 ? "目标库为空" : "没有可用的目标";
            }
            Log.d(TAG, "build done: " + compiled + "/" + n + " markers, ok=" + ok);
        } catch (Throwable t) {
            error = t.toString();
            Log.e(TAG, "build failed", t);
        }

        if (!ok) {
            if (!error.isEmpty()) Log.w(TAG, "build unavailable: " + error);
            if (newHandle != 0) {
                try {
                    TracearNative.nativeDestroy(newHandle);
                } catch (Throwable ignored) {
                }
            }
            synchronized (lock) {
                building = false;
                destroyLocked();
                ready = false;
                if (store.version() == version) attemptedVersion = version;
            }
            return;
        }

        int[] idx = new int[indices.size()];
        int[] ws = new int[indices.size()];
        int[] hs = new int[indices.size()];
        for (int i = 0; i < idx.length; i++) {
            idx[i] = indices.get(i);
            ws[i] = widths.get(i);
            hs[i] = heights.get(i);
        }
        synchronized (lock) {
            if (released) {
                try {
                    TracearNative.nativeDestroy(newHandle);
                } catch (Throwable ignored) {
                }
                building = false;
                return;
            }
            destroyLocked();
            handle = newHandle;
            storeIndices = idx;
            markerWidths = ws;
            markerHeights = hs;
            attemptedVersion = version;
            ready = true;
            building = false;
        }
        pruneCaches(version);
    }

    private void destroyLocked() {
        if (handle != 0) {
            try {
                TracearNative.nativeDestroy(handle);
            } catch (Throwable t) {
                Log.w(TAG, "destroy engine failed", t);
            }
            handle = 0;
        }
    }

    /** 解码 + 缩到 640 长边，再交给 Rust 编译。调用方在重建线程。 */
    private byte[] compileTarget(int index) {
        Bitmap bmp = store.loadTarget(index);
        if (bmp == null) return null;
        Bitmap scaled = bmp;
        try {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            double scale = Math.min(1.0, MARKER_MAX_SIDE / (double) Math.max(w, h));
            int nw = Math.max(1, (int) Math.round(w * scale));
            int nh = Math.max(1, (int) Math.round(h * scale));
            if (nw != w || nh != h) {
                scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
            }
            int sw = scaled.getWidth();
            int sh = scaled.getHeight();
            int[] argb = new int[sw * sh];
            scaled.getPixels(argb, 0, sw, 0, 0, sw, sh);
            return TracearNative.nativeCompileArgb(argb, sw, sh);
        } catch (Throwable t) {
            Log.w(TAG, "compile target " + index + " failed", t);
            return null;
        } finally {
            if (scaled != bmp) scaled.recycle();
            bmp.recycle();
        }
    }

    /**
     * 逐帧检测/跟踪。调用方传入紧凑的 Y 平面（stride 等于 width）。
     * 引擎未就绪时返回 engineReady=false 的结果（调用方不要当丢失）。
     */
    /**
     * 自适应检测预算，按真正处于 Tracked 的目标数分档：
     * - 未锁定：8，快速扫库；
     * - 部分锁定（1 ~ MAX_TRACKED-1）：6，留 CPU 给跟踪/解码；
     * - 全部锁定（MAX_TRACKED）：0，由 core 停止检测；
     * - 刚刚全部丢锁：计数归零后自然回到 8，优先重新捕获；
     * - 单帧耗时超过 40ms：降到 4，先保帧率（也作为温控退让）。
     *
     * <p>Detected 只是本帧新检测到、还没有被 sub-pixel tracker 跟住的槽位，
     * 不能算“锁定”。旧实现用 out.size() 计数并保留丢锁前的 adaptiveLocked，
     * 全部丢失后会一直按“满槽”走 0，重新捕获被压到每帧 1 个。</p>
     */
    private void applyAdaptiveBudget() {
        int target;
        if (adaptiveLocked >= MAX_TRACKED) target = 0;
        else if (adaptiveLocked > 0) target = 6;
        else target = 8;
        if (adaptiveAvgMs > 40f) target = 4;
        target = Math.max(0, Math.min(8, target));
        if (target != adaptiveApplied && handle != 0) {
            try {
                TracearNative.nativeSetMaxPerFrame(handle, target);
                adaptiveApplied = target;
            } catch (Throwable t) {
                Log.w(TAG, "set adaptive budget failed", t);
            }
        }
    }

    /** 每秒一条 ROI 轨迹，便于真机确认远距离放大是否按预期收紧/回退。 */
    private void logRoiIfNeeded() {
        if (!roiFollow.isEnabled()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - roiLogAt < 1000L) return;
        roiLogAt = now;
        double[] r = roiFollow.current();
        if (r != null) {
            Trace.log(TAG, String.format(java.util.Locale.US,
                    "roi x=%.3f y=%.3f w=%.3f h=%.3f", r[0], r[1], r[2], r[3]));
        }
    }

    private void observeAdaptive(java.util.List<ScanResult> out, float nativeMs) {
        int tracked = 0;
        if (out != null) {
            for (ScanResult r : out) {
                if (r != null && r.tracked) tracked++;
            }
        }
        adaptiveLocked = Math.min(tracked, MAX_TRACKED);
        adaptiveAvgMs = adaptiveAvgMs <= 0f ? nativeMs
                : adaptiveAvgMs * 0.8f + nativeMs * 0.2f;
    }

    java.util.List<ScanResult> scanY(byte[] y, int width, int height, int rotation, long tsMs) {
        final int w = width;
        final int h = height;
        if (!isReady()) {
            ScanResult sr = new ScanResult();
            sr.rawW = w;
            sr.rawH = h;
            sr.rotation = ((rotation % 360) + 360) % 360;
            sr.tsMs = tsMs;
            sr.total = store.size();
            return java.util.Collections.singletonList(sr);
        }
        if (y == null || w <= 0 || h <= 0 || y.length < w * h) return java.util.Collections.emptyList();

        long t0 = System.nanoTime();
        int rot = ((rotation % 360) + 360) % 360;
        int rw = (rot == 90 || rot == 270) ? h : w;
        int rh = (rot == 90 || rot == 270) ? w : h;
        double scale = Math.min(1.0, FRAME_MAX_SIDE / (double) Math.max(rw, rh));
        int ow = Math.max(1, (int) Math.round(rw * scale));
        int oh = Math.max(1, (int) Math.round(rh * scale));
        long prepNs = System.nanoTime();

        try {
            synchronized (lock) {
                if (handle == 0 || !ready) {
                    ScanResult sr = new ScanResult();
                    sr.rawW = w;
                    sr.rawH = h;
                    sr.rotation = rot;
                    sr.tsMs = tsMs;
                    return java.util.Collections.singletonList(sr);
                }
                applyAdaptiveBudget();
                long nativeStart = System.nanoTime();
                // 旋转+缩放都在 Rust 里一遍完成；输入是紧凑 Y 平面，stride = width。
                // ROI 归一化到旋转后的全帧，由 native 从预览分辨率裁切后放大。
                double[] roi = roiFollow.current();
                double roiX = roi == null ? 0 : roi[0];
                double roiY = roi == null ? 0 : roi[1];
                double roiW = roi == null ? 0 : roi[2];
                double roiH = roi == null ? 0 : roi[3];
                double[] raw = TracearNative.nativeProcessY(
                        handle, y, w, w, h, ow, oh, rot, roiX, roiY, roiW, roiH, tsMs);
                long nativeNs = System.nanoTime() - nativeStart;
                if (raw == null) {
                    observeAdaptive(java.util.Collections.emptyList(), nativeNs / 1e6f);
                    return java.util.Collections.emptyList();
                }
                java.util.List<ScanResult> out = toResults(
                        raw, ow, oh, w, h, rot, tsMs, (prepNs - t0) / 1e6f, nativeNs / 1e6f);
                // ROI 作用于下一帧：本帧没找到目标时逐步放大搜索窗。
                roiFollow.update(out, ow, oh);
                logRoiIfNeeded();
                observeAdaptive(out, nativeNs / 1e6f);
                return out;
            }
        } catch (Throwable t) {
            Log.e(TAG, "process frame failed", t);
            ready = false;
            // 允许下一帧通过 ensureBuilt() 重建；否则版本号没变就永远不再重建。
            attemptedVersion = -1;
            return java.util.Collections.emptyList();
        }
    }

    private java.util.List<ScanResult> toResults(double[] raw, int frameW, int frameH,
                                                int rawW, int rawH, int rotation,
                                                long tsMs, float prepMs, float nativeMs) {
        int count = raw.length / TracearNative.RESULT_STRIDE;
        if (count <= 0) return java.util.Collections.emptyList();
        java.util.List<ScanResult> out = new java.util.ArrayList<>(Math.min(count, MAX_TRACKED));
        for (int i = 0; i < count && out.size() < MAX_TRACKED; i++) {
            int base = i * TracearNative.RESULT_STRIDE;
            int status = (int) raw[base];
            if (status <= 0) continue;
            if (i >= markerWidths.length || i >= storeIndices.length) continue;
            ScanResult sr = new ScanResult();
            sr.engineReady = true;
            sr.frameW = frameW;
            sr.frameH = frameH;
            sr.rawW = rawW;
            sr.rawH = rawH;
            sr.rotation = rotation;
            sr.tsMs = tsMs;
            sr.total = store.size();
            sr.stats.prepMs = prepMs;
            sr.stats.nativeMs = nativeMs;
            int mw = markerWidths[i];
            int mh = markerHeights[i];
            double[] H = new double[9];
            System.arraycopy(raw, base + 1, H, 0, 9);
            System.arraycopy(projectCorners(H, mw, mh), 0, sr.result.corners, 0, 8);
            sr.status = status;
            sr.tracked = status == 2;
            sr.quality = (float) raw[base + 12];
            sr.result.ok = true;
            sr.result.inliers = (int) raw[base + 10];
            sr.result.matches = (int) raw[base + 11];
            sr.result.goodMatches = sr.result.inliers;
            sr.result.ncc = (float) raw[base + 12];
            sr.storeIdx = storeIndices[i];
            sr.markerIdx = i;
            sr.targetW = mw;
            sr.targetH = mh;
            sr.targetAspect = mh > 0 ? mw / (float) mh : 0f;
            sr.poseValid = raw[base + 13] != 0.0;
            System.arraycopy(raw, base + 14, sr.poseQ, 0, 4);
            System.arraycopy(raw, base + 18, sr.poseT, 0, 3);
            System.arraycopy(raw, base + 21, sr.velocity, 0, 3);
            System.arraycopy(raw, base + 24, sr.angularVelocity, 0, 3);
            sr.posLagS = raw[base + 27];
            sr.rotLagS = raw[base + 28];
            System.arraycopy(raw, base + 29, sr.rawQ, 0, 4);
            System.arraycopy(raw, base + 33, sr.rawT, 0, 3);
            sr.focalRatio = raw[base + 36];
            out.add(sr);
        }
        return out;
    }

    private static float[] projectCorners(double[] h, int mw, int mh) {
        float[] out = new float[8];
        double[] xs = {0, mw, mw, 0};
        double[] ys = {0, 0, mh, mh};
        for (int i = 0; i < 4; i++) {
            double x = xs[i], y = ys[i];
            double den = h[6] * x + h[7] * y + h[8];
            if (Math.abs(den) < 1e-9) den = 1e-9;
            out[i * 2] = (float) ((h[0] * x + h[1] * y + h[2]) / den);
            out[i * 2 + 1] = (float) ((h[3] * x + h[4] * y + h[5]) / den);
        }
        return out;
    }

    void resetTracking() {
        roiFollow.resetTracking();
        synchronized (lock) {
            if (handle != 0) {
                try {
                    TracearNative.nativeReset(handle);
                } catch (Throwable t) {
                    Log.w(TAG, "reset failed", t);
                }
            }
        }
    }

    void release() {
        released = true;
        ready = false;
        synchronized (lock) {
            destroyLocked();
            storeIndices = new int[0];
            markerWidths = new int[0];
            markerHeights = new int[0];
        }
    }

    // ---------------- 缓存文件 ----------------

    private static byte[] readFile(File f) {
        if (f == null || !f.isFile()) return null;
        long len = f.length();
        if (len <= 0 || len > 64L * 1024 * 1024) return null;
        try (InputStream in = new FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) len)) {
            byte[] tmp = new byte[16 * 1024];
            int n;
            while ((n = in.read(tmp)) > 0) out.write(tmp, 0, n);
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeFile(File f, byte[] data) {
        if (f == null || data == null) return;
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.flush();
        } catch (Throwable t) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            if (!tmp.renameTo(f)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    private void pruneCaches(long version) {
        if (store.version() != version) return;
        File dir = store.tracearCacheDir();
        String[] files = dir.list();
        if (files == null) return;
        Set<String> keep = new HashSet<>();
        int n = store.size();
        for (int i = 0; i < n; i++) {
            File src = store.fileFor(i);
            if (src != null) {
                keep.add(store.tracearCacheFile(src.getName(), MARKER_MAX_SIDE).getName());
            }
        }
        for (String f : files) {
            if (!keep.contains(f)) {
                //noinspection ResultOfMethodCallIgnored
                new File(dir, f).delete();
            }
        }
    }
}
