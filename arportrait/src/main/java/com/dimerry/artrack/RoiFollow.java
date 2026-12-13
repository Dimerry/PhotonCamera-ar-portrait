package com.dimerry.artrack;

/**
 * ROI digital-zoom auto-follow for {@link TracearScanner}.
 *
 * <p>Mirrors the web SDK's follow state machine: after every processed frame
 * the ROI is recomputed from the found targets' projected quads (full-frame
 * coordinates) plus padding, so the tracker keeps working on a magnified crop
 * of a small/far target. When nothing is found the ROI widens 1.35× per frame
 * (about five frames back to the full frame) to re-acquire, then tightens
 * again. All homographies/poses stay in full-frame coordinates; the ROI only
 * selects the crop for the next frame.</p>
 *
 * <p>Photon Camera scans several targets at once, so the default union mode
 * (marker index &lt; 0) encloses every found target: one isolated far target
 * gets a tight zoom, while spread-out targets degrade to (nearly) the full
 * frame instead of dropping the others. A non-negative index follows that
 * single marker, matching the web API.</p>
 */
final class RoiFollow {
    /** Skip redundant updates when the ROI barely moved. */
    private static final double EPS = 1e-3;

    private boolean enabled;
    private int markerIndex = -1;
    private final double[] roi = {0, 0, 1, 1};
    private final java.util.ArrayList<float[]> quads = new java.util.ArrayList<>(8);

    synchronized boolean isEnabled() {
        return enabled;
    }

    /**
     * ROI to crop the next frame with, or {@code null} when digital zoom is
     * off. Values are normalized to the rotated full analysis frame.
     */
    synchronized double[] current() {
        return enabled ? roi.clone() : null;
    }

    /**
     * Enable/disable following. {@code index >= 0} follows only that engine
     * marker; a negative index follows every found target (union).
     */
    synchronized void setEnabled(boolean on, int index) {
        if (on && (!enabled || markerIndex != index)) resetLocked();
        enabled = on;
        markerIndex = on ? index : -1;
    }

    /** Manual normalized ROI; disables follow (matches the web SDK). */
    synchronized void setRoi(double x, double y, double width, double height) {
        enabled = false;
        markerIndex = -1;
        roi[0] = x;
        roi[1] = y;
        roi[2] = width;
        roi[3] = height;
    }

    synchronized void clear() {
        enabled = false;
        markerIndex = -1;
        resetLocked();
    }

    /** Engine state was reset (rotation change / manual reset): drop the zoom. */
    synchronized void resetTracking() {
        if (enabled) resetLocked();
    }

    /** Recompute the ROI for the next frame from this frame's results. */
    synchronized void update(java.util.List<TracearScanner.ScanResult> results, int frameW, int frameH) {
        if (!enabled || frameW <= 0 || frameH <= 0) return;
        quads.clear();
        if (results != null) {
            for (TracearScanner.ScanResult r : results) {
                if (r == null || !r.engineReady) continue;
                if (markerIndex >= 0 && r.markerIdx != markerIndex) continue;
                quads.add(r.result.corners);
            }
        }
        double[] next = RoiMath.enclose(quads, frameW, frameH);
        if (next == null) {
            // Lost (or degenerate projection): widen the search window a step
            // instead of freezing the zoom on the last known position.
            next = RoiMath.grow(roi, RoiMath.GROW_ON_LOST);
        }
        if (Math.abs(next[0] - roi[0]) < EPS
                && Math.abs(next[1] - roi[1]) < EPS
                && Math.abs(next[2] - roi[2]) < EPS
                && Math.abs(next[3] - roi[3]) < EPS) {
            return;
        }
        System.arraycopy(next, 0, roi, 0, 4);
    }

    private void resetLocked() {
        roi[0] = 0;
        roi[1] = 0;
        roi[2] = 1;
        roi[3] = 1;
    }
}
