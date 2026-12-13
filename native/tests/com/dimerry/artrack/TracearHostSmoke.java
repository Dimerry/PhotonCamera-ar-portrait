package com.dimerry.artrack;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Random;

/**
 * Desktop smoke test for the JNI bridge: compile a synthetic marker, mount it
 * on a synthetic camera frame, and verify the detected homography corners.
 *
 * <p>Run through {@code bash tools/test-tracear-host.sh}. This does not touch
 * Android classes, so it works on any desktop JVM.</p>
 */
public final class TracearHostSmoke {
    private static final int SW = 960, SH = 720, MW = 480, MH = 360;
    private static final double SCALE = 0.7, OX = 240, OY = 180;

    public static void main(String[] args) {
        if (!TracearNative.available()) throw new AssertionError("libtracear.so not loaded");
        int[] marker = texture(MW, MH, 7);
        byte[] blob = TracearNative.nativeCompileArgb(marker, MW, MH);
        if (blob == null || blob.length < 20) throw new AssertionError("compile failed");

        long h = TracearNative.nativeCreate();
        if (h == 0) throw new AssertionError("nativeCreate failed");
        try {
            int mi = TracearNative.nativeAddMarker(h, blob, 1.0);
            if (mi < 0) throw new AssertionError("addMarker failed");
            int[] size = TracearNative.nativeMarkerSize(h, mi);
            System.out.println("marker=" + size[0] + "x" + size[1] + " blob=" + blob.length);
            TracearNative.nativeSetMaxTracked(h, 1);
            TracearNative.nativeSetMaxPerFrame(h, 4);

            for (int f = 0; f < 6; f++) {
                double ox = OX + f * 3, oy = OY + f * 2;
                byte[] frame = render(marker, ox, oy);
                ByteBuffer direct = ByteBuffer.allocateDirect(frame.length);
                direct.put(frame);
                direct.position(0);
                long t0 = System.nanoTime();
                double[] r = TracearNative.nativeProcessYBuffer(h, direct, SW, frame.length,
                        SW, SH, SW, SH, 0, 0, 0, 0, 0, f * 33.0);
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                if (r == null) throw new AssertionError("processY returned null");
                int status = (int) r[0];
                if (f == 0 && status == 0) throw new AssertionError("first detection failed");
                double err = Math.max(
                        Math.hypot(projX(r, 0, 0) - ox, projY(r, 0, 0) - oy),
                        Math.max(Math.hypot(projX(r, MW, 0) - (ox + MW * SCALE), projY(r, MW, 0) - oy),
                                Math.hypot(projX(r, 0, MH) - ox, projY(r, 0, MH) - (oy + MH * SCALE))));
                System.out.printf(Locale.US, "frame %d status=%d err=%.2fpx inliers=%d/%d %dms%n",
                        f, status, err, (int) r[10], (int) r[11], ms);
                if (status != 0 && err > 3.0) throw new AssertionError("corner error too large");
            }
            // 90° clockwise: 960x720 input -> 720x960 output coordinate space.
            byte[] rotated = render(marker, 200, 250);
            double[] r = processBuffer(h, rotated, SH, SW, 90, 0, 0, 0, 0, 500.0);
            System.out.println("rot90 status=" + (int) r[0] + " len=" + r.length);

            // ROI parity: the same frame through a 2x crop must report the same
            // full-frame homography (pose/overlay coordinates are unaffected).
            byte[] parity = render(marker, OX, OY);
            double[] full = processBuffer(h, parity, SW, SH, 0, 0, 0, 0, 0, 600.0);
            double[] crop = processBuffer(h, parity, SW, SH, 0, 0.25, 0.25, 0.5, 0.5, 900.0);
            if (crop == null || (int) crop[0] == 0) throw new AssertionError("ROI detection failed");
            double roiErr = cornerError(crop, OX, OY, SCALE);
            System.out.printf(Locale.US, "roi status=%d err=%.2fpx (full status=%d)%n",
                    (int) crop[0], roiErr, (int) full[0]);
            if (roiErr > 3.0) throw new AssertionError("ROI corner error too large");

            // Small target: 0.2x scale (96x72 px); the 2x ROI magnifies it back
            // to the size the detector is tuned for.
            byte[] tiny = render(marker, 200, 250, 0.2);
            double[] tinyFull = processBuffer(h, tiny, SW, SH, 0, 0, 0, 0, 0, 1200.0);
            double[] tinyRoi = processBuffer(h, tiny, SW, SH, 0, 0.20, 0.20, 0.5, 0.5, 1500.0);
            if (tinyRoi == null || (int) tinyRoi[0] == 0) throw new AssertionError("small-target ROI failed");
            System.out.printf(Locale.US, "tiny 96px: full=%d roi=%d%n",
                    (int) tinyFull[0], (int) tinyRoi[0]);
            System.out.println("OK");
        } finally {
            TracearNative.nativeDestroy(h);
        }
    }

    private static double projX(double[] r, double x, double y) {
        double d = r[7] * x + r[8] * y + r[9];
        if (Math.abs(d) < 1e-9) d = 1e-9;
        return (r[1] * x + r[2] * y + r[3]) / d;
    }

    private static double projY(double[] r, double x, double y) {
        double d = r[7] * x + r[8] * y + r[9];
        if (Math.abs(d) < 1e-9) d = 1e-9;
        return (r[4] * x + r[5] * y + r[6]) / d;
    }

    private static int[] texture(int w, int h, long seed) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setColor(new java.awt.Color(40, 40, 40));
        g.fillRect(0, 0, w, h);
        Random r = new Random(seed);
        for (int i = 0; i < 220; i++) {
            int v = 60 + r.nextInt(196);
            g.setColor(new java.awt.Color(v, v, v));
            int x = r.nextInt(w), y = r.nextInt(h), rw = 4 + r.nextInt(40), rh = 4 + r.nextInt(40);
            if (r.nextBoolean()) g.fillRect(x, y, rw, rh);
            else g.fillOval(x, y, rw, rh);
        }
        for (int i = 0; i < 40; i++) {
            g.setColor(new java.awt.Color(120 + r.nextInt(136), 120 + r.nextInt(136), 120 + r.nextInt(136)));
            g.drawLine(r.nextInt(w), r.nextInt(h), r.nextInt(w), r.nextInt(h));
        }
        g.dispose();
        int[] out = new int[w * h];
        img.getRGB(0, 0, w, h, out, 0, w);
        return out;
    }

    private static byte[] render(int[] marker, double ox, double oy) {
        byte[] frame = new byte[SW * SH];
        java.util.Arrays.fill(frame, (byte) 24);
        for (int y = 0; y < SH; y++) {
            for (int x = 0; x < SW; x++) {
                int ix = (int) Math.floor((x - ox) / SCALE + 0.5);
                int iy = (int) Math.floor((y - oy) / SCALE + 0.5);
                if (ix >= 0 && iy >= 0 && ix < MW && iy < MH) {
                    int p = marker[iy * MW + ix];
                    int r = (p >> 16) & 0xff, g = (p >> 8) & 0xff, b = p & 0xff;
                    frame[y * SW + x] = (byte) ((r * 77 + g * 150 + b * 29) >> 8);
                }
            }
        }
        return frame;
    }

    private static byte[] render(int[] marker, double ox, double oy, double scale) {
        byte[] frame = new byte[SW * SH];
        java.util.Arrays.fill(frame, (byte) 24);
        for (int y = 0; y < SH; y++) {
            for (int x = 0; x < SW; x++) {
                int ix = (int) Math.floor((x - ox) / scale + 0.5);
                int iy = (int) Math.floor((y - oy) / scale + 0.5);
                if (ix >= 0 && iy >= 0 && ix < MW && iy < MH) {
                    int p = marker[iy * MW + ix];
                    int r = (p >> 16) & 0xff, g = (p >> 8) & 0xff, b = p & 0xff;
                    frame[y * SW + x] = (byte) ((r * 77 + g * 150 + b * 29) >> 8);
                }
            }
        }
        return frame;
    }

    private static double[] processBuffer(long h, byte[] frame, int outW, int outH, int rot,
                                          double rx, double ry, double rw, double rh, double ts) {
        ByteBuffer direct = ByteBuffer.allocateDirect(frame.length);
        direct.put(frame);
        direct.position(0);
        return TracearNative.nativeProcessYBuffer(h, direct, SW, frame.length,
                SW, SH, outW, outH, rot, rx, ry, rw, rh, ts);
    }

    private static double cornerError(double[] r, double ox, double oy, double scale) {
        double ex = ox + MW * scale, ey = oy + MH * scale;
        return Math.max(
                Math.hypot(projX(r, 0, 0) - ox, projY(r, 0, 0) - oy),
                Math.max(Math.hypot(projX(r, MW, 0) - ex, projY(r, MW, 0) - oy),
                        Math.hypot(projX(r, 0, MH) - ox, projY(r, 0, MH) - ey)));
    }
}
