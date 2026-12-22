package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Orbita: a ball circles on an outer or inner ring (clockwise), red arcs fade in ~155 degrees ahead, a tap switches
 * rings. Each frame: find the ball, read the arcs on both rings, then pick the switch times that keep the ball as far
 * (in time) as possible from every arc, and tap when switching now beats switching at any later moment.
 *
 * The rings never move on screen, so their position comes from the layout and is only corrected from points spread
 * right round a ring. (The first version refitted it from short stretches and slid up to ~14 px, enough to miss part
 * of an arc.)
 */
public abstract class OrbitBrain {
    abstract int px(int x, int y);
    int w, h;
    boolean skip(int x, int y) { return false; }     // our own panel

    float cx, cy, rOut, rIn, lx, ly, lOut, lIn;      // rings now, and from the layout
    void layout() { lx = cx = 0.5f * w; ly = cy = 0.6256f * h; lOut = rOut = 0.398f * w; lIn = rIn = 0.2407f * w; }
    float s() { return w / 540f; }

    float lat = 0.06f, tsw = 0.11f;                  // tap delay and switch time (s), learned
    private final float[] latH = new float[11], tswH = new float[11]; int latN, tswN; private int latP, tswP;

    float bx, by, br, theta, omega; private int odd; int ring = -1, taps; boolean haveBall;
    final boolean[][] red = new boolean[2][720];
    private final double[] hT = new double[64], hA = new double[64]; private int hn;
    double tapT = -1, startT = -1; int fromRing;
    double lostT = -1;
    String state = ""; float vStay, vGo;
    final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() > 60000) log.delete(0, 20000); log.append(m).append('\n'); }

    static int minCh(int c) { return Math.min(c >> 16 & 0xff, Math.min(c >> 8 & 0xff, c & 0xff)); }

    /** 0 = no ball, 1 = ball, 2 = a text/menu screen. */
    int findBall() {
        float gap = rOut - rIn, r0 = rIn - 0.3f * gap, r1 = rOut + 0.3f * gap;
        int x0 = Math.max(0, (int) (cx - r1)), x1 = Math.min(w - 1, (int) (cx + r1));
        int y0 = Math.max(0, (int) (cy - r1)), y1 = Math.min(h - 1, (int) (cy + r1));
        int n = 0, peak = -1, qx = 0, qy = 0;
        for (int y = y0; y <= y1; y += 3) for (int x = x0; x <= x1; x += 3) {
            float dx = x - cx, dy = y - cy, d2 = dx * dx + dy * dy;
            if (d2 < r0 * r0 || d2 > r1 * r1 || skip(x, y)) continue;
            int m = minCh(px(x, y));
            if (m > 190) { n++; if (m > peak) { peak = m; qx = x; qy = y; } }
        }
        if (n == 0) return 0;
        if (n > 140 * s() * s()) return 2;
        // centre of the whole white disc: re-centre the window until it stops moving
        float X = qx, Y = qy; int R = Math.round(17 * s());
        for (int it = 0; it < 5; it++) {
            long sx = 0, sy = 0; int c = 0;
            int ix = Math.round(X), iy = Math.round(Y);
            for (int y = Math.max(0, iy - R); y <= Math.min(h - 1, iy + R); y++) for (int x = Math.max(0, ix - R); x <= Math.min(w - 1, ix + R); x++) {
                int dx = x - ix, dy = y - iy; if (dx * dx + dy * dy > R * R) continue;
                if (minCh(px(x, y)) >= peak - 35) { sx += x; sy += y; c++; }
            }
            if (c == 0) return 0;
            float nx = sx / (float) c, ny = sy / (float) c; boolean done = Math.abs(nx - X) + Math.abs(ny - Y) < 0.3f;
            X = nx; Y = ny; if (done) break;
        }
        bx = X; by = Y; br = (float) Math.hypot(bx - cx, by - cy);
        return 1;
    }

    // ---- ring position: points binned by angle; only used once they go most of the way round ----
    private final float[][] gx = new float[2][36], gy = new float[2][36]; private final boolean[][] gs = new boolean[2][36];
    private void learnRing(int r) {
        int b = (int) (theta / 10) % 36; gx[r][b] = bx; gy[r][b] = by; gs[r][b] = true;
        int n = 0; for (boolean v : gs[r]) if (v) n++;
        if (n < 27) return;
        double sx = 0, sy = 0, sxx = 0, syy = 0, sxy = 0, sxz = 0, syz = 0, sz = 0;
        for (int i = 0; i < 36; i++) if (gs[r][i]) {
            double x = gx[r][i] - lx, y = gy[r][i] - ly, z = x * x + y * y;
            sx += x; sy += y; sxx += x * x; syy += y * y; sxy += x * y; sxz += x * z; syz += y * z; sz += z;
        }
        Arrays.fill(gs[r], false);
        double[][] a = {{sxx, sxy, sx}, {sxy, syy, sy}, {sx, sy, n}}; double[] v = {-sxz, -syz, -sz};
        double det = det(a); if (Math.abs(det) < 1e-6) return;
        double[] q = new double[3];
        for (int c = 0; c < 3; c++) { double[][] m = {a[0].clone(), a[1].clone(), a[2].clone()}; for (int k = 0; k < 3; k++) m[k][c] = v[k]; q[c] = det(m) / det; }
        float nx = (float) (-q[0] / 2), ny = (float) (-q[1] / 2), nr = (float) Math.sqrt(Math.max(0, nx * nx + ny * ny - q[2]));
        if (Math.hypot(nx, ny) > 12 * s() || Math.abs(nr - (r == 0 ? lOut : lIn)) > 10 * s()) return;
        cx += 0.5f * (lx + nx - cx); cy += 0.5f * (ly + ny - cy);
        if (r == 0) rOut += 0.5f * (nr - rOut); else rIn += 0.5f * (nr - rIn);
        log(String.format(Locale.US, "rings: centre %.1f,%.1f sizes %.1f/%.1f", cx, cy, rOut, rIn));
    }
    private static double det(double[][] a) {
        return a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1]) - a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0]) + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]);
    }

    /** How much arc colour (254,77,122) is painted over the background here: 0 = none, 1 = solid arc. */
    private static float paint(int c, int bg) {
        float r0 = bg >> 16 & 0xff, g0 = bg >> 8 & 0xff, b0 = bg & 0xff;
        float ar = 254 - r0, ag = 77 - g0, ab = 122 - b0, dr = (c >> 16 & 0xff) - r0, dg = (c >> 8 & 0xff) - g0, db = (c & 0xff) - b0;
        float n = ar * ar + ag * ag + ab * ab; if (n < 900) return 0;
        float a = (dr * ar + dg * ag + db * ab) / n;
        float er = dr - a * ar, eg = dg - a * ag, eb = db - a * ab;
        float lim = 13 + 25 * Math.max(0, Math.min(1, a));
        return er * er + eg * eg + eb * eb > lim * lim ? 0 : a;             // some other colour (ball, trail, text)
    }
    private int at(float r, float ca, float sa) {
        int x = Math.round(cx + r * ca), y = Math.round(cy + r * sa);
        return x < 0 || y < 0 || x >= w || y >= h || skip(x, y) ? -1 : px(x, y);
    }
    private static final float[] CA = new float[720], SA = new float[720];
    static { for (int i = 0; i < 720; i++) { CA[i] = (float) Math.cos(Math.toRadians(i * 0.5)); SA[i] = (float) Math.sin(Math.toRadians(i * 0.5)); } }

    private final boolean[] tmp = new boolean[720];
    void readArcs(int r) {
        float R = r == 0 ? rOut : rIn, k = s(); boolean[] out = red[r];
        for (int i = 0; i < 720; i++) {
            int bg = at(R + (r == 0 ? -23 : 23) * k, CA[i], SA[i]);
            boolean hit = false;
            if (bg != -1) for (int d = -9; d <= 9 && !hit; d += 3) {
                if (d == 0) continue;                                          // the thin ring line itself
                int c = at(R + d * k, CA[i], SA[i]); hit = c != -1 && paint(c, bg) > 0.3f;
            }
            tmp[i] = hit;
        }
        // drop specks (< 3 degrees), close small gaps (<= 3 degrees)
        System.arraycopy(tmp, 0, out, 0, 720);
        fix(out, false, 5); fix(out, true, 6);
        // we're alive, so a short "arc" sitting right on the ball is the ball's own glow
        if (r == ring) {
            int c = Math.round(theta * 2), a = 0, b = 0;
            boolean on = false; for (int j = -6; j <= 6; j++) if (out[((c + j) % 720 + 720) % 720]) { on = true; a = b = j; }
            if (on) {
                while (a > -60 && out[((c + a - 1) % 720 + 720) % 720]) a--;
                while (b < 60 && out[((c + b + 1) % 720 + 720) % 720]) b++;
                if (b - a < 44 && b < 24) for (int j = a; j <= b; j++) out[((c + j) % 720 + 720) % 720] = false;
            }
        }
    }
    /** Flip runs of !v (when v) or v... shorter than n bins: v=false removes short red runs, v=true fills short gaps. */
    private static void fix(boolean[] a, boolean v, int n) {
        int st = -1; for (int i = 0; i < 720; i++) if (a[i] == v) { st = i; break; }
        if (st < 0) return;
        for (int i = 0; i < 720; ) {
            if (a[(st + i) % 720] == v) { i++; continue; }
            int j = i; while (j < 720 && a[(st + j) % 720] != v) j++;
            if (j - i <= n) for (int k = i; k < j; k++) a[(st + k) % 720] = v;
            i = j;
        }
    }

    // ---- planning ----
    static final float DT = 1f / 120f, AHEAD = 170, CAP = 0.15f;              // CAP: spare time worth having on each side
    static final float[] MARGIN = {5f, 7.5f};                                  // ball size, degrees
    private static final int MK = 420, PAD = 90;
    private final int[][] cl = new int[2][MK + PAD]; private final int[][] V = new int[2][MK + 1];
    private int nsw, nsrc, ndst, cool, K, cap;

    private int sw(int r, int k) {
        int o = 1 - r, m = cap;
        for (int j = 0; j <= nsrc; j++) m = Math.min(m, cl[r][k + j]);
        for (int j = ndst; j <= nsw + cool; j++) m = Math.min(m, cl[o][k + j]);
        return Math.min(m, V[o][Math.min(K, k + nsw + cool)]);
    }

    /** True = tap now. */
    boolean plan() {
        float sp = Math.abs(omega); if (sp < 20) return false;
        K = Math.min(MK, (int) (AHEAD / sp / DT) + 1); cap = Math.round(CAP / DT);
        nsw = Math.max(2, Math.round(tsw / DT)); nsrc = (int) (0.38f * nsw); ndst = (int) (0.62f * nsw); cool = Math.round(0.02f / DT);
        nsw = Math.min(nsw, 40);
        int kL = Math.min(K - 1, Math.round(lat / DT)), N = K + PAD;
        for (int r = 0; r < 2; r++) {
            int m = Math.round(MARGIN[r] * 2);
            // steps to the nearest blocked step, both ways; steps past the visible part count as free
            int last = -999;
            for (int k = 0; k < N; k++) {
                float a = theta + omega * k * DT; boolean b = false;
                if (k <= K) { int c = Math.round(a * 2); for (int j = -m; j <= m && !b; j += 2) b = red[r][((c + j) % 720 + 720) % 720]; }
                if (b) last = k;
                cl[r][k] = b ? 0 : Math.min(cap, k - last);
            }
            last = 9999;
            for (int k = N - 1; k >= 0; k--) { if (cl[r][k] == 0) last = k; else cl[r][k] = Math.min(cl[r][k], last - k); }
        }
        for (int r = 0; r < 2; r++) V[r][K] = cl[r][K];
        for (int k = K - 1; k >= 0; k--) {
            // a landing is always later than k, so the other ring's value there is already known
            int a = Math.max(Math.min(cl[0][k], V[0][k + 1]), sw(0, k)), b = Math.max(Math.min(cl[1][k], V[1][k + 1]), sw(1, k));
            V[0][k] = a; V[1][k] = b;
        }
        int stay = Math.min(cl[ring][kL], V[ring][kL + 1]), go = sw(ring, kL);
        vStay = stay * DT; vGo = go * DT;
        if (go > stay) return true;
        if (go == 0 && stay == 0) {                                            // nothing is clean: last the longest
            int a = 0; while (a < K && cl[ring][a] > 0) a++;
            int b = 0; while (b < K) { int rr = b <= kL + nsrc ? ring : b >= kL + ndst ? 1 - ring : -1; if (rr >= 0 && cl[rr][b] == 0) break; b++; }
            return b > a;
        }
        return false;
    }

    /** One frame. True = tap now. */
    boolean onFrame(double t) {
        int f = findBall();
        if (f != 1) {
            state = f == 0 ? "Looking for the ball…" : "Waiting for the game"; haveBall = false; hn = 0; omega = 0; tapT = startT = -1; ring = -1;
            return false;
        }
        haveBall = true;
        float gap = rOut - rIn;
        double a = Math.toDegrees(Math.atan2(by - cy, bx - cx));
        if (hn > 0) { double p = hA[hn - 1], d = (a - p) % 360; if (d > 180) d -= 360; if (d < -180) d += 360; a = p + d; if (t - hT[hn - 1] > 0.3 || Math.abs(d) > 100) hn = 0; }
        if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hA, 1, hA, 0, hn - 1); hn--; }
        hT[hn] = t; hA[hn++] = a;
        int i0 = hn - 1; while (i0 > 0 && t - hT[i0 - 1] < 0.22) i0--;
        int n = hn - i0;
        if (n < 4) { state = "Tracking…"; return false; }
        double mt = 0, ma = 0, num = 0, den = 0;
        for (int i = i0; i < hn; i++) { mt += hT[i]; ma += hA[i]; } mt /= n; ma /= n;
        for (int i = i0; i < hn; i++) { num += (hT[i] - mt) * (hA[i] - ma); den += (hT[i] - mt) * (hT[i] - mt); }
        if (den <= 0) return false;
        // the speed only creeps up, so a sudden jump is a screen hiccup unless it lasts
        float om = (float) (num / den);
        if (omega == 0 || Math.abs(om - omega) < 0.25f * Math.abs(omega)) { omega = omega == 0 ? om : omega + 0.2f * (om - omega); odd = 0; }
        else if (++odd > 20) { omega = om; odd = 0; }
        double th = 0; int m = Math.min(5, n);
        for (int i = hn - m; i < hn; i++) th += hA[i] + omega * (t - hT[i]);
        theta = (float) ((th / m % 360 + 360) % 360);

        if (tapT >= 0) {
            float src = fromRing == 0 ? rOut : rIn, dst = fromRing == 0 ? rIn : rOut;
            if (startT < 0 && Math.abs(br - src) > 0.09f * gap) { startT = t; addLat((float) (t - tapT)); }
            if (startT >= 0 && Math.abs(br - dst) < 0.09f * gap) { addTsw((float) (t - startT)); ring = 1 - fromRing; tapT = startT = -1; }
            else if (startT < 0 && t - tapT > lat + 0.13) { log(String.format(Locale.US, "%.3f tap didn't land", t)); tapT = -1; }
            else if (startT >= 0 && t - startT > 0.4) tapT = startT = -1;
            else { state = "switching"; return false; }
        }
        ring = Math.abs(br - rOut) < 0.22f * gap ? 0 : Math.abs(br - rIn) < 0.22f * gap ? 1 : -1;
        if (ring < 0) { state = "between rings"; return false; }
        if (Math.abs(br - (ring == 0 ? rOut : rIn)) < 0.15f * gap) learnRing(ring);
        readArcs(0); readArcs(1);
        boolean tap = plan();
        if (tap) {
            tapT = t; startT = -1; fromRing = ring; taps++;
            log(String.format(Locale.US, "%.3f TAP on %s at %.0f°, %.0f°/s, spare %.0fms (waiting %.0fms), arcs out %s in %s", t, ring == 0 ? "outer" : "inner", theta, omega, vGo * 1000, vStay * 1000, runs(0), runs(1)));
        }
        state = ring == 0 ? "outer" : "inner";
        return tap;
    }

    String runs(int r) {
        StringBuilder b = new StringBuilder("["); boolean[] a = red[r];
        for (int i = 0; i < 720; i++) if (a[i] && !a[(i + 719) % 720]) { int j = 0; while (j < 720 && a[(i + j) % 720]) j++; b.append(i / 2).append('-').append((i + j) / 2 % 360).append(' '); }
        return b.append(']').toString();
    }

    private void addLat(float v) { if (v <= 0.005f || v > 0.3f) return; latH[latP] = v; latP = (latP + 1) % latH.length; latN = Math.min(latN + 1, latH.length); float[] c = Arrays.copyOf(latH, latN); Arrays.sort(c); if (latN >= 3) lat = c[latN / 2]; }
    private void addTsw(float v) { if (v <= 0.02f || v > 0.3f) return; tswH[tswP] = v; tswP = (tswP + 1) % tswH.length; tswN = Math.min(tswN + 1, tswH.length); float[] c = Arrays.copyOf(tswH, tswN); Arrays.sort(c); if (tswN >= 3) tsw = c[tswN / 2]; }

    void reset() { hn = 0; omega = 0; tapT = startT = -1; ring = -1; taps = 0; }
}
