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
    // measured in two real rounds (242 hits): every hit adds 2.6 times the distance finger - ball on the grass, and the ball is never faster than 16.4
    static double DRAG = 0.85, PULL = 2.6, VMAX = 16.4, TIME = Double.parseDouble(System.getProperty("time", "0.0065")), SIDE = Double.parseDouble(System.getProperty("side", "0.011")), HITQ = Double.parseDouble(System.getProperty("hitq", "0.022")), ROLL = Double.parseDouble(System.getProperty("roll", "4"));      // TIME, SIDE: how exact a picture is, in time and across the way
    double gain = 1, lag = 0.0295, hold = 0.022, gap = 0.014, maxHit = 10;     // learned: strength compared with that, delay from lifting the finger to the push; how long a tap lasts, pause between taps
    double top = VMAX; boolean known, bold;                                    // highest speed

    // ---------- the camera ----------
    private static final int CN = 64; private final double[] ct = new double[CN], cx = new double[CN], cy = new double[CN], ca = new double[CN]; private int cn;
    static final double TURN = 2.88, RIG = 7.3, AHEAD = 9.36, SIDEW = -0.24;                // the camera stands this far behind a point that follows the ball
    int jumps; private int skip;
    /** The camera seen in a picture. The game shows it far too near to the ball in one picture after every hit; such a picture does not count. */
    void camera(double t, double x, double y, double a) {
        if (cn > 0 && best != null && phase == RUN) {
            int l = (cn - 1) % CN; double d = t - ct[l]; if (d > 0 && d < 0.08) {
                view.set(best); view.go(t, false); double qx = cx[l] - AHEAD * Math.sin(ca[l]) + SIDEW * Math.cos(ca[l]), qy = cy[l] + AHEAD * Math.cos(ca[l]) + SIDEW * Math.sin(ca[l]), k = 1 - Math.exp(-RIG * d); qx += k * (view.x - view.u * d / 2 - qx); qy += k * (view.y - view.v * d / 2 - qy);
                double ex = view.x - qx, ey = view.y - qy, L = Math.hypot(ex, ey), mx = x - AHEAD * Math.sin(a) + SIDEW * Math.cos(a) - qx, my = y + AHEAD * Math.cos(a) + SIDEW * Math.sin(a) - qy, q = (mx * ex + my * ey) / Math.max(1e-6, L);
                if (L > 0.5 && q > 0.2 * L && skip < 2) { skip++; jumps++; a = ca[l] + (1 - Math.exp(-TURN * d)) * (GolfMap.turn(view.x, view.y) - ca[l]); x = qx + AHEAD * Math.sin(a) - SIDEW * Math.cos(a); y = qy - AHEAD * Math.cos(a) - SIDEW * Math.sin(a); } else skip = 0;
            }
        }
        int k = cn % CN; ct[k] = t; cx[k] = x; cy[k] = y; ca[k] = a; cn++; }
    private double kx, ky, ka;                                                 // camera at a time (result)
    private final double[] fut = new double[3 * 40]; private double futT; private int futN;
    /** Where the camera is at time t: between the pictures seen, or carried on with the way it follows the ball. */
    private void cam(double t) {
        if (cn == 0) { kx = ky = ka = 0; return; } int n = Math.min(cn, CN), l = (cn - 1) % CN; if (t >= ct[l]) { double q = (t - futT) / 0.005; int i = (int) q; if (futN == 0) { kx = cx[l]; ky = cy[l]; ka = ca[l]; return; } if (i >= futN - 1) { kx = fut[3 * (futN - 1)]; ky = fut[3 * (futN - 1) + 1]; ka = fut[3 * (futN - 1) + 2]; return; } if (i < 0) { i = 0; q = 0; } q -= i; kx = fut[3 * i] * (1 - q) + fut[3 * i + 3] * q; ky = fut[3 * i + 1] * (1 - q) + fut[3 * i + 4] * q; ka = fut[3 * i + 2] * (1 - q) + fut[3 * i + 5] * q; return; }
        for (int i = 1; i < n; i++) { int b = (cn - i) % CN, a = (cn - 1 - i + CN) % CN; if (ct[a] <= t) { double q = (t - ct[a]) / Math.max(1e-6, ct[b] - ct[a]); kx = cx[a] + (cx[b] - cx[a]) * q; ky = cy[a] + (cy[b] - cy[a]) * q; ka = ca[a] + (ca[b] - ca[a]) * q; return; } } int o = (cn - n) % CN; kx = cx[o]; ky = cy[o]; ka = ca[o];
    }
    /** Carries the camera on from the last picture while the ball goes on from (x, y) with speed (u, v). */
    private void ahead(Hyp h) {
        int l = (cn - 1) % CN; double px = cx[l], py = cy[l], a = ca[l], goal = a;
        double turn = 1 - Math.exp(-TURN * 0.005), qx = px - AHEAD * Math.sin(a) + SIDEW * Math.cos(a), qy = py + AHEAD * Math.cos(a) + SIDEW * Math.sin(a), X = h.x, Y = h.y, U = h.u, V = h.v, T = h.t; futT = ct[l]; futN = 40; int tap = h.done; double k = 1 - Math.exp(-RIG * 0.005);
        for (int i = 0; i < futN; i++) { fut[3 * i] = qx + AHEAD * Math.sin(a) - SIDEW * Math.cos(a); fut[3 * i + 1] = qy - AHEAD * Math.cos(a) - SIDEW * Math.sin(a); fut[3 * i + 2] = a; T += 0.005; while (tap < taps && tt[tap % TN] + td[tap % TN] + h.lag <= T) { U += tw[tap % TN] * h.gain * ix[tap % TN]; V += tw[tap % TN] * h.gain * iy[tap % TN]; double sp = Math.sqrt(U * U + V * V); if (sp > top) { U *= top / sp; V *= top / sp; } tap++; } X += U * 0.005; Y += V * 0.005; U *= 1 - DRAG * 0.005; V *= 1 - DRAG * 0.005; qx += k * (X - qx); qy += k * (Y - qy); if (i % 2 == 0) goal = GolfMap.turn(X, Y); a += turn * (goal - a); }
    }

    // ---------- the taps ----------
    private static final int TN = 64; private final double[] tt = new double[TN], ix = new double[TN], iy = new double[TN], fr = new double[TN], fa = new double[TN], tw = new double[TN], td = new double[TN]; private final boolean[] judged = new boolean[TN]; private int taps, open;       // time the finger is lifted, expected push, finger seen from the camera (right, ahead)

    // ---------- where the ball is: several ideas about delay and strength, each with its own estimate ----------
    private final class Hyp { double lag, gain, x, y, u, v, t, score; int done; boolean on; final double[] c = new double[10];      // c: errors xx xy yy, xu xv yu yv, uu uv vv
        void set(Hyp h) { x = h.x; y = h.y; u = h.u; v = h.v; t = h.t; done = h.done; on = h.on; score = h.score; lag = h.lag; gain = h.gain; System.arraycopy(h.c, 0, c, 0, 10); }
        /** Moves on to time T with all pushes that take effect until then. real: the true place of the finger relative to the ball counts, otherwise the expected push. */
        void go(double T, boolean real) {
            while (t < T - 1e-9) {
                double e = T; boolean push = false; if (done < taps) { double q = tt[done % TN] + td[done % TN] + lag; if (q <= T) { e = Math.max(t, q); push = true; } } double d = e - t; while (d > 1e-9) { double s = Math.min(d, 0.008); move(s); d -= s; } t = e;
                if (push) { int k = done % TN; done++; if (tw[k] == 0) continue; double ax, ay, g = PULL * gain; boolean spring = false; if (real) { cam(e); double cs = Math.cos(ka), sn = Math.sin(ka), gx = kx + cs * fr[k] - sn * fa[k], gy = ky + sn * fr[k] + cs * fa[k]; ax = g * (x - gx); ay = g * (y - gy); spring = true; } else { ax = gain * ix[k]; ay = gain * iy[k]; }
                    u += ax; v += ay; double l2 = ax * ax + ay * ay; if (spring) { c[7] += 2 * g * c[3] + g * g * c[0]; c[8] += g * (c[4] + c[5]) + g * g * c[1]; c[9] += 2 * g * c[6] + g * g * c[2]; c[3] += g * c[0]; c[4] += g * c[1]; c[5] += g * c[1]; c[6] += g * c[2]; }
                    c[0] += 2.5e-5 * ax * ax; c[1] += 2.5e-5 * ax * ay; c[2] += 2.5e-5 * ay * ay; double n = HITQ * l2 + 0.02; c[7] += n; c[9] += n; limit(); }
            }
        }
        /** Never faster than the game allows: what the hit adds along the way is lost, the direction stays. */
        private void limit() { double w = Math.sqrt(u * u + v * v); if (w <= top) return; double f = top / w, ux = u / w, uy = v / w, a = f * (1 - ux * ux), b = -f * ux * uy, d = f * (1 - uy * uy); u *= f; v *= f; double p = c[3], q = c[4]; c[3] = p * a + q * b; c[4] = p * b + q * d; p = c[5]; q = c[6]; c[5] = p * a + q * b; c[6] = p * b + q * d; double m = c[7], n = c[8], o = c[9], m0 = m * a + n * b, n0 = m * b + n * d, m1 = n * a + o * b, n1 = n * b + o * d; c[7] = a * m0 + b * m1 + 0.05 * ux * ux; c[8] = a * n0 + b * n1 + 0.05 * ux * uy; c[9] = b * n0 + d * n1 + 0.05 * uy * uy; }
        private void move(double d) {
            double f = 1 - DRAG * d, nx = x + u * d, ny = y + v * d; if (GolfMap.ready && GolfMap.wall(nx, ny) < 0.12 && GolfMap.wall(x, y) >= 0.1) { double g = 0.06, gx = GolfMap.wall(x + g, y) - GolfMap.wall(x - g, y), gy = GolfMap.wall(x, y + g) - GolfMap.wall(x, y - g), l = Math.hypot(gx, gy); if (l > 1e-6) { gx /= l; gy /= l; double q = u * gx + v * gy; if (q < 0) { double tx = u - q * gx, ty = v - q * gy; u = 0.85 * tx - 0.5 * q * gx; v = 0.85 * ty - 0.5 * q * gy; double n = 0.06 * (u * u + v * v) + 1; c[7] += n; c[9] += n; nx = x; ny = y; } } }
            x = nx; y = ny; u *= f; v *= f; c[0] += d * (2 * c[3] + d * c[7]); c[1] += d * (c[4] + c[5] + d * c[8]); c[2] += d * (2 * c[6] + d * c[9]); c[3] = (c[3] + d * c[7]) * f; c[4] = (c[4] + d * c[8]) * f; c[5] = (c[5] + d * c[8]) * f; c[6] = (c[6] + d * c[9]) * f; f *= f; c[7] = c[7] * f + ROLL * d; c[8] *= f; c[9] = c[9] * f + ROLL * d; }
        final double[][] snap = new double[MN][17];
        void keep(int m) { double[] q = snap[m % MN]; q[0] = x; q[1] = y; q[2] = u; q[3] = v; q[4] = t; q[5] = done; q[6] = score; System.arraycopy(c, 0, q, 7, 10); }
        void back(int m) { double[] q = snap[m % MN]; x = q[0]; y = q[1]; u = q[2]; v = q[3]; t = q[4]; done = (int) q[5]; score = q[6]; System.arraycopy(q, 7, c, 0, 10); }
        /** Goes through the last pictures again, from picture number m on; returns how badly it fits. */
        double again(int m) { back(m); double q = 0; for (int i = m; i < mn; i++) { if (i > m) keep(i); q += Math.min(40, seen(mt[i % MN], mx[i % MN], my[i % MN])); } return q; }
        /** The ball seen in a picture: exact across its way, along it only as exact as the time of the picture. Returns how badly it fits. */
        double seen(double T, double mx, double my) {
            go(T, true); double r = TIME * TIME, a = c[0] + SIDE * SIDE + r * u * u, b = c[1] + r * u * v, d = c[2] + SIDE * SIDE + r * v * v, D = a * d - b * b, ex = mx - x, ey = my - y, ia = d / D, ib = -b / D, id = a / D, q = ia * ex * ex + 2 * ib * ex * ey + id * ey * ey; score = score * 0.993 + 0.5 * Math.min(q, 30) + 0.5 * Math.log(D);
            double x0 = c[0] * ia + c[1] * ib, x1 = c[0] * ib + c[1] * id, y0 = c[1] * ia + c[2] * ib, y1 = c[1] * ib + c[2] * id, u0 = c[3] * ia + c[5] * ib, u1 = c[3] * ib + c[5] * id, v0 = c[4] * ia + c[6] * ib, v1 = c[4] * ib + c[6] * id; x += x0 * ex + x1 * ey; y += y0 * ex + y1 * ey; u += u0 * ex + u1 * ey; v += v0 * ex + v1 * ey;
            double xx = c[0], xy = c[1], yy = c[2], xu = c[3], xv = c[4], yu = c[5], yv = c[6]; c[0] -= x0 * xx + x1 * xy; c[1] -= x0 * xy + x1 * yy; c[2] -= y0 * xy + y1 * yy; c[3] -= x0 * xu + x1 * yu; c[4] -= x0 * xv + x1 * yv; c[5] -= y0 * xu + y1 * yu; c[6] -= y0 * xv + y1 * yv; c[7] -= u0 * xu + u1 * yu; c[8] -= u0 * xv + u1 * yv; c[9] -= v0 * xv + v1 * yv; return q;
        }
    }
    private static final int MN = 24; private final double[] mt = new double[MN], mx = new double[MN], my = new double[MN]; private int mn, m0;       // the last pictures: time and place of the ball
    private final double[] LAGS = {-0.024, -0.011, 0.002, 0.015, 0.028, 0.041, 0.054, 0.068, 0.083, 0.100, 0.122}, GAINS = {0.72, 0.86, 1.0, 1.16, 1.34}; private final Hyp[] hyp = new Hyp[LAGS.length * GAINS.length]; private Hyp best, view = new Hyp(); private int misses, seenN; private double lastSeen = -9;
    { for (int i = 0; i < hyp.length; i++) hyp[i] = new Hyp(); ideas(false, 0, 1); }
    /** Sets the ideas about delay and strength: far apart as long as nothing is known, close around the known values later. */
    private void ideas(boolean close, double l, double g) { for (int i = 0; i < hyp.length; i++) { int a = i % LAGS.length, b = i / LAGS.length % GAINS.length; hyp[i].lag = close ? l + (a - 5) * 0.005 : LAGS[a]; hyp[i].gain = close ? g * (1 + (b - 2) * 0.05) : GAINS[b]; hyp[i].score = 0; } fine = close; }
    private boolean fine;
    /** Enough hits seen: from now on only ideas close to the best one. */
    private void closer() { if (fine || checked < 6 || best == null) return; double l = best.lag, g = best.gain; view.set(best); ideas(true, l, g); for (Hyp h : hyp) { double a = h.lag, b = h.gain; h.set(view); h.lag = a; h.gain = b; h.score = 0; } lag = l; gain = g; mn = m0 = 0; open = taps; best = pick(); }
    private void place(double t, double x, double y, double u, double v, double vv) { mn = m0 = 0; open = taps; for (Hyp h : hyp) { h.x = x; h.y = y; h.u = u; h.v = v; h.t = t; java.util.Arrays.fill(h.c, 0); h.c[0] = h.c[2] = 0.001; h.c[7] = h.c[9] = vv; h.on = true; h.done = taps; if (!(h.score == h.score)) h.score = 0; } best = pick(); }
    private Hyp pick() { Hyp b = null; double m = 1e18, sl = known ? 0.010 : fine ? 0.02 : 0.03, sg = known ? 0.06 : fine ? 0.12 : 0.25; for (Hyp h : hyp) { double dl = (h.lag - lag) / sl, dg = Math.log(h.gain / gain) / sg, q = h.score + dl * dl + dg * dg; if (q < m) { m = q; b = h; } } return b; }
    private final double[] hx = new double[8], hy = new double[8], ht = new double[8]; private int hn;
    /** The ball was seen at (x, y) in the picture of time t. */
    void ball(double t, double x, double y) {
        if (hn > 0 && phase == RUN) { int p = (hn - 1) % 8; double j = Math.hypot(x - hx[p], y - hy[p]), a = GolfMap.far(x, y), b = GolfMap.far(hx[p], hy[p]); if (j > 2.2 && t - ht[p] < 4 && (a > b + 1.2 || b > 1e6) && away(t, x, y) > 1.6) { falls++; note(t, String.format(Locale.US, "FELL, back at %.1f %.1f (was at %.1f %.1f, speed %.0f)", x, y, hx[p], hy[p], best == null ? 0 : speed())); place(t, x, y, 0, 0, 0.5); lastSeen = t; } }
        hx[hn % 8] = x; hy[hn % 8] = y; ht[hn % 8] = t; hn++; seenN++; if (best == null || t - lastSeen > 0.25) { place(t, x, y, 0, 0, best == null ? 0.2 : 100); lastSeen = t; misses = 0; return; }
        if (phase == RUN) { // the phone hung for a moment: the ball is behind on its way (or far off): the ideas go on from here
            view.set(best); view.go(t, true); double w = Math.hypot(view.u, view.v), ex = x - view.x, ey = y - view.y; if (w > 3) { double al = (ex * view.u + ey * view.v) / w, ac = (ex * view.v - ey * view.u) / w; if (al < -0.036 * w - 0.12 && Math.abs(ac) < 0.12 - 0.35 * al) late++; else late = 0; if (late >= 2 || late == 1 && al < -0.055 * w - 0.12) { late = 0; hangs++; note(t, String.format(Locale.US, "hung for about %.0f ms at %.1f %.1f", -al / w * 1000, x, y)); for (Hyp h : hyp) { h.go(t, true); h.x += ex; h.y += ey; h.c[7] += 3; h.c[9] += 3; h.c[0] += 0.01; h.c[2] += 0.01; } mn = m0 = 0; open = taps; } } }
        mt[mn % MN] = t; mx[mn % MN] = x; my[mn % MN] = y; for (Hyp h : hyp) h.keep(mn); mn++; if (mn - m0 > MN - 2) m0 = mn - MN + 2; double q0 = 0; for (Hyp h : hyp) { double q = h.seen(t, x, y); if (h == best) q0 = q; } lastSeen = t; best = pick(); if (judging) judge(t); closer();
        if (q0 > 25) { if (++misses >= 3 && hn >= 4) { int a = (hn - 1) % 8, b = (hn - 3) % 8; double d = ht[a] - ht[b]; if (d > 0.005 && d < 0.12) { double ux = (hx[a] - hx[b]) / d, uy = (hy[a] - hy[b]) / d; if (Math.hypot(ux, uy) < 40) { place(t, x, y, ux, uy, 30); note(t, String.format(Locale.US, "surprise: ball at %.2f %.2f speed %.1f %.1f", x, y, ux, uy)); surprises++; } } misses = 0; } } else misses = 0;
    }
    /** How far (x, y) is from where the ball should be at time t: a ball put back by the game is far away, a ball rolling on after a few missed pictures is not. */
    private double away(double t, double x, double y) { if (best == null) return 99; view.set(best); view.go(t, false); return Math.hypot(view.x - x, view.y - y); }
    /** For tests: where the ball will be at time T with the hits known now. */
    double[] guess(double T) { if (best == null) return null; ahead(best); view.set(best); view.go(T, false); return new double[]{view.x, view.y, view.u, view.v}; }
    /** For tests: a hit from a recorded round. */
    void replay(double now, double u, double v) { double p = (v - eyes.cy) / eyes.f, U = GolfMap.ST + p * GolfMap.CT, k = (GolfMap.H - GolfMap.BALL) / U; a0 = k * (GolfMap.CT - p * GolfMap.ST); r0 = k * (u - eyes.cx) / eyes.f; double up = now + 0.004 + hold, T = up + lagNow(); if (best != null) { double[] g = guess(T); cam(T); double c = Math.cos(ka), s = Math.sin(ka), fx = kx + c * r0 - s * a0, fy = ky + s * r0 + c * a0; pushX = PULL * (g[0] - fx); pushY = PULL * (g[1] - fy); } fingerX = u; fingerY = v; tapHold = hold; sent(now); }
    int surprises, falls, hangs; private int late; static boolean judging = true;
    private final Hyp trial = new Hyp(); int lost, level, okN, lostN; static final double[] EVERY = {0.045, 0.06, 0.08, 0.1, 0.125, 0.15, 0.2, 0.25}; private double lastGood = -9;
    /** Did every hit really work? Compares what was seen since then with: it was lost, or it came later. */
    private void judge(double t) {
        if (open < taps - TN + 2) open = taps - TN + 2;
        for (int k = open; k < taps; k++) {
            int i = k % TN; double e = tt[i] + td[i] + best.lag; if (t < e + 0.016) return; if (t > e + 0.13) { open = k + 1; if (!judged[i]) { judged[i] = true; good(k); } continue; } if (judged[i]) { if (k == open) open++; continue; }
            int m = -1; for (int j = mn - 1; j >= m0; j--) if (mt[j % MN] <= e - 0.0005) { m = j; break; } if (m < m0) { judged[i] = true; continue; } int n = mn - 1 - m; if (n < 2) return; double size = Math.hypot(ix[i], iy[i]) * best.gain;
            // picture number m was still before the hit: start with the state before the next picture
            double[] keepS = best.snap[m % MN].clone(); trial.lag = best.lag; trial.gain = best.gain; double w0 = tw[i], d0 = td[i]; double base = run(best, m), b1 = base - LOST, w1 = 1, dd = 0; for (int c = 0; c < 4; c++) { tw[i] = c == 0 ? 0 : 1; td[i] = d0 + (c == 0 ? 0 : 0.03 * c); if (c > 0 && t < e + 0.03 * c + 0.016) continue; double q = run(best, m) + (c == 0 ? 0 : LATE - LOST); if (q < b1) { b1 = q; w1 = tw[i]; dd = td[i]; } }
            if (w1 == 1 && dd == 0) { tw[i] = w0; td[i] = d0; if (n >= 4 || t > e + 0.06) { double alt; tw[i] = 0; alt = run(best, m); tw[i] = w0; if (alt > base + 8) { judged[i] = true; good(k); } } if (!judged[i]) return; continue; }
            tw[i] = w1; td[i] = dd; judged[i] = true; if (w1 == 0) { checked++; lost++; lostN++; note(t, String.format(Locale.US, "hit %d (%.1f) did not work, %.0f ms after the one before (fit %.0f instead of %.0f)", k, size, k > 0 ? (tt[i] - tt[(i + TN - 1) % TN]) * 1000 : 0, b1, base)); } else { good(k); note(t, String.format(Locale.US, "hit %d (%.1f) came %.0f ms later", k, size, dd * 1000)); }
            for (Hyp h : hyp) h.again(m); best = pick();
            if (lostN >= 3 && lostN > okN && level < EVERY.length - 1) { level++; lostN = okN = 0; every = EVERY[level]; note(t, String.format(Locale.US, "hits only every %.0f ms from now on", every * 1000)); }
        }
    }
    static double LOST = Double.parseDouble(System.getProperty("lost", "20")), LATE = Double.parseDouble(System.getProperty("latex", "40"));       // in real rounds 1 or 2 of 242 hits did not work and none came later: only believe it when it is very clear
    private int checked; boolean firstWorked;
    private void good(int k) { if (k == 0) firstWorked = true; checked++; okN++; if (okN > 12) { okN /= 2; lostN /= 2; } }
    private double run(Hyp h, int m) { System.arraycopy(h.snap[m % MN], 0, trial.snap[m % MN], 0, 17); return trial.again(m); }

    // ---------- planning ----------
    private static final int K = 9; private final double[] pu = new double[K], pv = new double[K], bu = new double[K], bv = new double[K]; private double planT = -1; double every = 0.045; private long rnd = 88172645463325252L; int tries = 1200; double bestCost;
    private double rand() { rnd ^= rnd << 13; rnd ^= rnd >>> 7; rnd ^= rnd << 17; return (rnd >>> 11) * (1.0 / 9007199254740992.0); }
    private double cruise = 21; double keep = 0.34, plan = 0.8;                                            // distance to walls, share of the strongest hit used for planning
    double clock = -1;                                                         // when the game's clock started (first hit)
    /** Cost of a row of hits, one every {@link #every} seconds, from a place and speed at time T (first hit at once). */
    private double cost(double x, double y, double u, double v, double T, double[] U, double[] V, double limit) {
        double pw = GolfMap.wall(x, y); double c = 0, lim = maxHit * gain * plan; int sub = Math.max(4, (int) Math.round(every / 0.0115)); double d = every / sub, f = 1 - DRAG * d, tm = clock < 0 ? 0 : T - clock;
        for (int k = 0; k < K; k++) {
            double l = U[k] * U[k] + V[k] * V[k]; if (l > lim * lim) c += (Math.sqrt(l) - lim) * 0.05; u += U[k]; v += V[k]; c += 1.2e-5 * l; double sp = Math.sqrt(u * u + v * v); if (sp > top) { u *= top / sp; v *= top / sp; }
            for (int i = 0; i < sub; i++) {
                x += u * d; y += v * d; u *= f; v *= f; tm += d; double hx = x - GolfMap.HX, hy = y - GolfMap.HY, hd = hx * hx + hy * hy; if (hd < 0.16) { double s = Math.hypot(u, v); return c + (k * every + (i + 1) * d) - Math.min(s, top) * 0.002; }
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
        if (planT > 0) { double s = (T - planT) / every; if (s > 0.01 && s < 3) { int i = (int) s; double f = s - i; for (int k = 0; k < K; k++) { double a = k + i < K ? pu[k + i] : 0, b = k + i + 1 < K ? pu[k + i + 1] : 0, c = k + i < K ? pv[k + i] : 0, e = k + i + 1 < K ? pv[k + i + 1] : 0; qu[k] = a * (1 - f) + b * f; qv[k] = c * (1 - f) + e * f; } System.arraycopy(qu, 0, pu, 0, K); System.arraycopy(qv, 0, pv, 0, K); } else if (s >= 3) { java.util.Arrays.fill(pu, 0); java.util.Arrays.fill(pv, 0); } } planT = T; cruise = top * 0.972;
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
        double up = now + 0.004 + hold, T = up + best.lag; ahead(best); view.set(best); view.go(T, false); sx = view.x; sy = view.y; su = view.u; sv = view.v;
        if (!GolfMap.on(sx, sy) || !GolfMap.on(best.x, best.y)) return; think(sx, sy, su, sv, T); double a = pu[0], b = pv[0]; if (Math.hypot(a, b) < weak) return;
        // where the finger has to be: opposite of the push, as far as the strength needs
        cam(T); double c = Math.cos(ka), s = Math.sin(ka), dx = sx - kx, dy = sy - ky, br = c * dx + s * dy, ba = -s * dx + c * dy, wr = (c * a + s * b) / best.gain / PULL, wa = (-s * a + c * b) / best.gain / PULL, q = 1; eyes.x = kx; eyes.y = ky; eyes.a = ka; double u = 0, v = 0; boolean ok = false;
        double hb = GolfMap.H - GolfMap.BALL;
        for (int i = 0; i < 24; i++, q *= 0.92) { double fr = br - q * wr, fa = ba - q * wa; if (fa < 2.5) continue; double z = GolfMap.CT * fa + GolfMap.ST * hb; u = eyes.cx + eyes.f * fr / z; v = eyes.cy + eyes.f * (-GolfMap.ST * fa + GolfMap.CT * hb) / z; if (u > 14 && u < eyes.w - 14 && v > eyes.top + 110 && v < eyes.h - 26 && !(u < 34 && v > eyes.top + 270 && v < eyes.top + 430)) { r0 = fr; a0 = fa; ok = true; break; } }
        if (!ok || q * Math.hypot(a, b) < weak * 0.7) return; pushX = q * a / best.gain; pushY = q * b / best.gain; fingerX = u; fingerY = v; tapHold = hold; tap = true;
    }
    /** The tap was sent at this time. */
    void sent(double now) { int k = taps % TN; tt[k] = now + 0.004 + tapHold; tw[k] = 1; td[k] = 0; judged[k] = false; ix[k] = pushX; iy[k] = pushY; fr[k] = r0; fa[k] = a0; if (rec.length() < 900000) rec.append(String.format(Locale.US, "TAP %d at %.4f finger %.1f %.1f push %.2f %.2f from %.2f %.2f speed %.1f %.1f cost %.2f%n", taps, now - t0, fingerX, fingerY, pushX, pushY, sx, sy, su, sv, bestCost)); lastTap = now; taps++; hits++; busy = Math.max(now + tapHold + gap, now + every - 0.012); if (clock < 0) clock = tt[k] + best.lag; if (phase == READY) phase = RUN; }

    // ---------- a picture ----------
    int act, blind; private double sayT = -9, foundT = -1, lookT = -9, okT = -9, holeT = -1; boolean odd; double still = -1;
    /** Works out one picture (it shows the game at time t, now is the time). Afterwards {@link #tap} says whether to tap. */
    void onFrame(double t, double now) {
        tap = false; if (!GolfMap.ready) { state = "getting ready…"; return; }
        if (phase == OVER) return;
        if (phase == LOOK) {
            if (now - lookT < 0.03) return; lookT = now; if (eyes.start()) { if (foundT < 0) { foundT = now; note(t, String.format(Locale.US, "start picture found: canvas from row %.1f, middle %+.1f, fit %.2f (rest %.1f), %s", eyes.top, eyes.shift, eyes.startFit, eyes.startErr, eyes.bright > 1 ? "dark" : "light")); } state = "ready"; camera(t, eyes.x, eyes.y, eyes.a); if (now - foundT > 0.35) { place(t, GolfMap.SX, GolfMap.SY, 0, 0, 0.05); lastSeen = t; okT = t; phase = READY; decide(t, now); } return; }
            foundT = -1; eyes.bright = 1; if (eyes.anywhere()) { double bx = eyes.x - Math.sin(eyes.a) * AHEAD, by = eyes.y + Math.cos(eyes.a) * AHEAD; eyes.show(bx, by, GolfMap.BALL); if (eyes.ball(eyes.u, eyes.v, 230)) { eyes.ground(eyes.bu, eyes.bv, GolfMap.BALL); camera(t, eyes.x, eyes.y, eyes.a); ball(t, eyes.gx, eyes.gy); okT = t; if (seenN > 3) { note(t, String.format(Locale.US, "joined in at %.1f %.1f", eyes.gx, eyes.gy)); clock = t - 3; phase = RUN; } state = "found the ball"; return; } } if (now - sayT > 1.5) { sayT = now; note(t, String.format(Locale.US, "no start picture (best fit %.2f, canvas from %.0f), no known view (%.2f)", eyes.tryFit, eyes.tryTop, eyes.fit)); } state = "looking for the course…"; return;
        }
        boolean fresh = clock > 0 && t - clock < 0.6; if (phase == READY) { eyes.x = GolfEyes.S0X; eyes.y = GolfEyes.S0Y; eyes.a = GolfEyes.S0A; decide(t, now); return; }
        eyes.bright = 1; boolean g = false, s = false; if (best != null) {
            // the ball first, it is easy to see; then the camera from it. After a hit the game shows the camera nearer to the ball for one picture: look there too
            ahead(best); cam(t); view.set(best); view.go(t, true); double px = view.x, py = view.y, a = ka, X = kx, Y = ky, gone = t - lastSeen; eyes.x = X; eyes.y = Y; eyes.a = a; if (eyes.show(px, py, GolfMap.BALL)) { double u1 = eyes.u, v1 = eyes.v, qx = X - AHEAD * Math.sin(a) + SIDEW * Math.cos(a), qy = Y + AHEAD * Math.cos(a) + SIDEW * Math.sin(a), k = 0.41; eyes.x = X + k * (px - qx); eyes.y = Y + k * (py - qy); if (eyes.show(px, py, GolfMap.BALL)) s = eyes.ball((u1 + eyes.u) / 2, (v1 + eyes.v) / 2, 45 + Math.hypot(u1 - eyes.u, v1 - eyes.v) / 2 + Math.min(120, 600 * Math.max(0, gone - 0.03))); }
            if (s) g = eyes.anchor(px, py, a, Math.min(1.6, 0.4 + 10 * Math.max(0, gone - 0.02))); if (!g && s && t - okT > 0.022) g = eyes.near(px, py, a, view.u, view.v); if (!g) { eyes.x = X; eyes.y = Y; eyes.a = a; g = eyes.follow(); if (g) { s = eyes.show(px, py, GolfMap.BALL) && eyes.ball(eyes.u, eyes.v, 60) || wide(px, py, gone); } else s = false; } }
        if (!g && fresh) { eyes.bright = 3.42; eyes.x = GolfEyes.S0X; eyes.y = GolfEyes.S0Y; eyes.a = GolfEyes.S0A; if (eyes.score(eyes.x, eyes.y, eyes.a, 1) > 0.5) { eyes.bright = 1; camera(t, eyes.x, eyes.y, eyes.a); lastSeen = okT = t; mn = m0 = 0; for (Hyp h : hyp) { h.x = GolfMap.SX; h.y = GolfMap.SY; h.u = h.v = 0; h.t = t; h.done = 0; java.util.Arrays.fill(h.c, 0); h.c[0] = h.c[2] = 0.0005; h.c[7] = h.c[9] = 0.02; } dark++; if (bold && taps < 20 || now - lastTap > 0.25) decide(t, now); return; } eyes.bright = 1; }
        if (!g && t - okT > 0.045) { g = best != null && t - okT < 0.35 && eyes.around(hn > 0 ? hx[(hn - 1) % 8] : best.x, hn > 0 ? hy[(hn - 1) % 8] : best.y, 3.5) || eyes.anywhere() || t - okT > 0.25 && eyes.around(0, 0, -1); if (g) { found++; s = wide(0, 0, 9); } }
        if (!g) { blind++; missed++; if (blind == 3) odd = true; if (t - okT > (holeNear() ? 0.35 : 2.5)) { over(t); return; } if (t - okT < 0.12) { decide(t, now); line(t, false); } return; }
        blind = 0; okT = t; double sx = eyes.x, sy = eyes.y, sa = eyes.a; if (s) { eyes.ground(eyes.bu, eyes.bv, GolfMap.BALL); ball(t, eyes.gx, eyes.gy); } camera(t, sx, sy, sa); seenX = sx; seenY = sy; seenA = sa;
        double hd = best == null ? 9 : Math.hypot(best.x - GolfMap.HX, best.y - GolfMap.HY); if (hd < 0.75 && s && speed() < 3 || holeNear() && t - lastSeen > 0.3) { if (holeT < 0) { holeT = t; note(t, String.format(Locale.US, "IN THE HOLE after about %.2f s", t - clock)); } } else if (hd > 1.2) holeT = -1; if (holeT > 0) { if (t - holeT > 0.25) over(t); return; }
        decide(t, now); line(t, s);
    }
    /** The ball is not where it should be: looks for it in a large part of the picture. */
    private boolean wide(double px, double py, double gone) { if (!eyes.show(eyes.x - Math.sin(eyes.a) * (AHEAD + 1), eyes.y + Math.cos(eyes.a) * (AHEAD + 1), GolfMap.BALL) || !eyes.ball(eyes.u, eyes.v, 260)) return false; eyes.ground(eyes.bu, eyes.bv, GolfMap.BALL); return GolfMap.on(eyes.gx, eyes.gy) && Math.hypot(eyes.gx - px, eyes.gy - py) < 1.6 + 40 * Math.max(0, gone - 0.02); }
    private double seenX, seenY, seenA; int dark, found, missed; private double lastTap = -9, endT = -1; private boolean holeNear() { return best != null && Math.hypot(best.x - GolfMap.HX, best.y - GolfMap.HY) < 2.2; }
    private void over(double t) { if (phase == OVER) return; phase = OVER; endT = holeT > 0 ? holeT : t; note(t, String.format(Locale.US, "OVER: %s after %.2f s, %d falls, %d hits, %d lost, %d surprises, %d hangs, camera unknown in %d pictures, delay %.0f ms, push x%.2f, a hit every %.0f ms", holeT > 0 || holeNear() ? "hole" : "lost sight", time(), falls, hits, lost, surprises, hangs, missed, lagNow() * 1000, gainNow(), every * 1000)); }
    double time() { return clock < 0 ? 0 : (endT > 0 ? endT : lastSeen) - clock; } boolean inHole() { return phase == OVER && (holeT > 0 || holeNear()); }
    private void line(double t, boolean s) { if (rec.length() < 900000) rec.append(String.format(Locale.US, "%.4f cam %.3f %.3f %.4f %d %.2f %.2f ball %d %.3f %.3f est %.2f %.2f %.1f %.1f lag %.0f g %.2f%n", t - t0, seenX, seenY, seenA, eyes.seen, eyes.err, eyes.share, s ? 1 : 0, s ? eyes.gx : 0, s ? eyes.gy : 0, best.x, best.y, best.u, best.v, best.lag * 1000, best.gain)); }
    final StringBuilder rec = new StringBuilder();

    double ballX, ballY;
    /** Where the ball will be on the picture when the next tap begins. */
    void ballAt() { ballX = eyes.cx; ballY = eyes.cy; if (eyes.show(sx, sy, GolfMap.BALL)) { ballX = Math.max(10, Math.min(eyes.w - 10, eyes.u)); ballY = Math.max(eyes.top + 100, Math.min(eyes.h - 30, eyes.v)); } }
    boolean seenEnough() { return hits >= 12 && seenN > 40; } double learntLag() { return 0.5 * lag * (known ? 1 : 0) + lagNow() * (known ? 0.5 : 1); } double learntGain() { return known ? Math.sqrt(gain * gainNow()) : gainNow(); }

    void reset(double now) { log.setLength(0); rec.setLength(0); t0 = now; rec.append(String.format(Locale.US, "T0 %.4f%n", now)); foundT = lookT = holeT = endT = -1; checked = 0; firstWorked = false; okT = lastTap = -9; blind = dark = found = missed = 0; odd = false; eyes.bright = 1; eyes.lens(); phase = LOOK; best = null; late = hangs = cn = taps = hn = hits = falls = surprises = misses = seenN = 0; open = mn = m0 = lost = lostN = okN = 0; every = EVERY[level]; clock = -1; planT = -1; busy = -1; lastSeen = -9; futN = 0; java.util.Arrays.fill(pu, 0); java.util.Arrays.fill(pv, 0); for (Hyp h : hyp) { h.score = 0; h.on = false; } ideas(known, lag, gain); }
    double speed() { return best == null ? 0 : Math.hypot(best.u, best.v); } double lagNow() { return best == null ? lag : best.lag; } double gainNow() { return best == null ? gain : best.gain; } double bx() { return best == null ? 0 : best.x; } double by() { return best == null ? 0 : best.y; } double bu() { return best == null ? 0 : best.u; } double bv() { return best == null ? 0 : best.v; }
}
