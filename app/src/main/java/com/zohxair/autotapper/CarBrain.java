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
    static boolean dash(int c) { int r = R(c), g = G(c), b = B(c); return r > 200 && g > 190 && b > 110 && b < r * 0.72f && g > r * 0.85f; }
    static boolean green(int c) { int r = R(c), g = G(c), b = B(c); return g > 140 && g > r + 60 && b > 90 && g > b + 15; }

    // ---------- road ----------
    int yTop, yBot;                     // rows with road
    float[] left, right;                // road edges per row (may be off screen, extrapolated)
    boolean roadOk;
    float wa, wb, y0;                   // width(y) = wa + wb*(y - yTop); width 0 at y0

    void road() {
        if (left == null || left.length != h) { left = new float[h]; right = new float[h]; L1 = new float[h]; L2 = new float[h]; rowL = new int[h + 2]; rowR = new int[h + 2]; }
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
                // a lane dash sits on bare road: asphalt just left and right of it (a car's beige parts don't)
                int xl = x0 - 4, xr = x + 3;
                if (xl < 0 || xr >= w || !asphalt(rgb(xl, y)) || !asphalt(rgb(xr, y))) continue;
                ptY[nPts] = y; ptX[nPts] = (x0 + x - 1) / 2f; ptMid[nPts] = mid; nPts++;
            }
        }
        // the two dashed lines have their dashes side by side, so most dash rows show both: each such pair gives
        // the middle of the road and the lane width at that row
        if (!pairs()) return;
        prevTop = yTop;
        for (int y = yTop; y <= yBot; y++) {
            float lw = L2[y] - L1[y];
            int x = Math.round(L1[y] - 0.18f * lw);
            while (x > 1 && !(edgePx(x, y) && edgePx(x - 1, y) && edgePx(x - 2, y))) x--;
            int xr = Math.round(L2[y] + 0.18f * lw);
            while (xr < w - 2 && !(edgePx(xr, y) && edgePx(xr + 1, y) && edgePx(xr + 2, y))) xr++;
            // no kerb found (at the very horizon): keep to the lanes
            if (x <= 1 || L1[y] - x > 1.6f * lw) x = Math.round(L1[y] - 1.25f * lw);
            if (xr >= w - 2 || xr - L2[y] > 1.6f * lw) xr = Math.round(L2[y] + 1.25f * lw);
            rowL[y] = x; rowR[y] = xr;
        }
        for (int y = yTop; y <= yBot; y++) {
            float b1 = L1[y], b2 = L2[y];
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

    float[] L1, L2; int[] rowL, rowR;

    /**
     * Follows the two dashed lines from the bottom of the screen up to the horizon, dash by dash, so a bend in the
     * distance is followed exactly (the smooth fit is only a guide for which dash belongs to which line).
     */
    private final float[] sY = new float[600], sM = new float[600], sG = new float[600];
    private boolean prevOk = false;
    private float[] prevMid;

    private boolean pairs() {
        if (prevMid == null || prevMid.length != h) prevMid = new float[h];
        int n = 0;
        int i = 0;
        while (i < nPts) {
            int j = i;
            while (j < nPts && ptY[j] == ptY[i]) j++;
            int y = Math.round(ptY[i]);
            if (j - i >= 2) {
                float want = prevOk ? prevMid[y] : ptMid[i];
                float bestS = Float.MAX_VALUE, bm = 0, bg = 0;
                for (int a = i; a < j; a++)
                    for (int b = a + 1; b < j; b++) {
                        float x1 = Math.min(ptX[a], ptX[b]), x2 = Math.max(ptX[a], ptX[b]);
                        float g = x2 - x1, m = (x1 + x2) / 2;
                        if (g < w * 0.05f || g > w * 0.6f) continue;
                        float sc = Math.abs(m - want) + (prevOk ? Math.abs(g - (L2[y] - L1[y])) : 0);
                        if (sc < bestS) { bestS = sc; bm = m; bg = g; }
                    }
                if (bestS < Float.MAX_VALUE && n < sY.length) { sY[n] = y; sM[n] = bm; sG[n] = bg; n++; }
            }
            i = j;
        }
        if (DEBUG) for (int q = 0; q < n; q++) System.out.printf("pair y %.0f mid %.0f gap %.0f%n", sY[q], sM[q], sG[q]);
        if (n < 6 || sY[n - 1] - sY[0] < 50) { prevOk = false; return false; }
        // lane gap: straight line in y (perspective), fitted with outliers thrown out twice
        double ga = 0, gb = 0;
        boolean[] use = new boolean[n];
        java.util.Arrays.fill(use, 0, n, true);
        for (int it = 0; it < 3; it++) {
            double sx = 0, sy = 0, sxx = 0, sxy = 0; int c = 0;
            for (int k = 0; k < n; k++) if (use[k]) { c++; sx += sY[k]; sy += sG[k]; sxx += sY[k] * sY[k]; sxy += sY[k] * sG[k]; }
            double d = c * sxx - sx * sx;
            if (c < 4 || Math.abs(d) < 1e-9) { prevOk = false; return false; }
            gb = (c * sxy - sx * sy) / d; ga = (sy - gb * sx) / c;
            for (int k = 0; k < n; k++) use[k] = Math.abs(sG[k] - (ga + gb * sY[k])) < 0.15 * (ga + gb * sY[k]) + 2;
        }
        if (gb <= 0.05) { prevOk = false; return false; }
        // keep only pairs that fit the gap and agree with their neighbours; the middle line goes through them
        // (linear in between, straight on past the ends)
        int m = 0;
        for (int k = 0; k < n; k++) if (use[k]) { sY[m] = sY[k]; sM[m] = sM[k]; m++; }
        {
            float[] keepY = new float[m], keepM = new float[m]; int q = 0;
            float[] tmp = new float[m];
            for (int a = 0; a < m; a++) {
                int c = 0;
                for (int b = 0; b < m; b++) if (Math.abs(sY[b] - sY[a]) < 45) tmp[c++] = sM[b];
                java.util.Arrays.sort(tmp, 0, c);
                float med = tmp[c / 2], g = (float) (ga + gb * sY[a]);
                if (Math.abs(sM[a] - med) < 0.18f * g + 2) { keepY[q] = sY[a]; keepM[q] = sM[a]; q++; }
            }
            System.arraycopy(keepY, 0, sY, 0, q); System.arraycopy(keepM, 0, sM, 0, q); m = q;
        }
        if (m < 4) { prevOk = false; return false; }
        int k = 0;
        for (int y = yTop; y <= yBot; y++) {
            while (k < m - 1 && sY[k + 1] < y) k++;
            float mid;
            if (y <= sY[0]) {
                int q = Math.min(m - 1, 3);
                float sl = (sM[q] - sM[0]) / Math.max(1f, sY[q] - sY[0]);
                mid = sM[0] + sl * (y - sY[0]);
            } else if (y >= sY[m - 1]) {
                int q = Math.max(0, m - 4);
                float sl = (sM[m - 1] - sM[q]) / Math.max(1f, sY[m - 1] - sY[q]);
                mid = sM[m - 1] + sl * (y - sY[m - 1]);
            } else {
                float f = (y - sY[k]) / Math.max(1f, sY[k + 1] - sY[k]);
                mid = sM[k] + (sM[k + 1] - sM[k]) * f;
            }
            float g = (float) (ga + gb * y);
            if (g < 4) g = 4;
            L1[y] = mid - g / 2; L2[y] = mid + g / 2; prevMid[y] = mid;
        }
        y0 = (float) (-ga / gb);
        prevOk = true;
        lineOk[0] = lineOk[1] = true;
        return true;
    }

    private void track() {
        // lane width from the smooth fit (it shrinks evenly towards the horizon); the middle of the road is
        // followed dash by dash from the bottom up, so bends are tracked
        float m = (lineAt(0, yBot - yTop) + lineAt(1, yBot - yTop)) / 2f;
        float sm = ((lineAt(0, yBot - yTop - 40) + lineAt(1, yBot - yTop - 40)) / 2f - m) / 40f;   // dx per row up
        float lastY = yBot, lastM = m;
        int k = nPts - 1;
        for (int y = yBot; y >= yTop; y--) {
            float t = y - yTop;
            float lw = Math.max(4f, lineAt(1, t) - lineAt(0, t));
            float mp = lastM + sm * (lastY - y);
            float tol = Math.max(4f, 0.22f * lw);
            while (k >= 0 && ptY[k] > y) k--;
            float sum = 0; int n = 0;
            for (int q = k; q >= 0 && ptY[q] == y; q--) {
                float x = ptX[q];
                if (Math.abs(x - (mp - lw / 2)) < tol) { sum += x + lw / 2; n++; }
                else if (Math.abs(x - (mp + lw / 2)) < tol) { sum += x - lw / 2; n++; }
            }
            if (n > 0) {
                float mo = sum / n;
                if (lastY - y > 0) sm += (((mo - lastM) / (lastY - y)) - sm) * 0.3f;
                lastM = mo; lastY = y; mp = mo;
            }
            L1[y] = mp - lw / 2; L2[y] = mp + lw / 2;
        }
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

    /** Lane coordinate: 0..1 = middle lane, -1..0 left lane, 1..2 right lane. */
    float laneF(float x, float y) {
        int yi = Math.max(yTop, Math.min(yBot, Math.round(y)));
        float b1 = L1[yi], b2 = L2[yi];
        return (x - b1) / Math.max(1f, b2 - b1);
    }

    // ---------- my car ----------
    boolean meSeen; float meX, meTop, meBot; int meLane; float meF; int meL, meR;

    void me() {
        long sx = 0; int n = 0; meTop = h; meBot = 0; meL = w; meR = 0;
        for (int y = (int) (h * 0.62f); y < yBot; y += 2)
            for (int x = 0; x < w; x += 2)
                if (green(rgb(x, y))) { sx += x; n++; if (y < meTop) meTop = y; if (y > meBot) meBot = y; if (x < meL) meL = x; if (x > meR) meR = x; }
        meSeen = n > 150;
        if (!meSeen) return;
        meX = (float) sx / n;
        meF = laneF(meX, (meTop + meBot) / 2);
        meLane = Math.max(0, Math.min(2, (int) Math.floor(meF + 1)));
    }

    // ---------- traffic: every other car as a blob, with the lanes it covers ----------
    static boolean DEBUG = false;
    static final int CS = 2;                        // grid step
    int gw, gh; boolean[] mask; private int[] lab, queue;
    int cars;
    final float[] cTop = new float[40], cBot = new float[40], cF0 = new float[40], cF1 = new float[40];
    final int[] cLanes = new int[40];               // bit mask of lanes covered

    static boolean sand(int c) { int r = R(c), g = G(c), b = B(c); return r > 60 && g > r * 0.70f && g < r * 0.90f && b > r * 0.35f && b < r * 0.62f; }
    /** Road edge: sand, or the white kerb next to sand. */
    private boolean edgePx(int x, int y) {
        int c = rgb(x, y);
        if (sand(c)) return true;
        if (whiteish(c)) {
            int d = Math.max(4, w / 50);
            for (int k = -d; k <= d; k += 2) { int xx = x + k; if (xx >= 0 && xx < w && sand(rgb(xx, y))) return true; }
        }
        return false;
    }

    /** The mountains and sky behind the horizon. */
    static boolean purple(int c) { int r = R(c), g = G(c), b = B(c); return r > 100 && b > 95 && g < Math.min(r, b) - 25 && b > r * 0.6f; }

    static boolean whiteish(int c) { return mn(c) > 195 && mx(c) - mn(c) < 40; }
    static int mn(int c) { return Math.min(R(c), Math.min(G(c), B(c))); }
    static int mx(int c) { return Math.max(R(c), Math.max(G(c), B(c))); }

    private boolean carPx(int x, int y) {
        int c = rgb(x, y);
        if (asphalt(c) || dash(c) || green(c) || sand(c) || purple(c)) return false;
        if (whiteish(c)) {                           // the white kerb runs along sand: not a car
            int d = Math.max(4, w / 60);
            for (int k = -d; k <= d; k += 2) { int xx = x + k; if (xx >= 0 && xx < w && sand(rgb(xx, y))) return false; }
        }
        return true;
    }

    /** Is there car at row y in lane L? Samples across the middle 60% of the lane. */
    boolean laneHit(int L, int y) {
        float b1 = L1[y], b2 = L2[y], lw = b2 - b1;
        float c = b1 + lw * (L - 0.5f);
        int k = 0;
        for (int i = -2; i <= 2; i++) {
            int x = Math.round(c + i * lw * 0.15f);
            if (x < 0 || x >= w) continue;
            if (x <= rowL[y] + 2 || x >= rowR[y] - 2) continue;
            boolean mine = meSeen && x >= meL - lw * 0.15f && x <= meR + lw * 0.15f && y >= meTop - 6 && y <= meBot + h * 0.05f;
            if (!mine && carPx(x, y)) k++;
        }
        return k >= 2;
    }

    void traffic() {
        cars = 0;
        float pTop = meSeen ? meTop : yBot - 0.13f * h, pBot = meSeen ? meBot : yBot;
        for (int L = 0; L < 3; L++) {
            near[L] = -1; beside[L] = false; occTop[L] = -1; occBot[L] = -1;
            int run = 0;
            // from just below us up to the horizon; the first (lowest) car found is the nearest
            for (int y = Math.min(yBot, Math.round(pBot)); y > yTop; y -= 2) {
                if (laneHit(L, y)) {
                    run++;
                    if (run >= 2) {
                        int yb = y + 2;
                        // its top: keep going while there is car
                        int yt = y, gap = 0;
                        while (yt > yTop && gap < 3) { yt -= 2; if (laneHit(L, yt)) gap = 0; else gap++; }
                        yt += 2 * gap;
                        if (yb > pTop - 4) {
                            beside[L] = true; occTop[L] = yt; occBot[L] = yb;
                            // look further up for the next car ahead
                            y = yt; run = 0;
                            continue;
                        }
                        near[L] = yb; break;
                    }
                } else run = 0;
            }
        }
    }

    final float[] occTop = new float[3], occBot = new float[3];
    private final float[] holdY = {-1, -1, -1}; private final long[] holdT = new long[3];

    /** A car seen far away in a lane stays "there" for ~70 ms even if a frame misses it (they flicker at the horizon). */
    void persist(long ft) {
        for (int L = 0; L < 3; L++) {
            if (near[L] >= 0 || beside[L]) { holdY[L] = near[L]; holdT[L] = ft; continue; }
            if (holdY[L] >= 0 && ft - holdT[L] < 70 * MS) near[L] = holdY[L];
        }
    }
    final float[] near = new float[3];      // bottom row of the nearest car ahead per lane (-1 = none)
    final boolean[] beside = new boolean[3];

    /** Depth-like distance: 1/(y - y0) grows towards the horizon. */
    float depth(float y) { return 1f / Math.max(1f, y - y0); }

    // ---------- decisions ----------
    float rate = 0;                        // how fast cars close in (depth units per s), learned
    final float[] ttc = new float[3];
    long lastMove = 0, pendT = 0; int targetLane = -1, movedDir = 0, pendBest = -1; boolean reversed = false;
    float moveTime = 0.22f;                // a lane change takes about this long (learned)
    private float fAtTap = Float.NaN;
    float lat = 0.07f;                     // tap -> the car starts moving
    private final float[] pTopB = new float[40], pBotB = new float[40]; private final int[] pLanes = new int[40];
    private int pCars = 0; private long pT = 0;
    final StringBuilder log = new StringBuilder();
    private int logLines = 0;
    int frames = 0;
    synchronized void log(String s) {
        if (logLines > 6000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }

    void reset() { lineOk[0] = lineOk[1] = false; prevTop = -1; lastMove = 0; targetLane = -1; frames = 0; pCars = 0; pT = 0; }

    /** Learns the closing speed by matching each car with itself in the last frame. */
    private final float[] prevNear = {-1, -1, -1};
    private void learnRate(long ft) {
        float dt = pT > 0 ? (ft - pT) / 1e9f : 0;
        if (dt > 0.003f && dt < 0.06f) {
            float[] smp = new float[3]; int n = 0;
            for (int L = 0; L < 3; L++) {
                if (near[L] < 0 || prevNear[L] < 0) continue;
                float dy = near[L] - prevNear[L];
                if (dy <= 0 || dy > 50 || near[L] > yBot - 40 || prevNear[L] < yTop + 12) continue;
                float r = (depth(prevNear[L]) - depth(near[L])) / dt;
                if (r > 0) smp[n++] = r;
            }
            if (n >= 1) {
                java.util.Arrays.sort(smp, 0, n);
                float r = smp[n / 2];
                rate = rate <= 0 ? r : rate + (r - rate) * 0.08f;
            }
        }
        for (int L = 0; L < 3; L++) prevNear[L] = near[L];
        pT = ft;
    }

    /** -1 = tap left, +1 = tap right, 0 = nothing. lane = where the bot thinks the car is (or will be). */
    int onFrame(long ft, long t0) {
        road();
        if (!roadOk) return 0;
        me();
        traffic();
        persist(ft);
        learnRate(ft);
        frames++;
        if (!meSeen || rate <= 0) return 0;
        // learn how long a lane change really takes (tap -> 90% across)
        if (lastMove > 0 && !Float.isNaN(fAtTap)) {
            if (Math.abs(meF - fAtTap) >= 0.9f) {
                float d = (ft - lastMove) / 1e9f - lat;
                if (d > 0.08f && d < 0.6f) moveTime += (d - moveTime) * 0.3f;
                fAtTap = Float.NaN;
            } else if (ft - lastMove > 800 * MS) fAtTap = Float.NaN;
        }
        int r = decide(ft, t0, meLane, meTop);
        if (r != 0) fAtTap = meF;
        return r;
    }

    int decide(long ft, long t0, int lane, float pTop) {
        float dMe = depth(pTop);
        for (int L = 0; L < 3; L++)
            ttc[L] = beside[L] ? 0f : (near[L] < 0 ? 99f : (depth(near[L]) - dMe) / rate);
        // still moving to the lane we asked for? Go back if that lane turned bad on the way
        if (targetLane >= 0 && lane != targetLane && ft - lastMove < (long) ((moveTime + lat + 0.12f) * 1e9)) {
            int from = targetLane - movedDir;
            if (!reversed && (beside[targetLane] || ttc[targetLane] < 2 * moveTime + lat + 0.05f)) {
                // the lane we're heading for turned bad: go back, or carry on one more lane, whichever is clear
                int bestL = -1; float bv = ttc[targetLane] + 0.15f;
                for (int L : new int[]{from, targetLane + movedDir}) {
                    if (L < 0 || L > 2 || beside[L]) continue;
                    if (ttc[L] > bv) { bv = ttc[L]; bestL = L; }
                }
                if (bestL >= 0) {
                    reversed = true; int dir = bestL > targetLane ? 1 : -1; movedDir = dir; targetLane = bestL; lastMove = ft;
                    log(String.format(java.util.Locale.US, "%d change of plan: %s to lane %d", (ft - t0) / MS, dir > 0 ? "RIGHT" : "LEFT", bestL));
                    return dir;
                }
            }
            return 0;
        }
        targetLane = -1; reversed = false;
        int c = lane;
        // value of a lane = how long it stays clear; reaching it takes (lat + moveTime) per lane, and every lane on
        // the way must stay clear while we cross it
        int best = c; float bestV = ttc[c];
        for (int L = 0; L < 3; L++) {
            if (L == c) continue;
            int dir = L > c ? 1 : -1, steps = Math.abs(L - c);
            boolean ok = true;
            for (int s2 = 1; s2 <= steps; s2++) {
                int k = c + dir * s2;
                float tIn = lat + (s2 - 1) * (moveTime + lat), tOut = tIn + moveTime + (k == L ? 0.15f : 0.05f);
                if (beside[k] || ttc[k] < tOut) { ok = false; break; }
            }
            if (!ok) continue;
            float v = ttc[L] - (steps - 1) * 0.05f;
            if (v > bestV + 0.12f) { bestV = v; best = L; }
        }
        // nothing to dodge: sit in the middle lane, from there either side is one move away (cars only show up
        // ~0.35 s before they reach us, too late for a two-lane move)
        if (best == c && c != 1 && !beside[1] && ttc[1] > 0.9f && ttc[c] > 0.6f) best = 1;
        if (best == c) return 0;
        if (ttc[c] > 1.6f && bestV < 90f && best != 1) return 0;
        if (best != pendBest || ft - pendT > 60 * MS) { pendBest = best; pendT = ft; return 0; }   // confirm on the next frame
        pendBest = -1;
        int dir = best > c ? 1 : -1;
        targetLane = c + dir; lastMove = ft; movedDir = dir;
        log(String.format(java.util.Locale.US, "%d move %s (lane %d -> %d) clear in %.2f %.2f %.2f%s%s%s", (ft - t0) / MS, dir > 0 ? "RIGHT" : "LEFT",
                c, best, ttc[0], ttc[1], ttc[2], beside[0] ? " B0" : "", beside[1] ? " B1" : "", beside[2] ? " B2" : ""));
        return dir;
    }
}
