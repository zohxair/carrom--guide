package com.zohxair.autotapper;

import java.util.Locale;

/**
 * "Doble": two ships, four lanes. Tapping the left half moves the teal ship (lanes 0/1) to its other lane,
 * tapping the right half moves the orange ship (lanes 2/3) - until "CONTROLS WILL SWAP", after which the halves
 * are swapped (the middle line turns gold). Pink blocks fall; gold gems give points.
 *
 * Every frame: find both ships, every block and gem per lane, the fall speed, and for each ship decide whether to
 * change lane now. A ship moves early - as soon as its lane has a block coming and the other lane is free for the
 * whole move - so a block in the other lane can never trap it. Gems are picked up only when that's safe.
 * Coordinates are capture pixels (half the screen, 540 wide on a 1080 phone).
 */
public class DobleBrain {
    static final long MS = 1_000_000L;
    byte[] px; int rs, ps, w, h;

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    static int R(int c) { return c >> 16 & 0xff; }
    static int G(int c) { return c >> 8 & 0xff; }
    static int B(int c) { return c & 0xff; }
    static boolean teal(int c) { return G(c) > 170 && B(c) > 160 && R(c) < 120; }
    static boolean orange(int c) { int r = R(c), g = G(c), b = B(c); return r > 220 && g > 120 && g < 190 && b < 110; }
    static boolean pink(int c) { int r = R(c), g = G(c), b = B(c); return r > 200 && g < 120 && b > 80 && b < 150; }
    static boolean gem(int c) { int r = R(c), g = G(c), b = B(c); return r > 120 && g > 100 && b < 115 && r - g < 45 && r - b > 45; }

    // ---------- tuning ----------
    static float LAT = 0.09f;          // capture -> tap -> game reacts (s)
    static float MOVE = 0.12f;         // lane change time (s), learned
    static float EARLY = 1.25f;        // start dodging this long before a block arrives (s)
    static float CLEAR = 0.10f;        // extra free time needed in the lane we move into (s)
    static float GEM_SAFE = 0.45f;     // a gem is only worth it if that lane stays free this long after it (s)

    // ---------- what we see ----------
    final float[] laneX = new float[4];
    float[] shipX = new float[2], shipTop = new float[2], shipBot = new float[2];
    int[] shipLane = new int[2];
    boolean[] shipSeen = new boolean[2], shipMoving = new boolean[2];
    boolean seen;                       // both ships found this frame
    static final int MAXB = 12;
    final float[][] bTop = new float[4][MAXB], bBot = new float[4][MAXB];
    final int[] nb = new int[4];
    final float[][] gTop = new float[4][MAXB], gBot = new float[4][MAXB];
    final int[] ng = new int[4];
    float speed = 400;                  // px/s, block fall speed
    private final float[] prevLow = new float[4];
    private long prevT = 0;
    boolean swapped = false;            // halves swapped (middle line gold)
    private int swapVotes = 0;
    private long swapLockUntil = 0;
    float divB;                         // blue minus green of the middle line (log)
    boolean oneVisible;                 // the swap countdown shows "1": the controls swap in ~0.8 s
    private long oneSince = 0, swapChangedAt = 0;
    private int oneFrames = 0;
    static float SWAP_AT = 0.72f;      // the swap comes this long after the "1" (s, measured)
    float ringFrac;

    // ---------- taps ----------
    private final long[] tapAt = new long[2];       // per ship: when we last asked it to move (0 once it moved)
    private final long[] lastTapAt = new long[2];
    private final float[] tapFromX = new float[2];
    private final int[] tapHalf = new int[2];
    int frames = 0, taps = 0, flips = 0;
    private long bothTap = 0;
    final float[] hitCur = new float[2], hitOther = new float[2];
    String why = "";

    void reset() {
        frames = 0; taps = 0; speed = 400; prevT = 0; swapped = false; swapVotes = 0; swapLockUntil = 0; oneSince = 0; swapChangedAt = 0;
        for (int i = 0; i < 4; i++) prevLow[i] = -1;
        tapAt[0] = tapAt[1] = 0; lastTapAt[0] = lastTapAt[1] = 0;
    }

    // ---------- seeing ----------
    private void findShips() {
        int y0 = (int) (h * 0.55f), y1 = (int) (h * 0.95f);
        for (int s = 0; s < 2; s++) {
            int xa = s == 0 ? 0 : w / 2, xb = s == 0 ? w / 2 : w;
            int l = w, r = -1, t = h, b = -1, n = 0;
            for (int y = y0; y < y1; y += 2)
                for (int x = xa; x < xb; x += 2) {
                    int c = rgb(x, y);
                    if (s == 0 ? teal(c) : orange(c)) { n++; if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y; }
                }
            shipSeen[s] = n > 40 && r - l < w * 0.2f;
            if (!shipSeen[s]) continue;
            shipX[s] = (l + r) / 2f; shipTop[s] = t; shipBot[s] = b;
            int la = 2 * s, lb = 2 * s + 1;
            shipLane[s] = Math.abs(shipX[s] - laneX[la]) < Math.abs(shipX[s] - laneX[lb]) ? la : lb;
            shipMoving[s] = Math.abs(shipX[s] - laneX[shipLane[s]]) > w * 0.03f;
        }
        seen = shipSeen[0] && shipSeen[1];
    }

    private void findObjects(long ft) {
        int yA = (int) (h * 0.13f), yB = (int) (h * 0.97f);
        int half = Math.round(w * 0.052f);
        for (int L = 0; L < 4; L++) {
            nb[L] = 0; ng[L] = 0;
            int cx = Math.round(laneX[L]);
            int runS = -1, last = -10, gS = -1, gLast = -10;
            for (int y = yA; y < yB; y++) {
                int pc = 0, gc = 0, gl = 9999, gr = -1;
                for (int x = cx - half; x <= cx + half; x += 2) {
                    int c = rgb(x, y);
                    if (pink(c)) pc++; else if (gem(c)) { gc++; if (x < gl) gl = x; if (x > gr) gr = x; }
                }
                if (gc >= 2) {      // gems are small diamonds; gold text ("SWAPPED!") is wide
                    if (gr - gl > w * 0.045f) gc = 0;
                    else for (int x = cx - half - 16; x <= cx + half + 16; x += 32) if (x >= 0 && x < w && gem(rgb(x, y))) { gc = 0; break; }
                }
                if (pc >= half / 3) {
                    if (runS < 0 || y - last > 3) { close(L, runS, last, true); runS = y; }
                    last = y;
                }
                if (gc >= 2) {
                    if (gS < 0 || y - gLast > 3) { close(L, gS, gLast, false); gS = y; }
                    gLast = y;
                }
            }
            close(L, runS, last, true);
            close(L, gS, gLast, false);
        }
        // fall speed: the lowest block in each lane, frame to frame
        float dt = prevT == 0 ? 0 : (ft - prevT) / 1e9f;
        float sum = 0; int n = 0;
        for (int L = 0; L < 4; L++) {
            float low = -1;
            for (int i = 0; i < nb[L]; i++) if (bBot[L][i] < h * 0.95f) low = Math.max(low, bBot[L][i]);
            if (dt > 0.003f && dt < 0.1f && low > 0 && prevLow[L] > 0) {
                float v = (low - prevLow[L]) / dt;
                if (v > 100 && v < 4000) { sum += v; n++; }
            }
            prevLow[L] = low;
        }
        if (n > 0) { float m = sum / n; m = Math.max(speed * 0.7f, Math.min(speed * 1.4f, m)); speed += 0.06f * (m - speed); }
        prevT = ft;
    }

    private void close(int L, int s, int e, boolean block) {
        if (s < 0) return;
        if (block) {
            if (e - s < h * 0.015f || nb[L] >= MAXB) return;
            bTop[L][nb[L]] = s; bBot[L][nb[L]] = e; nb[L]++;
        } else {
            if (e - s < 4 || e - s > h * 0.05f || ng[L] >= MAXB) return;
            gTop[L][ng[L]] = s; gBot[L][ng[L]] = e; ng[L]++;
        }
    }

    private void readDivider(long ft) {
        int x0 = w / 2 - 1;
        long sr = 0, sg = 0, sb = 0; int n = 0;
        for (int y = (int) (h * 0.26f); y < (int) (h * 0.94f); y += 3)
            for (int x = x0; x <= x0 + 2; x++) {
                int c = rgb(x, y);
                if (R(c) + G(c) + B(c) > 330 || pink(c)) continue;      // text, blocks, flashes
                sr += R(c); sg += G(c); sb += B(c); n++;
            }
        if (n < 50) return;
        divB = (sb - sg) / (float) n;
        dividerVote(divB < 4, ft);
    }

    void dividerVote(boolean gold, long ft) {
        if (ft < swapLockUntil) return;
        if (gold != swapped) { if (++swapVotes >= 3) { swapped = gold; swapVotes = 0; swapChangedAt = ft; log(String.format(Locale.US, "%d controls %s (line b-g %.0f)", ft / MS, swapped ? "SWAPPED" : "normal", divB)); } }
        else swapVotes = 0;
    }

    /** The countdown ring in the middle: its "1" has much less white than "3" and "2". */
    private void readCountdown() {
        int x0 = (int) (w * 0.426f), x1 = (int) (w * 0.574f), y0 = (int) (h * 0.53f), y1 = (int) (h * 0.632f);
        int n = 0, tot = 0;
        for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) {
            int c = rgb(x, y); tot++;
            if (R(c) > 200 && G(c) > 200 && B(c) > 200) n++;
        }
        ringFrac = n / (float) Math.max(1, tot);
        oneVisible = ringFrac > 0.05f && ringFrac < 0.12f;
    }

    // ---------- deciding ----------
    /** When the lane is next occupied at the ship's height, at or after time `from` (s); 99 if never (in view). */
    private float nextHit(int L, int s, float from) {
        float best = 99, v = Math.max(speed, 150);
        for (int i = 0; i < nb[L]; i++) {
            float tIn = (shipTop[s] + 4 - bBot[L][i]) / v, tOut = (shipBot[s] - 4 - bTop[L][i]) / v;
            if (tOut < from) continue;
            best = Math.min(best, Math.max(tIn, from));
        }
        return best;
    }
    /** Is the lane free over [a, b] seconds from now? */
    private boolean freeOver(int L, int s, float a, float b) {
        float v = Math.max(speed, 150);
        for (int i = 0; i < nb[L]; i++) {
            float tIn = (shipTop[s] - 6 - bBot[L][i]) / v, tOut = (shipBot[s] + 6 - bTop[L][i]) / v;
            if (tIn < b && tOut > a) return false;
        }
        return true;
    }
    private float nextGem(int L, int s) {
        float best = 99, v = Math.max(speed, 150);
        for (int i = 0; i < ng[L]; i++) {
            float t = (shipTop[s] - gBot[L][i]) / v;
            if (t > 0) best = Math.min(best, t);
        }
        return best;
    }

    /**
     * One frame. Returns which screen halves to tap: bit 0 = left half, bit 1 = right half.
     */
    int onFrame(long ft) {
        frames++;
        if (laneX[0] == 0) for (int i = 0; i < 4; i++) laneX[i] = w * (0.125f + 0.25f * i);
        findShips();
        if (!seen) return 0;
        findObjects(ft);
        readDivider(ft);
        readCountdown();
        return decide(ft);
    }

    /** The decision, from what findShips / findObjects / readDivider saw (the simulator fills those in directly). */
    private long lastDecide = -1;

    int decide(long ft) {
        lastDecide = ft;
        int out = 0;
        // swap countdown: "1" shows ~0.8 s before the swap. Get both ships somewhere safe through the swap, then
        // don't tap around the moment it happens (a tap then could move the wrong ship) unless there's no choice.
        oneFrames = oneVisible ? oneFrames + 1 : 0;
        if (oneFrames >= 3 && oneSince == 0 && ft - swapChangedAt > 2000 * MS) { oneSince = ft; log(ft / MS + " swap countdown at 1"); }
        if (oneSince != 0 && (ft - oneSince > 1800 * MS || swapChangedAt > oneSince)) oneSince = 0;
        float sinceOne = oneSince == 0 ? -1 : (ft - oneSince) / 1e9f;
        float through = sinceOne < 0 || sinceOne > SWAP_AT ? 0 : SWAP_AT + 0.15f - sinceOne;   // stay safe this long
        float landing = sinceOne < 0 ? -1 : sinceOne + LAT;        // when a tap sent now reaches the game
        boolean mapFlip = landing > SWAP_AT;                       // it will most likely have swapped by then
        boolean unsure = landing > SWAP_AT - 0.12f && landing < SWAP_AT + 0.12f;
        StringBuilder wy = new StringBuilder();
        for (int s = 0; s < 2; s++) {
            // did our last tap move the right ship? if the other one moved instead, the controls are swapped
            if (tapAt[s] != 0) {
                float moved = Math.abs(shipX[s] - tapFromX[s]);
                int o = 1 - s;
                boolean otherMoved = tapAt[o] == 0 && shipMoving[o] && ft - bothTap > 600 * MS && ft - lastTapAt[o] > 350 * MS;
                if (moved > w * 0.05f) { tapAt[s] = 0; continue; }
                if (otherMoved && ft - tapAt[s] > 120 * MS) {
                    // the other ship moved instead: the controls just swapped. Fix the mapping and decide again now.
                    log(String.format(Locale.US, "%d tap for ship %d moved the other ship: controls swapped", ft / MS, s));
                    swapped = !swapped; flips++; swapLockUntil = ft + 1500 * MS; swapChangedAt = ft;
                    oneSince = 0; mapFlip = false; unsure = false;
                    tapAt[s] = 0;
                } else if (ft - tapAt[s] > 280 * MS) {
                    log(String.format(Locale.US, "%d tap for ship %d did nothing", ft / MS, s));
                    tapAt[s] = 0;
                } else continue;                   // wait for this move to happen before deciding again
            }
            if (shipMoving[s]) continue;
            int cur = shipLane[s], oth = cur ^ 1;
            float reach = LAT + MOVE;              // when we'd be fully in the other lane
            float hc = nextHit(cur, s, 0), ho = nextHit(oth, s, 0);
            hitCur[s] = hc; hitOther[s] = ho;
            boolean otherFree = freeOver(oth, s, 0, reach + CLEAR);
            boolean go = false; String reason = "";
            if (unsure) {
                // a tap now lands right as the controls swap: only if it can't wait
                if (hc < reach + 0.12f && otherFree && ho > hc) { go = true; reason = "dodge (swap moment)"; }
            }
            else if (through > 0 && hc < through && otherFree && ho > through) { go = true; reason = "safe for swap"; }
            else if (hc < EARLY && otherFree && ho > hc + 0.12f) { go = true; reason = "dodge"; }
            else if (hc < reach + 0.05f && otherFree && ho > hc) { go = true; reason = "dodge late"; }
            else if (hc > 0.9f && through == 0) {
                // a gem in the other lane, and it stays safe there a while after it
                float gO = nextGem(oth, s), gC = nextGem(cur, s);
                if (gO < 1.0f && gO > reach + 0.03f && gO < gC && otherFree && freeOver(oth, s, 0, gO + GEM_SAFE)) { go = true; reason = "gem"; }
            }
            if (go && unsure) {
                // the swap is landing right about now, so we can't know which half moves this ship. If the other
                // ship can safely change lane too, tap both halves: then this ship moves whichever way it goes.
                int o = 1 - s;
                if (!shipMoving[o] && tapAt[o] == 0 && freeOver(shipLane[o] ^ 1, o, 0, reach + CLEAR + 0.15f)) {
                    out |= 3; tapAt[s] = ft; tapFromX[s] = shipX[s]; tapAt[o] = ft; tapFromX[o] = shipX[o]; lastTapAt[s] = lastTapAt[o] = ft;
                    tapHalf[s] = 0; tapHalf[o] = 1; taps += 2; bothTap = ft;
                    wy.append(String.format(Locale.US, " ship%d %s during the swap: both halves;", s, reason));
                    break;
                }
            }
            if (go) {
                int halfToTap = (s == 0) ^ (swapped ^ mapFlip) ? 0 : 1;
                out |= 1 << halfToTap;
                tapAt[s] = ft; lastTapAt[s] = ft; tapFromX[s] = shipX[s]; tapHalf[s] = halfToTap; taps++;
                wy.append(String.format(Locale.US, " ship%d %s (lane %d hit %.2fs, other %.2fs) tap %s;", s, reason, cur, hc, ho, halfToTap == 0 ? "L" : "R"));
            }
        }
        why = wy.toString();
        if (out != 0) log(String.format(Locale.US, "%d v %.0f%s%s", ft / MS, speed, swapped ? " [swapped]" : "", why));
        return out;
    }

    /** Called if the tap couldn't be sent (gesture busy): forget we asked so we decide again next frame. */
    void unTap(int mask) {
        for (int s = 0; s < 2; s++) if ((mask >> tapHalf[s] & 1) != 0 && tapAt[s] == lastDecide) { tapAt[s] = 0; taps--; }
        if (bothTap == lastDecide) bothTap = 0;
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) {
        if (log.length() > 200_000) log.delete(0, 50_000);
        log.append(s).append('\n');
    }
}
