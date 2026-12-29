package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Head of the bot for "Stay In": a finger has to stay inside a circle that wanders about, shrinks and gets quicker and quicker; the round is over in the
 * very picture in which the finger is outside.
 *
 * What is on the screen is already old, and a touch takes about 40 ms until the game shows it. So the finger goes where the circle will be then. Two
 * ways to tell: a smooth curve through the last tenth of a second (always works, good enough for the first half minute), and the path itself
 * ({@link StayPath}), which is worked out from everything seen so far; then only the pace has to be followed. Both are checked against what really
 * happened, and the better one steers. The game also shows where it believes the finger to be: that corrects the time the touches need.
 */
final class StayBrain {
    static final int LOOK = 0, READY = 1, WAIT = 2, PLAY = 3, OVER = 4; int phase = LOOK; String state = "looking for the circle…";
    static final double LONGEST = 0.100;                                        // when the game hangs, its clock goes on by at most this much
    final StayEyes eyes = new StayEyes(); int w, h; final StringBuilder log = new StringBuilder(); double since;

    // everything seen: time, seconds of the round, middle and radius of the circle, phase on the path
    private static final int MAX = 1 << 14, M = MAX - 1; private final double[] T = new double[MAX], E = new double[MAX], X = new double[MAX], Y = new double[MAX], R = new double[MAX], PH = new double[MAX]; private int n = 0;
    double start = -1, lost = 0, newT = 0; private double lastX, lastY; int hangs = 0;
    double radius, speed, omega;                                                // now: radius, pixels per second, how quickly it turns

    // the path and the pace on it
    final StayPath path = new StayPath(), film = new StayPath(), trial = new StayPath(); boolean known = false; private boolean filmed; private double nextFit = 0, p, dp, ddp, pT, side; private boolean paced = false; private int bad = 0;
    // the curve through the last pictures
    private final double[] kx = new double[4], ky = new double[4]; private double kT; private boolean curve = false;
    // how good both were
    private static final int F = 32; private final double[] fT = new double[F], fAx = new double[F], fAy = new double[F], fBx = new double[F], fBy = new double[F]; private int fN = 0, fDone = 0; double errCurve = 9, errPath = 99; boolean byPath = false;
    // the finger
    double lead = 0.040, late = 0, offMax = 0; private int leadN = 0; double off = 0, offNow = 0; double startX, startY; private double seenT, pressT, dimT = -1, goneT = -1, noFinger = -1; int sent = 0; boolean press, lift;

    void note(double t, String s) { if (log.length() < 200000) log.append(String.format(Locale.US, "%.3f %s\n", t - since, s)); }
    void reset(double now) {
        n = 0; start = -1; lost = 0; hangs = 0; phase = LOOK; state = "looking for the circle…"; since = now; known = paced = curve = byPath = filmed = false; bad = 0; fN = fDone = 0; errCurve = 9; errPath = 99; leadN = 0; off = offMax = 0; dimT = goneT = noFinger = -1; sent = 0; press = lift = false; nextFit = 0; side = 0; aim = null; search = null; tight = false; slips = 0; hangN = -1; newT = 0; frN = cmN = 0; late = 0;
    }

    /** Where to go, as it looked after the last picture. Is replaced as a whole, so the thread that moves the finger never sees half of it. */
    private static final class Aim { boolean byPath; final StayPath path = new StayPath(); double p, dp, ddp, pT, side, shift, kT, until, lead; final double[] kx = new double[4], ky = new double[4]; double x, y; }
    private volatile Aim aim; private final Aim[] pool = {new Aim(), new Aim(), new Aim(), new Aim(), new Aim(), new Aim(), new Aim(), new Aim()}; private int poolN = 0;

    // ---------- a picture ----------
    void onFrame(double t, double now) {
        press = lift = false; if (phase == OVER) return; eyes.w = w; eyes.h = h; boolean k = eyes.look(phase == PLAY && n > 0 ? radius : 0);
        see(t, now, k, k && eyes.dim, eyes.x, eyes.y, eyes.r, k && eyes.finger, eyes.fx, eyes.fy);
    }
    void see(double t, double now, boolean ok, boolean dim, double x, double y, double r, boolean finger, double fx, double fy) {
        press = lift = false;
        if (phase == LOOK || phase == READY) {
            if (ok && dim) {
                if (dimT < 0 || Math.hypot(x - startX, y - startY) > 2) dimT = t; startX = x; startY = y; radius = r;
                if (t - dimT > 0.35) { phase = WAIT; press = true; pressT = now; state = "finger down"; note(t, String.format(Locale.US, "start screen: circle at %.2f / %.2f, radius %.2f; finger down", x, y, r)); }
                else state = "start screen…";
            } else dimT = -1; return;
        }
        if (phase == WAIT) {
            if (ok && !dim) { phase = PLAY; start = t - 0.008; newT = t; lastX = x; lastY = y; seenT = t; state = "playing"; film.film(w, h); note(t, String.format(Locale.US, "the round is on, %.0f ms after the touch", (t - pressT) * 1000)); }
            else { if (now - pressT > 1.2) { phase = LOOK; dimT = -1; lift = true; note(t, "nothing happened: once more"); } return; }
        }
        // playing
        if (!ok || dim) { if (goneT < 0) goneT = t; if (t - goneT > (dim ? 0.10 : 0.25)) over(t, "the circle is gone"); return; } goneT = -1;
        boolean moved = Math.hypot(x - lastX, y - lastY) > 0.2; if (!finger) { if (noFinger < 0) noFinger = t; if (t - noFinger > 0.12 && t - newT > 0.08 || t - noFinger > 0.6) { over(t, "the finger is not in the game any more"); return; } } else noFinger = -1;
        if (!moved && speed * (t - T[(n - 1) & M]) > 0.6 && n > 0 && t - newT < 1) { radius = r; frame(t, now, x, y, r, finger, fx, fy, true); aim(now); return; }      // the same picture once more: the game hasn't gone on
        double gap = n > 0 ? t - newT : 0; if (gap > LONGEST + 0.004 && speed > 20) { lost += gap - LONGEST; hangs++; hangN = n; note(t, String.format(Locale.US, "the game stood still for %.0f ms", gap * 1000)); }
        newT = t; lastX = x; lastY = y; int i = n & M; T[i] = t; E[i] = t - start - lost; X[i] = x; Y[i] = y; R[i] = r; PH[i] = Double.NaN; n++; radius = r;
        fitCurve(); check(t, x, y); follow(i); finger(finger, fx, fy, x, y); choose(t); predict(); frame(t, now, x, y, r, finger, fx, fy, false); aim(now);
    }

    // ---------- 1. the curve through the last pictures ----------
    private final double[][] n4 = new double[4][4]; private final double[] bx = new double[4], by = new double[4], s4 = new double[4];
    private void fitCurve() {
        double e1 = E[(n - 1) & M]; if (n < 4) { curve = n > 0; Arrays.fill(kx, 0); Arrays.fill(ky, 0); kx[0] = X[(n - 1) & M]; ky[0] = Y[(n - 1) & M]; kT = e1; speed = 0; return; }
        double win = Math.max(0.050, Math.min(0.130, 1.0 / Math.max(1, omega))); int m = 0; for (double[] r : n4) Arrays.fill(r, 0); Arrays.fill(bx, 0); Arrays.fill(by, 0);
        for (int k = n - 1; k >= 0 && k > n - 60; k--) { int i = k & M; double d = (E[i] - e1) / 0.1; if (d < -win * 10 && m >= 6) break; double[] j = {1, d, d * d, d * d * d}; for (int a = 0; a < 4; a++) { bx[a] += j[a] * X[i]; by[a] += j[a] * Y[i]; for (int b = 0; b <= a; b++) n4[a][b] += j[a] * j[b]; } m++; }
        // a calm curve is more likely than a wild one
        double sg = 0.25, r2 = 0.5 * radius0() * Math.pow(0.1 * Math.max(1.5, omega), 2), r3 = r2 * 0.1 * Math.max(1.5, omega) / 3 * 1.5; n4[2][2] += sg / (4 * r2 * r2); n4[3][3] += sg / (r3 * r3); double[][] c = new double[4][4]; for (int a = 0; a < 4; a++) c[a] = n4[a].clone();
        if (!StayPath.solve(n4, bx, s4) || !StayPath.solve(c, by, s4)) { curve = false; return; } double q = 1; for (int a = 0; a < 4; a++) { kx[a] = bx[a] * q; ky[a] = by[a] * q; q *= 10; } kT = e1; curve = true;
        speed = Math.hypot(kx[1], ky[1]);
    }
    private double radius0() { return 0.25 * w; }

    // ---------- 2. the path ----------
    private final double[] hx = new double[1400], hy = new double[1400], he = new double[1400], hp = new double[1400];
    private int history(double seconds, int most) { double e1 = E[(n - 1) & M]; int m = 0, k = n - 1; while (k > 0 && k > n - MAX + 2 && e1 - E[(k - 1) & M] < seconds) k--; int cnt = n - k, hop = Math.max(1, (cnt + most - 1) / most); for (int i = n - 1 - ((cnt - 1) / hop) * hop; i < n; i += hop) { int j = i & M; hx[m] = X[j]; hy[m] = Y[j]; he[m] = E[j]; hp[m] = PH[j]; m++; } return m; }
    /** Called when there is time, right after the finger has been moved: works on the path a little further. */
    void think(double t) {
        if (phase != PLAY || n < 40 || t < nextFit) return; double e = E[(n - 1) & M]; nextFit = t + (known ? 0.25 : e < 6 ? 0.30 : 0.5);
        if (!known && !filmed && e > 0.7) {                                     // is it the round of the film?
            filmed = true; int m = history(9, 300); double q = 0, sum = 0; for (int i = 0; i < m; i++) { q = film.phase(hx[i], hy[i], he[i], q); film.at(q, he[i]); double b = film.beside(hx[i], hy[i]); sum += b * b; hp[i] = q; }
            double r = Math.sqrt(sum / m); note(t, String.format(Locale.US, "distance from the path of the film: %.2f", r)); if (r < 0.8) { path.set(film); path.rms = r; tight = true; accept(t, "the path of the film", m); return; }
        }
        if (!known) {
            Search s = search; if (s != null) {
                if (!s.done) return; search = null; if (s.best == null) { note(t, "no path yet"); return; } if (s.cost > 0.8) { note(t, String.format(Locale.US, "path not good enough yet: off by %.2f", s.cost)); return; }
                path.set(s.best); tight = false; System.arraycopy(s.X, 0, hx, 0, s.m); System.arraycopy(s.Y, 0, hy, 0, s.m); System.arraycopy(s.E, 0, he, 0, s.m); System.arraycopy(s.P, 0, hp, 0, s.m); accept(t, "worked out", s.m); return;
            }
            if (e < 2.5) return; int m = history(40, 500); if (m < 60) return; s = new Search(m); search = s; if (worker != null) worker.execute(s); else { s.run(); nextFit = 0; think(t); } return;
        }
        // known: keep it sharp with the last seconds
        int m = history(14, 450); for (int i = 0; i < m; i++) if (hp[i] != hp[i]) hp[i] = i > 0 ? hp[i - 1] + dp * (he[i] - he[i - 1]) : p - dp * (pT - he[i]);
        if (tight && e > 9) tight = false; trial.set(path); trial.refine(hx, hy, he, hp, m, trial.base, tight ? StayPath.TIGHT : StayPath.LOOSE, 2, Math.max(2.5, Math.min(7, 60 / Math.max(1, Math.abs(dp))))); if (trial.rms < Math.max(0.5, path.rms * 1.5)) path.set(trial); else if (++bad > 6) { known = paced = byPath = false; bad = 0; errPath = 99; note(t, String.format(Locale.US, "the path doesn't fit any more (off by %.2f)", trial.rms)); return; } if (trial.rms < 0.5) bad = 0;
        if (t - lastNote > 2) { lastNote = t; note(t, words()); }
    }
    private double lastNote = 0; private boolean tight; private volatile Search search; java.util.concurrent.Executor worker;      // null: everything in the same thread (tests)
    /** Working out the path takes a few milliseconds, so it is done beside the pictures. */
    private final class Search implements Runnable {
        final int m; final double[] X, Y, E; double[] P; StayPath best; double cost = 1e9; volatile boolean done;
        Search(int m) { this.m = m; X = Arrays.copyOf(hx, m); Y = Arrays.copyOf(hy, m); E = Arrays.copyOf(he, m); }
        @Override public void run() { try { for (int s = 0; s < 2; s++) { double[] q = new double[m]; StayPath c = new StayPath(); boolean good = c.guess(X, Y, E, q, m, s == 1, w, h); if (good && c.rms < cost) { cost = c.rms; best = c; P = q; } } } catch (RuntimeException e) { best = null; } done = true; }
    }
    private String words() { StringBuilder s = new StringBuilder(String.format(Locale.US, "path%s off by %.2f:", path.swap ? " (up and down even)" : "", path.rms)); for (int i = 0; i < StayPath.Q; i++) s.append(String.format(Locale.US, i == 4 || i == 5 ? " %.5f" : " %.2f", path.q[i])); return s.append(String.format(Locale.US, " | phase %.2f pace %.2f +%.2f, radius %.1f, speed %.0f, lead %.1f ms, error path %.2f curve %.2f", p, dp, ddp, radius, speed, lead * 1000, errPath, errCurve)).toString(); }
    /** The path is found: gives every picture so far its place on it. */
    private void accept(double t, String how, int m) {
        known = true; bad = 0; errPath = 99; fN = fDone = 0; int j = 0; double q = hp[0]; int from = Math.max(0, n - MAX + 2);
        for (int k = from; k < n; k++) { int i = k & M; while (j + 1 < m && he[j + 1] <= E[i]) j++; double g = j + 1 < m ? hp[j] + (hp[j + 1] - hp[j]) * Math.max(0, Math.min(1, (E[i] - he[j]) / Math.max(1e-6, he[j + 1] - he[j]))) : hp[j]; PH[i] = path.phase(X[i], Y[i], E[i], g); }
        paced = false; pace(); lastNote = t; note(t, how + " after " + String.format(Locale.US, "%.1f s", E[(n - 1) & M]) + " · " + words());
    }
    /** The phase of the newest picture, and how fast it goes on. */
    private void follow(int i) {
        if (!known) return; double e = E[i], g = paced ? p + dp * (e - pT) + 0.5 * ddp * (e - pT) * (e - pT) : PH[(n - 2) & M]; if (g != g) g = 0; PH[i] = path.phase(X[i], Y[i], e, g); path.at(PH[i], e); double b = path.beside(X[i], Y[i]); side += 0.12 * (b - side); pace();
    }
    private void pace() {
        // a parabola through the phases of the last third of a second; single pictures that came too early or too late don't count
        double e1 = E[(n - 1) & M]; int m = 0, k0 = n - 1; while (k0 > 0 && n - k0 < 60 && e1 - E[(k0 - 1) & M] < 0.36 && PH[(k0 - 1) & M] == PH[(k0 - 1) & M]) k0--; int cnt = n - k0; if (cnt < 5) { paced = false; return; }
        double a = PH[(n - 1) & M], b = paced ? dp : (a - PH[k0 & M]) / Math.max(1e-3, e1 - E[k0 & M]), c = paced ? ddp : 0.09 * b; if (paced) a = p + dp * (e1 - pT) + 0.5 * ddp * (e1 - pT) * (e1 - pT); double guessC = 0.09 * b + (e1 < 1.5 ? 0.8 : 0); double tol = Math.max(0.004, 0.0035 * Math.abs(b));
        // has the clock of the game slipped? then the newest pictures all lie on one side
        if (paced && cnt > 8) { double lo = 1e9, hi = -1e9; for (int k = n - 3; k < n; k++) { double z = PH[k & M] - (a + b * (E[k & M] - e1)); lo = Math.min(lo, z); hi = Math.max(hi, z); } double jump = 0.006 * Math.abs(b) + 0.01; if (lo > jump || hi < -jump) { k0 = Math.max(k0, n - 3); double mid = 0.5 * (lo + hi); a += mid; slips++; for (int k = n - 4; k >= Math.max(0, n - 60); k--) { if (PH[k & M] != PH[k & M]) break; PHs(k, mid); } k0 = Math.max(0, n - 40); while (k0 < n - 1 && (PH[k0 & M] != PH[k0 & M] || e1 - E[k0 & M] > 0.36)) k0++; } }
        for (int it = 0; it < 4; it++) {
            double s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0, r0 = 0, r1 = 0, r2 = 0; for (int k = k0; k < n; k++) { double d = E[k & M] - e1, z = PH[k & M] + shiftOf(k) - (a + b * d + 0.5 * c * d * d), q = z / tol, wt = 1 / ((1 + q * q) * (1 + q * q)), u = 0.5 * d * d; s0 += wt; s1 += wt * d; s2 += wt * d * d; s3 += wt * d * u; s4 += wt * u * u; r0 += wt * z; r1 += wt * z * d; r2 += wt * z * u; }
            double pr = 0.0015 * Math.abs(b) + 0.001, qa = pr * pr / Math.pow(0.10 * Math.abs(b) + (e1 < 2 ? 1.5 : 0.1), 2), s02 = s2 / 2; double[][] N = {{s0 + 1e-9, 0, 0}, {s1, s2 + 1e-9, 0}, {s02, s3, s4 + qa}}; double[] v = {r0, r1, r2 + qa * (guessC - c)}; if (!StayPath.solve(N, v, new double[3])) break; a += v[0]; b += v[1]; c += v[2];
        }
        p = a; dp = b; ddp = c; pT = e1; paced = true; omega = Math.abs(dp) * Math.max(1, path.q[5]);
    }
    int slips = 0, hangN = -1; private final double[] sh = new double[MAX]; private final int[] shOf = new int[MAX]; private double shiftOf(int k) { return shOf[k & M] == k + 1 ? sh[k & M] : 0; } private void PHs(int k, double d) { int i = k & M; if (shOf[i] != k + 1) { shOf[i] = k + 1; sh[i] = 0; } sh[i] += d; }

    // ---------- which of the two is better? ----------
    private void predict() {
        double e = E[(n - 1) & M] + 0.045; int i = fN % F; fT[i] = e; double d = e - kT; fAx[i] = kx[0] + d * (kx[1] + d * (kx[2] + d * kx[3])); fAy[i] = ky[0] + d * (ky[1] + d * (ky[2] + d * ky[3]));
        if (known && paced) { d = e - pT; path.at(p + dp * d + 0.5 * ddp * d * d, e); double m = Math.hypot(path.dx, path.dy) + 1e-9; fBx[i] = path.x + side * path.dy / m; fBy[i] = path.y - side * path.dx / m; } else fBx[i] = Double.NaN; fN++;
    }
    private void check(double t, double x, double y) {
        if (n < 2) return; double e1 = E[(n - 1) & M], e0 = E[(n - 2) & M], x0 = X[(n - 2) & M], y0 = Y[(n - 2) & M];
        while (fDone < fN) { int i = fDone % F; if (fN - fDone > F) { fDone = fN - F; continue; } if (fT[i] > e1) break; if (fT[i] >= e0 && e1 > e0) { double z = (fT[i] - e0) / (e1 - e0), ax = x0 + z * (x - x0), ay = y0 + z * (y - y0); errCurve += 0.05 * (Math.min(60, Math.hypot(fAx[i] - ax, fAy[i] - ay)) - errCurve); if (fBx[i] == fBx[i]) { double b = Math.min(60, Math.hypot(fBx[i] - ax, fBy[i] - ay)); errPath = errPath > 90 ? b + 3 : errPath + 0.05 * (b - errPath); } } fDone++; }
    }
    private void choose(double t) {
        boolean was = byPath; byPath = known && paced && errPath < 90 && errPath < (byPath ? 1.25 : 0.95) * errCurve + 0.3; if (was != byPath) note(t, byPath ? String.format(Locale.US, "steering by the path (%.2f against %.2f)", errPath, errCurve) : String.format(Locale.US, "steering by the curve (%.2f against %.2f)", errCurve, errPath));
        if (!byPath) { double v = speed, a = 0; if (v > 30) { a = Math.abs(kx[1] * 2 * ky[2] - ky[1] * 2 * kx[2]) / (v * v); } omega += 0.1 * (Math.max(a, v / (0.24 * w)) - omega); }
    }

    // ---------- the finger ----------
    /** The picture shows circle and finger as the game sees them: is the finger ahead or behind? */
    private void finger(boolean there, double fx, double fy, double x, double y) {
        if (!there || !curve) return; off = Math.hypot(fx - x, fy - y); if (E[(n - 1) & M] > 0.6) offMax = Math.max(offMax, off); if (speed < 60 || !paced && speed < 90) return; double vx = kx[1], vy = ky[1], v2 = vx * vx + vy * vy; late = -((fx - x) * vx + (fy - y) * vy) / v2; double z = Math.max(-0.012, Math.min(0.012, late)); leadN++; double gain = Math.max(0.015, 1.0 / (leadN + 25)) * v2 / (v2 + 1e4);
        lead += gain * z; lead = Math.max(0.010, Math.min(0.110, lead));
    }
    private void aim(double now) {
        Aim a = pool[poolN++ & 7]; a.byPath = byPath; if (byPath) a.path.set(path); a.p = p; a.dp = dp; a.ddp = ddp; a.pT = pT; a.side = side; a.shift = start + lost; a.kT = kT; System.arraycopy(kx, 0, a.kx, 0, 4); System.arraycopy(ky, 0, a.ky, 0, 4); a.until = newT + LONGEST + Math.min(0.022, 0.6 * radius / Math.max(200, speed)); a.lead = lead; aim = a;
    }
    /** Where the finger has to go when the touch is sent now (in pixels of the picture). Only this is called from the other thread. */
    boolean target(double now, double[] o) {
        Aim a = aim; if (a == null || phase != PLAY) return false; double e = Math.min(now + a.lead, a.until) - a.shift;
        if (a.byPath) { double d = e - a.pT; a.path.at(a.p + a.dp * d + 0.5 * a.ddp * d * d, e); double m = Math.hypot(a.path.dx, a.path.dy) + 1e-9; o[0] = a.path.x + a.side * a.path.dy / m; o[1] = a.path.y - a.side * a.path.dx / m; }
        else { double d = e - a.kT; o[0] = a.kx[0] + d * (a.kx[1] + d * (a.kx[2] + d * a.kx[3])); o[1] = a.ky[0] + d * (a.ky[1] + d * (a.ky[2] + d * a.ky[3])); }
        if (!(o[0] == o[0]) || !(o[1] == o[1])) return false; o[0] = Math.max(8, Math.min(w - 9, o[0])); o[1] = Math.max(0.2 * h, Math.min(h - 12, o[1])); return true;
    }

    /** The circle is so quick that touches between the pictures help. */
    boolean quick() { return speed > 500 || omega > 5; }
    void lostFinger(double t) { odd = true; note(t, "the system has taken the finger away"); } boolean odd;

    /** Plays a made-up round for a while, so that the phone has compiled everything before the real one. */
    static void warm(int w, int h, double seconds) {
        long end = System.nanoTime() + (long) (seconds * 1e9); StayEyes e = new StayEyes(); e.w = w; e.h = h; e.ps = 4; e.rs = 4 * w; e.buf = new byte[4 * w * h]; Arrays.fill(e.buf, (byte) 90); double[] o = new double[2];
        for (int v = 0; v < 2; v++) { double r = v == 0 ? 0.18 * w : StayEyes.FINGER * w; for (double a = 0; a < 6.2832; a += 0.002) for (double q = -1.4; q < 1.5; q += 0.7) { int i = ((int) Math.round(0.55 * h + (r + q) * Math.sin(a)) * w + (int) Math.round(0.5 * w + (r + q) * Math.cos(a))) * 4; e.buf[i] = e.buf[i + 1] = e.buf[i + 2] = -1; } }
        for (int g = 0; System.nanoTime() < end; g++) {
            StayBrain b = new StayBrain(); b.w = w; b.h = h; b.reset(0); StayPath p = new StayPath(); p.film(w, h); if ((g & 1) == 1) { p.q[5] = 0.8; p.q[6] = 60; } double ph = 0; for (int i = 0; i < 1500 && System.nanoTime() < end; i++) { double t = i / 120.0, s = t - 0.6; if (s > 0) ph += (1.2 + 0.2 * s) * (1 - Math.exp(-s / 0.6)) / 120; p.at(ph, Math.max(0, s)); if (i % 12 == 0) e.look(i % 24 == 0 ? 0.18 * w : 0); b.see(t, t + 0.004, true, s < 0, p.x, p.y, 0.19 * w - Math.max(0, s), s >= 0, p.x + 1, p.y - 1); b.target(t + 0.005, o); b.went(t, o[0], o[1]); b.think(t); }
        }
    }

    void over(double t, String why) { if (phase == OVER) return; phase = OVER; lift = true; state = "over"; double s = n > 0 ? E[(n - 1) & M] : 0; note(t, String.format(Locale.US, "OVER after about %.2f s: %s. %d pictures, %d touches, the game stood still %d times, %d slips, largest distance of the finger %.1f, lead %.1f ms, radius %.1f; %s", s, why, n, sent, hangs, slips, offMax, lead * 1000, radius, known ? words() : "no path")); }
    double seconds() { return n > 0 ? E[(n - 1) & M] : 0; }

    // ---------- for the debug zip ----------
    private static final int FR = 1 << 14; private final float[][] fr = new float[FR][]; private int frN = 0; private final float[][] cm = new float[FR][]; private int cmN = 0;
    private void frame(double t, double now, double x, double y, double r, boolean finger, double fx, double fy, boolean same) {
        float[] f = fr[frN % FR]; if (f == null) f = fr[frN % FR] = new float[14]; frN++; f[0] = (float) (t - since); f[1] = (float) x; f[2] = (float) y; f[3] = (float) r; f[4] = finger ? (float) fx : -1; f[5] = finger ? (float) fy : -1; f[6] = (float) ((now - t) * 1000); f[7] = same ? 2 : byPath ? 1 : 0; f[8] = known ? (float) p : -1; f[9] = (float) dp; f[10] = (float) (lead * 1000); f[11] = (float) (late * 1000); f[12] = (float) errPath; f[13] = (float) errCurve;
    }
    /** A touch went out. */
    void went(double t, double x, double y) { sent++; float[] f = cm[cmN % FR]; if (f == null) f = cm[cmN % FR] = new float[3]; cmN++; f[0] = (float) (t - since); f[1] = (float) x; f[2] = (float) y; }
    String record() {
        StringBuilder b = new StringBuilder("picture at, circle x, y, radius, finger x, y, age ms, by path, phase, pace, lead ms, finger late ms, error path, error curve\n");
        for (int i = Math.max(0, frN - FR + 1); i < frN; i++) { float[] f = fr[i % FR]; b.append(String.format(Locale.US, "%.4f,%.2f,%.2f,%.2f,%.2f,%.2f,%.1f,%.0f,%.3f,%.3f,%.1f,%.1f,%.1f,%.1f\n", f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], f[12], f[13])); }
        b.append("touch sent at, x, y\n"); for (int i = Math.max(0, cmN - FR + 1); i < cmN; i++) { float[] f = cm[i % FR]; b.append(String.format(Locale.US, "%.4f,%.1f,%.1f\n", f[0], f[1], f[2])); } return b.toString();
    }
}
