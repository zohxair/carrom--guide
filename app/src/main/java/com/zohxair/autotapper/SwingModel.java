package com.zohxair.autotapper;

/**
 * Tongue Swing physics as measured from a recording (lengths in capture pixels for a 540-wide capture, scaled by
 * {@code u}), plus a planner that tries thousands of hold/release timings a second ahead and keeps the one that
 * stays furthest from every barrier.
 *
 * Measured: the game moves it forward at a steady speed (rising slowly over the game); up/down is gravity
 * (~1250 px/s^2); holding shoots the tongue up-forward and it hooks the ceiling ~153 px ahead ~30 ms later; while
 * hooked the tongue reels in at ~155 px/s and holds it on a circle round the hook; releasing lets go.
 */
public class SwingModel {
    // learned / scaled parameters
    float g = 1250f, rho = 155f, dh = 153f, tau = 0.030f, rc = 25f;
    float lat = 0.060f;               // command sent -> game reacts, in frame-time terms
    float ceilY, floorY;              // play area (centre of the chameleon can't go past these +-rc)
    float u = 1f;

    // obstacles (screen/world coords at plan time; world is static, the camera is irrelevant for planning)
    static final int MAXP = 16;
    final float[] px0 = new float[MAXP], px1 = new float[MAXP], py0 = new float[MAXP], py1 = new float[MAXP];
    final boolean[] ptop = new boolean[MAXP];
    int np = 0;

    void clearPillars() { np = 0; }
    void addPillar(float x0, float x1, float y0, float y1, boolean top) {
        if (np >= MAXP) return;
        px0[np] = x0; px1[np] = x1; py0[np] = y0; py1[np] = y1; ptop[np] = top; np++;
    }

    // ---------- simulation state ----------
    static final int FREE = 0, SHOOT = 1, HOOK = 2;
    static final class S {
        float x, y, vx, vy, hx, hy, r, shootLeft;
        int mode;
        boolean onBarrier;
        void set(S o) { onBarrier = o.onBarrier; x = o.x; y = o.y; vx = o.vx; vy = o.vy; hx = o.hx; hy = o.hy; r = o.r; shootLeft = o.shootLeft; mode = o.mode; }
    }

    /** Where the tongue hooks when it attaches with the chameleon at (x,y): the ceiling dh ahead, or a hanging barrier's end. */
    void hookPoint(S s) {
        float hx = s.x + dh, hy = ceilY;
        // the tongue runs from (x,y) to (hx,ceil): if it meets a hanging barrier first it sticks to its lower end
        for (int i = 0; i < np; i++) {
            if (!ptop[i]) continue;
            float yb = py1[i];
            if (yb >= s.y) continue;
            float t = (s.y - yb) / (s.y - ceilY);                    // fraction along the tongue where it is at height yb
            float xa = s.x + (hx - s.x) * t;
            if (xa >= px0[i] - 2 && xa <= px1[i] + 2) { if (yb > hy) { hy = yb; hx = xa; } }
            else if (hx >= px0[i] && hx <= px1[i]) { if (yb > hy) { hy = yb; } }
        }
        s.hx = hx; s.hy = hy;
        s.r = (float) Math.hypot(s.x - hx, s.y - hy);
    }

    /**
     * One step. press = the game currently sees the finger down. The game moves the chameleon forward at its own
     * steady speed (measured: straight-line x within a few px), so only the height is physics: gravity, and while
     * hooked the tongue (reeling in) won't let it get further than r from the hook.
     */
    void step(S s, boolean press, float dt) {
        if (!press) { s.mode = FREE; }
        else if (s.mode == FREE) { s.mode = SHOOT; s.shootLeft = tau; }
        if (s.mode == SHOOT) {
            s.shootLeft -= dt;
            if (s.shootLeft <= 0) { s.mode = HOOK; hookPoint(s); if (s.hy > ceilY + 3) s.onBarrier = true; }
        }
        float y0 = s.y;
        s.vy += g * dt;
        s.x += s.vx * dt; s.y += s.vy * dt;
        if (s.mode == HOOK) {
            s.r = Math.max(30f * u, s.r - rho * dt);
            float dx = s.x - s.hx, dy = s.y - s.hy;
            if (dx * dx + dy * dy > s.r * s.r) {
                float q = s.r * s.r - dx * dx;
                s.y = s.hy + (q > 0 ? (float) Math.sqrt(q) : 0f);
                s.vy = (s.y - y0) / dt;
            }
        }
    }

    /** Distance from the chameleon's centre to the nearest thing it may not touch, minus its radius (<0 = crash). */
    float clearance(float x, float y) {
        float c = Math.min(y - ceilY, floorY - y) - rc;
        for (int i = 0; i < np; i++) {
            float dx = x < px0[i] ? px0[i] - x : (x > px1[i] ? x - px1[i] : 0);
            float dy = y < py0[i] ? py0[i] - y : (y > py1[i] ? y - py1[i] : 0);
            float d = (float) Math.sqrt(dx * dx + dy * dy) - rc;
            if (d < c) c = d;
        }
        return c;
    }

    // ---------- planner ----------
    static final float DT = 0.01f, H = 1.0f, MARGIN = 90f;
    static final int STEPS = (int) (H / DT + 0.5f);
    static final float[] FIRST = new float[22];           // decision delays for the first switch (s)
    static final float[] GAPS = {0.06f, 0.10f, 0.15f, 0.21f, 0.28f, 0.36f, 0.46f, 0.60f};
    static final float[] GAPS3 = {0.08f, 0.16f, 0.26f, 0.40f, 0.60f};
    static { for (int i = 0; i < FIRST.length; i++) FIRST[i] = i * 0.025f; }

    // result
    float bestCost, bestFirst, bestMinClear;
    int plansTried;
    float midY;
    float visX = 540f;           // right edge of what the screen shows
    float hz = 1f;
    boolean coarse = false;      // slow phone: fewer timings far ahead

    private final S tmp = new S(), a = new S(), b = new S(), c = new S();

    /**
     * Plan from state s0 (time 0 = the frame). curPress = what the game will see until our next command lands;
     * pendingAt = if >= 0, time at which an already-sent toggle lands (then the game sees !curPress).
     * decideDelay = time from the frame to when a command sent now lands.
     * Returns true if switching right now is best.
     */
    boolean plan(S s0, boolean curPress, float pendingAt, float decideDelay) {
        // only plan as far as the screen shows (barriers beyond it are unknown), at least ~0.45 s
        hz = Math.max(0.45f, Math.min(1.0f, (visX - s0.x) / Math.max(100f * u, s0.vx) + 0.12f));
        bestCost = Float.MAX_VALUE; bestFirst = 99; plansTried = 0; bestMinClear = 0;
        boolean pressAfterPending = pendingAt >= 0 ? !curPress : curPress;
        // option: no switch at all, and switches with first decision at FIRST[i]
        for (int i = -1; i < FIRST.length; i += (coarse && i >= 2) ? 2 : 1) {
            float t1 = i < 0 ? 99f : decideDelay + FIRST[i];
            if (pendingAt >= 0 && t1 < pendingAt + 0.02f && i >= 0) t1 = Math.max(t1, pendingAt + 0.02f);
            if (i >= 0 && t1 > hz) break;
            evalTree(s0, curPress, pendingAt, pressAfterPending, t1, i < 0 ? -1 : FIRST[i]);
        }
        return bestFirst == 0f;
    }

    private void evalTree(S s0, boolean curPress, float pendingAt, boolean p1, float t1, float first) {
        // simulate to t1 (or hz) with the current press timeline
        a.set(s0);
        float t = 0, minC = 1e9f, soft = 0;
        int k = 0;
        boolean dead = false;
        float deadT = 0;
        while (t < Math.min(t1, hz) - 1e-6f) {
            boolean pr = (pendingAt >= 0 && t >= pendingAt) ? p1 : curPress;
            step(a, pr, DT); t += DT; k++;
            float cl = clear(a);
            if (cl < minC) minC = cl;
            if (cl < 0) { dead = true; deadT = t; break; }
            soft += softPen(cl);
        }
        if (dead || t1 >= hz) { score(a, dead, deadT, minC, soft, first, t1 >= hz ? 0 : 1, p1); return; }
        boolean p2 = !p1;     // after the first switch
        for (int j = -1; j < GAPS.length; j++) {
            float t2 = j < 0 ? 99f : t1 + GAPS[j];
            if (j >= 0 && t2 > hz) break;
            b.set(a);
            float tb = t, mb = minC, sb = soft;
            boolean db = false; float dtb = 0;
            while (tb < Math.min(t2, hz) - 1e-6f) {
                step(b, p2, DT); tb += DT;
                float cl = clear(b);
                if (cl < mb) mb = cl;
                if (cl < 0) { db = true; dtb = tb; break; }
                sb += softPen(cl);
            }
            if (db || t2 >= hz) { score(b, db, dtb, mb, sb, first, j < 0 ? 1 : 2, p2); continue; }
            boolean p3 = !p2;
            for (int q = -1; q < GAPS3.length; q++) {
                float t3 = q < 0 ? 99f : t2 + GAPS3[q];
                if (q >= 0 && t3 > hz) break;
                c.set(b);
                float tc = tb, mc = mb, sc = sb;
                boolean dc = false; float dtc = 0;
                while (tc < hz - 1e-6f) {
                    boolean pr = tc >= t3 ? !p3 : p3;
                    step(c, pr, DT); tc += DT;
                    float cl = clear(c);
                    if (cl < mc) mc = cl;
                    if (cl < 0) { dc = true; dtc = tc; break; }
                    sc += softPen(cl);
                }
                score(c, dc, dtc, mc, sc, first, q < 0 ? 2 : 3, tc >= t3 ? !p3 : p3);
            }
        }
    }

    /** Clearance for a simulated state, with states the model can't be trusted in counted as a crash. */
    private float clear(S s) {
        float c = clearance(s.x, s.y);
        if (s.mode == HOOK) {
            float dx = s.x - s.hx;
            if (dx > 0 && dx * dx > 0.75f * s.r * s.r) return Math.min(c, -1f);   // swung far past the hook
        }
        return c;
    }

    private float softPen(float cl) {
        float m = 45f * u;
        if (cl >= m) return 0;
        float e = (m - cl) / u;
        return e * e * 0.002f;
    }

    private void score(S e, boolean dead, float deadT, float minC, float soft, float first, int switches, boolean endPress) {
        plansTried++;
        float cost;
        if (dead) cost = 1e5f + 1e4f * (hz - deadT);
        else {
            float dy = (e.y - midY) / u;
            float mc = Math.min(MARGIN, minC / u);
            cost = soft + (MARGIN - mc) * 0.6f + 0.0025f * dy * dy + 0.00006f * (e.vy / u) * (e.vy / u) + 0.6f * switches;
            if (e.onBarrier) cost += 300f;                                  // hooked a hanging barrier: untested
            if (e.mode == HOOK && e.r < 140 * u) cost += (140 * u - e.r) / u * 0.3f;   // reeled in close to the ceiling
        }
        if (cost < bestCost) { bestCost = cost; bestFirst = first; bestMinClear = minC; }
    }

    static float median(float[] a, int n) {
        if (n <= 0) return 0;
        float[] c = java.util.Arrays.copyOf(a, n); java.util.Arrays.sort(c); return c[n / 2];
    }
}
