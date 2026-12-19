package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Postmark Pop: envelopes ride a conveyor left -> right under a stamp that drifts slowly sideways. Tap when a
 * seal (dashed circle) is under the stamp; let bombs (orange disc) pass.
 *
 * From the recording: the stamp comes down almost instantly after the tap registers, so the hit lands at
 * tap + input delay. Each frame: find the stamp head, find seals and bombs on the envelope strip (columns with
 * "ink"), track their speed, predict when the next seal lines up with the stamp and send the tap timed to the
 * millisecond (gesture start delay). The input delay is measured from when the stamp actually drops.
 * Units: capture pixels (half the screen), seconds.
 */
public abstract class PostBrain {
    abstract int px(int x, int y);
    int w, h;

    float lat = 0.07f;
    float speed = 0;                 // envelopes, px/s (to the right)
    float stampX = -1, stampV = 0;   // stamp head x and its drift
    boolean stampUp;
    static final int MAXC = 12;
    final float[] cX = new float[MAXC], cW = new float[MAXC]; final boolean[] cBomb = new boolean[MAXC];
    int nc = 0;
    private final float[] pX = new float[MAXC]; private int pn = 0; private double pT = 0;
    private double stampT = 0; private float prevStamp = -1;
    private final double[] tT = new double[10]; private final float[] tX = new float[10]; private int tn = 0;
    // taps
    private double tapAt = -9, tapHit = -9; private float tapSealX; private boolean latCheck = false;
    int taps = 0;
    double delayOut;                 // seconds to wait before the tap
    String state = "";

    void reset() { speed = 0; pn = 0; tapAt = -9; taps = 0; stampX = -1; prevStamp = -1; }

    private boolean ink(int c) {
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
        return mx - mn > 55 || (r + g + b) < 525;
    }
    private static boolean orange(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 220 && g > 140 && g < 210 && b < 110; }
    private static boolean head(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return Math.abs(r - 215) < 25 && Math.abs(g - 67) < 25 && Math.abs(b - 97) < 25; }

    private final int[] col = new int[2048], ocol = new int[2048];

    private void see() {
        // stamp head: pink columns in its resting rows
        int y0 = (int) (h * 0.479f), y1 = (int) (h * 0.556f);
        long sx = 0; int n = 0;
        for (int x = 0; x < w; x += 2) { int k = 0; for (int y = y0; y < y1; y += 3) if (head(px(x, y))) k++; if (k >= 3) { sx += x; n++; } }
        stampUp = n > w * 0.03f;
        if (stampUp) stampX = (float) sx / n;
        // envelope strip: ink per column (smoothed), orange per column
        int b0 = (int) (h * 0.697f), b1 = (int) (h * 0.765f);
        for (int x = 0; x < w; x++) { col[x] = 0; ocol[x] = 0; }
        for (int y = b0; y < b1; y += 2) for (int x = 0; x < w; x++) { int c = px(x, y); if (ink(c)) col[x]++; if (orange(c)) ocol[x]++; }
        nc = 0; int s = -1; int win = 4;
        for (int x = 0; x <= w; x++) {
            int v = 0;
            if (x < w) for (int k = Math.max(0, x - win); k <= Math.min(w - 1, x + win); k++) v += col[k];
            boolean on = x < w && v >= 10;
            if (on && s < 0) s = x;
            if (!on && s >= 0) {
                int e = x;
                if (e - s >= w * 0.055f && s > 2 && e < w - 2 && nc < MAXC) {
                    long m = 0, mx = 0; int oc = 0;
                    for (int k = s; k < e; k++) { m += col[k]; mx += (long) col[k] * k; oc += ocol[k]; }
                    cX[nc] = m > 0 ? (float) mx / m : (s + e) / 2f; cW[nc] = e - s; cBomb[nc] = oc > (e - s) * 2; nc++;
                }
                s = -1;
            }
        }
    }

    /** One frame (seconds). Returns true to tap after delayOut seconds. */
    boolean onFrame(double ft, double now) {
        see();
        if (ft <= pT) return false;
        // speed: match clusters to last frame's (they all move right together)
        if (pn > 0 && nc > 0 && ft - pT < 0.1) {
            float sum = 0; int k = 0;
            for (int i = 0; i < nc; i++) {
                float best = 1e9f, bx = 0;
                float pred = speed > 0 ? (float) (speed * (ft - pT)) : 0;
                for (int j = 0; j < pn; j++) { float d = Math.abs(cX[i] - (pX[j] + pred)); if (d < best) { best = d; bx = pX[j]; } }
                float v = (float) ((cX[i] - bx) / (ft - pT));
                if (best < w * 0.05f && v > 20 && v < 3000) { sum += v; k++; }
            }
            if (k > 0) speed = speed == 0 ? sum / k : speed + 0.04f * (sum / k - speed);
        }
        System.arraycopy(cX, 0, pX, 0, nc); pn = nc; pT = ft;
        // stamp drift, and the input delay from when it drops
        if (stampUp) {
            if (prevStamp >= 0 && ft - stampT < 0.2 && ft > stampT) stampV += 0.2f * ((float) ((stampX - prevStamp) / (ft - stampT)) - stampV);
            prevStamp = stampX; stampT = ft;
        } else if (latCheck && ft - tapAt < 0.3) {
            float l = (float) (ft - tapAt) - 0.008f;
            if (l > 0.02f && l < 0.25f) lat += 0.25f * (l - lat);
            latCheck = false;
        }
        if (!stampUp || stampX < 0) { state = "Stamping…"; return false; }
        if (speed <= 0) { state = "Watching the belt…"; return false; }
        if (now - tapAt < 0.28) { state = "Stamp coming back…"; return false; }

        // the next seal to reach the stamp
        double best = 9; int bi = -1;
        float rel = speed - stampV;
        if (rel < 30) { state = "Belt too slow?"; return false; }
        for (int i = 0; i < nc; i++) {
            if (cBomb[i]) continue;
            float d = stampX - cX[i];
            if (d < -0.02f * w) continue;                       // already past
            if (Math.abs(cX[i] - tapSealX - speed * (ft - tapHit)) < 0.06f * w && ft - tapHit < 1.5) continue;   // the one we stamped
            double t = d / rel;
            if (t < best) { best = t; bi = i; }
        }
        // speed from this seal's own track (more reliable than matching every blob)
        if (bi >= 0) {
            float pred = tn > 0 ? tX[tn - 1] + speed * (float) (ft - tT[tn - 1]) : 0;
            if (tn > 0 && (Math.abs(cX[bi] - pred) > 0.05f * w || ft - tT[tn - 1] > 0.15)) tn = 0;
            if (tn == tT.length) { System.arraycopy(tT, 1, tT, 0, tn - 1); System.arraycopy(tX, 1, tX, 0, tn - 1); tn--; }
            tT[tn] = ft; tX[tn] = cX[bi]; tn++;
            if (tn >= 5 && tT[tn - 1] - tT[0] > 0.06) {
                double mt = 0, mx = 0; for (int i = 0; i < tn; i++) { mt += tT[i]; mx += tX[i]; } mt /= tn; mx /= tn;
                double num = 0, den = 0; for (int i = 0; i < tn; i++) { num += (tT[i] - mt) * (tX[i] - mx); den += (tT[i] - mt) * (tT[i] - mt); }
                float v = (float) (num / den);
                if (v > 30 && v < 3000) speed += 0.3f * (v - speed);
            }
        }
        if (bi < 0) { state = String.format(Locale.US, "Waiting for a seal · belt %.0f px/s · delay %dms", speed, Math.round(lat * 1000)); return false; }
        double hitAt = ft + best;                            // when the seal centre is under the stamp
        double send = hitAt - lat;
        double delay = send - now;
        state = String.format(Locale.US, "Next seal in %.2fs · belt %.0f · delay %dms · taps %d", best, speed, Math.round(lat * 1000), taps);
        if (delay > 0.03) return false;                      // a later frame will time it better
        // a bomb under the stamp at that moment? then skip
        for (int i = 0; i < nc; i++) if (cBomb[i]) {
            float bxAt = cX[i] + speed * (float) (hitAt - ft), sxAt = stampX + stampV * (float) (hitAt - ft);
            if (Math.abs(bxAt - sxAt) < 0.11f * w) { state = "Bomb - letting it pass"; return false; }
        }
        if (delay < -0.04) return false;                     // too late for this one
        delayOut = Math.max(0, delay);
        tapAt = now + delayOut; tapHit = hitAt; tapSealX = cX[bi] + speed * (float) (hitAt - ft) - speed * (float) (hitAt - ft);
        tapSealX = cX[bi]; tapHit = ft;
        latCheck = true; taps++;
        return true;
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(s).append('\n'); }
}
