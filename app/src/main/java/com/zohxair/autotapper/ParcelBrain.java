package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Parcel Panic: parcels ride down a belt; swipe left for red, up for yellow, right for blue. One wrong or missed parcel ends the run.
 * Measured from the recording (60 pictures a second, half size, 540 px wide): parcels always sit exactly 80.7 px apart, so the whole
 * belt is one rigid comb that only moves down (108 px/s at the start, about 4.6 px/s faster every second). The parcel whose turn it is
 * has a white bracket around it, and the bracket jumps to the next parcel in the very picture in which a swipe lands. The sorted parcel
 * then flies to its chute for 0.4 s and covers parcels that are still on the belt.
 *
 * So: every parcel has a number (its place in the comb). Its colour is read in several pictures and only counts when it sits exactly in
 * its place, so parcels flying past can't fool it. A swipe belongs to a number, and the bracket confirms it. While there's time, only one
 * swipe is on its way at a time; when the belt gets too fast for that, the next swipes go out before the earlier ones are confirmed.
 * (No Android classes, so it can be tested on the recording and in a simulator.)
 */
class ParcelBrain {
    byte[] buf; int rs, ps = 4, w, h;
    static final int RED = 1, YELLOW = 2, BLUE = 3, LEFT = 0, UP = 1, RIGHT = 2; static final String NAME = "?RYB";

    // ---------- the screen, measured from the three chutes ----------
    boolean field; float cx, yc, s = 1; private int ya, yb; private double fieldT = -9, layT = -9; private int layN; private final float[] ly = new float[41]; private final int[] chute = {RED, YELLOW, BLUE}; private final int[] chNew = new int[3]; private int chN;
    private static final float PITCH = 80.7f, SPAWN = 92, END = 548, READ = 98;       // from the chutes' upper edge; edge = where a parcel's bright top meets its dark front

    void reset() {
        field = lock = over = false; fieldT = layT = -9; layN = 0; chute[0] = RED; chute[1] = YELLOW; chute[2] = BLUE; chN = 0; log.setLength(0); state = "open Parcel Panic"; emptyN = 0; startRound(); lost = 0; retries = 0; nq = 0; risky = 0; Arrays.fill(good, 0); Arrays.fill(bad, 0); Arrays.fill(blocked, false); Arrays.fill(notBefore, 0); Arrays.fill(fails, 0); vi = 0;
    }
    /** Forget the round that's running. */
    void drop() { startRound(); emptyN = 0; }
    private void startRound() {
        lock = false; over = false; back = 0; conf = sent = 0; Arrays.fill(id, -1); v = 0; still = 0; movedT = -1; np = 0; tgt = -1; tgtT = -9; noFit = 0; emptied = 0; Arrays.fill(flT, -9); overdue = 0; best = 0;
    }

    /** 0 nothing, 1 red, 2 yellow, 3 blue (the parcels' dark front), +4 for their bright top, 8 white. By hue, so that a phone's colour mode doesn't matter. */
    private static int code(int r, int g, int b) {
        int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b)), c = mx - mn; if (c < 50) return mn > 150 ? 8 : 0;
        float q; if (mx == r) q = 60f * (g - b) / c; else if (mx == g) q = 120 + 60f * (b - r) / c; else q = 240 + 60f * (r - g) / c;
        int k = q > -30 && q < 26 ? RED : q >= 28 && q < 85 ? YELLOW : q > 175 && q < 240 ? BLUE : 0; return k == 0 ? 0 : mx >= 190 ? k | 4 : k;
    }
    private int codeAt(int x, int y) { int o = y * rs + x * ps; return code(buf[o] & 255, buf[o + 1] & 255, buf[o + 2] & 255); }

    /** The three chutes side by side: only this game has them. */
    private boolean layout(double t) {
        int xl = Math.round(0.25f * w), xm = w / 2, xr = Math.round(0.75f * w);
        if (field) {
            int y = Math.round(yc + 9 * s); int a = codeAt(xl, y), b = codeAt(xm, y), c = codeAt(xr, y); boolean ok = (a & 4) != 0 && (b & 4) != 0 && (c & 4) != 0 && a < 8 && b < 8 && c < 8 && (a & 3) != (b & 3) && (b & 3) != (c & 3) && (a & 3) != (c & 3);
            if (ok) { fieldT = t; int[] n = {a & 3, b & 3, c & 3}; if (Arrays.equals(n, chute)) chN = 0; else if (chN > 0 && Arrays.equals(n, chNew)) { if (++chN >= 8) { System.arraycopy(n, 0, chute, 0, 3); chN = 0; log("the chutes changed places: " + NAME.charAt(n[0]) + NAME.charAt(n[1]) + NAME.charAt(n[2])); } } else { System.arraycopy(n, 0, chNew, 0, 3); chN = 1; } }
            else if (t - fieldT > 0.5 && (!lock || over || t - tgtT > 1.5)) { field = false; lock = false; layN = 0; return false; }
            if (layN < ly.length && ok) measure(xl, xm, xr);
            return true;
        }
        for (int y = Math.round(0.30f * h); y < 0.62f * h; y += 3) {
            int a = codeAt(xl, y), b = codeAt(xm, y), c = codeAt(xr, y); if ((a & 4) == 0 || (b & 4) == 0 || (c & 4) == 0 || a >= 8 || b >= 8 || c >= 8 || (a & 3) == (b & 3) || (b & 3) == (c & 3) || (a & 3) == (c & 3)) continue;
            int n = 0; for (int k = 0; k < 12; k++) if (codeAt(xl, y + k) == a && codeAt(xm, y + k) == b && codeAt(xr, y + k) == c) n++; if (n < 11) continue;
            int up = y; while (up > 2 && codeAt(xl, up - 1) == a) up--;
            int m = up + 10, x0 = xl, x1 = xr; while (x0 > 2 && codeAt(x0 - 1, m) == a) x0--; while (x1 < w - 3 && codeAt(x1 + 1, m) == c) x1++; float wide = x1 - x0 + 1, q = wide / 380f; if (q < 0.8f || q > 1.25f || Math.abs((x0 + x1 + 1) / 2f - w / 2f) > 0.03f * w) continue;
            s = q; cx = (x0 + x1 + 1) / 2f; yc = up; chute[0] = a & 3; chute[1] = b & 3; chute[2] = c & 3; field = true; fieldT = t; layN = 0; bounds(); log(String.format(Locale.US, "game found: chutes at %.0f, middle %.1f, size %.3f, colours %c%c%c", yc, cx, s, NAME.charAt(chute[0]), NAME.charAt(chute[1]), NAME.charAt(chute[2]))); return true;
        }
        return false;
    }
    /** The chutes bounce a little when a parcel lands: take the usual height. */
    private void measure(int xl, int xm, int xr) {
        float[] q = new float[3]; int[] xs = {xl, xm, xr}; for (int i = 0; i < 3; i++) { int y = Math.round(yc + 9 * s), k = codeAt(xs[i], y); while (y > yc - 12 * s && codeAt(xs[i], y - 1) == k) y--; q[i] = y; } Arrays.sort(q); ly[layN++] = q[1];
        if (layN >= 5) { float[] c = Arrays.copyOf(ly, layN); Arrays.sort(c); yc = c[layN / 2]; bounds(); }
    }
    private void bounds() { ya = Math.round(yc + READ * s); yb = Math.min(h - 4, Math.round(yc + (END + 26) * s)); if (cl.length < h) { cl = new byte[h]; cr = new byte[h]; vl = new short[h]; vr = new short[h]; } }

    /** Only these rows are needed once a round runs. */
    int firstRow() { return lock && layN >= ly.length ? Math.max(0, Math.round(yc + 5 * s)) : 0; }
    int lastRow() { return lock && layN >= ly.length ? Math.min(h, yb + 6) : h; }

    // ---------- reading the belt: two clean strips of every parcel, left of its tape and right of its label ----------
    private byte[] cl = new byte[0], cr = new byte[0]; private short[] vl = new short[0], vr = new short[0];
    private void strips() { int a = Math.round(cx - 22.4f * s - 1.5f), b = Math.round(cx + 22.8f * s - 1.5f); for (int y = ya; y < yb; y++) { row(y, a, cl, vl); row(y, b, cr, vr); } }
    private void row(int y, int x, byte[] c, short[] v) { int o = y * rs + x * ps, r = 0, g = 0, b = 0; for (int i = 0; i < 3; i++, o += ps) { r += buf[o] & 255; g += buf[o + 1] & 255; b += buf[o + 2] & 255; } r /= 3; g /= 3; b /= 3; c[y] = (byte) code(r, g, b); v[y] = (short) Math.max(r, Math.max(g, b)); }

    private int ne; private final float[] eY = new float[48]; private final int[] eC = new int[48]; private final boolean[] eF = new boolean[48];      // places where a bright top meets a dark front
    private void edges(byte[] c, short[] v) {
        int y = ya; while (y < yb) {
            int k = c[y]; if ((k & 4) == 0) { y++; continue; } int a = y; while (y < yb && (c[y] == k || y + 1 < yb && c[y + 1] == k && y > a)) y++; int len = y - a, d = k & 3, z = y; while (z < yb && z < y + 3 && c[z] != d) z++;
            if (z >= yb || c[z] != d) continue; int e = z; while (e < yb && c[e] == d) e++; if (e - z < 14 * s || len < 8 * s && a > ya + 1 || ne >= eY.length) continue;
            float hi = v[Math.max(a, y - 3)], lo = v[Math.min(e - 1, z + 3)], mid = (hi + lo) / 2, at = z; for (int q = Math.max(a, y - 3); q < Math.min(e, z + 3); q++) if (v[q] >= mid && v[q + 1] < mid) { at = q + (v[q] - mid) / Math.max(1f, v[q] - v[q + 1]) + 0.5f; break; }
            eY[ne] = at; eC[ne] = d; eF[ne] = e - z >= 20 * s && e - z <= 29 * s && (len >= 30 * s && len <= 40 * s || a <= ya + 1); ne++;
        }
    }
    /** What one strip shows at a parcel's place: its colour if a parcel sits exactly there, -1 for the bare belt, 0 if unclear. */
    private int at(double E, byte[] c) {
        int a0 = (int) Math.round(E - 32 * s), a1 = (int) Math.round(E - 3 * s), b0 = (int) Math.round(E + 3 * s), b1 = (int) Math.round(E + 22 * s), n1 = 0, n2 = 0, n3 = 0, tot = 0, emp = 0;
        for (int y = Math.max(a0, ya); y < Math.min(a1, yb); y++) { tot++; int k = c[y]; if (k == 5) n1++; else if (k == 6) n2++; else if (k == 7) n3++; else if (k == 0) emp++; }
        for (int y = Math.max(b0, ya); y < Math.min(b1, yb); y++) { tot++; int k = c[y]; if (k == 1) n1++; else if (k == 2) n2++; else if (k == 3) n3++; else if (k == 0) emp++; }
        if (tot < 13 * s) return 0; int b = n1 >= n2 && n1 >= n3 ? 1 : n2 >= n3 ? 2 : 3, m = b == 1 ? n1 : b == 2 ? n2 : n3; if (emp >= 0.9f * tot) return -1; if (m < 0.88f * tot) return 0;
        int out = 0; for (int q = 27; q <= 30; q++) { int y = (int) Math.round(E + q * s); if (y >= ya && y < yb && (c[y] & 3) == b && c[y] < 8) out++; } if (out > 1) return 0; out = 0; for (int q = 38; q <= 41; q++) { int y = (int) Math.round(E - q * s); if (y >= ya && y < yb && (c[y] & 3) == b && c[y] < 8) out++; } return out > 1 ? 0 : b;
    }
    /** Where the white bracket stands, given as the place in the comb of the parcel inside it, or -1. Its two sides end 35.4 px below that place, even at the start of the belt, where the parcel itself is drawn lower. Flying parcels hide one side at most for a moment. */
    private float findBracket(float expected) {
        full = false; float a = side(cx - 34f * s); boolean fa = full; full = false; float b = side(cx + 34f * s); boolean fb = full; sure = fa || fb;
        if (a > 0 && b > 0) { if (Math.abs(a - b) < 3 * s) { sure = true; return (a + b) / 2; } if (fa != fb) return fa ? a : b; sure = false; return expected > 0 && Math.abs(a - expected) > Math.abs(b - expected) ? b : a; } return a > 0 ? a : b;
    }
    private boolean full, sure;                                                       // sure: a whole side, or both of them, can be seen (a flying parcel can hide the lower end)
    private float side(float x) {
        int y0 = Math.max(2, ya - Math.round(6 * s)), y1 = Math.min(h - 3, Math.round(yc + (END + 40) * s)), st = -1, miss = 0, end = -1; float r = -1; for (int y = y0; y <= y1; y++) {
            boolean q = y < y1 && white(y, x); if (q) { if (st < 0) st = y; end = y; miss = 0; } else if (st >= 0 && (++miss > 2 || y == y1)) { int len = end - st + 1; if (len >= (st <= ya + 3 * s ? 14 : 40) * s && len <= 56 * s) { r = end + 1 - 35.4f * s + 0.4f; full = len >= 46 * s; } st = -1; miss = 0; } }
        return r;
    }
    private boolean white(int y, float x) { int c = Math.round(x - 0.5f); for (int q = -3, o = y * rs + (c - 3) * ps; q <= 3; q++, o += ps) { int r = buf[o] & 255, g = buf[o + 1] & 255, b = buf[o + 2] & 255, mn = Math.min(r, Math.min(g, b)); if (mn > 130 && Math.max(r, Math.max(g, b)) - mn < 45) return true; } return false; }

    // ---------- the comb ----------
    boolean lock, over; double E0; float v; private double movedT = -1; private int still, noFit, emptied, overdue, emptyN;                 // E0: where parcel number 0 is (or would be by now)
    private int np; private final float[] pY = new float[48];
    static final int M = 128; private final int[] id = new int[M]; private final int[][] vote = new int[M][4]; private final byte[] col = new byte[M]; private final double[] tSend = new double[M], sendY = new double[M];
    private final double[] flT = new double[16], flY = new double[16]; private final int[] flD = new int[16]; private int nf;                                                       // yellow parcels on their way up: they cover the ones above
    int conf, sent, best; int tgt; private double tgtT; int lost, retries;                                                                                        // conf: parcels surely sorted, sent: swipes sent
    float lat = 0.085f, latDev = 0.012f; private int latN;
    double startT; private float pitch() { return PITCH * s; }
    private int slot(int k) { int i = k & M - 1; if (id[i] != k) { id[i] = k; Arrays.fill(vote[i], 0); col[i] = 0; tSend[i] = -9; } return i; }
    double place(int k) { return E0 - pitch() * k; }
    /** The first 22 px below the chute are drawn squeezed together: a new parcel appears 9.3 px lower than its place in the comb. */
    private double seen(double E) { double d = E - ySpawn(); return d < 22.4 * s ? ySpawn() + 9.34 * s + 0.583 * d : E; }
    private double comb(double y) { double d = y - ySpawn(); return d < 22.4 * s ? ySpawn() + (d - 9.34 * s) / 0.583 : y; }
    int colour(int k) { int i = k & M - 1; return id[i] == k ? col[i] : 0; }
    float yEnd() { return yc + END * s; }
    float ySpawn() { return yc + SPAWN * s; }

    // ---------- orders for the finger ----------
    static final int QM = 16; int nq; final int[] qId = new int[QM], qDir = new int[QM]; boolean flush;                                             // swipes to send now, in this order; flush: forget those that still wait
    int maxAhead = 6, limit = Integer.MAX_VALUE; boolean hands = true;                                                                                 // limit: stop after so many swipes (free test rounds)
    int burst;                                                                                                                                        // wait for so many parcels and send them in one go (test)
    boolean freshOnly;                                                                                                                                // only take a round from its very first parcel
    String state = ""; final StringBuilder log = new StringBuilder(); double lastT = -1; int frames;
    void log(String m) { if (log.length() > 90000) log.delete(0, 30000); log.append(String.format(Locale.US, "%.3f ", lastT < 0 ? 0 : lastT % 10000)).append(m).append('\n'); }

    int dir(int colour) { return colour == chute[0] ? LEFT : colour == chute[1] ? UP : RIGHT; }
    /** The finger really went down for this swipe at that time. */
    void sentAt(int k, double when) { int i = k & M - 1; if (id[i] == k) tSend[i] = when; }

    /** One picture, taken at t; now is the moment of the decision. New swipes are in qId/qDir (nq of them). */
    void onFrame(double t, double now) {
        nq = 0; flush = false; frames++; double before = lastT; lastT = t; if (before >= 0 && t <= before) return;
        if (!layout(t)) { state = "open Parcel Panic"; emptyN = 0; return; }
        strips(); ne = 0; edges(cl, vl); edges(cr, vr); bE = findBracket(lock ? (float) place(conf) : -1); bc = 0; if (bE > 0) { float z = (float) seen(bE); for (int i = 0; i < ne; i++) if (Math.abs(eY[i] - z) < 2.4f * s && (!lock || tgt < 0 || colour(tgt) == 0 || colour(tgt) == eC[i])) { if (z == bE) bE = eY[i]; bc = eC[i]; break; } if (!sure) { boolean fit = false; if (lock) for (int k = conf; k <= sent; k++) if (Math.abs(bE - (place(k) + (movedT > 0 ? v * (t - movedT) : 0))) < 5 * s) fit = true; if (!fit) bE = -1; } } boolean none = bare(); if (!none) bareT = t;
        if (over) {
            state = "round over"; if (none) { if (++emptyN >= 3) startRound(); return; } emptyN = 0;
            // there's no bracket after the end of a round. So if it's there and the belt moves on, that was only a hiccup
            if (bE < 0) { back = 0; return; }
            if (back == 0 || bE < backY - 2 * s) { back = 1; backY = bE; return; } if (bE < backY + 1.5f * s || ++back < 3) return;
            log(String.format(Locale.US, "the belt moves again, on with parcel %d", conf)); over = false; back = 0; sent = conf; flush = true; Arrays.fill(id, -1); E0 = bE + pitch() * conf; movedT = t; tgt = conf; tgtT = t; bareT = t; noFit = 0; overdue = 0; ready = 2; read(t); keep(); return;
        }
        if (!lock) { seek(t, now); return; }
        if (none && t - bareT > 0.12 + 1.35 * pitch() / Math.max(60 * s, v)) { end(t); emptyN = 3; log(String.format(Locale.US, "no new parcels: %d sorted, %d sent", conf, sent)); return; }      // one comes every 80.7 px, unless the round is over
        follow(t); if (over || !lock) return; read(t); decide(t, now); keep();
        state = String.format(Locale.US, "%d sorted · %.1f per second", conf, v / pitch());
    }
    String dump() { StringBuilder b = new StringBuilder(); for (int i = 0; i < ne; i++) b.append(String.format(Locale.US, "%.2f%c%s%d ", eY[i], NAME.charAt(eC[i]), eF[i] ? "" : "'", eY[i] == bE ? 1 : 0)); b.append(String.format(Locale.US, " bracket %.2f", bE)); return b.toString(); }
    int ends, endN; private void end(double t) { over = true; ends++; endN = conf; }
    private void keep() { np = 0; for (int i = 0; i < ne; i++) pY[np++] = eY[i]; }
    private boolean bare() { int n = 0; for (int y = ya; y < yb; y++) if (cl[y] != 0 && cl[y] < 8 && y < yc + 480 * s) n++; return n < 12 * s; }

    /** Finds the parcel with the bracket and starts the numbering there. */
    private void seek(double t, double now) {
        state = freshOnly ? "waiting for a new round" : "waiting for the first parcel"; if (bare()) { emptyN++; np = 0; return; } boolean fresh = emptyN >= 3;
        if (bE < 0 || bc == 0) { if (ne > 1 && bE < 0) emptyN = 0; keep(); return; } if (freshOnly && !(fresh && bE < ySpawn() + 45 * s)) { state = "waiting for a new round"; emptyN = 0; return; }
        // the same parcel a moment ago gives the speed
        float at = bE; startRound(); lock = true; E0 = at; movedT = t; startT = t; v = 108 * s; vKnown = at < ySpawn() + 24 * s; vN = 0; ready = vKnown ? 0 : 10; log(String.format(Locale.US, "first parcel at %.1f", E0)); read(t); keep(); state = "go";
    }
    private int back; private float backY; private boolean vKnown; private int ready;                                          // pictures to wait before the first swipe

    /** Moves the comb along and corrects it with what the picture shows. */
    private void follow(double t) {
        double dt = t - movedT; float P = pitch(), mv = (float) (v * dt);
        // the same picture again (or the belt stands still)?
        int same = 0; for (int i = 0; i < ne; i++) for (int j = 0; j < np; j++) if (Math.abs(eY[i] - pY[j]) < 0.3f) { same++; break; }
        if (ne > 0 && same == ne && mv > 0.7f) { still++; if (dt > 0.5) { end(t); emptyN = 0; log(String.format(Locale.US, "the belt stopped: %d sorted, %d sent, bracket on %d", conf, sent, tgt)); } hold = true; return; }
        hold = false; still = 0; live += Math.min(dt, 0.04); double Ep = E0 + mv + 2.3f * s * dt * dt; boolean gap = dt > 0.045;
        // the parcel with the bracket is certainly on the belt, flying ones never have it
        float r = 0; boolean got = false; double yb = bE;
        if (bE > 0) {
            if (vi > 0 && (dt >= 0.045 || yb < by[vi - 1 & 7] - 0.9f || yb > by[vi - 1 & 7] + 0.8f * P || bt[vi - 1 & 7] != movedT)) vi = 0; bt[vi & 7] = t; by[vi & 7] = (float) yb; vi++;
            if (!sure) vi = 0; if (vi >= 7 && bE < yc + 470 * s) { int o = vi - 7 & 7; float m = (float) ((yb - by[o]) / (t - bt[o])); if (Math.abs(m - v) > 0.16f * v + 16 * s) { log(String.format(Locale.US, "speed is %.0f, not %.0f", m, v)); v = m; vKnown = true; vN = 0; vi = 0; E0 = yb + P * Math.rint((Ep - yb) / P); Ep = E0; } }
        }
        if (bE > 0) {
            double bestD = 1e9; int bk = -1; for (int k = conf; k <= sent; k++) { int c = colour(k); if (c != 0 && bc != 0 && c != bc) continue; double d = yb + P * k - Ep; double q = Math.abs(d) - (gap && fits(yb + P * k) ? P : 0); if (q < bestD) { bestD = q; bk = k; } }
            if (bk >= 0) { double d = yb + P * bk - Ep; if (Math.abs(d) < (vKnown ? 0.12f * P + 0.15f * mv : 0.4f * P)) { r = (float) d; got = true; noFit = 0; } else if (gap && (conf == sent || fits(yb + P * bk)) || ++noFit >= 3) { log(String.format(Locale.US, "belt found again: moved %.0f px in %.0f ms (expected %.0f), bracket on %d", Ep + d - E0, dt * 1000, mv, bk)); E0 = Ep + d; movedT = t; noFit = 0; return; } }
        }
        if (!got) {                                                                      // no bracket to be seen: parcels whose colour is known and that sit about where they should
            int n = 0; float gate = vKnown ? (3 + 0.1f * mv) * s : 0.3f * P; for (int i = 0; i < ne && n < res.length; i++) { if (!eF[i]) continue; double y = comb(eY[i]), k = Math.rint((Ep - y) / P); float q = (float) (y - (Ep - P * k)); if (Math.abs(q) < gate && k >= conf && k <= (Ep - ySpawn()) / P + 1 && (colour((int) k) == eC[i] || colour((int) k) == 0 && !vKnown)) res[n++] = q; }
            if (n > 0) { Arrays.sort(res, 0, n); r = (n & 1) == 1 ? res[n / 2] : (res[n / 2 - 1] + res[n / 2]) / 2; got = true; }
        }
        if (got && !vKnown) { E0 = Ep + r; if (dt > 0.004) { if (vN == 0) vSum = 0; vSum += (float) (v + r / dt); if (++vN >= 9) { v = Math.max(20 * s, vSum / vN); vKnown = true; vN = 0; } } }
        else if (got) { E0 = Ep + 0.5f * r; if (!gap) v += Math.max(-9 * s, Math.min(9 * s, (float) ((t - startT < 0.8 ? 0.04f : 0.025f) * r / Math.max(0.006, dt)))); v += 4.6f * s * dt; }
        else { E0 = Ep; v += 4.6f * s * dt; }
        movedT = t;
    }
    /** Do the colours that are already known fit if parcel 0 is at b? */
    private boolean fits(double b) { float P = pitch(); int ok = 0, bad = 0; for (int j = 0; j < ne; j++) { if (!eF[j]) continue; double y = comb(eY[j]), kk = Math.rint((b - y) / P); if (Math.abs(y - (b - P * kk)) > 2.5f * s) continue; int c = colour((int) kk); if (c == 0) continue; if (c == eC[j]) ok++; else bad++; } return ok >= 2 && bad == 0; }
    private final float[] by = new float[8]; private final double[] bt = new double[8]; private int vi;
    private final float[] res = new float[64]; private int vN; private float vSum; private boolean hold;

    /** Collects the colours of all parcels on the belt and finds the bracket. */
    private void read(double t) {
        if (hold) return; float P = pitch(); int top = (int) Math.floor((E0 - ySpawn() + 1.5f * s) / P);
        for (int k = conf; k <= top && k < conf + 12; k++) {
            double E = place(k); if (E > yEnd() + 6 * s) continue; int i = slot(k), hid = covered(E, t), a = (hid & 1) != 0 ? 0 : at(seen(E), cl), b = (hid & 2) != 0 ? 0 : at(seen(E), cr); if (a > 0 && b > 0 ? a == b : (a > 0) != (b > 0) && a >= 0 && b >= 0) { if (a > 0) vote[i][a]++; if (b > 0) vote[i][b]++; }     // both sides must agree, unless one is hidden
            int m = 1; for (int q = 2; q <= 3; q++) if (vote[i][q] > vote[i][m]) m = q; int o = 0; for (int q = 1; q <= 3; q++) if (q != m) o = Math.max(o, vote[i][q]); int need = v > 420 * s ? 4 : 6; byte was = col[i];
            col[i] = (byte) (vote[i][m] >= need && vote[i][m] >= 3 * o + 1 ? m : 0); if (was != 0 && col[i] != was && k >= sent) log("parcel " + k + ": " + NAME.charAt(was) + " became " + NAME.charAt(col[i]) + " " + Arrays.toString(vote[i]));
        }
        int g = -1; if (bE > 0) { double k = Math.rint((E0 - bE) / P); if (Math.abs(bE - (E0 - P * k)) < 0.2f * P && k >= conf && k <= sent + 1) g = (int) k; } if (g >= 0) { tgt = g; tgtT = t; } else tgt = -1;
        newest = top;
    }
    private float bE = -1; private int bc, newest; private double bareT = -9;
    /** Which sides of this place may be hidden by a parcel on its way to a chute (1 left, 2 right)? The flights were measured in the recording. */
    private int covered(double E, double t) {
        int hid = 0; for (int j = 0; j < flT.length; j++) { double f = (t - flT[j]) * 60; if (f < -0.5 || f > 13) continue; double far = Math.max(0.6, (flY[j] - (yc + 40 * s)) / (166 * s)), up = f < 0 ? 0 : (22 * f - 0.55 * f * f) * far * s; if (Math.abs(flY[j] - up - E) > 36 * s) continue;
            if (flD[j] == UP) hid = 3; else if (f < 7) hid |= flD[j] == LEFT ? f < 1.6 ? 3 : 1 : f < 1.6 ? 3 : 2; } return hid;
    }

    private void decide(double t, double now) {
        float P = pitch(); if (hold) return;
        // ---- which swipes have landed? ----
        int c0 = conf; if (tgt > conf) { if (tgt > sent) { log("bracket on " + tgt + " but only " + sent + " sent"); sent = tgt; } done(tgt, t); }
        else if (tgt < 0 && sent > conf && t - tSend[conf & M - 1] > 0.03) { double E = seen(place(conf)); int a = at(E, cl), b = at(E, cr), c = colour(conf); if ((a < 0 || b < 0) && a != c && b != c) { if (++emptied >= 2) done(conf + 1, t); } else emptied = 0; } else emptied = 0;
        if (place(conf) > yEnd() + 10 * s) { end(t); emptyN = 0; log("parcel " + conf + " fell off the end"); return; }
        // ---- a swipe that never arrived? (a frozen game hasn't lost anything yet, so only time with a moving belt counts) ----
        int fly = sent - conf; if (fly > 0 && tgt == conf) {
            double last = tSend[sent - 1 & M - 1], left = (yEnd() - sendY[sent - 1 & M - 1]) / Math.max(30, v), wait = Math.max(lat + 5 * latDev + 0.055, Math.min(0.55, 0.45 * left)); if (last > 0 && now - last > wait && live - liveAt[sent - 1 & M - 1] > wait) { if (++overdue >= 2) { lost += fly; retries++; failed(conf); log(String.format(Locale.US, "%d swipe(s) lost at parcel %d after %.0f ms, again", fly, conf, (now - last) * 1000)); if (limit == Integer.MAX_VALUE) { sent = conf; flush = true; fly = 0; } overdue = 0; } } else overdue = 0;
        } else overdue = 0;
        // ---- next swipes ----
        if (!hands || !vKnown || ready > 0 && --ready >= 0) return; double p = (place(conf) - ySpawn()) / ((END - SPAWN) * s), every = P / Math.max(30, v), cycle = lat + 0.02;
        // Parcels of the same colour in a row can go out together: if a swipe gets lost, no other one hits a wrong parcel. Different colours only overlap when there's no time to wait for the bracket.
        double left = (yEnd() - place(conf)) / Math.max(30, v); int ahead; if (every > cycle / 1.35) ahead = left > cycle + 0.05 ? 1 : left > cycle ? 2 : 3; else ahead = p < 0.36 ? 1 : p < 0.46 ? 2 : p < 0.56 ? 3 : p < 0.66 ? 4 : 7; ahead = Math.min(ahead, maxAhead); fast = every <= cycle / 1.35;
        if (burst > 1 && sent < burst) { boolean all = true; for (int k = conf; k < burst; k++) if (colour(k) == 0) all = false; if (!all || tgt != conf) return; ahead = burst; }
        while (sent <= newest && sent < limit && nq < QM && sent - conf < 9) {
            int i = slot(sent), n = sent - conf; if (col[i] == 0) break; boolean same = !strict; for (int k = conf; k < sent; k++) if (colour(k) != col[i]) same = false;
            if (n > 0 && n >= ahead && (!same || burst > 1)) break; if (n > 0 && !same && tSend[conf & M - 1] > 0 && now - tSend[conf & M - 1] > lat + 3 * latDev + 0.03) break; if (n == 0 && tgt != conf && t - tgtT > 0.02 && !(ahead > 1 && now - lastDone < 0.08)) break;       // the bracket must be on the first one
            if (n > 0 && !same) risky++; qId[nq] = sent; qDir[nq] = dir(col[i]); lv[i] = (byte) level; nq++; tSend[i] = now; sendY[i] = place(sent); liveAt[i] = live; sent++;
        }
    }
    // How long a swipe takes and the pause after it (ms). It starts slow and safe and gets shorter while a lost swipe does no harm yet.
    static final int[][] LEVEL = {{45, 14}, {30, 12}, {18, 9}, {10, 7}}; int level = 1; boolean learn = true, strict; final int[] good = new int[LEVEL.length], bad = new int[LEVEL.length]; final boolean[] blocked = new boolean[LEVEL.length]; private final byte[] lv = new byte[M]; private final int[] notBefore = new int[LEVEL.length], fails = new int[LEVEL.length];
    private void worked(int k) { int l = lv[k & M - 1]; good[l]++; if (learn && l == level && good[l] >= 22 && bad[l] <= 0.02f * good[l] && l + 1 < LEVEL.length && !blocked[l + 1] && conf >= notBefore[l + 1] && v < 520 * s) { level++; good[level] = bad[level] = 0; log("swipes of " + LEVEL[level][0] + " ms from now on"); } }
    private void failed(int k) { int l = lv[k & M - 1]; bad[l]++; if (learn && l > 0 && (good[l] < 22 || bad[l] > 0.03f * good[l] + 1)) { notBefore[l] = conf + (60 << Math.min(5, fails[l]++)); if (level >= l) { level = l - 1; log("swipes of " + LEVEL[l][0] + " ms aren't reliable, back to " + LEVEL[level][0]); } } }
    boolean fast; int risky;                                                                                                                          // risky: swipes sent before the one of another colour in front was confirmed
    double lastDone = -9; private double live; private final double[] liveAt = new double[M];                                                          // live: time that passed while the belt was moving
    /** Everything before number k is sorted. */
    private void done(int k, double t) {
        for (int n = conf; n < k; n++) { int i = n & M - 1; if (id[i] == n && tSend[i] > 0) { worked(n); if (n == k - 1) { float q = (float) (t - tSend[i]); if (q > 0.01f && q < 0.4f) { if (latN++ == 0) lat = q; else { float d = q - lat; lat += 0.08f * d; latDev += 0.08f * (Math.min(0.06f, Math.abs(d)) - latDev); } } } flT[nf & 15] = t; flY[nf & 15] = place(n); flD[nf & 15] = dir(col[i]); nf++; } }
        conf = k; best = Math.max(best, conf); emptied = 0; overdue = 0; lastDone = t; if (sent < conf) sent = conf;
    }
}
