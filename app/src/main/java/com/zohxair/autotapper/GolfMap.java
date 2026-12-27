package com.zohxair.autotapper;

/** The course of "Speedgolf 2" seen from above, measured from a recording (the camera is 10 above the grass), and the game's camera. */
final class GolfMap {
    /** Inner edges of the walls. SIDE +1: outside is on the left when walking along, -1: on the right. */
    static double[][] RUN = {
        {2.192, 8.389, -1.764, 9.006, -0.905, 14.530},
        {-0.386, 17.063, 1.681, 19.271, 4.922, 21.561, 6.095, 24.234, 6.532, 27.096, 6.104, 28.963, 4.160, 32.064, -0.830, 35.607, -2.840, 37.714, -2.576, 39.429, 1.974, 42.559},
        {2.370, 45.635, 2.917, 46.800, 4.319, 48.392, 8.065, 50.617, 10.435, 53.134, 10.850, 55.968, 10.320, 58.920, 2.960, 63.702, 2.121, 65.531, 3.208, 67.084, 7.467, 69.191},
        {2.209, 8.359, 3.066, 13.862},
        {3.458, 16.387, 5.697, 18.880, 9.636, 21.043, 11.994, 23.400, 12.395, 25.987, 10.750, 28.025, 7.241, 31.309, 2.236, 34.866, 1.214, 36.947, 1.504, 38.851, 2.674, 40.527, 3.879, 42.598},
        {4.468, 45.360, 5.671, 46.631, 16.513, 52.284, 16.906, 54.980, 14.649, 58.008, 9.787, 60.554, 6.737, 62.883, 6.346, 64.904, 7.572, 66.669, 11.980, 68.671},
        {7.423, 71.046, 7.718, 72.930, 8.653, 73.625, 11.488, 73.202, 12.164, 72.283, 11.984, 71.062}};
    static int[] SIDE = {1, 1, 1, -1, -1, -1, 1};
    static final double THICK = 0.33, TOP = 0.15, H = 10, TILT = Math.toRadians(40.105), CT = Math.cos(TILT), ST = Math.sin(TILT);
    static final double SX = 0.35, SY = 9.35, HX = 9.76, HY = 71.63, HR = 0.35, BALL = 0.11;                 // tee, hole, ball
    static final double[] BUMP = {9.26, 25.20, 0.69, 4.84, 66.05, 0.50};                                     // round bumpers: middle and radius
    /** The sliding pill: middle at a time after the first hit. */
    static double pillX(double t) { return -0.631 + 0.908 * Math.sin(2 * Math.PI * t / 4.24); } static double pillY(double x) { return 38.008 - 0.1382 * x; } static final double PILL = 0.50, PR = 0.20;
    static final double BX = 13.72, BY = 54.09, BL = 2.0, BR = 0.20; static double bar(double t) { return Math.toRadians(4.6 - 51.57 * t); }
    // points in the middle of the wall tops, with the direction outwards (for the eyes)
    static double[] px, py, nx, ny; static int[] pr; static int n;
    static void build(double step) {
        java.util.ArrayList<double[]> L = new java.util.ArrayList<>();
        for (int r = 0; r < RUN.length; r++) { double[] v = RUN[r]; for (int i = 0; i + 3 < v.length; i += 2) { double dx = v[i + 2] - v[i], dy = v[i + 3] - v[i + 1], l = Math.hypot(dx, dy); dx /= l; dy /= l; double ox = -dy * SIDE[r], oy = dx * SIDE[r]; int k = Math.max(1, (int) Math.round((l - 0.3) / step)); for (int j = 0; j < k; j++) { double q = 0.15 + (l - 0.3) * (j + 0.5) / k; L.add(new double[]{v[i] + dx * q + ox * THICK / 2, v[i + 1] + dy * q + oy * THICK / 2, ox, oy, r * 100 + i / 2}); } } }
        n = L.size(); px = new double[n]; py = new double[n]; nx = new double[n]; ny = new double[n]; pr = new int[n]; for (int i = 0; i < n; i++) { double[] q = L.get(i); px[i] = q[0]; py[i] = q[1]; nx[i] = q[2]; ny[i] = q[3]; pr[i] = (int) q[4]; }
    }
    // ---------- distances ----------
    static final double X0 = -3.6, Y0 = 8, X1 = 18, Y1 = 74.4, G = 0.1; static final int GW = (int) ((X1 - X0) / G) + 1, GH = (int) ((Y1 - Y0) / G) + 1; static float[] wall, far; static double[][] SEG; static int bridgeA, bridgeB; static volatile boolean ready;
    /** Distance to the nearest wall, edge or bumper for every place, and the way still to go to the hole. */
    static void grid(double keep) {
        java.util.ArrayList<double[]> S = new java.util.ArrayList<>(); for (double[] v : RUN) for (int i = 0; i + 3 < v.length; i += 2) S.add(new double[]{v[i], v[i + 1], v[i + 2], v[i + 3]});
        double[][] join = {{-0.905, 14.532, -0.72, 14.6}, {-0.72, 14.6, -0.36, 16.6}, {-0.36, 16.6, -0.399, 17.075}, {end(3, 0), end(3, 1), 2.95, 14.0}, {2.95, 14.0, 3.28, 15.9}, {3.28, 15.9, RUN[4][0], RUN[4][1]}, {end(2, 0), end(2, 1), 7.62, 69.45}, {7.62, 69.45, 7.7, 71.0}, {7.7, 71.0, RUN[6][0], RUN[6][1]}, {end(5, 0), end(5, 1), 11.75, 69.0}, {11.75, 69.0, 11.9, 70.8}, {11.9, 70.8, end(6, 0), end(6, 1)}}; for (double[] j : join) S.add(j);
        bridgeA = S.size(); S.add(new double[]{end(1, 0), end(1, 1), RUN[2][0], RUN[2][1]}); S.add(new double[]{end(4, 0), end(4, 1), RUN[5][0], RUN[5][1]}); bridgeB = S.size(); SEG = S.toArray(new double[0][]);
        float[] w = new float[GW * GH]; for (int j = 0; j < GH; j++) for (int i = 0; i < GW; i++) { double x = X0 + i * G, y = Y0 + j * G, d = 9; for (double[] s : SEG) { if (Math.min(s[1], s[3]) - d > y || Math.max(s[1], s[3]) + d < y) continue; double q = seg(x, y, s[0], s[1], s[2], s[3]); if (q < d) d = q; } for (int k = 0; k < BUMP.length; k += 3) d = Math.min(d, Math.max(0, Math.hypot(x - BUMP[k], y - BUMP[k + 1]) - BUMP[k + 2])); w[j * GW + i] = (float) d; }
        // way to the hole: spreading out from the hole, places close to a wall cost more
        float[] f = new float[GW * GH]; java.util.Arrays.fill(f, 1e9f); int h0 = (int) Math.round((HY - Y0) / G) * GW + (int) Math.round((HX - X0) / G); f[h0] = 0; int[] dx = {1, 0, -1, 0, 1, 1, -1, -1, 2, 1, -1, -2, -2, -1, 1, 2, 3, 1, -1, -3, -3, -1, 1, 3, 3, 2, -2, -3, -3, -2, 2, 3}, dy = {0, 1, 0, -1, 1, -1, 1, -1, 1, 2, 2, 1, -1, -2, -2, -1, 1, 3, 3, 1, -1, -3, -3, -1, 2, 3, 3, 2, -2, -3, -3, -2};
        java.util.PriorityQueue<long[]> Q = new java.util.PriorityQueue<>(4096, (a, b) -> Long.compare(a[0], b[0])); Q.add(new long[]{0, h0});
        while (!Q.isEmpty()) { long[] q = Q.poll(); int c = (int) q[1]; double d = q[0] / 1e6; if (d > f[c] + 1e-4) continue; int ci = c % GW, cj = c / GW; for (int k = 0; k < dx.length; k++) { int i = ci + dx[k], j = cj + dy[k]; if (i < 0 || j < 0 || i >= GW || j >= GH) continue; int e = j * GW + i; double a = Math.min(w[e], w[c]); int m = (cj + j) / 2 * GW + (ci + i) / 2; a = Math.min(a, w[m]); if (a < 0.13) continue; double cost = Math.hypot(dx[k], dy[k]) * G * (a < keep ? 1 + 3 * (keep - a) / keep : 1); double g = d + cost; if (g < f[e] - 1e-5) { f[e] = (float) g; Q.add(new long[]{(long) (g * 1e6), e}); } } }
        // inside only: whatever the spreading has not reached stays far away
        wall = w; far = f; ready = true;
    }
    private static double end(int r, int k) { double[] v = RUN[r]; return v[v.length - 2 + k]; }
    static double seg(double x, double y, double ax, double ay, double bx, double by) { double dx = bx - ax, dy = by - ay, q = ((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy); q = q < 0 ? 0 : q > 1 ? 1 : q; double ex = x - ax - q * dx, ey = y - ay - q * dy; return Math.sqrt(ex * ex + ey * ey); }
    static double wall(double x, double y) { return pick(wall, x, y, 0); }
    /** Way still to go from here; 1e8 and more: not on the course. */
    static double far(double x, double y) { return pick(far, x, y, 1e9); }
    /** Is this place on the course (also close to a wall)? */
    static boolean on(double x, double y) { int i = (int) Math.round((x - X0) / G), j = (int) Math.round((y - Y0) / G); for (int b = -3; b <= 3; b++) for (int a = -3; a <= 3; a++) { int p = i + a, q = j + b; if (p >= 0 && q >= 0 && p < GW && q < GH && far[q * GW + p] < 1e6) return true; } return false; }
    private static double pick(float[] m, double x, double y, double out) { double u = (x - X0) / G, v = (y - Y0) / G; int i = (int) u, j = (int) v; if (u < 0 || v < 0 || i >= GW - 1 || j >= GH - 1) return out; double p = u - i, q = v - j; int o = j * GW + i; float a = m[o], b = m[o + 1], c = m[o + GW], d = m[o + GW + 1]; if (out > 1 && (a > 1e8 || b > 1e8 || c > 1e8 || d > 1e8)) return Math.min(Math.min(a, b), Math.min(c, d)); return (a * (1 - p) + b * p) * (1 - q) + (c * (1 - p) + d * p) * q; }
}
