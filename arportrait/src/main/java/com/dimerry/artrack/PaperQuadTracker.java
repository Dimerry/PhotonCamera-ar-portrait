package com.dimerry.artrack;

import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfFloat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.video.Video;
import org.opencv.core.Size;
import org.opencv.core.TermCriteria;

import java.util.ArrayList;
import java.util.List;

/**
 * 与“是哪张作品”无关的纸面四角跟踪器。
 *
 * <p>识别成功一次后，在上一帧纸面内撒一层网格点，用 LK 光流把网格推到当前帧，
 * 再用前后帧的网格点估一个单应，把上一帧的四角投到当前帧。它不依赖模板描述子，
 * 所以 ORB 识别掉线时仍能继续贴视频；识别链只需要偶尔确认“这是哪张图”。</p>
 */
public final class PaperQuadTracker {

    public static final class Quad {
        public final float[] corners = new float[8];
        public int inliers;
    }

    private Mat prevGray;
    private final float[] prevQuad = new float[8];
    private boolean inited = false;
    private int failStreak = 0;

    private final TermCriteria criteria =
            new TermCriteria(TermCriteria.COUNT | TermCriteria.EPS, 24, 0.01);
    private final Size window = new Size(21, 21);

    public boolean isInited() {
        return inited;
    }

    public float[] peek() {
        return inited ? prevQuad : null;
    }

    public void reset() {
        if (prevGray != null) {
            prevGray.release();
            prevGray = null;
        }
        inited = false;
        failStreak = 0;
    }

    /** 用一帧和该帧里的纸面四角重新起跟踪。调用方传入的是显示方向的高清帧。 */
    public void seed(Mat gray, float[] corners) {
        if (gray == null || gray.empty() || corners == null || corners.length < 8) return;
        reset();
        prevGray = gray.clone();
        System.arraycopy(corners, 0, prevQuad, 0, 8);
        inited = true;
    }

    /** 每帧推一次；失败返回 null，连续失败几次自动失效，等识别重新播种。 */
    public Quad update(Mat gray) {
        if (!inited || prevGray == null || prevGray.empty() || gray == null || gray.empty()) return null;
        if (gray.cols() != prevGray.cols() || gray.rows() != prevGray.rows()) {
            fail();
            return null;
        }
        final int grid = 5;
        List<Point> from = new ArrayList<>(grid * grid);
        for (int y = 0; y < grid; y++) {
            float v = 0.12f + 0.76f * y / (grid - 1f);
            for (int x = 0; x < grid; x++) {
                float u = 0.12f + 0.76f * x / (grid - 1f);
                from.add(interpolate(prevQuad, u, v));
            }
        }
        MatOfPoint2f fromMat = new MatOfPoint2f(from.toArray(new Point[0]));
        MatOfPoint2f toMat = new MatOfPoint2f();
        MatOfByte status = new MatOfByte();
        MatOfFloat err = new MatOfFloat();
        MatOfPoint2f back = new MatOfPoint2f();
        MatOfByte backStatus = new MatOfByte();
        MatOfFloat backErr = new MatOfFloat();
        Mat hMat = null;
        try {
            Video.calcOpticalFlowPyrLK(prevGray, gray, fromMat, toMat, status, err,
                    window, 3, criteria, 0, 0.001);
            Video.calcOpticalFlowPyrLK(gray, prevGray, toMat, back, backStatus, backErr,
                    window, 3, criteria, 0, 0.001);
            Point[] p0 = fromMat.toArray();
            Point[] p1 = toMat.toArray();
            Point[] pb = back.toArray();
            byte[] st = status.toArray();
            byte[] bst = backStatus.toArray();
            float[] er = err.toArray();
            List<Point> src = new ArrayList<>();
            List<Point> dst = new ArrayList<>();
            int n = Math.min(Math.min(p0.length, p1.length), Math.min(st.length, bst.length));
            for (int i = 0; i < n; i++) {
                if (st[i] == 0 || bst[i] == 0) continue;
                if (er.length > i && er[i] > 30f) continue;
                if (pb.length <= i) continue;
                if (Math.hypot(pb[i].x - p0[i].x, pb[i].y - p0[i].y) > 3.0) continue;
                src.add(p0[i]);
                dst.add(p1[i]);
            }
            if (src.size() < 10) {
                fail();
                return null;
            }
            MatOfPoint2f s2 = new MatOfPoint2f(src.toArray(new Point[0]));
            MatOfPoint2f d2 = new MatOfPoint2f(dst.toArray(new Point[0]));
            Mat mask = new Mat();
            hMat = Calib3d.findHomography(s2, d2, Calib3d.RANSAC, 3.0, mask, 500, 0.995);
            int inliers = mask.empty() ? 0 : Core.countNonZero(mask);
            s2.release();
            d2.release();
            mask.release();
            if (hMat == null || hMat.empty() || inliers < Math.max(10, src.size() / 3)) {
                fail();
                return null;
            }
            Point[] corners = new Point[]{
                    new Point(prevQuad[0], prevQuad[1]),
                    new Point(prevQuad[2], prevQuad[3]),
                    new Point(prevQuad[4], prevQuad[5]),
                    new Point(prevQuad[6], prevQuad[7])
            };
            MatOfPoint2f cs = new MatOfPoint2f(corners);
            MatOfPoint2f cd = new MatOfPoint2f();
            Core.perspectiveTransform(cs, cd, hMat);
            cs.release();
            Point[] out = cd.toArray();
            cd.release();
            if (out.length != 4) {
                fail();
                return null;
            }
            float[] q = new float[8];
            for (int i = 0; i < 4; i++) {
                q[i * 2] = (float) out[i].x;
                q[i * 2 + 1] = (float) out[i].y;
            }
            if (!valid(q, prevQuad, gray.cols(), gray.rows())) {
                fail();
                return null;
            }
            System.arraycopy(q, 0, prevQuad, 0, 8);
            prevGray.release();
            prevGray = gray.clone();
            failStreak = 0;
            Quad result = new Quad();
            System.arraycopy(q, 0, result.corners, 0, 8);
            result.inliers = inliers;
            return result;
        } catch (Throwable t) {
            fail();
            return null;
        } finally {
            fromMat.release();
            toMat.release();
            status.release();
            err.release();
            back.release();
            backStatus.release();
            backErr.release();
            if (hMat != null) hMat.release();
        }
    }

    private void fail() {
        // 单帧失败保留上一帧，给下一帧一次机会；连续失败再重置。
        if (++failStreak >= 3) reset();
    }

    private static Point interpolate(float[] q, float u, float v) {
        float tlx = q[0], tly = q[1], trx = q[2], try_ = q[3];
        float brx = q[4], bry = q[5], blx = q[6], bly = q[7];
        double ax = tlx + (trx - tlx) * u;
        double ay = tly + (try_ - tly) * u;
        double bx = blx + (brx - blx) * u;
        double by = bly + (bry - bly) * u;
        return new Point(ax + (bx - ax) * v, ay + (by - ay) * v);
    }

    private static boolean valid(float[] q, float[] prev, int w, int h) {
        float diag = (float) Math.hypot(w, h);
        for (int i = 0; i < 4; i++) {
            float x = q[i * 2], y = q[i * 2 + 1];
            if (!Float.isFinite(x) || !Float.isFinite(y)) return false;
            if (x < -w * 0.1f || y < -h * 0.1f || x > w * 1.1f || y > h * 1.1f) return false;
        }
        int sign = 0;
        for (int i = 0; i < 4; i++) {
            float x0 = q[i * 2], y0 = q[i * 2 + 1];
            float x1 = q[((i + 1) % 4) * 2], y1 = q[((i + 1) % 4) * 2 + 1];
            float x2 = q[((i + 2) % 4) * 2], y2 = q[((i + 2) % 4) * 2 + 1];
            float cross = (x1 - x0) * (y2 - y1) - (y1 - y0) * (x2 - x1);
            if (Math.abs(cross) < 1f) return false;
            int s = cross > 0 ? 1 : -1;
            if (sign == 0) sign = s;
            else if (s != sign) return false;
        }
        double area = Math.abs(area(q));
        if (area < 400 || area > diag * diag * 0.9) return false;
        // 单帧四角不能跳太远，防止误把别的矩形接上
        float maxMove = 0f;
        for (int i = 0; i < 8; i++) maxMove = Math.max(maxMove, Math.abs(q[i] - prev[i]));
        if (maxMove > diag * 0.45f) return false;
        return true;
    }

    private static double area(float[] q) {
        double s = 0;
        for (int i = 0; i < 4; i++) {
            double x0 = q[i * 2], y0 = q[i * 2 + 1];
            double x1 = q[((i + 1) % 4) * 2], y1 = q[((i + 1) % 4) * 2 + 1];
            s += x0 * y1 - x1 * y0;
        }
        return s / 2.0;
    }
}
