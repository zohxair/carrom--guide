package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Lane racer ("Swipe or tap sides to switch lanes"): finds the road (it curves, so per row), the three lanes,
 * the green car and every other car, works out how soon each lane gets blocked, and moves to the clearest lane
 * early. Coordinates are capture pixels (half the screen).
 */
public class CarBrain {
    static final long MS = 1_000_000L;
    byte[] px; int rs, ps, w, h;

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    static int R(int c) { return c >> 16 & 0xff; }
    static int G(int c) { return c >> 8 & 0xff; }
    static int B(int c) { return c & 0xff; }
    static boolean asphalt(int c) {
        int r = R(c), g = G(c), b = B(c);
        return r > 38 && r < 85 && g > 26 && g < 64 && b > 26 && b < 66 && r >= g && Math.abs(g - b) < 14;
    }
    static boolean dash(int c) { int r = R(c), g = G(c), b = B(c); return r > 200 && g > 190 && b > 110 && b < 185 && r - b > 50; }
    static boolean green(int c) { int r = R(c), g = G(c), b = B(c); return g > 140 && g > r + 60 && b > 90 && g > b + 15; }

    // ---------- road ----------
    int yTop, yBot;                     // rows with road
    float[] left, right;                // road edges per row (may be off screen, extrapolated)
    boolean roadOk;
    float wa, wb, y0;                   // width(y) = wa + wb*(y - yTop); width 0 at y0

    void road() {
        if (left == null || left.length != h) { left = new float[h]; right = new float[h]; }
        // horizon: first row from 0.45h with a run of asphalt
        yTop = -1;
        for (int y = (int) (h * 0.45f); y < h * 0.85f; y += 2) {
            int n = 0;
            for (int x = 0; x < w; x += 4) if (asphalt(rgb(x, y))) n++;
            if (n >= 6) { yTop = y; break; }
        }
        roadOk = false;
        if (yTop < 0) return;
        // bottom: just above the purple band at the bottom of the screen
        yBot = h - 3;
        while (yBot > yTop + 40) { int c = rgb(w / 2, yBot); if (B(c) > R(c) + 25 && B(c) > 110) yBot -= 2; else break; }
        yBot -= 4;
        // lane lines: the two dashed yellow lines. Collect dash pieces, split them left/right of the middle of
        // the asphalt, and fit each line as a gentle curve x = p0 + p1 t + p2 t^2 (t = rows below the horizon)
        // dash pieces (row, centre x)
        nPts = 0;
        float mid = Float.NaN;
        for (int y = yTop + 2; y <= yBot; y += 2) {
            int l = -1, r = -1;
            for (int x = 0; x < w; x += 2) if (asphalt(rgb(x, y))) { l = x; break; }
            for (int x = w - 1; x >= 0; x -= 2) if (asphalt(rgb(x, y))) { r = x; break; }
            if (l > 1 && r < w - 2 && r > l) mid = (l + r) / 2f;
            else if (Float.isNaN(mid)) mid = w / 2f;
            int x = 0;
            while (x < w && nPts < ptY.length) {
                if (!dash(rgb(x, y))) { x++; continue; }
                int x0 = x;
                while (x < w && dash(rgb(x, y))) x++;
                int wd = x - x0;
                if (wd < 2 || wd > 40 * w / 540) continue;
                ptY[nPts] = y; ptX[nPts] = (x0 + x - 1) / 2f; ptMid[nPts] = mid; nPts++;
            }
        }
        // assign to the left/right line: by the last fit if we have one, else by the middle of the road. If the
        // fit from the last lines fails or looks wrong, start fresh from the middle split.
        boolean havePrev = lineOk[0] && lineOk[1] && prevTop >= 0 && Math.abs(prevTop - yTop) < 6;
        boolean good = havePrev && fitLines(true);
        if (!good) { lineOk[0] = lineOk[1] = false; good = fitLines(false); }
        if (!good) { lineOk[0] = lineOk[1] = false; return; }
        prevTop = yTop;
        if (!lineOk[0] || !lineOk[1]) return;
        for (int y = yTop; y <= yBot; y++) {
            float t = y - yTop;
            float b1 = lineAt(0, t), b2 = lineAt(1, t);
            float lw = b2 - b1;
            left[y] = b1 - lw; right[y] = b2 + lw;
        }
        float lwTop = right[yTop] - left[yTop], lwBot = right[yBot] - left[yBot];
        if (lwBot <= lwTop + 20) return;
        wb = (lwBot - lwTop) / (yBot - yTop); wa = lwTop;
        y0 = yTop - wa / wb;
        roadOk = true;
    }

    float[][] lineC = new float[2][3];
    final float[] ptY = new float[600], ptX = new float[600], ptMid = new float[600];
    int nPts, prevTop = -1;
    private boolean fitLines(boolean usePrev) {
        float[][] save = {lineC[0].clone(), lineC[1].clone()};
        boolean any = false;
        for (int it = 0; it < 3; it++) {
            double[][] A = new double[5][6];
            int n = 0, nl = 0, nr = 0;
            for (int i = 0; i < nPts; i++) {
                float t = ptY[i] - yTop;
                int side;
                if (usePrev || it > 0) {
                    float d0_ = Math.abs(ptX[i] - lineAt(0, t)), d1 = Math.abs(ptX[i] - lineAt(1, t));
                    side = d0_ < d1 ? 0 : 1;
                    float lw = Math.abs(lineAt(1, t) - lineAt(0, t));
                    if (Math.min(d0_, d1) > Math.max(8f, lw * (it == 2 ? 0.15f : 0.35f))) continue;
                } else side = ptX[i] < ptMid[i] ? 0 : 1;
                double sg = side == 0 ? -1 : 1;
                double[] f = {1, t, 1.0 / (t + d0), sg, sg * t};
                for (int r = 0; r < 5; r++) { for (int c = 0; c < 5; c++) A[r][c] += f[r] * f[c]; A[r][5] += f[r] * ptX[i]; }
                n++; if (side == 0) nl++; else nr++;
            }
            if (n < 10 || nl < 3 || nr < 3) break;
            double[] sol = solveN(A, 5);
            if (sol == null) break;
            // sanity: the lines spread apart downwards and the lanes are a sane width at the bottom
            double sBot = sol[3] + sol[4] * (yBot - yTop);
            if (sol[4] <= 0.02 || sol[3] <= 0 || sBot < w * 0.08 || sBot > w * 0.45) break;
            lineC[0] = new float[]{(float) (sol[0] - sol[3]), (float) (sol[1] - sol[4]), (float) sol[2]};
            lineC[1] = new float[]{(float) (sol[0] + sol[3]), (float) (sol[1] + sol[4]), (float) sol[2]};
            any = true;
        }
        if (!any) { lineC[0] = save[0]; lineC[1] = save[1]; return false; }
        if (lineC[1][1] > 0.05f) d0 = Math.max(40f, Math.min(500f, (lineC[1][0] - lineC[0][0]) / (lineC[1][1] - lineC[0][1])));
        lineOk[0] = lineOk[1] = true;
        return true;
    }

    float d0 = 150f;              // rows from the top of the road up to where the lane lines meet (learned)
    float lineAt(int k, float t) { return lineC[k][0] + lineC[k][1] * t + lineC[k][2] / (t + d0); }
    final boolean[] lineOk = new boolean[2];

    static double[] solveN(double[][] M, int n) {
        for (int c = 0; c < n; c++) {
            int p = c;
            for (int r = c + 1; r < n; r++) if (Math.abs(M[r][c]) > Math.abs(M[p][c])) p = r;
            double[] tmp = M[c]; M[c] = M[p]; M[p] = tmp;
            if (Math.abs(M[c][c]) < 1e-9) return null;
            for (int r = 0; r < n; r++) if (r != c) { double f = M[r][c] / M[c][c]; for (int k = c; k <= n; k++) M[r][k] -= f * M[c][k]; }
        }
        double[] x = new double[n];
        for (int i = 0; i < n; i++) x[i] = M[i][n] / M[i][i];
        return x;
    }

    /** Solves a 3x3 system (rows a,b,c | d). */
    static double[] solve3(double a1, double b1, double c1, double d1, double a2, double b2, double c2, double d2, double a3, double b3, double c3, double d3) {
        double[][] M = {{a1, b1, c1, d1}, {a2, b2, c2, d2}, {a3, b3, c3, d3}};
        for (int c = 0; c < 3; c++) {
            int p = c;
            for (int r = c + 1; r < 3; r++) if (Math.abs(M[r][c]) > Math.abs(M[p][c])) p = r;
            double[] tmp = M[c]; M[c] = M[p]; M[p] = tmp;
            if (Math.abs(M[c][c]) < 1e-12) return null;
            for (int r = 0; r < 3; r++) if (r != c) { double f = M[r][c] / M[c][c]; for (int k = c; k < 4; k++) M[r][k] -= f * M[c][k]; }
        }
        return new double[]{M[0][3] / M[0][0], M[1][3] / M[1][1], M[2][3] / M[2][2]};
    }

    float laneX(int lane, float y) {
        int yi = Math.max(yTop, Math.min(yBot, Math.round(y)));
        return left[yi] + (right[yi] - left[yi]) * (lane + 0.5f) / 3f;
    }
    int laneOf(float x, float y) {
        int yi = Math.max(yTop, Math.min(yBot, Math.round(y)));
        float f = (x - left[yi]) / Math.max(1f, right[yi] - left[yi]);
        return Math.max(0, Math.min(2, (int) Math.floor(f * 3)));
    }

    // ---------- my car ----------
    boolean meSeen; float meX, meTop, meBot; int meLane;

    void me() {
        long sx = 0; int n = 0; meTop = h; meBot = 0;
        for (int y = (int) (h * 0.62f); y < yBot; y += 2)
            for (int x = 0; x < w; x += 2)
                if (green(rgb(x, y))) { sx += x; n++; if (y < meTop) meTop = y; if (y > meBot) meBot = y; }
        meSeen = n > 150;
        if (!meSeen) return;
        meX = (float) sx / n;
        meLane = laneOf(meX, (meTop + meBot) / 2);
    }

    // ---------- traffic ----------
    final float[] near = new float[3];      // bottom row of the nearest car ahead per lane (-1 = none)
    final boolean[] beside = new boolean[3];
    static boolean sand(int c) { int r = R(c), g = G(c), b = B(c); return r > 195 && g > 160 && g < 195 && b > 85 && b < 135; }
    private boolean carPx(int c) { return !asphalt(c) && !dash(c) && !green(c) && !sand(c); }

    void traffic() {
        for (int L = 0; L < 3; L++) {
            near[L] = -1; beside[L] = false;
            int yEnd = (int) (meSeen ? (L == meLane ? meTop - 3 : meBot) : yBot - 20);
            for (int y = Math.min(yEnd, yBot); y > yTop + 3; y -= 2) {
                float c = laneX(L, y), lw = (right[y] - left[y]) / 3f;
                int k = 0, n = 0;
                for (int i = -2; i <= 2; i++) {
                    int x = Math.round(c + i * lw * 0.13f);
                    if (x < 0 || x >= w) continue;
                    n++; if (carPx(rgb(x, y))) k++;
                }
                if (n >= 3 && k * 2 > n) {
                    // need 3 rows in a row to count (skip stray specks)
                    int ok = 1;
                    for (int dy = 2; dy <= 6 && y - dy > yTop; dy += 2) {
                        int kk = 0;
                        for (int i = -1; i <= 1; i++) { int x = Math.round(c + i * lw * 0.13f); if (x >= 0 && x < w && carPx(rgb(x, y - dy))) kk++; }
                        if (kk >= 2) ok++;
                    }
                    if (ok >= 3) {
                        near[L] = y;
                        if (meSeen && y > meTop - 6 * (h / 1170f)) beside[L] = true;
                        break;
                    }
                }
            }
        }
    }

    /** Depth-like distance: 1/(y - y0) grows towards the horizon. */
    float depth(float y) { return 1f / Math.max(1f, y - y0); }

    // ---------- decisions ----------
    static final int TR = 64;
    private final long[][] trT = new long[3][TR]; private final float[][] trD = new float[3][TR]; private final int[] trN = new int[3];
    private long prevT = 0;
    float rate = 0;                        // how fast depth gaps close (1/px per s), learned
    final float[] ttc = new float[3];
    long lastMove = 0; int targetLane = -1;
    float moveTime = 0.22f;                // a lane change takes about this long
    final StringBuilder log = new StringBuilder();
    private int logLines = 0;
    int frames = 0;
    synchronized void log(String s) {
        if (logLines > 6000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }

    void reset() { trN[0] = trN[1] = trN[2] = 0; lineOk[0] = lineOk[1] = false; prevTop = -1; prevT = 0; lastMove = 0; targetLane = -1; frames = 0; }

    /** -1 = tap left, +1 = tap right, 0 = nothing. */
    int onFrame(long ft, long t0) {
        road();
        if (!roadOk) return 0;
        me();
        if (!meSeen) return 0;
        traffic();
        frames++;
        float dMe = depth(meTop);
        // closing speed: follow the nearest car in each lane while it gets closer, fit its depth over ~0.4 s
        for (int L = 0; L < 3; L++) {
            float d = near[L] < 0 ? Float.NaN : depth(near[L]) - dMe;
            int n = trN[L];
            boolean same = !Float.isNaN(d) && n > 0 && !beside[L] && d < trD[L][(n - 1) % TR] * 1.15f + 2e-4f;
            if (!same) trN[L] = 0;
            if (!Float.isNaN(d) && !beside[L]) {
                int k = trN[L] % TR; trT[L][k] = ft; trD[L][k] = d; trN[L]++;
                int m = Math.min(trN[L], TR);
                long tl = ft, tf = ft;
                double sx = 0, sy = 0, sxx = 0, sxy = 0; int c = 0;
                for (int i = 0; i < m; i++) {
                    int j = (trN[L] - 1 - i) % TR;
                    if ((ft - trT[L][j]) > 450 * MS) break;
                    double t = (trT[L][j] - ft) / 1e9; tf = trT[L][j];
                    c++; sx += t; sy += trD[L][j]; sxx += t * t; sxy += t * trD[L][j];
                }
                double dd = c * sxx - sx * sx;
                if (c >= 12 && (tl - tf) > 250 * MS && dd > 1e-12) {
                    float r = (float) (-(c * sxy - sx * sy) / dd);
                    if (r > 0) rate = rate <= 0 ? r : rate + (r - rate) * 0.05f;
                }
            }
            ttc[L] = Float.isNaN(d) ? 99f : (beside[L] ? 0f : d / Math.max(1e-6f, rate));
        }
        prevT = ft;
        if (rate <= 0) return 0;
        // still moving to the lane we asked for?
        if (targetLane >= 0 && meLane != targetLane && ft - lastMove < (long) ((moveTime + 0.25f) * 1e9)) return 0;
        targetLane = -1;
        int c = meLane;
        float need = moveTime + 0.35f;                  // time we want in hand
        if (ttc[c] > need + 0.5f) return 0;            // fine where we are
        // best reachable lane: a neighbour, or the far lane through the middle
        int best = c; float bestT = ttc[c];
        for (int L = 0; L < 3; L++) {
            if (L == c) continue;
            boolean pass = true;
            for (int k = Math.min(c, L) + 1; k < Math.max(c, L); k++) if (ttc[k] < moveTime * 2 + 0.15f) pass = false;
            if (!pass || beside[L]) continue;
            float t = ttc[L] - (Math.abs(L - c) - 1) * moveTime;
            if (t > bestT + 0.15f) { bestT = t; best = L; }
        }
        if (best == c) return 0;
        int dir = best > c ? 1 : -1;
        targetLane = c + dir; lastMove = ft;
        log(String.format(Locale.US, "%d move %s (lane %d -> %d) ttc %.2f %.2f %.2f", (ft - t0) / MS, dir > 0 ? "RIGHT" : "LEFT",
                c, best, ttc[0], ttc[1], ttc[2]));
        return dir;
    }
}
