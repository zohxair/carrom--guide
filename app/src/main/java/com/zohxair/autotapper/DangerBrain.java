package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Dangerwall: a white box flies left/right between two walls with red spikes on them; a tap makes it jump.
 * Touching a spike, or the red line at the top or bottom, ends the run.
 *
 * From the recording: the box moves sideways at a steady (slowly rising) speed, a tap sets its upward speed,
 * and it falls faster than it rises. Every frame it reads the spikes on the wall it's flying to, predicts the
 * flight, and tries "no tap", "tap at time t" and "tap, then tap again" plans; it taps now only if the safest
 * plan starts with a tap now. Gravity, jump speed and tap delay are measured from its own jumps while playing.
 * Units: capture pixels (half the screen), seconds.
 */
public abstract class DangerBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean isBox(int c) { return (c >> 16 & 0xff) > 238 && (c >> 8 & 0xff) > 238 && (c & 0xff) > 238; }
    static boolean isRed(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 190 && g < 110 && b < 120; }

    // physics (learned)
    float gUp = 560, gDown = 820, jumpV = 330, lat = 0.07f, vxAbs = 180;
    float half = 40;                    // half the box's size (it spins: we use its bounding box)
    // field
    float ceilY, floorY, wallL, wallR;
    // seen
    boolean seen; float bx, by, vy, vx;
    static final int MAXS = 16;
    final float[] spL0 = new float[MAXS], spL1 = new float[MAXS], spR0 = new float[MAXS], spR1 = new float[MAXS];
    int nsL, nsR;
    float spikeDepth = 44;
    // history
    private final double[] hT = new double[10]; private final float[] hX = new float[10], hY = new float[10];
    private int hn = 0;
    private boolean jumpFitPending = false;
    private double lastTapAt = -9, tapEffect = -9; private boolean tapCheck = false; private float vyAtTap;
    int taps = 0, frames = 0;
    String state = "";
    float lastMargin;

    void reset() { hn = 0; lastTapAt = -9; tapEffect = -9; tapCheck = false; taps = 0; frames = 0; }

    // ---------- seeing ----------
    private int[] grid, stack; private int gw, gh; private float bigSide;

    private boolean findBox() {
        int y0 = (int) (ceilY > 0 ? ceilY : h * 0.2f), y1 = (int) (floorY > 0 ? floorY : h * 0.99f);
        gw = w / 2; gh = (y1 - y0) / 2;
        if (gh <= 0) return false;
        if (grid == null || grid.length < gw * gh) { grid = new int[gw * gh]; stack = new int[gw * gh]; }
        for (int j = 0; j < gh; j++) for (int i = 0; i < gw; i++) grid[j * gw + i] = isBox(px(i * 2, y0 + j * 2)) ? -1 : 0;
        float best = -Float.MAX_VALUE; boolean found = false; int lab = 0;
        for (int s = 0; s < gw * gh; s++) {
            if (grid[s] != -1) continue;
            lab++;
            int sp = 0; stack[sp++] = s; grid[s] = lab;
            long sx = 0, sy = 0; int cnt = 0, minX = 9999, maxX = -1, minY = 9999, maxY = -1;
            while (sp > 0) {
                int q = stack[--sp]; int qx = q % gw, qy = q / gw;
                sx += qx; sy += qy; cnt++;
                if (qx < minX) minX = qx; if (qx > maxX) maxX = qx; if (qy < minY) minY = qy; if (qy > maxY) maxY = qy;
                if (qx > 0 && grid[q - 1] == -1) { grid[q - 1] = lab; stack[sp++] = q - 1; }
                if (qx < gw - 1 && grid[q + 1] == -1) { grid[q + 1] = lab; stack[sp++] = q + 1; }
                if (qy > 0 && grid[q - gw] == -1) { grid[q - gw] = lab; stack[sp++] = q - gw; }
                if (qy < gh - 1 && grid[q + gw] == -1) { grid[q + gw] = lab; stack[sp++] = q + gw; }
            }
            float bw = (maxX - minX + 1), bh = (maxY - minY + 1);
            if (cnt < 0.0025f * w * w || bh / bw < 0.6f || bh / bw > 1.6f || cnt < 0.45f * bw * bh) continue;
            float cx = (float) sx / cnt * 2, cy = y0 + (float) sy / cnt * 2;
            // the box: big and square; prefer the one near where it was (the score digits are white too)
            float score = cnt;
            if (seen && hn > 0) score -= 3 * Math.abs(cx - hX[hn - 1]) + 3 * Math.abs(cy - hY[hn - 1]);
            if (score > best) { best = score; found = true; bx = cx; by = cy; bigSide = Math.max(bw, bh); }
        }
        if (found) half += 0.2f * (Math.min(70, bigSide) - half);
        return found;
    }

    private void findField() {
        // the red lines at the top and bottom: rows that are red almost all the way across
        if (ceilY == 0) {
            for (int y = (int) (h * 0.12f); y < h * 0.45f; y++) { int n = 0; for (int x = 0; x < w; x += 6) if (isRed(px(x, y))) n++; if (n > w / 6 * 0.6f) { ceilY = y + 2; break; } }
            for (int y = h - 3; y > h * 0.6f; y--) { int n = 0; for (int x = 0; x < w; x += 6) if (isRed(px(x, y))) n++; if (n > w / 6 * 0.6f) { floorY = y - 2; break; } }
            if (ceilY == 0) ceilY = h * 0.245f;
            if (floorY == 0) floorY = h * 0.98f;
            wallL = w * 0.072f; wallR = w * 0.928f;
        }
        // spikes: red runs touching each wall
        nsL = nsR = 0;
        int xl = Math.round(w * 0.012f), xr = Math.round(w * 0.988f);
        int sL = -1, sR = -1;
        for (int y = (int) ceilY + 4; y < floorY - 4; y++) {
            boolean l = isRed(px(xl, y)), r = isRed(px(xr, y));
            if (l && sL < 0) sL = y; if (!l && sL >= 0) { if (y - sL > 6 && nsL < MAXS) { spL0[nsL] = sL; spL1[nsL] = y; nsL++; } sL = -1; }
            if (r && sR < 0) sR = y; if (!r && sR >= 0) { if (y - sR > 6 && nsR < MAXS) { spR0[nsR] = sR; spR1[nsR] = y; nsR++; } sR = -1; }
        }
    }

    /** Least-squares y = c0 + c1 (t - t0) + c2 (t - t0)^2 over history [i0, i1). */
    private double[] quadFit(int i0, int i1, double t0) {
        double[][] A = new double[3][4];
        for (int i = i0; i < i1; i++) {
            double t = hT[i] - t0, y = hY[i];
            double[] r = {1, t, t * t};
            for (int p = 0; p < 3; p++) { for (int q = 0; q < 3; q++) A[p][q] += r[p] * r[q]; A[p][3] += r[p] * y; }
        }
        for (int c = 0; c < 3; c++) {
            int piv = c; for (int r2 = c + 1; r2 < 3; r2++) if (Math.abs(A[r2][c]) > Math.abs(A[piv][c])) piv = r2;
            double[] tmp = A[c]; A[c] = A[piv]; A[piv] = tmp;
            if (Math.abs(A[c][c]) < 1e-12) return new double[]{hY[i1 - 1], 0, 0};
            for (int r2 = 0; r2 < 3; r2++) if (r2 != c) { double f = A[r2][c] / A[c][c]; for (int k = c; k < 4; k++) A[r2][k] -= f * A[c][k]; }
        }
        return new double[]{A[0][3] / A[0][0], A[1][3] / A[1][1], A[2][3] / A[2][2]};
    }

    // ---------- predicting ----------
    /** y after dt seconds from (y, v), no taps. Returns new y; v in out[0]. */
    private final float[] vOut = new float[1];
    private float fly(float y, float v, float dt) {
        // piecewise: rising with gUp until v reaches 0, then falling with gDown
        if (v < 0) {
            float tUp = -v / gUp;
            if (dt <= tUp) { vOut[0] = v + gUp * dt; return y + v * dt + 0.5f * gUp * dt * dt; }
            y += v * tUp + 0.5f * gUp * tUp * tUp; dt -= tUp; v = 0;
        }
        vOut[0] = v + gDown * dt;
        return y + v * dt + 0.5f * gDown * dt * dt;
    }

    /**
     * Safety margin (px) of: tap now (or not), then a simple pilot that taps whenever the box is falling below
     * yT (at most every 0.12 s), until just past the wall. The margin is the closest it gets to anything red.
     */
    private float rollout(float y, float v, float tw, boolean tapNow, float yT, int toWall) {
        float m = Float.MAX_VALUE;
        float t = 0, dt = 0.01f, lastTap = -1;
        float wallIn = (spikeDepth + half * 0.6f) / Math.max(60, vxAbs);
        float leg = (wallR - wallL) / Math.max(60, vxAbs);
        float horizon = Math.min(tw + leg + 0.05f, Math.max(tw + 0.1f, 1.2f));   // past this wall, into the next leg
        if (tapNow) { v = -jumpV; lastTap = 0; }
        float[] a = toWall > 0 ? spR0 : spL0, b = toWall > 0 ? spR1 : spL1; int n = toWall > 0 ? nsR : nsL;
        float[] a3 = toWall > 0 ? spL0 : spR0, b3 = toWall > 0 ? spL1 : spR1; int n3 = toWall > 0 ? nsL : nsR;
        while (t < horizon) {
            y = fly(y, v, dt); v = vOut[0]; t += dt;
            if (t >= 0.045f && (lastTap < 0 || t - lastTap >= 0.12f) && v > 0 && y > yT) { v = -jumpV; lastTap = t; }
            m = Math.min(m, Math.min(y - half - ceilY, floorY - (y + half)));
            if (t >= tw - wallIn && t <= tw + 0.02f)
                for (int i = 0; i < n; i++) m = Math.min(m, Math.max(a[i] - (y + half), (y - half) - b[i]));
            // the far wall (its spikes may still change, so count them a bit less)
            if (t >= tw + leg - wallIn && t <= tw + leg + 0.02f)
                for (int i = 0; i < n3; i++) m = Math.min(m, 20 + Math.max(a3[i] - (y + half), (y - half) - b3[i]));
            if (m < -60) return m;
        }
        return m;
    }

    /**
     * One frame (ft = frame time, now: seconds). Returns true to tap now.
     */
    boolean onFrame(double ft, double now) {
        frames++;
        findField();
        boolean ok = findBox();
        seen = ok;
        if (!ok) { state = "Looking for the box…"; return false; }
        if (hn > 0 && ft <= hT[hn - 1]) return false;
        if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hX, 1, hX, 0, hn - 1); System.arraycopy(hY, 1, hY, 0, hn - 1); hn--; }
        hT[hn] = ft; hX[hn] = bx; hY[hn] = by; hn++;
        if (hn < 3) { state = "Tracking…"; return false; }
        // velocities from the last 3 frames
        int a = hn - 3;
        double dt = hT[hn - 1] - hT[a];
        vx = (float) ((hX[hn - 1] - hX[a]) / dt);
        float v1 = (float) ((hY[hn - 2] - hY[a]) / (hT[hn - 2] - hT[a])), v2 = (float) ((hY[hn - 1] - hY[hn - 2]) / (hT[hn - 1] - hT[hn - 2]));
        vy = 0.6f * v2 + 0.4f * v1;
        if (Math.abs(vx) > 40 && Math.abs(vx) < 2000) vxAbs += 0.1f * (Math.abs(vx) - vxAbs);
        // walls: where it turns around
        if (hn >= 4) {
            float d1 = hX[hn - 2] - hX[hn - 3], d2 = hX[hn - 1] - hX[hn - 2];
            if (d1 * d2 < 0 && Math.abs(d1) > 1 && Math.abs(d2) > 1) {
                float xt = hX[hn - 2];
                if (xt < w * 0.15f) wallL += 0.3f * (xt - wallL); else if (xt > w * 0.85f) wallR += 0.3f * (xt - wallR);
            }
        }
        // learn from our own taps: when did the jump start, and how fast
        if (tapCheck && ft - lastTapAt < 0.35) {
            if (v2 < vyAtTap - 0.4f * jumpV && v2 < -0.3f * jumpV) {
                float l = (float) (hT[hn - 2] - lastTapAt);
                if (l > 0.02f && l < 0.2f) lat += 0.2f * (l - lat);
                tapCheck = false; tapEffect = lastTapAt + lat; jumpFitPending = true;
            }
        } else tapCheck = false;
        // jump speed: fit the rise right after our jump (no other tap since)
        if (jumpFitPending && ft - tapEffect > 0.14) {
            int i0 = -1; for (int i = 0; i < hn; i++) if (hT[i] >= tapEffect + 0.015) { i0 = i; break; }
            if (i0 >= 0 && hn - i0 >= 6 && lastTapAt + lat <= tapEffect + 1e-6) {
                double[] c = quadFit(i0, hn, tapEffect);
                float vj = (float) -c[1];
                if (vj > 80 && vj < 2500) jumpV += 0.25f * (vj - jumpV);
            }
            jumpFitPending = false;
        }
        // gravity: fit a parabola to the last frames when no jump happened in them
        if (hn >= 8 && hT[hn - 8] > tapEffect + 0.02 && hT[hn - 8] > lastTapAt + lat + 0.03) {
            double t0 = hT[hn - 1];
            double[] c = quadFit(hn - 8, hn, t0);
            float acc = (float) (2 * c[2]), vNow = (float) c[1];
            if (acc > 200 && acc < 3000) {
                if (vNow < -40) gUp += 0.08f * (acc - gUp); else if (vNow > 40) gDown += 0.08f * (acc - gDown);
            }
            vy = vNow;
        }

        int toWall = vx > 0 ? 1 : -1;
        if (Math.abs(vx) < 20) { state = "Waiting for the box to move…"; return false; }
        // state when a tap sent now would act
        float y = by, v = vy;
        double age = now - ft;
        float pre = (float) (age + lat);
        // a tap we sent that hasn't shown yet: assume it lands
        if (now - lastTapAt < lat + 0.03 && tapCheck) {
            float done = (float) (lastTapAt + lat - ft);
            if (done > 0) { y = fly(y, v, done); v = -jumpV; y = fly(y, v, pre - done); v = vOut[0]; }
            else { v = -jumpV; y = fly(y, v, pre); v = vOut[0]; }
        } else { y = fly(y, v, pre); v = vOut[0]; }
        float xNow = bx + vx * pre;
        float tw = toWall > 0 ? (wallR - xNow) / vxAbs : (xNow - wallL) / vxAbs;
        if (tw < 0) tw = 0;

        // targets: the middle of each clear stretch of the wall (and of the whole field)
        float[] a2 = toWall > 0 ? spR0 : spL0, b2 = toWall > 0 ? spR1 : spL1; int n2 = toWall > 0 ? nsR : nsL;
        float lo = ceilY + half, hi = floorY - half;
        float bestTap = -Float.MAX_VALUE, bestWait = -Float.MAX_VALUE;
        for (int k = 0; k <= n2; k++) {
            float g0 = k == 0 ? lo : b2[k - 1] + half, g1 = k == n2 ? hi : a2[k] - half;
            // spikes are sorted top to bottom; the gap between spike k-1 and k
            if (g1 - g0 < 4) continue;
            float H = jumpV * jumpV / (2 * gUp);                  // how high one jump goes
            for (int q = 0; q <= 4; q++) {
                // a tap at yT sends it up to about yT - H, so tapping when it falls below yT keeps it in [yT-H, yT]
                float yT = (g1 - g0 > H) ? g0 + H + (g1 - g0 - H) * (0.25f * q) : (g0 + g1) / 2f + H / 2f - 6 + 3 * q;
                bestTap = Math.max(bestTap, rollout(y, v, tw, true, yT, toWall));
                bestWait = Math.max(bestWait, rollout(y, v, tw, false, yT, toWall));
            }
        }
        float best = Math.max(bestTap, bestWait);
        float bestT1 = bestTap > bestWait + 1 ? 0 : -1;
        lastMargin = best;
        // never stack a tap on one that hasn't shown up yet
        boolean tap = bestT1 >= 0 && now - lastTapAt > Math.max(0.1f, lat + 0.04f) && !tapCheck;
        if (tap) { lastTapAt = now; tapCheck = true; vyAtTap = vy; taps++; }
        state = String.format(Locale.US, "To %s wall in %.2fs · margin %.0f · jump %.0f g %.0f/%.0f · delay %dms",
                toWall > 0 ? "right" : "left", tw, best, jumpV, gUp, gDown, Math.round(lat * 1000));
        return tap;
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(s).append('\n'); }
}
