package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Plays "Speedgolf 2". Every hit adds speed to the ball: in the direction away from the finger and the harder the further the finger is from it. The bot knows
 * the course by heart, works out from the walls in the picture where the ball is, plans the next half second again and again and hits many times a second.
 */
final class GolfBrain {
    static final int LOOK = 0, READY = 1, RUN = 2, OVER = 3; int phase; String state = ""; final StringBuilder log = new StringBuilder(); private double t0 = -1, logT = -9;
    void note(double t, String s) { if (log.length() < 260000) log.append(String.format(Locale.US, "%.3f %s%n", t0 < 0 ? 0 : t - t0, s)); }

    // ---------- what is known about the game ----------
    static final double DRAG = 0.85, PULL = 3.2, PIX = 0.0344;                               // the ball loses this share of its speed per second; speed per distance finger - ball
    double gain = 1, lag = 0.045, hold = 0.022, gap = 0.014, maxHit = 9.6;     // learned: push compared with the film, delay from lifting the finger to the push; how long a tap lasts, pause between taps
    double top = 24; boolean known, bold; int way;                              // way 0: the pull is measured on the grass, 1: on the screen
                                               // highest speed

    // ---------- the camera ----------
    private static final int CN = 64; private final double[] ct = new double[CN], cx = new double[CN], cy = new double[CN], ca = new double[CN]; private int cn;
    static final double RIG = 7.3, AHEAD = 9.36, SIDEW = -0.24;                // the camera stands this far behind a point that follows the ball
    void camera(double t, double x, double y, double a) { int k = cn % CN; ct[k] = t; cx[k] = x; cy[k] = y; ca[k] = a; cn++; }
    private double kx, ky, ka;                                                 // camera at a time (result)
    private final double[] fut = new double[3 * 40]; private double futT; private int futN;
    /** Where the camera is at time t: between the pictures seen, or carried on with the way it follows the ball. */
    private void cam(double t) {
        if (cn == 0) { kx = ky = ka = 0; return; } int n = Math.min(cn, CN), l = (cn - 1) % CN; if (t >= ct[l]) { double q = (t - futT) / 0.005; int i = (int) q; if (futN == 0) { kx = cx[l]; ky = cy[l]; ka = ca[l]; return; } if (i >= futN - 1) { kx = fut[3 * (futN - 1)]; ky = fut[3 * (futN - 1) + 1]; ka = fut[3 * (futN - 1) + 2]; return; } if (i < 0) { i = 0; q = 0; } q -= i; kx = fut[3 * i] * (1 - q) + fut[3 * i + 3] * q; ky = fut[3 * i + 1] * (1 - q) + fut[3 * i + 4] * q; ka = fut[3 * i + 2] * (1 - q) + fut[3 * i + 5] * q; return; }
        for (int i = 1; i < n; i++) { int b = (cn - i) % CN, a = (cn - 1 - i + CN) % CN; if (ct[a] <= t) { double q = (t - ct[a]) / Math.max(1e-6, ct[b] - ct[a]); kx = cx[a] + (cx[b] - cx[a]) * q; ky = cy[a] + (cy[b] - cy[a]) * q; ka = ca[a] + (ca[b] - ca[a]) * q; return; } } int o = (cn - n) % CN; kx = cx[o]; ky = cy[o]; ka = ca[o];
    }
    /** Carries the camera on from the last picture while the ball goes on from (x, y) with speed (u, v). */
    private void ahead(Hyp h) {
        int l = (cn - 1) % CN; double px = cx[l], py = cy[l], a = ca[l], w = 0; if (cn > 4) { int e = (cn - 5) % CN; double d = ct[l] - ct[e]; if (d > 0.01 && d < 0.3) w = (ca[l] - ca[e]) / d; }
        double qx = px - AHEAD * Math.sin(a) + SIDEW * Math.cos(a), qy = py + AHEAD * Math.cos(a) + SIDEW * Math.sin(a), X = h.x, Y = h.y, U = h.u, V = h.v, T = h.t; futT = ct[l]; futN = 40; int tap = h.done; double k = 1 - Math.exp(-RIG * 0.005);
        for (int i = 0; i < futN; i++) { fut[3 * i] = qx + AHEAD * Math.sin(a) - SIDEW * Math.cos(a); fut[3 * i + 1] = qy - AHEAD * Math.cos(a) - SIDEW * Math.sin(a); fut[3 * i + 2] = a; T += 0.005; while (tap < taps && tt[tap % TN] + td[tap % TN] + h.lag <= T) { U += tw[tap % TN] * h.gain * ix[tap % TN]; V += tw[tap % TN] * h.gain * iy[tap % TN]; tap++; } X += U * 0.005; Y += V * 0.005; U *= 1 - DRAG * 0.005; V *= 1 - DRAG * 0.005; qx += k * (X - qx); qy += k * (Y - qy); a += w * 0.005; w *= 0.985; }
    }

    // ---------- the taps ----------
    private static final int TN = 64; private final double[] tt = new double[TN], ix = new double[TN], iy = new double[TN], fr = new double[TN], fa = new double[TN], tw = new double[TN], td = new double[TN], pfu = new double[TN], pfv = new double[TN]; private final boolean[] judged = new boolean[TN]; private int taps, open;       // time the finger is lifted, expected push, finger seen from the camera (right, ahead)

    // ---------- where the ball is: several ideas about delay and strength, each with its own estimate ----------
    private final class Hyp { int way; double lag, gain, x, y, u, v, t, pxx, pxv, pvv, score; int done; boolean on;
        void set(Hyp h) { x = h.x; y = h.y; u = h.u; v = h.v; t = h.t; pxx = h.pxx; pxv = h.pxv; pvv = h.pvv; done = h.done; on = h.on; score = h.score; }
        /** Moves on to time T with all pushes that take effect until then. real: the true place of the finger relative to the ball counts, otherwise the expected push. */
        void go(double T, boolean real) {
            while (t < T - 1e-9) {
                double e = T; boolean push = false; if (done < taps) { double q = tt[done % TN] + td[done % TN] + lag; if (q <= T) { e = Math.max(t, q); push = true; } } double d = e - t; while (d > 1e-9) { double s = Math.min(d, 0.008); move(s); d -= s; } t = e;
                if (push) { int k = done % TN; double ax, ay; if (real) { cam(e); double c = Math.cos(ka), s = Math.sin(ka), gx = kx + c * fr[k] - s * fa[k], gy = ky + s * fr[k] + c * fa[k]; ax = PULL * (x - gx); ay = PULL * (y - gy); if (way == 1) { double dx = x - kx, dy = y - ky, br = c * dx + s * dy, ba = -s * dx + c * dy, z = GolfMap.CT * ba + GolfMap.ST * (GolfMap.H - GolfMap.BALL), pr = PIX * (eyes.cx + eyes.f * br / z - pfu[k]), pa = PIX * (pfv[k] - eyes.cy - eyes.f * (-GolfMap.ST * ba + GolfMap.CT * (GolfMap.H - GolfMap.BALL)) / z); ax = c * pr - s * pa; ay = s * pr + c * pa; } double l = Math.hypot(ax, ay); if (l > maxHit) { ax *= maxHit / l; ay *= maxHit / l; } } else { ax = ix[k]; ay = iy[k]; } ax *= tw[k]; ay *= tw[k]; u += gain * ax; v += gain * ay; double l = Math.hypot(ax, ay) * gain; pvv += 0.0036 * l * l + 0.04; pxx += 2.5e-5 * l * l; done++; }
            }
        }
        private void move(double d) { double f = 1 - DRAG * d, nx = x + u * d, ny = y + v * d; if (GolfMap.ready && GolfMap.wall(nx, ny) < 0.12 && GolfMap.wall(x, y) >= 0.1) { double g = 0.06, gx = GolfMap.wall(x + g, y) - GolfMap.wall(x - g, y), gy = GolfMap.wall(x, y + g) - GolfMap.wall(x, y - g), l = Math.hypot(gx, gy); if (l > 1e-6) { gx /= l; gy /= l; double q = u * gx + v * gy; if (q < 0) { double tx = u - q * gx, ty = v - q * gy; u = 0.78 * tx - 0.5 * q * gx; v = 0.78 * ty - 0.5 * q * gy; pvv += 0.09 * (u * u + v * v) + 1; nx = x; ny = y; } } } x = nx; y = ny; u *= f; v *= f; pxx += 2 * d * pxv + d * d * pvv; pxv += d * pvv; pvv += 6 * d; }
        final double[][] snap = new double[MN][10];
        void keep(int m) { double[] q = snap[m % MN]; q[0] = x; q[1] = y; q[2] = u; q[3] = v; q[4] = t; q[5] = pxx; q[6] = pxv; q[7] = pvv; q[8] = done; q[9] = score; }
        void back(int m) { double[] q = snap[m % MN]; x = q[0]; y = q[1]; u = q[2]; v = q[3]; t = q[4]; pxx = q[5]; pxv = q[6]; pvv = q[7]; done = (int) q[8]; score = q[9]; }
        /** Goes through the last pictures again, from picture number m on; returns how badly it fits. */
        double again(int m) { back(m); double q = 0; for (int i = m; i < mn; i++) { if (i > m) keep(i); q += Math.min(40, seen(mt[i % MN], mx[i % MN], my[i % MN])); } return q; }
        double seen(double T, double mx, double my) {
            go(T, true); double sp = u * u + v * v, r = 0.0009 + sp * 1.6e-5, S = pxx + r, ex = mx - x, ey = my - y, q = (ex * ex + ey * ey) / S; score = score * 0.985 + 0.5 * Math.min(q, 30) + Math.log(S); double a = pxx / S, b = pxv / S; x += a * ex; y += a * ey; u += b * ex; v += b * ey; pvv -= b * pxv; pxv -= a * pxv; pxx -= a * pxx; return q;
        }
    }
    private static final int MN = 24; private final double[] mt = new double[MN], mx = new double[MN], my = new double[MN]; private int mn, m0;       // the last pictures: time and place of the ball
    private final double[] LAGS = {-0.024, -0.011, 0.002, 0.015, 0.028, 0.041, 0.054, 0.068, 0.083, 0.100, 0.122}, GAINS = {0.72, 0.86, 1.0, 1.16, 1.34}; private final Hyp[] hyp = new Hyp[LAGS.length * GAINS.length * 2]; private Hyp best, view = new Hyp(); private int misses, seenN; private double lastSeen = -9;
    { for (int i = 0; i < hyp.length; i++) { hyp[i] = new Hyp(); hyp[i].way = i / (LAGS.length * GAINS.length); hyp[i].lag = LAGS[i % LAGS.length]; hyp[i].gain = GAINS[i / LAGS.length % GAINS.length]; } }
    /** Sets the ideas about delay and strength: far apart as long as nothing is known, close around the known values later. */
    private void ideas(boolean close, double l, double g) { for (int i = 0; i < hyp.length; i++) { int a = i % LAGS.length, b = i / LAGS.length % GAINS.length; hyp[i].lag = close ? l + (a - 5) * 0.007 : LAGS[a]; hyp[i].gain = close ? g * (1 + (b - 2) * 0.07) : GAINS[b]; hyp[i].score = 0; } fine = close; }
    private boolean fine;
    /** Enough hits seen: from now on only ideas close to the best one. */
    private void closer() { if (fine || checked < 6 || best == null) return; double l = best.lag, g = best.gain; way = best.way; Hyp b = best; view.set(b); ideas(true, l, g); for (Hyp h : hyp) { h.set(view); h.score = 0; } lag = l; gain = g; mn = m0 = 0; open = taps; best = pick(); }
    private void place(double t, double x, double y, double u, double v, double vv) { mn = m0 = 0; open = taps; for (Hyp h : hyp) { h.x = x; h.y = y; h.u = u; h.v = v; h.t = t; h.pxx = 0.001; h.pxv = 0; h.pvv = vv; h.on = true; h.done = taps; if (!(h.score == h.score)) h.score = 0; } best = pick(); }
    private Hyp pick() { Hyp b = null; double m = 1e18; for (Hyp h : hyp) { double q = h.score + 2.0 * Math.pow((h.lag - lag) / 0.03, 2) * (known ? 1 : fine ? 0.6 : 0.3) + 2.0 * Math.pow(Math.log(h.gain / gain) / 0.2, 2) * (known ? 1 : fine ? 0.6 : 0.3) + (h.way != way ? known ? 14 : 5 : 0); if (q < m) { m = q; b = h; } } return b; }
    private final double[] hx = new double[8], hy = new double[8], ht = new double[8]; private int hn;
    /** The ball was seen at (x, y) in the picture of time t. */
    void ball(double t, double x, double y) {
        if (hn > 0 && phase == RUN) { int p = (hn - 1) % 8; double j = Math.hypot(x - hx[p], y - hy[p]), a = GolfMap.far(x, y), b = GolfMap.far(hx[p], hy[p]); if (j > 2.2 && t - ht[p] < 4 && (a > b + 1.2 || b > 1e6) && away(t, x, y) > 1.6) { falls++; note(t, String.format(Locale.US, "FELL, back at %.1f %.1f (was at %.1f %.1f, speed %.0f)", x, y, hx[p], hy[p], best == null ? 0 : speed())); place(t, x, y, 0, 0, 0.5); lastSeen = t; } }
        hx[hn % 8] = x; hy[hn % 8] = y; ht[hn % 8] = t; hn++; seenN++; if (best == null || t - lastSeen > 0.25) { place(t, x, y, 0, 0, best == null ? 0.2 : 100); lastSeen = t; misses = 0; return; }
        mt[mn % MN] = t; mx[mn % MN] = x; my[mn % MN] = y; for (Hyp h : hyp) h.keep(mn); mn++; if (mn - m0 > MN - 2) m0 = mn - MN + 2; double q0 = 0; for (Hyp h : hyp) { double q = h.seen(t, x, y); if (h == best) q0 = q; } lastSeen = t; best = pick(); if (judging) judge(t); closer();
        if (q0 > 25) { if (++misses >= 3 && hn >= 4) { int a = (hn - 1) % 8, b = (hn - 3) % 8; double d = ht[a] - ht[b]; if (d > 0.005 && d < 0.12) { double ux = (hx[a] - hx[b]) / d, uy = (hy[a] - hy[b]) / d; if (Math.hypot(ux, uy) < 40) { place(t, x, y, ux, uy, 30); note(t, String.format(Locale.US, "surprise: ball at %.2f %.2f speed %.1f %.1f", x, y, ux, uy)); surprises++; } } misses = 0; } } else misses = 0;
    }
    /** How far (x, y) is from where the ball should be at time t: a ball put back by the game is far away, a ball rolling on after a few missed pictures is not. */
    private double away(double t, double x, double y) { if (best == null) return 99; view.set(best); view.lag = best.lag; view.gain = best.gain; view.way = best.way; view.go(t, false); return Math.hypot(view.x - x, view.y - y); }
    int surprises, falls; static boolean judging = true;
    private final Hyp trial = new Hyp(); int lost, level, okN, lostN; static final double[] EVERY = {0.045, 0.06, 0.08, 0.1, 0.125, 0.15, 0.2, 0.25}; private double lastGood = -9;
    /** Did every hit really work? Compares what was seen since then with: it was lost, or it came later. */
    private void judge(double t) {
        if (open < taps - TN + 2) open = taps - TN + 2;
        for (int k = open; k < taps; k++) {
            int i = k % TN; double e = tt[i] + td[i] + best.lag; if (t < e + 0.016) return; if (t > e + 0.13) { open = k + 1; if (!judged[i]) { judged[i] = true; good(k); } continue; } if (judged[i]) { if (k == open) open++; continue; }
            int m = -1; for (int j = mn - 1; j >= m0; j--) if (mt[j % MN] <= e - 0.0005) { m = j; break; } if (m < m0) { judged[i] = true; continue; } int n = mn - 1 - m; if (n < 2) return; double size = Math.hypot(ix[i], iy[i]) * best.gain;
            // picture number m was still before the hit: start with the state before the next picture
            double[] keepS = best.snap[m % MN].clone(); trial.lag = best.lag; trial.gain = best.gain; trial.way = best.way; double w0 = tw[i], d0 = td[i]; double base = run(best, m), b1 = base - Math.max(9, 24 - size * 2), w1 = 1, dd = 0; for (int c = 0; c < 4; c++) { tw[i] = c == 0 ? 0 : 1; td[i] = d0 + (c == 0 ? 0 : 0.03 * c); if (c > 0 && t < e + 0.03 * c + 0.016) continue; double q = run(best, m) + (c == 0 ? 2 : 1); if (q < b1) { b1 = q; w1 = tw[i]; dd = td[i]; } }
            if (w1 == 1 && dd == 0) { tw[i] = w0; td[i] = d0; if (n >= 4 || t > e + 0.06) { double alt; tw[i] = 0; alt = run(best, m); tw[i] = w0; if (alt > base + 8) { judged[i] = true; good(k); } } if (!judged[i]) return; continue; }
            tw[i] = w1; td[i] = dd; judged[i] = true; if (w1 == 0) { checked++; lost++; lostN++; note(t, String.format(Locale.US, "hit %d (%.1f) did not work, %.0f ms after the one before (fit %.0f instead of %.0f)", k, size, k > 0 ? (tt[i] - tt[(i + TN - 1) % TN]) * 1000 : 0, b1, base)); } else { good(k); note(t, String.format(Locale.US, "hit %d (%.1f) came %.0f ms later", k, size, dd * 1000)); }
            for (Hyp h : hyp) h.again(m); best = pick();
            if (lostN >= 3 && lostN > okN && level < EVERY.length - 1) { level++; lostN = okN = 0; every = EVERY[level]; note(t, String.format(Locale.US, "hits only every %.0f ms from now on", every * 1000)); }
        }
    }
    private int checked; boolean firstWorked;
    private void good(int k) { if (k == 0) firstWorked = true; checked++; okN++; if (okN > 12) { okN /= 2; lostN /= 2; } }
    private double run(Hyp h, int m) { System.arraycopy(h.snap[m % MN], 0, trial.snap[m % MN], 0, 10); return trial.again(m); }

    // ---------- planning ----------
    private static final int K = 9; private final double[] pu = new double[K], pv = new double[K], bu = new double[K], bv = new double[K]; private double planT = -1; double every = 0.045; private long rnd = 88172645463325252L; int tries = 1200; double bestCost;
    private double rand() { rnd ^= rnd << 13; rnd ^= rnd >>> 7; rnd ^= rnd << 17; return (rnd >>> 11) * (1.0 / 9007199254740992.0); }
    private double cruise = 21; double keep = 0.42, plan = 0.8;                                            // distance to walls, share of the strongest hit used for planning
    double clock = -1;                                                         // when the game's clock started (first hit)
    /** Cost of a row of hits, one every {@link #every} seconds, from a place and speed at time T (first hit at once). */
    private double cost(double x, double y, double u, double v, double T, double[] U, double[] V, double limit) {
        double pw = GolfMap.wall(x, y); double c = 0, lim = maxHit * gain * plan; int sub = Math.max(4, (int) Math.round(every / 0.0115)); double d = every / sub, f = 1 - DRAG * d, tm = clock < 0 ? 0 : T - clock;
        for (int k = 0; k < K; k++) {
            double l = U[k] * U[k] + V[k] * V[k]; if (l > lim * lim) c += (Math.sqrt(l) - lim) * 0.05; u += U[k]; v += V[k]; c += 1.2e-5 * l; double sp = Math.sqrt(u * u + v * v); if (sp > top) c += (sp - top) * (sp - top) * 0.004;
            for (int i = 0; i < sub; i++) {
                x += u * d; y += v * d; u *= f; v *= f; tm += d; double hx = x - GolfMap.HX, hy = y - GolfMap.HY, hd = hx * hx + hy * hy; if (hd < 0.16) { double s = Math.hypot(u, v); return c + (k * every + (i + 1) * d) + (s > 13 ? (s - 13) * 0.02 : 0); }
                double w = GolfMap.wall(x, y); if (w < keep) { double e = keep - w; c += e * e * 0.9 * sub / 4; if (w < 0.16 && w < pw) return c + crash(x, y, u, v, (k * sub + i) * d); } pw = w;
                if (y > 35.8 && y < 40.2) { double m = GolfMap.pillX(tm); double g = GolfMap.seg(x, y, m - GolfMap.PILL, GolfMap.pillY(m - GolfMap.PILL), m + GolfMap.PILL, GolfMap.pillY(m + GolfMap.PILL)) - GolfMap.PR - GolfMap.BALL; if (g < 0.28) { double e = 0.28 - g; c += e * e * 1.5; if (g < 0.03) return c + crash(x, y, u, v, (k * sub + i) * d); } }
                else if (y > 51 && y < 57.2 && x > 11) { double a = GolfMap.bar(tm), sa = Math.sin(a) * GolfMap.BL, cb = Math.cos(a) * GolfMap.BL; double g = GolfMap.seg(x, y, GolfMap.BX - cb, GolfMap.BY - sa, GolfMap.BX + cb, GolfMap.BY + sa) - GolfMap.BR - GolfMap.BALL; if (g < 0.35) { double e = 0.35 - g; c += e * e * 1.5; if (g < 0.03) return c + crash(x, y, u, v, (k * sub + i) * d); } }
            }
            if (c > limit) return c;
        }
        // from the end of the plan on: way still to go, and the time to turn the speed into the right direction
        double D = GolfMap.far(x, y); if (D > 1e6) return c + 5; double g = 0.25, gx = GolfMap.far(x - g, y) - GolfMap.far(x + g, y), gy = GolfMap.far(x, y - g) - GolfMap.far(x, y + g), l = Math.hypot(gx, gy); if (l < 1e-6 || l > 50) return c + K * every + D / cruise + 0.2; gx /= l; gy /= l; double w = cruise, eu = u - w * gx, ev = v - w * gy; c += K * every + D / cruise + Math.sqrt(eu * eu + ev * ev) * 0.0085;
        double sp = Math.hypot(u, v); if (sp > 1) { double ux = u / sp, uy = v / sp, r = 0; while (r < 3.2) { r += 0.4; if (GolfMap.wall(x + ux * r, y + uy * r) < 0.3) break; } double need = sp * sp / (2 * 110) + 0.3; if (r < need) c += (need - r) * 0.06; }
        return c;
    }
    /** Running into something: as if two seconds were lost there, less when it happens later. */
    private double crash(double x, double y, double u, double v, double after) { double l = Math.hypot(u, v) + 1e-6, D = GolfMap.far(x - u / l * 0.35, y - v / l * 0.35); if (D > 1e6) D = 80; return after + D / cruise + 2 - after * 1.5; }
    private final double[] qu = new double[K], qv = new double[K];
    /** Improves the row of hits by trying many changes; the old plan, moved on by the time that has passed, is the start. */
    private void think(double x, double y, double u, double v, double T) {
        if (planT > 0) { double s = (T - planT) / every; if (s > 0.01 && s < 3) { int i = (int) s; double f = s - i; for (int k = 0; k < K; k++) { double a = k + i < K ? pu[k + i] : 0, b = k + i + 1 < K ? pu[k + i + 1] : 0, c = k + i < K ? pv[k + i] : 0, e = k + i + 1 < K ? pv[k + i + 1] : 0; qu[k] = a * (1 - f) + b * f; qv[k] = c * (1 - f) + e * f; } System.arraycopy(qu, 0, pu, 0, K); System.arraycopy(qv, 0, pv, 0, K); } else if (s >= 3) { java.util.Arrays.fill(pu, 0); java.util.Arrays.fill(pv, 0); } } planT = T; cruise = top * 0.87;
        double m = cost(x, y, u, v, T, pu, pv, 1e9), lim = maxHit * gain * plan; 
        for (int n = 0; n < tries; n++) {
            System.arraycopy(pu, 0, qu, 0, K); System.arraycopy(pv, 0, qv, 0, K); double r = rand();
            if (r < 0.55) { int k = (int) (rand() * K); double s = lim * Math.pow(10, -1.6 * rand()); double a = (rand() - 0.5) * 2 * s, b = (rand() - 0.5) * 2 * s; qu[k] += a; qv[k] += b; if (rand() < 0.6 && k + 1 < K) { int j = k + 1 + (int) (rand() * Math.min(3, K - k - 1)); qu[j] -= a * rand(); qv[j] -= b * rand(); } }
            else if (r < 0.85) { int k = (int) (rand() * K), e = Math.min(K, k + 1 + (int) (rand() * 4)); double s = lim * Math.pow(10, -1.3 * rand()), a = (rand() - 0.5) * 2 * s, b = (rand() - 0.5) * 2 * s; for (int j = k; j < e; j++) { qu[j] += a; qv[j] += b; } }
            else { int e = 1 + (int) (rand() * 4); double an = rand() * 2 * Math.PI, s = lim * (0.4 + 0.6 * rand()); for (int j = 0; j < e; j++) { qu[j] = s * Math.cos(an); qv[j] = s * Math.sin(an); } if (rand() < 0.5) for (int j = e; j < K; j++) { qu[j] *= 0.5; qv[j] *= 0.5; } }
            for (int j = 0; j < K; j++) { double l = Math.hypot(qu[j], qv[j]); if (l > lim) { qu[j] *= lim / l; qv[j] *= lim / l; } }
            double c = cost(x, y, u, v, T, qu, qv, m); if (c < m) { m = c; System.arraycopy(qu, 0, pu, 0, K); System.arraycopy(qv, 0, pv, 0, K); }
        }
        bestCost = m;
    }

    // ---------- acting ----------
    boolean tap; double fingerX, fingerY, pushX, pushY, tapHold; private double busy = -1, r0, a0; double sx, sy, su, sv; int hits; double weak = 1.2;
    final GolfEyes eyes = new GolfEyes();
    /** Decides at time now (after the picture of time t) whether to tap and where; the result is in {@link #tap}, {@link #fingerX}, {@link #fingerY} (picture points). */
    void decide(double t, double now) {
        tap = false; if (best == null || phase != RUN && phase != READY || !GolfMap.ready) return; if (now < busy || now - lastSeen > 0.14 && phase == RUN) return;
        // first round ever: one hit at a time until delay and strength are known
        if (!known && checked < 5 && hits > 0 && open < taps && now - lastTap < 0.22) return;
        double up = now + 0.004 + hold, T = up + best.lag; ahead(best); view.set(best); view.lag = best.lag; view.gain = best.gain; view.way = best.way; view.go(T, false); sx = view.x; sy = view.y; su = view.u; sv = view.v;
        if (!GolfMap.on(sx, sy) || !GolfMap.on(best.x, best.y)) return; think(sx, sy, su, sv, T); double a = pu[0], b = pv[0]; if (Math.hypot(a, b) < weak) return;
        // where the finger has to be: opposite of the push, as far as the strength needs
        cam(T); double c = Math.cos(ka), s = Math.sin(ka), dx = sx - kx, dy = sy - ky, br = c * dx + s * dy, ba = -s * dx + c * dy, wr = (c * a + s * b) / best.gain / PULL, wa = (-s * a + c * b) / best.gain / PULL, q = 1; eyes.x = kx; eyes.y = ky; eyes.a = ka; double u = 0, v = 0; boolean ok = false;
        double hb = GolfMap.H - GolfMap.BALL, zb = GolfMap.CT * ba + GolfMap.ST * hb, ub = eyes.cx + eyes.f * br / zb, vb = eyes.cy + eyes.f * (-GolfMap.ST * ba + GolfMap.CT * hb) / zb;
        for (int i = 0; i < 24; i++, q *= 0.92) { double fr = br - q * wr, fa = ba - q * wa; if (best.way == 1) { u = ub - q * wr * PULL / PIX; v = vb + q * wa * PULL / PIX; double p = (v - eyes.cy) / eyes.f, U = GolfMap.ST + p * GolfMap.CT; if (U < 0.05) continue; double k2 = hb / U; fa = k2 * (GolfMap.CT - p * GolfMap.ST); fr = k2 * (u - eyes.cx) / eyes.f; } else { if (fa < 2.5) continue; double z = GolfMap.CT * fa + GolfMap.ST * hb; u = eyes.cx + eyes.f * fr / z; v = eyes.cy + eyes.f * (-GolfMap.ST * fa + GolfMap.CT * hb) / z; } if (u > 14 && u < eyes.w - 14 && v > eyes.top + 110 && v < eyes.h - 26 && !(u < 34 && v > eyes.top + 270 && v < eyes.top + 430)) { r0 = fr; a0 = fa; ok = true; break; } }
        if (!ok || q * Math.hypot(a, b) < weak * 0.7) return; pushX = q * a / best.gain; pushY = q * b / best.gain; fingerX = u; fingerY = v; tapHold = hold; tap = true;
    }
    /** The tap was sent at this time. */
    void sent(double now) { int k = taps % TN; tt[k] = now + 0.004 + tapHold; tw[k] = 1; td[k] = 0; judged[k] = false; ix[k] = pushX; iy[k] = pushY; fr[k] = r0; fa[k] = a0; pfu[k] = fingerX; pfv[k] = fingerY; if (rec.length() < 900000) rec.append(String.format(Locale.US, "TAP %d at %.4f finger %.1f %.1f push %.2f %.2f from %.2f %.2f speed %.1f %.1f cost %.2f%n", taps, now - t0, fingerX, fingerY, pushX, pushY, sx, sy, su, sv, bestCost)); lastTap = now; taps++; hits++; busy = Math.max(now + tapHold + gap, now + every - 0.012); if (clock < 0) clock = tt[k] + best.lag; if (phase == READY) phase = RUN; }

    // ---------- a picture ----------
    int act, blind; private double sayT = -9, foundT = -1, lookT = -9, okT = -9, holeT = -1; boolean odd; double still = -1;
    /** Works out one picture (it shows the game at time t, now is the time). Afterwards {@link #tap} says whether to tap. */
    void onFrame(double t, double now) {
        tap = false; if (!GolfMap.ready) { state = "getting ready…"; return; }
        if (phase == OVER) return;
        if (phase == LOOK) {
            if (now - lookT < 0.03) return; lookT = now; if (eyes.start()) { if (foundT < 0) { foundT = now; note(t, String.format(Locale.US, "start picture found: canvas from row %.1f, fit %.2f, %s", eyes.top, eyes.startFit, eyes.bright > 1 ? "dark" : "light")); } state = "ready"; camera(t, eyes.x, eyes.y, eyes.a); if (now - foundT > 0.35) { place(t, GolfMap.SX, GolfMap.SY, 0, 0, 0.05); lastSeen = t; okT = t; phase = READY; decide(t, now); } return; }
            foundT = -1; eyes.bright = 1; if (eyes.anywhere()) { double bx = eyes.x - Math.sin(eyes.a) * AHEAD, by = eyes.y + Math.cos(eyes.a) * AHEAD; eyes.show(bx, by, GolfMap.BALL); if (eyes.ball(eyes.u, eyes.v, 230)) { eyes.ground(eyes.bu, eyes.bv, GolfMap.BALL); camera(t, eyes.x, eyes.y, eyes.a); ball(t, eyes.gx, eyes.gy); okT = t; if (seenN > 3) { note(t, String.format(Locale.US, "joined in at %.1f %.1f", eyes.gx, eyes.gy)); clock = t - 3; phase = RUN; } state = "found the ball"; return; } } if (now - sayT > 1.5) { sayT = now; note(t, String.format(Locale.US, "no start picture (best fit %.2f, canvas from %.0f), no known view (%.2f)", eyes.tryFit, eyes.tryTop, eyes.fit)); } state = "looking for the course…"; return;
        }
        boolean fresh = clock > 0 && t - clock < 0.6; if (phase == READY) { eyes.x = GolfEyes.S0X; eyes.y = GolfEyes.S0Y; eyes.a = GolfEyes.S0A; decide(t, now); return; }
        cam(t); eyes.bright = 1; eyes.x = kx; eyes.y = ky; eyes.a = ka; boolean g = eyes.follow(); if (!g && fresh) { eyes.bright = 3.42; eyes.x = GolfEyes.S0X; eyes.y = GolfEyes.S0Y; eyes.a = GolfEyes.S0A; if (eyes.score(eyes.x, eyes.y, eyes.a, 1) > 0.5) { eyes.bright = 1; camera(t, eyes.x, eyes.y, eyes.a); lastSeen = okT = t; mn = m0 = 0; for (Hyp h : hyp) { h.x = GolfMap.SX; h.y = GolfMap.SY; h.u = h.v = 0; h.t = t; h.done = 0; h.pxx = 0.0005; h.pxv = 0; h.pvv = 0.02; } dark++; if (bold && taps < 20 || now - lastTap > 0.25) decide(t, now); return; } eyes.bright = 1; }
        if (!g && t - okT > 0.05) g = eyes.anywhere();
        if (!g) { blind++; if (blind == 3) odd = true; if (t - okT > (holeNear() ? 0.35 : 2.5)) { over(t); return; } if (t - okT < 0.1) { decide(t, now); line(t, false); } return; }
        blind = 0; okT = t; camera(t, eyes.x, eyes.y, eyes.a); view.set(best); view.lag = best.lag; view.gain = best.gain; view.way = best.way; futN = 0; view.go(t, true); boolean s = false; if (eyes.show(view.x, view.y, GolfMap.BALL)) s = eyes.ball(eyes.u, eyes.v, 42); if (!s && t - lastSeen > 0.05) { eyes.show(eyes.x - Math.sin(eyes.a) * AHEAD, eyes.y + Math.cos(eyes.a) * AHEAD, GolfMap.BALL); s = eyes.ball(eyes.u, eyes.v, 230); }
        if (s) { eyes.ground(eyes.bu, eyes.bv, GolfMap.BALL); ball(t, eyes.gx, eyes.gy); }
        double hd = best == null ? 9 : Math.hypot(best.x - GolfMap.HX, best.y - GolfMap.HY); if (hd < 0.75 && s && speed() < 3 || holeNear() && t - lastSeen > 0.3) { if (holeT < 0) { holeT = t; note(t, String.format(Locale.US, "IN THE HOLE after about %.2f s", t - clock)); } } else if (hd > 1.2) holeT = -1; if (holeT > 0) { if (t - holeT > 0.25) over(t); return; }
        decide(t, now); line(t, s);
    }
    int dark; private double lastTap = -9, endT = -1; private boolean holeNear() { return best != null && Math.hypot(best.x - GolfMap.HX, best.y - GolfMap.HY) < 2.2; }
    private void over(double t) { if (phase == OVER) return; phase = OVER; endT = holeT > 0 ? holeT : t; note(t, String.format(Locale.US, "OVER: %s after %.2f s, %d falls, %d hits, %d lost, %d surprises, delay %.0f ms, push x%.2f%s, a hit every %.0f ms", holeT > 0 || holeNear() ? "hole" : "lost sight", time(), falls, hits, lost, surprises, lagNow() * 1000, gainNow(), best != null && best.way == 1 ? " (on the screen)" : "", every * 1000)); }
    double time() { return clock < 0 ? 0 : (endT > 0 ? endT : lastSeen) - clock; } boolean inHole() { return phase == OVER && (holeT > 0 || holeNear()); }
    private void line(double t, boolean s) { if (rec.length() < 900000) rec.append(String.format(Locale.US, "%.4f cam %.3f %.3f %.4f %d %.2f %.2f ball %d %.3f %.3f est %.2f %.2f %.1f %.1f lag %.0f g %.2f w %d%n", t - t0, eyes.x, eyes.y, eyes.a, eyes.seen, eyes.err, eyes.share, s ? 1 : 0, s ? eyes.gx : 0, s ? eyes.gy : 0, best.x, best.y, best.u, best.v, best.lag * 1000, best.gain, best.way)); }
    final StringBuilder rec = new StringBuilder();

    double ballX, ballY;
    /** Where the ball will be on the picture when the next tap begins. */
    void ballAt() { ballX = eyes.cx; ballY = eyes.cy; if (eyes.show(sx, sy, GolfMap.BALL)) { ballX = Math.max(10, Math.min(eyes.w - 10, eyes.u)); ballY = Math.max(eyes.top + 100, Math.min(eyes.h - 30, eyes.v)); } }
    boolean seenEnough() { return hits >= 12 && seenN > 40; } double learntLag() { return 0.5 * lag * (known ? 1 : 0) + lagNow() * (known ? 0.5 : 1); } int learntWay() { return best == null ? way : best.way; } double learntGain() { return known ? Math.sqrt(gain * gainNow()) : gainNow(); }

    void reset(double now) { log.setLength(0); rec.setLength(0); t0 = now; rec.append(String.format(Locale.US, "T0 %.4f%n", now)); foundT = lookT = holeT = endT = -1; checked = 0; firstWorked = false; okT = lastTap = -9; blind = dark = 0; odd = false; eyes.bright = 1; eyes.lens(); phase = LOOK; best = null; cn = taps = hn = hits = falls = surprises = misses = seenN = 0; open = mn = m0 = lost = lostN = okN = 0; every = EVERY[level]; clock = -1; planT = -1; busy = -1; lastSeen = -9; futN = 0; java.util.Arrays.fill(pu, 0); java.util.Arrays.fill(pv, 0); for (Hyp h : hyp) { h.score = 0; h.on = false; } ideas(known, lag, gain); }
    double speed() { return best == null ? 0 : Math.hypot(best.u, best.v); } double lagNow() { return best == null ? lag : best.lag; } double gainNow() { return best == null ? gain : best.gain; } double bx() { return best == null ? 0 : best.x; } double by() { return best == null ? 0 : best.y; } double bu() { return best == null ? 0 : best.u; } double bv() { return best == null ? 0 : best.v; }
}
