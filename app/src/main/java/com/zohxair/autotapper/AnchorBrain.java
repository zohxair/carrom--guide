package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Anchors: a black ball rolls along a yellow track with square corners. At each corner there is a red zone and a
 * navy anchor peg just outside the inner side of the bend. Holding in the red zone hooks a rope to the anchor; the
 * game reels the ball in to a fixed radius (~150 px on a 590-wide capture) and swings it round. Letting go sends it
 * straight off along the tangent.
 *
 * From the recording: hooking anywhere in the red zone works (rope 158–260 px at hook, always reeled to ~150). What
 * matters is the let-go: the ball leaves along the tangent, so we let go when the ball has swung to the point where
 * (ball − anchor) points the way the ball was travelling before the corner — then it leaves exactly along the next
 * stretch. The phone's delay is covered by letting go early by (swing speed × delay); the delay is learned from the
 * direction the ball actually leaves in.
 */
public abstract class AnchorBrain {
    abstract int px(int x, int y);
    int w, h;

    float sc() { return w / 590f; }

    // ---- what we see ----
    boolean seen; float bx, by;                 // ball centre
    int nA; final float[] ax = new float[16], ay = new float[16];
    float redFrac;                              // share of a ring round the ball that is red zone

    // ---- motion ----
    float vx, vy; boolean vOk;                 // ball velocity over the ground (capture px/s)
    double prevT = -1; float pbx, pby; int pnA; final float[] pax = new float[16], pay = new float[16];
    float camX, camY;

    // ---- state ----
    boolean held; double hookT = -1, relT = -9;
    float hx, hy;                               // hooked anchor (screen, tracked)
    int dirIn = 0;                              // travel direction before the corner, degrees (0, 90, 180, -90)
    int sense;                                  // +1 = swing angle increasing, -1 = decreasing
    float theta, omega;                         // swing angle (deg) and speed (deg/s)
    float lat = 0.07f;                          // phone delay (s), learned
    int turns, latN;
    // after a let-go: measure the direction the ball leaves in
    double exitT = -1; float exitWant; float exitOmega;
    float exSx, exSy; int exN;

    String state = "";
    final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() > 60000) log.delete(0, 20000); log.append(m).append('\n'); }

    static boolean dark(int c) { return (c >> 16 & 0xff) < 50 && (c >> 8 & 0xff) < 50 && (c & 0xff) < 50; }
    static boolean navy(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r < 60 && g > 35 && g < 92 && b > 95 && b < 152; }
    static boolean red(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 195 && g > 65 && g < 145 && b > 60 && b < 145 && r - g > 80; }

    /** The ball: the one round black blob in the play area. */
    boolean findBall() {
        int y0 = (int) (0.27f * h), y1 = (int) (0.97f * h);
        long sx = 0, sy = 0; int n = 0, minx = w, maxx = 0, miny = h, maxy = 0;
        for (int y = y0; y < y1; y += 2) for (int x = 0; x < w; x += 2) if (dark(px(x, y))) {
            n++; sx += x; sy += y; if (x < minx) minx = x; if (x > maxx) maxx = x; if (y < miny) miny = y; if (y > maxy) maxy = y;
        }
        float s = sc(), d = 38 * s;
        if (n < 0.12f * d * d || n > 0.5f * d * d) return false;
        int bw = maxx - minx, bh = maxy - miny;
        if (bw < 0.6f * d || bw > 1.5f * d || bh < 0.6f * d || bh > 1.5f * d) return false;
        bx = sx / (float) n; by = sy / (float) n;
        return true;
    }

    // coarse grid for anchor blobs
    private boolean[] grid; private int[] stack; private int gw, gh;
    void findAnchors() {
        int st = Math.max(2, Math.round(3 * sc()));
        gw = w / st; gh = h / st;
        if (grid == null || grid.length != gw * gh) { grid = new boolean[gw * gh]; stack = new int[gw * gh]; }
        int gy0 = (int) (0.25f * h) / st;
        for (int gy = 0; gy < gh; gy++) for (int gx = 0; gx < gw; gx++) grid[gy * gw + gx] = gy >= gy0 && navy(px(gx * st, gy * st));
        nA = 0;
        float d = 49 * sc() / st;
        for (int i = 0; i < grid.length; i++) if (grid[i]) {
            int sp = 0; stack[sp++] = i; grid[i] = false;
            int cnt = 0, mnx = gw, mxx = 0, mny = gh, mxy = 0; long sx = 0, sy = 0;
            while (sp > 0) {
                int c = stack[--sp]; int cx = c % gw, cy = c / gw;
                cnt++; sx += cx; sy += cy; if (cx < mnx) mnx = cx; if (cx > mxx) mxx = cx; if (cy < mny) mny = cy; if (cy > mxy) mxy = cy;
                if (cx > 0 && grid[c - 1]) { grid[c - 1] = false; stack[sp++] = c - 1; }
                if (cx < gw - 1 && grid[c + 1]) { grid[c + 1] = false; stack[sp++] = c + 1; }
                if (cy > 0 && grid[c - gw]) { grid[c - gw] = false; stack[sp++] = c - gw; }
                if (cy < gh - 1 && grid[c + gw]) { grid[c + gw] = false; stack[sp++] = c + gw; }
            }
            float bw = mxx - mnx + 1, bh = mxy - mny + 1;
            if (bw < 0.6f * d || bw > 1.45f * d || bh < 0.6f * d || bh > 1.45f * d) continue;
            if (cnt < 0.5f * bw * bh) continue;
            if (nA < ax.length) { ax[nA] = (sx / (float) cnt + 0.5f) * st; ay[nA] = (sy / (float) cnt + 0.5f) * st; nA++; }
        }
    }

    float ringRed() {
        float r = 27 * sc(); int red = 0, n = 0;
        for (int k = 0; k < 24; k++) {
            double a = k * Math.PI / 12;
            int x = Math.round(bx + r * (float) Math.cos(a)), y = Math.round(by + r * (float) Math.sin(a));
            if (x < 0 || y < 0 || x >= w || y >= h) continue;
            n++; if (red(px(x, y))) red++;
        }
        return n == 0 ? 0 : red / (float) n;
    }

    static float wrap(float a) { while (a > 180) a -= 360; while (a <= -180) a += 360; return a; }
    static int axisOf(float ang) { return Math.round(ang / 90f) * 90 == -180 ? 180 : Math.round(ang / 90f) * 90; }

    int nearestAnchor(float x, float y, float maxD) {
        int best = -1; float bd = maxD * maxD;
        for (int i = 0; i < nA; i++) { float dx = ax[i] - x, dy = ay[i] - y, dd = dx * dx + dy * dy; if (dd < bd) { bd = dd; best = i; } }
        return best;
    }

    /** One frame. Returns +1 to press, −1 to release, 0 nothing. */
    int onFrame(double t) {
        seen = findBall();
        if (!seen) { state = "no ball"; prevT = -1; return 0; }
        findAnchors();
        // camera motion = how the anchors moved on screen; ball over the ground = ball motion − camera motion
        if (prevT > 0 && t - prevT > 0.004 && t - prevT < 0.15) {
            float sxm = 0, sym = 0; int m = 0;
            for (int i = 0; i < nA; i++) {
                int best = -1; float bd = (30 * sc()) * (30 * sc());
                for (int j = 0; j < pnA; j++) { float dx = ax[i] - pax[j], dy = ay[i] - pay[j], dd = dx * dx + dy * dy; if (dd < bd) { bd = dd; best = j; } }
                if (best >= 0) { sxm += ax[i] - pax[best]; sym += ay[i] - pay[best]; m++; }
            }
            if (m > 0) {
                float dt = (float) (t - prevT);
                float nvx = ((bx - pbx) - sxm / m) / dt, nvy = ((by - pby) - sym / m) / dt;
                float k = vOk ? 0.35f : 1f;
                vx += k * (nvx - vx); vy += k * (nvy - vy); vOk = true;
            }
        }
        pbx = bx; pby = by; prevT = t; pnA = nA; System.arraycopy(ax, 0, pax, 0, nA); System.arraycopy(ay, 0, pay, 0, nA);
        redFrac = ringRed();
        float s = sc(), speed = (float) Math.hypot(vx, vy);

        // learn the delay from the direction the ball actually leaves in
        if (exitT > 0 && !held) {
            double dtx = t - exitT;
            if (dtx > 0.12 && dtx < 0.40 && vOk && speed > 120 * s) { exSx += vx; exSy += vy; exN++; }
            if (dtx >= 0.40) {
                if (exN >= 4 && Math.abs(exitOmega) > 40) {
                    float got = (float) Math.toDegrees(Math.atan2(exSy, exSx));
                    float late = sense * wrap(got - exitWant);           // + = we let go too late
                    if (Math.abs(late) < 30) {
                        lat = Math.max(0f, Math.min(0.25f, lat - 0.5f * late / Math.abs(exitOmega)));
                        latN++;
                        log(String.format(Locale.US, "%.2f left at %.0f° (wanted %.0f°, %+.0f° late) → delay %.0f ms", t, got, exitWant, late, lat * 1000));
                    }
                }
                exitT = -1;
            }
        }

        int act = 0;
        if (!held) {
            int ai = nearestAnchor(bx, by, 320 * s);
            if (ai >= 0 && redFrac >= 0.3f && t - relT > 0.25 && vOk && speed > 80 * s) {
                float rx = ax[ai] - bx, ry = ay[ai] - by;
                if (rx * vx + ry * vy > 0) {                        // the anchor is still ahead of us
                    hx = ax[ai]; hy = ay[ai];
                    dirIn = axisOf((float) Math.toDegrees(Math.atan2(vy, vx)));
                    float cross = vx * ry - vy * rx;
                    sense = cross > 0 ? 1 : -1;
                    theta = (float) Math.toDegrees(Math.atan2(by - hy, bx - hx));
                    omega = 0; held = true; hookT = t; act = 1; turns++;
                    log(String.format(Locale.US, "%.2f HOOK rope %.0f, going %d°, swing %s, red %.2f", t, Math.hypot(rx, ry) / s, dirIn, sense > 0 ? "+" : "-", redFrac));
                }
            }
        } else {
            int ai = nearestAnchor(hx, hy, 60 * s);
            if (ai >= 0) { hx = ax[ai]; hy = ay[ai]; }
            float th = (float) Math.toDegrees(Math.atan2(by - hy, bx - hx));
            float dth = wrap(th - theta);
            if (t - hookT > 0.03 && Math.abs(dth) < 40) {
                float om = dth / (float) Math.max(0.005, t - lastT);
                omega = omega == 0 ? om : omega + 0.3f * (om - omega);
            }
            theta = th;
            float remaining = sense * wrap(dirIn - th);             // degrees still to swing
            float lead = Math.abs(omega) * lat + 1.5f;
            boolean go = t - hookT > 0.12 && (remaining <= lead || remaining < -40);
            if (t - hookT > 3.0) go = true;
            if (go) {
                held = false; relT = t; act = -1;
                exitT = t; exitWant = wrap(dirIn + sense * 90); exitOmega = omega; exSx = exSy = 0; exN = 0;
                log(String.format(Locale.US, "%.2f LET GO at %.0f° (target %d°, lead %.1f°, swing %.0f°/s)", t, th, dirIn, lead, omega));
            }
        }
        lastT = t;
        state = String.format(Locale.US, "%s  red %.0f%%  v %.0f  delay %.0fms  turns %d", held ? "swinging" : "rolling", redFrac * 100, speed / s, lat * 1000, turns);
        return act;
    }
    double lastT;

    void reset() { held = false; hookT = -1; relT = -9; exitT = -1; vOk = false; prevT = -1; turns = 0; }
}
