package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Brain of the Rope Jump bot (plain Java, testable off the phone).
 *
 * The rope turns round the two posts. Seen from the front it is drawn bright (cream) on the near half of the
 * turn and dim (grey-green) on the far half, so the colour flips exactly when it passes the top and the bottom.
 * Measured on a recording: the speed changes only when the rope passes the bottom (each jump), so the near half
 * takes as long as the far half just before it. When the rope flips to bright at the top we therefore know
 * when it will reach the bottom, and tap so the cube is at the top of its jump right then (the jump stays
 * above 50 px for ~0.3 s, so there is plenty of room).
 */
final class RopeBrain {
    static final long MS = 1_000_000L;
    static final float LEAD = 0.26f;          // tap->bottom: liftoff this long before the rope passes (apex ~0.23 s after liftoff)

    byte[] px; int rs, ps, w, h;

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }

    static boolean yellow(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 190 && g > 140 && b < 150; }
    static boolean teal(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 90 && r < 170 && g > 145 && g < 220 && b > 135 && b < 210; }
    static boolean ropePx(int c) { int r = c >> 16 & 0xff, b = c & 0xff; return r > 110 && b > 140; }
    static boolean pureWhite(int c) { return (c >> 16 & 0xff) > 230 && (c >> 8 & 0xff) > 230 && (c & 0xff) > 230; }

    // ---------------- layout (capture px) ----------------
    boolean calibrated = false;
    int cubeL, cubeR, cubeTop, groundY, cubeH, colA, colB, scanTop, midY;
    String why = "";

    /** Find the cube (yellow block) and the posts (teal) and pick the columns to watch the rope in. */
    boolean calibrate() {
        int x0 = w * 3 / 10, x1 = w * 7 / 10, y0 = (int) (h * 0.45f), y1 = (int) (h * 0.88f);
        int l = w, r = -1, t = h, bt = -1, n = 0;
        for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) if (yellow(rgb(x, y))) {
            n++; if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > bt) bt = y;
        }
        int cw = r - l, ch = bt - t;
        if (n < 40 || cw < w * 0.08f || cw > w * 0.35f || ch < cw * 0.6f || ch > cw * 1.8f) { why = "no cube"; return false; }
        int row = (t + bt) / 2;
        int pl = -1, pr = -1;
        for (int x = l - 3; x > 2; x--) if (teal(rgb(x, row)) && teal(rgb(x - 2, row))) { pl = x; break; }
        for (int x = r + 3; x < w - 3; x++) if (teal(rgb(x, row)) && teal(rgb(x + 2, row))) { pr = x; break; }
        if (pl < 0 || pr < 0) { why = "no posts"; return false; }
        // the ground is where the posts end (the cube may be in the air right now)
        int ground = -1, px0 = Math.max(0, pl - 4);
        for (int y = row; y < h; y++) { if (teal(rgb(px0, y))) ground = y; else if (ground > 0 && y - ground > 3) break; }
        if (ground < bt - 2) { why = "no ground"; return false; }
        cubeL = l; cubeR = r; groundY = ground; cubeH = bt - t; cubeTop = groundY - cubeH;
        colA = (pl + l) / 2; colB = (r + pr) / 2;
        scanTop = Math.max((int) (h * 0.33f), groundY - cubeH * 4);
        midY = groundY - (int) (cubeH * 1.7f);
        calibrated = true;
        why = "";
        return true;
    }

    // ---------------- per-frame measurements ----------------
    int ropeState = 0;           // +1 near half (bright), -1 far half (dim), 0 not seen
    float ropeY = -1;
    int ropeMaxR = 0;
    boolean cubeSeen = false;
    int cubeBot = -1, cubeTopNow = -1;

    private boolean ropeIn(int x) {
        int y0 = scanTop, y1 = groundY;
        int s = -1, e = -1, maxR = 0;
        for (int y = y0; y <= y1; y++) {
            int c = rgb(x, y);
            if (ropePx(c)) {
                if (s < 0) s = y;
                e = y;
                maxR = Math.max(maxR, c >> 16 & 0xff);
            } else if (s >= 0 && y - e > 2) break;
        }
        if (s < 0 || e - s > 40) return false;
        ropeY = (s + e) / 2f; ropeMaxR = maxR;
        ropeState = maxR >= 222 ? 1 : maxR >= 125 ? -1 : 0;
        return ropeState != 0;
    }

    void measure() {
        if (!ropeIn(colA) && !ropeIn(colB)) { ropeState = 0; }
        // cube edges in two columns (the rope can hide a strip of one of them)
        cubeSeen = false; cubeBot = -1; cubeTopNow = -1;
        int[] xs = {cubeL + (cubeR - cubeL) / 4, cubeR - (cubeR - cubeL) / 4};
        int lo = Math.max(0, groundY - cubeH * 4), hi = Math.min(h - 1, groundY + 4);
        int top = h, bot = -1;
        for (int x : xs) for (int y = lo; y <= hi; y++) if (yellow(rgb(x, y))) { if (y < top) top = y; if (y > bot) bot = y; }
        if (bot >= 0) {
            cubeSeen = true; cubeBot = bot; cubeTopNow = top;
            if (bot >= groundY - 1 && top < cubeTop && groundY - top < cubeH * 1.4f) {   // standing, taller than we thought (we saw a squash)
                cubeTop = top; cubeH = groundY - top;
                scanTop = Math.max((int) (h * 0.33f), groundY - cubeH * 4); midY = groundY - (int) (cubeH * 1.7f);
            }
        }
    }

    /** Clearly off the ground (both edges up). */
    boolean airborne(int px) { return cubeSeen && groundY - cubeBot >= px && cubeTop - cubeTopNow >= px; }

    /**
     * The "Tap to jump the rope." start screen: big white text across the middle of a darkened scene. (The
     * game-over screen has a smaller white line there plus a big yellow PLAY button, so it doesn't count.)
     */
    boolean startScreen() {
        int y0 = (int) (h * 0.53f), y1 = (int) (h * 0.64f), white = 0, yel = 0, n = 0;
        for (int y = y0; y < y1; y += 2) for (int x = 0; x < w; x += 2) {
            int c = rgb(x, y);
            n++;
            if (pureWhite(c)) white++;
            else if (yellow(c)) yel++;
        }
        return white > n * 0.04f && yel < n * 0.01f;
    }

    // ---------------- timing ----------------
    // learned
    float k = 1.0f;              // near half / far half duration
    float lat = 0.045f;          // tap -> liftoff seen
    float trim = 0f;             // user adjustment (+ = later)
    final float[] kHist = new float[15]; int kN = 0;
    final float[] latHist = new float[15]; int latN = 0;

    // state
    long tTop = 0, tBot = 0, lastEvent = 0, prevT = 0;
    int prevState = 0;
    float dBack = 0, dFront = 0;
    long predBot = 0;
    volatile long fireAt = 0;    // when to tap (ns), 0 = nothing scheduled
    volatile long firedAt = 0;   // set by the tap thread
    long jumpT = 0;              // liftoff seen after our last tap
    boolean groundAfterTap = false;
    int jumps = 0, misses = 0;
    float lastErr = 0;           // (rope bottom - liftoff) - LEAD of the last jump, s
    boolean dead = false;        // rope passed with the cube on the ground
    final StringBuilder log = new StringBuilder();
    private int logLines = 0;

    synchronized void log(String s) {
        if (logLines > 5000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }

    /** One frame (tNs = frame time). Returns true when fireAt changed. */
    boolean onFrame(long tNs) {
        measure();
        long ms = tNs / MS;
        boolean changed = false;
        // liftoff after our tap
        if (firedAt > 0 && jumpT < firedAt && tNs > firedAt - 20 * MS && cubeSeen && !airborne(3) && groundY - cubeBot < 3) groundAfterTap = true;
        if (firedAt > 0 && jumpT < firedAt && groundAfterTap && airborne(3) && tNs > firedAt) {
            groundAfterTap = false;
            jumpT = tNs - 4 * MS;
            float l = (jumpT - firedAt) / 1e9f;
            if (l > 0.005f && l < 0.25f) { latHist[latN % latHist.length] = l; latN++; lat = median(latHist, Math.min(latN, latHist.length)); }
            log(String.format(Locale.US, "%d liftoff, tap->liftoff %.0fms (using %.0fms)", ms, l * 1000, lat * 1000));
        }
        int st = ropeState;
        if (st != 0 && prevState != 0 && st != prevState && tNs - lastEvent > 80 * MS) {
            long te = (prevT + tNs) / 2;
            if (st == -1 && ropeY > midY) {                       // near -> far at the bottom: the rope passed the cube
                boolean ok = airborne(15);
                if (tTop > 0) dFront = (te - tTop) / 1e9f;
                if (tTop > 0 && dBack > 0 && tTop > tBot) {
                    float kk = dFront / dBack;
                    if (kk > 0.7f && kk < 1.4f) { kHist[kN % kHist.length] = kk; kN++; k = median(kHist, Math.min(kN, kHist.length)); }
                }
                if (jumpT > 0 && te - jumpT < 900 * MS) lastErr = (te - jumpT) / 1e9f - LEAD;
                if (ok) jumps++; else { misses++; dead = true; }
                log(String.format(Locale.US, "%d BOTTOM %s jumps %d | near half %.3fs (pred %+.0fms) liftoff->bottom %.0fms k %.3f",
                        ms, ok ? "cleared" : "CAUGHT", jumps, dFront, predBot > 0 ? (te - predBot) / 1e6 : 0,
                        jumpT > 0 ? (te - jumpT) / 1e6 : -1, k));
                tBot = te; lastEvent = tNs; predBot = 0;
            } else if (st == 1 && ropeY < midY) {                  // far -> near at the top
                if (tBot > 0 && te > tBot) {
                    float d = (te - tBot) / 1e9f;
                    if (d > 0.12f && d < 3f) {
                        dBack = d;
                        predBot = te + (long) (k * d * 1e9);
                        schedule(tNs, "top");
                        changed = true;
                    }
                }
                tTop = te; lastEvent = tNs;
                log(String.format(Locale.US, "%d TOP far half %.3fs -> bottom in %.0fms, tap in %.0fms", ms, dBack,
                        predBot > 0 ? (predBot - tNs) / 1e6 : -1, fireAt > 0 ? (fireAt - tNs) / 1e6 : -1));
            }
        }
        if (st != 0) { prevState = st; prevT = tNs; }
        return changed;
    }

    private void schedule(long now, String why) {
        long at = predBot - (long) ((LEAD + lat - trim) * 1e9);
        // never while still in the air from the last jump: the earliest is ~0.5 s after the last liftoff
        if (jumpT > 0 && at < jumpT + 490 * MS) at = jumpT + 490 * MS;
        if (at < now) at = now;                                   // fast rope: jump right away, still high enough if >0.2 s left
        if (predBot - at < (long) ((lat + 0.09f) * 1e9)) { log(now / MS + " too late to jump for this pass (" + why + ")"); return; }
        fireAt = at;
    }

    void reset() {
        tTop = tBot = lastEvent = prevT = 0; prevState = 0; groundAfterTap = false; dBack = dFront = 0; predBot = 0; fireAt = 0; firedAt = 0; jumpT = 0;
        jumps = 0; misses = 0; dead = false; lastErr = 0;
    }

    static float median(float[] a, int n) {
        if (n <= 0) return 0;
        float[] c = Arrays.copyOf(a, n); Arrays.sort(c); return c[n / 2];
    }
}
