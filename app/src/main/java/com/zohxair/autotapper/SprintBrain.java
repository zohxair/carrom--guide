package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Drives Apex Sprint. It never looks at the 3D picture: the little map in the corner shows the car's real place to within a few centimetres, thirty
 * times a second. From that and from the buttons it has pressed itself it works out speed, direction and steering, runs the car model ahead to the
 * moment a touch takes effect, and presses or lets go so that the car follows the planned drive ({@link SprintTrack}).
 * Nothing from Android in here, so whole races can be simulated on a computer.
 */
class SprintBrain {
    // the picture (RGBA)
    int w, h, rs, ps; byte[] buf;
    final StringBuilder log = new StringBuilder(); String state = "looking for the little map…";

    // ---------- what to do ----------
    /** Wanted button from now on: -1 left, 0 none, 1 right. */
    int button; boolean change, startTap; float startX, startY, leftX, rightX, buttonY;

    // ---------- learned about the phone (kept for the next race) ----------
    double lag = 0.105;                 // finger → visible in the picture, seconds
    double quick = 1;                   // how much quicker than filmed the steering reacts

    // ================= eyes =================
    static final double CLIP = 23.25, RAD = 5.8;    // the little map is cut off here on its left side
    static final double K = 1.5726;     // map points per metre in the filmed picture (1180 wide)
    boolean mapOk, buttonsOk; double sc, ox, oy, fitErr; float css;           // picture = o + sc * map point
    private double refined = -1; private boolean fitBright;
    private int at(int x, int y, int c) { return buf[y * rs + x * ps + c] & 255; }
    private double px(double x, double y, int c) {
        if (x < 0 || y < 0 || x > w - 2 || y > h - 2) return 0; int i = (int) x, j = (int) y; double f = x - i, g = y - j; return (at(i, j, c) * (1 - f) + at(i + 1, j, c) * f) * (1 - g) + (at(i, j + 1, c) * (1 - f) + at(i + 1, j + 1, c) * f) * g;
    }
    private static final int M = 204; private static final double[] ux = new double[M], uy = new double[M], nx = new double[M], ny = new double[M]; private static final boolean[] use = new boolean[M];
    static {
        for (int i = 0; i < M; i++) { int k = i * SprintTrack.N / M, a = (k + SprintTrack.N - 2) % SprintTrack.N, b = (k + 2) % SprintTrack.N; ux[i] = SprintTrack.cx[k] * K; uy[i] = SprintTrack.cy[k] * K; double dx = SprintTrack.cx[b] - SprintTrack.cx[a], dy = SprintTrack.cy[b] - SprintTrack.cy[a], l = Math.hypot(dx, dy); nx[i] = -dy / l; ny[i] = dx / l; use[i] = ux[i] > 29.5 && Math.hypot(ux[i] - 135, uy[i] - 219) > 13; }
    }
    private double score(double s, double x, double y, int step) {
        double sum = 0; int n = 0; double o = 7.2 * s;
        for (int i = 0; i < M; i += step) { if (!use[i]) continue; double a = x + s * ux[i], b = y + s * uy[i], c = px(a, b, 0), l = px(a + o * nx[i], b + o * ny[i], 0), r = px(a - o * nx[i], b - o * ny[i], 0); sum += Math.max(-40, Math.min(60, c - Math.max(l, r))); n++; }
        return sum / n;
    }
    /** Looks for the outline of the track in the upper right part. */
    private boolean findMap() {
        double best = 0, bs = 0, bx = 0, by = 0;
        for (double c = 345; c <= 440; c += 7) {                                  // width of the screen in web units
            double u = (double) w / c, s = u / 3.0026;
            for (double x = w - 26.3 * u - 221 * s - 7; x <= w - 26.3 * u - 221 * s + 7; x += 1.75) for (double y = 0.16 * h; y < 0.5 * h; y += 1.75) { if (y + 225 * s >= h) break; double q = score(s, x, y, 9); if (q > best) { best = q; bs = s; bx = x; by = y; } }
        }
        if (best < 11) { state = "looking for the little map…"; return false; }
        for (double d = 1; d > 0.2; d *= 0.6) for (int k = 0; k < 6; k++) { boolean up = false; double[][] t = {{0, d, 0}, {0, -d, 0}, {0, 0, d}, {0, 0, -d}, {0.012 * d, -120 * 0.012 * d, -120 * 0.012 * d}, {-0.012 * d, 120 * 0.012 * d, 120 * 0.012 * d}}; for (double[] e : t) { double q = score(bs + e[0], bx + e[1], by + e[2], 3); if (q > best) { best = q; bs += e[0]; bx += e[1]; by += e[2]; up = true; } } if (!up) break; }
        sc = bs; ox = bx; oy = by; double e = fit(); if (e > 0.45) { state = "the little map looks different"; return false; }
        css = (float) (sc * 3.0026); note(String.format(Locale.US, "map found: scale %.4f at %.2f / %.2f, contrast %.0f, fit error %.3f px", sc, ox, oy, best, e)); return true;
    }
    /** Fine adjustment to a small fraction of a pixel: middle of the line at 170 places, least squares for size and place. */
    private double fit() {
        double e = 9;
        for (int it = 0; it < 7; it++) {
            double[][] A = new double[3][4]; double se = 0; int n = 0;
            for (int i = 0; i < M; i++) {
                if (!use[i]) continue; double a = ox + sc * ux[i], b = oy + sc * uy[i], o = 7.6 * sc, lo = px(a - o * nx[i], b - o * ny[i], 0), hi = px(a + o * nx[i], b + o * ny[i], 0), sw = 0, sp = 0, top = 0;
                for (int k = -14; k <= 14; k++) { double f = k / 14.0, v = px(a + f * o * nx[i], b + f * o * ny[i], 0) - (lo + (hi - lo) * (f + 1) / 2) - 3; if (v > 0) { sw += v; sp += v * f * o; top = Math.max(top, v); } }
                if (top < 14 || sw < 5 * top) continue; double d = sp / sw; if (it > 2 && Math.abs(d) > 1.2) continue;
                double[] g = {(ux[i] - 120) * nx[i] + (uy[i] - 120) * ny[i], nx[i], ny[i]}; for (int p = 0; p < 3; p++) { for (int q = 0; q < 3; q++) A[p][q] += g[p] * g[q]; A[p][3] += g[p] * d; } se += d * d; n++;
            }
            if (n < 70) return 9; e = Math.sqrt(se / n);
            for (int p = 0; p < 3; p++) { double v = A[p][p]; if (Math.abs(v) < 1e-9) return 9; for (int q = p; q < 4; q++) A[p][q] /= v; for (int r = 0; r < 3; r++) if (r != p) { double m = A[r][p]; for (int q = p; q < 4; q++) A[r][q] -= m * A[p][q]; } }
            sc += A[0][3]; ox += A[1][3] - 120 * A[0][3]; oy += A[2][3] - 120 * A[0][3];
        }
        return fitErr = e;
    }

    /** The arrows on the two steering buttons. */
    private boolean findButtons() {
        double best = 0; int by = 0; float u = css, xl = 0.2f * w, xr = 0.8f * w;
        for (int y = (int) (0.76f * h); y < h - 12 * u; y++) {
            double on = 0, off = 0, m1 = 999, m2 = 999;
            for (int k = 0; k <= 8; k++) { double f = k / 8.0, dx = (6.0 - 12.0 * f) * u, dy = 10.0 * (1 - f) * u;
                for (int g = -1; g <= 1; g += 2) { double a = px(xl + dx, y + g * dy, 1), b = px(xr - dx, y + g * dy, 1); on += a + b; m1 = Math.min(m1, a); m2 = Math.min(m2, b); off += px(xl + dx + 8 * u, y + g * dy * 0.5, 1) * 0.5 + px(xl + dx - 9 * u, y + g * dy, 1) * 0.5 + px(xr - dx - 8 * u, y + g * dy * 0.5, 1) * 0.5 + px(xr - dx + 9 * u, y + g * dy, 1) * 0.5; } }
            double q = (on - off) / 36 + Math.min(m1, m2) * 0.3; if (q > best) { best = q; by = y; btnContrast = (on - off) / 36; }
        }
        if (btnContrast < 22) return false; leftX = xl; rightX = xr; buttonY = by; buttonsOk = true; note(String.format(Locale.US, "steering buttons at %.0f / %.0f, row %d of %d (contrast %.0f)", xl, xr, by, h, btnContrast)); return true;
    }
    private double btnContrast;

    /** The yellow dot in map points: out = x, y, visible share. False if there is none. */
    private final double[] dot = new double[3]; private double full = 107; private double dimness;
    private boolean findDot(double gx, double gy, double reach) {
        // rough: where is the most yellow?
        int x0 = (int) Math.max(1, ox + sc * Math.max(CLIP - 1, gx - reach)), x1 = (int) Math.min(w - 2, ox + sc * Math.min(232, gx + reach)), y0 = Math.max(rowTop(), (int) (oy + sc * (gy - reach))), y1 = Math.min(rowBottom(), (int) (oy + sc * (gy + reach))); double sx = 0, sy = 0, sw = 0; int step = 1;
        int bn = 0; double bx = 0, by = 0, rad = 5.74 * sc; int r1 = Math.max(1, (int) (rad * 0.8));
        for (int y = y0; y <= y1; y += step) for (int x = x0; x <= x1; x += step) if (yellow(x, y)) { int n = 0; for (int b = -r1; b <= r1; b++) for (int a = -r1; a <= r1; a++) if (x + a > 0 && x + a < w && y + b > 0 && y + b < h && yellow(x + a, y + b)) n++; if (n > bn) { bn = n; bx = x; by = y; sx = x; sy = y; sw = 1; } else if (n == bn) { sx += x; sy += y; sw++; } }
        if (bn < 3) return false; bx = sx / sw; by = sy / sw;
        int edge = (int) Math.floor(ox + sc * CLIP + 0.5); double R = 7.4 * sc, area = 0;                                             // up to the middle of the dark ring; there the weight is linear in how much yellow a pixel holds
        for (int it = 0; it < 6; it++) {
            sx = sy = sw = 0; for (int y = (int) Math.max(rowTop(), by - R - 1); y <= Math.min(rowBottom(), by + R + 1); y++) for (int x = (int) Math.max(0, bx - R - 1); x <= Math.min(w - 1, bx + R + 1); x++) { if ((x - bx) * (x - bx) + (y - by) * (y - by) > R * R) continue; double q = at(x, y, 0) - at(x, y, 2), v = x == edge ? (q + 140) / 335.0 : (q + 20) / 215.0; if (v < 0) v = 0; sw += v; sx += v * x; sy += v * y; }
            if (sw < 2) return false; double a = sx / sw, b = sy / sw, m = Math.abs(a - bx) + Math.abs(b - by); bx = a; by = b; area = sw; if (m < 0.002) break;
        }
        double f = Math.min(1, area / (full * sc * sc)); dot[0] = (bx - ox) / sc; dot[1] = (by - oy) / sc; dot[2] = f;
        if (dot[0] > 60 && area > 85 * sc * sc && area < 135 * sc * sc) full += 0.05 * (area / (sc * sc) - full);          // size of the whole dot on this screen
        if (dot[0] < CLIP + 9 && f < 0.965) {                                       // cut off by the left edge of the map: the visible share tells how far
            double lo = -1, hi = 1; for (int i = 0; i < 30; i++) { double c = (lo + hi) / 2, q = 1 - (Math.acos(c) - c * Math.sqrt(1 - c * c)) / Math.PI; if (q < f) lo = c; else hi = c; } dot[0] = CLIP + RAD * lo;
        }
        return true;
    }
    private boolean yellow(int x, int y) { int o = y * rs + x * ps, r = buf[o] & 255, g = buf[o + 1] & 255, b = buf[o + 2] & 255; return r > 205 && g > 140 && g < 235 && b < 140 && r - b > 100; }

    // ================= where is the car? =================
    /** One explanation of what happens: how late a finger takes effect, how quickly the steering reacts; with the car that follows from it. */
    static final class Guess { int skip = -1, as; boolean snap; double sig, lag, kf, t, bad = 0; final double[] z = new double[6]; double[][] P = new double[6][6]; double e1, e2; }
    private Guess[] all; private Guess best; int measured; private double lastT = -1, lastX, lastY;
    private final double[] evT = new double[4096]; private final int[] evB = new int[4096]; private int nEv;
    private int buttonAt(double t) { for (int i = nEv - 1; i >= 0; i--) if (evT[i] <= t) return evB[i]; return 0; }
    /** When a change of the button begins to act. The game reads its buttons once per picture: a touch acts from the start of the picture interval in which it arrives (snap). */
    private double acts(int i, Guess g) { double x = evT[i] + g.lag; return g.snap ? gridT + FP * Math.floor((x - gridT) / FP) + g.sig : x; }
    private int heldAt(double t, Guess g) { for (int i = nEv - 1; i >= 0; i--) if (acts(i, g) <= t + 1e-7) return i == g.skip ? g.as : evB[i]; return 0; }
    private double nextChange(double t, Guess g) { double r = 1e18; for (int i = nEv - 1; i >= 0; i--) { double a = acts(i, g); if (a > t + 1e-6) r = a; else break; } return r; }
    // the clock of the pictures
    private double gridN, gridT = -1, FP = 1 / 60.0, gridErr = 1, lastPic = -1; private final double[] gaps = new double[64]; private int nGap, offGrid;
    /** Every picture's time, also of those that aren't looked at. */
    void saw(double t) {
        if (lastPic > 0 && t > lastPic) { gaps[nGap++ % 64] = t - lastPic; if (nGap == 12 || nGap % 40 == 0) { int n = Math.min(nGap, 64); double[] a = java.util.Arrays.copyOf(gaps, n); java.util.Arrays.sort(a); double p = a[n * 3 / 10]; for (double f : new double[]{60, 90, 120}) if (Math.abs(p * f - 1) < 0.05) p = 1 / f; if (Math.abs(p / FP - 1) > 0.04 && p > 0.005 && p < 0.05) { FP = p; gridT = -1; gridErr = 1; } } }
        lastPic = t; if (gridT < 0) { gridT = t; gridErr = 0.2; return; } double n = Math.rint((t - gridT) / FP), e = t - gridT - n * FP;
        if (Math.abs(e) < 0.3 * FP) { offGrid = 0; gridN += n; gridT += n * FP + 0.12 * e; if (n > 0) FP = Math.max(FP * 0.999, Math.min(FP * 1.001, FP + 0.004 * e / n)); } else if (++offGrid > 3) { gridN += Math.max(1, n); gridT = t; offGrid = 0; }
        gridErr += 0.03 * (Math.abs(e) / FP - gridErr);
    }
    private static final double DT = 1 / 240.0;

    private void run(Guess g, double[] z, double from, double to, double[][] P) {
        double t = from;
        while (t < to - 1e-6) {
            double dt = Math.min(DT, to - t), c = nextChange(t, g); if (c - t < dt) dt = c - t; int u = heldAt(t, g);
            if (P != null) spread(z, u, dt, g.kf, P); SprintTrack.step(z, u, dt, g.kf); t += dt;
        }
    }
    private final double[][] F = new double[6][6], T1 = new double[6][6];
    private void spread(double[] z, int u, double dt, double kf, double[][] P) {
        for (double[] r : F) java.util.Arrays.fill(r, 0); double v = z[4], c = Math.cos(z[3]), s = Math.sin(z[3]), g = 1 - Math.exp(-SprintTrack.GR * kf * dt), q = SprintTrack.loss(v);
        F[0][0] = F[1][1] = F[2][2] = 1; F[0][3] = -v * s * dt; F[0][4] = c * dt; F[1][3] = v * c * dt; F[1][4] = s * dt; F[2][5] = SprintTrack.W * dt; F[3][2] = g; F[3][3] = 1 - g; F[4][4] = 1 - q * z[5] * z[5] * SprintTrack.PV / Math.max(5, v) * dt; F[4][5] = -2 * q * z[5] * dt; F[5][5] = Math.exp(-(u == 0 ? SprintTrack.KOFF : SprintTrack.KON) * kf * dt);
        for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) { double a = 0; for (int k = 0; k < 6; k++) a += F[i][k] * P[k][j]; T1[i][j] = a; }
        for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) { double a = 0; for (int k = 0; k < 6; k++) a += T1[i][k] * F[j][k]; P[i][j] = a; }
        P[0][0] += QN * 0.002 * dt; P[1][1] += QN * 0.002 * dt; P[2][2] += QN * 0.0025 * dt; P[3][3] += QN * 0.0015 * dt; P[4][4] += QN * 0.6 * dt; P[5][5] += QN * 0.02 * dt;
    }
    static boolean SNAP = false; static double JIT2 = 0.0015, SURE = 0.6; int snaps;
    private void learn(Guess g, double t, double x, double y, double sd) {
        run(g, g.z, g.t, t, g.P); g.t = t; double c = Math.cos(g.z[3]), s = Math.sin(g.z[3]), e = (x - g.z[0]) * c + (y - g.z[1]) * s, step = g.z[4] * FP, sure = Math.sqrt(Math.max(0, c * c * g.P[0][0] + 2 * c * s * g.P[0][1] + s * s * g.P[1][1])), r = JIT;
        // now and then a picture shows the car a whole frame earlier or later than usual: as the frames are 30 cm apart, that can be told and taken out
        if (SNAP && gridErr < 0.2 && step > 0.08 && sure < SURE * step) { double n = Math.rint(e / step); if (Math.abs(n) <= 3) { snaps++; e -= n * step; x -= n * step * c; y -= n * step * s; r = JIT2; } }
        double e1 = one(g, new double[]{c, s}, e, sd * sd + sq(g.z[4] * r), true), e2 = one(g, new double[]{-s, c}, -(x - g.z[0]) * s + (y - g.z[1]) * c, sd * sd, false);
        g.e1 = e1; g.e2 = e2;
    }
    private double one(Guess g, double[] hh, double e, double r, boolean along) {
        double[] ph = new double[6]; for (int i = 0; i < 6; i++) ph[i] = g.P[i][0] * hh[0] + g.P[i][1] * hh[1]; double S = hh[0] * ph[0] + hh[1] * ph[1] + r, n = e * e / S; g.bad = MEM * g.bad + Math.min(30, n) + Math.log(S) * 0.5;
        if (n > 30) { double k = Math.min(400, n / 9); g.P[2][2] += 0.02 * k / 10; g.P[3][3] += 0.02 * k / 10; g.P[4][4] += 1.5 * k; g.P[5][5] += 0.02; g.P[0][0] += e * e * 0.3; g.P[1][1] += e * e * 0.3; for (int i = 0; i < 6; i++) ph[i] = g.P[i][0] * hh[0] + g.P[i][1] * hh[1]; S = hh[0] * ph[0] + hh[1] * ph[1] + r; }      // something the model doesn't know (a wall)
        for (int i = 0; i < 6; i++) g.z[i] += ph[i] / S * e; for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) g.P[i][j] -= ph[i] * ph[j] / S;
        g.z[5] = Math.max(-1, Math.min(1, g.z[5])); g.z[4] = Math.max(0, Math.min(SprintTrack.VM + 2, g.z[4])); double b = g.z[2] - g.z[3]; if (Math.abs(b) > 0.4) g.z[2] = g.z[3] + 0.4 * Math.signum(b); return e;
    }
    static double QN = 0.3, SDD = 0.03, MEM = 0.996, KEEP = 3, JIT = 0.012; private static double sq(double a) { return a * a; }
    private final double[] pl = new double[3];
    static double PRI = 2; static int NL = 45;
    private void begin(double t, double x, double y) {
        // known: an earlier race on this phone has told the delay, so only its surroundings are searched
        SprintTrack.place(x, y, -1, pl); double s = pl[0], d = pl[1], dir = pl[2]; boolean line = s < 6 || s > SprintTrack.LEN - 4; int nl = known ? 11 : NL; double[] kfs = known ? new double[]{quick} : new double[]{1, 2}; all = new Guess[nl * kfs.length]; int k = 0;
        for (double kf : kfs) for (int i = 0; i < nl; i++) { Guess g = all[k++] = new Guess(); g.lag = known ? Math.max(0.02, lag + 0.005 * (i - 5)) : 0.023 + 0.180 / NL * i; g.kf = kf; g.t = t; double[] v = {x, y, dir, dir, line ? 12.4 : 25, 0}; System.arraycopy(v, 0, g.z, 0, 6); double[] p = {0.02, 0.02, line ? 0.003 : 0.15, line ? 0.003 : 0.15, line ? 1.5 : 120, line ? 0.01 : 0.2}; for (int a = 0; a < 6; a++) g.P[a][a] = p[a]; g.bad = PRI * sq((g.lag - lag) / 0.050) + (Math.abs(kf - quick) > 0.1 ? 12 : 0); }
        best = all[0]; for (Guess g : all) if (g.bad < best.bad) best = g;
        prog = line ? (s > 200 ? s - SprintTrack.LEN : s) : s; lastS = s; t0 = t; note(String.format(Locale.US, "%.3f race on: s %.1f d %+.2f", t, s, d));
    }

    // ================= driving =================
    static SprintPlanner race; private SprintPlanner planner; /** The best drive for the whole race (a second or two of arithmetic, once). */ static synchronized SprintPlanner race() { if (race == null) race = SprintPlanner.whole(new SprintTrack.Plan(SprintTrack.NORMAL), 150); return race; } double prog, lastS, t0, tEnd = -1, lapT = -1; boolean racing, over; int presses; double now, worstD, sumD; int nD;
    double cT, cd, cal, cv, csg, cbe, cs;       // the car at the moment the next touch takes effect
    private double lastCmd = -9;

    void reset() { mapOk = buttonsOk = racing = over = startTap = change = false; button = 0; nEv = 0; measured = 0; lastT = -1; refined = -1; fitBright = false; best = null; all = null; log.setLength(0); presses = 0; lastCmd = -9; lapT = tEnd = -1; tapped = -9; worstD = sumD = 0; nD = 0; prog = 0; lost = 0; tries = 0; seenDot = -9; locked = false; lastK = -9e15; hidden = resend = rescue = false; rescues = 0; cross = -1; ghost[0] = ghost[1] = null; ghostOf = -1; lastSend = -9; restT = 1e9; restX = restY = -99; state = "looking for the little map…"; planner = new SprintPlanner(NP, race()); }

    private double mapT; volatile boolean ready = true;       // false while the phone is still getting this code up to speed
    private double tapped = -9, seenDot = -9; private int lost, tries;
    /** A new picture, taken at t (seconds), handled at now. */
    void onFrame(double t, double nowT) {
        now = nowT; startTap = false; if (over) return;
        if (!mapOk) { if (!findMap()) return; mapOk = true; mapT = nowT; }
        if (!buttonsOk && !findButtons()) {
            if (nowT - mapT < 2.5) { if (!racing) { state = "looking for the steering buttons…"; return; } }
            else { leftX = 0.2f * w; rightX = 0.8f * w; buttonY = h - 68 * css; buttonsOk = true; note("steering buttons not seen: uses the usual places"); }
        }
        boolean yes; double gx = 120, gy = 120, reach = 125;
        if (racing && best != null && lost < 12) { double[] z = best.z.clone(); run(best, z, best.t, t, null); gx = z[0] * K; gy = z[1] * K; reach = 14 + 8 * lost; }
        yes = findDot(gx, gy, reach); if (yes && racing && lost > 0) { SprintTrack.place(dot[0] / K, dot[1] / K, -1, pl); if (Math.abs(pl[1]) > 7) yes = false; }          // something else that is yellow
        if (!yes) {
            lost++; if (!racing) { waiting(t); return; } double gone = t - seenDot; boolean end = prog > 2 * SprintTrack.LEN - 8;
            if (end && gone > 0.10) lapTwo(seenDot, "race over"); else if (gone > 5) finish("the car is gone from the map"); else if (gone > 0.35 && !hidden) { hidden = true; hideT = now; note(String.format(Locale.US, "%.3f the car can't be seen (s %.0f): turns left", t, prog)); }
            return;
        }
        double x = dot[0] / K, y = dot[1] / K;
        if (!racing) {
            SprintTrack.place(x, y, -1, pl); if (Math.abs(pl[1]) > 6.5) { waiting(t); return; }      // before the start the dot sits in the middle of the map
            racing = true; seenDot = t; lastX = x; lastY = y; lastT = t; begin(t, x, y); measured = 1; refit(t); state = "driving"; return;
        }
        lost = 0; seenDot = t; if (!fitBright && t - t0 > 0.12) refit(t);
        if (Math.hypot(x - restX, y - restY) > 0.25) { restX = x; restY = y; restT = t; } else if (prog > 2 * SprintTrack.LEN - 3 && t - restT > 0.25) { lapTwo(restT, "race over"); return; }
        if (t - lastT < 0.13 && Math.hypot(x - lastX, y - lastY) < Math.max(0.006, 0.35 * best.z[4] * (t - lastT) * (dot[2] > 0.96 ? 1 : 0.6))) return;            // the map is only redrawn every second or third picture: this is still the old one
        double dx = x - lastX, dy = y - lastY, dt = t - lastT; lastX = x; lastY = y; lastT = t; measured++; double far = Math.hypot(x - gx / K, y - gy / K); if (hidden || far > (dot[2] > 0.96 ? 2 : 3)) { again(t, x, y, dx, dy, dt, far); return; }
        double sd = dot[2] > 0.96 ? SDD : dot[2] > 0.5 ? 0.12 : dot[2] > 0.1 ? 0.22 : 9; if (sd < 5) { doubt(t); for (Guess g : all) learn(g, t, x, y, sd); for (Guess g : ghost) if (g != null) learn(g, t, x, y, sd); ghostN++; }
        if (Math.abs(best.lag - calm) > 0.009) { calm = best.lag; calmT = t; } if (LOCK && !locked && t - t0 > 2.2 && t - calmT > 1.2 && presses > 22 && gridErr < 0.12) lockOn();
        Guess b = best; for (Guess g : all) if (g.bad < b.bad) b = g; if (b != best && b.bad < best.bad - KEEP) best = b;
        for (Guess g : ghost) if (g != null && ghostN >= 3 && g.bad < best.bad - LOST && ghostOf == nEv - 1 && button != 0 && t - lastSend > 0.2) { touchLost(g, t); break; }
        SprintTrack.place(best.z[0], best.z[1], lastS, pl); double ds = pl[0] - lastS; if (ds < -SprintTrack.LEN / 2) ds += SprintTrack.LEN; if (ds > SprintTrack.LEN / 2) ds -= SprintTrack.LEN; double was = prog; prog += ds; lastS = pl[0];
        if (prog > 2 * SprintTrack.LEN - 30 && prog < 2 * SprintTrack.LEN) cross = t + (2 * SprintTrack.LEN - prog) / Math.max(5, best.z[4]);
        if (was < SprintTrack.LEN && prog >= SprintTrack.LEN) { lapT = t - (prog - SprintTrack.LEN) / Math.max(5, best.z[4]); note(String.format(Locale.US, "%.3f LAP 1 done: about %.2f s, mean error %.2f m, worst %.2f m, lag %.0f ms x%.1f", t, lapT - t0, sumD / Math.max(1, nD), worstD, best.lag * 1000, best.kf)); worstD = sumD = 0; nD = 0; }
        if (prog >= 2 * SprintTrack.LEN + 1.5) { lapTwo(t - (prog - 2 * SprintTrack.LEN) / Math.max(5, best.z[4]), "race over"); return; }
        double[] w = race.at(Math.max(0, prog)); double dev = Math.abs(pl[1] - w[1]); sumD += dev; nD++; worstD = Math.max(worstD, dev);
        if (measured % 6 == 0) note(String.format(Locale.US, "%.3f s %.1f d %+.2f (plan %+.2f) v %.1f (%.1f) steer %+.2f lag %.0f %+.0f x%.1f miss %+.2f %+.2f vis %.2f", t, prog, pl[1], w[1], best.z[4], w[5], best.z[5], best.lag * 1000, best.snap ? best.sig * 1000 : 99, best.kf, best.e1, best.e2, dot[2]));
    }
    private boolean hidden; private double hideT, restX, restY, restT, lastSend = -9; /** Lift the finger and press the same button once more. */ boolean resend;
    private double cross = -1; private void lapTwo(double t, String why) { if (cross > 0 && Math.abs(cross - t) < 0.3) t = cross; tEnd = t; note(String.format(Locale.US, "%.3f LAP 2 done: about %.2f s, mean error %.2f m, worst %.2f m, lag %.0f ms x%.1f", t, tEnd - lapT, sumD / Math.max(1, nD), worstD, best.lag * 1000, best.kf)); finish(why); }
    /** Lost track of it (wall, lost touch, hidden): starts again from the place that can be seen, keeping what it knows about the phone. */
    private void again(double t, double x, double y, double dx, double dy, double dt, double far) {
        hidden = false; ghost[0] = ghost[1] = null; ghostOf = nEv - 1; SprintTrack.place(x, y, -1, pl); double v = Math.min(45, Math.hypot(dx, dy) / Math.max(0.015, dt)), dir = pl[2]; if (dt < 0.2 && v > 5) { double q = Math.atan2(dy, dx) - dir; q -= 2 * Math.PI * Math.rint(q / (2 * Math.PI)); if (Math.abs(q) < 1.2) dir += q; } note(String.format(Locale.US, "%.3f picks up the car again: %.1f m off, s %.1f d %+.2f v %.1f", t, far, pl[0], pl[1], v));
        for (Guess g : all) { double sg = Math.max(-1, Math.min(1, g.z[5])); g.t = t; double[] z = {x, y, dir, dir, v, sg * 0.5}; System.arraycopy(z, 0, g.z, 0, 6); double[] p = {0.03, 0.03, 0.2, 0.2, 60, 0.3}; for (int a = 0; a < 6; a++) for (int b = 0; b < 6; b++) g.P[a][b] = a == b ? p[a] : 0; }
        double ds = pl[0] - lastS; if (ds < -SprintTrack.LEN / 2) ds += SprintTrack.LEN; if (ds > SprintTrack.LEN / 2) ds -= SprintTrack.LEN; prog += ds; lastS = pl[0]; planner.tG = -1; if (button != 0 && t - lastSend > 0.25) { resend = true; lastSend = t; }
    }
    /** Beside the best explanation run two others: the last change of the button never reached the game (finger up, or still the old button). */
    private final Guess[] ghost = new Guess[2]; private int ghostOf = -1, ghostN; static double LOST = 9;
    private void doubt(double t) {
        int e = nEv - 1; while (e >= 0 && acts(e, best) > t) e--; if (e < 0 || e == ghostOf || acts(e, best) < best.t - 1e-9) return; ghostOf = e; ghostN = 0;
        for (int j = 0; j < 2; j++) { int as = j == 0 || e == 0 ? 0 : evB[e - 1]; ghost[j] = null; if (as == evB[e] || j == 1 && as == 0) continue; Guess g = ghost[j] = new Guess(); same(g, best); g.lag = best.lag; g.kf = best.kf; g.snap = best.snap; g.sig = best.sig; g.bad = best.bad; g.skip = e; g.as = as; }
    }
    private static void same(Guess to, Guess g) { to.t = g.t; System.arraycopy(g.z, 0, to.z, 0, 6); for (int i = 0; i < 6; i++) System.arraycopy(g.P[i], 0, to.P[i], 0, 6); }
    private void touchLost(Guess g, double t) {
        note(String.format(Locale.US, "%.3f the last touch (%d) didn't arrive, button is %d (%.1f against %.1f): touches again", t, evB[ghostOf], g.as, g.bad, best.bad)); evB[ghostOf] = g.as; for (Guess o : all) { double f = o.bad; if (o.kf == g.kf) same(o, g); o.bad = f; } best.bad = Math.min(best.bad, g.bad);
        ghost[0] = ghost[1] = null; lastSend = t; if (nEv < evT.length) { evT[nEv] = Math.max(now, t) + SEND; evB[nEv++] = button; } resend = true;
    }
    static boolean LOCK = false; private boolean locked; private double calm = -1, calmT; double sigK, lagK = -1; private static final double[] SIG = {-0.014, -0.010, -0.006, -0.002, 0.002, 0.006};
    /** Enough touches seen: now the finer question, at which moment within a picture the game reads the buttons. */
    private void lockOn() {
        locked = true; Guess[] n = new Guess[1 + SIG.length * 6]; int k = 0; n[k++] = best; for (double sig : SIG) for (int j = 0; j < 6; j++) { Guess g = n[k++] = new Guess(); same(g, best); g.snap = true; g.sig = sig; g.lag = best.lag + FP / 2 - sig + 0.0033 * (j - 2.5); g.kf = best.kf; g.bad = best.bad; } all = n;
        note(String.format(Locale.US, "locks on to the pictures: %.2f ms apart (off %.0f%%), lag so far %.0f ms", FP * 1000, gridErr * 100, best.lag * 1000));
    }
    private void refit(double t) { double a = sc, b = ox, c = oy, e = fit(); if (e > 0.4 || Math.abs(sc - a) > 0.012 || Math.abs(ox - b) > 3 || Math.abs(oy - c) > 3) { sc = a; ox = b; oy = c; if (t - t0 > 2) fitBright = true; return; } if (t - t0 > 0.1) { fitBright = true; note(String.format(Locale.US, "map again: scale %.4f at %.2f / %.2f, error %.3f px", sc, ox, oy, e)); } }
    /** Before the race: touch the hint so that it starts. */
    private void waiting(double t) {
        state = "ready: starts the race"; if (!buttonsOk || !ready) return; if (now - tapped < 1.2) return; tapped = now; startTap = true; startX = 0.5f * w; startY = tries % 2 == 0 ? buttonY - 62 * css : 0.45f * h; tries++; note(String.format(Locale.US, "%.3f touches the start hint at %.0f / %.0f", t, startX, startY));
    }
    private void finish(String why) { note(why + String.format(Locale.US, " (%d button changes)", presses)); over = true; racing = false; if (best != null) { lag = best.lag; quick = best.kf; } if (button != 0) { button = 0; change = true; } state = why; }

    static final double SEND = 0.003; static double GAP = 0.014; private boolean rescue; int rescues; static int ROUNDS = 1, NP = 5;
    private static final double[] RHO = {0.25, 0.5, 0.75}; private double lastK, lastTick; boolean known; /** When tick() wants to be called next. */ double nextTick;
    /** Between pictures too, every few milliseconds: press, let go or stay? */
    void tick(double nowT) {
        now = nowT; nextTick = now + 0.004;
        change = false; if (!racing || best == null || measured < 2) return; if (hidden) { int b = (now - hideT) % 1.5 < 0.45 ? -1 : 0; if (button != b) set(b); return; } Guess g = best; double te;
        if (g.snap) {                                                             // one decision per picture, sent so that it arrives in the middle between two readings of the buttons
            double rho = prog < SprintTrack.LEN - 30 && !known ? RHO[presses % 3] : 0.5, f = (now + SEND + g.lag - gridT) / FP - rho, k = Math.floor(f + 0.03); double kk = k + gridN; if (kk <= lastK) { nextTick = now + Math.max(0.0007, (k + 1 - f) * FP); return; } if (now - lastTick < 0.6 * FP) { nextTick = now + 0.001; return; }
            lastK = kk; lastTick = now; nextTick = now + Math.max(0.0007, (k + 1 - f) * FP); te = gridT + k * FP + g.sig;
        } else { te = now + SEND + g.lag; nextTick = now + 0.0045; }
        double[] z = g.z.clone(); if (te < g.t) te = g.t; if (te - g.t > 0.6) { if (button != 0) set(0); return; } run(g, z, g.t, te, null);
        SprintTrack.place(z[0], z[1], lastS, pl); double s = pl[0], ds = s - lastS; if (ds < -SprintTrack.LEN / 2) ds += SprintTrack.LEN; if (ds > SprintTrack.LEN / 2) ds -= SprintTrack.LEN;
        cT = te; cs = prog + ds; if (cs > 2 * SprintTrack.LEN + 0.3 || prog > 2 * SprintTrack.LEN - 3 && seenDot - restT > 0.09 && restT > t0) { if (button != 0) set(0); return; } cd = pl[1]; cal = z[3] - pl[2]; cal -= 2 * Math.PI * Math.rint(cal / (2 * Math.PI)); cbe = z[2] - z[3]; cv = z[4]; csg = z[5];
        double[] w = race.at(Math.max(0, cs)); double od = Math.abs(cd - w[1]), oa = Math.abs(cal - w[2]), ov = w[5] - cv; if (!rescue && (od > 2 || oa > 0.6 || ov > 10)) { rescue = true; rescues++; note(String.format(Locale.US, "%.3f far from the line (s %.0f d %+.2f angle %+.2f v %.0f): back to it first", now, cs, cd, cal, cv)); } else if (rescue && od < 1.1 && oa < 0.3 && ov < 16) { rescue = false; planner.tG = -1; }
        if (rescue) { if (now - lastCmd < 0.03) return; double al = w[2] * Math.min(1, cv / w[5]) + Math.max(-0.45, Math.min(0.45, 0.13 * (w[1] - cd))), k = SprintTrack.kappa(cs), want = Math.max(-1, Math.min(1, (k * cv * Math.cos(cal) / Math.max(0.3, 1 - k * cd) + 4 * (al - cal)) / SprintTrack.W)); int b = want > csg + 0.12 ? 1 : want < csg - 0.12 ? -1 : 0; if (b != button) set(b); return; }
        planner.ahead(te, cs, cd, cal, cbe, csg, cv, g.kf, measured < 4 ? 12 : ROUNDS); int b = planner.decide(button, now - lastCmd >= GAP); if (b == 9) { planner.tG = -1; return; } if (b != button) set(b);
    }
    private void set(int b) { button = b; change = true; lastCmd = now; presses++; if (nEv == evT.length) { System.arraycopy(evT, 2048, evT, 0, 2048); System.arraycopy(evB, 2048, evB, 0, 2048); nEv = 2048; } evT[nEv] = now + SEND; evB[nEv++] = b; }
    /** The system took the finger away. */
    void lostFinger(double t) { if (button != 0) { button = 0; if (nEv == evT.length) nEv = 0; evT[nEv] = t; evB[nEv++] = 0; } }

    double lagNow() { return best == null ? lag : best.lag; }
    /** The rows of the picture that are needed once the map has been found. */
    int rowTop() { return (int) Math.max(0, oy + sc * 8); } int rowBottom() { return (int) Math.min(h - 1, oy + sc * 246); }
    double lapOne() { return lapT < 0 ? -1 : lapT - t0; } double lapTwo() { return tEnd < 0 ? -1 : tEnd - lapT; } double clock(double t) { return lapT < 0 ? t - t0 : t - lapT; } int lap() { return prog < SprintTrack.LEN ? 1 : 2; } double speed() { return best == null ? 0 : best.z[4]; } double offset() { return pl[1]; }
    void what(float[] f, double t) { f[1] = (float) dot[0]; f[2] = (float) dot[1]; f[3] = (float) dot[2]; f[4] = measured; f[5] = button; if (best != null) { f[6] = (float) prog; f[7] = (float) best.z[0]; f[8] = (float) best.z[1]; f[9] = (float) best.z[4]; f[10] = (float) best.z[5]; f[11] = (float) best.lag * 1000; f[12] = (float) best.kf; f[13] = (float) best.e1; f[14] = (float) best.e2; } }
    String touches() { StringBuilder b = new StringBuilder("\ntouches (race time: button): "); for (int i = 0; i < nEv; i++) b.append(String.format(Locale.US, "%.3f:%d ", evT[i] - t0, evB[i])); return b.append('\n').toString(); }

    /** Drives a race against its own car model for a while, so that the phone has compiled everything before the real one starts. Returns how long a decision takes, ms. */
    static double warmUp(double seconds) {
        SprintBrain b = new SprintBrain(); int W = 540, H = 1170; byte[] p = new byte[W * H * 4]; long t0 = System.nanoTime(); double used = 0; int n = 0; double[] q = new double[3];
        while ((System.nanoTime() - t0) / 1e9 < seconds) {
            b.w = W; b.h = H; b.rs = W * 4; b.ps = 4; b.buf = p; b.reset(); b.mapOk = b.buttonsOk = true; b.sc = 0.457; b.ox = 402; b.oy = 325; b.css = 1.374f; double[] z = {SprintTrack.cx[0], SprintTrack.cy[0], 0, 0, 12.2, 0}; SprintTrack.place(z[0], z[1], -1, q); z[2] = z[3] = q[2]; double t = 1;
            for (int f = 0; f < 1500 && !b.over && (System.nanoTime() - t0) / 1e9 < seconds; f++) {
                double u = b.buttonAt(t - 0.08); b.saw(t + 1 / 60.0); for (int i = 0; i < 4; i++) SprintTrack.step(z, u, 1 / 240.0, 1); t += 1 / 60.0;
                if (f % 2 == 0) { java.util.Arrays.fill(p, 325 * W * 4, 440 * W * 4, (byte) 100); double x = b.ox + b.sc * z[0] * K, y = b.oy + b.sc * z[1] * K; for (int j = (int) y - 5; j <= y + 5; j++) for (int i = (int) x - 5; i <= x + 5; i++) if (i >= 0 && i < W) { boolean in = Math.hypot(i - x, j - y) < 5.8 * b.sc; int o = (j * W + i) * 4; p[o] = (byte) (in ? 255 : 16); p[o + 1] = (byte) (in ? 200 : 30); p[o + 2] = (byte) (in ? 60 : 36); } }
                b.onFrame(t, t); long c = System.nanoTime(); for (int i = 0; i < 3; i++) b.tick(t + i * 0.005); used = 0.98 * used + 0.02 * (System.nanoTime() - c) / 3e6; n++;
            }
        }
        return used;
    }
    void note(String s) { if (log.length() < 90000) log.append(s).append('\n'); }
}
