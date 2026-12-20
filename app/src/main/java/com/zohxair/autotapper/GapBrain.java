package com.zohxair.autotapper;

import java.util.Locale;

/**
 * The ball-through-the-gaps game: the ball rolls left/right at a steady speed (a tap turns it round) while pairs
 * of ledges - pink from the left wall, blue from the right - scroll up past it. It has to be inside the gap when
 * each pair goes by.
 *
 * From the recording: ledges move up ~290 px/s, the ball sideways ~200 px/s, ledges are ~22 px thick, the ball
 * stays at one height. Every frame: find the ball, its direction and every ledge pair below it, then solve the
 * best turn plan over the next ~1.5 s (dynamic programming over where the ball is and which way it rolls) and
 * tap now only if the best plan turns now. Walls are treated as deadly too (it turns before them).
 * Units: capture pixels (half the screen), seconds.
 */
public abstract class GapBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean pink(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 110 && r > g + 55 && b > g + 30; }   // magenta, dark at the wall, bright at the tip
    static boolean blue(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return b > 130 && b > r + 55 && g > r + 25; }
    static boolean pinkish(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r - g >= 12 && b - g >= 35; }
    static boolean blueish(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return (g - r >= 25 && b > 90) || b - r >= 70; }
    static boolean light(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return Math.min(r, Math.min(g, b)) > 150 && Math.max(r, Math.max(g, b)) > 220; }

    float lat = 0.07f, vx = 200, vs = 290, r = 17;
    float wallL, wallR;
    boolean seen; float bx, by; int dir = 0;
    static final int MAXL = 12;
    final float[] lTop = new float[MAXL], lBot = new float[MAXL], gapL = new float[MAXL], gapR = new float[MAXL];
    int nl = 0;
    private final double[] hT = new double[8]; private final float[] hX = new float[8]; private int hn = 0;
    private float prevTop = -1; private double prevT = 0;
    private double tapAt = -9; private boolean tapPending = false;
    int taps = 0; float lastMargin;
    String state = "";

    void reset() { hn = 0; tapAt = -9; taps = 0; dir = 0; prevTop = -1; }

    private void see() {
        if (wallL == 0) { wallL = 0.052f * w; wallR = 0.948f * w; }
        // ball: the light blob in its band
        int y0 = (int) (h * 0.52f), y1 = (int) (h * 0.75f), x0 = (int) (wallL + 8), x1 = (int) (wallR - 8);
        long sx = 0, sy = 0; int n = 0;
        for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) if (light(px(x, y))) { sx += x; sy += y; n++; }
        seen = n > 30;
        if (seen) { bx = (float) sx / n; by = (float) sy / n; r = Math.max(10, Math.min(28, r + 0.05f * ((float) Math.sqrt(n * 4 / Math.PI) - r))); }
        // ledge pairs: rows with a pink run from the left wall or a blue run from the right wall
        nl = 0; int bandS = -1; float gl = 0, gr = 0;
        for (int y = (int) (h * 0.30f); y < h * 0.985f; y += 2) {
            int pe = -1, bs = -1;
            // a ledge starts at its wall: the run has to begin right next to it
            // (ledges fade towards their wall, so follow the faint part out from the wall to the bright tip)
            int miss = 0;
            for (int x = (int) wallL + 5; x < w * 0.85f; x += 2) {
                int c = px(x, y);
                if (pinkish(c)) { miss = 0; if (pink(c)) pe = x; } else if (++miss > 3) break;
            }
            if (pe >= 0 && pe - wallL < 14) pe = -1;
            miss = 0;
            for (int x = (int) wallR - 5; x > w * 0.15f; x -= 2) {
                int c = px(x, y);
                if (blueish(c)) { miss = 0; if (blue(c)) bs = x; } else if (++miss > 3) break;
            }
            if (bs >= 0 && wallR - bs < 14) bs = -1;
            boolean on = pe >= 0 || bs >= 0;
            if (on) {
                float l = pe >= 0 ? pe : wallL, rr = bs >= 0 ? bs : wallR;
                if (bandS < 0) { bandS = y; gl = l; gr = rr; } else { gl = Math.max(gl, l); gr = Math.min(gr, rr); }
            }
            if ((!on || y >= h * 0.985f - 2) && bandS >= 0) {
                if (y - bandS >= 8 && nl < MAXL) { lTop[nl] = bandS; lBot[nl] = y; gapL[nl] = gl; gapR[nl] = gr; nl++; }
                bandS = -1;
            }
        }
    }

    /** One frame (seconds). Returns true to tap now. */
    boolean onFrame(double ft, double now) {
        see();
        if (!seen) { state = "Looking for the ball…"; return false; }
        if (hn > 0 && ft <= hT[hn - 1]) return false;
        if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hX, 1, hX, 0, hn - 1); hn--; }
        hT[hn] = ft; hX[hn] = bx; hn++;
        // scroll speed: the top of the first ledge below the ball, frame to frame
        float top = -1; for (int i = 0; i < nl; i++) if (lTop[i] > by - 10) { top = lTop[i]; break; }
        if (top > 0 && prevTop > 0 && ft - prevT < 0.1) {
            float v = (float) ((prevTop - top) / (ft - prevT));
            if (v > 60 && v < 3000) vs += 0.1f * (v - vs);
        }
        prevTop = top; prevT = ft;
        // ball direction and speed
        if (hn >= 3) {
            float dx = hX[hn - 1] - hX[hn - 3]; double dt = hT[hn - 1] - hT[hn - 3];
            float v = (float) (dx / dt);
            if (Math.abs(v) > 40) {
                int d = v > 0 ? 1 : -1;
                boolean sameDir = hX[hn - 1] - hX[hn - 2] != 0 && Math.signum(hX[hn - 1] - hX[hn - 2]) == Math.signum(hX[hn - 2] - hX[hn - 3]);
                if (sameDir && Math.abs(v) < 2000) vx += 0.1f * (Math.abs(v) - vx);
                if (!tapPending || now - tapAt > lat + 0.08) { dir = d; tapPending = false; }
            }
        }
        if (dir == 0) { state = "Waiting for the ball to move…"; return false; }
        if (tapPending && now - tapAt < lat + 0.05) { state = "Turning…"; return false; }

        // plan: steps of dt; the ball moves one bin per step
        float dt = 0.02f, bin = vx * dt;
        float xMin = wallL + r + 3, xMax = wallR - r - 3;
        int nb = (int) ((xMax - xMin) / bin) + 1;
        float horizon = 1.6f;
        int S = (int) (horizon / dt);
        // where the ball is when a tap sent now would act
        float x = bx + dir * vx * (float) ((now - ft) + lat);
        int d = dir;
        // bounce off the edges of the allowed range in that bit (shouldn't happen if we plan right)
        if (x < xMin) { x = 2 * xMin - x; d = 1; } if (x > xMax) { x = 2 * xMax - x; d = -1; }
        double tStart = (now - ft) + lat;       // seconds after the frame
        float[][] V = new float[2][nb], Vn = new float[2][nb];
        for (int k = 0; k < 2; k++) for (int b = 0; b < nb; b++) V[k][b] = 999;
        for (int s = S - 1; s >= 0; s--) {
            double t = tStart + s * dt;
            for (int b = 0; b < nb; b++) {
                float xb = xMin + b * bin;
                float slack = Math.min(200, Math.min(xb - xMin, xMax - xb) + 40);
                for (int i = 0; i < nl; i++) {
                    double tIn = (lTop[i] - (by + r)) / vs, tOut = (lBot[i] - (by - r)) / vs;
                    if (t >= tIn && t <= tOut) slack = Math.min(slack, Math.min(xb - (gapL[i] + r), (gapR[i] - r) - xb));
                }
                for (int k = 0; k < 2; k++) {
                    int dd = k == 0 ? -1 : 1;
                    int nbKeep = b + dd, nbTurn = b - dd;
                    float keep = (nbKeep >= 0 && nbKeep < nb) ? V[k][nbKeep] : -999;
                    float turn = (nbTurn >= 0 && nbTurn < nb) ? V[1 - k][nbTurn] - 0.5f : -999;
                    Vn[k][b] = Math.min(slack, Math.max(keep, turn));
                }
            }
            float[][] tt = V; V = Vn; Vn = tt;
        }
        int b0 = Math.max(0, Math.min(nb - 1, Math.round((x - xMin) / bin)));
        int k0 = d > 0 ? 1 : 0;
        // V[k][b] = best from (step 0, b, rolling k) where step 0 may itself turn: compare keep vs turn at step 0
        float keepNow = valueAfter(V, k0, b0, false, nb), turnNow = valueAfter(V, k0, b0, true, nb);
        lastMargin = Math.max(keepNow, turnNow);
        state = String.format(Locale.US, "Ball %s · %d ledges · margin %.0f · %.0f/%.0f px/s", d > 0 ? "→" : "←", nl, lastMargin, vx, vs);
        if (turnNow > keepNow + 1 && now - tapAt > 0.1) {
            tapAt = now; tapPending = true; dir = -dir; taps++;
            return true;
        }
        return false;
    }

    // value of keeping/turning at the first step, from the table of step 0 (which already includes the best choice there)
    private float valueAfter(float[][] V, int k, int b, boolean turn, int nb) {
        // V at step 0 mixes both choices; recompute the first step explicitly from a one-step shift
        int dd = k == 1 ? 1 : -1;
        if (!turn) { int nb2 = b + dd; return (nb2 >= 0 && nb2 < nb) ? V[k][nb2] : -999; }
        int nb2 = b - dd; return (nb2 >= 0 && nb2 < nb) ? V[1 - k][nb2] : -999;
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(s).append('\n'); }
}
