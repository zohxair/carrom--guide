package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * ZigZag, v2. The ball rolls along one of two fixed screen directions (R = up-right, L = up-left); the path always
 * turns at the end of the straight bit it's on, and that end is the far edge of the corner tile. The corner tile is
 * as long (along the way it rolls) as the path is wide - a constant of the game, measured from the path's side
 * edges. So: turn when the distance to the edge ahead is half that.
 *
 * Every frame: find the ball, measure how far the top face goes in each direction, fit the speed, predict the
 * exact moment the ball reaches the corner's centre and send the tap timed to the millisecond (the gesture
 * starts after a delay, so it isn't stuck to frame times). After each turn it checks how far off-centre the
 * ball ended up on the new piece and corrects its timing - so it tunes itself as the game speeds up.
 * Units: capture pixels (half the screen), seconds.
 */
public abstract class ZigBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean isTop(int c) { return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) > 170 && (c & 0xff) < 170; }
    static boolean isBall(int c) { return (c >> 16 & 0xff) < 50 && (c >> 8 & 0xff) < 50 && (c & 0xff) < 60; }

    // screen directions of the two ways it rolls (measured from the recording, refined while playing)
    float rx = 0.906f, ry = -0.423f, lx = -0.755f, ly = -0.656f;
    // corner length along each direction = path width along it (capture px); learned from the side edges
    float wR = 59, wL = 53;
    private final float[] wHr = new float[31], wHl = new float[31];
    private int wNr = 0, wNl = 0, wPr = 0, wPl = 0;

    float lat = 0.075f;          // tap sent -> game turns (s)
    float bias = 0;              // learned correction (s): + = tap later
    float speedT = 0;            // rolling speed in path-widths per second (same for both directions)
    int dir = 0;                 // +1 rolling R, -1 rolling L, 0 not rolling yet
    float bx, by;
    int aR, aL, bR, bL;          // top face extent from the ball: ahead R, ahead L, back R (-R), back L (-L)
    boolean ball;

    // speed: ahead-probe history within one straight piece
    private final double[] hT = new double[8]; private final float[] hA = new float[8];
    private int hn = 0, hSeg = -1;
    // direction check: both ahead probes over the last frames
    private final double[] sT = new double[6]; private final float[] sR = new float[6], sL = new float[6];
    private int sn = 0;
    // turns we've asked for and not yet seen happen (frame clock)
    private final double[] pend = new double[8]; private int np = 0;
    private double lastTurnAt = -9; private int lastOldDir = 0; private float lastOldSpeed = 0; private boolean checkPending = false;
    private double lastFt = 0;
    static boolean DEBUG = false;
    int turns = 0, fixes = 0, lost = 0, segs = 0;
    float lastErrPx = 0;
    String state = "";

    // ---------- seeing ----------
    private boolean topOrBall(int c) { return isTop(c) || isBall(c); }

    /** Distance along (dx,dy) from (x0,y0) to the edge of the path's top face (the ball counts as path). */
    static final int OFF = 9999;
    private int probe(float x0, float y0, float dx, float dy) {
        int max = (int) (w * 0.6f), miss = 0;
        for (int k = 1; k < max; k++) {
            int x = Math.round(x0 + dx * k), y = Math.round(y0 + dy * k);
            if (x < 2 || y < 0 || x >= w - 2 || y >= h) return OFF;     // runs off the screen: the end isn't in view
            if (!topOrBall(px(x, y))) { if (++miss >= 3) return k - 2; }
            else miss = 0;
        }
        return max;
    }

    private boolean findBall() {
        long sx = 0, sy = 0; int n = 0;
        int y0 = (int) (h * 0.30f), y1 = (int) (h * 0.88f);
        for (int y = y0; y < y1; y += 2)
            for (int x = 4; x < w - 4; x += 2)
                if (isBall(px(x, y))) { sx += x; sy += y; n++; }
        float exp = 3.14f * (w * 0.024f) * (w * 0.024f) / 4f;      // ball of radius ~13 px at 540 wide, every 2nd px
        if (n < exp * 0.35f || n > exp * 3f) return false;
        bx = (float) sx / n; by = (float) sy / n;
        return true;
    }

    private static float median(float[] a, int n) { float[] c = Arrays.copyOf(a, n); Arrays.sort(c); return c[n / 2]; }

    private float slope(double[] t, float[] v, int n) {
        double mt = 0, mv = 0;
        for (int i = 0; i < n; i++) { mt += t[i]; mv += v[i]; }
        mt /= n; mv /= n;
        double num = 0, den = 0;
        for (int i = 0; i < n; i++) { num += (t[i] - mt) * (v[i] - mv); den += (t[i] - mt) * (t[i] - mt); }
        return den > 0 ? (float) (num / den) : 0;
    }

    float widthAlong(int d) { return d > 0 ? wR : wL; }
    float dx(int d) { return d > 0 ? rx : lx; }
    float dy(int d) { return d > 0 ? ry : ly; }

    /** Direction the ball is rolling at time t, given the turns we've sent. */
    int dirAt(double t) {
        int d = dir;
        for (int i = 0; i < np; i++) if (pend[i] > t) d = -d;
        return d;
    }
    int turnsBefore(double t) { int k = 0; for (int i = 0; i < np; i++) if (pend[i] <= t) k++; return k; }

    final double[] out = new double[6];
    int nOut;

    /**
     * One frame. ft = when the frame was on screen, now = current time (same clock, seconds).
     * Fills out[0..nOut) with tap delays (s, >= 0) to send now.
     */
    int onFrame(double ft, double now) {
        nOut = 0;
        if (!findBall()) { ball = false; state = "Looking for the ball…"; return 0; }
        ball = true;
        if (ft <= lastFt) return 0;
        lastFt = ft;
        int st = Math.round(w * 0.037f);                          // probes from the ball start past its edge
        aR = probe(bx + rx * st, by + ry * st, rx, ry); aL = probe(bx + lx * st, by + ly * st, lx, ly);
        bR = probe(bx - rx * st, by - ry * st, -rx, -ry); bL = probe(bx - lx * st, by - ly * st, -lx, -ly);
        if (aR != OFF) aR += st; if (aL != OFF) aL += st; if (bR != OFF) bR += st; if (bL != OFF) bL += st;
        // forget turns long done
        int k0 = 0;
        for (int i = 0; i < np; i++) if (pend[i] > ft - 0.4) pend[k0++] = pend[i]; else segs++;
        // (dir is the direction after every turn we sent; turns still ahead flip it back)
        np = k0;
        int d0 = dir == 0 ? 0 : dirAt(ft);
        boolean settled = turnsBefore(ft) == 0 || ft > lastTurnAt + 0.07;

        // side widths -> corner lengths (only mid-piece, both sides closed)
        if (d0 != 0 && settled) { if (d0 > 0) addW(false, aL + bL); else addW(true, aR + bR); }

        // after a turn: how far off the new piece's centre line did the ball end up? (along the old direction)
        if (checkPending && ft > lastTurnAt + 0.06 && ft < lastTurnAt + 0.5 && d0 == -lastOldDir) {
            int sideOld = lastOldDir > 0 ? aR : aL, backOld = lastOldDir > 0 ? bR : bL;
            float wOld = widthAlong(lastOldDir);
            if (Math.abs(sideOld + backOld - wOld) < 0.12f * wOld + 3) {
                float e = (backOld - sideOld) / 2f;                         // > 0: it turned late
                lastErrPx = e;
                if (lastOldSpeed > 0) {
                    float et = e / lastOldSpeed;
                    bias -= 0.3f * Math.max(-0.03f, Math.min(0.03f, et));
                    bias = Math.max(-0.07f, Math.min(0.07f, bias));
                    fixes++;
                }
                checkPending = false;
            }
        } else if (checkPending && ft >= lastTurnAt + 0.5) checkPending = false;

        // which way is it really rolling? (start of the game, or a tap the game missed)
        if (sn == sT.length && aR != OFF && aL != OFF) { System.arraycopy(sT, 1, sT, 0, sn - 1); System.arraycopy(sR, 1, sR, 0, sn - 1); System.arraycopy(sL, 1, sL, 0, sn - 1); sn--; }
        if (aR == OFF || aL == OFF) sn = 0; else { sT[sn] = ft; sR[sn] = aR; sL[sn] = aL; sn++; }
        if (settled && sn >= 4 && (np == 0 || ft > lastTurnAt + 0.12)) {
            float vR = slope(sT, sR, sn), vL = slope(sT, sL, sn);
            float thr = Math.max(25, 0.35f * speedT * Math.min(wR, wL));
            int seen = 0;
            if (vR < -thr && vR < vL - thr) seen = 1; else if (vL < -thr && vL < vR - thr) seen = -1;
            if (seen != 0 && seen != d0) {
                if (dir != 0) { lost++; log(String.format(Locale.US, "%.2f it rolls %s, I thought %s: following it", ft, seen > 0 ? "R" : "L", d0 > 0 ? "R" : "L")); }
                dir = seen; np = 0; d0 = seen; hn = 0;
            }
        }
        if (d0 == 0) { state = "Waiting for the ball to roll"; return 0; }

        // speed (path-widths per second), from the ahead probe within this piece
        int seg = turnsBefore(ft) + segs;
        int ahead = d0 > 0 ? aR : aL;
        float W = widthAlong(d0);
        if (settled && ahead != OFF) {
            if (seg != hSeg || (hn > 0 && ahead > hA[hn - 1] + 12)) { hn = 0; hSeg = seg; }
            if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hA, 1, hA, 0, hn - 1); hn--; }
            hT[hn] = ft; hA[hn] = ahead; hn++;
            if (hn >= 3) {
                float v = -slope(hT, hA, hn) / W;
                if (v > 0.3f && v < 40) speedT = speedT == 0 ? v : speedT + 0.3f * (v - speedT);
            }
        }
        if (speedT <= 0) { state = "Measuring speed…"; return 0; }

        // plan the next corners from this frame: each corner's centre, and when the ball gets there
        float x = bx, y = by; double t = ft; int d = d0; float a = ahead;
        for (int k = 0; k < 6 && a != OFF; k++) {
            float Wd = widthAlong(d), v = speedT * Wd;
            float dist = a - Wd / 2f;
            double tc = t + dist / v;
            if (tc > now + 0.4) break;
            boolean handled = false;
            for (int i = 0; i < np; i++) if (Math.abs(pend[i] - tc) < 0.45 * Wd / v + 0.012) { handled = true; tc = pend[i]; }
            if (!handled) {
                double send = tc - lat + bias, delay = send - now;
                if (delay <= 0.03 && nOut < out.length && np < pend.length) {
                    if (delay < 0) delay = 0;
                    double turnAt = now + delay + lat - bias;
                    out[nOut++] = delay;
                    pend[np++] = turnAt; dir = -dir; turns++;
                    lastTurnAt = turnAt; lastOldDir = d; lastOldSpeed = v; checkPending = true;
                    if (DEBUG) log(String.format(Locale.US, "send k%d ft %.3f now %.3f a %.0f dist %.1f v %.2f delay %.3f turnAt %.3f", k, ft, now, a, dist, speedT, delay, turnAt));
                    tc = turnAt;
                } else if (delay > 0.03) break;                   // later frames will time it better
            }
            // move to that corner's centre and look along the new direction
            x += dx(d) * dist; y += dy(d) * dist; t = tc;
            d = -d;
            a = probe(x, y, dx(d), dy(d));
            if (a <= 2 || a == OFF) break;
        }
        state = String.format(Locale.US, "Rolling %s · ahead %d · %.1f/s · bias %+d ms", d0 > 0 ? "R" : "L", ahead, speedT, Math.round(bias * 1000));
        return nOut;
    }

    private void addW(boolean alongR, int v) {
        float cur = alongR ? wR : wL;
        if (v < cur * 0.88f || v > cur * 1.12f) return;           // an open side (corner) or a misread
        if (alongR) { wHr[wPr] = v; wPr = (wPr + 1) % wHr.length; wNr = Math.min(wNr + 1, wHr.length); if (wNr >= 9) wR = Math.max(0.1f * w * 0.95f, Math.min(0.1f * w * 1.25f, median(wHr, wNr))); }
        else { wHl[wPl] = v; wPl = (wPl + 1) % wHl.length; wNl = Math.min(wNl + 1, wHl.length); if (wNl >= 9) wL = Math.max(0.1f * w * 0.85f, Math.min(0.1f * w * 1.15f, median(wHl, wNl))); }
    }

    void reset() {
        dir = 0; hn = 0; sn = 0; np = 0; checkPending = false; speedT = 0; turns = 0; segs = 0; lastFt = 0; lastTurnAt = -9; hSeg = -1;
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(s).append('\n'); }
}
