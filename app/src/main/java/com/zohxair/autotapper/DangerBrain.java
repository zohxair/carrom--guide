package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Dangerwall: a white box flies left and right between two walls with red spikes; a tap makes it jump. Touching a spike or
 * the red line at the top or bottom ends the run. (No Android classes, so it can be tested on recordings and in a simulator.)
 *
 * Measured from a recording: the box flies sideways at 0.35 screen widths/s and gets 0.012 faster every second. Gravity grows
 * with it (3.35 x the sideways speed), and every tap throws the box up just hard enough to rise 0.21 widths, whatever it did before.
 * It bounces when its flat side touches a wall. The wall it leaves gets new spikes (one more every 6 points), always in the
 * upper 60% of the wall; so there's always a way through at the bottom.
 * Every frame: find the box and the spikes, predict the box through the taps still on their way, search all sensible tap
 * sequences until past the next two walls, and tap now if the safest one starts with a tap.
 */
public class DangerBrain {
    byte[] buf; int rs, ps = 4, w = 540, h = 1170;                                    // the picture: r, g, b, a per pixel
    static final float HALF = 0.0537f, SPH = 0.0528f, SPD = 0.0796f, ACC = 0.0122f, ZONE = 0.60f;   // half the box; half a spike's height, its depth; speed-up; spikes live in this upper part of the wall

    // ---- what it sees
    boolean seen, field; float cx, cy; float ceilY, floorY; static final int MAXS = 16; final float[] spL = new float[MAXS], spR = new float[MAXS]; int nL, nR;   // spike middles per wall
    // ---- what it knows (pixels, seconds)
    float x, y, vy, v = 0.352f, kg = 3.35f, jump = 0.2074f, lat = 0.065f; int dir = 1, taps, lost, bounces, frames; double startT = -1, lastT = -1; float cost, room; String state = "";
    private final double[] tT = new double[16], tE = new double[16]; private final int[] tS = new int[16]; private int tn;     // taps: sent, expected to arrive, 0 on its way / 1 arrived / 3 lost
    double lastSeen = -9; private double arrived = -9, lastBounce = -9, redT = -9; private int run, odd; private boolean twin; int twins; private double waitT = -9; private float step; private float px1, py1; private double pt1; private final double[] fT = new double[80]; private final float[] fY = new float[80]; private int fn;
    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(String.format(Locale.US, "%.3f ", lastT - Math.max(0, startT))).append(s).append('\n'); }

    void reset() { seen = field = false; twin = false; twins = tn = taps = lost = bounces = frames = run = odd = fn = 0; startT = lastT = -1; lastSeen = arrived = lastBounce = redT = lineT = waitT = -9; whiteMin = 247; topLine = bottomLine = false; v = 0.352f; ceilY = floorY = 0; nL = nR = 0; log.setLength(0); state = ""; }
    boolean playing() { return startT > 0; }

    // ------------------------------------------------------------------ eyes
    private float br = 60, bg = 60, bb = 110, dr = 0.6f, dg = 0.6f, db = 0.5f; private int whiteMin = 247;               // the background colour, and the direction from it to white
    private void background() {                                                       // the most common colour of the empty lower part
        int[][] c = new int[3][64]; for (int i = 0; i < 64; i++) { int o = Math.round((0.60f + 0.045f * (i >> 3)) * h) * rs + Math.round((0.15f + 0.1f * (i & 7)) * w) * ps; for (int k = 0; k < 3; k++) c[k][i] = buf[o + k] & 255; }
        for (int k = 0; k < 3; k++) Arrays.sort(c[k]); br = c[0][32]; bg = c[1][32]; bb = c[2][32]; float r = 255 - br, g = 255 - bg, b = 255 - bb, l = (float) Math.sqrt(r * r + g * g + b * b) + 1e-3f; dr = r / l; dg = g / l; db = b / l;
    }
    /** How colourful a pixel is compared with the background. White and the white trail are 0, whatever the colours of the day are; lines are 95 or more and spikes 140 or more. */
    private float tint(int o) { float r = (buf[o] & 255) - br, g = (buf[o + 1] & 255) - bg, b = (buf[o + 2] & 255) - bb, a = r * dr + g * dg + b * db; return (float) Math.sqrt(Math.max(0, r * r + g * g + b * b - a * a)); }
    private boolean spike(int o) { return tint(o) > 72; }
    /** Share of a row that has a colour which the rows a bit above and below don't have. */
    private float lineRow(int y) {
        int q = Math.round(7 * w / 540f); if (y - q < 0 || y >= h) return 0; int n = 0, k = 0, up = -q * rs, dn = y + q < h ? q * rs : 0;
        for (int xx = w / 40, o = y * rs + xx * ps; xx < w - w / 40; xx += 6, o += 6 * ps) { k++; float c = tint(o); if (c > 42 && c - tint(o + up) > 32 && (dn == 0 || c - tint(o + dn) > 32)) n++; } return n / (float) k;
    }
    private boolean lineAt(float y) { for (int q = 0; q <= 6; q++) { int yy = Math.round(y) + ((q & 1) == 0 ? q / 2 : -(q + 1) / 2); if (yy >= 0 && yy < h && lineRow(yy) > 0.45f) return true; } return false; }
    boolean topLine, bottomLine; private double lineT = -9; private static final float FIELD = 1.5926f;                      // from line to line, in screen widths
    /** The coloured lines at the top and bottom. Without them this isn't the game: no taps then. */
    private boolean findField(double t) {
        if (ceilY > 0 && (lineAt(ceilY) || lineAt(floorY))) { redT = t; return true; }
        if (ceilY > 0 && t - redT < 0.4) return true;
        background(); float a = 0, b = 0; for (int y = Math.round(0.10f * h); y < 0.45f * h; y++) if (lineRow(y) > 0.55f) { a = y; while (lineRow(y + 1) > 0.55f) y++; a = y; break; }
        for (int y = h - 1; y > 0.6f * h; y--) if (lineRow(y) > 0.55f) { b = y; while (lineRow(y - 1) > 0.55f) y--; b = y; break; }
        topLine = a > 0; bottomLine = b > 0; if (!topLine && !bottomLine) { lineT = -9; return false; } if (lineT < 0) lineT = t;
        if (!topLine || !bottomLine) { if (t - lineT < 0.35) return false; if (topLine) b = Math.min(h - 3, a + FIELD * w); else a = b - FIELD * w; if (a < 0.08f * h || b < 0.6f * h) return false; }                     // one is enough: the distance is always the same
        if (b - a < 1.2f * w) return false; ceilY = a; floorY = b; redT = t; log(String.format(Locale.US, "lines at %.0f %s and %.0f %s, background %.0f %.0f %.0f", a, topLine ? "seen" : "guessed", b, bottomLine ? "seen" : "guessed", br, bg, bb)); return true;
    }
    private boolean white(int o) { return (buf[o] & 255) > whiteMin && (buf[o + 1] & 255) > whiteMin && (buf[o + 2] & 255) > whiteMin; }
    private int[] integ = new int[1];
    /** The box: the only place where a whole square of white fits. */
    private boolean findBox(double t) {
        float u = w / 540f; int q = Math.round(39 * u), need = Math.round(0.93f * q * q); float bx = -1, by = -1; int y0 = Math.round(ceilY) + 1, y1 = Math.round(floorY) - 1;
        if (t - lastSeen < 0.25 && playing()) {                                       // near where it should be by now, with or without a jump in between
            float ex = x + dir * v * w * step, ey = y + vy * step + 0.5f * g() * step * step, up = Math.max(0, vy + g() * step + v0()) * step; if (ex > w - HALF * w) ex = 2 * (w - HALF * w) - ex; else if (ex < HALF * w) ex = 2 * HALF * w - ex;
            int R = Math.round((16 + 300 * (float) (t - lastSeen)) * u) + q / 2, x0 = Math.max(0, Math.round(ex) - R), x1 = Math.min(w, Math.round(ex) + R), a = Math.max(y0, Math.round(ey - up) - R), e = Math.min(y1, Math.round(ey) + R), W = x1 - x0 + 1, H = e - a + 1; if (W <= q || H <= q) return false;
            if (integ.length < W * H) integ = new int[W * H + 4000]; Arrays.fill(integ, 0, W, 0);
            for (int yy = 1; yy < H; yy++) { int s = 0, o = (a + yy - 1) * rs + x0 * ps, i = yy * W; integ[i] = 0; for (int xx = 1; xx < W; xx++, o += ps) { if (white(o)) s++; integ[i + xx] = integ[i - W + xx] + s; } }
            float best = -1; for (int yy = q; yy < H; yy += 2) for (int xx = q; xx < W; xx += 2) { int c = integ[yy * W + xx] - integ[(yy - q) * W + xx] - integ[yy * W + xx - q] + integ[(yy - q) * W + xx - q]; if (c < need) continue; float mx = x0 + xx - q / 2f, my = a + yy - q / 2f, s = c - 1.2f * (Math.abs(mx - ex) + Math.max(0, Math.max(my - ey, ey - up - my))) / u; if (s > best) { best = s; bx = mx; by = my; } }
        } else {                                                                      // anywhere in the field
            int st = Math.max(3, Math.round(5 * u)), m = q / st; for (int yy = y0 + q / 2; yy < y1 - q / 2 && bx < 0; yy += st * 2) for (int xx = q / 2 + 1; xx < w - q / 2 - 1; xx += st * 2) {
                boolean ok = true; for (int p = 0; p <= m && ok; p++) for (int k = 0; k <= m; k++) { int xa = xx - q / 2 + k * st, ya = yy - q / 2 + p * st; if (!white(ya * rs + xa * ps)) { ok = false; break; } } if (ok) { bx = xx; by = yy; break; } }
        }
        if (bx < 0) return false;
        // exact middle: centre of all white within the box's half diagonal
        float rad = 41.5f * u; int n = 0; for (int k = 0; k < 6; k++) { long sx = 0, sy = 0; n = 0; int xa = Math.max(0, (int) (bx - rad)), xb = Math.min(w - 1, (int) (bx + rad)), ya = Math.max(y0, (int) (by - rad)), yb = Math.min(y1, (int) (by + rad)); for (int yy = ya; yy <= yb; yy++) { float dy = yy - by; for (int xx = xa, o = yy * rs + xa * ps; xx <= xb; xx++, o += ps) { float dx = xx - bx; if (dx * dx + dy * dy < rad * rad && white(o)) { sx += xx; sy += yy; n++; } } } if (n == 0) return false; float nx = sx / (float) n, ny = sy / (float) n; boolean done = Math.abs(nx - bx) + Math.abs(ny - by) < 0.15f; bx = nx; by = ny; if (done) break; }
        if (n < 2400 * u * u || n > 5200 * u * u) return false; cx = bx; cy = by; return true;
    }
    private void findSpikes() {
        float u = w / 540f; for (int s = 0; s < 2; s++) {
            float[] A = s == 0 ? spL : spR; int n = 0, st = -1, xc = s == 0 ? Math.round(5 * u) : w - 1 - Math.round(5 * u); int e = Math.round(floorY) - 4; for (int yy = Math.round(ceilY) + 5; yy <= e; yy++) { boolean r = yy < e && spike(yy * rs + xc * ps); if (r) { if (st < 0) st = yy; } else if (st >= 0) { int len = yy - st; if (len > 5 * u && n < MAXS && st - ceilY < 0.72f * (floorY - ceilY)) { if (len > 75 * u) { A[n++] = st + 26 * u; if (n < MAXS) A[n++] = yy - 26 * u; } else A[n++] = (st + yy) / 2f; } st = -1; } }
            if (s == 0) nL = n; else nR = n;
        }
    }
    /** Reads one picture; replaced in the fast simulator. */
    boolean look(double t) { field = findField(t); if (!field) return false; if (!findBox(t)) return false; findSpikes(); return true; }

    // ------------------------------------------------------------------ flight
    private float g() { return kg * v * w; } private float v0() { return (float) Math.sqrt(2 * g() * jump * w); }
    private void fly(double dt) { float d = (float) dt, a = g(); y += vy * d + 0.5f * a * d * d; vy += a * d; }

    /** One frame (t: when the picture was taken, now: when a tap would leave). Returns true to tap now. */
    boolean onFrame(double t, double now) {
        if (lastT >= 0 && t <= lastT) return false; float dt = lastT < 0 ? 0 : (float) Math.min(0.25, t - lastT), u = w / 540f; lastT = t; frames++; step = dt; seen = look(t);
        if (startT < 0) {                                                             // wait until the box flies
            if (!field) { state = "open Dangerwall and start a round (" + (topLine ? "no bottom line" : bottomLine ? "no top line" : "no lines") + " on the screen)"; run = 0; waitT = -9; return false; }
            if (!seen) { state = "lines found, waiting for the white box"; run = 0; if (waitT < 0) waitT = t; whiteMin = t - waitT < 0.8 ? 247 : new int[]{247, 240, 232, 222}[(int) ((t - waitT) * 4) & 3]; return false; } waitT = t; if (whiteMin < 247) { int k = whiteMin; whiteMin = 247; if (!findBox(t)) { whiteMin = k; findBox(t); } }   // pure white if possible: that leaves out the trail
            if (run > 0) { float sx = (float) ((cx - px1) / (t - pt1)) / w; if (Math.abs(sx) > 0.15f && Math.abs(sx) < 4 && (run == 1 || sx * dir > 0)) { dir = sx > 0 ? 1 : -1; vy = (float) ((cy - py1) / (t - pt1)); v += (run == 1 ? 1 : 0.4f) * (Math.abs(sx) - v); run++; } else run = 1; } else run = 1;
            px1 = cx; py1 = cy; pt1 = t; x = cx; y = cy; if (run < 4) return false; startT = t; v = Math.max(0.3f, v); lastSeen = t; vy = Math.max(-1.5f * w, Math.min(1.5f * w, vy)); fn = 0; log(String.format(Locale.US, "box at %.0f,%.0f flying %s at %.2f, lines %.0f and %.0f", cx, cy, dir > 0 ? "right" : "left", v, ceilY, floorY));
        } else {
            v += ACC * dt; x += dir * v * w * dt; float lo = HALF * w, hi = w - lo; if (x > hi) { x = 2 * hi - x; dir = -1; bounce(t); } else if (x < lo) { x = 2 * lo - x; dir = 1; bounce(t); }
            if (seen) observe(t, dt); else blind(t, dt);
            if (!field && t - redT > 0.5 || t - lastSeen > 0.45) { state = "lost sight of the box"; return false; }
        }
        boolean tap = plan(t, now);
        if (!tap && tn > 0 && tS[tn - 1 & 15] == 0 && now - tT[tn - 1 & 15] > INS && !twin) {   // a tap is on its way. If it got lost, would there be time for another one? If not, send a second one now, provided that a double jump does no harm
            int i = tn - 1 & 15, j = tn & 15; float g = g(), below = Math.max(0, floorY - HALF * w - y), left = (-vy + (float) Math.sqrt(vy * vy + 2 * g * below)) / g;
            if (left < tE[i] - t + LATE + lat + RES) { float c = cost, r = room; tT[j] = now; tE[j] = now + TW + lat; tS[j] = 0; tn++; plan(t, now + TW); tn--; if (cost < c + SAFE) { tap = twin = true; twins++; } else cost = c; room = r; }
        } else if (tap) twin = false;
        state = String.format(Locale.US, "%d · speed %.2f · %d spikes · room %.0f · delay %.0f ms%s", bounces, v, dir > 0 ? nR : nL, room, lat * 1000, lost > 0 ? " · " + lost + " lost" : "");
        if (tap) { int i = tn & 15; tT[i] = now; tE[i] = now + lat; tS[i] = 0; tn++; taps++; } return tap;
    }
    private void bounce(double t) {
        bounces++; lastBounce = t; float a = (y - ceilY) / Math.max(1, floorY - ceilY);
        log(String.format(Locale.US, "%d · %s wall at %.2f · speed %.3f · left %s · right %s", bounces, dir < 0 ? "right" : "left", a, v, list(spL, nL), list(spR, nR)));
    }
    /** Where the spikes are, as a share of the wall from top to bottom. */
    private String list(float[] s, int n) { StringBuilder b = new StringBuilder(); for (int i = 0; i < n; i++) b.append(i > 0 ? " " : "").append(String.format(Locale.US, "%.2f", (s[i] - ceilY) / Math.max(1, floorY - ceilY))); return b.toString(); }
    /** What most likely ended the run. */
    String lastWords() {
        if (floorY <= ceilY) return "lost sight of the game"; float a = cy - HALF * w - ceilY, b = floorY - HALF * w - cy, u = w / 540f; if (b < 45 * u) return "hit the bottom line"; if (a < 45 * u) return "hit the top line";
        return Math.min(cx, w - cx) < 100 * u ? "hit a spike" : "lost sight of the box";
    }
    private void learn() {                                                            // the flight since the last jump: how strong are jump and gravity really?
        if (fn >= 9 && fT[fn - 1] - fT[0] > 0.17) {
            double[][] A = new double[3][4]; double t0 = arrived; for (int i = 0; i < fn; i++) { double q = fT[i] - t0; double[] r = {1, q, q * q}; for (int a = 0; a < 3; a++) { for (int b = 0; b < 3; b++) A[a][b] += r[a] * r[b]; A[a][3] += r[a] * fY[i]; } }
            for (int c = 0; c < 3; c++) { int p = c; for (int r = c + 1; r < 3; r++) if (Math.abs(A[r][c]) > Math.abs(A[p][c])) p = r; double[] m = A[c]; A[c] = A[p]; A[p] = m; if (Math.abs(A[c][c]) < 1e-14) return; for (int r = 0; r < 3; r++) if (r != c) { double f = A[r][c] / A[c][c]; for (int k = c; k < 4; k++) A[r][k] -= f * A[c][k]; } }
            double a = 2 * A[2][3] / A[2][2], b = -A[1][3] / A[1][1]; if (a > 0 && b > 0) { float k = (float) (a / (v * w)), j = (float) (b * b / (2 * a) / w), q = (float) Math.min(0.35, (fT[fn - 1] - fT[0]) * 0.6); if (k > 1.8f && k < 6 && j > 0.11f && j < 0.36f) { kg += q * (k - kg); jump += q * (j - jump); } }
        }
        fn = 0;
    }
    /** The picture shows where the box really is: has a tap arrived, and when exactly? */
    private void observe(double t, float dt) {
        float u = w / 540f, rx = cx - x; lastSeen = t;
        if (Math.abs(rx) < 34 * u) { x += 0.35f * rx; if (t - lastBounce > 0.05) v += 0.03f * rx * dir / Math.max(0.006f, dt) / w; odd = 0; }
        else if (++odd >= 3) { dir = cx > px1 ? 1 : -1; x = cx; odd = 0; log("found it again further on"); }
        v = Math.max(0.25f, Math.min(6f, v)); fly(dt); float d = y - cy, dv = vy + v0(); int k = tn - 1; while (k >= 0 && k > tn - 5 && tS[k & 15] != 0) k--; boolean pend = k >= 0 && k > tn - 5 && tS[k & 15] == 0; while (pend && k > 0 && k - 1 > tn - 6 && tS[k - 1 & 15] == 0) k--;   // the oldest one on its way
        int i = k & 15; boolean may = pend && t - tT[i] > 0.012;
        if (dv > 0.12f * w && d > Math.max(2.6f * u, 0.0035f * dv) && (may || d > 7 * u || tn > 0 && tS[tn - 1 & 15] == 3 && t - tT[tn - 1 & 15] < 0.3)) {   // higher than it could be without a jump
            float ga = g(), q = dv * dv - 4 * ga * d, tau = Math.min(q > 0 ? (dv - (float) Math.sqrt(q)) / (2 * ga) : dv / (2 * ga), dt + 0.012f); learn(); arrived = t - tau; y = cy; vy = -v0() + g() * tau; fT[0] = t; fY[0] = cy; fn = 1;
            while (may && k + 1 < tn && tS[k + 1 & 15] == 0 && arrived - tT[i] > lat + 0.013 && arrived - tT[k + 1 & 15] > lat - 0.008) { tS[i] = 3; lost++; i = ++k & 15; }   // the closer one; the one before got lost
            if (!may && tn > 0 && tS[tn - 1 & 15] == 3) { i = tn - 1 & 15; may = true; lost--; } if (may) { tS[i] = 1; tE[i] = arrived; float s = (float) (arrived - tT[i]); int o = i - 1 & 15; if (s < lat - 0.03f && tn > 1 && tS[o] == 3 && arrived - tT[o] < lat + 0.09) { tS[i] = 0; tS[o] = 1; tE[o] = arrived; tE[i] = Math.max(t + 0.002, tT[i] + lat); lost--; } else if (s > 0.01f && s < 0.25f && dv > 0.4f * w && (taps < 6 || Math.abs(s - lat) < 0.035f)) lat += (taps < 5 ? 0.35f : 0.12f) * (s - lat); }
        } else {
            if (pend) { if (dv < 0.12f * w) { if (t > tE[i]) { tS[i] = 1; vy = -v0(); arrived = t; fn = 0; } }            // it was rising that fast anyway: no way to tell, take the usual delay
                else if (t - tT[i] > lat + LATE) { tS[i] = 3; lost++; if (lost < 30) log("a tap did nothing"); } else if (tE[i] < t + 0.002) tE[i] = t + 0.002; }
            if (Math.abs(d) > 22 * u) { vy = (float) ((cy - py1) / Math.max(0.006, t - pt1) + 0.5 * g() * (t - pt1)); y = cy; fn = 0; } else { y -= 0.35f * d; vy -= 0.035f * d / Math.max(0.006f, dt); if (arrived > 0 && fn < 80 && t - arrived > 0.012) { fT[fn] = t; fY[fn++] = cy; } }
        }
        px1 = cx; py1 = cy; pt1 = t;
    }
    private void blind(double t, float dt) { double a = t - dt; for (int k = Math.max(0, tn - 4); k < tn; k++) { int i = k & 15; if (tS[i] != 0 || tE[i] > t) continue; double e = Math.max(a, tE[i]); fly(e - a); a = e; vy = -v0(); tS[i] = 1; arrived = e; fn = 0; } fly(t - a); }

    // ------------------------------------------------------------------ tap search
    static float LATE = 0.02f, INS = 0.012f, SAFE = 3, RES = 0.02f, TW = 0.03f, W1 = 40, S1 = 13, TC = 0.25f, GAP = 0.10f, HM = 1.5f, W3 = 10, T3 = 0.16f, HOME = 0.80f; static int N = 60;
    private static final int MAX = 120, ST = 170; private final float[][] A = new float[MAX * 2][5], B = new float[MAX][5]; private final long[] key = new long[MAX * 2]; private final float[] need = new float[ST]; private final int[] wall = new int[ST];
    private static float pen(float r) { return r < 0 ? 250 - 8 * r : r > 90 ? 0 : W1 * (float) Math.exp(-r / S1); }
    private boolean plan(double t, double now) {
        float u = w / 540f, ga = g(), jv = v0(), half = HALF * w; double e = Math.max(t, now + lat), a = t, lastE = -9; float py = y, pv = vy;
        for (int k = Math.max(0, tn - 6); k < tn; k++) { int i = k & 15; if (tS[i] == 3) continue; if (tS[i] == 1) { lastE = Math.max(lastE, tE[i]); continue; } double q = Math.min(e, Math.max(a, tE[i])); float d = (float) (q - a); py += pv * d + 0.5f * ga * d * d; pv = -jv; a = q; lastE = q; }
        float d = (float) (e - a); py += pv * d + 0.5f * ga * d * d; pv += ga * d;
        // where the box will be sideways at every step, and which spikes matter then
        final float dt = 0.018f; float xx = x + dir * v * w * (float) (e - t), vv = v; int dd = dir, hits = 0, steps = 0; float lo = half, hi = w - half; if (xx > hi) { xx = 2 * hi - xx; dd = -1; hits = 1; } else if (xx < lo) { xx = 2 * lo - xx; dd = 1; hits = 1; }
        int first = dir > 0 ? 1 : 0;                                                  // the wall ahead: 0 left, 1 right
        for (int k = 0; k < ST; k++) {
            vv += ACC * dt; xx += dd * vv * w * dt; if (xx > hi) { xx = 2 * hi - xx; dd = -1; hits++; } else if (xx < lo) { xx = 2 * lo - xx; dd = 1; hits++; }
            float gl = xx - 2 * half + half, gr = w - xx - half; int near = gl < gr ? 0 : 1; float gap = Math.min(xx - half, w - half - xx) - 7 * u;                  // from the box's side to the wall (a bit less: it spins)
            need[k] = gap < SPD * w ? half + SPH * w * (1 - Math.max(0, gap) / (SPD * w)) + 3 * u : 0; wall[k] = near; int visit = near == first ? (hits <= 1 ? 0 : 2) : 1; if (visit == 2) wall[k] = 2;
            steps = k + 1; float leg = (w - 2 * half) / (vv * w); if (hits >= 2 && gap > SPD * w || k * dt > 2.6f || k * dt > 1.0f && hits >= 1 && leg < 0.25f && hits >= 4) break;
        }
        float zone = ceilY + ZONE * (floorY - ceilY), home = ceilY + HOME * (floorY - ceilY); int n = 1, cap = Math.min(N, MAX); float[] s = B[0]; s[0] = py; s[1] = pv; s[2] = (float) (e - lastE); s[3] = 0; s[4] = -1; float tc = TC, sq = 1 / (100 * u);
        for (int k = 0; k < steps; k++) {
            int m = 0; float nd = need[k]; float[] sp = wall[k] == 0 ? spL : spR; int ns = wall[k] == 0 ? nL : nR; boolean unknown = wall[k] == 2;
            for (int i = 0; i < n; i++) { float[] p = B[i]; for (int act = 0; act < 2; act++) {
                if (act == 1 && p[2] < GAP - 0.001f) break; float vv2 = p[1], sn = p[2], c = p[3]; if (act == 1) { vv2 = -jv; sn = 0; c += tc; }
                float ny = p[0] + vv2 * dt + 0.5f * ga * dt * dt; vv2 += ga * dt; sn += dt; float below = floorY - half - ny, r = Math.min(ny - half - ceilY, below) / u; c += pen(r);
                if (nd > 0) { if (unknown) { float z = (ny - zone - nd) / u; if (z < 30) c += 0.02f * (30 - Math.max(-60, z)); } else { float q = 1e9f; for (int j = 0; j < ns; j++) { float z = Math.abs(ny - sp[j]) - nd; if (z < q) q = z; } if (q < 1e8f) c += pen(q / u); } }
                float hq = (ny - home) * sq; c += 0.05f * HM * hq * hq;
                if (below > 0) { float tf = (-vv2 + (float) Math.sqrt(vv2 * vv2 + 2 * ga * below)) / ga; if (tf < T3) c += W3 * (1 - tf / T3) * (1 - tf / T3); }                                    // time left if the next tap got lost
                float[] o = A[m]; o[0] = ny; o[1] = vv2; o[2] = sn; o[3] = c; o[4] = k == 0 ? act : p[4]; key[m] = (long) Float.floatToIntBits(c) << 32 | m; m++; } }
            Arrays.sort(key, 0, m); n = 0;
            for (int i = 0; i < m && n < cap; i++) { int id = (int) key[i]; float[] o = A[id]; boolean dup = false; for (int j = 0; j < n; j++) { float[] b = B[j]; float dy = b[0] - o[0], dv = b[1] - o[1]; if (dy < 2.5f * u && dy > -2.5f * u && dv < 28 * u && dv > -28 * u && (b[2] >= GAP) == (o[2] >= GAP)) { dup = true; break; } } if (dup) continue; float[] f = B[n]; B[n++] = o; A[id] = f; }
        }
        cost = B[0][3]; float r = Math.min(y - half - ceilY, floorY - half - y); room = r / u; return B[0][4] > 0.5f;
    }
}
