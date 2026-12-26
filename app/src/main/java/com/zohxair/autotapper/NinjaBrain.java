package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Head of the bot for "Ninja Chop". Every tap cuts the lowest piece of the bamboo; the piece that comes down must not have its branch on the side
 * where the ninja stands. A bar runs down, quicker with every point, and every cut gives back a fifth of it.
 *
 * What a real round on the phone showed: the game answers after 40 to 60 ms, but now and then it hangs for up to half a second and then works off
 * everything that came in meanwhile. The first version took such taps for lost, sent them again, and the ninja ran into a branch. So now there is one
 * tap at a time: the next one goes out when the last one shows. A tap that doesn't show stays on the list, and while it is there only a side is
 * tapped that is right in both cases, whether the old tap still arrives or not. The speed follows the time bar: calm at first, quicker when needed.
 */
final class NinjaBrain {
    static final int L = NinjaEyes.L, R = NinjaEyes.R, N = NinjaEyes.N, MAX = 1 << 13, M = MAX - 1;
    /** Measured in the log of the phone: what a cut gives back and how much of the bar runs off in a second. */
    static final float REFILL = 0.20f, DRAIN0 = 0.08f, DRAIN1 = 0.0079f;

    final NinjaEyes eyes = new NinjaEyes();
    int w, h;

    // what is known about the tree: votes for every piece (counted from the first one)
    private final float[][] vote = new float[MAX][3]; private int top = 0;
    int pos = 0; private float lastUp = 0;                                      // piece that stands on the ground in the picture
    // points
    int points = 0; private double pointsT, lastRead; private boolean canRead;
    // taps
    int taps = 0;                                                               // all that went out
    int open = 0;                                                               // of these the ones that haven't shown yet
    private int ghosts = 0; private double ghostT = -9;                         // given up lately, but they may still come
    private final double[] at = new double[MAX], shown = new double[MAX], through = new double[MAX]; private final int[] piece = new int[MAX]; private final byte[] sideOf = new byte[MAX], openThen = new byte[MAX]; private final float[] barThen = new float[MAX];
    double lastTap = -9, lat = 0.060; private int latN = 0, silent = 0;
    int hangs = 0, swallowed = 0, late = 0, extra = 0; double longest = 0; boolean odd;     // odd: something worth keeping pictures of
    float bar = 1, barLow = 1;

    static final int LOOK = 0, READY = 1, PLAY = 2, OVER = 3; int phase = LOOK; private double since, startAt; private double goneT = -1, dimT = -1;
    String state = "looking for the bamboo…"; final StringBuilder log = new StringBuilder();

    // the next tap
    final int[] go = new int[16]; int nGo = 0, waitMs = 0, gapMs = 40; private int goPiece;

    void note(double t, String s) { if (log.length() > 120000) log.replace(20000, 70000, "\n[...]\n"); log.append(String.format(Locale.US, "%.3f %s\n", t - since, s)); }

    void reset(double now) {
        for (float[] v : vote) Arrays.fill(v, 0); top = pos = 0; lastUp = 0; points = 0; pointsT = lastRead = now; canRead = false; taps = open = ghosts = 0; ghostT = -9; lastTap = -9; silent = 0; hangs = swallowed = late = extra = 0; longest = 0; odd = false;
        bar = barLow = 1; phase = LOOK; since = now; startAt = 0; goneT = dimT = -1; nGo = 0; state = "looking for the bamboo…"; eyes.ok = false; frN = 0; Arrays.fill(shown, 0); Arrays.fill(through, 0);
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
        if (eyes.dim) { if (dimT < 0) dimT = t; } else dimT = -1;
        if (phase == LOOK || phase == READY) {
            if (eyes.dim) {
                align(t); if (phase == LOOK && t - dimT > 0.25 && side(1) >= 0 && side(2) >= 0) { phase = READY; startAt = t + 0.15; state = "ready"; note(t, "start screen: " + tree(0)); }
                else if (phase == LOOK) state = "start screen…";
            } else { int p = eyes.points(0, 99); if (p >= 0) { phase = PLAY; points = p; pointsT = lastRead = t; canRead = true; pos = p; top = Math.min(top, p); note(t, "the game is already running at " + p); align(t); } }
            return;
        }
        // playing
        if (eyes.dim) { if (t - dimT > 0.35 && t - lastTap > 0.35) { if (points < 3) { note(t, "back at the start screen"); double la = lat; reset(t); lat = la; } else over(t, "a screen came up"); } return; }
        bar = eyes.bar; barLow = Math.min(barLow, bar); if (t - ghostT > 3) ghosts = 0;
        int p = eyes.points(points, points + open + ghosts);
        if (p >= 0) { canRead = true; lastRead = t; if (p > points) rise(p - points, t); }
        else if (t - lastRead > 0.4 && canRead) { canRead = false; odd = true; note(t, "can't read the points any more"); }
        align(t); if (!canRead && pos > points) rise(pos - points, t);
        settle(t);
    }
    /** The pieces from i on, for the log. */
    String tree(int i) { StringBuilder s = new StringBuilder(); for (int k = i; k < top && k < i + 12; k++) { int d = side(k); s.append(d < 0 ? '?' : "-LR".charAt(d)); } return s.toString(); }

    /** Which piece stands on the ground in this picture? The tree lags behind the points while it falls; the known branches tell by how much. */
    private void align(double t) {
        int[] v = eyes.side; float up = eyes.up, P = eyes.piece; int bestP = -1; float bestC = 1e9f, next = 1e9f; boolean known = top > 0;
        if (!known) { bestP = pos; bestC = 0; next = 9; }
        else for (int p = pos; p <= pos + 14; p++) {
            if (canRead ? p > points || p < points - 12 : p > points + open + ghosts) continue;                 // no piece comes down without a tap
            float move = (p - pos) * P - (up - lastUp); if (move < -0.12f * P) continue;
            int bad = 0, same = 0; for (int k = 1; k < NinjaEyes.SLOTS; k++) { if (v[k] < 0 || canRead && p + k < points) continue; int s = side(p + k); if (s < 0) continue; if (s == v[k]) same++; else bad++; }      // pieces that are already cut don't count
            float c = 2 * bad - 0.4f * same + 0.25f * move / P; if (canRead) { int lag = points - p; c += 0.2f * lag + 0.6f * Math.min(lag, Math.abs(lag - eyes.foot)); }
            if (c < bestC) { next = bestC; bestC = c; bestP = p; } else if (c < next) next = c;
        }
        if (bestP < 0) { if (canRead) { pos = points; lastUp = up; } return; }                                  // the tree is sometimes a picture ahead of the points
        boolean sure = next - bestC > (t - pointsT < 0.05 ? 1.0f : 0.7f); pos = bestP; lastUp = up;
        if (sure) for (int k = 1; k < NinjaEyes.SLOTS; k++) if (v[k] >= 0 && !(canRead && pos + k < points)) vote(pos + k, v[k], eyes.sure[k] * (k == 1 ? 0.3f : k == 2 ? 0.7f : 1));
        if (sure && !known) vote(pos, N, 1);
    }
    private String shown() { StringBuilder s = new StringBuilder(); for (int k = 0; k < NinjaEyes.SLOTS; k++) s.append(eyes.side[k] < 0 ? '?' : "-LR".charAt(eyes.side[k])); return s + String.format(Locale.US, " up %.0f points %d pos %d", eyes.up, points, pos); }

    // ---------- what has become of the taps ----------
    /** The points went up by d. The game takes taps in the order in which they were sent. */
    private void rise(int d, double t) {
        for (int k = 0; k < d; k++) {
            if (open == 0) { late++; if (ghosts > 0) ghosts--; odd = true; note(t, "a tap came after all that had been given up"); continue; }
            int j = taps - open + 1; double took = t - at[j & M]; shown[j & M] = t; open--; longest = Math.max(longest, took);
            if (d == 1 && open == 0 && took > 0.005 && took < 0.15) { latN++; lat += (took - lat) / Math.min(latN + 1, 12); }
            if (took > 0.2) { hangs++; odd = true; note(t, String.format(Locale.US, "the game took %.0f ms for chop %d (%d more on their way, time bar %.2f)", took * 1000, points + k + 1, open, bar)); }
        }
        points += d; pointsT = t; silent = 0;
    }
    /** Gives up on taps that can't come any more: the game has gone on for a while without them, or nothing at all has happened for very long. */
    private void settle(double t) {
        if (open == 0) return; double first = at[(taps - open + 1) & M], last = at[taps & M];
        if (pointsT > first + 0.02 && t - pointsT > 0.25 && t - last > 0.25) { swallowed += open; note(t, open + " tap(s) swallowed at " + points + " points"); forget(t); }
        else if (t - Math.max(last, pointsT) > 1.3) { swallowed += open; odd = true; note(t, "nothing happens: " + open + " tap(s) without an effect at " + points + " points, " + shown()); forget(t); if (++silent >= 3) over(t, "no more points"); }
    }
    private void forget(double t) { ghosts = open; ghostT = t; open = 0; }

    private void over(double t, String why) { phase = OVER; state = "over"; note(t, String.format(Locale.US, "OVER at %d points: %s. %d taps, usual answer %.0f ms, longest %.0f ms, %d hangs, %d swallowed, %d late, %d extra taps, bar low %.2f; tree %s, last picture %s", points, why, taps, lat * 1000, longest * 1000, hangs, swallowed, late, extra, barLow, tree(points), shown())); }

    // ---------- what to tap next ----------
    /** Seconds between two chops: as calm as the time bar allows. */
    private double pace() {
        double need = REFILL / (DRAIN0 + DRAIN1 * points);                      // with this the bar stays where it is
        return bar > 0.78f ? Math.min(0.130, 0.6 * need) : bar > 0.6f ? Math.min(0.100, 0.4 * need) : 0;
    }
    /** A side that is right for all pieces from a to b, 0 if there is none. If both are, the one that will be needed next. */
    private int pick(int a, int b) {
        boolean okL = true, okR = true; for (int i = a; i <= b; i++) { int s = side(i); if (s < 0) return 0; if (s == L) okL = false; if (s == R) okR = false; }
        if (okL != okR) return okL ? L : R; if (!okL) return 0;
        for (int i = b + 1; i <= b + 6; i++) { int s = side(i); if (s == L) return R; if (s == R) return L; } return taps > 0 && sideOf[taps & M] == R ? R : L;
    }
    /** Is there a tap to send now? Called after every picture and when the finger is free. */
    int plan(double now) {
        nGo = 0; waitMs = 0;
        if (phase == READY && now >= startAt) { int s = side(1); go[nGo++] = s == L ? R : L; goPiece = 1; return nGo; }
        if (phase != PLAY) return 0;
        int maybe = open; if (open == 0) { double left = pace() - (now - lastTap); if (left > 0.007) return 0; waitMs = Math.max(0, (int) Math.round(left * 1000)); if (now - ghostT < 0.25) maybe = ghosts; }
        else {
            // The last tap doesn't show. Mostly the game just hangs, then only waiting helps. If it takes too long: one more, if it is right in both cases.
            if (open >= 2 || now - Math.max(lastTap, pointsT) < 0.7) return 0;
        }
        int s = pick(points + 1, points + 1 + maybe); if (s == 0) return 0;
        go[nGo++] = s; goPiece = points + 1 + open; return nGo;
    }
    /** The tap has gone out at time t0. */
    void went(double t0) {
        if (phase == READY) { phase = PLAY; points = 0; pointsT = lastRead = t0; canRead = false; open = ghosts = 0; state = "playing"; note(t0, "first tap"); }
        for (int k = 0; k < nGo; k++) { taps++; int j = taps & M; at[j] = t0 + waitMs / 1000.0; sideOf[j] = (byte) go[k]; piece[j] = goPiece; openThen[j] = (byte) open; barThen[j] = bar; shown[j] = through[j] = 0; if (open > 0) extra++; open++; }
        lastTap = t0 + waitMs / 1000.0; nGo = 0;
    }
    /** The system reports that the finger has lifted again. */
    void done(double t) { through[taps & M] = t; }

    // ---------- for the debug zip ----------
    private static final int FR = 4096; private final float[][] fr = new float[FR][]; private int frN = 0;
    void seen(double t, double now) {
        if (phase != PLAY && phase != OVER || t < since) return; float[] f = fr[frN % FR]; if (f == null) f = fr[frN % FR] = new float[9]; frN++;
        f[0] = (float) (t - since); f[1] = points; f[2] = pos; f[3] = eyes.up; f[4] = eyes.foot; f[5] = eyes.bar; f[6] = open; f[7] = (float) ((now - t) * 1000); f[8] = eyes.seen ? eyes.good : -1;
    }
    String record() {
        StringBuilder b = new StringBuilder("tap, side, for piece (its branch), sent at, finger up after ms, shown after ms, others open, bar\n");
        for (int n = Math.max(1, taps - 1800); n <= taps; n++) { int j = n & M; b.append(String.format(Locale.US, "%d,%s,%d%s,%.3f,%.0f,%.0f,%d,%.2f\n", n, sideOf[j] == L ? "L" : "R", piece[j], side(piece[j]) < 0 ? "?" : "-LR".substring(side(piece[j]), side(piece[j]) + 1), at[j] - since, through[j] > 0 ? (through[j] - at[j]) * 1000 : -1, shown[j] > 0 ? (shown[j] - at[j]) * 1000 : -1, openThen[j], barThen[j])); }
        b.append("picture, points, pos, up, foot, bar, open, age ms, reading\n");
        for (int i = Math.max(0, frN - Math.min(FR, 3500)); i < frN; i++) { float[] f = fr[i % FR]; b.append(String.format(Locale.US, "%.3f,%.0f,%.0f,%.0f,%.0f,%.2f,%.0f,%.0f,%.2f\n", f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8])); }
        return b.toString();
    }
}
