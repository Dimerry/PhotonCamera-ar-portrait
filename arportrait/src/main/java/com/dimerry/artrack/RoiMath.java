package com.dimerry.artrack;

/**
 * Pure-geometry helpers for ROI digital zoom (no Android dependencies, so the
 * host smoke test can exercise them).
 *
 * <p>A quad is 8 floats in full-frame pixels: TL, TR, BR, BL
 * ({@code x0,y0,x1,y1,x2,y2,x3,y3}). The returned ROI is normalized to that
 * full frame.</p>
 */
final class RoiMath {
    /** Padding around the target quad, as a fraction of its longest side. */
    static final double PADDING = 0.75;
    /** Zoom-out step per frame without a target. */
    static final double GROW_ON_LOST = 1.35;
    /** Smallest ROI side as a fraction of the frame (≈25× max zoom). */
    static final double MIN_SIDE = 0.04;

    private RoiMath() {
    }

    /**
     * ROI enclosing every quad plus padding, or {@code null} when no quad has
     * a usable projection (degenerate quads are skipped).
     */
    static double[] enclose(java.util.List<float[]> quads, int frameW, int frameH) {
        if (quads == null || frameW <= 0 || frameH <= 0) return null;
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        boolean any = false;
        for (float[] q : quads) {
            if (q == null || q.length < 8) continue;
            for (int i = 0; i < 4; i++) {
                float x = q[i * 2];
                float y = q[i * 2 + 1];
                if (!Float.isFinite(x) || !Float.isFinite(y)) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                any = true;
            }
        }
        if (!any) return null;
        double size = Math.max(maxX - minX, maxY - minY);
        if (!(size > 1.0)) return null;
        double pad = PADDING * size;
        double cx = (minX + maxX) * 0.5 / frameW;
        double cy = (minY + maxY) * 0.5 / frameH;
        double width = (maxX - minX + 2 * pad) / frameW;
        double height = (maxY - minY + 2 * pad) / frameH;
        return normalize(cx, cy, width, height);
    }

    /** Scale an ROI about its center, clamped to the frame. */
    static double[] grow(double[] roi, double factor) {
        double cx = roi[0] + roi[2] * 0.5;
        double cy = roi[1] + roi[3] * 0.5;
        return normalize(cx, cy, roi[2] * factor, roi[3] * factor);
    }

    /** Clamp a center/size rectangle into [0,1] with a minimum side. */
    static double[] normalize(double cx, double cy, double width, double height) {
        double w = clamp(width, MIN_SIDE, 1.0);
        double h = clamp(height, MIN_SIDE, 1.0);
        return new double[] {
                clamp(cx - w * 0.5, 0.0, 1.0 - w),
                clamp(cy - h * 0.5, 0.0, 1.0 - h),
                w,
                h,
        };
    }

    static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
