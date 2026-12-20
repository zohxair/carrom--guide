package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Sword Balance: hold the sword tip and slide left/right to keep it upright; wind gusts push it every few seconds.
 *
 * What the recording showed (fitted on 5 s of play, r² 0.99): the sword is an inverted pendulum pivoting on its tip,
 *   θ'' = A·sinθ + B·x''·cosθ + wind,   A ≈ 3–4 /s², B ≈ −0.81 / blade length (px),
 * θ = lean from vertical (positive = hilt to the right), x = tip position. The tip follows the finger. A gust is a
 * steady push of ~0.5 rad/s² for a couple of seconds (the player had to hold an 8° lean into it).
 *
 * Each frame: find the blade (the light grey strip between hilt and tip) row by row, fit a line → θ and tip x.
 * Predict θ forward over the touch latency using the finger moves already sent, then pick the tip acceleration that
 * pulls θ to a target lean (PD), where the target lean is what's needed to cancel the wind (estimated online from
 * what the model can't explain) plus a slow pull of the tip back to the middle of the screen.
 * Units: capture pixels (half the screen), seconds, radians.
 */
public abstract class SwordBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean light(int c) { return (c >> 16 & 0xff) > 150 && (c >> 8 & 0xff) > 150 && (c & 0xff) > 150; }

    // model (A fixed from the recording, B from the blade length)
    float A = 3.3f, bladeLen = 0, Bk = 0.74f;
    float lat = 0.11f;                 // finger → tip latency (learned)
    float Bfit = 0;                    // B learned from play (0 = not yet)
    int idFits = 0; private int warnTick = 0;
    float wHat = 0;                    // wind / model error, rad/s²
    // gains
    static boolean WIND = true, ID = true, DBG = false;
    static int WN = 10; static float WTAU = 0.12f;
    static float K1 = 81.12f, K2 = 41.24f, K3 = 14.14f, K4 = 26.96f;

    // measurement
    boolean seen; float theta, tipX, tipY = -1; int rows;
    private float prevTh = 0, prevTip = -1; private int lostFrames = 99;
    // recent measurements
    private static final int HN = 26;
    private final double[] mT = new double[HN]; private final float[] mTh = new float[HN], mX = new float[HN];
    private int mn = 0;
    // command history (finger position in capture px, as planned)
    private static final int CN = 256;
    private final double[] cT = new double[CN]; private final float[] cU = new float[CN];
    private int cHead = 0, cCount = 0;
    float u = -1, v = 0;               // current planned tip position / velocity
    private double lastCmdT = 0;
    // latency fit
    private final double[] fT = new double[180]; private final float[] fX = new float[180], fTh = new float[180]; private int fn = 0, fitTick = 0;
    double startT = -1; float maxLean = 0;
    String state = "";
    final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() > 60000) log.delete(0, 20000); log.append(m).append('\n'); }
    private final float[] ry = new float[400], rx = new float[400];

    void reset() {
        seen = false; prevTip = -1; lostFrames = 99; mn = 0; cCount = 0; u = -1; v = 0; wHat = 0; fn = 0; startT = -1; maxLean = 0; fitTick = 0; arrowDir = 0; ref = -1;
    }

    // ---------- seeing ----------
    /** Finds the blade, sets theta / tipX. Returns false if no sword. */
    boolean see() {
        float ty = tipY > 0 ? tipY : 0.846f * h;
        int y0 = Math.max(0, (int) (ty - 0.30f * h)), y1 = (int) (ty - 0.025f * h);
        boolean track = prevTip >= 0 && lostFrames < 6;
        float tanP = (float) Math.tan(prevTh);
        int n = 0;
        int maxW = (int) (0.09f * w) + 4;
        for (int y = y0; y <= y1 && n < ry.length; y += 2) {
            int xa = 0, xb = w - 1;
            float pred = 0;
            if (track) { pred = prevTip + (ty - y) * tanP; xa = Math.max(0, (int) (pred - 0.10f * w)); xb = Math.min(w - 1, (int) (pred + 0.10f * w)); }
            // clusters of light pixels (gaps ≤ 5 px merged)
            int best = -1; float bestScore = Float.MAX_VALUE; int cs = -1, ce = -1;
            int x = xa;
            while (x <= xb) {
                if (!light(px(x, y))) { x++; continue; }
                int s = x, e = x, gap = 0;
                for (x = x + 1; x <= xb; x++) {
                    if (light(px(x, y))) { e = x; gap = 0; } else if (++gap > 5) break;
                }
                int wd = e - s + 1;
                if (wd >= 5 && wd <= maxW) {
                    float c = (s + e) * 0.5f;
                    float score = track ? Math.abs(c - pred) : -wd;
                    if (score < bestScore) { bestScore = score; best = 1; cs = s; ce = e; }
                }
            }
            if (best > 0) { ry[n] = ty - y; rx[n] = (cs + ce) * 0.5f; n++; }
        }
        rows = n;
        if (n < 25) { lostFrames++; seen = false; return false; }
        // least squares x = a + b·d (d = height above the tip), two passes with outlier rejection
        float a = 0, b = 0;
        boolean[] use = null;
        for (int pass = 0; pass < 2; pass++) {
            double sd = 0, sx = 0, sdd = 0, sdx = 0; int m = 0;
            for (int i = 0; i < n; i++) {
                if (pass == 1 && Math.abs(rx[i] - (a + b * ry[i])) > 5) continue;
                sd += ry[i]; sx += rx[i]; sdd += ry[i] * ry[i]; sdx += ry[i] * rx[i]; m++;
            }
            if (m < 20) { lostFrames++; seen = false; return false; }
            double den = m * sdd - sd * sd;
            if (den <= 0) { lostFrames++; seen = false; return false; }
            b = (float) ((m * sdx - sd * sx) / den); a = (float) ((sx - b * sd) / m);
        }
        float th = (float) Math.atan(b);
        if (Math.abs(th) > 1.2f) { lostFrames++; seen = false; return false; }
        theta = th; tipX = a;
        // blade length and tip height (only while near upright)
        if (Math.abs(th) < 0.12f) {
            float top = 0; for (int i = 0; i < n; i++) if (ry[i] > top && Math.abs(rx[i] - (a + b * ry[i])) < 6) top = ry[i];
            float len = (top + 0.025f * h + 2) / (float) Math.cos(th);
            if (len > 0.2f * h && len < 0.45f * h) bladeLen = bladeLen == 0 ? len : bladeLen + 0.05f * (len - bladeLen);
            // the tip point: lowest light pixel under the line
            int xi = Math.round(a), lo = -1;
            for (int y = y1; y < Math.min(h, (int) (ty + 0.05f * h)); y++) {
                boolean any = false;
                for (int dx = -4; dx <= 4 && !any; dx++) { int xx = xi + dx; if (xx >= 0 && xx < w && light(px(xx, y))) any = true; }
                if (any) lo = y;
                else if (lo > 0 && y - lo > 4) break;
            }
            if (lo > 0) tipY = tipY < 0 ? lo : tipY + 0.1f * (lo - tipY);
        }
        prevTh = th; prevTip = a; lostFrames = 0; seen = true;
        return true;
    }

    // ---------- command history ----------
    private void pushCmd(double t, float x) {
        cT[cHead] = t; cU[cHead] = x; cHead = (cHead + 1) % CN; if (cCount < CN) cCount++;
    }
    /** Planned finger position at time t (carrying on at the planned speed after the last command). */
    float uAt(double t) {
        if (cCount == 0) return u;
        int newest = (cHead - 1 + CN) % CN;
        if (t >= cT[newest]) return cU[newest] + v * (float) Math.min(0.1, t - cT[newest]);   // still moving at the planned speed
        for (int k = 1; k < cCount; k++) {
            int i = (cHead - 1 - k + CN) % CN, j = (i + 1) % CN;
            if (cT[i] <= t) {
                double f = (t - cT[i]) / Math.max(1e-6, cT[j] - cT[i]);
                return (float) (cU[i] + f * (cU[j] - cU[i]));
            }
        }
        return cU[(cHead - cCount + CN) % CN];
    }
    private float accAt(double t) {
        double e = 0.025;
        return (float) ((uAt(t + e) - 2 * uAt(t) + uAt(t - e)) / (e * e));
    }

    /** Call once the finger is put down at x (capture px). */
    void startHold(double t, float x) {
        u = x; v = 0; cCount = 0; pushCmd(t - 1, x); pushCmd(t, x); lastCmdT = t; startT = t; wHat = 0;
    }

    private void fitLatency() {
        float bestRes = Float.MAX_VALUE, bestD = lat;
        double vx = 0, mx = 0;
        for (int i = 0; i < fn; i++) mx += fX[i];
        mx /= Math.max(1, fn);
        for (int i = 0; i < fn; i++) vx += (fX[i] - mx) * (fX[i] - mx);
        if (fn < 60 || vx / fn < 60) return;            // the tip has not moved enough to tell
        for (int k = 0; k <= 18; k++) {
            double d = 0.02 + 0.015 * k;
            double s = 0, ss = 0; int m = 0;
            for (int i = 0; i < fn; i++) {
                float r = fX[i] - uAt(fT[i] - d);
                s += r; ss += r * r; m++;
            }
            double res = ss / m - (s / m) * (s / m);
            if (res < bestRes) { bestRes = (float) res; bestD = (float) d; }
        }
        lat += (idFits < 3 ? 0.6f : 0.3f) * (bestD - lat);
    }

    // ---------- control ----------
    /** One frame at time t (frame time) / now (wall time). Returns the finger x to move to (capture px), or -1. */
    float onFrame(double t, double now) {
        if ((++warnTick % 3) == 0) readWarning(t);
        if (!see()) { state = "no sword"; return -1; }
        // measurement buffer
        if (mn == HN) { System.arraycopy(mT, 1, mT, 0, HN - 1); System.arraycopy(mTh, 1, mTh, 0, HN - 1); System.arraycopy(mX, 1, mX, 0, HN - 1); mn--; }
        mT[mn] = t; mTh[mn] = theta; mX[mn] = tipX; mn++;
        if (u < 0) { state = String.format(Locale.US, "sword θ %.1f°", Math.toDegrees(theta)); return -1; }

        if (fn == fT.length) { System.arraycopy(fT, 1, fT, 0, fn - 1); System.arraycopy(fX, 1, fX, 0, fn - 1); System.arraycopy(fTh, 1, fTh, 0, fn - 1); fn--; }
        fT[fn] = t; fX[fn] = tipX; fTh[fn] = theta; fn++;
        if (++fitTick % 30 == 0) fitLatency();
        if (ID && fitTick % 15 == 7) identify();

        float B0 = -Bk / Math.max(0.2f * h, bladeLen > 0 ? bladeLen : 0.33f * h);
        float B = Bfit != 0 ? Bfit : B0;
        // θ, θ', θ'' at t: quadratic fit over the last ~6 frames
        int k0 = Math.max(0, mn - 7);
        float th = theta, thd = 0, thdd = 0; boolean fitOk = false;
        if (mn - k0 >= 4) {
            double t0 = mT[mn - 1];
            double s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0, y0 = 0, y1 = 0, y2 = 0;
            for (int i = k0; i < mn; i++) {
                double dt = mT[i] - t0, y = mTh[i];
                s0 += 1; s1 += dt; s2 += dt * dt; s3 += dt * dt * dt; s4 += dt * dt * dt * dt;
                y0 += y; y1 += y * dt; y2 += y * dt * dt;
            }
            double[] c = solve3(s0, s1, s2, s1, s2, s3, s2, s3, s4, y0, y1, y2);
            if (c != null && mT[mn - 1] - mT[k0] < 0.2) { th = (float) c[0]; thd = (float) c[1]; thdd = (float) (2 * c[2]); fitOk = true; }
        }
        // wind: fit the last ~0.4 s with the model (see windFit), smoothed
        if (WIND && t - startT > 0.3) {
            float wr = windFit(B);
            if (!Float.isNaN(wr)) {
                float dtf = (float) Math.min(0.05, t - mT[Math.max(0, mn - 2)]);
                wHat += (wr - wHat) * Math.min(1f, dtf / WTAU);
                wHat = Math.max(-4f, Math.min(4f, wHat));
            }
        }
        // predict forward to when a move sent now takes effect
        double H = Math.max(0, now - t) + lat;
        float pth = th, pthd = thd;
        float steps = Math.max(1, Math.round(H / 0.005));
        double hs = H / steps;
        for (int i = 0; i < steps; i++) {
            double s = t + i * hs;
            float acc = accAt(s - lat);
            float thdd2 = A * (float) Math.sin(pth) + B * acc * (float) Math.cos(pth) + wHat;
            pthd += thdd2 * hs; pth += pthd * hs;
        }
        // where the tip will be then
        float xNow = tipX, xp = xNow + (u - uAt(t - lat));
        float vp = v;
        // LQR on the normalised pendulum (x' = |B|·x makes it θ'' = Aθ − x''' + wind); gains from Q = diag(1000,10,200,60), R = 1.
        // θ is measured from the lean that cancels the wind (−wind/A), so a steady gust is held without drifting.
        float nb = -B;
        float thE = pth + wHat / A;
        float xr = nb * (xp - xRef(t)), vr = nb * vp;
        float ar = K1 * thE + K2 * pthd + K3 * xr + K4 * vr;
        float xdd = ar / nb;
        xdd = Math.max(-9000f, Math.min(9000f, xdd));
        // integrate the plan up to now
        double dt = Math.max(0.004, Math.min(0.05, now - lastCmdT));
        lastCmdT = now;
        u += v * dt + 0.5f * xdd * dt * dt; v += xdd * dt;
        v = Math.max(-2500f, Math.min(2500f, v));
        float lo = 0.01f * w, hi = 0.99f * w;
        if (u < lo) { u = lo; if (v < 0) v = 0; }
        if (u > hi) { u = hi; if (v > 0) v = 0; }
        pushCmd(now, u);
        maxLean = Math.max(maxLean, Math.abs(theta));
        state = String.format(Locale.US, "θ %+.1f° wind %+.2f%s lat %.0fms A %.1f B %.2f", Math.toDegrees(theta), wHat,
                arrowDir < 0 ? " <<" : arrowDir > 0 ? " >>" : "", lat * 1000, A, B / B0);
        return u;
    }

    /**
     * Wind from the last frames. With φ = θ − B·x the model is φ'' = A·φ + A·B·x + wind, so the tip enters as its
     * position (clean) instead of its acceleration (noisy). Over the window, φ = φ0·cosh + φ0'·sinh/ω +
     * wind·(cosh−1)/A + A·B·∫sinh(ω(τ−s))/ω·x(s)ds; least squares on (φ0, φ0', wind).
     */
    private final double[] wc = new double[HN], ws = new double[HN], wg = new double[HN], wy = new double[HN];
    float windFit(float B) {
        int n = Math.min(mn, WN), o = mn - n; if (n < 10) return Float.NaN;
        double t0 = mT[o];
        if (mT[o + n - 1] - t0 > 0.6) return Float.NaN;          // a gap in the frames
        double om = Math.sqrt(A);
        for (int i = 0; i < n; i++) {
            double ti = mT[o + i] - t0;
            double conv = 0;
            for (int j = 1; j <= i; j++) {
                double a0 = Math.sinh(om * (ti - (mT[o + j - 1] - t0))) / om * mX[o + j - 1];
                double a1 = Math.sinh(om * (ti - (mT[o + j] - t0))) / om * mX[o + j];
                conv += 0.5 * (a0 + a1) * (mT[o + j] - mT[o + j - 1]);
            }
            double phi = mTh[o + i] - B * mX[o + i];
            wy[i] = phi - A * B * conv;
            wc[i] = Math.cosh(om * ti); ws[i] = Math.sinh(om * ti) / om; wg[i] = (wc[i] - 1) / A;
        }
        double s00 = 0, s01 = 0, s02 = 0, s11 = 0, s12 = 0, s22 = 0, r0 = 0, r1 = 0, r2 = 0;
        for (int i = 0; i < n; i++) {
            s00 += wc[i] * wc[i]; s01 += wc[i] * ws[i]; s02 += wc[i] * wg[i];
            s11 += ws[i] * ws[i]; s12 += ws[i] * wg[i]; s22 += wg[i] * wg[i];
            r0 += wc[i] * wy[i]; r1 += ws[i] * wy[i]; r2 += wg[i] * wy[i];
        }
        double[] c = solve3(s00, s01, s02, s01, s11, s12, s02, s12, s22, r0, r1, r2);
        if (c == null || Double.isNaN(c[2])) return Float.NaN;
        return (float) Math.max(-6, Math.min(6, c[2]));
    }

    /**
     * Learns A and B from the last second: for each A on a grid, least squares of
     * θ = φ0·cosh + φ0'·sinh/ω + wind·(cosh−1)/A + B·(x + A·∫sinh(ω(τ−s))/ω·x(s)ds); the A with the smallest error wins.
     */
    private void identify() {
        int n = Math.min(fn, 60), o = fn - n;
        if (n < 40 || fT[fn - 1] - fT[o] > 1.4) return;
        double mx = 0, vx = 0; for (int i = o; i < fn; i++) mx += fX[i]; mx /= n;
        for (int i = o; i < fn; i++) vx += (fX[i] - mx) * (fX[i] - mx);
        if (vx / n < 25) return;                          // the tip barely moved: B can't be told apart
        double bestE = Double.MAX_VALUE, bestA = A, bestB = 0;
        double[] bc = new double[n], bs = new double[n], bg = new double[n], bx = new double[n];
        double t0 = fT[o];
        for (int ga = 0; ga <= 8; ga++) {
            double Ag = 2.5 + 0.25 * ga, om = Math.sqrt(Ag);
            for (int i = 0; i < n; i++) {
                double ti = fT[o + i] - t0, conv = 0;
                for (int j = 1; j <= i; j++) {
                    double a0 = Math.sinh(om * (ti - (fT[o + j - 1] - t0))) / om * fX[o + j - 1];
                    double a1 = Math.sinh(om * (ti - (fT[o + j] - t0))) / om * fX[o + j];
                    conv += 0.5 * (a0 + a1) * (fT[o + j] - fT[o + j - 1]);
                }
                bc[i] = Math.cosh(om * ti); bs[i] = Math.sinh(om * ti) / om; bg[i] = (bc[i] - 1) / Ag; bx[i] = fX[o + i] + Ag * conv;
            }
            double[][] M = new double[4][5];
            for (int i = 0; i < n; i++) {
                double[] r = {bc[i], bs[i], bg[i], bx[i]};
                for (int p = 0; p < 4; p++) { for (int q = 0; q < 4; q++) M[p][q] += r[p] * r[q]; M[p][4] += r[p] * fTh[o + i]; }
            }
            double[] c = solveN(M);
            if (c == null) continue;
            double e = 0;
            for (int i = 0; i < n; i++) { double r = fTh[o + i] - (c[0] * bc[i] + c[1] * bs[i] + c[2] * bg[i] + c[3] * bx[i]); e += r * r; }
            if (e < bestE) { bestE = e; bestA = Ag; bestB = c[3]; }
        }
        double rms = Math.sqrt(bestE / n);
        float B0 = -Bk / Math.max(0.2f * h, bladeLen > 0 ? bladeLen : 0.33f * h);
        if (rms > 0.004 || bestB >= 0 || bestB < 1.8 * B0 || bestB > 0.55 * B0) return;
        float k = idFits < 4 ? 0.4f : 0.15f;
        Bfit = Bfit == 0 ? (float) bestB : Bfit + k * ((float) bestB - Bfit);
        A += 0.25f * k * ((float) bestA - A);
        idFits++;
    }

    // ---------- wind warning ("Wind in 3 <<") ----------
    int arrowDir = 0; boolean warn = false; private double warnEnd = -9; private int lastArrow = 0;
    int mapSign = 1, votes = 0; private boolean voted = true;
    private float ref = -1; private double refT = 0;
    private final int[] colMin = new int[64], colMax = new int[64];

    /** Reads the warning line: is it showing, and which way do the arrows point (−1 = "<<", +1 = ">>"). */
    void readWarning(double t) {
        int y0 = (int) (0.33f * h), y1 = (int) (0.45f * h);
        int white = 0, xa = w, xb = -1;
        int wy0 = h, wy1 = -1;
        for (int y = y0; y < y1; y += 1) {
            for (int x = 0; x < w; x += 1) {
                int c = px(x, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
                int mn = Math.min(r, Math.min(g, b)), mxv = Math.max(r, Math.max(g, b));
                if (mn > 225) { white++; if (y < wy0) wy0 = y; if (y > wy1) wy1 = y; }
            }
        }
        boolean on = white >= 60 && wy1 - wy0 < 0.06f * h;
        int dir = 0;
        if (on) {
            // light pixels per column along the text rows; groups split by 8-px gaps; the arrows = the right-most
            // group that is solid (not a star) and narrow (not the words)
            int[] cnt = new int[w];
            for (int y = Math.max(0, wy0 - 4); y <= Math.min(h - 1, wy1 + 4); y++) for (int x = 0; x < w; x++) {
                int c = px(x, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
                int mn = Math.min(r, Math.min(g, b)), mxv = Math.max(r, Math.max(g, b));
                if (mn > 120 && mxv - mn < 40) cnt[x]++;
            }
            int sCol = -1, e = -1;
            for (int x = w - 1; x >= 0; ) {
                if (cnt[x] == 0) { x--; continue; }
                int ge = x, gs = x, tot = 0, gap = 0;
                for (; x >= 0; x--) { if (cnt[x] > 0) { gs = x; tot += cnt[x]; gap = 0; } else if (++gap >= 8) break; }
                if (tot >= 0.15f * w && ge - gs >= 0.022f * w) { if (ge - gs < 0.15f * w) { sCol = gs; e = ge; } break; }
            }
            for (int x = 0; e < 0 && x < w; ) {                 // arrows before the words?
                if (cnt[x] == 0) { x++; continue; }
                int gs = x, ge = x, tot = 0, gap = 0;
                for (; x < w; x++) { if (cnt[x] > 0) { ge = x; tot += cnt[x]; gap = 0; } else if (++gap >= 8) break; }
                if (tot >= 0.15f * w && ge - gs >= 0.022f * w) { if (ge - gs < 0.15f * w) { sCol = gs; e = ge; } break; }
            }
            if (e > 0) {
                // where along the rows is the point of the chevrons
                double mid = 0, out = 0; int nm = 0, no = 0;
                int ya = h, yb = -1;
                for (int y = Math.max(0, wy0 - 4); y <= Math.min(h - 1, wy1 + 4); y++) for (int xx = sCol; xx <= e; xx++) {
                    int c = px(xx, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
                    int mn = Math.min(r, Math.min(g, b)), mxv = Math.max(r, Math.max(g, b));
                    if (mn > 120 && mxv - mn < 40) { if (y < ya) ya = y; if (y > yb) yb = y; }
                }
                if (yb - ya >= 6) {
                    float third = (yb - ya + 1) / 3f;
                    for (int y = ya; y <= yb; y++) for (int xx = sCol; xx <= e; xx++) {
                        int c = px(xx, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
                        int mn = Math.min(r, Math.min(g, b)), mxv = Math.max(r, Math.max(g, b));
                        if (!(mn > 120 && mxv - mn < 40)) continue;
                        if (y >= ya + third && y <= yb - third) { mid += xx; nm++; } else { out += xx; no++; }
                    }
                    if (nm > 3 && no > 3) { double d = mid / nm - out / no; if (Math.abs(d) > 0.8) dir = d < 0 ? -1 : 1; }
                }
            }
        }
        warn = on;
        if (on && dir != 0) { arrowDir = dir; lastArrow = dir; warnEnd = t; voted = false; }
        else if (!on && arrowDir != 0 && t - warnEnd > 0.3) arrowDir = 0;
        // learn which way the arrows mean: the first clear wind after a warning votes
        if (!voted && t - warnEnd < 2.5 && Math.abs(wHat) > 0.25 && !on) {
            votes += (wHat > 0 ? 1 : -1) * lastArrow; mapSign = votes >= 0 ? 1 : -1; voted = true;
        }
    }

    /** Where to keep the tip: off to the side the coming (or current) wind will throw it away from. */
    float xRef(double t) {
        float c = 0.5f * w, target = c;
        if (arrowDir != 0 && votes != 0) target = c - 0.14f * w * arrowDir * mapSign;   // only once a wind has shown what the arrows mean
        else if (Math.abs(wHat) > 0.15f) target = c + 0.14f * w * Math.signum(wHat) * Math.min(1f, Math.abs(wHat) / 0.4f);
        if (ref < 0) { ref = c; refT = t; }
        float step = (float) (0.35f * w * Math.max(0, Math.min(0.1, t - refT)));
        refT = t;
        ref += Math.max(-step, Math.min(step, target - ref));
        return ref;
    }

    static double[] solveN(double[][] M) {
        int n = M.length;
        for (int c = 0; c < n; c++) {
            int p = c; for (int r = c + 1; r < n; r++) if (Math.abs(M[r][c]) > Math.abs(M[p][c])) p = r;
            if (Math.abs(M[p][c]) < 1e-15) return null;
            double[] tmp = M[c]; M[c] = M[p]; M[p] = tmp;
            for (int r = 0; r < n; r++) if (r != c) { double f = M[r][c] / M[c][c]; for (int k = c; k <= n; k++) M[r][k] -= f * M[c][k]; }
        }
        double[] x = new double[n]; for (int i = 0; i < n; i++) x[i] = M[i][n] / M[i][i];
        return x;
    }

    static double[] solve3(double a, double b, double c, double d, double e, double f, double g, double hh, double i,
                           double r0, double r1, double r2) {
        double det = a * (e * i - f * hh) - b * (d * i - f * g) + c * (d * hh - e * g);
        if (Math.abs(det) < 1e-18) return null;
        double x0 = (r0 * (e * i - f * hh) - b * (r1 * i - f * r2) + c * (r1 * hh - e * r2)) / det;
        double x1 = (a * (r1 * i - f * r2) - r0 * (d * i - f * g) + c * (d * r2 - r1 * g)) / det;
        double x2 = (a * (e * r2 - r1 * hh) - b * (d * r2 - r1 * g) + r0 * (d * hh - e * g)) / det;
        return new double[]{x0, x1, x2};
    }
}
