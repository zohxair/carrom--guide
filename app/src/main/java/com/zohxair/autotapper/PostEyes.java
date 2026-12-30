package com.zohxair.autotapper;

/**
 * Eyes of the Postmark Pop bot: finds the beam the stamp hangs from (it also tells how high everything sits: the game has moved by some pixels since the
 * first version), and on the envelopes every round seal. A seal is only what really has a ring of the right size around it: folds, edges and address lines
 * of the envelopes were taken for seals by the first version of this bot, and it stamped them.
 */
final class PostEyes {
    static final int OPEN = 0, STAMPED = 1, BOMB = 2;
    byte[] buf; int rs, ps, w, h;
    boolean ok, dim, up; int top = -1; double stampX;                           // beam found; dark veil of the start screen; stamp at rest; first row of the orange; middle of the beam
    int n; final double[] x = new double[8], y = new double[8], r = new double[8], mark = new double[8], sure = new double[8]; final int[] kind = new int[8];      // seals; mark: how far the print is off the middle

    private double f = 1;                                                       // size against a picture 540 wide
    private int o(int X, int Y) { return Y * rs + X * ps; }
    private static boolean orange(int r, int g, int b) { return r > 50 && r * 5 > b * 8 && g * 20 > r * 13 && g * 20 < r * 17; }

    boolean look() {
        ok = false; n = 0; f = w / 540.0; if (top < 0 || !beam(top - 3, top + 4)) { top = -1; if (!beam((int) (0.24 * h), (int) (0.46 * h))) return false; }
        // middle of the beam: both ends of the orange, over some rows above the red button
        double s = 0; int m = 0; long light = 0; int cx = w / 2;
        for (int q = 2; q <= 9; q++) {
            int Y = top + (int) Math.round(q * f), a = -1, b = -1; int[] e = ends; if (!run(Y, e)) continue; a = e[0]; b = e[1]; double l = edge(a, Y, -1), z = edge(b, Y, 1); if (z - l < 0.40 * w || z - l > 0.56 * w) continue; s += (l + z) / 2; m++;
        }
        if (m < 3) return false; stampX = s / m; ok = true; int p = o((int) (0.04 * w), Math.min(h - 1, top + (int) (300 * f))); light = (buf[p] & 255) + (buf[p + 1] & 255) + (buf[p + 2] & 255); dim = light < 330;
        int hx = (int) Math.round(stampX), hy = top + (int) Math.round(190 * f); p = o(Math.max(0, Math.min(w - 1, hx)), Math.min(h - 1, hy)); up = Math.min(buf[p] & 255, Math.min(buf[p + 1] & 255, buf[p + 2] & 255)) > (dim ? 45 : 170);
        if (!dim) seals(); return true;
    }
    private final int[] ends = new int[2];
    private boolean run(int Y, int[] e) {
        if (Y < 0 || Y >= h) return false; int a = -1, best = 0; for (int X = 0; X <= w; X++) { boolean on = false; if (X < w) { int p = o(X, Y); on = orange(buf[p] & 255, buf[p + 1] & 255, buf[p + 2] & 255); } if (on) { if (a < 0) a = X; } else if (a >= 0) { if (X - a > best) { best = X - a; e[0] = a; e[1] = X - 1; } a = -1; } } return best > 0.36 * w;
    }
    /** Where the brightness is half way between the orange and the dark frame. */
    private double edge(int X, int Y, int d) { int in = Math.max(0, Math.min(w - 1, X - 4 * d)), out = Math.max(0, Math.min(w - 1, X + 5 * d)); double hi = buf[o(in, Y)] & 255, lo = buf[o(out, Y)] & 255, half = (hi + lo) / 2; double last = hi; for (int q = in + d; q != out + d; q += d) { double v = buf[o(q, Y)] & 255; if (v < half) return q - d * (half - v) / Math.max(1, last - v); last = v; } return X; }
    private boolean beam(int y0, int y1) {
        int hit = 0; for (int Y = Math.max(0, y0); Y < Math.min(h, y1); Y++) { int c = 0; for (int X = (int) (0.06 * w); X < 0.94 * w; X += 4) { int p = o(X, Y); if (orange(buf[p] & 255, buf[p + 1] & 255, buf[p + 2] & 255)) c++; } if (c * 4 > 0.38 * w) { if (++hit == 2) { top = Y - 1; return true; } } else hit = 0; } return false;
    }

    // ---------- the seals ----------
    private static final int A = 48, PAD = 60, HALF = 50; private byte[] ink; private int iw; private final int[][] off = new int[3][A]; private final float[] sc = new float[2048], scy = new float[2048]; private int lastW = 0;
    private int least(int X, int Y) { int p = o(X, Y); return Math.min(buf[p] & 255, Math.min(buf[p + 1] & 255, buf[p + 2] & 255)); }
    private double low = 0; private int lows = 0;                               // the seals sit this much lower than expected
    double sealRow() { return top + 445.5 * f + low; }
    private void seals() {
        int cy = (int) Math.round(sealRow()), hh = 2 * HALF + 1; iw = w + 2 * PAD; if (ink == null || lastW != w) { ink = new byte[iw * hh]; lastW = w; for (int k = 0; k < 3; k++) for (int a = 0; a < A; a++) { double q = (36.4 + 1.6 * k) * f, g = 2 * Math.PI * a / A; off[k][a] = (int) Math.round(q * Math.sin(g)) * iw + (int) Math.round(q * Math.cos(g)); } }
        if (cy + HALF >= h || cy - HALF < 0) return; java.util.Arrays.fill(ink, (byte) 0);
        for (int j = 1; j < hh - 1; j++) { int p = o(0, cy - HALF + j), q = j * iw + PAD; for (int X = 0; X < w; X++, p += ps, q++) if ((buf[p + 2] & 255) < 168 || (buf[p + 1] & 255) < 168 || (buf[p] & 255) < 168) { ink[q] = 1; ink[q - 1] = 1; ink[q + 1] = 1; ink[q - iw] = 1; ink[q + iw] = 1; } }
        int x0 = (int) (26 * f), x1 = w - x0, reach = lows < 12 ? 8 : 2; for (int X = x0; X < x1; X += 2) {
            float best = 0; int by = 0; for (int dy = -reach; dy <= reach; dy += 2) for (int k = 0; k < 3; k++) { int b = (HALF + dy) * iw + PAD + X, c = 0; int[] of = off[k]; for (int a = 0; a < A; a += 4) c += ink[b + of[a]]; if (c < 5) continue; for (int a = 1; a < A; a++) if ((a & 3) != 0) c += ink[b + of[a]]; if (c > best) { best = c; by = dy; } }
            int vis = A; double q = 38 * f; if (X < q || X > w - q) { double z = Math.acos(Math.max(-1, Math.min(1, (X < q ? X : w - X) / q))); vis = (int) Math.round(A * (1 - z / Math.PI)); } sc[X] = best / vis; scy[X] = by;
        }
        bombs(cy); while (n < 8) {
            int bx = -1; float b = 0.58f; for (int X = x0; X < x1; X += 2) if (sc[X] > b) { b = sc[X]; bx = X; } if (bx < 0) break; int cut = (int) (52 * f); float by = scy[bx]; for (int X = Math.max(x0, bx - cut - (bx - cut - x0 & 1)); X <= Math.min(x1 - 1, bx + cut); X++) sc[X] = 0;
            boolean near = false; for (int i = 0; i < n; i++) if (kind[i] == BOMB && Math.abs(x[i] - bx) < 60 * f) near = true; if (!near && fit(bx, cy + by)) { x[n] = fx; y[n] = fy; r[n] = fr; sure[n] = b; sort(n); n++; if (lows < 12 && b > 0.62f) { lows++; low += (fy - sealRow()) / lows; } }
        }
    }
    /** Orange discs. */
    private void bombs(int cy) {
        int a = -1, b = -1, gap = (int) (56 * f); int ry = (int) (24 * f); for (int X = 0; X <= w + gap && n < 8; X += 2) {
            int c = 0; if (X < w) for (int Y = cy - ry; Y <= cy + ry; Y += 3) { int p = o(X, Y); if ((buf[p] & 255) > 190 && orange(buf[p] & 255, buf[p + 1] & 255, buf[p + 2] & 255)) c++; }
            if (c >= 3) { if (a < 0) a = X; b = X; } else if (a >= 0 && X - b > gap) { if (b - a > 30 * f) { x[n] = a < 4 ? b - 38 * f : b > w - 5 ? a + 38 * f : (a + b) / 2.0; y[n] = cy; r[n] = 42 * f; sure[n] = 1; mark[n] = 0; kind[n++] = BOMB; } a = -1; }
        }
    }
    private double fx, fy, fr; private int dash; private final int[] dark = new int[72]; private int nd;
    /** Middle of the ring to a fraction of a pixel: the darkest point in every direction, then the circle that fits best. */
    private boolean fit(double X, double Y) {
        double R = 38 * f; for (int it = 0; it < 4; it++) {
            double a11 = 0, a12 = 0, a13 = 0, a22 = 0, a23 = 0, a33 = 0, b1 = 0, b2 = 0, b3 = 0; int m = 0; nd = 0; double wide = it == 0 ? 6 * f : it == 1 ? 4 * f : 3 * f;
            for (int a = 0; a < 72; a++) {
                double g = a * Math.PI / 36, c = Math.cos(g), s = Math.sin(g), sum = 0, mom = 0; int min = 255, max = 0; for (double q = -wide; q <= wide + 0.01; q += 1) { int ix = (int) Math.round(X + (R + q) * c), iy = (int) Math.round(Y + (R + q) * s); if (ix < 0 || iy < 0 || ix >= w || iy >= h) { max = 0; break; } int v = least(ix, iy); if (v < min) min = v; if (v > max) max = v; val[(int) Math.round(q + wide)] = v; }
                if (max - min < 45 || max < 150) continue; int k = 0; for (double q = -wide; q <= wide + 0.01; q += 1) { double v = max - val[k++] - 0.35 * (max - min); if (v > 0) { sum += v; mom += v * q; } } double e = mom / sum; if (it > 1 && Math.abs(e) > 1.8 * f) continue; m++; dark[nd++] = min;
                a11 += c * c; a12 += c * s; a13 += c; a22 += s * s; a23 += s; a33 += 1; b1 += c * e; b2 += s * e; b3 += e;
            }
            if (m < 16) return false; double d = a11 * (a22 * a33 - a23 * a23) - a12 * (a12 * a33 - a23 * a13) + a13 * (a12 * a23 - a22 * a13); if (Math.abs(d) < 1e-6) return false;
            X += (b1 * (a22 * a33 - a23 * a23) - a12 * (b2 * a33 - a23 * b3) + a13 * (b2 * a23 - a22 * b3)) / d; Y += (a11 * (b2 * a33 - b3 * a23) - b1 * (a12 * a33 - a23 * a13) + a13 * (a12 * b3 - b2 * a13)) / d; R += (a11 * (a22 * b3 - a23 * b2) - a12 * (a12 * b3 - b2 * a13) + b1 * (a12 * a23 - a22 * a13)) / d;
            R = Math.max(33 * f, Math.min(44 * f, R));
        }
        java.util.Arrays.sort(dark, 0, nd); dash = dark[nd / 2]; fx = X; fy = Y; fr = R; return true;
    }
    private final int[] val = new int[64];
    /** Open seal or one that has been stamped? The ring of an open one is dark and its sign pale; after the stamp it is the other way round. */
    private void sort(int i) {
        int cx = (int) Math.round(x[i]), cy = (int) Math.round(y[i]), solid = 0; double sum = 0, cnt = 0; int rx = (int) (84 * f), ry = (int) (34 * f); double r1 = r[i] - 4.5 * f, r2 = r[i] + 4.5 * f;
        for (int Y = cy - ry; Y <= cy + ry; Y += 2) { if (Y < 0 || Y >= h) continue; for (int X = Math.max(0, cx - rx); X <= Math.min(w - 1, cx + rx); X += 2) {
            int p = o(X, Y), R = buf[p] & 255, G = buf[p + 1] & 255, B = buf[p + 2] & 255, mn = Math.min(R, Math.min(G, B)), mx = Math.max(R, Math.max(G, B)); if (mn > 92 || mx - mn < 35) continue; double d = Math.sqrt((X - x[i]) * (X - x[i]) + (Y - y[i]) * (Y - y[i])); sum += X - x[i]; cnt++; if (d < r1 || d > r2) solid++;
        } }
        if (solid * 4 > 200 * f * f && dash > 105) { kind[i] = STAMPED; mark[i] = sum / cnt; } else { kind[i] = OPEN; mark[i] = 0; } ring[i] = dash;
    }
    final int[] ring = new int[8];
}
