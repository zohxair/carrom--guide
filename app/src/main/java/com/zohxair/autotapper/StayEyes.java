package com.zohxair.autotapper;

/**
 * Eyes of the bot for "Stay In": finds the big ring (the circle that has to be followed) and the small ring around the finger, both to a fraction of a
 * pixel. Every picture is searched afresh: rows and columns are scanned for thin bright lines, the points found that way are put together to circles.
 */
final class StayEyes {
    byte[] buf; int rs, ps, w, h;                                               // picture, half the size of the screen
    boolean ok, dim, finger; double x, y, r, miss; int hits;                    // big ring; dim: start screen (dark veil); miss: mean distance of the points from the circle
    double fx, fy; int fHits;                                                   // ring around the finger
    static final double FINGER = 0.0644;                                        // its radius, in picture widths

    private static final int MAX = 1200; private final float[] px = new float[MAX], py = new float[MAX]; private final boolean[] used = new boolean[MAX]; private int n;
    private int seed = 12345; private int rnd(int k) { seed = seed * 1103515245 + 12345; return (seed >>> 8) % k; }
    private int g(int o) { return buf[o + 1] & 0xff; }                          // green tells the white lines best from orange, pink and violet
    int top() { return (int) (0.307 * h); }
    int bottom() { return Math.min(h - 6, (int) (0.992 * h)); }

    /** Thin lines that are brighter than both sides. */
    private void scan(int bright, int step, int least) {
        n = 0; int y0 = top(), y1 = bottom(), D = 5;
        for (int y = y0; y < y1; y += 6) {
            int o = y * rs + D * ps; for (int x = D; x < w - D; x++, o += ps) {
                int c = g(o); if (c < bright || c > least * 4 && bright < 100) continue; if (c < g(o - ps) || c <= g(o + ps)) { if (c != g(o - ps) || c < g(o + ps)) continue; }
                int a = g(o - D * ps), b = g(o + D * ps); if (c - a < step || c - b < step) continue;
                double s = 0, m = 0, base = Math.max(a, b); for (int k = -4; k <= 4; k++) { double v = g(o + k * ps) - base; if (v > 0) { s += v; m += v * k; } } if (n < MAX && s > 0) { px[n] = (float) (x + m / s); py[n++] = y; } x += 3; o += 3 * ps;
            }
        }
        for (int x = D; x < w - D; x += 6) {
            int o = y0 * rs + x * ps; for (int y = y0; y < y1; y++, o += rs) {
                int c = g(o); if (c < bright || c > least * 4 && bright < 100) continue; if (c < g(o - rs) || c <= g(o + rs)) { if (c != g(o - rs) || c < g(o + rs)) continue; }
                int a = g(o - D * rs), b = g(o + D * rs); if (c - a < step || c - b < step) continue;
                double s = 0, m = 0, base = Math.max(a, b); for (int k = -4; k <= 4; k++) { double v = g(o + k * rs) - base; if (v > 0) { s += v; m += v * k; } } if (n < MAX && s > 0) { px[n] = x; py[n++] = (float) (y + m / s); } y += 3; o += 3 * rs;
            }
        }
    }

    private double cx, cy, cr, cMiss; private int cHits;
    /** The circle with a radius between r0 and r1 that most of the unused points lie on. */
    private boolean circle(double r0, double r1, int need, int tries) {
        int m = 0; for (int i = 0; i < n; i++) if (!used[i]) idx[m++] = i; if (m < need) return false; int best = 0; double bx = 0, by = 0, br = 0;
        for (int q = 0; q < tries; q++) {
            int i = idx[rnd(m)], j = idx[rnd(m)], k = idx[rnd(m)]; double ax = px[j] - px[i], ay = py[j] - py[i], ex = px[k] - px[i], ey = py[k] - py[i], d = 2 * (ax * ey - ay * ex); if (Math.abs(d) < 300) continue;
            double a2 = ax * ax + ay * ay, e2 = ex * ex + ey * ey, ux = (ey * a2 - ay * e2) / d, uy = (ax * e2 - ex * a2) / d, rr = Math.sqrt(ux * ux + uy * uy); if (rr < r0 || rr > r1) continue; double ox = px[i] + ux, oy = py[i] + uy;
            int c = 0; double lo = (rr - 1.7) * (rr - 1.7), hi = (rr + 1.7) * (rr + 1.7); for (int s = 0; s < m; s++) { double dx = px[idx[s]] - ox, dy = py[idx[s]] - oy, z = dx * dx + dy * dy; if (z > lo && z < hi) c++; }
            if (c > best) { best = c; bx = ox; by = oy; br = rr; if (c > 0.8 * m) break; }
        }
        if (best < need) return false;
        for (int it = 0; it < 4; it++) {                                        // closest circle to the points, in the end only to those within one pixel
            double tol = it == 0 ? 2.2 : it == 1 ? 1.6 : 1.1, a = 0, b = 0, c = 0, sxx = 0, sxy = 0, syy = 0, sx = 0, sy = 0, ab = 0; int k = 0;
            for (int s = 0; s < m; s++) { double dx = px[idx[s]] - bx, dy = py[idx[s]] - by, d = Math.sqrt(dx * dx + dy * dy), e = d - br; if (Math.abs(e) > tol || d < 1) continue; double ux = dx / d, uy = dy / d; sxx += ux * ux; sxy += ux * uy; syy += uy * uy; sx += ux; sy += uy; a += ux * e; b += uy * e; c += e; ab += Math.abs(e); k++; }
            if (k < need) return false;
            // three equations for the shift of the middle and the change of the radius
            double A = sxx, B = sxy, C = sx, E = syy, F = sy, G = k, det = A * (E * G - F * F) - B * (B * G - F * C) + C * (B * F - E * C); if (Math.abs(det) < 1e-6) return false;
            double dx = (a * (E * G - F * F) - B * (b * G - F * c) + C * (b * F - E * c)) / det, dy = (A * (b * G - c * F) - a * (B * G - F * C) + C * (B * c - b * C)) / det, dr = (A * (E * c - F * b) - B * (B * c - b * C) + a * (B * F - E * C)) / det;
            bx += dx; by += dy; br += dr; cHits = k; cMiss = ab / k;
        }
        if (br < r0 - 1 || br > r1 + 1) return false; cx = bx; cy = by; cr = br; return true;
    }
    private final int[] idx = new int[MAX];

    /** Looks for the big ring; near is its last known radius (0: unknown). */
    boolean look(double near) {
        ok = finger = false; double lo = near > 0 ? Math.max(0.02 * w, near - 3) : 0.10 * w, hi = near > 0 ? near + 3 : 0.215 * w; dim = false;
        scan(165, 45, 255); if (!big(lo, hi) && !(near > 0.08 * w && big(0.075 * w, 0.215 * w))) { scan(48, 14, 33); dim = true; if (!big(0.17 * w, 0.215 * w)) { dim = false; return false; } }
        ok = true; x = cx; y = cy; r = cr; hits = cHits; miss = cMiss; if (dim) return true;
        double rf = FINGER * w; for (int i = 0; i < n; i++) { double dx = px[i] - x, dy = py[i] - y, d = Math.sqrt(dx * dx + dy * dy); used[i] = Math.abs(d - r) < 3 || d > r + rf + 3; }
        if (circle(rf - 1.6, rf + 1.6, 9, 90)) { finger = true; fx = cx; fy = cy; fHits = cHits; }
        return true;
    }
    private boolean big(double lo, double hi) { if (n < 16) return false; java.util.Arrays.fill(used, 0, n, false); if (!circle(lo, hi, 14, 140)) return false; return cHits > 0.30 * cr && cMiss < 0.7; }
}
