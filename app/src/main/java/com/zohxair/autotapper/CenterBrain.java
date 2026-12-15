package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Brain of the Center Hit bot (plain Java, testable off the phone).
 *
 * A white line bounces along a coloured bar; the tap should land when it is at the centre. The line pokes
 * out above the bar, so it is tracked in the row just above the bar (nothing else is white there). Its speed is
 * constant between bounces, so a straight-line fit since the last bounce predicts when it crosses the centre;
 * the tap is sent early by the learned delay (from our send to the moment the game reads the line).
 *
 * After every tap the game draws a dot where it read the line. From the dot we learn that delay. The game moves
 * the line in steps (its own frame rate, measured from the steps); if the dots show it reads the line only at
 * those steps, the bot aims for the step closest to the centre instead of the exact crossing.
 * The first tap of a game gets its own learned correction (it behaved differently on the user's phone).
 */
final class CenterBrain {
    static final long MS = 1_000_000L;

    byte[] px; int rs, ps, w, h;
    volatile int exL = -1, exT = -1, exR = -1, exB = -1;    // our own panel (capture px)

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    private boolean onPanel(int x, int y) { return x >= exL && x <= exR && y >= exT && y <= exB; }
    static boolean white(int c) { return (c >> 16 & 0xff) > 220 && (c >> 8 & 0xff) > 220 && (c & 0xff) > 220; }
    static boolean red(int c) { return (c >> 16 & 0xff) > 190 && (c >> 8 & 0xff) < 100 && (c & 0xff) < 110; }
    boolean whiteAt(int x, int y) { return !onPanel(x, y) && white(rgb(x, y)); }
    boolean redAt(int x, int y) { return !onPanel(x, y) && red(rgb(x, y)); }

    // ---------------- layout ----------------
    int barTop = -1, barBot, barL, barR, scanY;
    float centreX, minX, maxX;
    private int centreVotes = 0; private float centreSum = 0;
    String why = "";

    /** The bar: a long run with red at both ends. Searched row by row (robust to things covering part of it). */
    boolean findBar() {
        int bestTop = -1, bestBot = -1, l = -1, r = -1;
        for (int y = (int) (h * 0.2f); y < (int) (h * 0.85f); y += 2) {
            int a = -1, b = -1;
            for (int x = 0; x < w / 3; x++) if (redAt(x, y)) { a = x; break; }
            for (int x = w - 1; x > w * 2 / 3; x--) if (redAt(x, y)) { b = x; break; }
            boolean bar = a >= 0 && b >= 0 && b - a > w * 0.5f;
            if (bar) { if (bestTop < 0) { bestTop = y; l = a; r = b; } bestBot = y; l = Math.min(l, a); r = Math.max(r, b); }
            else if (bestTop >= 0 && y - bestBot > 6) break;
        }
        if (bestTop < 0 || bestBot - bestTop < h * 0.03f) { why = "no bar"; return false; }
        // exact top/bottom at the left red end
        int x0 = l + 3, top = bestTop, bot = bestBot;
        while (top > 0 && redAt(x0, top - 1)) top--;
        while (bot < h - 1 && redAt(x0, bot + 1)) bot++;
        barTop = top; barBot = bot; barL = l; barR = r;
        scanY = top - Math.max(3, (int) (h * 0.004f));        // the line pokes out above the bar; nothing else is white there
        if (onPanel(w / 2, scanY)) { why = "panel covers the bar"; barTop = -1; return false; }
        centreX = (l + r) / 2f;
        centreVotes = 0; centreSum = 0;
        minX = l + 1; maxX = r - 5;
        why = "";
        return true;
    }

    /** The static centre mark: a thin white line through the whole bar height (the moving line excluded). */
    private void voteCentre(float lineX) {
        float guess = (barL + barR) / 2f;
        int from = (int) (guess - (barR - barL) * 0.06f), to = (int) (guess + (barR - barL) * 0.06f);
        int s = -1;
        for (int x = from; x <= to + 1; x++) {
            boolean col = false;
            if (x <= to) {
                int n = 0;
                for (int i = 1; i <= 5; i++) if (whiteAt(x, barTop + (barBot - barTop) * i / 6)) n++;
                col = n >= 4;
            }
            if (col && s < 0) s = x;
            if (!col && s >= 0) {
                float c = (s + x - 1) / 2f;
                if (Math.abs(c - lineX) > 10 && x - s <= 8) { centreSum += c; centreVotes++; }
                s = -1;
            }
        }
        if (centreVotes > 0) centreX = centreSum / centreVotes;
    }

    /** Latest-hit dot: white in the middle of the bar but not in its upper part (sub-pixel centre). */
    float findDot() {
        int mid = (barTop + barBot) / 2, above = barTop + Math.max(2, (barBot - barTop) / 6);
        int lo = -1, hi = -1;
        for (int x = barL; x <= barR; x++) if (whiteAt(x, mid) && !whiteAt(x, above)) { if (lo < 0) lo = x; hi = x; }
        if (lo < 0 || hi - lo > (barR - barL) * 0.08f) return -1;
        return (lo + hi) / 2f;
    }

    /** Line x in the scan row (sub-pixel, brightness weighted), -1 if not seen. */
    float lineX() {
        int s = -1, e = -1;
        for (int x = Math.max(0, barL - 4); x <= Math.min(w - 1, barR + 4); x++) {
            if (whiteAt(x, scanY)) { if (s < 0) s = x; e = x; }
            else if (s >= 0) break;
        }
        if (s < 0) return -1;
        double sw = 0, sx = 0;
        for (int x = Math.max(0, s - 2); x <= Math.min(w - 1, e + 2); x++) {
            int c = rgb(x, scanY);
            double v = Math.max(0, (c >> 16 & 0xff) + (c >> 8 & 0xff) + (c & 0xff) - 300);
            sw += v; sx += v * x;
        }
        return sw > 0 ? (float) (sx / sw) : (s + e) / 2f;
    }

    // ---------------- game frame steps (the line moves at the game's own frame rate) ----------------
    float tg = 0;                                  // game update period, s (0 = unknown)
    private final float[] stepDt = new float[40]; private int stepN = 0;
    private final double[] stepPh = new double[40]; private int stepPhN = 0;
    private long lastStepT = 0; private float lastSeenX = -1;

    private void trackSteps(long ft, float x) {
        if (lastSeenX >= 0 && Math.abs(x - lastSeenX) > 0.4f) {
            if (lastStepT > 0) {
                float d = (ft - lastStepT) / 1e9f;
                if (d > 0.005f && d < 0.04f) { stepDt[stepN % stepDt.length] = d; stepN++; }
            }
            lastStepT = ft;
            stepPh[stepPhN % stepPh.length] = ft; stepPhN++;
            if (stepN >= 10) {
                float med = median(stepDt, Math.min(stepN, stepDt.length));
                float[] opts = {1 / 120f, 1 / 90f, 1 / 60f, 1 / 30f};
                float best = opts[0];
                for (float o : opts) if (Math.abs(o - med) < Math.abs(best - med)) best = o;
                tg = best;
            }
        }
        lastSeenX = x;
    }

    /** Phase (s, in [0,tg)) of the game's steps on our clock, and how consistent it is (0..1). */
    private double stepPhase(double[] consistency) {
        int n = Math.min(stepPhN, stepPh.length);
        if (tg <= 0 || n < 6) { consistency[0] = 0; return 0; }
        double cs = 0, sn = 0;
        for (int i = 0; i < n; i++) { double a = 2 * Math.PI * ((stepPh[i] / 1e9) % tg) / tg; cs += Math.cos(a); sn += Math.sin(a); }
        consistency[0] = Math.hypot(cs, sn) / n;
        double a = Math.atan2(sn, cs); if (a < 0) a += 2 * Math.PI;
        return a / (2 * Math.PI) * tg;
    }

    // ---------------- tracking and timing ----------------
    private final long[] hT = new long[30]; private final float[] hX = new float[30]; private int hn = 0;
    long ignoreUntil = 0;
    volatile long fireAt = 0, firedAt = 0;
    long tapTc = 0; float tapV = 0; float dotBefore = -1; boolean tapFirst = false; long tapTarget = 0;
    long checkFrom = 0, checkUntil = 0;
    int taps = 0, gameTaps = 0;
    long barLostSince = 0;
    float lastErrPx = 0; String status = "";

    // learned
    float delay = 0.030f;                       // send -> moment the game reads the line (usual taps)
    float firstCorr = 0f;                       // extra correction for the first tap of a game (+ = fire later)
    float trim = 0f;                            // user EARLIER/LATER (+ = earlier)
    boolean onGrid = false; float gridOff = 0;  // game reads the line only at its steps; offset of those reads from the steps
    final float[] latHist = new float[15]; int latN = 0;
    final float[] firstHist = new float[7]; int firstN = 0;
    final float[] offHist = new float[15]; int offN = 0;
    boolean learnedSomething = false;
    volatile boolean gameEnded = false;            // set when the bar went away after taps (service saves the log)

    final StringBuilder log = new StringBuilder(); private int logLines = 0;
    synchronized void log(String s) {
        if (logLines > 4000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }

    void resetSession() {
        barTop = -1; hn = 0; fireAt = 0; taps = 0; gameTaps = 0; checkUntil = 0; ignoreUntil = 0; barLostSince = 0;
        stepN = 0; stepPhN = 0; lastStepT = 0; lastSeenX = -1; tg = 0; status = "";
    }

    /** One frame. Returns true when a tap was scheduled (fireAt set). */
    boolean onFrame(long ft, long now) {
        long ms = ft / MS;
        if (barTop < 0 && !findBar()) { status = "Can't see the bar yet (" + why + ")"; return false; }

        // after a tap: read where the game says it landed
        if (checkUntil != 0 && now > checkFrom) {
            float dot = findDot();
            if (dot >= 0 && (dotBefore < 0 || Math.abs(dot - dotBefore) > 1.5f)) {
                float errPx = dot - centreX;
                double tR = tapTc + (errPx / tapV) * 1e9;          // when the game read the line (on our clock)
                float lat = (float) ((tR - firedAt) / 1e9);
                float errT = (float) ((tR - tapTc) / 1e9);          // + = landed after the crossing
                lastErrPx = errPx;
                learn(lat, tR, errT);
                log(String.format(Locale.US, "%d DOT tap %d%s at %.1f (centre %.1f) err %+.1f px = %+.1f ms | send->read %.1f ms | delay %.1f first %+.1f grid %s off %.1f tg %.1f",
                        ms, gameTaps, tapFirst ? " (first)" : "", dot, centreX, errPx, errT * 1000, lat * 1000, delay * 1000, firstCorr * 1000,
                        onGrid, gridOff * 1000, tg * 1000));
                checkUntil = 0;
            } else if (now > checkUntil) { log(ms + " no dot seen for tap " + gameTaps); checkUntil = 0; }
        }

        int midY = (barTop + barBot) / 2;
        boolean barThere = redAt(barL + 3, midY) || redAt(barR - 3, midY);
        float lx = barThere ? lineX() : -1;
        if (lx < 0) {
            hn = 0;
            if (barLostSince == 0) barLostSince = ft;
            if (ft - barLostSince > 1500 * MS && gameTaps > 0) { log(ms + " game over? line gone, taps this game " + gameTaps); gameTaps = 0; barTop = -1; gameEnded = true; }
            status = "Bar found, can't see the line · taps " + taps;
            return false;
        }
        barLostSince = 0;
        if (centreVotes < 40) voteCentre(lx);
        minX = Math.min(minX, lx); maxX = Math.max(maxX, lx);
        trackSteps(ft, lx);

        if (fireAt != 0 || ft < ignoreUntil) { hn = 0; return false; }

        // the game moves the line in steps (often every 2nd frame we capture): only steps carry information
        if (hn >= 1 && Math.abs(lx - hX[hn - 1]) <= 0.4f) {
            if (hn < 4) { status = "Tracking · taps " + taps; return false; }
        } else {
            // bounce: restart the history
            if (hn >= 2) {
                float lastV = hX[hn - 1] - hX[hn - 2], nowV = lx - hX[hn - 1];
                if (Math.signum(lastV) != Math.signum(nowV)) hn = 0;      // the turning step is on neither straight leg
            }
            if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hX, 1, hX, 0, hn - 1); hn--; }
            hT[hn] = ft; hX[hn] = lx; hn++;
        }
        if (hn < 4) { status = "Tracking · taps " + taps; return false; }
        // straight-line fit since the bounce/tap
        double mt = 0, mx = 0;
        for (int i = 0; i < hn; i++) { mt += (hT[i] - hT[0]) / 1e9; mx += hX[i]; }
        mt /= hn; mx /= hn;
        double num = 0, den = 0;
        for (int i = 0; i < hn; i++) { double du = (hT[i] - hT[0]) / 1e9 - mt; num += du * (hX[i] - mx); den += du * du; }
        if (den <= 0) return false;
        float v = (float) (num / den);
        if (Math.abs(v) < 5) return false;
        float x = (float) (mx + v * ((hT[hn - 1] - hT[0]) / 1e9 - mt));
        float C = centreX, sp = Math.abs(v), L = minX, R = maxX, dtc;
        if (v > 0) dtc = x <= C ? (C - x) / sp : ((R - x) + (R - C)) / sp;
        else dtc = x >= C ? (x - C) / sp : ((x - L) + (C - L)) / sp;
        long tc = hT[hn - 1] + (long) (dtc * 1e9);
        float vAt = ((v > 0 && x <= C) || (v < 0 && x >= C)) ? v : -v;   // velocity when it crosses

        long target = tc;
        if (onGrid && tg > 0.012f) {
            // the game reads the line at its steps: aim for the step closest to the centre
            double[] cons = new double[1];
            double ph = stepPhase(cons);
            if (cons[0] > 0.6) {
                long T = (long) (tg * 1e9);
                long base = (long) (Math.floor(tc / 1e9 / tg) * tg * 1e9) + (long) (ph * 1e9) + (long) (gridOff * 1e9);
                long best = base;
                for (long k = -2; k <= 2; k++) { long t = base + k * T; if (Math.abs(t - tc) < Math.abs(best - tc)) best = t; }
                target = best;
            }
        }
        boolean first = gameTaps == 0;
        float lead = delay + trim - (first ? firstCorr : 0f);
        long fire = target - (long) (lead * 1e9);
        long until = fire - now;
        status = String.format(Locale.US, "Running · taps %d · speed %.0f%s", taps, sp * 2, lastErrPx != 0 ? String.format(Locale.US, " · last %+.0f px", lastErrPx * 2) : "");
        if (until > 0 && until < 35 * MS) {
            fireAt = fire; tapTc = tc; tapV = vAt; tapFirst = first; tapTarget = target;
            dotBefore = findDot();
            log(String.format(Locale.US, "%d AIM tap %d%s speed %.0f x %.1f centre %.1f cross in %.1f ms target %+.1f ms lead %.1f ms grid %s",
                    ms, gameTaps + 1, first ? " (first)" : "", sp, x, C, (tc - now) / 1e6, (target - tc) / 1e6, lead * 1000, onGrid));
            return true;
        }
        return false;
    }

    /** Called by the tap thread right after the tap was sent. */
    void tapped(long sentAt, long doneAt) {
        firedAt = sentAt;
        taps++; gameTaps++;
        ignoreUntil = doneAt + 120 * MS;                   // the line speeds up after a tap: re-measure
        checkFrom = doneAt + 60 * MS;
        checkUntil = doneAt + 700 * MS;
    }

    private void learn(float lat, double tR, float errT) {
        if (lat < -0.15f || lat > 0.3f) return;
        if (tapFirst) {
            // first tap of a game: how far it landed from where the usual delay would have put it
            float corr = lat - delay;                         // + = the game read it later than usual
            firstHist[firstN % firstHist.length] = -corr; firstN++;   // store as "fire later by"
            firstCorr = clamp(median(firstHist, Math.min(firstN, firstHist.length)), -0.1f, 0.1f);
        } else {
            latHist[latN % latHist.length] = lat; latN++;
            int n = Math.min(latN, latHist.length);
            delay = clamp(n < 3 ? 0.5f * delay + 0.5f * lat : median(latHist, n), -0.05f, 0.25f);
        }
        // does the game read the line only at its steps? offset of the read from the step grid
        if (tg > 0.012f) {
            double[] cons = new double[1];
            double ph = stepPhase(cons);
            if (cons[0] > 0.6) {
                double off = ((tR / 1e9 - ph) % tg + tg) % tg;
                if (off > tg / 2) off -= tg;
                offHist[offN % offHist.length] = (float) off; offN++;
                int n = Math.min(offN, offHist.length);
                double cs = 0, sn = 0;
                for (int i = 0; i < n; i++) { double a = 2 * Math.PI * offHist[i] / tg; cs += Math.cos(a); sn += Math.sin(a); }
                double R = Math.hypot(cs, sn) / n;
                if (n >= 4) onGrid = R > 0.8;
                double a = Math.atan2(sn, cs);
                gridOff = (float) (a / (2 * Math.PI) * tg);
            }
        }
        learnedSomething = true;
    }

    static float median(float[] a, int n) {
        if (n <= 0) return 0;
        float[] c = Arrays.copyOf(a, n); Arrays.sort(c); return c[n / 2];
    }
    static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
