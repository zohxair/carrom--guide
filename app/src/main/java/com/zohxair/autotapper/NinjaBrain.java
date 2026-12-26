package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Head of the bot for "Ninja Chop". Every tap cuts the lowest piece of the bamboo; the piece that comes down must not have its branch on the side
 * where the ninja stands. A bar runs down, quicker with every point, and every cut fills it up a little, so in the end only speed counts.
 *
 * The next eight pieces can be seen, so taps are sent in bursts without waiting for the picture. A tap that gets lost would shift all later ones by one
 * piece; bursts are therefore put together so that this does no harm, and where it would (branches on opposite sides right after each other) the bot
 * waits until the points show that everything has arrived. Only when the time bar gets short it stops being that careful.
 */
final class NinjaBrain {
    static final int L = NinjaEyes.L, R = NinjaEyes.R, N = NinjaEyes.N, MAX = 1 << 13, M = MAX - 1;
    /** Milliseconds between two taps of a burst, step by step quicker. */
    static final int[] GAPS = {120, 85, 60, 48, 42, 37, 33, 29, 26, 23, 20, 18, 16, 14, 12};
    /** Taps that must have arrived at a step before the next one is tried. */
    private static int proof(int s) { return s < 8 ? 10 : s < 12 ? 16 : 24; }

    final NinjaEyes eyes = new NinjaEyes();
    int w, h;

    // what is known about the tree: votes for every piece (counted from the first one)
    private final float[][] vote = new float[MAX][3]; private int top = 0;
    int pos = 0; private float lastUp = 0; private double lastT = -1;          // piece that stands on the ground in the picture
    // points
    int points = 0; private double pointsT, lastRead; private boolean canRead;
    // taps
    int sent = 0; private final double[] at = new double[MAX]; private final byte[] step = new byte[MAX], sideOf = new byte[MAX], mode = new byte[MAX]; double lastTap = -9;
    double lat = 0.070, latMax = 0.090; private int latN = 0;
    int rung = 2, best = 0; private final int[] fine = new int[GAPS.length], lostAt = new int[GAPS.length]; private final double[] again = new double[GAPS.length];
    int lost = 0, waits = 0; private int stuck = 0; private double holdUntil = 0; private boolean hurry = false; int hurried = 0;
    float bar = 1, barLow = 1;

    static final int LOOK = 0, READY = 1, PLAY = 2, OVER = 3; int phase = LOOK; private double since, startAt; boolean allowStart = true; private int dimN = 0, goneN = 0; private double goneT = -1, dimT = -1;
    String state = "looking for the bamboo…"; final StringBuilder log = new StringBuilder();

    // the next burst
    final int[] go = new int[16]; int nGo = 0; int gapMs = 45; int goMode = 0, waitMs = 0;

    void note(double t, String s) { if (log.length() > 120000) log.replace(20000, 70000, "\n[...]\n"); log.append(String.format(Locale.US, "%.3f %s\n", t - since, s)); }

    void reset(double now) {
        for (float[] v : vote) Arrays.fill(v, 0); top = pos = 0; lastUp = 0; lastT = -1; points = 0; pointsT = lastRead = now; canRead = false; sent = 0; lastTap = -9; Arrays.fill(again, 0); rung = 2; best = 0; Arrays.fill(fine, 0); Arrays.fill(lostAt, 0); lost = waits = stuck = doubts = 0; suspect = false; holdUntil = 0; hurry = false; hurried = 0;
        bar = barLow = 1; phase = LOOK; since = now; startAt = 0; dimN = goneN = 0; goneT = dimT = -1; nGo = 0; state = "looking for the bamboo…"; eyes.ok = false; confirmed = 0; frN = 0; aliveT = thaw = -1; aBar = aUp = -1; aPoints = -1; freezes = 0; Arrays.fill(got, 0);
    }

    /** Side of a piece's branch, or -1 when it hasn't been seen clearly. */
    int side(int i) { return side(i, 0.45f); }
    private int side(int i, float need) { if (i >= top) return -1; float[] v = vote[i & M]; float s = v[0] + v[1] + v[2]; if (s < need) return -1; int b = v[0] >= v[1] && v[0] >= v[2] ? 0 : v[1] >= v[2] ? 1 : 2; return v[b] > 0.66f * s ? b : -1; }
    private void vote(int i, int side, float weight) { if (i >= pos + MAX - 64) return; while (top <= i) { Arrays.fill(vote[top & M], 0); top++; } float[] v = vote[i & M]; for (int k = 0; k < 3; k++) v[k] *= 0.94f; v[side] += weight; }

    // ---------- looking ----------
    void onFrame(double t, double now) {
        eyes.w = w; eyes.h = h; nGo = 0; if (phase == OVER) return;
        if (!eyes.look()) { if (goneT < 0) goneT = t; if (phase == PLAY && t - goneT > 0.7) over(t, "the bamboo is gone"); else if (phase == READY && t - goneT > 0.3) phase = LOOK; return; }
        goneT = -1;
        if (eyes.dim) { if (dimT < 0) dimT = t; dimN++; } else { dimT = -1; dimN = 0; }
        if (phase == LOOK || phase == READY) {
            if (eyes.dim) {
                align(t); if (phase == LOOK && t - dimT > 0.25 && side(1) >= 0 && side(2) >= 0) { phase = READY; startAt = t + 0.15; state = "ready"; note(t, "start screen: " + tree(0)); }
                else if (phase == LOOK) state = "start screen…";
            } else { int p = eyes.points(0, 99); if (p >= 0) { phase = PLAY; points = p; pointsT = lastRead = t; canRead = true; sent = confirmed = pos = p; top = Math.min(top, p); lastT = -1; note(t, "the game is already running at " + p); align(t); } }
            return;
        }
        // playing
        if (eyes.dim) { if (t - dimT > 0.35 && t - lastTap > 0.35) { if (points < 3) { note(t, "back at the start screen"); double la = lat, lm = latMax; reset(t); lat = la; latMax = lm; } else over(t, "a screen came up"); } return; }
        bar = eyes.bar; barLow = Math.min(barLow, bar);
        int p = eyes.points(points, Math.max(points, Math.min(points + 24, sent)));
        if (p >= 0) { if (p > points) { points = p; pointsT = t; } canRead = true; lastRead = t; }
        else if (t - lastRead > 0.4 && canRead) { canRead = false; note(t, "can't read the points any more"); }
        align(t); if (!canRead && pos > points) { points = pos; pointsT = t; }
        alive(t); confirm(t); care(t, now);
    }
    /** The pieces from i on, for the log. */
    String tree(int i) { StringBuilder s = new StringBuilder(); for (int k = i; k < top && k < i + 12; k++) { int d = side(k); s.append(d < 0 ? '?' : "-LR".charAt(d)); } return s.toString(); }

    /** Which piece stands on the ground in this picture? The tree lags behind the points while it falls; the known branches tell by how much. */
    private void align(double t) {
        int[] v = eyes.side; float up = eyes.up, P = eyes.piece; int bestP = -1; float bestC = 1e9f, next = 1e9f; boolean known = top > 0;
        if (!known) { bestP = pos; bestC = 0; next = 9; }
        else for (int p = pos; p <= pos + 14; p++) {
            if (canRead ? p > points || p < points - 12 : p > sent) continue;                 // no piece comes down without a tap
            float move = (p - pos) * P - (up - lastUp); if (move < -0.12f * P) continue;
            int bad = 0, same = 0; for (int k = 1; k < NinjaEyes.SLOTS; k++) { if (v[k] < 0 || canRead && p + k < points) continue; int s = side(p + k); if (s < 0) continue; if (s == v[k]) same++; else bad++; }      // pieces that are already cut don't count
            float c = 2 * bad - 0.4f * same + 0.25f * move / P; if (canRead) { int lag = points - p; c += 0.2f * lag + 0.6f * Math.min(lag, Math.abs(lag - eyes.foot)); }
            if (c < bestC) { next = bestC; bestC = c; bestP = p; } else if (c < next) next = c;
        }
        if (bestP < 0) { note(t, "lost the thread: " + shown()); if (canRead) { pos = points; lastUp = up; } return; }
        boolean sure = next - bestC > (t - pointsT < 0.05 ? 1.0f : 0.7f); if (bestP != pos || !known) { pos = bestP; } lastUp = up; lastT = t;
        if (sure) for (int k = 1; k < NinjaEyes.SLOTS; k++) if (v[k] >= 0 && !(canRead && pos + k < points)) vote(pos + k, v[k], eyes.sure[k] * (k == 1 ? 0.3f : k == 2 ? 0.7f : 1));
        if (sure && !known) vote(pos, N, 1);
    }
    private String shown() { StringBuilder s = new StringBuilder(); for (int k = 0; k < NinjaEyes.SLOTS; k++) s.append(eyes.side[k] < 0 ? '?' : "-LR".charAt(eyes.side[k])); return s + String.format(Locale.US, " up %.0f points %d pos %d", eyes.up, points, pos); }

    // ---------- have the taps arrived? ----------
    private float aBar = -1, aUp = -1; private int aPoints = -1; private double aliveT = -1, thaw = -1; int freezes = 0;
    /** Phones hiccup: while the game stands still, taps are not lost but only wait. The time bar always moves as long as the game runs. */
    private void alive(double t) {
        if (eyes.bar != aBar || Math.abs(eyes.up - aUp) > 0.5f || points != aPoints) { if (aliveT > 0 && t - aliveT > (points < 40 ? 0.11 : 0.06)) { thaw = t; freezes++; if (freezes < 200) note(t, String.format(Locale.US, "the game stood still for %.0f ms", (t - aliveT) * 1000)); } aliveT = t; aBar = eyes.bar; aUp = eyes.up; aPoints = points; }
    }
    private int confirmed = 0;
    private void confirm(double t) {
        while (confirmed < points && confirmed < sent) {
            int j = ++confirmed; double d = t - at[j & M]; stuck = 0; got[j & M] = t;
            boolean alone = j == 1 || at[j & M] - at[(j - 1) & M] > 0.03; if (d > 0.005 && d < 0.4 && alone) { latN++; lat += (d - lat) / Math.min(latN + 1, 12); latMax = Math.max(latMax * 0.995, d); }
            int s = step[j & M]; if (s >= 0) { fine[s]++; choose(t); }
        }
        if (points > sent) { note(t, "more points than taps: " + points + " / " + sent); sent = confirmed = points; }
    }

    /** Notices lost taps and decides how careful the next burst has to be. */
    private void care(double t, double now) {
        if (sent <= points) suspect = false; else if (!suspect && confirmed < sent && t - at[(points + 1) & M] > latMax + 0.035 && latN > 5 && t - thaw > 0.15) { suspect = true; doubts++; }
        if (sent > points) {
            double wait = Math.max(0.10, latMax + 0.07); int j = points + 1; double due = Math.max(thaw, Math.max(at[j & M], points > 0 ? pointsT - lat : 0)) + wait; if (t - aliveT > (points < 40 ? 0.11 : 0.06) && t - aliveT < 1.5) return;
            if (t > due && t > lastTap + wait) {                                                  // everything that was sent has had its time
                int gone = sent - points; lost += gone; stuck++; int s = step[j & M]; note(t, String.format(Locale.US, "%d of the taps got lost (sent %d, points %d, gap step %d), latency %.0f ms", gone, sent, points, s, lat * 1000));
                if (stuck >= 4 || t - pointsT > 1.6) { over(t, "no more points"); return; }
                if (s > 0 && stuck == 1) { lostAt[s] += Math.min(2, gone); again[s] = t + 2; choose(t); }
                sent = confirmed = points; suspect = false; holdUntil = now + (stuck > 1 ? 0.12 : 0);
            }
        }
        if (bar < 0.55f) { if (!hurry) note(t, String.format(Locale.US, "hurry: %.0f %% time left at %d points", bar * 100, points)); hurry = true; } else if (bar > 0.8f && hurry) { hurry = false; note(t, "time is fine again"); }
    }
    /** The quickest step that is known to work, and the one to try next. Losses that also happen when tapping slowly don't count against a step. */
    private void choose(double t) {
        int was = best; best = 0; for (int s = 1; s < GAPS.length; s++) if (fine[s] >= proof(s) && lostAt[s] <= 0.03 * (fine[s] + lostAt[s])) best = s;
        int next = best == 0 && lostAt[2] == 0 ? 2 : best + 1; rung = next < GAPS.length && t >= again[next] && !(lostAt[next] >= 2 && lostAt[next] > 0.03 * (fine[next] + lostAt[next])) ? next : best;
        if (best != was) note(t, "taps every " + GAPS[best] + " ms arrive" + (rung > best ? ", trying " + GAPS[rung] + " ms" : ""));
    }
    /** The step that is worth most when a lost tap costs as much as this many milliseconds: a little slower is better than losing one now and then. */
    private int trusted(double cost) {
        int pick = best; double low = 1e9;
        for (int s = best; s >= Math.max(1, best - 4); s--) { if (fine[s] < proof(s)) continue; double c = GAPS[s] + cost * (lostAt[s] + (GAPS[s] < 17 ? 1.0 : 0.5)) / (fine[s] + lostAt[s] + 50); if (c < low) { low = c; pick = s; } }
        return pick;
    }

    private void over(double t, String why) { phase = OVER; state = "over"; note(t, String.format(Locale.US, "OVER at %d points: %s. %d taps lost, fastest gap %d ms, latency %.0f ms, bar low %.2f, %d hurried taps, %d doubts; tree %s, last picture %s", points, why, lost, GAPS[best], lat * 1000, barLow, hurried, doubts, tree(points), shown())); }

    // ---------- what to tap next ----------
    /**
     * Puts the next burst together (called when the finger is free). Tap number i brings piece i to the ground, so it has to come from the side
     * without its branch. While earlier taps are not confirmed, it must also be harmless if some of them got lost.
     */
    int plan(double now) {
        nGo = 0;
        if (phase == READY && allowStart && now >= startAt) { int s = side(1); go[nGo++] = s == L ? R : L; goMode = 0; gapMs = 45; waitMs = 0; return nGo; }
        if (phase != PLAY || now < holdUntil || suspect) return 0;
        // if the picture of the tree falls behind the points, let it catch up: up there too little can be seen
        if (canRead && points - pos >= 2) { if (behind < 0) behind = now; if (now - behind < 0.4) return 0; } else behind = -1;
        boolean trying = rung > best && !hurry && bar > 0.6f; int use = trying ? rung : hurry ? trusted(1500) : bar < 0.85f ? trusted(400) : Math.min(trusted(400), 8), care = trying || best < 4 ? 9 : hurry ? 0 : 1, limit = stuck > 0 ? 1 : 8;       // a new speed is only tried where lost taps do no harm
        if (stuck > 0) { if (sent > points) return 0; }
        // taps on their way that were quicker than what is trusted now may have got lost
        if (care == 0) for (int j = points + 1; j <= sent; j++) if (step[j & M] > use) { care = 1; break; }
        int before = sent > 0 ? sideOf[sent & M] : L;
        for (int i = sent + 1; nGo < limit; i++) {
            int s = side(i, hurry ? 0.45f : 1.15f); if (s < 0) break; int open = i - 1 - points; boolean okL = s != L, okR = s != R;           // open: earlier taps that aren't confirmed yet
            for (int k = 1; k <= Math.min(care, open); k++) { int q = side(i - k); if (q == L) okL = false; if (q == R) okR = false; }
            if (!okL && !okR) { waits++; break; }
            int d = okL && okR ? before : okL ? L : R; go[nGo++] = d; before = d;
        }
        gapMs = GAPS[use]; goMode = care; goStep = use; waitMs = Math.max(0, (int) Math.ceil((lastTap - now) * 1000 + gapMs + 6)); return nGo;
    }
    private int goStep; private double behind = -1; private boolean suspect = false; int doubts = 0;
    /** The burst has gone out at time t0. */
    void went(double t0) {
        if (phase == READY) { phase = PLAY; points = 0; pointsT = lastRead = t0; canRead = false; sent = confirmed = 0; state = "playing"; note(t0, "first tap"); }
        for (int k = 0; k < nGo; k++) { sent++; at[sent & M] = t0 + (waitMs + k * gapMs) / 1000.0; sideOf[sent & M] = (byte) go[k]; step[sent & M] = (byte) (k == 0 && waitMs == 0 ? -1 : goStep); mode[sent & M] = (byte) goMode; if (goMode == 0) hurried++; }
        lastTap = t0 + (waitMs + (nGo - 1) * gapMs) / 1000.0; nGo = 0;
    }

    // ---------- for the debug zip ----------
    private final double[] got = new double[MAX]; private static final int FR = 4096; private final float[][] fr = new float[FR][]; private int frN = 0;
    void seen(double t, double now) {
        if (phase != PLAY && phase != OVER || t < since) return; float[] f = fr[frN % FR]; if (f == null) f = fr[frN % FR] = new float[9]; frN++;
        f[0] = (float) (t - since); f[1] = points; f[2] = pos; f[3] = eyes.up; f[4] = eyes.foot; f[5] = eyes.bar; f[6] = sent; f[7] = (float) ((now - t) * 1000); f[8] = eyes.seen ? eyes.good : -1;
    }
    // for the tests
    String idleInfo(double now) { return String.format(Locale.US, "phase %d suspect %b stuck %d hold %.2f sent %d points %d pos %d canRead %b known %s bar %.2f trying %d best %d %s", phase, suspect, stuck, holdUntil - now, sent, points, pos, canRead, tree(points), bar, rung, best, shown()); }
    String tapInfo(int j) { return j + (sideOf[j & M] == L ? "L" : "R") + String.format(Locale.US, "@%.3f/%d/c%d", at[j & M] - since, step[j & M] < 0 ? 0 : GAPS[step[j & M]], mode[j & M]); }
    String record() {
        StringBuilder b = new StringBuilder("tap, side, sent at, gap, arrived after ms, care, piece\n");
        for (int j = Math.max(1, sent - 1800); j <= sent; j++) { double w = (got[j & M] - at[j & M]) * 1000; b.append(String.format(Locale.US, "%d,%s,%.3f,%d,%.0f,%d,%s\n", j, sideOf[j & M] == L ? "L" : "R", at[j & M] - since, step[j & M] < 0 ? 0 : GAPS[step[j & M]], w > 0 && w < 2000 ? w : -1, mode[j & M], side(j) < 0 ? "?" : "-LR".substring(side(j), side(j) + 1))); }
        b.append("picture, points, pos, up, foot, bar, sent, age ms, reading\n");
        for (int i = Math.max(0, frN - Math.min(FR, 3000)); i < frN; i++) { float[] f = fr[i % FR]; b.append(String.format(Locale.US, "%.3f,%.0f,%.0f,%.0f,%.0f,%.2f,%.0f,%.0f,%.2f\n", f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8])); }
        return b.toString();
    }
}
