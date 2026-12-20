package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Arrow Wall: an arrow slides up and down on the right; tap to shoot it straight left into the wall. Hitting an
 * arrow already in the wall ends the run.
 *
 * From the recording: the arrow keeps its height while flying (~0.13 s), stuck arrows 23 px apart were fine and
 * shooting onto the same height killed it. So: keep a list of stuck arrows, and shoot only into a free slot -
 * packed next to the arrows already there (so the wall fits as many as possible). The arrow's height is
 * predicted from its last frames and the tap is timed to the millisecond (gesture start delay) so it leaves at
 * the slot. After each shot it compares where the arrow stuck with where it aimed and corrects its timing.
 * Units: capture pixels (half the screen), seconds.
 */
public abstract class ArrowBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean pink(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 200 && g < 100 && b > 50 && b < 120; }

    float lat = 0.07f;
    float spacing = 28, minGap = 25;     // capture px between arrows: aim / never closer than
    float yMin = Float.MAX_VALUE, yMax = -1;   // where the loaded arrow goes
    boolean loaded; float ay;            // loaded arrow height
    final float[] stuck = new float[64]; int ns = 0;
    private final double[] hT = new double[8]; private final float[] hY = new float[8]; private int hn = 0;
    private double shotAt = -9; private float aimY, aimV; private int stuckBefore; private boolean checkShot;
    int shots = 0, cycles = 0;
    double delayOut;
    String state = "";

    void reset() { hn = 0; shotAt = -9; shots = 0; checkShot = false; ns = 0; }

    private final float[] tmp = new float[64];

    private void see() {
        // pink fletchings: the loaded arrow on the right, stuck ones next to the wall on the left
        loaded = false; ns = 0;
        int y0 = (int) (h * 0.34f), y1 = (int) (h * 0.92f);
        int xl0 = (int) (w * 0.40f), xl1 = (int) (w * 0.52f);      // stuck fletchings (x ~232-260)
        int xr0 = (int) (w * 0.88f), xr1 = (int) (w * 0.98f);      // loaded arrow (x ~494-521)
        int runS = -1; long ly = 0; int ln = 0;
        for (int y = y0; y < y1; y++) {
            boolean on = false;
            for (int x = xl0; x < xl1; x += 3) if (pink(px(x, y))) { on = true; break; }
            if (on && runS < 0) runS = y;
            if ((!on || y == y1 - 1) && runS >= 0) { if (y - runS >= 6 && ns < stuck.length) stuck[ns++] = (runS + y) / 2f; runS = -1; }
            for (int x = xr0; x < xr1; x += 3) if (pink(px(x, y))) { ly += y; ln++; break; }
        }
        if (ln >= 6) { loaded = true; ay = (float) ly / ln; }
        // the wall: the white block on the left
        int xw = (int) (w * 0.10f), top = -1, bot = -1;
        for (int y = (int) (h * 0.25f); y < h * 0.97f; y += 2) {
            int c = px(xw, y);
            if ((c >> 16 & 0xff) > 215 && (c >> 8 & 0xff) > 205 && (c & 0xff) > 195) { if (top < 0) top = y; bot = y; }
        }
        if (top > 0 && bot - top > h * 0.3f) { wallTop = top; wallBot = bot; }
    }
    float wallTop = -1, wallBot = -1;

    /** One frame (seconds). Returns true to tap after delayOut seconds. */
    boolean onFrame(double ft, double now) {
        see();
        if (!loaded) { hn = 0; state = shots == 0 ? "Waiting for an arrow…" : "Arrow flying…"; return false; }
        if (hn > 0 && (ft <= hT[hn - 1])) return false;
        if (hn > 0 && Math.abs(ay - hY[hn - 1]) > 0.08f * h) hn = 0;      // a new arrow
        if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hY, 1, hY, 0, hn - 1); hn--; }
        hT[hn] = ft; hY[hn] = ay; hn++;
        yMin = Math.min(yMin, ay); yMax = Math.max(yMax, ay);
        if (hn >= 3) { float d1 = hY[hn - 2] - hY[hn - 3], d2 = hY[hn - 1] - hY[hn - 2]; if (d1 * d2 < 0 && Math.abs(d1) + Math.abs(d2) > 1) cycles++; }

        // did the last shot land where we aimed? correct the timing
        if (checkShot && now - shotAt > 0.25 && ns > stuckBefore) {
            float best = 1e9f, got = 0;
            for (int i = 0; i < ns; i++) if (Math.abs(stuck[i] - aimY) < best) { best = Math.abs(stuck[i] - aimY); got = stuck[i]; }
            if (best < 40 && Math.abs(aimV) > 30) {
                float err = (got - aimY) / aimV;                // > 0: it left later than planned
                lat += 0.3f * Math.max(-0.03f, Math.min(0.03f, err));
                lat = Math.max(0.01f, Math.min(0.2f, lat));
            }
            checkShot = false;
        }
        if (now - shotAt < 0.22) { state = "Shot…"; return false; }
        if (hn < 4) { state = "Tracking the arrow…"; return false; }

        // motion: fit y = a + b t + c t^2 on the last frames
        double t0 = hT[hn - 1];
        double[] q = fit(t0);
        // free slots: next to stuck arrows (packed), else the middle of the biggest gap
        // usable heights: the wall minus a margin (and never beyond where the arrow has been seen to turn,
        // once it has gone up and down at least once)
        float lo = wallTop > 0 ? wallTop + 0.025f * h : h * 0.40f, hi = wallBot > 0 ? wallBot - 0.025f * h : h * 0.86f;
        if (yMax - yMin > 0.35f * (hi - lo) && cycles >= 2) { lo = Math.max(lo, yMin); hi = Math.min(hi, yMax); }
        for (int i = 0; i < ns; i++) tmp[i] = stuck[i];
        Arrays.sort(tmp, 0, ns);
        float[] slots = new float[2 * ns + 4]; int nsl = 0;
        float prev = lo - spacing;                               // the ends of the arrow's travel count as walls
        for (int i = 0; i <= ns; i++) {
            float next = i < ns ? tmp[i] : hi + spacing;
            float gap = next - prev;
            if (gap >= 2 * spacing) { slots[nsl++] = prev + spacing; slots[nsl++] = next - spacing; }
            else if (gap >= 2 * minGap) slots[nsl++] = (prev + next) / 2f;
            prev = next;
        }
        if (nsl == 0) { state = "No room left!"; return false; }

        // when will the arrow pass a slot? (a tap sent now leaves after lat)
        double age = now - t0;
        double bestT = 9; float bestSlot = 0;
        for (int k = 0; k < nsl; k++) {
            float s = slots[k];
            if (s < lo || s > hi) continue;
            // solve a + b t + c t^2 = s for the first t >= age + lat (scan, motion is smooth)
            double prevV = q[0] + q[1] * (age + lat) + q[2] * (age + lat) * (age + lat) - s;
            for (double t = age + lat + 0.004; t < age + lat + 0.6; t += 0.004) {
                double v = q[0] + q[1] * t + q[2] * t * t - s;
                if (prevV == 0 || prevV * v < 0) { double tc = t - 0.004 * Math.abs(v) / (Math.abs(v) + Math.abs(prevV)); if (tc < bestT) { bestT = tc; bestSlot = s; } break; }
                prevV = v;
            }
        }
        float vNow = (float) (q[1] + 2 * q[2] * age);
        state = String.format(Locale.US, "Arrows %d · %d in the wall · next slot in %.2fs · delay %dms", shots, ns, bestT > 8 ? -1 : bestT - age, Math.round(lat * 1000));
        if (bestT > 8) return false;
        double delay = (bestT - lat) - age;            // seconds from now to send
        if (delay > 0.03 || delay < -0.005) return false;
        // safety: where it will actually be, against every stuck arrow
        float yAt = (float) (q[0] + q[1] * bestT + q[2] * bestT * bestT);
        for (int i = 0; i < ns; i++) if (Math.abs(yAt - stuck[i]) < minGap) return false;
        delayOut = Math.max(0, delay);
        shotAt = now + delayOut; aimY = bestSlot; aimV = (float) (q[1] + 2 * q[2] * bestT); stuckBefore = ns; checkShot = true;
        shots++;
        return true;
    }

    private double[] fit(double t0) {
        double[][] A = new double[3][4];
        for (int i = 0; i < hn; i++) {
            double t = hT[i] - t0, y = hY[i]; double[] r = {1, t, t * t};
            for (int p = 0; p < 3; p++) { for (int q = 0; q < 3; q++) A[p][q] += r[p] * r[q]; A[p][3] += r[p] * y; }
        }
        for (int c = 0; c < 3; c++) {
            int piv = c; for (int r2 = c + 1; r2 < 3; r2++) if (Math.abs(A[r2][c]) > Math.abs(A[piv][c])) piv = r2;
            double[] tt = A[c]; A[c] = A[piv]; A[piv] = tt;
            if (Math.abs(A[c][c]) < 1e-12) return new double[]{hY[hn - 1], 0, 0};
            for (int r2 = 0; r2 < 3; r2++) if (r2 != c) { double f = A[r2][c] / A[c][c]; for (int k = c; k < 4; k++) A[r2][k] -= f * A[c][k]; }
        }
        return new double[]{A[0][3] / A[0][0], A[1][3] / A[1][1], A[2][3] / A[2][2]};
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(s).append('\n'); }
}
