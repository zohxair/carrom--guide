package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Trampbox: the ball bounces on platforms that come towards the camera; drag left/right to steer it.
 *
 * What the recording showed: every platform moves along a straight line from one vanishing point (the middle of
 * the screen, above the top), and the ball always lands at the same height on screen. So from 3 frames of the
 * next platform we know exactly where it will be when the ball comes down (checked on 55 bounces: off by ~3 px
 * on a platform ~150 px wide). The ball looks bigger when it's higher (closer to the camera), so its "landing x"
 * is its x scaled back by its size. Each frame the finger is moved to close the gap between the two; how far the
 * ball moves per finger pixel is learned while playing.
 * Units: capture pixels (half the screen), seconds; finger in screen pixels.
 */
public abstract class TrampBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean isPlat(int c) { return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) > 170 && (c & 0xff) < 140; }
    static boolean isBall(int c) {
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return r < 100 && g < 100 && b < 110 && b - r < 30;
    }

    // geometry (learned / measured)
    float vpx, vpy;              // vanishing point
    float yL;                    // ball centre height at landing
    float rL = 0;                // ball radius at landing
    // seen this frame
    boolean ballSeen; float bx, by, br;
    static final int MAXP = 24;
    final float[] plX = new float[MAXP], plY = new float[MAXP], plW = new float[MAXP];
    int np = 0;
    // target platform
    float tgtX = -1, tgtU = 0, tgtY = 0; int tgtFrames = 0;
    float landX = -1;            // predicted x of the target at landing
    float ballLandX;             // where the ball would land now
    // ball vertical motion, landings
    private float prevBy = -1; private boolean falling = false; private double prevT = 0;
    private double lastLand = -9;
    int bounces = 0;
    float period = 0.66f;
    // control
    float fingerX = -1;          // screen px
    float gain = 0.5f;           // ball capture px per finger screen px
    private final double[] hT = new double[90]; private final float[] hF = new float[90], hB = new float[90];
    private int fitTick = 0, fits = 0;
    boolean regrip = false, relative = true;
    private double lastGrip = -9, gripAt = 0; private float gripBall, gripDir;
    private int hn = 0;
    float lat = 0.08f;
    private double wiggleStart = -1; private float wiggleBase;
    String state = "";

    private void fitResponse() {
        float bestRes = Float.MAX_VALUE, bestG = gain, bestD = lat, bestA = 0;
        for (int k = 1; k <= 10; k++) {
            double d = 0.02 * k;
            double sf = 0, sb = 0, sff = 0, sfb = 0, sbb = 0; int n = 0;
            int j = 0;
            for (int i = 0; i < hn; i++) {
                double tt = hT[i] - d;
                if (tt < hT[0]) continue;
                while (j + 1 < hn && hT[j + 1] <= tt) j++;
                double f = hF[j], b = hB[i];
                sf += f; sb += b; sff += f * f; sfb += f * b; sbb += b * b; n++;
            }
            if (n < 16) continue;
            double vf = sff / n - (sf / n) * (sf / n);
            if (vf < 400) return;                               // the finger hasn't moved enough to tell
            double cov = sfb / n - (sf / n) * (sb / n), vb = sbb / n - (sb / n) * (sb / n);
            double g = cov / vf, res = vb - g * cov;
            if (g > 0.05 && g < 3 && res < bestRes) { bestRes = (float) res; bestG = (float) g; bestD = (float) d; bestA = (float) (sb / n - g * sf / n); }
        }
        if (bestRes < Float.MAX_VALUE) { gain += 0.4f * (bestG - gain); lat += 0.4f * (bestD - lat); fits++; }
    }

    void reset() {
        tgtX = -1; tgtFrames = 0; landX = -1; prevBy = -1; prevT = 0; fits = 0; gripAt = 0; lastGrip = -9; wiggleStart = -1; lastLand = -9; bounces = 0; hn = 0; fingerX = -1;
    }

    // ---------- seeing ----------
    private int[] grid; private int gw, gh;
    private int[] stack;

    /** Labels blobs of `kind` (0 = platform, 1 = ball) on a 2-px grid between rows y0..y1. */
    private int blobs(int kind, int y0, int y1, float[] ox, float[] oy, float[] ow, float[] on, int max) {
        gw = w / 2; gh = (y1 - y0) / 2;
        if (grid == null || grid.length < gw * gh) { grid = new int[gw * gh]; stack = new int[gw * gh]; }
        for (int j = 0; j < gh; j++)
            for (int i = 0; i < gw; i++) {
                int c = px(i * 2, y0 + j * 2);
                grid[j * gw + i] = (kind == 0 ? isPlat(c) : isBall(c)) ? -1 : 0;
            }
        int n = 0, lab = 0;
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
            if (n >= max) continue;
            float bwid = (maxX - minX + 1) * 2f, bhei = (maxY - minY + 1) * 2f;
            if (kind == 1) {      // ball: round and filled
                if (cnt < 12 || bhei / bwid < 0.7f || bhei / bwid > 1.4f || cnt < 0.55f * (bwid / 2) * (bhei / 2)) continue;
            } else if (cnt < 4) continue;
            ox[n] = (float) sx / cnt * 2; oy[n] = y0 + (float) sy / cnt * 2; ow[n] = bwid; on[n] = cnt; n++;
        }
        return n;
    }

    private final float[] tx = new float[MAXP], ty = new float[MAXP], tw = new float[MAXP], tn = new float[MAXP];

    /**
     * One frame (ft, now: seconds). Returns the finger x (screen px) to move to, or -1 to leave it.
     */
    float onFrame(double ft, double now, float screenW) {
        if (vpx == 0) { vpx = 0.5f * w; vpy = -0.128f * h; yL = 0.798f * h; }
        // ball
        int nb = blobs(1, (int) (h * 0.25f), (int) (h * 0.97f), tx, ty, tw, tn, MAXP);
        ballSeen = false; float best = 0;
        for (int i = 0; i < nb; i++) if (tn[i] > best && tw[i] < w * 0.2f) { best = tn[i]; bx = tx[i]; by = ty[i]; br = (float) Math.sqrt(tn[i] * 4 / Math.PI); ballSeen = true; }
        if (!ballSeen) { state = "Looking for the ball…"; return -1; }
        if (rL == 0) rL = br;
        // landings: the ball's fall turns into a rise sharply (at the top of the arc it's slow)
        if (prevBy > 0 && ft > prevT) {
            float vy = (float) ((by - prevBy) / (ft - prevT));
            if (vy > 0.25f * h) falling = true;
            if (falling && vy < -0.15f * h && by > yL - 0.08f * h && ft - lastLand > 0.25) {
                if (lastLand > 0 && ft - lastLand < 1.5) period += 0.3f * ((float) (ft - lastLand) - period);
                lastLand = ft; bounces++;
                float low = Math.max(by, prevBy);
                yL += 0.15f * (low - yL);
                rL += 0.15f * (br - rL);
                tgtFrames = 0; tgtX = -1;          // pick the next platform
            }
            if (vy < -0.15f * h) falling = false;
        }
        if (ft > prevT) { prevBy = by; prevT = ft; }

        // platforms
        np = blobs(0, (int) (h * 0.2f), (int) Math.min(h - 2, yL + h * 0.03f), plX, plY, plW, tn, MAXP);
        // target: once picked, follow that platform down until the ball lands; then the next one
        int ti = -1;
        if (tgtFrames == 0) {
            float ty0 = -1;
            for (int i = 0; i < np; i++) {
                if (plW[i] < w * 0.03f || tn[i] < 6) continue;
                float lx = vpx + (plX[i] - vpx) / (plY[i] - vpy) * (yL - vpy);
                if (lx < w * 0.02f || lx > w * 0.98f) continue;          // debris flying off, not a platform
                if (plY[i] < yL - h * 0.012f && plY[i] > ty0) { ty0 = plY[i]; ti = i; }
            }
        } else {
            float bestD = 1e9f;
            for (int i = 0; i < np; i++) {
                if (plW[i] < w * 0.03f || tn[i] < 6) continue;
                if (plY[i] < tgtY - h * 0.01f || plY[i] > yL + h * 0.05f) continue;
                float u = (plX[i] - vpx) / (plY[i] - vpy);
                float d = Math.abs(u - tgtU) * (yL - vpy) + Math.abs(plY[i] - tgtY) * 0.5f;
                if (Math.abs(u - tgtU) * (yL - vpy) < w * 0.08f && d < bestD) { bestD = d; ti = i; }
            }
        }
        if (ti >= 0) {
            float u = (plX[ti] - vpx) / (plY[ti] - vpy);
            if (tgtFrames == 0) tgtU = u;
            else if (plY[ti] < yL - h * 0.01f) tgtU += (tgtFrames < 3 ? 0.5f : 0.3f) * (u - tgtU);   // near the ball it's covered: keep the estimate
            tgtFrames++; tgtX = plX[ti]; tgtY = plY[ti];
            landX = vpx + tgtU * (yL - vpy);
        }
        ballLandX = vpx + (bx - vpx) * (rL / Math.max(4, br));

        // learn how the ball follows the finger: ball(t) ~ a + gain * finger(t - lat); try delays, keep the best fit
        if (fingerX >= 0) {
            if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hF, 1, hF, 0, hn - 1); System.arraycopy(hB, 1, hB, 0, hn - 1); hn--; }
            hT[hn] = ft; hF[hn] = fingerX; hB[hn] = ballLandX; hn++;
            if (++fitTick % 6 == 0 && hn >= 24) fitResponse();
        }

        if (landX < 0) { state = String.format(Locale.US, "Ball at %.0f · waiting for a platform", bx); return -1; }
        if (fingerX < 0) return -1;
        // first: a quick wiggle of the finger so we learn how the ball follows it before it matters
        if (wiggleStart < 0) { wiggleStart = ft; wiggleBase = fingerX; }
        if (ft - wiggleStart < 0.45 && fits < 2) {
            double ph = (ft - wiggleStart) / 0.45;
            state = "Learning how the ball follows the finger…";
            return wiggleBase + (float) Math.sin(ph * 2 * Math.PI) * screenW * 0.09f;
        }
        // the ball shows where the finger was ~lat ago: add the finger moves it hasn't caught up with yet
        float fLag = fingerX;
        for (int i = hn - 1; i >= 0; i--) if (ft - hT[i] >= lat) { fLag = hF[i]; break; }
        float ballSoon = ballLandX + gain * (fingerX - fLag);
        float err = landX - ballSoon;                        // capture px
        float k = (fits < 2 ? 0.25f : 0.45f) * 0.08f / Math.max(0.08f, lat);
        float step = Math.max(-0.08f * screenW, Math.min(0.08f * screenW, k * err / gain));
        regrip = false;
        if (relative && ((fingerX + step > screenW * 0.97f && step > 0) || (fingerX + step < screenW * 0.03f && step < 0))
                && Math.abs(err) > w * 0.02f && ft - lastGrip > 0.3) {
            // finger at the edge but the ball needs to go further: lift it and put it down on the other side
            regrip = true; lastGrip = ft; gripBall = ballLandX; gripAt = ft;
            float nf = step > 0 ? screenW * 0.25f : screenW * 0.75f;
            gripDir = Math.signum(nf - fingerX);
            hn = 0;
            return nf;
        }
        if (gripAt > 0 && ft - gripAt > 0.15 && ft - gripAt < 0.4) {
            if ((ballLandX - gripBall) * gripDir > w * 0.08f) { relative = false; log("ball jumped when the finger was put down again: no more regrips"); }
            gripAt = 0;
        }
        float fx = Math.max(screenW * 0.02f, Math.min(screenW * 0.98f, fingerX + step));
        state = String.format(Locale.US, "Bounce %d · platform %.0f, ball %.0f · x%.2f %dms", bounces, landX, ballLandX, gain, Math.round(lat * 1000));
        return fx;
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(s).append('\n'); }
}
