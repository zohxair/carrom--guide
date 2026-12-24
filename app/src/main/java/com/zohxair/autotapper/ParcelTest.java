package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Free test rounds for Parcel Panic. Rounds that end below 5 points don't count, so the bot sorts exactly 4 parcels per round, looks at how
 * fast and how reliably its swipes land, and then ends the round itself with a wrong swipe. It never sends more than 4 right swipes in a
 * round, so a test can't use up a try. (No Android classes, so it can be tested in the simulator.)
 */
class ParcelTest {
    private final ParcelBrain b; private int level = 0, round = 0, wins = 0, landed = 0, tried = 0, worst = -1; private boolean bursts, wrongSent, counted, closed = true; private double lastSend = -9, over = -9, playT = -9;
    boolean done, ok; String report = "", state = ""; int wrongDir = -1; int single = 0, burstLevel = -1; static final int FREE = 4;
    ParcelTest(ParcelBrain brain) { b = brain; b.learn = false; b.strict = true; b.maxAhead = 1; b.limit = FREE; b.freshOnly = true; b.burst = 0; b.level = level; }

    /** After every picture that went through the brain. If wrongDir is 0 or more, that swipe has to be sent (it ends the round). */
    void onFrame(double t, double now) {
        wrongDir = -1; if (done) return; if (b.nq > 0) lastSend = now;
        state = String.format(Locale.US, "FREE TEST, round %d · %s · %d of %d swipes landed", round + 1, bursts ? "4 at once" : "swipes of " + ParcelBrain.LEVEL[level][0] + " ms", landed, tried);
        if (b.lock && !b.over) {
            playT = t; if (b.sent == 0) { counted = closed = wrongSent = false; return; } if (closed) return;
            boolean all = b.conf >= FREE, late = b.sent >= FREE && now - lastSend > 1.2 || b.sent > b.conf && now - lastSend > 1.6;
            if (!counted && (all || late)) result(all);
            // end the round: the wrong way for the parcel whose turn it is, once nothing is on its way any more
            if (counted && !wrongSent && b.tgt == b.conf && now - lastSend > 0.35 && b.colour(b.conf) != 0) { int r = b.dir(b.colour(b.conf)); wrongDir = r == ParcelBrain.UP ? ParcelBrain.LEFT : ParcelBrain.UP; wrongSent = true; }
        } else if (b.over && !counted && !closed && b.sent > 0) result(b.conf >= FREE);
        if (counted && !closed && (b.over || !b.lock)) next();
    }
    private void result(boolean all) {
        counted = true; int n = Math.min(b.conf, FREE); tried += Math.min(b.sent, FREE); landed += n; b.log(String.format(Locale.US, "TEST round %d: %s, swipes of %d ms: %d of %d landed, delay %.0f ms", round + 1, bursts ? "4 at once" : "one by one", ParcelBrain.LEVEL[level][0], n, Math.min(b.sent, FREE), b.lat * 1000)); pass = all;
    }
    private boolean pass;
    private void next() {
        closed = true; round++; int top = ParcelBrain.LEVEL.length - 1;
        if (!bursts) {
            if (pass) { single = level; worst = 0; } if (pass && level < top) level++; else if (!pass && worst < 0) { if (++fails >= 2) { finish(false); return; } } else { bursts = true; level = single; }
        } else {
            if (pass) { if (++wins >= 2) { burstLevel = level; finish(true); return; } } else { wins = 0; if (level > 0) level--; else { finish(true); return; } }
        }
        b.level = level; b.burst = bursts ? FREE : 0; if (round > 14) finish(worst >= 0);
    }
    private int fails;

    // ---------- "Counts from 5 Pts": is this round free? ----------
    private static final int PW = 180, PH = 22; private static byte[] pillBits; private static final String PILL =
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA+AAAAAAAAAAAOAAAAAAAB/AD+AAAAD/AAAAAAAQAAAeAAAAAAAD/gH/ggAAH/gAAAAAA4AAA8AAAAAAAD/gH/xwAAPDwAAAAAA4AAA4AAAAAAADAAHDxwAAOBwfBw43x+H4B+Nw+DPPADAAHBz8PgeAw/xw5/5+P8B+Pz/D//gHOAHBz8fwcABxxw5948OOA4Pjjj3zwH/gHBxw44cADx5w5444OAA4OHjzjhwH3gHDxw4AcADg5w5w44PgA4OHBzjhwDBwH/hw/AeADg5w5w44H8A4OHBzjhwABwH/BwfwOBzg5w5w44A+A4OHBzjhwCBwHgBwD4PBzx5w5w44IOA4OHjzjhwHBwHABww4H3xxx75w48OOA4ODnjjhwHngHAB444D/g/g/5w4fP8A4OB/DjhwD/gHAB8/4B+AfAe4wYOH4AYMA+DBhgA+ADAA8PgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    /** How well the text on the pill above the score matches "Counts from 5 Pts" (1 = perfect, below 0.5 = no). The "5" has to match too. */
    static float pill(ParcelBrain b) {
        if (!b.field) return 0; if (pillBits == null) { byte[] d = unpack(PILL); pillBits = new byte[PW * PH]; for (int i = 0; i < pillBits.length; i++) pillBits[i] = (byte) (d[i >> 3] >> 7 - (i & 7) & 1); }
        float best = 0; for (float q = 0.94f; q < 1.07f; q += 0.03f) { float s = b.s * q; for (int y = Math.round(0.10f * b.h); y < 0.32f * b.h; y++) for (int dx = -8; dx <= 8; dx += 2) { float a = match(b, b.cx + 16 * s + dx, y, s, 0, PW, 4); if (a > 0.42f) for (int ex = -1; ex <= 1; ex++) { float c = Math.min(match(b, b.cx + 16 * s + dx + ex, y, s, 0, PW, 1), match(b, b.cx + 16 * s + dx + ex, y, s, 125, 140, 1) + 0.1f); if (c > best) best = c; } } }
        return best;
    }
    /** Difference between text and background places, from -1 to 1. */
    private static float match(ParcelBrain b, float mx, int y0, float s, int c0, int c1, int step) {
        long on = 0, off = 0; int n = 0, m = 0; for (int r = 0; r < PH; r += step == 1 ? 1 : 2) { int y = Math.round(y0 + r * s); if (y >= b.h) return 0; for (int c = c0 + (r % step); c < c1; c += step) { int x = Math.round(mx + (c - PW / 2f) * s); if (x < 0 || x >= b.w) return 0; int o = y * b.rs + x * b.ps, l = ((b.buf[o] & 255) + (b.buf[o + 1] & 255) + (b.buf[o + 2] & 255)) / 3; if (pillBits[r * PW + c] != 0) { on += l; n++; } else { off += l; m++; } } }
        return n == 0 || m == 0 ? 0 : ((float) on / n - (float) off / m) / 180f;
    }
    private static byte[] unpack(String t) { byte[] d = new byte[t.length() * 3 / 4]; int v = 0, k = 0, n = 0; for (int i = 0; i < t.length(); i++) { char c = t.charAt(i); int q = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : 63; v = v << 6 | q; if (++n == 4) { d[k++] = (byte) (v >> 16); d[k++] = (byte) (v >> 8); d[k++] = (byte) v; n = v = 0; } } return d; }
    private void finish(boolean good) {
        done = true; ok = good; b.limit = 0; b.burst = 0;
        report = good ? String.format(Locale.US, "TEST PASSED: %d of %d swipes landed, delay %.0f ms, swipes of %d ms%s", landed, tried, b.lat * 1000, ParcelBrain.LEVEL[single][0], burstLevel >= 0 ? ", bursts OK" : ", bursts not reliable") : String.format(Locale.US, "TEST FAILED: only %d of %d swipes landed", landed, tried); b.log(report);
    }
}
