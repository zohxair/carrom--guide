package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Plays Chicken Up! (no Android classes, so it can be tested on recordings and in a simulator).
 *
 * Measured from a recording: every tap throws the chicken up at 0.761 screen widths/s (gravity 1.933) and to the tapped side:
 * sideways speed = 0.254 x the old one + 0.398 to that side, fading by 1.54/s. It dies when it comes within about 0.047 of a wall's rim.
 * Every frame: find the chicken (white body, black tail) and both walls, predict the chicken through the taps that are still on
 * their way, then search all sensible tap sequences for the next 1.3 s and send the first tap of the safest one.
 */
class ChickBrain {
    static final int NONE = 0, LEFT = 1, RIGHT = 2;
    int w = 540, h = 1170;
    byte[] buf; int rs, ps = 4;                                                       // the picture: r, g, b, a per pixel
    int px(int x, int y) { int o = y * rs + x * ps; return (buf[o] & 255) << 16 | (buf[o + 1] & 255) << 8 | buf[o + 2] & 255; }

    static final float V0 = 0.761f, G = 1.933f, DRAG = 1.54f, KEEP = 0.254f, PUSH = 0.398f, OFF = 0.0039f, RAD = 0.047f, METRE = 0.0526f;
    private static final int RS = 3;                                                  // every third row is read

    // ---- what it sees
    boolean seen; float cx, cy; int face;                                             // chicken: middle of its body, side it looks to
    int top; float[] L = new float[1], R = new float[1], Lc = new float[1], Rc = new float[1]; // walls per read row; the same grown by the chicken's size
    private boolean[] text = new boolean[1]; int gRef = 163, obstacles; private final float[][] ob = new float[24][5];
    // ---- what it knows
    float x, vx, vy, lat = 0.065f, cost, clear, width; boolean started, swapped; double startT = -1, lastT = -1; float climbed; int taps, lost, flips;
    private final double[] tT = new double[16], tE = new double[16]; private final int[] tD = new int[16], tS = new int[16]; private int tn;        // taps: time sent, side, 0 on its way / 1 done / 2 confirmed
    private float bx, bvx, bvy, hvx, firstX = Float.NaN; private int bFace; private double bT; private int bI = -1; private double lastSeen = -1, stillT = -1, goneT = -1; private float pcx, pcy, pl; private int seenRun, moveRun, wrong, right, prevFace; private double faceT;
    String obit = ""; final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() < 60000) log.append(String.format(Locale.US, "%.3f %s\n", lastT - Math.max(0, startT), m)); }

    void reset() {
        seen = started = false; startT = lastT = lastSeen = stillT = goneT = -1; tn = 0; bI = -1; seenRun = moveRun = 0; taps = lost = 0; climbed = 0; obit = ""; log.setLength(0); prevFace = 0; firstX = Float.NaN; vx = vy = 0; wrong = right = 0;
    }

    static int r(int c) { return c >> 16 & 255; } static int g(int c) { return c >> 8 & 255; } static int b(int c) { return c & 255; }
    private boolean road(int c) { int gg = g(c); return gg * 1000 > gRef * 755 && gg > r(c) + 18 && gg > b(c) + 30; }
    private static boolean white(int c) { return r(c) > 232 && g(c) > 232 && b(c) > 232; }
    private static boolean cream(int c) { return r(c) > 238 && g(c) > 222 && b(c) > 190 && r(c) - b(c) > 11 && r(c) - b(c) < 60; }

    // ------------------------------------------------------------------ eyes
    private float white(float mx, float my, float rad, float[] out) {
        int x0 = Math.max(0, (int) (mx - rad)), x1 = Math.min(w - 1, (int) (mx + rad)), y0 = Math.max(0, (int) (my - rad)), y1 = Math.min(h - 1, (int) (my + rad)); long sx = 0, sy = 0; int n = 0;
        final byte[] p = buf; for (int y = y0; y <= y1; y++) for (int xx = x0, o = y * rs + x0 * ps; xx <= x1; xx++, o += ps) if ((p[o] & 255) > 232 && (p[o + 1] & 255) > 232 && (p[o + 2] & 255) > 232) { sx += xx; sy += y; n++; }
        if (n > 0) { out[0] = sx / (float) n; out[1] = sy / (float) n; } return n;
    }
    private final float[] m2 = new float[2];
    boolean findChicken(double t) {
        float u = w / 540f, need = 170 * u * u; float mx = cx, my = cy; boolean ok = false;
        if (lastSeen > 0 && t - lastSeen < 0.25) {
            float n = white(mx, my, 34 * u, m2); if (n > 40 * u * u) { for (int k = 0; k < 3; k++) { mx = m2[0]; my = m2[1]; n = white(mx, my, 21 * u, m2); if (n < 40 * u * u) break; } mx = m2[0]; my = m2[1]; ok = n > need && n < 900 * u * u; }
        }
        if (!ok) {                                                                    // look everywhere: the densest white patch
            int st = Math.max(3, Math.round(6 * u)), bn = 0; float bx = 0, by = 0;
            for (int y = Math.round(0.42f * h); y < 0.93f * h; y += st * 2) for (int xx = st; xx < w - st; xx += st * 2) { if (!white(px(xx, y))) continue; int n = 0; for (int q = -3; q <= 3; q++) for (int p = -3; p <= 3; p++) { int a = xx + p * st, e = y + q * st; if (a >= 0 && e >= 0 && a < w && e < h && white(px(a, e))) n++; } if (n > bn) { bn = n; bx = xx; by = y; } }
            if (bn < 7) return false; float n = white(bx, by, 26 * u, m2); for (int k = 0; k < 4 && n > 0; k++) { mx = m2[0]; my = m2[1]; n = white(mx, my, 21 * u, m2); } if (n < need || n > 900 * u * u) return false; mx = m2[0]; my = m2[1];
            // a chicken is a white ball with a black outline on green, not a panel or a letter
            int dark = 0, green = 0; for (int k = 0; k < 24; k++) { double a = k * Math.PI / 12; boolean dk = false; for (int q = 17; q <= 27; q++) { int c = at(mx + q * u * Math.cos(a), my + q * u * Math.sin(a)); if (Math.max(r(c), Math.max(g(c), b(c))) < 95) dk = true; } if (dk) dark++; int c = at(mx + 40 * u * Math.cos(a), my + 40 * u * Math.sin(a)); if (g(c) > r(c) + 15 && g(c) > b(c) + 25) green++; }
            if (dark < 13 || green < 8) return false;
        }
        cx = mx; cy = my; int l = 0, rr = 0;
        for (int y = Math.round(cy - 25 * u); y < cy + 12 * u; y++) for (int q = Math.round(17 * u); q < 32 * u; q++) { if (y < 0 || y >= h) continue; if (cx - q >= 0 && dark(px((int) (cx - q), y))) l++; if (cx + q < w && dark(px((int) (cx + q), y))) rr++; }
        face = rr - l > 25 * u * u ? -1 : l - rr > 25 * u * u ? 1 : 0; return true;
    }
    private int at(double xx, double y) { return px(Math.max(0, Math.min(w - 1, (int) Math.round(xx))), Math.max(0, Math.min(h - 1, (int) Math.round(y)))); }
    private static boolean dark(int c) { return r(c) < 75 && g(c) < 75 && b(c) < 85 && b(c) >= r(c) - 4; }

    /** Both walls per row, looking from the outside in, so nothing on the path (feathers, flowers, the score) gets in the way. */
    boolean readWalls() {
        float u = w / 540f; int n = h / RS + 1; if (L.length != n) { L = new float[n]; R = new float[n]; Lc = new float[n]; Rc = new float[n]; text = new boolean[n]; }
        // colour of the path: middle value above the chicken
        int[] hist = new int[256]; int cnt = 0; for (int y = Math.round(cy - 190 * u); y < cy - 45 * u; y += 6) for (int q = -30; q <= 30; q += 6) { int c = at(cx + q * u, y); if (g(c) > r(c) + 18 && g(c) > b(c) + 30 && g(c) > 90) { hist[g(c)]++; cnt++; } }
        if (cnt > 40) { int s = 0, k = 0; while (s < cnt / 2) s += hist[k++]; gRef += Math.round(0.3f * (k - 1 - gRef)); if (Math.abs(k - 1 - gRef) > 20) gRef = k - 1; }
        // the panel's top edge: green all the way to the sides above it
        int e0 = Math.round(0.06f * w), e1 = w - 1 - e0; top = Math.round(0.12f * h); for (int y = Math.round(cy - 120 * u); y > 0.12f * h; y -= 2) { if (road(px(e0, y)) && road(px(e1, y)) && road(px(e0, y - 4)) && road(px(e1, y - 4))) { top = y + 4; break; } }
        int jt = top / RS + 2, jb = Math.min(n - 1, Math.round((cy + 70 * u) / RS)); int good = 0; Arrays.fill(text, false);
        for (int j = jt; j <= jb; j++) {
            int y = Math.min(h - 1, j * RS); L[j] = R[j] = Float.NaN;
            int a0 = 0, a1 = w - 1; if (y < top + 55 * u) { while (a0 < w / 5 && road(px(a0, y))) a0++; while (a1 > w * 4 / 5 && road(px(a1, y))) a1--; if (a0 >= w / 5) a0 = 0; if (a1 <= w * 4 / 5) a1 = w - 1; }   // the panel's rounded corners are green too
            int e = edge(y, a0, 1); if (e >= 0) L[j] = e; e = edge(y, a1, -1); if (e >= 0) R[j] = e;
            if (R[j] - L[j] < 60 * u) L[j] = R[j] = Float.NaN;
            if (Math.abs(y - cy) < 36 * u) { if (L[j] > cx - 27 * u) L[j] = Float.NaN; if (R[j] < cx + 27 * u) R[j] = Float.NaN; }   // the chicken hides the wall here
            if (y < cy - 200 * u) { int k = creamCount(y); if (k > 7) for (int q = Math.max(jt, j - 2); q <= Math.min(jb, j + 6); q++) text[q] = true; }
            if (L[j] == L[j] || R[j] == R[j]) good++;
        }
        if (good < 40) return false;
        for (int s = 0; s < 2; s++) {                                                 // score rows and gaps: straight line between the rows around them, unless the reading agrees with it
            float[] A = s == 0 ? L : R; int prev = -1;
            for (int j = jt; j <= jb + 1; j++) {
                if (j <= jb && (A[j] != A[j] || text[j])) continue; int a = prev, e = j; if (e - a > 1) for (int k = Math.max(jt, a + 1); k < e && k <= jb; k++) { float v = a < jt ? A[Math.min(jb, e)] : e > jb ? A[a] : A[a] + (A[e] - A[a]) * (k - a) / (e - a); if (A[k] != A[k] || Math.abs(A[k] - v) > 13 * u) A[k] = v; }
                prev = j;
            }
            for (int j = jt + 1; j < jb; j++) { float a = A[j - 1], c = A[j], e = A[j + 1]; if (c > Math.max(a, e) + 3 * u || c < Math.min(a, e) - 3 * u) A[j] = (a + e) / 2; }   // single odd rows
        }
        grow(jt, jb);
        // anything solid standing on the path
        obstacles = 0; for (int j = jt; j * RS < cy - 45 * u; j++) {
            if (text[j]) continue; int y = j * RS, run = 0, x0 = Math.round(L[j] + 10 * u), x1 = Math.min(w - 1, (int) (R[j] - 9 * u)), st = 3 * ps; final byte[] p = buf; final int th = gRef * 755 / 1000; if (x0 < 0) continue;
            for (int xx = x0, o = y * rs + x0 * ps; xx <= x1; xx += 3, o += st) {
                int rr = p[o] & 255, gg = p[o + 1] & 255, bb = p[o + 2] & 255; boolean so = xx + 3 <= x1 && !(gg > th && gg > rr + 18 && gg > bb + 30) && !(rr > 145 && gg > 145) && !(rr > 195 && gg > 160); if (so) { run++; continue; }
                if (run * 3 >= 13 * u) addObstacle(xx - run * 3, xx, y); run = 0; }
        }
        int k = 0; for (int q = 0; q < obstacles; q++) if (ob[q][4] >= 5) { if (k != q) System.arraycopy(ob[q], 0, ob[k], 0, 5); k++; } obstacles = k;
        return true;
    }
    /** From x on in direction d: where the path's green begins (4 green pixels in a row), or -1. */
    private int edge(int y, int x, int d) {
        final byte[] p = buf; final int th = gRef * 755 / 1000, st = 2 * d * ps, row = y * rs; int run = 0;
        for (int xx = x, o = row + x * ps; xx >= 0 && xx < w; xx += 2 * d, o += st) {                       // every second pixel first
            int gg = p[o + 1] & 255; if (gg > th && gg > (p[o] & 255) + 18 && gg > (p[o + 2] & 255) + 30) { if (++run >= 2) { int a = xx - 2 * d; int b = a - d; if (b >= 0 && b < w && road(px(b, y))) a = b; if (a + 3 * d >= 0 && a + 3 * d < w && road(px(a + d, y)) && road(px(a + 3 * d, y))) return a; run = 1; } } else run = 0;
        }
        return -1;
    }
    private int creamCount(int y) {
        final byte[] p = buf; int k = 0, x0 = Math.round(0.1f * w), x1 = Math.round(0.9f * w), st = 3 * ps; for (int xx = x0, o = y * rs + x0 * ps; xx < x1; xx += 3, o += st) { int rr = p[o] & 255; if (rr > 238) { int gg = p[o + 1] & 255, bb = p[o + 2] & 255; if (gg > 222 && bb > 190 && rr - bb > 11 && rr - bb < 60) k++; } }
        return k * 3 / 2;
    }
    /** The walls moved in by the chicken's round body: its middle has to stay between Lc and Rc. */
    void grow(int jt, int jb) {
        for (int j = 0; j < jt; j++) { L[j] = L[jt]; R[j] = R[jt]; }
        int n = L.length, kr = Math.round(RAD * w / RS); float rad = RAD * w; for (int j = 0; j <= jb; j++) { float a = -1e9f, e = 1e9f; for (int k = -kr; k <= kr; k++) { int q = Math.max(0, Math.min(jb, j + k)); float d = (float) Math.sqrt(Math.max(0, rad * rad - (float) k * k * RS * RS)); a = Math.max(a, L[q] + d); e = Math.min(e, R[q] - d); } Lc[j] = a; Rc[j] = e; }
        for (int j = jb + 1; j < n; j++) { L[j] = L[jb]; R[j] = R[jb]; Lc[j] = Lc[jb]; Rc[j] = Rc[jb]; }
    }
    private void addObstacle(float a, float e, float y) {
        for (int q = 0; q < obstacles; q++) if (y - ob[q][3] < 10 && a < ob[q][1] + 4 && e > ob[q][0] - 4) { ob[q][0] = Math.min(ob[q][0], a); ob[q][1] = Math.max(ob[q][1], e); ob[q][3] = y; ob[q][4]++; return; }
        if (obstacles < ob.length) { float[] o = ob[obstacles++]; o[0] = a; o[1] = e; o[2] = o[3] = y; o[4] = 1; }
    }
    /** How much room is left around the chicken at (x, y); below 0 it touches something. */
    private float room(float xx, float y) {
        int j = (int) (y * (1f / RS) + 0.5f); if (j < 0) j = 0; else if (j >= Lc.length) j = Lc.length - 1; float c = xx - Lc[j], c2 = Rc[j] - xx; if (c2 < c) c = c2; if (obstacles == 0) return c;
        for (int q = 0; q < obstacles; q++) { float dx = Math.max(0, Math.max(ob[q][0] - xx, xx - ob[q][1])), dy = Math.max(0, Math.max(ob[q][2] - y, y - ob[q][3])); c = Math.min(c, (float) Math.sqrt(dx * dx + dy * dy) - RAD * w); }
        return c;
    }

    // ------------------------------------------------------------------ one frame
    /** t: when the picture was taken, now: when a tap sent for it would leave. */
    int onFrame(double t, double now) {
        double dt = lastT < 0 ? 0 : Math.max(0, Math.min(0.25, t - lastT)); float u = w / 540f; if (lastT >= 0 && t <= lastT) return NONE;
        lastT = t; if (startT > 0) { step(t - dt, t); climbed += Math.max(0, vy) * dt; }
        boolean ok = findChicken(t) && readWalls(); seen = ok;
        if (!ok) { seenRun = 0; if (startT > 0) { if (goneT < 0) goneT = t; if (t - goneT > 0.6) { obit = "the chicken is gone"; return NONE; } } if (startT < 0 || t - lastSeen > 0.12) return NONE; }
        else { goneT = -1; seenRun++; lastSeen = t; observe(t, (float) Math.max(0.004, dt)); }
        if (seenRun < 5 && startT < 0) { x = cx; return NONE; }
        // standing still: before the start, or after the crash
        if (ok) { int j = Math.max(0, Math.min(L.length - 1, Math.round((cy - 90 * u) / RS))); boolean still = Math.abs(cx - pcx) < 0.7f * u && Math.abs(cy - pcy) < 0.7f * u && Math.abs(L[j] - pl) < 1.6f * u; pcx = cx; pcy = cy; pl = L[j]; if (!still) { stillT = -1; moveRun++; } else { moveRun = 0; if (stillT < 0) stillT = t; } }
        boolean rest = stillT > 0 && t - stillT > 0.22;
        if (startT < 0) { x = cx; if (!rest && moveRun < 6) return NONE; startT = t; started = !rest;   // first be sure whether the round is already running
            log(String.format(Locale.US, "chicken at %.0f,%.0f, path %.0f wide, panel top %d", cx, cy, R[Math.round(cy / RS)] - L[Math.round(cy / RS)], top)); }
        if (rest && started && climbed > 4 * METRE * w && t - stillT > 0.35) { obit = "hit the wall"; return NONE; }
        if (rest && (!started || climbed <= 4 * METRE * w)) {                          // waiting for the first tap
            started = false; vx = vy = 0; climbed = 0; x = cx; if (tn > 0 && now - tT[(tn - 1) & 15] < 0.45) return NONE; tn = 0; int a = plan(t, now, true); firstX = cx; return send(a, now);
        }
        if (!started && !rest) started = true;
        if (firstX == firstX && tn == 1 && now - tT[0] < 0.20) return NONE;           // wait for the first tap's effect
        int a = plan(t, now, false); return a == NONE ? NONE : send(a, now);
    }
    private int send(int a, double now) { int i = tn & 15; tT[i] = now; tE[i] = now + lat; tD[i] = a == LEFT ? -1 : 1; tS[i] = 0; tn++; taps++; return swapped ? 3 - a : a; }

    private void fly(float dt) { float d = (float) Math.exp(-DRAG * dt); x += vx * (1 - d) / DRAG; vx *= d; vy -= G * w * dt; }
    /** Move the prediction from a to b, with the taps that arrive in between. */
    private void step(double a, double b) {
        for (int k = Math.max(0, tn - 8); k < tn; k++) { int i = k & 15; if (tS[i] != 0 || tE[i] > b) continue; double e = Math.max(a, tE[i]); if (started) fly((float) (e - a)); a = e; hit(i, e); }
        if (started) fly((float) (b - a));
    }
    private void hit(int i, double e) { bx = x; bvx = vx; bvy = vy; bT = e; bI = i; vx = KEEP * vx + tD[i] * PUSH * w; vy = V0 * w; hvx = vx; bFace = prevFace; tS[i] = 1; started = true; }

    private void observe(double t, float dt) {
        float ox = cx - OFF * w * face, res = ox - x;
        if (firstX == firstX && tn == 1 && t > tT[0]) {                               // first tap of the round: did it go to the side that was tapped?
            float mv = ox - firstX; if (Math.abs(mv) > 5 * w / 540f) { firstX = Float.NaN; int d = mv < 0 ? -1 : 1; if (d != tD[0]) { swapped = !swapped; log("tapping one side sends it to the other: sides swapped"); tD[0] = d; x = ox; vx = d * 0.95f * PUSH * w; hvx = vx; bx = ox; bT = t; bFace = d; tS[0] = 2; prevFace = face; res = 0; wrong = 0; } }
        } else if (tn > 1) firstX = Float.NaN;
        if (face != 0 && face != prevFace && prevFace != 0) {                         // it turned round: that's when the tap arrived
            for (int k = Math.max(0, tn - 6); k < tn; k++) { int i = k & 15; if (tS[i] == 2 || tD[i] != face || t - tT[i] > 0.25 || t - tT[i] < 0.01) continue; if (tS[i] == 3) { tS[i] = 0; lost--; wrong = Math.max(0, wrong - 1); } float s = (float) (t - tT[i]) - dt / 2; tE[i] = t - dt / 2; if (tS[i] == 0) { fly(-dt / 2); hit(i, t - dt / 2); fly(dt / 2); }
                else if (i == bI) { x = bx; vx = bvx; vy = bvy; fly((float) (t - dt / 2 - bT)); hit(i, t - dt / 2); fly(dt / 2); }   // it landed later than expected: replay it from there
                res = ox - x; tS[i] = 2; lat += (flips < 5 ? 0.35f : 0.12f) * (Math.max(0.015f, Math.min(0.16f, s)) - lat); flips++; right++; break; }
        }
        if (face != 0) { if (face != prevFace) faceT = t; prevFace = face; }
        if (bI >= 0 && tS[bI] == 1 && face != 0) {                                    // it should have turned by now
            float q = (float) (t - bT), f = (1 - (float) Math.exp(-DRAG * q)) / DRAG, with = bx + hvx * f, without = bx + bvx * f; boolean turn = bFace != tD[bI], gone = false;
            if (turn && face == tD[bI]) tS[bI] = 2;
            else if (turn) {                                                          // not there yet: it's just late, so fly on as before and expect it any moment
                if (t - tT[bI] - lat > LATE) gone = true;
                else { tS[bI] = 0; tE[bI] = t + 0.003; vx = bvx * (float) Math.exp(-DRAG * q); vy = bvy - G * w * q; x = without; res = ox - x; bI = -1; }
            }
            else if (bI >= 0 && q > 0.055f) { gone = Math.abs(ox - without) + 1.5f * w / 540f < Math.abs(ox - with); if (!gone) tS[bI] = 2; }
            if (gone) { tS[bI] = 3; lost++; vx = bvx * (float) Math.exp(-DRAG * q); vy = bvy - G * w * q; x = ox; res = 0; if (turn) wrong++; if (lost < 20) log("a tap to the " + (tD[bI] < 0 ? "left" : "right") + " did nothing"); bI = -1;
                if (wrong >= 3 && right == 0) { swapped = !swapped; wrong = 0; log("sides swapped"); } }
        }
        if (Math.abs(res) > 40 * w / 540f) { x = ox; vx = 0.5f * vx; } else { x += 0.35f * res; vx += VG * res / dt; }
        float lim = 0.62f * w; vx = Math.max(-lim, Math.min(lim, vx));
    }

    // ------------------------------------------------------------------ tap search
    // how close to a wall is how bad (near, wide), what a lost tap would do, price of a tap, longest and shortest wait between taps, how far to look, how much climbing fast is worth
    static float LATE = 0.055f, VG = 0.015f, W1 = 40, S1 = 11, W2 = 14, S2 = 22, W3 = 0, S3 = 8, CO = 0.11f, TC = 0.02f, MG = 0.36f, GAP = 0.065f, HZ = 1.3f, SP = 1, DT = 0.02f;
    static int N = 70; private static final int MAX = 200, HS = 1024;
    private final float[][] A = new float[MAX * 3][7], B = new float[MAX][7]; private final long[] key = new long[MAX * 3], slot = new long[HS]; private int stamp;
    private final float[] f1 = new float[256], f2 = new float[256], f3 = new float[256]; private float tabW = -1;
    /** Penalties by distance (half pixels of a 540 wide picture), looked up instead of calculated. */
    private void tables() { if (tabW == W1 + W2 * 1000 + W3 * 1e6f + S1 * 0.01f + S3 * 0.0001f) return; tabW = W1 + W2 * 1000 + W3 * 1e6f + S1 * 0.01f + S3 * 0.0001f; for (int i = 0; i < 256; i++) { float r = i / 2f; f1[i] = W1 * (float) Math.exp(-r / S1) + W2 * (float) Math.exp(-r / S2); f3[i] = W3 * (float) Math.exp(-r / S3); } }
    private int plan(double t, double now, boolean must) {
        float u = w / 540f, y = cy; boolean mv = started; double lastE = -9; tables();
        // to the moment a new tap would arrive, through those on their way
        double e = Math.max(t, now + lat); float px = x, pvx = vx, pvy = vy; double a = t;
        for (int k = Math.max(0, tn - 8); k < tn; k++) { int i = k & 15; double q = tS[i] == 3 ? -9 : tE[i]; if (tS[i] != 0) { if (q > lastE) lastE = q; continue; } if (q > e) q = e; float d = (float) Math.max(0, q - a); if (mv) { y -= pvy * d - 0.5f * G * w * d * d; pvy -= G * w * d; float f = (float) Math.exp(-DRAG * d); px += pvx * (1 - f) / DRAG; pvx *= f; } a = Math.max(a, q); pvx = KEEP * pvx + tD[i] * PUSH * w; pvy = V0 * w; mv = true; lastE = q; }
        float d = (float) (e - a); if (mv) { y -= pvy * d - 0.5f * G * w * d * d; pvy -= G * w * d; float f = (float) Math.exp(-DRAG * d); px += pvx * (1 - f) / DRAG; pvx *= f; }
        float since = (float) (e - lastE), low = Math.max(0, Math.min(1, (cy / h - 0.665f) / 0.06f));      // sinking on the screen: the picture scrolls up faster than we climb, so hurry
        final float maxGap = MG - 0.22f * low, gap = GAP - 0.018f * low;
        int n = 1, cap = Math.min(N, MAX); float[] s = B[0]; s[0] = px; s[1] = pvx; s[2] = pvy; s[3] = y; s[4] = since; s[5] = 0; s[6] = -1;
        final float dt = DT, fade = (float) Math.exp(-DRAG * dt), go = (1 - fade) / DRAG, g0 = G * w, v0 = V0 * w, push = PUSH * w, k25 = dt / 0.025f, two = 2 / u, sp = (SP + 7 * low) * k25, co = (1 - (float) Math.exp(-DRAG * CO)) / DRAG;
        int steps = Math.round(HZ / dt);
        for (int k = 0; k < steps; k++) {
            int m = 0;
            for (int i = 0; i < n; i++) {
                float[] p = B[i];
                for (int act = 0; act < 3; act++) {
                    if (act > 0 && p[4] < gap - 0.001f) break; if (act == 0 && k == 0 && must) continue;
                    float vvx = p[1], vvy = p[2], sn = p[4], c = p[5]; if (act > 0) { vvx = KEEP * vvx + (act == 1 ? -push : push); vvy = v0; sn = 0; c += TC; }
                    float nx = p[0] + vvx * go, ny = p[3] - (vvy * dt - 0.5f * g0 * dt * dt); vvx *= fade; vvy -= g0 * dt; sn += dt;
                    float ro = room(nx, ny) * two; if (ro < 0) c += (300 - 15 * ro) * k25; else if (ro < 255) c += f1[(int) ro] * k25;
                    if (W3 > 0) { float rc = room(nx + vvx * co, ny - vvy * CO + 0.5f * g0 * CO * CO) * two; c += k25 * (rc < 0 ? W3 - 0.03f * W3 * rc : rc < 255 ? f3[(int) rc] : 0); }   // and if the next tap got lost?
                    c += sp * (1 - (vvy + 0.5f * g0 * dt) / v0); if (sn > maxGap) c += (1.5f + 30 * (sn - maxGap)) * k25;
                    float[] q = A[m]; q[0] = nx; q[1] = vvx; q[2] = vvy; q[3] = ny; q[4] = sn; q[5] = c; q[6] = k == 0 ? act : p[6]; key[m] = (long) Float.floatToIntBits(c) << 32 | m; m++;
                }
            }
            Arrays.sort(key, 0, m); n = 0; stamp++;
            for (int i = 0; i < m && n < cap; i++) {                                  // the best ones, no two nearly alike
                float[] q = A[(int) key[i]]; int hx = (int) (q[0] / (2.5f * u)), hv = (int) ((q[1] / u + 600) / 22), hy = (int) ((q[2] / u + 900) / 45); long id = ((long) stamp << 32) | (long) (hx * 73856093 ^ hv * 19349663 ^ hy * 83492791 ^ (q[4] >= gap - 0.001f ? 1 : 0)) & 0xffffffffL;
                int z = (int) (id & HS - 1); boolean dup = false; while (slot[z] >>> 32 == (stamp & 0xffffffffL)) { if (slot[z] == id) { dup = true; break; } z = z + 1 & HS - 1; } if (dup) continue; slot[z] = id;
                float[] o = B[n]; B[n++] = q; A[(int) key[i]] = o;                    // swap instead of copy
            }
        }
        cost = B[0][5]; clear = room(x, cy) / u; int j = Math.max(0, Math.min(L.length - 1, Math.round(cy / RS))); width = (R[j] - L[j]) / u;
        return (int) B[0][6];
    }
}
