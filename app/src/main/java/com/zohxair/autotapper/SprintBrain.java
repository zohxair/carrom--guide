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
    static final class Guess { int skip = -1, as; double lag, kf, t, bad = 0; final double[] z = new double[6]; double[][] P = new double[6][6]; double e1, e2; }
    private Guess[] all; private Guess best; int measured; private double lastT = -1, lastX, lastY;
    private final double[] evT = new double[4096]; private final int[] evB = new int[4096]; private int nEv;
    private int buttonAt(double t) { for (int i = nEv - 1; i >= 0; i--) if (evT[i] <= t) return evB[i]; return 0; }
    private int heldAt(double t, Guess g) { for (int i = nEv - 1; i >= 0; i--) if (evT[i] <= t) return i == g.skip ? g.as : evB[i]; return 0; }
    private double nextChange(double t) { double r = 1e18; for (int i = nEv - 1; i >= 0; i--) { if (evT[i] > t + 1e-7) r = evT[i]; else break; } return r; }
    private static final double DT = 1 / 240.0;

    private void run(Guess g, double[] z, double from, double to, double[][] P) {
        double t = from;
        while (t < to - 1e-6) {
            double dt = Math.min(DT, to - t), c = nextChange(t - g.lag) + g.lag; if (c > t + 1e-6 && c - t < dt) dt = c - t; int u = heldAt(t - g.lag + 1e-7, g);
            if (P != null) spread(z, u, dt, g.kf, P); SprintTrack.step(z, u, dt, g.kf); t += dt;
        }
    }
    private final double[][] F = new double[6][6], T1 = new double[6][6];
    private void spread(double[] z, int u, double dt, double kf, double[][] P) {
        for (double[] r : F) java.util.Arrays.fill(r, 0); double v = z[4], c = Math.cos(z[3]), s = Math.sin(z[3]), g = 1 - Math.exp(-SprintTrack.GR * kf * dt), q = SprintTrack.loss(v);
        F[0][0] = F[1][1] = F[2][2] = 1; F[0][3] = -v * s * dt; F[0][4] = c * dt; F[1][3] = v * c * dt; F[1][4] = s * dt; F[2][5] = SprintTrack.W * dt; F[3][2] = g; F[3][3] = 1 - g; F[4][4] = 1 - q * z[5] * z[5] * SprintTrack.PV / Math.max(5, v) * dt; F[4][5] = -2 * q * z[5] * dt; F[5][5] = Math.exp(-(u == 0 ? SprintTrack.KOFF : SprintTrack.KON) * kf * dt);
        for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) { double a = 0; for (int k = 0; k < 6; k++) a += F[i][k] * P[k][j]; T1[i][j] = a; }
        for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) { double a = 0; for (int k = 0; k < 6; k++) a += T1[i][k] * F[j][k]; P[i][j] = a; }
        P[0][0] += 0.002 * dt; P[1][1] += 0.002 * dt; P[2][2] += 0.0025 * dt; P[3][3] += 0.0015 * dt; P[4][4] += 0.6 * dt; P[5][5] += 0.02 * dt;
    }
    private void learn(Guess g, double t, double x, double y, double sd) {
        run(g, g.z, g.t, t, g.P); g.t = t; double c = Math.cos(g.z[3]), s = Math.sin(g.z[3]);
        double e1 = one(g, new double[]{c, s}, (x - g.z[0]) * c + (y - g.z[1]) * s, sd * sd + sq(g.z[4] * JIT), true), e2 = one(g, new double[]{-s, c}, -(x - g.z[0]) * s + (y - g.z[1]) * c, sd * sd, false);
        g.e1 = e1; g.e2 = e2;
    }
    private double one(Guess g, double[] hh, double e, double r, boolean along) {
        double[] ph = new double[6]; for (int i = 0; i < 6; i++) ph[i] = g.P[i][0] * hh[0] + g.P[i][1] * hh[1]; double S = hh[0] * ph[0] + hh[1] * ph[1] + r, n = e * e / S; g.bad = MEM * g.bad + Math.min(30, n) + Math.log(S) * 0.5;
        if (n > 30) { double k = Math.min(400, n / 9); g.P[2][2] += 0.02 * k / 10; g.P[3][3] += 0.02 * k / 10; g.P[4][4] += 1.5 * k; g.P[5][5] += 0.02; g.P[0][0] += e * e * 0.3; g.P[1][1] += e * e * 0.3; for (int i = 0; i < 6; i++) ph[i] = g.P[i][0] * hh[0] + g.P[i][1] * hh[1]; S = hh[0] * ph[0] + hh[1] * ph[1] + r; }      // something the model doesn't know (a wall)
        for (int i = 0; i < 6; i++) g.z[i] += ph[i] / S * e; for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) g.P[i][j] -= ph[i] * ph[j] / S;
        g.z[5] = Math.max(-1, Math.min(1, g.z[5])); g.z[4] = Math.max(0, Math.min(SprintTrack.VM + 2, g.z[4])); double b = g.z[2] - g.z[3]; if (Math.abs(b) > 0.4) g.z[2] = g.z[3] + 0.4 * Math.signum(b); return e;
    }
    static double MEM = 0.996, KEEP = 3, JIT = 0.008; private static double sq(double a) { return a * a; }
    private final double[] pl = new double[3];
    private void begin(double t, double x, double y) {
        SprintTrack.place(x, y, -1, pl); double s = pl[0], d = pl[1], dir = pl[2]; boolean line = s < 6 || s > SprintTrack.LEN - 4; int nl = 15; double[] kfs = {1, 2}; all = new Guess[nl * kfs.length]; int k = 0;
        for (double kf : kfs) for (int i = 0; i < nl; i++) { Guess g = all[k++] = new Guess(); g.lag = 0.023 + 0.012 * i; g.kf = kf; g.t = t; double[] v = {x, y, dir, dir, line ? 12.4 : 25, 0}; System.arraycopy(v, 0, g.z, 0, 6); double[] p = {0.02, 0.02, line ? 0.003 : 0.15, line ? 0.003 : 0.15, line ? 1.5 : 120, line ? 0.01 : 0.2}; for (int a = 0; a < 6; a++) g.P[a][a] = p[a]; g.bad = 9 * sq((g.lag - lag) / 0.030) + (Math.abs(kf - quick) > 0.1 ? 12 : 0); }
        best = all[0]; for (Guess g : all) if (g.bad < best.bad) best = g;
        prog = line ? (s > 200 ? s - SprintTrack.LEN : s) : s; lastS = s; t0 = t; note(String.format(Locale.US, "%.3f race on: s %.1f d %+.2f", t, s, d));
    }

    // ================= driving =================
    SprintTrack.Plan lap1, lap2; double prog, lastS, t0, tEnd = -1, lapT = -1; boolean racing, over; int presses; double now, worstD, sumD; int nD;
    double cd, cal, cv, csg, cbe, cs;       // the car at the moment the next touch takes effect
    private double lastCmd = -9;

    void reset() { mapOk = buttonsOk = racing = over = startTap = change = false; button = 0; nEv = 0; measured = 0; lastT = -1; refined = -1; fitBright = false; best = null; all = null; log.setLength(0); presses = 0; lastCmd = -9; lapT = tEnd = -1; tapped = -9; worstD = sumD = 0; nD = 0; prog = 0; lost = 0; tries = 0; seenDot = -9; tG = -1; mu = 0; hidden = resend = false; ghost[0] = ghost[1] = null; ghostOf = -1; lastSend = -9; restT = 1e9; restX = restY = -99; state = "looking for the little map…"; if (lap1 == null) { lap1 = new SprintTrack.Plan(SprintTrack.NORMAL); lap2 = lap1; } }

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
        double sd = dot[2] > 0.96 ? 0.05 : dot[2] > 0.5 ? 0.12 : dot[2] > 0.1 ? 0.22 : 9; if (sd < 5) { doubt(t); for (Guess g : all) learn(g, t, x, y, sd); for (Guess g : ghost) if (g != null) learn(g, t, x, y, sd); ghostN++; }
        Guess b = best; for (Guess g : all) if (g.bad < b.bad) b = g; if (b != best && b.bad < best.bad - KEEP) best = b;
        for (Guess g : ghost) if (g != null && ghostN >= 3 && g.bad < best.bad - LOST && ghostOf == nEv - 1 && button != 0 && t - lastSend > 0.2) { touchLost(g, t); break; }
        SprintTrack.place(best.z[0], best.z[1], lastS, pl); double ds = pl[0] - lastS; if (ds < -SprintTrack.LEN / 2) ds += SprintTrack.LEN; if (ds > SprintTrack.LEN / 2) ds -= SprintTrack.LEN; double was = prog; prog += ds; lastS = pl[0];
        if (was < SprintTrack.LEN && prog >= SprintTrack.LEN) { lapT = t - (prog - SprintTrack.LEN) / Math.max(5, best.z[4]); note(String.format(Locale.US, "%.3f LAP 1 done: about %.2f s, mean error %.2f m, worst %.2f m, lag %.0f ms x%.1f", t, lapT - t0, sumD / Math.max(1, nD), worstD, best.lag * 1000, best.kf)); worstD = sumD = 0; nD = 0; }
        if (prog >= 2 * SprintTrack.LEN + 1.5) { lapTwo(t - (prog - 2 * SprintTrack.LEN) / Math.max(5, best.z[4]), "race over"); return; }
        int i = index(prog); double dev = Math.abs(pl[1] - plan().d[i]); sumD += dev; nD++; worstD = Math.max(worstD, dev);
        if (measured % 6 == 0) note(String.format(Locale.US, "%.3f s %.1f d %+.2f (plan %+.2f) v %.1f (%.1f) steer %+.2f lag %.0f x%.1f miss %+.2f %+.2f vis %.2f", t, prog, pl[1], plan().d[i], best.z[4], plan().v[i], best.z[5], best.lag * 1000, best.kf, best.e1, best.e2, dot[2]));
    }
    private boolean hidden; private double hideT, restX, restY, restT, lastSend = -9; /** Lift the finger and press the same button once more. */ boolean resend;
    private void lapTwo(double t, String why) { tEnd = t; note(String.format(Locale.US, "%.3f LAP 2 done: about %.2f s, mean error %.2f m, worst %.2f m, lag %.0f ms x%.1f", t, tEnd - lapT, sumD / Math.max(1, nD), worstD, best.lag * 1000, best.kf)); finish(why); }
    /** Lost track of it (wall, lost touch, hidden): starts again from the place that can be seen, keeping what it knows about the phone. */
    private void again(double t, double x, double y, double dx, double dy, double dt, double far) {
        hidden = false; ghost[0] = ghost[1] = null; ghostOf = nEv - 1; SprintTrack.place(x, y, -1, pl); double v = Math.min(45, Math.hypot(dx, dy) / Math.max(0.015, dt)), dir = pl[2]; if (dt < 0.2 && v > 5) { double q = Math.atan2(dy, dx) - dir; q -= 2 * Math.PI * Math.rint(q / (2 * Math.PI)); if (Math.abs(q) < 1.2) dir += q; } note(String.format(Locale.US, "%.3f picks up the car again: %.1f m off, s %.1f d %+.2f v %.1f", t, far, pl[0], pl[1], v));
        for (Guess g : all) { double sg = Math.max(-1, Math.min(1, g.z[5])); g.t = t; double[] z = {x, y, dir, dir, v, sg * 0.5}; System.arraycopy(z, 0, g.z, 0, 6); double[] p = {0.03, 0.03, 0.2, 0.2, 60, 0.3}; for (int a = 0; a < 6; a++) for (int b = 0; b < 6; b++) g.P[a][b] = a == b ? p[a] : 0; }
        double ds = pl[0] - lastS; if (ds < -SprintTrack.LEN / 2) ds += SprintTrack.LEN; if (ds > SprintTrack.LEN / 2) ds -= SprintTrack.LEN; prog += ds; lastS = pl[0]; tG = -1; if (button != 0 && t - lastSend > 0.25) { resend = true; lastSend = t; }
    }
    /** Beside the best explanation run two others: the last change of the button never reached the game (finger up, or still the old button). */
    private final Guess[] ghost = new Guess[2]; private int ghostOf = -1, ghostN; static double LOST = 9;
    private void doubt(double t) {
        int e = nEv - 1; while (e >= 0 && evT[e] + best.lag > t) e--; if (e < 0 || e == ghostOf || evT[e] + best.lag < best.t - 1e-9) return; ghostOf = e; ghostN = 0;
        for (int j = 0; j < 2; j++) { int as = j == 0 || e == 0 ? 0 : evB[e - 1]; ghost[j] = null; if (as == evB[e] || j == 1 && as == 0) continue; Guess g = ghost[j] = new Guess(); same(g, best); g.lag = best.lag; g.kf = best.kf; g.bad = best.bad; g.skip = e; g.as = as; }
    }
    private static void same(Guess to, Guess g) { to.t = g.t; System.arraycopy(g.z, 0, to.z, 0, 6); for (int i = 0; i < 6; i++) System.arraycopy(g.P[i], 0, to.P[i], 0, 6); }
    private void touchLost(Guess g, double t) {
        note(String.format(Locale.US, "%.3f the last touch (%d) didn't arrive, button is %d (%.1f against %.1f): touches again", t, evB[ghostOf], g.as, g.bad, best.bad)); evB[ghostOf] = g.as; for (Guess o : all) { double f = o.bad; if (Math.abs(o.lag - g.lag) < 0.03 && o.kf == g.kf) same(o, g); o.bad = f; } best.bad = Math.min(best.bad, g.bad);
        ghost[0] = ghost[1] = null; lastSend = t; if (nEv < evT.length) { evT[nEv] = Math.max(now, t) + SEND; evB[nEv++] = button; } resend = true;
    }
    private void refit(double t) { double a = sc, b = ox, c = oy, e = fit(); if (e > 0.4 || Math.abs(sc - a) > 0.012 || Math.abs(ox - b) > 3 || Math.abs(oy - c) > 3) { sc = a; ox = b; oy = c; if (t - t0 > 2) fitBright = true; return; } if (t - t0 > 0.1) { fitBright = true; note(String.format(Locale.US, "map again: scale %.4f at %.2f / %.2f, error %.3f px", sc, ox, oy, e)); } }
    /** Before the race: touch the hint so that it starts. */
    private void waiting(double t) {
        state = "ready: starts the race"; if (!buttonsOk || !ready) return; if (now - tapped < 1.2) return; tapped = now; startTap = true; startX = 0.5f * w; startY = tries % 2 == 0 ? buttonY - 62 * css : 0.45f * h; tries++; note(String.format(Locale.US, "%.3f touches the start hint at %.0f / %.0f", t, startX, startY));
    }
    private void finish(String why) { note(why + String.format(Locale.US, " (%d button changes)", presses)); over = true; racing = false; if (best != null) { lag = best.lag; quick = best.kf; } if (button != 0) { button = 0; change = true; } state = why; }
    private SprintTrack.Plan plan() { return prog < SprintTrack.LEN ? lap1 : lap2; }
    private static int index(double p) { return Math.max(0, Math.min(816, (int) Math.round(p / SprintTrack.Plan.DS))); }

    static final double SEND = 0.003, T = 1 / 60.0; static final int H = 10; static double GAP = 0.030;
    /** Between pictures too, every few milliseconds: press, let go or stay? */
    void tick(double nowT) {
        now = nowT; change = false; if (!racing || best == null || measured < 2) return; if (hidden) { int b = (now - hideT) % 1.5 < 0.45 ? -1 : 0; if (button != b) set(b); return; } Guess g = best; double[] z = g.z.clone(); double te = now + SEND + g.lag; if (te < g.t) te = g.t; if (te - g.t > 0.6) { if (button != 0) set(0); return; } run(g, z, g.t, te, null);
        SprintTrack.place(z[0], z[1], lastS, pl); double s = pl[0], ds = s - lastS; if (ds < -SprintTrack.LEN / 2) ds += SprintTrack.LEN; if (ds > SprintTrack.LEN / 2) ds -= SprintTrack.LEN;
        cs = prog + ds; if (cs > 2 * SprintTrack.LEN + 0.3 || prog > 2 * SprintTrack.LEN - 3 && seenDot - restT > 0.09 && restT > t0) { if (button != 0) set(0); return; } cd = pl[1]; cal = z[3] - pl[2]; cal -= 2 * Math.PI * Math.rint(cal / (2 * Math.PI)); cbe = z[2] - z[3]; cv = z[4]; csg = z[5];
        kq = g.kf; eoff = 1 - Math.exp(-SprintTrack.KOFF * kq * T); eon = 1 - Math.exp(-SprintTrack.KON * kq * T); gk = SprintTrack.GR * kq; eg = 1 - Math.exp(-gk * T);
        ahead(te); best0 = 1e18; bestB = button; boolean may = now - lastCmd >= GAP; k0 = h1 > T + 0.004 ? 0 : 1; dt0 = k0 == 0 ? h1 - T : h1; off0 = 1 - Math.exp(-SprintTrack.KOFF * kq * dt0); on0 = 1 - Math.exp(-SprintTrack.KON * kq * dt0); eg0 = 1 - Math.exp(-gk * dt0);     // the pieces end on the time grid of the look-ahead
        search(k0, cs, cd, cal, cbe, csg, cv, button, 0, may ? 9 : 0, 0, button);
        if (!(best0 < 1e17)) { tG = -1; return; } if (bestB != button) set(bestB);
    }
    private void set(int b) { button = b; change = true; lastCmd = now; presses++; if (nEv == evT.length) { System.arraycopy(evT, 2048, evT, 0, 2048); System.arraycopy(evB, 2048, evB, 0, 2048); nEv = 2048; } evT[nEv] = now + SEND; evB[nEv++] = b; }
    /** The system took the finger away. */
    void lostFinger(double t) { if (button != 0) { button = 0; if (nEv == evT.length) nEv = 0; evT[nEv] = t; evB[nEv++] = 0; } }

    private double best0, eoff, eon, eg, gk, kq = 1, dt0, off0, on0, eg0; private int bestB, k0;
    static double LIM1 = 3.4, LIM2 = 3.6, WB = 3, RU = 0.01, UM = 0.9, LAT = 0.015, CSW = 2e-5; static int ROUNDS = 1;
    /** Driving too far out, in seconds lost per second. */
    private static double edge(double s, double d) { double o = Math.abs(d) - (s < SprintTrack.LEN ? LIM1 : LIM2); if (o <= 0) return 0; double k = Math.abs(d) - 4.6; return WB * o * o + (k > 0 ? 2 * k : 0); }

    // The best way on from where the car will be: 40 steps of a thirtieth of a second, improved a little on every tick (differential dynamic
    // programming). Every cost is in seconds. State: 0 place, 1 offset, 2 angle, 3 slip, 4 steering, 5 speed, 6 cost so far.
    private static final int N = 60, V5 = H / 2; static double FAST = 0.05; private double[][] X = new double[N + 1][7], Y = new double[N + 1][7]; private double[] U = new double[N], UY = new double[N]; private final double[] ff = new double[N], tmp = new double[7], f0 = new double[7], f1 = new double[7], xx = new double[7], xV = new double[7]; private double[][] fb = new double[N][6]; private final double[][] vx = new double[N + 1][6], A = new double[7][6]; private final double[][][] vxx = new double[N + 1][6][6]; private final double[] Bu = new double[7];
    /** A short time (dt); u between -1 and 1 is the share of it a button is held. */
    private void slot(double[] x, double u, double[] o, double T, double eg) {
        double s = x[0], d = x[1], al = x[2], be = x[3], sg = x[4], v = x[5], a = Math.abs(u), r = a * SprintTrack.KON + (1 - a) * SprintTrack.KOFF, q = r * kq * T, E = q * (1 - q / 2 * (1 - q / 3 * (1 - q / 4))), S = sg + (SprintTrack.KON * u / r - sg) * E, M = (sg + S) / 2, B = be * (1 - eg) + SprintTrack.W * M * eg / gk, dp = SprintTrack.W * M * T + be - B;
        double W = v + (SprintTrack.A0 - SprintTrack.loss(v) * M * M) * T; if (W > SprintTrack.VM) W = SprintTrack.VM; if (W < 1) W = 1; double mv = (v + W) / 2, k0 = SprintTrack.kappa(s), a2 = al * al, s0 = mv * (1 - a2 / 2) / Math.max(0.3, 1 - k0 * d), kp = SprintTrack.kappa(s + s0 * T / 2), ah = al + (dp - kp * s0 * T) / 2, dh = d + mv * (ah + al) / 4 * T, h2 = ah * ah, sd = mv * (1 - h2 / 2 + h2 * h2 / 24) / Math.max(0.3, 1 - kp * dh), L = al + dp - kp * sd * T, am = (al + L) / 2, D = d + mv * (am - am * am * am / 6) * T;
        if (L > 1.2) L = 1.2; if (L < -1.2) L = -1.2; if (D > 9) D = 9; if (D < -9) D = -9; o[6] = x[6] + (edge(s, D) + RU * (u - sg) * (u - sg)) * T; o[0] = s + sd * T; o[1] = D; o[2] = L; o[3] = B; o[4] = S; o[5] = W;
    }
    /** Step k of the look-ahead: a thirtieth of a second, only the first one is what is left until the next point of the time grid. */
    private void two(int k, double[] x, double u, double[] o) { if (k == 0) { slot(x, u, tmp, h1 / 2, eg1); slot(tmp, u, o, h1 / 2, eg1); } else { slot(x, u, tmp, T, eg); slot(tmp, u, o, T, eg); } }
    /** Seconds from here to the finish when it goes on as planned, with what a place, angle and speed off the plan cost. */
    private double toGo(double[] x) {
        SprintTrack.Plan p = lap1; double q = x[0] / SprintTrack.Plan.DS; int i = (int) q; if (i > p.n - 2) return -(x[0] - (p.n - 1) * SprintTrack.Plan.DS) / p.v[p.n - 1]; if (i < 0) i = 0; double f = q - i, g = 1 - f; double[] a = p.P[i], b = p.P[i + 1];
        double d = x[1] - p.d[i] * g - p.d[i + 1] * f, c = x[2] - p.al[i] * g - p.al[i + 1] * f, e = x[3] - p.be[i] * g - p.be[i + 1] * f, h = x[4] - p.sg[i] * g - p.sg[i + 1] * f, k = p.n - 1 - q > 25 ? LAT : LAT * (p.n - 1 - q) / 25;
        double m = (a[0] * g + b[0] * f) * d * d + (a[1] * g + b[1] * f) * c * c + (a[2] * g + b[2] * f) * e * e + (a[3] * g + b[3] * f) * h * h + (a[4] * g + b[4] * f) * d * c + (a[5] * g + b[5] * f) * d * e + (a[6] * g + b[6] * f) * d * h + (a[7] * g + b[7] * f) * c * e + (a[8] * g + b[8] * f) * c * h + (a[9] * g + b[9] * f) * e * h;
        double slow = p.v[i] * g + p.v[i + 1] * f - x[5]; return p.rest[i] * g + p.rest[i + 1] * f + (p.worth[i] * g + p.worth[i + 1] * f) * slow + (slow < 0 ? FAST * slow * slow * k / LAT : 0) + k * m;
    }
    private double costU, mu, tG = -1, h1, eg1;
    /** The drive to[] with the controls of the last one, corrected by its own feedback where the car is somewhere else than expected. */
    private double drive(double al, int from) {
        for (int k = 0; k < N; k++) { double u = U[k] + al * ff[k]; if (k >= from) { double[] K = fb[k], a = Y[k], b = X[k]; for (int i = 0; i < 6; i++) u += K[i] * (a[i] - b[i]); } UY[k] = Math.max(-UM, Math.min(UM, u)); two(k, Y[k], UY[k], Y[k + 1]); }
        return Y[N][6] + toGo(Y[N]);
    }
    private void swap() { double[][] w = X; X = Y; Y = w; double[] v = U; U = UY; UY = v; }
    private double wish(double s) { SprintTrack.Plan p = lap1; return Math.max(-UM, Math.min(UM, p.u[Math.max(0, Math.min(p.n - 1, (int) (s / SprintTrack.Plan.DS)))])); }
    private void ahead(double t) {
        double h = 2 * T; int rounds = ROUNDS;
        if (tG < 0 || t < tG - 0.03 || t - tG > 0.3) {
            tG = t; h1 = h; eg1 = eg; mu = 0; rounds = 25; double[] x = X[0]; x[0] = cs; x[1] = cd; x[2] = cal; x[3] = cbe; x[4] = csg; x[5] = cv; x[6] = 0; for (int k = 0; k < N; k++) { U[k] = wish(X[k][0]); two(k, X[k], U[k], X[k + 1]); } costU = X[N][6] + toGo(X[N]);
        } else {
            while (t > tG + h - 0.002) {                                         // on to the next point of the grid
                double[] x0 = X[0], k0 = fb[0]; for (int k = 0; k < N; k++) X[k] = X[k + 1]; X[N] = x0; for (int k = 0; k < N - 1; k++) { U[k] = U[k + 1]; fb[k] = fb[k + 1]; } fb[N - 1] = k0; java.util.Arrays.fill(k0, 0); U[N - 1] = wish(X[N - 1][0]); two(1, X[N - 1], U[N - 1], X[N]); tG += h;
            }
            h1 = tG + h - t; eg1 = 1 - Math.exp(-gk * h1 / 2); double[] y = Y[0]; y[0] = cs; y[1] = cd; y[2] = cal; y[3] = cbe; y[4] = csg; y[5] = cv; y[6] = 0; costU = drive(0, 1); swap();
        }
        for (int r = 0; r < rounds; r++) {
            back(); boolean ok = false; System.arraycopy(X[0], 0, Y[0], 0, 7);
            for (double al = 1; al > 0.1; al *= 0.4) { double c = drive(al, 0); if (c < costU - 1e-7) { if (al < 0.5) mu = Math.max(2 * mu, 2e-4); else mu = mu < 1e-5 ? 0 : mu * 0.25; costU = c; swap(); ok = true; break; } }
            if (!ok) { if (mu > 3) break; mu = Math.max(6 * mu, 3e-4); }
        }
        double keep = mu; mu = Math.min(mu, 1e-3); back(); mu = keep; if (!(costU < 1e5)) tG = -1;
    }
    private final double[][] VA = new double[6][6], Q = new double[6][6]; private final double[] vb = new double[6], qux = new double[6], qx = new double[6];
    /** Backwards through the drive: what a small change of the state is worth at every step, and what to do about it. */
    private void back() {
        final double e = 1e-5; double[] end = X[N], g = vx[N]; double c0 = toGo(end); System.arraycopy(end, 0, xx, 0, 7); for (int i = 0; i < 6; i++) { xx[i] += e; g[i] = (toGo(xx) - c0) / e; xx[i] = end[i]; }
        double[][] V = vxx[N]; for (double[] r : V) java.util.Arrays.fill(r, 0); SprintTrack.Plan p = lap1; double q0 = end[0] / SprintTrack.Plan.DS; if (q0 < p.n - 2) { double[] a = p.P[(int) Math.max(0, q0)]; double k = p.n - 1 - q0 > 25 ? LAT : LAT * (p.n - 1 - q0) / 25; V[1][1] = 2 * k * a[0]; V[2][2] = 2 * k * a[1]; V[3][3] = 2 * k * a[2]; V[4][4] = 2 * k * a[3]; V[1][2] = V[2][1] = k * a[4]; V[1][3] = V[3][1] = k * a[5]; V[1][4] = V[4][1] = k * a[6]; V[2][3] = V[3][2] = k * a[7]; V[2][4] = V[4][2] = k * a[8]; V[3][4] = V[4][3] = k * a[9]; } V[5][5] = q0 < p.n - 2 && end[5] > p.v[(int) q0] ? 2 * FAST : 2e-4; V[0][0] = 1e-6;
        for (int k = N - 1; k >= 0; k--) {
            double[] x = X[k]; double u = U[k], h = k == 0 ? h1 : 2 * T; double[] n = vx[k + 1]; V = vxx[k + 1]; System.arraycopy(x, 0, xx, 0, 6); xx[6] = 0; two(k, xx, u, f0); for (int i = 0; i < 6; i++) { xx[i] += e; two(k, xx, u, f1); for (int j = 0; j < 7; j++) A[j][i] = (f1[j] - f0[j]) / e; xx[i] = x[i]; } double eu = u > 0 ? -e : e; two(k, xx, u + eu, f1); for (int j = 0; j < 7; j++) Bu[j] = (f1[j] - f0[j]) / eu;
            double qu = Bu[6], quu = 2 * RU * h; for (int i = 0; i < 6; i++) { double a = 0, b = 0; for (int j = 0; j < 6; j++) { a += A[j][i] * n[j]; b += V[i][j] * Bu[j]; } qx[i] = A[6][i] + a; vb[i] = b; qu += Bu[i] * n[i]; } for (int i = 0; i < 6; i++) quu += Bu[i] * vb[i];
            for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) { double a = 0; for (int m = 0; m < 6; m++) a += V[i][m] * A[m][j]; VA[i][j] = a; }
            for (int i = 0; i < 6; i++) for (int j = i; j < 6; j++) { double a = 0; for (int m = 0; m < 6; m++) a += A[m][i] * VA[m][j]; Q[i][j] = Q[j][i] = a; } for (int j = 0; j < 6; j++) { double a = 0; for (int m = 0; m < 6; m++) a += Bu[m] * VA[m][j]; qux[j] = a; }
            double lim = x[0] < SprintTrack.LEN ? LIM1 : LIM2; if (Math.abs(X[k + 1][1]) > lim) Q[1][1] += 2 * WB * h; Q[4][4] += 2 * RU * h; qux[4] -= 2 * RU * h; if (n[5] < 0) Q[4][4] -= n[5] * 2 * SprintTrack.loss(x[5]) * h; if (n[0] < 0) Q[2][2] -= n[0] * x[5] * h;
            quu = Math.max(quu, 1e-7); double qr = quu + mu, d = -qu / qr; boolean stuck = false; if (u + d > UM) { d = UM - u; stuck = true; } else if (u + d < -UM) { d = -UM - u; stuck = true; } ff[k] = d; double[] K = fb[k]; for (int i = 0; i < 6; i++) K[i] = stuck ? 0 : -qux[i] / qr;
            double[] vv = vx[k]; double[][] R = vxx[k]; for (int i = 0; i < 6; i++) vv[i] = qx[i] + K[i] * (quu * d + qu) + qux[i] * d; for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) R[i][j] = Q[i][j] + K[i] * quu * K[j] + K[i] * qux[j] + qux[i] * K[j];
        }
        System.arraycopy(X[V5], 0, xV, 0, 7);
    }
    /** Tries all ways to hold and let go over the next 170 ms (at most two changes) and adds what the end point is worth. */
    private void search(int k, double s, double d, double al, double be, double sg, double v, int b, int changes, int since, double cost, int first) {
        if (k == H) {
            double[] g = vx[V5]; double[][] V = vxx[V5]; double a0 = s - xV[0], a1 = d - xV[1], a2 = al - xV[2], a3 = be - xV[3], a4 = sg - xV[4], a5 = v - xV[5];
            cost += g[0] * a0 + g[1] * a1 + g[2] * a2 + g[3] * a3 + g[4] * a4 + g[5] * a5 + 0.5 * (V[0][0] * a0 * a0 + V[1][1] * a1 * a1 + V[2][2] * a2 * a2 + V[3][3] * a3 * a3 + V[4][4] * a4 * a4 + V[5][5] * a5 * a5) + a0 * (V[0][1] * a1 + V[0][2] * a2 + V[0][3] * a3 + V[0][4] * a4 + V[0][5] * a5) + a1 * (V[1][2] * a2 + V[1][3] * a3 + V[1][4] * a4 + V[1][5] * a5) + a2 * (V[2][3] * a3 + V[2][4] * a4 + V[2][5] * a5) + a3 * (V[3][4] * a4 + V[3][5] * a5) + a4 * V[4][5] * a5;
            if (cost < best0) { best0 = cost; bestB = first; } return;
        }
        double dt = k == k0 ? dt0 : T, gg = k == k0 ? eg0 : eg;
        for (int o = 0; o < 3; o++) {
            int n = o == 0 ? b : o == 1 ? (b == 0 ? -1 : 0) : (b == 1 ? -1 : 1); boolean sw = n != b; if (sw && (changes >= 2 || since < 2)) continue;
            double S = sg + (n - sg) * (n == 0 ? k == k0 ? off0 : eoff : k == k0 ? on0 : eon), M = (sg + S) / 2, B = be * (1 - gg) + SprintTrack.W * M * gg / gk, dp = SprintTrack.W * M * dt + be - B, W = Math.max(1, Math.min(SprintTrack.VM, v + (SprintTrack.A0 - SprintTrack.loss(v) * M * M) * dt)), mv = (v + W) / 2, c0 = SprintTrack.kappa(s), a2 = al * al, s0 = mv * (1 - a2 / 2) / Math.max(0.3, 1 - c0 * d), kp = SprintTrack.kappa(s + s0 * dt / 2), ah = al + (dp - kp * s0 * dt) / 2, dh = d + mv * (ah + al) / 4 * dt, h2 = ah * ah, sd = mv * (1 - h2 / 2 + h2 * h2 / 24) / Math.max(0.3, 1 - kp * dh), L = al + dp - kp * sd * dt, am = (al + L) / 2, D = d + mv * (am - am * am * am / 6) * dt;
            search(k + 1, s + sd * dt, D, L, B, S, W, n, sw ? changes + 1 : changes, sw ? 1 : since + 1, cost + edge(s, D) * dt + (sw ? CSW * (k == k0 ? 1.15 : 1) : 0), k == k0 ? n : first);
        }
    }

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
                double u = b.buttonAt(t - 0.08); for (int i = 0; i < 4; i++) SprintTrack.step(z, u, 1 / 240.0, 1); t += 1 / 60.0;
                if (f % 2 == 0) { java.util.Arrays.fill(p, 325 * W * 4, 440 * W * 4, (byte) 100); double x = b.ox + b.sc * z[0] * K, y = b.oy + b.sc * z[1] * K; for (int j = (int) y - 5; j <= y + 5; j++) for (int i = (int) x - 5; i <= x + 5; i++) if (i >= 0 && i < W) { boolean in = Math.hypot(i - x, j - y) < 5.8 * b.sc; int o = (j * W + i) * 4; p[o] = (byte) (in ? 255 : 16); p[o + 1] = (byte) (in ? 200 : 30); p[o + 2] = (byte) (in ? 60 : 36); } }
                b.onFrame(t, t); long c = System.nanoTime(); for (int i = 0; i < 3; i++) b.tick(t + i * 0.005); used = 0.98 * used + 0.02 * (System.nanoTime() - c) / 3e6; n++;
            }
        }
        return used;
    }
    double lagNow() { return best == null ? lag : best.lag; }
    void note(String s) { if (log.length() < 90000) log.append(s).append('\n'); }
}
