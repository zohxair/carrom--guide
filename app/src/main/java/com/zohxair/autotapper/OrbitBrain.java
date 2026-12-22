package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Orbita: a ball circles on an outer or inner ring (clockwise), red arcs fade in ~155 degrees ahead, a tap switches
 * rings. Each frame: find the ball, read the arcs on both rings, then decide.
 *
 * The real game freezes now and then (measured: 170 and 240 ms around the first "Faster", 30–80 ms at other times) and
 * the ball then jumps ahead by the time it missed. So a switch must never be left to the last moment. The planner
 * gives every possible switch time a risk of dying (too late: hits the arc ahead, freezes included; too early: clips
 * the arc it is waiting for on the other ring) and picks the times with the lowest total risk. In practice it switches
 * as soon as the other ring is safely clear.
 *
 * The rings are found from their own lines on screen: the game sits ~30 px lower when it runs full screen, and reading
 * the arcs from an assumed position is what ended the v15.12 runs.
 */
public abstract class OrbitBrain {
    abstract int px(int x, int y);
    int w, h;
    boolean skip(int x, int y) { return false; }     // our own panel

    float cx, cy, rOut, rIn, lx, ly, lOut, lIn;      // rings now, and from the layout
    void layout() { lx = cx = 0.5f * w; ly = cy = 0.6256f * h; lOut = rOut = 0.398f * w; lIn = rIn = 0.2407f * w; }
    float s() { return w / 540f; }

    float lat = 0.05f, tsw = 0.105f;                 // tap delay and switch time (s), learned
    private final float[] latH = new float[11], tswH = new float[11]; int latN, tswN; private int latP, tswP;

    float bx, by, br, theta, omega; private int odd, lostTrack; int ring = -1, taps; boolean haveBall;
    final boolean[][] red = new boolean[2][720];
    private final byte[][] conf = new byte[2][720];
    private final double[] hT = new double[64], hA = new double[64]; private int hn;
    double tapT = -1, startT = -1; int fromRing; private double tapActive; private int tapFrames;
    double lastSeen = -1, lastT = -1, lastTapT = -1; float lastTapRisk;
    int freezes; float lastFreeze; double lastFreezeT = -1;
    String state = ""; float vStay, vGo, spareLate, spareEarly;
    final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() > 60000) log.delete(0, 20000); log.append(m).append('\n'); }

    static int minCh(int c) { return Math.min(c >> 16 & 0xff, Math.min(c >> 8 & 0xff, c & 0xff)); }

    // ------------------------------------------------------------------ ball
    private final int[] wx = new int[900], wy = new int[900];
    /** 0 = no ball, 1 = ball, 2 = a text/menu screen. The ball is the one solid white disc between/around the rings. */
    int findBall() {
        float gap = rOut - rIn, r0 = rIn - 0.3f * gap, r1 = rOut + 0.3f * gap, k = s();
        int x0 = Math.max(0, (int) (cx - r1)), x1 = Math.min(w - 1, (int) (cx + r1));
        int y0 = Math.max(0, (int) (cy - r1)), y1 = Math.min(h - 1, (int) (cy + r1));
        int n = 0, all = 0;
        for (int y = y0; y <= y1; y += 4) for (int x = x0; x <= x1; x += 4) {
            float dx = x - cx, dy = y - cy, d2 = dx * dx + dy * dy;
            if (d2 < r0 * r0 || d2 > r1 * r1) continue;
            if (minCh(px(x, y)) > 185 && !skip(x, y)) { all++; if (n < wx.length) { wx[n] = x; wy[n++] = y; } }
        }
        if (n == 0) return 0;
        if (all >= wx.length) return 2;
        // most solid spot: the white point with the most white around it; near where the ball should be wins ties
        float R2 = 12 * k * 12 * k; int best = -1; float bs = 0;
        double pa = 0; boolean pred = omega != 0 && lastSeen > 0 && nowT - lastSeen < 0.25; float ex = 0, ey = 0;
        if (pred) { pa = Math.toRadians(theta + omega * (nowT - lastT)); ex = cx + br * (float) Math.cos(pa); ey = cy + br * (float) Math.sin(pa); }
        for (int i = 0; i < n; i++) {
            float c = 0; for (int j = 0; j < n; j++) { float dx = wx[i] - wx[j], dy = wy[i] - wy[j]; if (dx * dx + dy * dy <= R2) c++; }
            if (pred) { float d = (float) Math.hypot(wx[i] - ex, wy[i] - ey) / k; c *= d < 60 ? 1.15f : d < 120 ? 1f : 0.8f; }
            if (c > bs) { bs = c; best = i; }
        }
        float X = wx[best], Y = wy[best]; int peak = 0, R = Math.round(14 * k);
        for (int y = (int) Y - 4; y <= Y + 4; y += 2) for (int x = (int) X - 4; x <= X + 4; x += 2) if (x >= 0 && y >= 0 && x < w && y < h) peak = Math.max(peak, minCh(px(x, y)));
        int cnt = 0;
        for (int it = 0; it < 6; it++) {
            long sx = 0, sy = 0; cnt = 0; int ix = Math.round(X), iy = Math.round(Y);
            for (int y = Math.max(0, iy - R); y <= Math.min(h - 1, iy + R); y++) for (int x = Math.max(0, ix - R); x <= Math.min(w - 1, ix + R); x++) {
                int dx = x - ix, dy = y - iy; if (dx * dx + dy * dy > R * R) continue;
                if (minCh(px(x, y)) >= peak - 35) { sx += x; sy += y; cnt++; }
            }
            if (cnt == 0) return 0;
            float nx = sx / (float) cnt, ny = sy / (float) cnt; boolean done = Math.abs(nx - X) + Math.abs(ny - Y) < 0.3f;
            X = nx; Y = ny; if (done) break;
        }
        // a real ball fills most of a 13 px disc; letters and sparkles don't
        if (cnt < 0.62f * 531 * k * k) return all > 330 ? 2 : 0;
        int edge = 0;                                                         // and it stands alone (only its trail touches it)
        for (int i = 0; i < 24; i++) { int x = Math.round(X + 19 * k * CA[i * 30]), y = Math.round(Y + 19 * k * SA[i * 30]); if (x >= 0 && y >= 0 && x < w && y < h && minCh(px(x, y)) >= peak - 35) edge++; }
        edgeSeen = edge; if (edge > 8) return 0;
        float r = (float) Math.hypot(X - cx, Y - cy);
        if (r < rIn - 0.25f * gap || r > rOut + 0.25f * gap) return 0;
        bx = X; by = Y; br = r;
        return 1;
    }
    double nowT; int edgeSeen;

    // ------------------------------------------------------------------ where the rings are
    // Read from the two ring lines on screen, because the game sits higher or lower depending on the phone's bars.
    boolean located; float lineShare; private double nextLook = -1; private int badLooks, fails;
    private static final int AN = 72;
    private int lum(float x, float y) { int xi = Math.round(x), yi = Math.round(y); if (xi < 0 || yi < 0 || xi >= w || yi >= h || skip(xi, yi)) return -1; int c = px(xi, yi); return (c >> 16 & 0xff) + (c >> 8 & 0xff) + (c & 0xff); }
    private float lumB(float x, float y) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y); if (xi < 0 || yi < 0 || xi + 1 >= w || yi + 1 >= h) return -1;
        float fx = x - xi, fy = y - yi; return (lum(xi, yi) * (1 - fx) + lum(xi + 1, yi) * fx) * (1 - fy) + (lum(xi, yi + 1) * (1 - fx) + lum(xi + 1, yi + 1) * fx) * fy;
    }
    /** Rough: share of directions in which a thin line brighter than both its sides passes within ~3 px of this circle. */
    private float rough(float x, float y, float R, float k) {
        int hit = 0, n = 0;
        for (int i = 0; i < 720; i += 18) {
            float c = CA[i], s = SA[i]; int in = lum(x + (R - 8 * k) * c, y + (R - 8 * k) * s), ou = lum(x + (R + 8 * k) * c, y + (R + 8 * k) * s);
            if (in < 0 || ou < 0) continue; n++;
            int m = 0; for (int d = -3; d <= 3; d += 2) m = Math.max(m, lum(x + (R + d * k) * c, y + (R + d * k) * s));
            if (m > Math.max(in, ou) + 7) hit++;
        }
        return n < 20 ? 0 : hit / (float) n;
    }
    /** Exact: how much brighter the line is than its sides, averaged round the circle (arcs and ball can't dominate). */
    private float exact(float x, float y, float R, float k) {
        float t = 0; int n = 0;
        for (int i = 0; i < 720; i += 720 / AN) {
            float c = CA[i], s = SA[i], in = lumB(x + (R - 5 * k) * c, y + (R - 5 * k) * s), ou = lumB(x + (R + 5 * k) * c, y + (R + 5 * k) * s), m = lumB(x + R * c, y + R * s);
            if (in < 0 || ou < 0 || m < 0) continue; n++;
            t += Math.max(-20, Math.min(70, m - Math.max(in, ou)));
        }
        return n < AN / 2 ? -99 : t / n;
    }
    /** Search the whole plausible area for the pair of circles. ~20 ms, only until found. */
    boolean locate() {
        float k = s(), best = 0, bx0 = 0, by0 = 0, bR = 0, ratio = lIn / lOut;
        for (float R = lOut * 0.90f; R <= lOut * 1.10f; R += 4 * k)
            for (float y = ly - 100 * k; y <= ly + 100 * k; y += 4 * k)
                for (float x = lx - 12 * k; x <= lx + 12 * k; x += 4 * k) {
                    float o = rough(x, y, R, k); if (o < 0.45f) continue;
                    float i = rough(x, y, R * ratio, k); if (i < 0.25f) continue;
                    float v = o + i; if (v > best) { best = v; bx0 = x; by0 = y; bR = R; }
                }
        if (best < 0.9f) return false;
        float[] q = {bx0, by0, bR, bR * ratio};
        polish(q, 4 * k, k);
        float o = rough(q[0], q[1], q[2], k), i = rough(q[0], q[1], q[3], k);
        if (o < 0.5f || i < 0.25f || Math.abs(q[3] / q[2] - ratio) > 0.05f) return false;
        cx = q[0]; cy = q[1]; rOut = q[2]; rIn = q[3]; lineShare = (o + i) / 2; located = true; badLooks = 0;
        log(String.format(Locale.US, "rings found: centre %.1f,%.1f sizes %.1f/%.1f (expected %.1f,%.1f %.1f/%.1f), lines seen %.0f%%", cx, cy, rOut, rIn, lx, ly, lOut, lIn, lineShare * 100));
        return true;
    }
    private void polish(float[] q, float step, float k) {
        float v = exact(q[0], q[1], q[2], k) + exact(q[0], q[1], q[3], k);
        for (float st = step; st > 0.12f * k; ) {
            boolean ok = false;
            for (int j = 0; j < 4; j++) for (int sg = -1; sg <= 1; sg += 2) {
                float old = q[j]; q[j] = old + sg * st;
                float z = exact(q[0], q[1], q[2], k) + exact(q[0], q[1], q[3], k);
                if (z > v + 0.01f) { v = z; ok = true; } else q[j] = old;
            }
            if (!ok) st /= 2;
        }
    }
    /** Twice a second: still on the lines? Follow small moves, search again if they are gone. */
    void keepRings(double t) {
        if (located && t < nextLook) return;
        if (!located) { if (t < nextLook) return; nextLook = t + (++fails > 8 ? 0.4 : 0.12); locate(); if (located) { nextLook = t + 0.3; fails = 0; } return; }
        nextLook = t + 0.5;
        float k = s(), o = rough(cx, cy, rOut, k), i = rough(cx, cy, rIn, k); lineShare = (o + i) / 2;
        if (o < 0.35f || o + i < 0.6f) { nextLook = t + 0.1; if (++badLooks >= 3) { located = false; nextLook = -1; fails = 0; log(String.format(Locale.US, "%.3f lost the rings", t)); } return; }
        badLooks = 0;
        float[] q = {cx, cy, rOut, rIn}; polish(q, k, k);
        if (Math.abs(q[0] - cx) + Math.abs(q[1] - cy) < 6 * k && Math.abs(q[2] - rOut) < 4 * k && Math.abs(q[3] - rIn) < 4 * k) { cx += 0.4f * (q[0] - cx); cy += 0.4f * (q[1] - cy); rOut += 0.4f * (q[2] - rOut); rIn += 0.4f * (q[3] - rIn); }
    }

    // ------------------------------------------------------------------ arcs
    /** Exactly the arc colour (254,77,122), as the phone's own screen shows it. */
    private static boolean arcColour(int c) {
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return r > 226 && g > 45 && g < 115 && b > 85 && b < 160;
    }
    /** How much arc colour is painted over the background here: 0 = none, 1 = solid arc. */
    private static float paint(int c, int bg) {
        float r0 = bg >> 16 & 0xff, g0 = bg >> 8 & 0xff, b0 = bg & 0xff;
        float ar = 254 - r0, ag = 77 - g0, ab = 122 - b0, dr = (c >> 16 & 0xff) - r0, dg = (c >> 8 & 0xff) - g0, db = (c & 0xff) - b0;
        float n = ar * ar + ag * ag + ab * ab; if (n < 3600) return 0;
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
    private static final int[] OFF = {-8, -5, 5, 8};

    private final boolean[] tmp = new boolean[720];
    /** One look at a ring: which half-degrees are covered by an arc. */
    void look(int r, boolean[] out) {
        float R = r == 0 ? rOut : rIn, k = s();
        for (int i = 0; i < 720; i++) {
            int bg = at(R + (r == 0 ? -23 : 23) * k, CA[i], SA[i]), n = 0, in = 0, ou = 0;
            for (int d : OFF) {
                int c = at(R + d * k, CA[i], SA[i]); if (c == -1) continue;
                if (arcColour(c) || bg != -1 && paint(c, bg) > 0.35f) { n++; if (d < 0) in++; else ou++; }
            }
            out[i] = in > 0 && ou > 0 || n >= 2;                               // an arc covers both sides of the ring line
        }
    }
    /** Arcs don't move, so what we see is remembered per half-degree: two looks to appear, a few to vanish. */
    void readArcs(int r) {
        look(r, tmp);
        boolean onIt = br > 0 && Math.abs(br - (r == 0 ? rOut : rIn)) < 32 * s();
        int c = Math.round(theta * 2), m = r == 0 ? 17 : 28;                   // the ball and its glow hide the ring here
        for (int i = 0; i < 720; i++) {
            if (onIt) { int d = Math.floorMod(i - c + 360, 720) - 360; if (d >= -m && d <= m) continue; }
            int v = conf[r][i];
            conf[r][i] = (byte) (tmp[i] ? Math.min(4, v + 1) : Math.max(0, v - 1));
        }
        boolean[] o = red[r];
        for (int i = 0; i < 720; i++) o[i] = conf[r][i] >= 2 || o[i] && conf[r][i] >= 1;
        fix(o, false, 5); fix(o, true, 6);
    }
    /** Flip runs of !v shorter than n bins: v=false removes short red runs, v=true fills short gaps. */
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

    // ------------------------------------------------------------------ planning
    static final float DT = 1f / 120f, AHEAD = 165;
    static final float[] MARGIN = {3.5f, 5.5f};                                // ball radius past the painted end, degrees
    static final int LEAVE = 2, ENTER = 6, LAND = 14;                          // steps: clear of the old ring, touching the new one, landed
    private static final int MK = 420, PAD = 60, FAR = 200;
    private final boolean[][] bl = new boolean[2][MK + PAD]; private final int[][] nxt = new int[2][MK + PAD], prv = new int[2][MK + PAD];
    private final float[][] V = new float[2][MK + 2];
    private static final float[] LATE = new float[FAR + 1], EARLY = new float[FAR + 1];
    static {
        for (int i = 0; i <= FAR; i++) {
            double m = i * DT;                                                  // spare time (s)
            // chance of dying if the switch has this much time left before the arc ahead / after the arc it waited for
            LATE[i] = (float) Math.min(1, tail(m / 0.018) + 0.05 * Math.max(0, 1 - m / 0.28) + 0.004 * Math.exp(-m / 0.25));
            EARLY[i] = (float) Math.min(1, tail(m / 0.018) + 0.012 * Math.max(0, 1 - m / 0.15) + 0.002 * Math.exp(-m / 0.12));
        }
    }
    private static double tail(double z) { return z > 8 ? 0 : 1 - 0.5 * (1 + erf(z / Math.sqrt(2))); }
    private static double erf(double x) { double t = 1 / (1 + 0.3275911 * x); return 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x); }

    /** Risk of starting a switch from ring r at step k and carrying on from there. */
    private float go(int r, int k, int K, int again) {
        int o = 1 - r;
        if (bl[r][k]) return 1;
        int late = nxt[r][k] - LEAVE; if (late < 0) return 1;
        int e = k + ENTER; if (bl[o][e]) return 1;
        int early = prv[o][e];
        int land = k + again;                                                   // earliest next switch
        if (nxt[o][e] < land - e) return 0.9f;                                  // would run into an arc before it can switch back
        return Math.min(1, LATE[Math.min(FAR, late)] + EARLY[Math.min(FAR, early)] + V[o][Math.min(K, land)]);
    }

    /** True = tap now. */
    boolean plan() {
        float sp = Math.abs(omega); if (sp < 20) return false;
        int K = Math.min(MK, (int) (AHEAD / sp / DT) + 1), N = K + PAD;
        int kL = Math.max(0, Math.min(K - 1, Math.round(lat / DT)));
        for (int r = 0; r < 2; r++) {
            int m = Math.round(MARGIN[r] * 2);
            for (int k = 0; k < N; k++) {
                boolean b = false;
                if (k <= K) { int c = Math.round((theta + omega * k * DT) * 2); for (int j = -m; j <= m && !b; j += 2) b = red[r][Math.floorMod(c + j, 720)]; b |= k <= K && red[r][Math.floorMod(c + m, 720)]; }
                bl[r][k] = b;
            }
            int last = -FAR; for (int k = 0; k < N; k++) { if (bl[r][k]) last = k; prv[r][k] = Math.min(FAR, k - last); }
            // steps past what we can see count as free
            last = N + FAR; for (int k = N - 1; k >= 0; k--) { if (bl[r][k]) last = k; nxt[r][k] = Math.min(FAR, last - k); }
        }
        int again = LAND + kL + 1;
        V[0][K] = V[1][K] = 0;
        for (int k = K - 1; k >= 0; k--) {
            float a = bl[0][k] ? 1 : Math.min(V[0][k + 1], go(0, k, K, again));
            float b = bl[1][k] ? 1 : Math.min(V[1][k + 1], go(1, k, K, again));
            V[0][k] = a; V[1][k] = b;
        }
        boolean hit = nxt[ring][0] <= kL;                                       // an arc ahead before a tap could work
        float stay = hit ? 1 : V[ring][Math.min(K, kL + 1)], g = hit ? 1 : go(ring, kL, K, again);
        vStay = stay; vGo = g;
        spareLate = (nxt[ring][kL] - LEAVE) * DT; spareEarly = prv[1 - ring][Math.min(N - 1, kL + ENTER)] * DT;
        if (g < stay - 1e-7f) return true;
        if (g >= 0.5f && stay >= 0.5f) {
            // looks lost: a tap costs nothing if our ring is about to hit and the other one is free when we get there
            int a = nxt[ring][0]; if (a > kL + 25) return false;                // not urgent yet
            int e = kL + ENTER; return !bl[1 - ring][e] && nxt[1 - ring][e] > 3;
        }
        return false;
    }

    // ------------------------------------------------------------------ one frame
    /** True = tap now. */
    boolean onFrame(double t) {
        nowT = t;
        keepRings(t);
        double dt = lastT > 0 ? t - lastT : 0;
        int f = findBall();
        if (f != 1) {
            boolean brief = lastSeen > 0 && t - lastSeen < 0.15 && omega != 0 && ring >= 0;
            if (!brief) {
                if (lastSeen > 0 && taps > 0) { obit = why(); log(String.format(Locale.US, "%.3f BALL GONE (last seen %.3f at %.0f° on %s, %.0f°/s): %s · arcs out %s in %s", t, lastSeen, theta, ring == 0 ? "outer" : ring == 1 ? "inner" : "between", omega, obit, runs(0), runs(1))); }
                state = f == 0 ? "Looking for the ball…" : "Waiting for the game"; haveBall = false; hn = 0; omega = 0; tapT = startT = -1; ring = -1; lastT = -1; lastSeen = -1;
                for (byte[] c : conf) Arrays.fill(c, (byte) 0); for (boolean[] c : red) Arrays.fill(c, false);
            }
            return false;
        }
        haveBall = true;
        float gap = rOut - rIn;
        double a = Math.toDegrees(Math.atan2(by - cy, bx - cx)); double moved = 0;
        if (hn > 0) { double p = hA[hn - 1], d = (a - p) % 360; if (d > 180) d -= 360; if (d < -180) d += 360; moved = d; a = p + d; double off = d - omega * (t - hT[hn - 1]);
            if (t - hT[hn - 1] > 0.45 || Math.abs(off) > (omega == 0 ? 30 : 60)) { hn = 0; moved = 0; if (++lostTrack > 3) { omega = 0; lostTrack = 0; } } else lostTrack = 0; }
        // a freeze: no new picture for a while (or the ball stood still), then a jump
        double adv = moved * Math.signum(omega);
        if (dt > 0.055 || omega != 0 && adv > Math.abs(omega) * 0.055 && adv > 6) { lastFreeze = (float) Math.max(dt, adv / Math.max(60, Math.abs(omega))); lastFreezeT = t; freezes++; if (lastFreeze > 0.09f) log(String.format(Locale.US, "%.3f game froze %.0f ms", t, lastFreeze * 1000)); }
        if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hA, 1, hA, 0, hn - 1); hn--; }
        hT[hn] = t; hA[hn++] = a; lastSeen = t; lastT = t;
        int i0 = hn - 1; while (i0 > 0 && t - hT[i0 - 1] < 0.24) i0--;
        int n = hn - i0;
        if (n < 5 && omega == 0) { state = "Tracking…"; return false; }
        if (n >= 4) {
            double mt = 0, ma = 0, num = 0, den = 0;
            for (int i = i0; i < hn; i++) { mt += hT[i]; ma += hA[i]; } mt /= n; ma /= n;
            for (int i = i0; i < hn; i++) { num += (hT[i] - mt) * (hA[i] - ma); den += (hT[i] - mt) * (hT[i] - mt); }
            float om = den > 0 ? (float) (num / den) : omega;
            // the speed only creeps up, so a sudden jump is a screen hiccup unless it lasts
            if (omega == 0) { if (Math.abs(om) > 30 && Math.abs(om) < 900) omega = om; else { state = "Tracking…"; return false; } }
            else if (Math.abs(om - omega) < 0.25f * Math.abs(omega)) { omega += Math.min(0.25f, (float) dt * 12) * (om - omega); odd = 0; }
            else if (++odd > 20 && Math.abs(om) > 30) { omega = om; odd = 0; }
        }
        double th = 0; int m = Math.min(5, hn);
        while (m > 1 && t - hT[hn - m] > 0.07) m--;                             // only what we saw just now
        for (int i = hn - m; i < hn; i++) th += hA[i] + omega * (t - hT[i]);
        theta = (float) ((th / m % 360 + 360) % 360);

        readArcs(0); readArcs(1);
        if (tapT >= 0) {
            float src = fromRing == 0 ? rOut : rIn, dst = fromRing == 0 ? rIn : rOut;
            // time only counts while the game is actually moving, so a freeze never looks like a lost tap
            tapActive += Math.min(dt, 0.025); tapFrames++;
            if (startT < 0 && Math.abs(br - src) > 0.09f * gap) { startT = t; if (t - lastFreezeT > 0.2) addLat((float) (t - tapT)); else log(String.format(Locale.US, "%.3f switch started %.0f ms after the tap (freeze)", t, (t - tapT) * 1000)); }
            if (startT >= 0 && Math.abs(br - dst) < 0.09f * gap) { if (t - lastFreezeT > 0.2) addTsw((float) (t - startT)); ring = 1 - fromRing; tapT = startT = -1; }
            else if (startT < 0 && tapActive > lat + 0.12 && tapFrames >= 6) { log(String.format(Locale.US, "%.3f tap didn't land", t)); tapT = -1; }
            else if (startT >= 0 && t - startT > 0.45) tapT = startT = -1;
            else { state = "switching"; return false; }
        }
        ring = Math.abs(br - rOut) < 0.22f * gap ? 0 : Math.abs(br - rIn) < 0.22f * gap ? 1 : -1;
        if (ring < 0) { state = "between rings"; return false; }
        boolean tap = plan();
        if (tap) {
            tapT = lastTapT = t; startT = -1; fromRing = ring; taps++; tapActive = 0; tapFrames = 0; lastTapRisk = vGo;
            log(String.format(Locale.US, "%.3f TAP on %s at %.0f°, %.0f°/s, spare %.0f ms before the next arc, %.0f ms after the last, risk %.4f, arcs out %s in %s", t, ring == 0 ? "outer" : "inner", theta, omega, spareLate * 1000, spareEarly * 1000, vGo, runs(0), runs(1)));
        }
        state = (ring == 0 ? "outer" : "inner") + (located ? "" : " (guessing where the rings are)");
        return tap;
    }

    /** Best guess at why the run ended, in plain words. */
    String obit = "";
    private String why() {
        if (lastFreezeT > 0 && lastFreeze > 0.07f && lastSeen - lastFreezeT < 0.5) return String.format(Locale.US, "the game froze for %.0f ms", lastFreeze * 1000);
        if (tapT >= 0 && startT < 0) return String.format(Locale.US, "last tap came too late (sent %.0f ms before)", (lastSeen - tapT) * 1000);
        if (tapT >= 0) return "crashed during a switch";
        if (lastTapT > 0 && lastSeen - lastTapT < 0.35) return "crashed right after a switch";
        if (ring >= 0) {
            boolean seen = false; int c = Math.round(theta * 2), dir = omega < 0 ? -1 : 1;
            for (int j = 0; j <= 80 && !seen; j++) seen = red[ring][Math.floorMod(c + dir * j, 720)];
            if (!seen) return "hit something the bot couldn't see";
            if (vStay >= 0.5f) return "no safe way through";
        }
        return "didn't switch in time";
    }

    String runs(int r) {
        StringBuilder b = new StringBuilder("["); boolean[] a = red[r];
        for (int i = 0; i < 720; i++) if (a[i] && !a[(i + 719) % 720]) { int j = 0; while (j < 720 && a[(i + j) % 720]) j++; b.append(i / 2).append('-').append((i + j) / 2 % 360).append(' '); }
        return b.append(']').toString();
    }

    private void addLat(float v) { if (v <= 0.005f || v > 0.2f) return; latH[latP] = v; latP = (latP + 1) % latH.length; latN = Math.min(latN + 1, latH.length); float[] c = Arrays.copyOf(latH, latN); Arrays.sort(c); if (latN >= 3) lat = c[latN / 2]; }
    private void addTsw(float v) { if (v <= 0.02f || v > 0.3f) return; tswH[tswP] = v; tswP = (tswP + 1) % tswH.length; tswN = Math.min(tswN + 1, tswH.length); float[] c = Arrays.copyOf(tswH, tswN); Arrays.sort(c); if (tswN >= 3) tsw = c[tswN / 2]; }

    void reset() { hn = 0; omega = 0; tapT = startT = -1; ring = -1; taps = 0; freezes = 0; obit = ""; lastT = lastSeen = lastFreezeT = lastTapT = -1; located = false; nextLook = -1; for (byte[] c : conf) Arrays.fill(c, (byte) 0); for (boolean[] c : red) Arrays.fill(c, false); }
}
