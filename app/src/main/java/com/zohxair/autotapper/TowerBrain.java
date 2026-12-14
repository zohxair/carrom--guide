package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * The brain of the Tower Stack bot. Plain Java (no Android classes) so it can be run on recorded frames.
 *
 * The game: an isometric tower. Each new block appears at the far top-left or top-right and slides diagonally
 * down across the top of the tower and out the other side, then back. Tapping stops it; whatever hangs over
 * is sliced off. Within about 5 capture pixels of the middle it counts as "perfect" (snaps, no slice).
 *
 * Everything is measured in capture pixels (half the screen resolution) and only along x:
 *  - Target = middle of the tower's top block = midway between its left and right corners.
 *  - The sliding block, on its way down, is the highest thing on screen and its left and right corners stick
 *    out past the tower. Walking down its edge from the top, the edge moves outwards until the corner, then
 *    runs straight down. Middle = midway between the corners. It moves in a straight line, so a short fit
 *    tells when it will be exactly over the target; the tap goes out early by the measured delay.
 *  - The game shows the next block in the very frame after a drop. In that frame the dropped block and its
 *    sliced-off part are still in one piece, so its middle is exactly where it stopped: error = stop - target.
 *    The new target moves by half the error. The time it stopped (from the fit) minus the time of our tap is
 *    the real delay; its median is used from then on.
 */
final class TowerBrain {
    // ---- tunables ----
    static final int OBJ_THR = 30;           // colour distance from the backdrop that counts as an object
    static final float FIT_WIN = 0.15f;      // seconds of samples in the motion fit
    static final float SNAP_PX = 5.0f;       // landed within this of the target = the game snaps it (perfect)

    // ---- frame ----
    byte[] px;
    int rs, ps, w, h;
    long t;                                  // capture time of this frame, ns
    long frameNs = 16_000_000L;              // typical frame interval (measured)
    private long prevT = 0;

    // ---- areas ----
    int y0, y1, xMin, xMax;
    volatile int panL = -1, panT, panR, panB;   // our panel (capture px)
    private int digT = -1, digB = -2, digL, digR; // white score digits (+ margin)
    private int[] bg;

    // ---- delay (tap sent -> block stops, in captured-frame time) ----
    volatile float delay = 0.075f;           // starting value / fallback
    volatile float trim = 0f;                // manual EARLIER/LATER
    final float[] latHist = new float[15];
    int latN = 0, latPos = 0;
    boolean learned = false;                 // the service should save latHist

    // ---- game state ----
    float cT = -1, wT = -1;                  // target middle and width of the tower's top block
    int drops = 0, perfects = 0, myDrops = 0;
    String lastErr = "";

    // the sliding block's track (this slide)
    private static final int NS = 64;
    private final long[] sT = new long[NS];
    private final float[] sP = new float[NS], sY = new float[NS];
    private final boolean[] sF = new boolean[NS];
    private final float[] sQ = new float[NS];         // middle estimated from the leading corner (width at the target)
    private float wA = -1;                            // the sliding block's width when it is over the target
    private float kP = 1.01f;                         // that width / the tower top's width (perspective), learned
    private int sn = 0, glitch = 0;
    private float wM = -1, wLast = -1;       // its width (smoothed, and the latest exact one)
    private boolean near = false;            // it was close to the target (a drop now would be on the tower)
    private float fitV = 0, fitP = 0; private long fitT = 0; private boolean fitOk = false, fitDown = false;

    // tap
    volatile long fireAt = 0;                // service taps at this time (System.nanoTime base); 0 = none
    volatile long firedAt = 0;               // set by the service when the tap was sent
    private boolean armed = false;           // a tap is scheduled / sent for this slide

    // frame-to-frame
    private int prevTop = -1;
    private float prevAc = Float.NaN;
    private int stillN = 0, disagree = 0;
    private long dropT = 0;
    private float stopAt = Float.NaN;           // where it seemed to stop last frame
    private final float[] refC = new float[12]; // tower-top middles measured just after a drop
    private int refN = 0;
    private float wExp = -1;                    // expected width of the new top just after a drop
    private long stopT0 = 0, prevFrameT = 0;

    String status = "Waiting for the tower";
    String logLine = "";

    void setSize(int w, int h) {
        this.w = w; this.h = h;
        y0 = (int) (h * 0.20f);
        y1 = (int) (h * 0.78f);
        xMin = (int) (w * 0.05f);            // the app's little handle sits at the left edge
        xMax = w - 2;
        bg = new int[h];
        Arrays.fill(bg, -1);
        L = new int[h]; R = new int[h];
    }

    void reset() {
        cT = -1; wT = -1; sn = 0; glitch = 0; wM = -1; wA = -1; near = false; fitOk = false;
        fireAt = 0; firedAt = 0; armed = false; prevTop = -1; prevAc = Float.NaN; stillN = 0; disagree = 0; dropT = 0;
        drops = 0; perfects = 0; myDrops = 0; lastErr = "";
    }

    float currentDelay() {
        return (latN >= 1 ? median(latHist, latN) : delay) + trim;
    }

    // ================= pixels =================
    private int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    private static int dist(int a, int b) {
        return Math.abs((a >> 16 & 0xff) - (b >> 16 & 0xff)) + Math.abs((a >> 8 & 0xff) - (b >> 8 & 0xff)) + Math.abs((a & 0xff) - (b & 0xff));
    }
    private static boolean white(int c) { return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) > 200 && (c & 0xff) > 200; }

    boolean obj(int x, int y) {
        if (y >= digT && y <= digB && x >= digL && x <= digR) return false;
        if (x >= panL && x <= panR && y >= panT && y <= panB) return false;
        int b = bg[y];
        if (b < 0) return false;
        int c = rgb(x, y);
        return dist(c, b) > OBJ_THR && !white(c);
    }
    /** object pixel with an object neighbour on the given side (ignores lone specks) */
    private boolean obj2(int x, int y, int dx) { return obj(x, y) && obj(x + dx, y); }

    private void updateBackground() {
        for (int y = y0; y <= y1; y++) {
            int l = rgb(1, y), r = rgb(w - 2, y);
            if (dist(l, r) < 20) bg[y] = l;
            else if (bg[y] < 0) bg[y] = ((l & 0xff) - (l >> 16 & 0xff)) > ((r & 0xff) - (r >> 16 & 0xff)) ? l : r;
        }
    }

    /** The game's backdrop is a purple-blue gradient; other screens (results, menus) are not. */
    boolean gameScreen() {
        int ok = 0, n = 0;
        for (int y = y0; y <= y1; y += 40) {
            int c = rgb(1, y), r = c >> 16 & 0xff, b = c & 0xff;
            n++;
            if (b > r + 25 && b > 70) ok++;
        }
        return ok * 3 >= n * 2;
    }

    /** The score is drawn as big white digits above the tower: find them and leave them out. */
    private void findDigits() {
        int yEnd = (int) (h * 0.36f), t0 = -1, b0 = -1, l0 = w, r0 = -1;
        for (int y = y0; y < yEnd; y += 2)
            for (int x = xMin; x < xMax; x += 2)
                if (white(rgb(x, y))) { if (t0 < 0) t0 = y; b0 = y; if (x < l0) l0 = x; if (x > r0) r0 = x; }
        if (t0 < 0) { digT = -1; digB = -2; return; }
        digT = t0 - 8; digB = b0 + 8; digL = l0 - 8; digR = r0 + 8;
    }

    // ================= corner walks =================
    int[] L, R;
    float cxL, cxR; int cyL, cyR; boolean okL, okR; int topRow;

    /** Corners of the highest object (see class comment). */
    boolean topWalk() {
        topRow = -1;
        for (int y = y0; y < y1 && topRow < 0; y++)
            for (int x = xMin; x < xMax - 1; x += 2) if (obj2(x, y, 1)) { topRow = y; break; }
        okL = okR = false;
        if (topRow < 0) return false;
        int yEnd = Math.min(y1, topRow + (int) (h * 0.30f)), done = topRow;
        int[] a = null, b = null;
        while (done < yEnd) {                         // rows in chunks; stop once both corners are found
            int to = Math.min(yEnd, done + 16);
            for (int y = done; y < to; y++) {
                int l = -1, r = -1;
                for (int x = xMin; x < xMax - 1; x++) if (obj2(x, y, 1)) { l = x; break; }
                if (l >= 0) for (int x = xMax - 1; x > l; x--) if (obj2(x, y, -1)) { r = x; break; }
                L[y] = l; R[y] = r < 0 ? l : r;
            }
            done = to;
            a = plateau(L, topRow, done, true); b = plateau(R, topRow, done, false);
            if (a != null && b != null && done >= Math.max(a[0], b[0]) + 10) break;
        }
        yEnd = done;
        okL = a != null && a[1] > xMin + 1; cyL = a == null ? -1 : a[0]; cxL = a == null ? -1 : avgRun(L, a[0], yEnd);
        okR = b != null && b[1] < xMax - 2; cyR = b == null ? -1 : b[0]; cxR = b == null ? -1 : avgRun(R, b[0], yEnd);
        return true;
    }

    /** Corners of the tower's top, spreading out from column cx (a block not touching it is ignored). */
    float sC, sW;
    boolean stackWalk(int cx) {
        if (cx < xMin + 2 || cx > xMax - 3) return false;
        int ys = -1;
        for (int y = y0; y < y1; y++) if (obj(cx, y)) { ys = y; break; }
        if (ys < 0) return false;
        int yEnd = Math.min(y1, ys + (int) (h * 0.30f)), done = ys;
        int[] a = null, b = null;
        while (done < yEnd) {
            int to = Math.min(yEnd, done + 16);
            for (int y = done; y < to; y++) {
                if (!obj(cx, y)) { L[y] = -1; R[y] = -1; continue; }
                int l = cx, r = cx;
                while (l - 1 >= xMin && (obj(l - 1, y) || (l - 2 >= xMin && obj(l - 2, y)))) l--;
                while (r + 1 < xMax && (obj(r + 1, y) || (r + 2 < xMax && obj(r + 2, y)))) r++;
                L[y] = l; R[y] = r;
            }
            done = to;
            a = plateau(L, ys, done, true); b = plateau(R, ys, done, false);
            if (a != null && b != null && done >= Math.max(a[0], b[0]) + 10) break;
        }
        yEnd = done;
        if (a == null || b == null) return false;
        float xl = avgRun(L, a[0], yEnd), xr = avgRun(R, b[0], yEnd);
        if (xl <= xMin + 1 || xr >= xMax - 2) return false;
        sC = (xl + xr) / 2f; sW = xr - xl;
        return sW > 6;
    }

    /**
     * First row where the edge stops moving outwards for 3 rows: {row, x}. A row that jumps out much further
     * than the edge normally moves (a speck, or another object brushing past) is not taken as the corner.
     */
    private static int[] plateau(int[] E, int y, int yEnd, boolean left) {
        int prev = -1;
        for (; y < yEnd - 4; y++) {
            int e = E[y];
            if (e < 0) { prev = -1; continue; }
            boolean spike = prev >= 0 && (left ? prev - e : e - prev) > 5;
            prev = e;
            if (spike) continue;
            boolean flat = true;
            for (int k = 1; k <= 3; k++) {
                int f = E[y + k];
                if (f < 0 || (left ? f < e : f > e)) { flat = false; break; }
            }
            if (flat) return new int[]{y, e};
        }
        return null;
    }

    /** Average x of the straight run starting at row y. */
    private static float avgRun(int[] E, int y, int yEnd) {
        int e0 = E[y], n = 0; float s = 0;
        for (int k = y; k < yEnd && k < y + 8; k++) {
            if (E[k] < 0 || Math.abs(E[k] - e0) > 1) break;
            s += E[k]; n++;
        }
        return n > 0 ? s / n : e0;
    }

    // ================= per frame =================
    /** Call once per captured frame. Returns true when the service should (re)schedule a tap at fireAt. */
    boolean onFrame(long tNs, long nowNs) {
        t = tNs;
        if (prevT != 0) {
            long d = tNs - prevT;
            if (d > 2_000_000L && d < 60_000_000L) frameNs = (frameNs * 7 + d) / 8;
        }
        prevT = tNs;
        updateBackground();
        findDigits();
        boolean seen = topWalk();
        StringBuilder lg = new StringBuilder();
        lg.append(String.format(Locale.US, "top=%d L=%s%.1f R=%s%.1f", topRow, okL ? "" : "!", cxL, okR ? "" : "!", cxR));

        // is the highest thing just the tower's own top (nothing sliding above it)?
        float aC = okL && okR ? (cxL + cxR) / 2f : Float.NaN;
        boolean aStill = !Float.isNaN(aC) && !Float.isNaN(prevAc) && Math.abs(aC - prevAc) < 1.0f;
        if (aStill) stillN++; else stillN = 0;
        boolean aIsTower = seen && aStill && (cT > 0 ? Math.abs(aC - cT) < 3f && wT > 0 && Math.abs((cxR - cxL) - wT) < 12f : stillN >= 6);
        prevAc = aC;
        boolean isBlock = seen && (okL || okR) && !aIsTower;

        // the tower's top, spreading out from the target column (not while the block covers that column)
        int col = cT > 0 ? Math.round(cT) : w / 2;
        float mg = 4 + 0.15f * Math.max(0f, wT);
        boolean overCol = isBlock && (okL ? cxL : -1e9f) - mg <= col && (okR ? cxR : 1e9f) + mg >= col;
        boolean stackOk = !overCol && stackWalk(col);
        if (stackOk) lg.append(String.format(Locale.US, " stack c=%.1f w=%.1f", sC, sW));

        // ---------- did the block we were following just get dropped? ----------
        // the next block shows up high at the far side in the frame right after a drop
        boolean newBlock = prevTop >= 0 && topRow >= 0 && topRow < prevTop - 25;
        boolean stopped = false;
        if (!newBlock && near && fitOk && (fitDown || armed) && seen && okL && okR && sn > 0) {
            // or: it stays put while its motion says it should have moved on (the next block not visible yet)
            float pred = fitP + fitV * (tNs - fitT) / 1e9f;
            float now = (cxL + cxR) / 2f, sg = Math.signum(fitV);
            boolean lag = (now - pred) * sg < -4f && (now - sP[sn - 1]) * sg > -2f && Math.abs(now - cT) < Math.max(10f, wT / 2f);
            stopped = lag && !Float.isNaN(stopAt) && Math.abs(now - stopAt) < 1.2f;
            stopAt = lag ? now : Float.NaN;
            if (stopped) stopT0 = prevFrameT;
        } else stopAt = Float.NaN;
        if ((newBlock || stopped) && near && cT > 0 && (armed || (fitOk && fitDown))) {
            // where did it land? in this first frame the dropped block and its sliced part are still one piece
            float pStop = Float.NaN;
            long tSw = tNs;
            if (newBlock && stackOk) {
                // the sliced part may already have split off: one side of what we see is where our block's edge
                // stopped, the other is the old top's edge. Whichever side moved tells where it stopped.
                float wd = wLast > 0 ? wLast : wM;
                if (wd > 0) {
                    float pL = sC - sW / 2f + wd / 2f, pR = sC + sW / 2f - wd / 2f;
                    pStop = Math.abs(pL - pR) < 2.5f ? (pL + pR) / 2f : (Math.abs(pL - cT) > Math.abs(pR - cT) ? pL : pR);
                } else pStop = sC;
            } else if (stopped) {
                float wd = wLast > 0 ? wLast : wM, c = (cxL + cxR) / 2f, wv = cxR - cxL;
                if (wd > 0) {
                    float pL = c - wv / 2f + wd / 2f, pR = c + wv / 2f - wd / 2f;
                    pStop = Math.abs(pL - pR) < 2.5f ? (pL + pR) / 2f : (Math.abs(pL - cT) > Math.abs(pR - cT) ? pL : pR);
                } else pStop = c;
                tSw = stopT0;
            }
            onDrop(tSw, pStop, lg);
        } else if (newBlock) {
            sn = 0; wM = -1; wLast = -1; near = false; fitOk = false;   // a new block (we never got close)
            if (armed && firedAt != 0) { armed = false; fireAt = 0; firedAt = 0; }
        }
        prevTop = topRow;
        prevFrameT = tNs;

        // a tap that never produced a drop (missed, or the round ended)
        if (armed && firedAt != 0 && tNs - firedAt > 700_000_000L) {
            armed = false; fireAt = 0; firedAt = 0; sn = 0; near = false; fitOk = false;
            lg.append(" no drop seen");
        }

        // ---------- target ----------
        if (cT < 0 && aIsTower) { cT = aC; wT = cxR - cxL; }
        if (stackOk && !armed) {
            long since = tNs - dropT;
            if (cT < 0) { cT = sC; wT = sW; disagree = 0; }
            else if (dropT != 0 && since > 30_000_000L && since < 500_000_000L && refN < refC.length) {
                // just after a drop: the new top, once its sliced part has fallen away (width as expected) and
                // before the "perfect" ring grows around it
                if (Math.abs(sW - wExp) < 4f && Math.abs(sC - cT) < 8f) {
                    refC[refN++] = sC;
                    float m = median(refC, refN);
                    cT = m; wT = sW;
                }
            } else if (since >= 500_000_000L || dropT == 0) {
                if (Math.abs(sC - cT) < 2.5f) { cT = 0.85f * cT + 0.15f * sC; wT = sW; disagree = 0; }
                else if (++disagree >= 6) {
                    cT = sC; wT = sW; disagree = 0;                  // the target was wrong: trust what we see
                    lg.append(" target reset");
                }
            }
        }

        // ---------- follow the sliding block ----------
        boolean schedule = false;
        if (isBlock && !(newBlock || stopped)) {
            boolean full = okL && okR;
            float wAt = wA > 0 ? wA : (wT > 0 ? wT * kP : -1);
            float p = Float.NaN, q = Float.NaN;
            if (full) p = (cxL + cxR) / 2f;
            else if (wM > 0 && okL) p = cxL + wM / 2f;
            else if (wM > 0 && okR) p = cxR - wM / 2f;
            // the leading corner (the one facing the target) and the block's width over the target give a middle
            // that is exact at the moment it is over the target, even when the trailing corner is off screen
            if (cT > 0 && wAt > 0) {
                float side = !Float.isNaN(p) ? p : (okR ? cxR - wAt / 2f : cxL + wAt / 2f);
                if (side < cT && okR) q = cxR - wAt / 2f;
                else if (side >= cT && okL) q = cxL + wAt / 2f;
            }
            if (Float.isNaN(p)) p = q;
            if (!Float.isNaN(p)) {
                float yc = full ? (cyL + cyR) / 2f : (okL ? cyL : cyR);
                boolean keep = true;
                if (sn > 0) {
                    float dt = (tNs - sT[sn - 1]) / 1e9f;
                    float exp = fitOk ? fitP + fitV * (tNs - fitT) / 1e9f : sP[sn - 1];
                    float dev = Math.abs(p - exp);
                    float lim = fitOk ? Math.max(8f, 250f * dt + 4f) : Math.max(12f, 1800f * dt);
                    boolean turned = sn >= 3 && fitOk && Math.signum(p - sP[sn - 1]) != Math.signum(fitV) && Math.abs(p - sP[sn - 1]) > 1.5f;
                    if (dt > 0.12f || turned) sn = 0;
                    else if (dev > lim && glitch < 2) { glitch++; keep = false; lg.append(" glitch"); }
                    else if (dev > lim) sn = 0;
                }
                if (keep) {
                    glitch = 0;
                    if (full) {
                        float wd = cxR - cxL; wM = wM < 0 ? wd : 0.7f * wM + 0.3f * wd; wLast = wd;
                        if (cT > 0 && Math.abs(p - cT) < 12f) {
                            wA = wA < 0 ? wd : 0.7f * wA + 0.3f * wd;
                            if (wT > 0) kP = 0.9f * kP + 0.1f * clampF(wd / wT, 0.95f, 1.1f);
                        }
                    }
                    if (sn == NS) {
                        System.arraycopy(sT, 1, sT, 0, NS - 1); System.arraycopy(sP, 1, sP, 0, NS - 1); System.arraycopy(sY, 1, sY, 0, NS - 1);
                        System.arraycopy(sF, 1, sF, 0, NS - 1); System.arraycopy(sQ, 1, sQ, 0, NS - 1); sn--;
                    }
                    sT[sn] = tNs; sP[sn] = p; sY[sn] = yc; sF[sn] = full; sQ[sn] = q; sn++;
                    lg.append(String.format(Locale.US, " p=%.1f%s", p, full ? "" : "~"));
                    if (cT > 0) {
                        near = Math.abs(p - cT) < Math.max(12f, 0.35f * (wT > 0 ? wT : 40f));
                        schedule = fitAndDecide(nowNs, lg);
                    }
                }
            }
        } else if (!isBlock && !armed) { sn = 0; fitOk = false; }

        status = String.format(Locale.US, "Drops %d · perfect %d · delay %.0fms%s", drops, perfects, currentDelay() * 1000, lastErr);
        logLine = lg.toString();
        return schedule;
    }

    /** Least-squares line through samples of one kind in the last FIT_WIN s: {n, v, p0, rms, tFirst, yFirst, yLast}. */
    private double[] fit(boolean lead) {
        long tEnd = sT[sn - 1];
        int n = 0; double st = 0, sp = 0, stt = 0, stp = 0;
        float yFirst = Float.NaN, yLast = Float.NaN; long tFirst = 0;
        for (int i = 0; i < sn; i++) {
            float v = lead ? sQ[i] : (sF[i] ? sP[i] : Float.NaN);
            if (Float.isNaN(v) || tEnd - sT[i] > (long) (FIT_WIN * 1e9)) continue;
            double tt = (sT[i] - tEnd) / 1e9;
            st += tt; sp += v; stt += tt * tt; stp += tt * v; n++;
            if (Float.isNaN(yFirst)) { yFirst = sY[i]; tFirst = sT[i]; }
            yLast = sY[i];
        }
        if (n < 3) return null;
        double den = n * stt - st * st;
        if (den <= 0) return null;
        double vel = (n * stp - st * sp) / den, p0 = (sp - vel * st) / n, ss = 0;
        for (int i = 0; i < sn; i++) {
            float v = lead ? sQ[i] : (sF[i] ? sP[i] : Float.NaN);
            if (Float.isNaN(v) || tEnd - sT[i] > (long) (FIT_WIN * 1e9)) continue;
            double r = v - (p0 + vel * (sT[i] - tEnd) / 1e9);
            ss += r * r;
        }
        return new double[]{n, vel, p0, Math.sqrt(ss / n), tFirst, yFirst, yLast};
    }

    /** Fit the motion; schedule the tap if it is due before the next frame could refine it. */
    private boolean fitAndDecide(long nowNs, StringBuilder lg) {
        long tEnd = sT[sn - 1];
        double[] f = fit(false);                                   // exact middles (both corners)
        boolean good = f != null && f[0] >= 5 && tEnd - (long) f[4] >= 45_000_000L && sF[sn - 1];
        String kind = "both";
        if (!good) {
            double[] g = fit(true);                                // leading corner only
            if (g != null && g[0] >= 5 && tEnd - (long) g[4] >= 45_000_000L && !Float.isNaN(sQ[sn - 1])) { f = g; good = true; kind = "lead"; }
        }
        fitOk = false;
        if (f == null || f[0] < 4) return false;
        double v = f[1], p0 = f[2], rms = f[3];
        fitOk = true; fitV = (float) v; fitP = (float) p0; fitT = tEnd; fitDown = f[6] - f[5] >= 1f;
        if (armed || !good) return false;
        if (!fitDown) { lg.append(" (going up)"); return false; }     // only on the way down
        if (Math.abs(v) < 40) return false;
        double ahead = (cT - p0) / v;
        if (ahead < -0.02) { lg.append(" passed"); return false; }
        lg.append(String.format(Locale.US, " v=%.0f ahead=%.0fms rms=%.1f %s", v, ahead * 1000, rms, kind));
        // a fast block moves in visible steps (game frames), which looks like noise: allow more at speed
        if (rms > 2.5 + 0.006 * Math.abs(v)) { lg.append(" noisy"); return false; }
        long at = tEnd + (long) (ahead * 1e9) - (long) (currentDelay() * 1e9);
        if (at - nowNs < frameNs + frameNs / 2 + 4_000_000L) {
            if (at < nowNs - 12_000_000L) { lg.append(" too late"); return false; }
            fireAt = Math.max(at, nowNs);
            armed = true; firedAt = 0;
            lg.append(String.format(Locale.US, " FIRE in %.1fms target %.1f", (fireAt - nowNs) / 1e6, cT));
            return true;
        }
        return false;
    }

    /** The block we followed was dropped (by us or by hand). pStop = where it stopped (NaN if not seen). */
    private void onDrop(long tNs, float pStop, StringBuilder lg) {
        drops++;
        float c0 = cT;
        long tLast = 0;
        for (int i = sn - 1; i >= 0; i--) if (sF[i]) { tLast = sT[i]; break; }
        if (Float.isNaN(pStop) && fitOk) pStop = fitP + fitV * ((tLast + tNs) / 2 - fitT) / 1e9f;   // between the frames
        float err = Float.NaN;
        wExp = -100;
        if (!Float.isNaN(pStop) && Math.abs(pStop - c0) < Math.max(10f, (wT > 0 ? wT : 40f) * 0.7f)) {
            err = pStop - c0;                                  // + = stopped right of the middle
            boolean snapped = Math.abs(err) <= SNAP_PX;
            float wd = wLast > 0 ? wLast : wM;
            if (snapped) { perfects++; wExp = wd; if (wd > 0) wA = wd; }
            else {
                cT = c0 + err / 2f;                            // the slice leaves the overlap: its middle moves half way
                if (wT > 0) wT = Math.max(4f, wT - Math.abs(err));
                wExp = wd - Math.abs(err);
                if (wd > 0) wA = Math.max(4f, wd - Math.abs(err));
            }
            // our tap: when did the block really stop? -> delay. Taken from where it stopped on its fitted path
            // (the same clock the prediction uses). If it landed dead on the middle the game may have snapped it
            // there, which hides the real stop point: those drops teach nothing.
            if (armed && firedAt != 0 && fitOk && Math.abs(fitV) > 40) {
                myDrops++;
                if (Math.abs(err) >= 0.6f) {
                    long tStop = fitT + (long) ((pStop - fitP) / fitV * 1e9);
                    tStop = Math.max(tLast - 20_000_000L, Math.min(tNs + 5_000_000L, tStop));
                    float lm = (tStop - firedAt) / 1e9f;
                    if (lm > 0.01f && lm < 0.30f) {
                        latHist[latPos] = lm; latPos = (latPos + 1) % latHist.length; latN = Math.min(latN + 1, latHist.length);
                        learned = true;
                    }
                    lg.append(String.format(Locale.US, " measuredDelay=%.0fms", lm * 1000));
                }
            }
            lastErr = snapped ? " · last perfect" : String.format(Locale.US, " · last %+.0f px", err * 2);
        } else lastErr = " · last ?";
        lg.append(String.format(Locale.US, " DROP stop=%.1f target=%.1f err=%s", pStop, c0, Float.isNaN(err) ? "?" : String.format(Locale.US, "%.1f", err)));
        armed = false; fireAt = 0; firedAt = 0; sn = 0; glitch = 0; wM = -1; wLast = -1; near = false; fitOk = false; dropT = tNs;
        refN = 0;
        stillN = 0; disagree = 0;
    }

    static float clampF(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    static float median(float[] a, int n) {
        float[] c = Arrays.copyOf(a, n);
        Arrays.sort(c);
        return n % 2 == 1 ? c[n / 2] : (c[n / 2 - 1] + c[n / 2]) / 2f;
    }
}
