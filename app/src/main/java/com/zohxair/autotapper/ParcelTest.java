package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Free test rounds for Parcel Panic. Rounds that end below 5 points don't count, so the bot sorts exactly 4 parcels per round, looks at how
 * fast and how reliably its swipes land, and then ends the round itself with a wrong swipe. It never sends more than 4 right swipes in a
 * round, so a test can't use up a try. (No Android classes, so it can be tested in the simulator.)
 */
class ParcelTest {
    private final ParcelBrain b; private int level = 0, round = 0, wins = 0, landed = 0, tried = 0, worst = -1; private boolean bursts, wrongSent, counted; private double lastSend = -9, over = -9;
    boolean done, ok; String report = "", state = ""; int wrongDir = -1; int single = 0, burstLevel = -1; static final int FREE = 4;
    ParcelTest(ParcelBrain brain) { b = brain; b.learn = false; b.strict = true; b.maxAhead = 1; b.limit = 0; b.freshOnly = true; b.burst = 0; b.level = level; b.drop(); }

    /** After every picture that went through the brain. If wrongDir is 0 or more, that swipe has to be sent (it ends the round). */
    void onFrame(double t, double now) {
        wrongDir = -1; if (done) return; if (b.nq > 0) lastSend = now; boolean on = b.lock && !b.over;
        state = String.format(Locale.US, "FREE TEST, round %d · %s · %d of %d swipes landed", round + 1, on && !zero ? "waiting for a round that starts at 0" : bursts ? "4 at once" : "swipes of " + ParcelBrain.LEVEL[level][0] + " ms", landed, tried);
        if (on && !in) { in = true; zero = counted = wrongSent = false; b.limit = 0; }                                   // a new round: hands off until the score is known
        if (!on) {
            if (!in) return; in = false; b.limit = 0;
            if (!zero) { if (++blind >= 3) { done = true; ok = false; report = "TEST NOT POSSIBLE: I can't see a score of 0 at the start of a round"; b.log(report); } return; }
            if (!counted) result(b.conf >= FREE); next(); return;
        }
        if (!zero) { if (b.sent == 0 && b.conf == 0 && zeroScore(b) > 0.80f) { zero = true; blind = 0; b.limit = FREE; } return; }
        if (b.sent == 0) return; boolean all = b.conf >= FREE, late = b.sent >= FREE && now - lastSend > 1.2 || b.sent > b.conf && now - lastSend > 1.6;
        if (!counted && (all || late)) result(all);
        // end the round: the wrong way for the parcel whose turn it is, once nothing is on its way any more
        if (counted && !wrongSent && b.tgt == b.conf && now - lastSend > 0.35 && b.colour(b.conf) != 0) { int r = b.dir(b.colour(b.conf)); wrongDir = r == ParcelBrain.UP ? ParcelBrain.LEFT : ParcelBrain.UP; wrongSent = true; }
    }
    private boolean in, zero; private int blind;
    private void result(boolean all) {
        counted = true; int n = Math.min(b.conf, FREE); tried += Math.min(b.sent, FREE); landed += n; b.log(String.format(Locale.US, "TEST round %d: %s, swipes of %d ms: %d of %d landed, delay %.0f ms", round + 1, bursts ? "4 at once" : "one by one", ParcelBrain.LEVEL[level][0], n, Math.min(b.sent, FREE), b.lat * 1000)); pass = all;
    }
    private boolean pass;
    private void next() {
        round++; int top = ParcelBrain.LEVEL.length - 1;
        if (!bursts) {
            if (pass) { single = level; worst = 0; } if (pass && level < top) level++; else if (!pass && worst < 0) { if (++fails >= 2) { finish(false); return; } } else { bursts = true; level = single; }
        } else {
            if (pass) { if (++wins >= 2) { burstLevel = level; finish(true); return; } } else { wins = 0; if (level > 0) level--; else { finish(true); return; } }
        }
        b.level = level; b.burst = bursts ? FREE : 0; if (round > 14) finish(worst >= 0);
    }
    private int fails;

    // ---------- does the big score say 0? ----------
    private static final int ZW = 61, ZH = 54, ZY = -236, ZX = -31; private static byte[] zeroBits; private static final String ZERO =
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAGAAAAAAAAP//gAAAAAA///+AAAAAB////wAAAAD////+AAAAD/////wAAAD/////8AAAD//////AAAD//////wAAD//////8AAD//////+AAD//8AP//gAB//wAB//4AB//wAAP/8AA//wAAD//AAf/wAAB//gAf/4AAAf/wAP/4AAAP/8AH/8AAAD/+AD/8AAAB//AD/+AAAA//gB//AAAAP/wA//gAAAH/4Af/wAAAD/8AP/4AAAB/+AH/8AAAA//AD/+AAAAf/gB//AAAAP/wA//gAAAP/4AP/wAAAH/8AH/8AAAD/+AD/+AAAD/+AB//gAAB//AAf/4AAB//gAP/8AAB//gAD//gAB//wAB//4AD//wAAf//gP//4AAH//////4AAD//////4AAA//////4AAAP/////4AAAD/////4AAAAf////4AAAAH////wAAAAA////gAAAAAD///AAAAAAAH/4AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA==";
    /** 0.97 for a 0, at most about 0.75 for any other digit. */
    static float zeroScore(ParcelBrain b) {
        if (zeroBits == null) zeroBits = bits(ZERO, ZW * ZH); float best = 0; for (int dy = -8; dy <= 8; dy++) for (int dx = -2; dx <= 2; dx++) { long on = 0, off = 0; int n = 0, m = 0; for (int r = 0; r < ZH; r += 2) { int y = Math.round(b.yc + (ZY + r) * b.s) + dy; if (y < 0 || y >= b.h) return 0; for (int c = r >> 1 & 1; c < ZW; c += 2) { int x = Math.round(b.cx + (ZX + c) * b.s) + dx, o = y * b.rs + x * b.ps, l = ((b.buf[o] & 255) + (b.buf[o + 1] & 255) + (b.buf[o + 2] & 255)) / 3; if (zeroBits[r * ZW + c] != 0) { on += l; n++; } else { off += l; m++; } } } best = Math.max(best, ((float) on / n - (float) off / m) / 171f); }
        return best;
    }
    private static byte[] bits(String t, int n) { byte[] d = unpack(t), q = new byte[n]; for (int i = 0; i < n; i++) q[i] = (byte) (d[i >> 3] >> 7 - (i & 7) & 1); return q; }

    // ---------- "Counts from 5 Pts": is this round free? ----------
    private static final int PW = 180, PH = 22; private static byte[] pillBits; private static final String PILL =
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA+AAAAAAAAAAAOAAAAAAAB/AD+AAAAD/AAAAAAAQAAAeAAAAAAAD/gH/ggAAH/gAAAAAA4AAA8AAAAAAAD/gH/xwAAPDwAAAAAA4AAA4AAAAAAADAAHDxwAAOBwfBw43x+H4B+Nw+DPPADAAHBz8PgeAw/xw5/5+P8B+Pz/D//gHOAHBz8fwcABxxw5948OOA4Pjjj3zwH/gHBxw44cADx5w5444OAA4OHjzjhwH3gHDxw4AcADg5w5w44PgA4OHBzjhwDBwH/hw/AeADg5w5w44H8A4OHBzjhwABwH/BwfwOBzg5w5w44A+A4OHBzjhwCBwHgBwD4PBzx5w5w44IOA4OHjzjhwHBwHABww4H3xxx75w48OOA4ODnjjhwHngHAB444D/g/g/5w4fP8A4OB/DjhwD/gHAB8/4B+AfAe4wYOH4AYMA+DBhgA+ADAA8PgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    /** How well the text on the pill above the score matches "Counts from 5 Pts" (1 = perfect, below 0.5 = no). The "5" has to match too. */
    static float pill(ParcelBrain b) {
        if (!b.field) return 0; if (pillBits == null) pillBits = bits(PILL, PW * PH);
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
