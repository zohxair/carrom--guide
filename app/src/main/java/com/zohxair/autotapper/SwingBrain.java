package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Tongue Swing: reads the screen (chameleon, barriers, tongue, how fast the world scrolls), keeps an estimate of
 * where the chameleon is going, and asks {@link SwingModel} whether to hold or let go right now.
 * Coordinates are capture pixels (the capture is half the screen size).
 */
public class SwingBrain {
    static final long MS = 1_000_000L;
    byte[] px; int rs, ps, w, h;
    final SwingModel m = new SwingModel();
    float u = 1f;                       // capture width / 540

    // ---------- calibration: the pink bands above and below the play area ----------
    boolean calibrated = false;
    int ceilY, floorY, dashY;           // first/last rows of the play area, row of the dashes under the floor
    String why = "";

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    static int R(int c) { return c >> 16 & 0xff; }
    static int G(int c) { return c >> 8 & 0xff; }
    static int B(int c) { return c & 0xff; }
    static boolean pink(int c) { int r = R(c), g = G(c); return r > 170 && r - g > 50; }
    static boolean green(int c) { int r = R(c), g = G(c), b = B(c); return g > 140 && r < 170 && b > 100 && g > r + 20; }
    /** The bands: pinkish purple, brighter than the play area (bright game: r~120; dimmed start screen: r~30). */
    private boolean bandPx(int c, boolean dim) {
        int r = R(c), g = G(c), b = B(c);
        return dim ? (r > 22 && r > g + 10) : (r > 95 && r > g + 30);
    }

    private int bandRows(int y0, int y1, boolean dim, int[] out) {
        // finds the first run (scanning y0 -> y1) of >= 5 rows where 90% of sampled columns are band-coloured
        int dir = y1 > y0 ? 1 : -1, run = 0, start = -1;
        for (int y = y0; y != y1; y += dir) {
            int n = 0, k = 0;
            for (int x = 4; x < w - 4; x += w / 24) { k++; if (bandPx(rgb(x, y), dim)) n++; }
            if (n * 10 >= k * 9) { if (run == 0) start = y; run++; }
            else { if (run >= 5) { out[0] = start; out[1] = y - dir; return run; } run = 0; }
        }
        return 0;
    }

    boolean calibrate() {
        int[] a = new int[2], b = new int[2];
        if (bandRows((int) (h * 0.28f), (int) (h * 0.60f), false, a) == 0) { why = "no ceiling"; return false; }
        if (bandRows((int) (h * 0.995f), (int) (h * 0.75f), false, b) == 0) { why = "no floor"; return false; }
        ceilY = Math.max(a[0], a[1]) + 1;                 // first play row
        floorY = Math.min(b[0], b[1]) - 1;                // last play row
        dashY = Math.max(b[0], b[1]) + 3;
        if (dashY >= h - 2 || floorY - ceilY < h * 0.3f) { why = "odd layout"; return false; }
        u = w / 540f;
        m.u = u; m.ceilY = ceilY + 2 * u; m.floorY = floorY; m.rc = 28 * u;
        m.g = g * u; m.rho = rho * u; m.dh = dh * u;
        calibrated = true;
        return true;
    }

    /** The dimmed "Hold to hook. Release to fly." screen: play area almost black but the bands still visible. */
    boolean overlay() {
        int[] a = new int[2];
        if (bandRows((int) (h * 0.28f), (int) (h * 0.60f), true, a) == 0) return false;
        int dark = 0, n = 0;
        for (int y = (int) (h * 0.45f); y < h * 0.90f; y += h / 40)
            for (int x = 4; x < w; x += w / 12) { n++; int c = rgb(x, y); if (R(c) + G(c) + B(c) < 45) dark++; }
        return dark * 100 >= n * 90;
    }

    // ---------- per-frame detection ----------
    boolean cSeen; float cx, cy; int cL, cR, cT, cB;
    int pillarN; final int[] pX0 = new int[16], pX1 = new int[16], pY0 = new int[16], pY1 = new int[16]; final boolean[] pTop = new boolean[16];
    boolean hookSeen, tongueSeen; float hookX;
    private int[] runTop, runBot; private boolean[] inPillar, inTop;
    private int[] dashPrev, dashCur;

    void detect() {
        if (runTop == null || runTop.length != w) { runTop = new int[w]; runBot = new int[w]; inPillar = new boolean[w]; inTop = new boolean[w]; dashPrev = new int[w]; dashCur = new int[w]; }
        // chameleon
        long sx = 0, sy = 0; int n = 0; cL = w; cR = -1; cT = h; cB = -1;
        int xe = (int) (w * 0.6f);
        for (int y = ceilY + 2; y < floorY - 1; y += 2)
            for (int x = 0; x < xe; x += 2) {
                if (!green(rgb(x, y))) continue;
                sx += x; sy += y; n++;
                if (x < cL) cL = x; if (x > cR) cR = x; if (y < cT) cT = y; if (y > cB) cB = y;
            }
        cSeen = n > 60 * u * u;
        if (cSeen) { cx = (float) sx / n; cy = (float) sy / n; }
        // barriers: runs of solid pink from the ceiling down / floor up, at least ~30 columns wide
        for (int x = 0; x < w; x++) {
            int y = ceilY + 5;
            while (y < floorY && pink(rgb(x, y))) y++;
            runTop[x] = y - (ceilY + 5);
            y = floorY - 5;
            while (y > ceilY && pink(rgb(x, y))) y--;
            runBot[x] = (floorY - 5) - y;
            inPillar[x] = false; inTop[x] = false;
        }
        pillarN = 0;
        segs(runTop, true);
        segs(runBot, false);
        // tongue: a hook dot on the ceiling row, and pink above the chameleon's head
        hookSeen = false; tongueSeen = false;
        // pink runs on the ceiling row (not under a hanging barrier); the hook is the dot-sized run nearest to where
        // it should be (last seen place moved by the scroll, or dh ahead for a new one)
        int hy = ceilY + 2, hn = 0;
        float expect = !Float.isNaN(hookWorld) ? hookWorld - scrollPos : (cSeen ? cx + m.dh : -1);
        float bestD = Float.MAX_VALUE;
        int hx0 = 0;
        while (hx0 < w) {
            int x = hx0;
            if (inTop[x] || !(pink(rgb(x, hy)) || pink(rgb(x, hy + 2)))) { hx0++; continue; }
            int x0 = x;
            while (x < w && !inTop[x] && (pink(rgb(x, hy)) || pink(rgb(x, hy + 2)))) x++;
            hx0 = x;
            int x1 = x - 1, wd = x1 - x0 + 1;
            if (x1 >= w - 2 || wd > 16 * u) continue;                       // a barrier coming in at the edge
            float c = (x0 + x1) / 2f;
            float d = expect >= 0 ? Math.abs(c - expect) : 0;
            hn++;
            if (d < bestD) { bestD = d; hookX = c; }
        }
        dbgHn = hn;
        if (hn > 0) hookSeen = !cSeen || (hookX > cx - 80 * u && hookX < cx + 280 * u && (expect < 0 || bestD < 60 * u));
        if (cSeen) {
            int k = 0;
            for (int y = Math.max(ceilY + 4, cT - (int) (24 * u)); y < cT + 2 * u; y += 2)
                for (int x = Math.max(0, (int) cx - (int) (40 * u)); x < Math.min(w, (int) cx + (int) (90 * u)); x += 2)
                    if (!inBarrier(x, y) && pink(rgb(x, y))) k++;
            tongueSeen = k >= 3;
        }
    }

    int dbgHn;
    boolean inPillarAt(int x) { return inPillar[x]; }
    private boolean inBarrier(int x, int y) {
        for (int i = 0; i < pillarN; i++)
            if (x >= pX0[i] - 3 && x <= pX1[i] + 3 && y >= pY0[i] - 3 && y <= pY1[i] + 3) return true;
        return false;
    }

    private void segs(int[] run, boolean top) {
        int min = (int) (12 * u);
        int x = 0;
        while (x < w) {
            if (run[x] < min) { x++; continue; }
            int x0 = x;
            while (x < w && run[x] >= min) x++;
            int x1 = x - 1, wd = x1 - x0 + 1;
            boolean edge = x0 == 0 || x1 == w - 1;
            if (wd < 30 * u && !(edge && wd >= 6 * u)) continue;
            int[] r = Arrays.copyOfRange(run, x0, x1 + 1);
            Arrays.sort(r);
            int len = r[r.length / 2];
            if (pillarN >= 16) continue;
            int full = (int) (50 * u);
            if (wd < full - 4 && edge) { if (x0 == 0) x0 = x1 - full + 1; else x1 = x0 + full - 1; }
            pX0[pillarN] = x0; pX1[pillarN] = x1; pTop[pillarN] = top;
            if (top) { pY0[pillarN] = ceilY; pY1[pillarN] = ceilY + 5 + len; }
            else { pY0[pillarN] = floorY - 5 - len; pY1[pillarN] = floorY; }
            pillarN++;
            for (int k = Math.max(0, x0 - 3); k <= Math.min(w - 1, x1 + 3); k++) { inPillar[k] = true; if (top) inTop[k] = true; }
        }
    }

    // ---------- scrolling (dashes under the floor move with the world) ----------
    float scrollPos = 0;                // cumulative world scroll in px
    private boolean dashOk = false;
    private float scrollRate = 0;       // last px/s estimate
    private boolean scroll(float dtS) {
        int k = 0;
        for (int x = 0; x < w; x++) { int c = rgb(x, dashY); dashCur[x] = R(c) > 90 ? 1 : 0; k += dashCur[x]; }
        boolean ok = k > w / 5 && k < w * 9 / 10;
        boolean res = false;
        if (ok && dashOk) {
            int exp = Math.round(Math.max(0, scrollRate) * dtS);
            int best = 0, bestM = -1;
            for (int s = Math.max(-2, exp - (int) (12 * u)); s <= exp + (int) (12 * u); s++) {
                int mt = 0;
                for (int x = Math.max(0, -s); x < w && x + s < w; x += 1) if (x + s >= 0 && dashCur[x] == dashPrev[x + s]) mt++;
                if (mt > bestM) { bestM = mt; best = s; }
            }
            scrollPos += best;
            res = true;
        }
        int[] t = dashPrev; dashPrev = dashCur; dashCur = t;
        dashOk = ok;
        return res;
    }

    // ---------- learned parameters ----------
    float g = 1250f, rho = 155f, dh = 153f;   // (for a 540-wide capture; scaled by u in calibrate)
    float lat = 0.050f;                       // command -> game reacts (frame-time terms)
    private final float[] dhH = new float[9], latH = new float[9], gH = new float[9], rhoH = new float[9]; private int dhN, latN, gN, rhoN;
    private final float[] hR = new float[96];
    private long gDoneFor = -1, rhoDoneFor = -1;
    float planAvg = 3f;

    // ---------- state estimate ----------
    static final int HN = 96;
    private final long[] hT = new long[HN]; private final float[] hX = new float[HN], hY = new float[HN];
    private final int[] hMode = new int[HN];
    private int hPos = 0, hCnt = 0;
    float vx = 0, vy = 0;
    float hookWorld = Float.NaN;
    int gameMode = SwingModel.FREE;      // as seen
    private long lastFt = 0, modeSince = 0;
    boolean pressCmd = false;            // what we last sent
    long sentAt = 0;                     // nanoTime of the last command
    long seenAfterSend = 0;
    private boolean waitTongue = false, waitGone = false;
    float lastClear = 0; int plans = 0; float planMs = 0;
    int frames = 0;
    float distance = 0;                  // world px since start
    final StringBuilder log = new StringBuilder();
    private int logLines = 0;

    synchronized void log(String s) {
        if (logLines > 6000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }

    void reset() {
        hCnt = 0; hPos = 0; vx = 0; vy = 0; gameMode = SwingModel.FREE; lastFt = 0; dashOk = false; scrollPos = 0;
        waitTongue = waitGone = false; hookWorld = Float.NaN; distance = 0; frames = 0; scrollRate = 0; pressCmd = false; sentAt = 0; modeSince = 0;
    }

    final SwingModel.S st = new SwingModel.S();

    /**
     * One frame. Returns +1 to press now, -1 to release now, 0 to keep. pressNow = the finger as we last set it.
     */
    int onFrame(long ft, long nowNs, long t0) {
        detect();
        float dtS = lastFt > 0 ? (ft - lastFt) / 1e9f : 1 / 120f;
        if (dtS <= 0 || dtS > 0.2f) dtS = 1 / 120f;
        boolean sc = scroll(dtS);
        lastFt = ft;
        frames++;
        if (!cSeen) return 0;
        // mode as seen
        // tongue out but not on the ceiling: shooting up (after a press), hooked on a barrier (held a while), or
        // flying back in after a release (looks the same, but the finger is up)
        int seen;
        if (!tongueSeen) seen = SwingModel.FREE;
        else if (hookSeen) seen = SwingModel.HOOK;
        else if (!pressCmd && sentAt > 0) seen = SwingModel.FREE;
        else seen = (gameMode != SwingModel.FREE && ft - modeSince > 70 * MS) ? SwingModel.HOOK : SwingModel.SHOOT;
        if (seen != gameMode) {
            if (frames > 1) log(String.format(Locale.US, "%d seen %s", (ft - t0) / MS, seen == 0 ? "free" : seen == 1 ? "tongue out" : "hooked"));
            if (seen == SwingModel.HOOK && gameMode != SwingModel.HOOK && hookSeen) {
                float d = (hookX - cx) / u;
                if (d > 60 && d < 260) { dhH[dhN % 9] = d; dhN++; dh = SwingModel.median(dhH, Math.min(dhN, 9)); m.dh = dh * u; }
            }
            if (seen != SwingModel.FREE && gameMode == SwingModel.FREE) modeSince = ft;
            if (seen != SwingModel.HOOK) hookWorld = Float.NaN;
            if (seen == SwingModel.FREE) modeSince = ft;
            gameMode = seen;
        }
        // latency: command -> first frame showing the result
        if (waitTongue && tongueSeen) {
            waitTongue = false;
            float l = (ft - sentAt) / 1e9f;
            if (l > 0.005f && l < 0.25f) { latH[latN % 9] = l; latN++; lat = Math.max(0.02f, SwingModel.median(latH, Math.min(latN, 9)) - 0.006f); m.lat = lat; }
            log(String.format(Locale.US, "%d tongue out %.0fms after press (using %.0fms)", (ft - t0) / MS, l * 1000, lat * 1000));
        }
        if (waitGone && !tongueSeen) waitGone = false;
        // history + velocity
        hT[hPos] = ft; hX[hPos] = cx + scrollPos; hY[hPos] = cy; hMode[hPos] = gameMode;
        hR[hPos] = (gameMode == SwingModel.HOOK && hookSeen) ? (float) Math.hypot(cx - hookX, cy - m.ceilY) : Float.NaN;
        hPos = (hPos + 1) % HN; hCnt = Math.min(hCnt + 1, HN);
        vx = fitSlope(true, 0.45f, false);
        if (Float.isNaN(vx) || vx < 100 * u) vx = Math.max(vx > 0 ? vx : 0, 350 * u);
        learn(ft, t0);
        float vyFree = fitSlope(false, 0.08f, true);
        float vyAny = fitSlope(false, 0.035f, false);          // any mode (speed carries over a release)
        scrollRate = vx;
        distance = (cx + scrollPos);
        // state for the planner (time 0 = this frame)
        st.x = cx; st.y = cy; st.vx = vx; st.onBarrier = false;
        st.mode = gameMode == SwingModel.HOOK ? SwingModel.HOOK : (gameMode == SwingModel.SHOOT ? SwingModel.SHOOT : SwingModel.FREE);
        if (st.mode == SwingModel.SHOOT) st.shootLeft = m.tau * 0.5f;
        if (st.mode == SwingModel.HOOK && hookSeen) hookWorld = hookX + scrollPos;
        if (st.mode == SwingModel.HOOK && (hookSeen || !Float.isNaN(hookWorld))) {
            st.hx = hookSeen ? hookX : hookWorld - scrollPos; st.hy = m.ceilY;     // off screen behind: from the scroll
            st.r = (float) Math.hypot(cx - st.hx, cy - st.hy);
            st.vy = 0;
        } else if (st.mode == SwingModel.HOOK) {
            // hooked on something that isn't the ceiling (a hanging barrier): let the model place the hook
            st.mode = SwingModel.SHOOT; st.shootLeft = 0.001f; st.vy = 0;
        } else st.vy = !Float.isNaN(vyFree) && ft - modeSince > 50 * MS ? vyFree : (Float.isNaN(vyAny) ? vy : vyAny);
        vy = st.vy;
        m.clearPillars();
        for (int i = 0; i < pillarN; i++) m.addPillar(pX0[i], pX1[i], pY0[i], pY1[i], pTop[i]);
        m.midY = (m.ceilY + m.floorY) / 2;                 // aiming at the next gap made it worse in tests
        m.visX = w - 4;
        // what the game sees now, and an in-flight command
        // the finger as the game has it: what we last sent (once it has landed)
        boolean gamePress = pressCmd;
        float pending = -1;
        if (pressCmd && gameMode == SwingModel.FREE && sentAt > 0 && nowNs - sentAt > (long) ((lat + 0.15f) * 1e9)) {
            // held but no tongue to be seen: it's stuck somewhere or the press got lost; let go and start over
            log(String.format(Locale.US, "%d held but no tongue: letting go", (ft - t0) / MS));
            return -1;
        }
        float decide = (nowNs - ft) / 1e9f + lat + planAvg / 1000f;   // + the planning itself
        long since = nowNs - sentAt;
        if (sentAt > 0 && since < (long) ((lat + 0.02f) * 1e9)) {
            pending = Math.max(0f, (sentAt - ft) / 1e9f + lat);
            gamePress = !pressCmd;
        }
        m.coarse = planAvg > 6f;
        long p0 = System.nanoTime();
        boolean sw = m.plan(st, gamePress, pending, decide);
        planMs = (System.nanoTime() - p0) / 1e6f; plans++;
        planAvg += (Math.min(planMs, 40f) - planAvg) * 0.1f;
        lastClear = m.bestMinClear / u;
        if (pending >= 0) return 0;                       // wait for the last command to land
        if (!sw) {
            // keep the finger in line with what the game shows (e.g. a lost gesture)
            return 0;
        }
        boolean want = !gamePress;
        log(String.format(Locale.US, "%d %s  y %.0f vy %.0f vx %.0f mode %d clear %.0f cost %.0f plan %.1fms", (ft - t0) / MS,
                want ? "PRESS" : "RELEASE", cy, st.vy, vx, gameMode, lastClear, m.bestCost, planMs));
        return want ? 1 : -1;
    }

    void sent(boolean press, long nowNs) {
        pressCmd = press; sentAt = nowNs;
        if (press) waitTongue = true; else waitGone = true;
    }

    private float gapMid() {
        float lo = m.ceilY + 60 * u, hi = m.floorY - 60 * u, best = Float.MAX_VALUE;
        float mid = (m.ceilY + m.floorY) / 2 + 30 * u;
        for (int i = 0; i < pillarN; i++) {
            if (pX1[i] < cx - 30 * u) continue;
            if (pX0[i] < best) best = pX0[i];
        }
        if (best == Float.MAX_VALUE) return mid;
        float top = m.ceilY, bot = m.floorY;
        for (int i = 0; i < pillarN; i++) {
            if (pX0[i] > best + 60 * u || pX1[i] < cx - 30 * u) continue;
            if (pTop[i]) top = Math.max(top, pY1[i]); else bot = Math.min(bot, pY0[i]);
        }
        float gm = (top + bot) / 2;
        return Math.max(lo, Math.min(hi, gm));
    }

    /**
     * Tunes the physics to this phone/game from what it sees: gravity from each free fall (a parabola fit), the
     * reel-in speed from each swing (how fast the tongue gets shorter).
     */
    private void learn(long ft, long t0) {
        int last = (hPos - 1 + HN) % HN;
        // a free fall that has lasted 0.2 s and is still going: fit y = a + b t + g/2 t^2 once per fall
        if (gameMode == SwingModel.FREE && modeSince != gDoneFor && ft - modeSince > 200 * MS) {
            int n = 0; double[] T = new double[HN], Y = new double[HN];
            for (int i = 1; i <= hCnt; i++) {
                int k = (hPos - i + HN) % HN;
                if (hT[k] < modeSince + 30 * MS) break;
                if (hMode[k] != SwingModel.FREE) break;
                T[n] = (hT[k] - ft) / 1e9; Y[n] = hY[k]; n++;
            }
            if (n >= 10) {
                double gg = quadCoef(T, Y, n) * 2 / u;
                if (gg > 700 && gg < 2200) {
                    gH[gN % 9] = (float) gg; gN++; g = SwingModel.median(gH, Math.min(gN, 9));
                    if (gN >= 3) m.g = g * u;
                    log(String.format(Locale.US, "%d fall: gravity %.0f (using %.0f)", (ft - t0) / MS, gg, m.g / u));
                }
            }
            gDoneFor = modeSince;
        }
        // a swing on a hook we can see, 0.15 s in: tongue length vs time
        if (gameMode == SwingModel.HOOK && modeSince != rhoDoneFor && ft - modeSince > 150 * MS && !Float.isNaN(hR[last])) {
            int n = 0; double sx = 0, sy = 0, sxx = 0, sxy = 0;
            for (int i = 1; i <= hCnt; i++) {
                int k = (hPos - i + HN) % HN;
                if (hT[k] < modeSince + 40 * MS) break;
                if (Float.isNaN(hR[k])) continue;
                double t = (hT[k] - ft) / 1e9;
                n++; sx += t; sy += hR[k]; sxx += t * t; sxy += t * hR[k];
            }
            double d = n * sxx - sx * sx;
            if (n >= 8 && Math.abs(d) > 1e-12) {
                double rr = -(n * sxy - sx * sy) / d / u;
                if (rr > 50 && rr < 400) {
                    rhoH[rhoN % 9] = (float) rr; rhoN++; rho = SwingModel.median(rhoH, Math.min(rhoN, 9));
                    if (rhoN >= 3) m.rho = rho * u;
                    log(String.format(Locale.US, "%d swing: reel-in %.0f px/s (using %.0f)", (ft - t0) / MS, rr, m.rho / u));
                }
            }
            rhoDoneFor = modeSince;
        }
    }

    /** Least-squares quadratic coefficient of y over t. */
    private static double quadCoef(double[] t, double[] y, int n) {
        double s0 = n, s1 = 0, s2 = 0, s3 = 0, s4 = 0, y0 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < n; i++) {
            double a = t[i], a2 = a * a;
            s1 += a; s2 += a2; s3 += a2 * a; s4 += a2 * a2; y0 += y[i]; y1 += a * y[i]; y2 += a2 * y[i];
        }
        // solve [[s4 s3 s2][s3 s2 s1][s2 s1 s0]] [c b a] = [y2 y1 y0]
        double[][] M = {{s4, s3, s2, y2}, {s3, s2, s1, y1}, {s2, s1, s0, y0}};
        for (int c = 0; c < 3; c++) {
            int p = c;
            for (int r = c + 1; r < 3; r++) if (Math.abs(M[r][c]) > Math.abs(M[p][c])) p = r;
            double[] tmp = M[c]; M[c] = M[p]; M[p] = tmp;
            if (Math.abs(M[c][c]) < 1e-15) return 0;
            for (int r = 0; r < 3; r++) if (r != c) { double f = M[r][c] / M[c][c]; for (int k = c; k < 4; k++) M[r][k] -= f * M[c][k]; }
        }
        return M[0][3] / M[0][0];
    }

    /** Slope of x (world) or y over the last `span` seconds; sameMode = only frames since the last mode change. */
    private float fitSlope(boolean xs, float span, boolean sameMode) {
        int n = 0; double st0 = 0, sx = 0, sy = 0, sxx = 0, sxy = 0;
        long tl = hT[(hPos - 1 + HN) % HN];
        for (int i = 1; i <= hCnt; i++) {
            int k = (hPos - i + HN) % HN;
            double t = (hT[k] - tl) / 1e9;
            if (-t > span) break;
            if (sameMode && hT[k] < modeSince) break;
            double v = xs ? hX[k] : hY[k];
            n++; sx += t; sy += v; sxx += t * t; sxy += t * v;
        }
        if (n < 3) return Float.NaN;
        double d = n * sxx - sx * sx;
        if (Math.abs(d) < 1e-12) return Float.NaN;
        if (!xs && n >= 3) {
            // y: fit with known gravity curvature (free fall): y - g t^2/2 is linear
            n = 0; sx = sy = sxx = sxy = 0;
            for (int i = 1; i <= hCnt; i++) {
                int k = (hPos - i + HN) % HN;
                double t = (hT[k] - tl) / 1e9;
                if (-t > Math.max(span, 0.06)) break;
                if (sameMode && hT[k] < modeSince) break;
                double v = hY[k] - (sameMode ? 0.5 * m.g * t * t : 0);
                n++; sx += t; sy += v; sxx += t * t; sxy += t * v;
            }
            if (n < 3) return Float.NaN;
            d = n * sxx - sx * sx;
            if (Math.abs(d) < 1e-12) return Float.NaN;
        }
        return (float) ((n * sxy - sx * sy) / d);
    }
}
