package com.dimerry.artrack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Desktop smoke test for the pure ROI geometry used by the Android follow
 * logic. Runs without Android classes ({@code bash tools/test-tracear-host.sh}).
 */
public final class RoiMathSmoke {
    private static final int FW = 960, FH = 720;

    public static void main(String[] args) {
        singleSmallTarget();
        twoTargetsUnion();
        edgesAreClamped();
        growOnLost();
        minSide();
        System.out.println("ROI math OK");
    }

    private static void singleSmallTarget() {
        List<float[]> quads = new ArrayList<>();
        quads.add(quad(100, 100, 140, 140));
        double[] roi = RoiMath.enclose(quads, FW, FH);
        require(roi != null, "single target ROI");
        // 40 px target + 0.75*40 padding per side = 100 px box centered at 120.
        requireNear(roi[2], 100.0 / FW, 1e-6, "single width");
        requireNear(roi[3], 100.0 / FH, 1e-6, "single height");
        requireNear(roi[0] + roi[2] / 2, 120.0 / FW, 1e-6, "single center x");
        requireNear(roi[1] + roi[3] / 2, 120.0 / FH, 1e-6, "single center y");
        System.out.printf(Locale.US, "single: w=%.3f h=%.3f center=(%.1f,%.1f)px%n",
                roi[2], roi[3], (roi[0] + roi[2] / 2) * FW, (roi[1] + roi[3] / 2) * FH);
    }

    private static void twoTargetsUnion() {
        List<float[]> quads = new ArrayList<>();
        quads.add(quad(100, 100, 200, 200));
        quads.add(quad(600, 400, 700, 500));
        double[] roi = RoiMath.enclose(quads, FW, FH);
        require(roi != null, "union ROI");
        // 600x400 bbox + 450 px padding per side -> clamped to the full frame.
        require(roi[2] >= 0.999 && roi[3] >= 0.999, "spread targets widen to the frame");
        System.out.printf(Locale.US, "union: w=%.3f h=%.3f%n", roi[2], roi[3]);
    }

    private static void edgesAreClamped() {
        List<float[]> quads = new ArrayList<>();
        quads.add(quad(900, 650, 950, 700));
        double[] roi = RoiMath.enclose(quads, FW, FH);
        require(roi != null, "edge ROI");
        require(roi[0] >= 0 && roi[1] >= 0, "edge ROI origin");
        require(roi[0] + roi[2] <= 1.0001 && roi[1] + roi[3] <= 1.0001, "edge ROI fits frame");
        System.out.printf(Locale.US, "edge: x=%.3f y=%.3f w=%.3f h=%.3f%n",
                roi[0], roi[1], roi[2], roi[3]);
    }

    private static void growOnLost() {
        double[] roi = {0.4, 0.4, 0.2, 0.2};
        double[] grown = RoiMath.grow(roi, RoiMath.GROW_ON_LOST);
        requireNear(grown[2], 0.27, 1e-9, "grow width");
        requireNear(grown[0] + grown[2] / 2, 0.5, 1e-9, "grow keeps center");
        double[] full = grown;
        for (int i = 0; i < 12; i++) full = RoiMath.grow(full, RoiMath.GROW_ON_LOST);
        requireNear(full[2], 1.0, 1e-9, "grow clamps at full frame");
        requireNear(full[3], 1.0, 1e-9, "grow clamps height");
        System.out.printf(Locale.US, "grow: 0.200 -> 0.270 -> %.3f%n", full[2]);
    }

    private static void minSide() {
        double[] tiny = RoiMath.normalize(0.5, 0.5, 0.001, 0.001);
        requireNear(tiny[2], RoiMath.MIN_SIDE, 1e-9, "min width");
        requireNear(tiny[3], RoiMath.MIN_SIDE, 1e-9, "min height");
        List<float[]> degenerate = new ArrayList<>();
        degenerate.add(new float[] {
                Float.NaN, Float.NaN, Float.NaN, Float.NaN,
                Float.NaN, Float.NaN, Float.NaN, Float.NaN});
        require(RoiMath.enclose(degenerate, FW, FH) == null, "degenerate quad skipped");
        degenerate.clear();
        degenerate.add(quad(10, 10, 10.5, 10.5));
        require(RoiMath.enclose(degenerate, FW, FH) == null, "sub-pixel quad skipped");
        System.out.printf(Locale.US, "min side: %.3f%n", tiny[2]);
    }

    private static float[] quad(double x0, double y0, double x1, double y1) {
        return new float[] {
                (float) x0, (float) y0,
                (float) x1, (float) y0,
                (float) x1, (float) y1,
                (float) x0, (float) y1,
        };
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void requireNear(double actual, double expected, double eps, String what) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError(what + ": " + actual + " != " + expected);
        }
    }
}
