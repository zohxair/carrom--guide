package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Head of the bot for the magnet game. The red magnet follows the finger, loose nuts within its reach hang on as a tail, and blue magnets tear off the tail
 * from the nut that touches them. There are always twelve loose nuts, so the score depends on how quickly the next one is reached without losing the tail.
 *
 * The brain keeps its own copy of the tail ({@link MagnetRope}), moves it along with the magnet and corrects it with every picture. {@link MagnetPlan} tries
 * out ways to go on, always a little ahead of time: the way the magnet takes in the next moments is already on its way to the phone as touches.
 */
final class MagnetBrain {
    static final int LOOK = 0, READY = 1, PLAY = 2, OVER = 3; volatile int phase = LOOK; volatile String state = "looking for the game…"; MagnetEyes eyes = new MagnetEyes(); int w = 540, h = 1170; double f = 1, since; final StringBuilder log = new StringBuilder();
    static final double DT = MagnetRope.DT, GAME = 29.9;
    boolean press; double pressX, pressY; volatile boolean down = false; private double pressedAt = -1, seenField = -1, goneT = -1; private int presses = 0;

    void note(double t, String s) { if (log.length() < 200000) log.append(String.format(Locale.US, "%.3f %s\n", t - since, s)); }

    // ---------- the way of the magnet, one place every 1/120 s ----------
    private static final int PN = 4096; private final float[] wayX = new float[PN], wayY = new float[PN]; private long wayEnd = 0; private boolean way = false;
    private static long idx(double t) { return (long) Math.floor(t / DT); }
    private double wx(long k) { return wayX[(int) (Math.min(k, wayEnd) & (PN - 1))]; } private double wy(long k) { return wayY[(int) (Math.min(k, wayEnd) & (PN - 1))]; }
    private void put(long k, double x, double y) { int i = (int) (k & (PN - 1)); wayX[i] = (float) x; wayY[i] = (float) y; if (k > wayEnd) wayEnd = k; }
    private void stay(double t, double x, double y) { long k = idx(t); wayEnd = k - 40; for (long i = k - 40; i <= k + 2; i++) put(i, x, y); way = true; }

    // ---------- the finger ----------
    volatile double lag = 0.042; double offX = 0, offY = 0; private static final int FN = 2048; private final double[] ft = new double[FN]; private final float[] fx = new float[FN], fy = new float[FN]; private int fn = 0;
    /** Where the finger has to be at this moment (picture pixels), so that the magnet is where it should be when the touch arrives. */
    synchronized boolean target(double now, double[] o) { if (!way || phase != PLAY || !down) return false; double k = (now + lag) / DT; long a = (long) Math.floor(k); double q = k - a; o[0] = wx(a) + (wx(a + 1) - wx(a)) * q - offX; o[1] = wy(a) + (wy(a + 1) - wy(a)) * q - offY; return true; }
    synchronized void went(double now, double x, double y) { int i = fn & (FN - 1); ft[i] = now; fx[i] = (float) x; fy[i] = (float) y; fn++; }
    private boolean finger(double t, double[] o) { int hi = fn - 1, lo = Math.max(0, fn - FN + 1); if (hi < lo || t < ft[lo & (FN - 1)]) return false; int k = hi; while (k > lo && ft[k & (FN - 1)] > t) k--; int a = k & (FN - 1), b = Math.min(hi, k + 1) & (FN - 1); double d = ft[b] - ft[a], q = d > 1e-6 ? Math.max(0, Math.min(1, (t - ft[a]) / d)) : 0; if (d > 0.03) q = 0; o[0] = fx[a] + (fx[b] - fx[a]) * q; o[1] = fy[a] + (fy[b] - fy[a]) * q; return true; }
    // how late is the magnet behind the finger, and how far beside it? One column for each possible delay
    private static final int LN = 25; private final double[] lmx = new double[LN], lmy = new double[LN], lv = new double[LN], lw = new double[LN]; private int lagSeen = 0; double follow = 0; private final double[] tmp = new double[2];
    private static double lagOf(double j) { return 0.010 + 0.005 * j; }
    private void learnLag(double t) {
        int n = 0; for (int j = 0; j < LN; j++) { if (!finger(t - lagOf(j), tmp)) continue; double ex = eyes.hx - tmp[0], ey = eyes.hy - tmp[1], a = Math.max(0.012, 1 / (lw[j] + 1)); lw[j]++; double dx = ex - lmx[j], dy = ey - lmy[j]; lmx[j] += a * dx; lmy[j] += a * dy; lv[j] += a * (dx * dx + dy * dy - lv[j]); n++; }
        lagSeen++; if (n < LN || lagSeen < 45) { if (lagSeen > 8 && lagSeen < 45) { int j = 7; if (lw[j] > 5) { offX = lmx[j]; offY = lmy[j]; } } return; }
        int b = 0; double worst = 0; for (int j = 0; j < LN; j++) { if (lv[j] < lv[b]) b = j; worst = Math.max(worst, lv[j]); } if (worst < 60 * f * f || worst < 4 * lv[b]) return;      // moved too little to tell
        double q = b; if (b > 0 && b < LN - 1) { double c = lv[b - 1] - 2 * lv[b] + lv[b + 1]; if (c > 1e-6) q += Math.max(-0.5, Math.min(0.5, 0.5 * (lv[b - 1] - lv[b + 1]) / c)); }
        follow = Math.sqrt(lv[b]); double L = lagOf(q); lag += Math.max(-0.001, Math.min(0.001, L - lag)); offX += 0.05 * (lmx[b] - offX); offY += 0.05 * (lmy[b] - offY);
    }

    // ---------- the tail ----------
    final MagnetRope rope = new MagnetRope(); double ropeT = -1; private double lastHX, lastHY; int number = 0, wrongFor = 0, wrongNum = -1, best = 0, thefts = 0, stolen = 0, picked = 0; double matched = 1, rms = 0;
    private void carry(double t) {
        if (ropeT < 0) { ropeT = t; lastHX = eyes.hx; lastHY = eyes.hy; rope.n = 0; rope.head(lastHX, lastHY); return; } if (t - ropeT > 0.5) ropeT = t - 0.5;
        int k = (int) Math.floor((t - ropeT) / DT + 1e-6); ropeT += Math.max(0, k) * DT; int take = Math.max(0, k);
        if (rope.n >= 4 && lastM >= 3) {      // the game doesn't always move on evenly from picture to picture: one step fewer or one more, whatever fits what is seen
            double bestE = 1e9; int from = Math.max(0, k - 1), to = k + 1; for (int q = from; q <= to; q++) { trial.copy(rope); for (int i = 1; i <= q; i++) trial.step(lastHX + (eyes.hx - lastHX) * i / q, lastHY + (eyes.hy - lastHY) * i / q); double e = misfit(trial); if (Math.abs(debt + q - k) > 2) e += 5; if (q != k && Math.abs(debt + q - k) >= Math.abs(debt)) e = e * 1.3 + 0.5; else if (q != k) e = e * 1.1 + 0.1; if (e < bestE) { bestE = e; take = q; } } if (take != k) { slips++; debt += take - k; }
        }
        if (take == 0) return; double x0 = lastHX, y0 = lastHY; for (int i = 1; i <= take; i++) { double q = (double) i / take, x = x0 + (eyes.hx - x0) * q, y = y0 + (eyes.hy - y0) * q; rope.step(x, y); for (int j = eyes.nuts - 1; j >= 0; j--) if (Math.hypot(eyes.nx[j] - x, eyes.ny[j] - y - 3) < 39.5 && t - eyes.since[j] > 0.02) { eyes.taken(eyes.nx[j], eyes.ny[j], t); eyes.drop(j); join(); picked++; } } lastHX = eyes.hx; lastHY = eyes.hy;
    }
    private final MagnetRope trial = new MagnetRope(); int slips = 0; private int debt = 0;
    /** How far are the nuts of this tail from the ones that are seen, on average? */
    private double misfit(MagnetRope r) {
        double e = 0; int c = 0, st = Math.max(1, r.n / 40); for (int i = 1; i <= r.n; i += st) { float x = r.x[i], y = r.y[i]; if (hiddenAt(x, y)) continue; float b = 15 * 15; for (int j = 0; j < lastM; j++) { float a = dx[j] - x; if (a > 15 || a < -15) continue; float d = dy[j] - y; d = a * a + d * d; if (d < b) b = d; } e += Math.sqrt(b); c++; } return c == 0 ? 0 : e / c;
    }
    private void join() { rope.add(); if (cutI > 0) cutI++; for (int i = rope.n; i > 1; i--) { px[i] = px[i - 1]; py[i] = py[i - 1]; pt[i] = pt[i - 1]; } pt[1] = -1; }
    private void correct(double t) {
        if (eyes.number >= 0) { if (eyes.number == rope.n) wrongFor = 0; else { if (eyes.number == wrongNum) wrongFor++; else wrongFor = 1; wrongNum = eyes.number;
                if (wrongFor >= 2) { int was = rope.n; if (wrongNum < rope.n) { if (rope.n - wrongNum > 2 || wrongFor >= 6) { thefts++; if (rope.n - wrongNum >= Math.max(6, 0.25 * rope.n)) bigLosses++; stolen += rope.n - wrongNum; note(t, String.format(Locale.US, "%d nuts lost: %d left", was - wrongNum, wrongNum)); rope.n = wrongNum; wrongFor = 0; cutI = 0; } } else if (wrongFor >= 3) { while (rope.n < wrongNum && rope.n < MagnetRope.MAX - 1) join(); wrongFor = 0; if (wrongNum - was > 2) note(t, "the tail was " + was + " in my head, really " + wrongNum); } } }
            number = eyes.number; best = Math.max(best, number); }
        chain(t); if (lastM > 0) remember(lastM, t); held(t);
    }
    private int lastM = 0;
    /** A nut that a blue magnet holds is gone in a moment, with everything behind it: the plans don't count on that part any more. If nothing happens it was only a touch. */
    private double cutT = -9; private int cutI = 0, cutSeen = 0, holds = 0;
    private void held(double t) {
        if (cutI > 0 && (t - cutT > 0.26 || cutI > rope.n)) cutI = 0; int found = 0;
        for (int i = 1; i <= rope.n && found == 0; i++) { if (pt[i] != t) continue; for (int m = 0; m < plan.mags; m++) { double a = px[i] - plan.mx[m], b = py[i] - plan.my[m]; if (a * a + b * b < 28.6 * 28.6) { found = i; break; } } }
        if (found == 0) { cutSeen = 0; return; } if (++cutSeen < 2 || cutI > 0 && found >= cutI) return; if (cutI == 0) { cutT = t; holds++; } cutI = found;
    }
    // which of the nuts in the picture is which nut of the tail? Neighbours are 19.5 apart, every nut lies partly under the next one (so it shows where the tail
    // goes on), and none is far from where it is expected: the cheapest way through all of them
    private static final int C = 12, DN = MagnetRope.MAX; private final float[] dx = new float[DN], dy = new float[DN]; private final int[] succ = new int[DN]; private final int[][] cand = new int[DN + 1][C + 1], from = new int[DN + 1][C + 1]; private final float[][] cost = new float[DN + 1][C + 1]; private final int[] cn = new int[DN + 1], pickOf = new int[DN + 1]; private final float[] px = new float[DN + 1], py = new float[DN + 1]; private final double[] pt = new double[DN + 1];
    private boolean hiddenAt(double x, double y) { return Math.abs(x - eyes.hx) < 36 && y - eyes.hy > -46 && y - eyes.hy < 46 || y < 436; }
    private void chain(double t) {
        int n = rope.n, m = lastM; if (n == 0) return; final float R = 60, L = 19.5f; float[] ux = eyes.dirX, uy = eyes.dirY;
        // first the easy way: every nut that is seen where it was expected is moved there gently; only for the others the whole chain has to be sorted out
        int seen = 0, found = 0; double e2 = 0; java.util.Arrays.fill(used, 0, m, 0); for (int i = 1; i <= n; i++) { near[i] = -1; float x = rope.x[i], y = rope.y[i], bd = 13 * 13; for (int j = 0; j < m; j++) { float a = dx[j] - x, b = dy[j] - y; if (a > 13 || a < -13 || b > 13 || b < -13) continue; float d = a * a + b * b; if (d >= bd) continue; if (i < n && d > 9 && (ux[j] != 0 || uy[j] != 0) && ux[j] * (rope.x[i + 1] - x) + uy[j] * (rope.y[i + 1] - y) < -6) continue; bd = d; near[i] = j; } if (near[i] >= 0) used[near[i]]++; if (near[i] >= 0 || !hiddenAt(x, y)) seen++; if (near[i] >= 0) { found++; e2 += bd; } }
        int free = 0; for (int j = 0; j < m; j++) if (used[j] == 0) free++; double q0 = seen > 0 ? (double) found / seen : 1; matched += 0.15 * (q0 - matched); if (found > 0) rms += 0.08 * (Math.sqrt(e2 / found) - rms);
        for (int i = 1; i <= n; i++) if (near[i] >= 0) { int j = near[i]; float ex = dx[j] - rope.x[i], ey = dy[j] - rope.y[i], al = 0.35f, g = 0.045f; rope.x[i] += al * ex; rope.y[i] += al * ey; rope.u[i] += (al - g) * ex; rope.w[i] += (al - g) * ey; }
        if (free <= 1 + n / 25 || free < 0.06 * m) { for (int i = 1; i <= n; i++) { int j = near[i]; if (j >= 0) { px[i] = dx[j]; py[i] = dy[j]; pt[i] = t; } else pt[i] = -1; } return; } sorted++;
        for (int j = 0; j < m; j++) { succ[j] = -1; if (ux[j] == 0 && uy[j] == 0) continue; float bd = 1e9f; for (int k = 0; k < m; k++) { if (k == j) continue; float a = dx[k] - dx[j], b = dy[k] - dy[j]; if (a > 34 || a < -34 || b > 34 || b < -34) continue; float al = a * ux[j] + b * uy[j], ac = Math.abs(a * uy[j] - b * ux[j]); if (al < 9 || al > 33 || ac > 13) continue; float d = Math.abs(al - 20.5f) + 1.5f * ac; if (d < bd) { bd = d; succ[j] = k; } } }
        if (q0 < 0.45) lostFor++; else lostFor = 0; if (lostFor >= 3 && matched < 0.6 && rebuild(m, t)) { lostFor = 0; return; }
        float[] dd = tmpD; for (int i = 1; i <= n; i++) {
            float x = rope.x[i], y = rope.y[i]; int k = 0; int[] c = cand[i]; if (i > 1) for (int b = 0; b < cn[i - 1] && k < C / 2; b++) { int q = succ[cand[i - 1][b]]; if (q < 0) continue; boolean known = false; for (int g = 0; g < k; g++) if (c[g] == q) known = true; if (!known) { float a = dx[q] - x, e = dy[q] - y; dd[k] = a * a + e * e; c[k++] = q; } }
            int k0 = k; for (int j = 0; j < m; j++) { float a = dx[j] - x, b = dy[j] - y; if (a > R || a < -R || b > R || b < -R) continue; float d = a * a + b * b; if (d > R * R) continue; boolean known = false; for (int g = 0; g < k0; g++) if (c[g] == j) known = true; if (known) continue; int p = k < C ? k++ : d < dd[C - 1] ? C - 1 : -1; if (p < 0) continue; while (p > k0 && dd[p - 1] > d) { dd[p] = dd[p - 1]; c[p] = c[p - 1]; p--; } dd[p] = d; c[p] = j; } cn[i] = k;
            float len = Math.max(18, Math.min(29, (float) Math.hypot(x - rope.x[i - 1], y - rope.y[i - 1]))) * 0.6f + L * 0.4f; boolean hid = hiddenAt(x, y); int pk = i > 1 ? cn[i - 1] : 0; for (int a = 0; a <= k; a++) {      // the last one: not to be seen
                float un = a == k ? (hid ? 0.3f : 4.5f) : Math.min(5, (float) Math.sqrt(dd[a]) / 14f), bestC = 1e9f; int bf = 0; if (a < k && i == n && (ux[c[a]] != 0 || uy[c[a]] != 0)) un += 2;
                for (int b = 0; b <= pk; b++) {
                    float ax, ay, w = 3; int q = -1; if (i == 1) { ax = rope.x[0]; ay = rope.y[0]; } else if (b < pk) { q = cand[i - 1][b]; ax = dx[q]; ay = dy[q]; } else { ax = rope.x[i - 1]; ay = rope.y[i - 1]; w = 9; } float bx, by; if (a < k) { bx = dx[c[a]]; by = dy[c[a]]; } else { bx = x; by = y; w = 9; }
                    float gx = bx - ax, gy = by - ay, g = (float) Math.sqrt(gx * gx + gy * gy), e = g > len ? (g - len) / (w + 2) : (len - g) / w, z = Math.min(w > 5 ? 5 : 20, e * e) + (i > 1 ? cost[i - 1][b] : 0); if (z >= bestC) continue;
                    if (q >= 0 && a < k) { if (ux[q] == 0 && uy[q] == 0) z += 3; else if (g > 1) z += 7 * (1 - (gx * ux[q] + gy * uy[q]) / g); if (z >= bestC) continue; }
                    if (a < k && i > 2) { int s = b; for (int v = i - 1, u = 0; v >= 1 && u < 14; v--, u++) { if (s < cn[v] && cand[v][s] == c[a]) { z += 25; break; } s = from[v][s]; } if (z >= bestC) continue; }        // no nut twice
                    bestC = z; bf = b; }
                cost[i][a] = bestC + un; from[i][a] = bf; } }
        int a = 0; for (int b = 1; b <= cn[n]; b++) if (cost[n][b] < cost[n][a]) a = b; for (int i = n; i >= 1; i--) { pickOf[i] = a < cn[i] ? cand[i][a] : -1; a = from[i][a]; }
        for (int i = 1; i <= n; i++) { int j = pickOf[i]; if (j < 0) { if (near[i] < 0) pt[i] = -1; else { px[i] = dx[near[i]]; py[i] = dy[near[i]]; pt[i] = t; } continue; } float x = rope.x[i], y = rope.y[i], ex = dx[j] - x, ey = dy[j] - y; double e = Math.sqrt(ex * ex + ey * ey), dt = t - pt[i];
            if (e > 9) {      // it is somewhere else than expected: take over place and speed from the pictures
                float vx = x - rope.u[i], vy = y - rope.w[i]; int q = -1; for (int k = 1; k <= 8 && q < 0; k++) { if (i - k >= 1 && near[i - k] >= 0) q = i - k; else if (i + k <= n && near[i + k] >= 0) q = i + k; } if (q > 0) { vx = rope.x[q] - rope.u[q]; vy = rope.y[q] - rope.w[q]; } float v = (float) Math.sqrt(vx * vx + vy * vy); if (v > 16) { vx *= 16 / v; vy *= 16 / v; } rope.x[i] = dx[j]; rope.y[i] = dy[j]; rope.u[i] = dx[j] - vx; rope.w[i] = dy[j] - vy; }
            px[i] = dx[j]; py[i] = dy[j]; pt[i] = t; }
    }
    private int lostFor = 0; int rebuilt = 0; private float[] ox = new float[DN], oy = new float[DN]; private int om = 0; private double ot = -1; private final int[] line = new int[DN + 8], bestLine = new int[DN + 8];
    /** Lost it: start at the magnet and go from nut to nut the way they lie on each other. */
    private boolean rebuild(int m, double t) {
        int n = rope.n; if (n < 4 || m < 3) return false; boolean[] pred = new boolean[m]; for (int j = 0; j < m; j++) if (succ[j] >= 0) pred[succ[j]] = true; double bs = -1e9; int bl = 0; double hx = rope.x[0], hy = rope.y[0];
        for (int s0 = 0; s0 < m; s0++) { double d = Math.hypot(dx[s0] - hx, dy[s0] - hy); if (d > 88) continue; int c = 0, j = s0; boolean[] was = new boolean[m]; while (j >= 0 && !was[j] && c < n + 3) { was[j] = true; line[c++] = j; int q = succ[j]; if (q < 0 && (eyes.dirX[j] != 0 || eyes.dirY[j] != 0)) { float bd = 1e9f; for (int k = 0; k < m; k++) { if (was[k]) continue; float a = dx[k] - dx[j], b = dy[k] - dy[j], al = a * eyes.dirX[j] + b * eyes.dirY[j], ac = Math.abs(a * eyes.dirY[j] - b * eyes.dirX[j]); if (al < 26 || al > 52 || ac > 18) continue; float e = al + 2 * ac; if (e < bd) { bd = e; q = k; } } if (q >= 0 && c < n + 3) line[c++] = -1; } j = q; }
            double sc = Math.min(c, n) - Math.max(0, c + d / 19.5 - 1 - n - 1) - d / 40 - (pred[s0] ? 3 : 0); if (sc > bs) { bs = sc; bl = c; System.arraycopy(line, 0, bestLine, 0, c); } }
        if (bl < 0.55 * (n - 3) || bl < 2) return false; int f0 = bestLine[0], k0 = (int) Math.max(0, Math.min(4, Math.round(Math.hypot(dx[f0] - hx, dy[f0] - hy) / 19.5) - 1));
        for (int i = 1; i <= n; i++) { int q = i - 1 - k0; float x, y; if (q < 0) { x = (float) (hx + (dx[f0] - hx) * i / (k0 + 1)); y = (float) (hy + (dy[f0] - hy) * i / (k0 + 1)); } else if (q < bl) { int j = bestLine[q]; if (j >= 0) { x = dx[j]; y = dy[j]; } else { int a = bestLine[q - 1], b = bestLine[q + 1]; x = (dx[a] + dx[b]) / 2; y = (dy[a] + dy[b]) / 2; } } else { x = rope.x[i - 1]; y = rope.y[i - 1] + 6; }
            float vx = 0, vy = 0; if (q >= 0 && q < bl && bestLine[q] >= 0 && ot > 0 && t - ot > 0.004 && t - ot < 0.05) { float bd = 11 * 11; int k = -1; for (int j = 0; j < om; j++) { float a = ox[j] - x, b = oy[j] - y, d = a * a + b * b; if (d < bd) { bd = d; k = j; } } if (k >= 0) { vx = (float) ((x - ox[k]) / (t - ot) * DT); vy = (float) ((y - oy[k]) / (t - ot) * DT); } }
            rope.x[i] = x; rope.y[i] = y; rope.u[i] = x - vx; rope.w[i] = y - vy; if (q >= 0 && q < bl && bestLine[q] >= 0) { px[i] = x; py[i] = y; pt[i] = t; } else pt[i] = -1; }
        matched = 0.7; rebuilt++; return true;
    }
    private final java.util.ArrayList<short[]> tails = new java.util.ArrayList<>(); private int tailTick = 0;
    private void remember(int m, double t) { if (tailTick++ % 4 == 0 && tails.size() < 1200) { short[] q = new short[2 * m + 2]; int ms = (int) Math.round((t - since) * 1000); q[0] = (short) (ms / 1000); q[1] = (short) (ms % 1000); for (int j = 0; j < m; j++) { q[2 * j + 2] = (short) Math.round(dx[j] * 10); q[2 * j + 3] = (short) Math.round(dy[j] * 10); } tails.add(q); } System.arraycopy(dx, 0, ox, 0, m); System.arraycopy(dy, 0, oy, 0, m); om = m; ot = t; }
    private final int[] near = new int[DN + 1], used = new int[DN]; int sorted = 0;
    private final float[] tmpD = new float[C + 1];

    // ---------- every picture ----------
    void reset(double now) { phase = LOOK; state = "looking for the game…"; since = now; press = down = false; pressedAt = seenField = goneT = -1; presses = 0; way = false; fn = 0; lagSeen = 0; java.util.Arrays.fill(lmx, 0); java.util.Arrays.fill(lmy, 0); java.util.Arrays.fill(lv, 0); java.util.Arrays.fill(lw, 0); offX = offY = 0; rope.n = 0; ropeT = -1; number = wrongFor = best = thefts = stolen = picked = 0; wrongNum = -1; matched = 1; rms = 0; lostFor = rebuilt = sorted = bigLosses = slips = debt = lastM = 0; plan.calm = false; plan.care = 1; ot = -1; cutT = -9; cutI = cutSeen = holds = 0; eyes.nuts = 0; mags = 0; magSeen = 0; planK = -1; plans = late = 0; planMs = 25; f = w / 540.0; frN = 0; tails.clear(); tailTick = 0; lastT = -1; timeLeft = GAME; plan.reset(); }
    synchronized void onFrame(double t, double now) {
        eyes.w = w; eyes.h = h; eyes.f = f; press = false; eyes.look(); see(t, now);
    }
    private double lastT = -1; double timeLeft = GAME; double lastRope(double t) { return t; }
    void see(double t, double now) {
        press = false; if (phase == OVER) return; if (lastT > 0 && t <= lastT) return; lastT = t;
        if (phase == PLAY ? !eyes.alive : !eyes.field) { if (phase == PLAY) { if (goneT < 0) goneT = t; if (t - goneT > 0.15) over(t, "the round has ended"); } else { seenField = -1; if (presses > 0) { if (goneT < 0) goneT = t; if (t - goneT > 0.8) over(t, "the round has ended"); } } return; } goneT = -1;
        double ex = Double.NaN, ey = 0; if (phase == PLAY && way) { long k = idx(t); ex = wx(k); ey = wy(k); if (Math.abs(ex - lastHX) + Math.abs(ey - lastHY) > 120) { ex = lastHX; ey = lastHY; } } eyes.findHead(ex, ey); eyes.readNumber(); eyes.scanNuts(t); timeLeft = eyes.bar * GAME;
        if (phase != PLAY) {
            if (!eyes.head) { seenField = -1; return; } if (seenField < 0) { seenField = t; mags = 0; magSeen = 0; } findMags(); phase = READY; state = mags + " blue magnets, " + eyes.nuts + " nuts"; lastHX = eyes.hx; lastHY = eyes.hy;
            if (t - seenField > 0.10 && magSeen >= 5) { press = true; pressX = eyes.hx; pressY = eyes.hy; phase = PLAY; pressedAt = now; presses++; ropeT = -1; stay(now + lag, eyes.hx, eyes.hy); plan.findHome(); StringBuilder b = new StringBuilder(); for (int i = 0; i < mags; i++) b.append(String.format(Locale.US, " %.0f,%.0f", plan.mx[i], plan.my[i])); note(t, String.format(Locale.US, "magnet at %.0f, %.0f, %d nuts, blue magnets at%s, middle %.0f, number %d, bar %.2f: finger down", eyes.hx, eyes.hy, eyes.nuts, b, plan.home, eyes.number, eyes.bar)); if (eyes.number > 0) while (rope.n < eyes.number) rope.add(); } return;
        }
        if (eyes.head) { learnLag(t); lastM = eyes.tailAll(dx, dy); carry(t); correct(t); } frame(t, now);
        state = String.format(Locale.US, "%d nuts · %.0f s left", Math.max(0, number), timeLeft);
    }
    /** The finger was taken away: put it down again where the magnet is now. */
    synchronized void lostFinger(double now) { if (phase != PLAY) return; down = false; if (presses < 40) { note(now, "finger lost"); phase = READY; seenField = now - 1; magSeen = 5; way = false; planK = -1; plan.reset(); } }
    private int mags = 0, magSeen = 0; private final double[] sx = new double[8], sy = new double[8], gx = new double[8], gy = new double[8];
    private void findMags() {
        int n = eyes.findMags(gx, gy); if (n == 0) return; if (n != mags) { mags = n; magSeen = 0; for (int i = 0; i < n; i++) sx[i] = sy[i] = 0; } int hit = 0; if (magSeen > 0) for (int i = 0; i < n; i++) if (Math.hypot(sx[i] / magSeen - gx[i], sy[i] / magSeen - gy[i]) < 6) hit++; if (magSeen > 0 && hit < n) { magSeen = 0; for (int i = 0; i < n; i++) sx[i] = sy[i] = 0; }
        for (int i = 0; i < n; i++) { sx[i] += gx[i]; sy[i] += gy[i]; } magSeen++; plan.mags = n; for (int i = 0; i < n; i++) { plan.mx[i] = sx[i] / magSeen; plan.my[i] = sy[i] / magSeen; }
    }

    // ---------- planning, in a thread of its own ----------
    final MagnetPlan plan = new MagnetPlan(); private long planK = -1; int plans = 0, late = 0; double planMs = 25; private final MagnetRope ahead = new MagnetRope(); private long startK; private double jobAt; private int lastGot; private double lastScore;
    /** Works out where everything will be when the new plan can start. False if there is nothing to plan now. */
    synchronized boolean prepare(double now) {
        if (phase != PLAY || !way || !down || ropeT < 0 || now - pressedAt < 0.09) return false; jobAt = now; startK = idx(now + lag + planMs / 1000 * 1.15 + 0.005) + 1; ahead.copy(rope); if (cutI > 0) ahead.n = Math.min(ahead.n, cutI - 1); long k = idx(ropeT); int m = eyes.nuts; boolean[] gone = new boolean[MagnetEyes.MAXN];
        double cx = lastHX - wx(k), cy = lastHY - wy(k); if (Math.abs(cx) + Math.abs(cy) > 60) cx = cy = 0;       // the magnet is a little beside its way; that fades
        for (long i = k + 1; i <= startK; i++) { cx *= 0.85; cy *= 0.85; double x = wx(i) + cx, y = wy(i) + cy; ahead.step(x, y); for (int j = 0; j < m; j++) if (!gone[j] && Math.hypot(eyes.nx[j] - x, eyes.ny[j] - y - 3) < 39) { gone[j] = true; ahead.add(); } }
        plan.nuts = 0; for (int j = 0; j < m && plan.nuts < MagnetPlan.NUTS; j++) if (!gone[j] && eyes.full[j]) { plan.nx[plan.nuts] = eyes.nx[j]; plan.ny[plan.nuts++] = eyes.ny[j]; }
        plan.follow(planK < 0 ? -1 : (int) Math.min(100000, startK - planK)); double left = timeLeft + 0.12 - (startK * DT - lastT); plan.until = Math.max(6, (int) (left / DT)); 
        // is it worth going on? How often a big part was lost so far against what can still be won
        double el = GAME - left, risk = (0.3 + bigLosses) / (6 + el), pace = Math.max(3, Math.min(9, (picked + 6) / (el + 2))); boolean was = plan.calm; plan.calm = CALM && rope.n * 0.75 * risk > pace && rope.n > 0.7 * pace * left; plan.care = plan.calm ? 5 : 1; if (plan.calm != was) note(now, String.format(Locale.US, "%s with %d nuts, %.1f s left (%d big losses so far)", plan.calm ? "only what is safe from now on" : "full speed again", rope.n, left, bigLosses)); planX = wx(startK); planY = wy(startK); return true;
    }
    static boolean CALM = true; int bigLosses = 0; private double planX, planY; private MagnetPlan.Node job;
    MagnetPlan.Node jobNode() { return job; }
    void compute() { job = plan.plan(ahead, planX, planY); }
    synchronized void publish(double now) {
        double took = (now - jobAt) * 1000; planMs += (took > planMs ? 0.35 : 0.06) * (took - planMs); planMs = Math.max(6, Math.min(110, planMs)); plans++; if (phase != PLAY || job == null || job.k == 0 || !way) return;
        long from = Math.max(startK + 1, idx(now + lag) + 2); int skip = (int) (from - startK - 1); if (skip > 0) late++; if (skip >= job.k) return;
        double ex = wx(wayEnd), ey = wy(wayEnd); for (long k = wayEnd + 1; k < startK + 1 + skip; k++) put(k, ex, ey);       // it stands still until the new plan begins
        int blend = skip > 0 ? 5 : 0; for (int i = skip; i < job.k; i++) { long k = startK + 1 + i; double x = job.px[i], y = job.py[i]; if (i - skip < blend) { double q = (i - skip + 1.0) / (blend + 1); x = wx(k) + (x - wx(k)) * q; y = wy(k) + (y - wy(k)) * q; } put(k, x, y); } wayEnd = startK + job.k; planK = startK; lastGot = job.got; lastScore = job.score;
    }

    void over(double t, String why) { if (phase == OVER) return; phase = OVER; way = false; state = "over"; note(t, "OVER: " + why); note(t, summary()); }
    private String summary() { return String.format(Locale.US, "last number %d, highest %d, %d picked up, %d times robbed of %d nuts; touches %.0f ms late, %.1f, %.1f beside the finger, follows within %.1f; tail seen %.0f %%, off by %.1f, %d times uneven; %d plans of %.0f ms, %d late, %d rescues", number, best, picked, thefts, stolen, lag * 1000, offX, offY, follow, matched * 100, rms, slips, plans, planMs, late, plan.rescues); }
    String line() { return phase != PLAY ? state : state + (best > number ? " · best " + best : ""); }

    // ---------- for the debug zip ----------
    private static final int FR = 5000; private final float[][] fr = new float[FR][]; private int frN = 0;
    private void frame(double t, double now) { float[] q = fr[frN % FR]; if (q == null) q = fr[frN % FR] = new float[14]; frN++; long k = idx(t); q[0] = (float) (t - since); q[1] = (float) ((now - t) * 1000); q[2] = eyes.head ? (float) eyes.hx : -1; q[3] = eyes.head ? (float) eyes.hy : -1; q[4] = (float) wx(k); q[5] = (float) wy(k); q[6] = eyes.number; q[7] = rope.n; q[8] = eyes.nuts; q[9] = (float) matched; q[10] = (float) rms; q[11] = lastGot; q[12] = (float) lastScore; q[13] = (float) (lag * 1000); }
    synchronized String logText() { StringBuilder b = new StringBuilder(log); if (phase != OVER) b.append(summary()).append('\n'); b.append("picture, age ms, magnet x, y, planned x, y, number, tail in my head, loose nuts, tail seen, off by, plan: nuts, worth, touch delay ms\n"); for (int i = Math.max(0, frN - FR + 1); i < frN; i++) { float[] q = fr[i % FR]; b.append(String.format(Locale.US, "%.3f,%.0f,%.1f,%.1f,%.1f,%.1f,%.0f,%.0f,%.0f,%.2f,%.1f,%.0f,%.1f,%.0f\n", q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7], q[8], q[9], q[10], q[11], q[12], q[13])); } b.append("tail as seen: second, ms, then x, y in tenths\n"); for (short[] q : tails) { for (int i = 0; i < q.length; i++) b.append(i > 0 ? " " : "").append(q[i]); b.append('\n'); } return b.toString(); }
}
