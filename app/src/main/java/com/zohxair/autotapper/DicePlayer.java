package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Decides when to answer in "Dice Roll" (plain Java so it can be tested off the phone).
 *
 * How the game behaves (from the recording): while the dice roll they are drawn about 11% bigger and tumble;
 * each one lands showing its final face, and when all four are down they shrink back to their resting size
 * and the timer starts. So the answer goes in the moment the dice shrink with the same faces showing (or
 * match the learned resting spot). If the game turns out not to do that, any reading that holds for a
 * moment is trusted.
 *
 * A right answer turns green. If nothing shows up the taps were ignored (type again, and wait a little
 * longer after landing next time); if only one digit shows, or it stays white, delete and type again.
 */
final class DicePlayer {
    static final int NONE = 0, TYPE = 1, DELETE = 2, OVER = 3;
    static final long MS = 1_000_000L;

    final DiceBrain b;
    DicePlayer(DiceBrain b) { this.b = b; }

    // learned (saved by the service)
    final int[][] rest = new int[4][4];
    boolean restOk = false, restDirty = false;
    long gapMs = 16;                       // between the two digits; grows if a digit goes missing
    long waitMs = 0;                       // extra wait after landing before typing (grows if taps get ignored)

    // outputs
    int value = -1;                        // number to type (TYPE)
    String status = "";                    // last event, for the panel
    int statusSeq = 0;
    int rounds = 0, retries = 0, answers = 0;
    String lastGame = "";
    final StringBuilder times = new StringBuilder();
    final StringBuilder log = new StringBuilder();

    private static final int WAIT = 0, ANSWERED = 1;
    private int state = WAIT;
    // reading history
    private int pSum = -1, lastSum = -1;
    private String lastWhy = "";
    private final int[] pPips = new int[4];
    private final int[][] pBox = new int[4][4];
    private long runStart = 0;             // first frame of the current still run (boxes within 1 px)
    private long sameStart = 0;            // first frame of the current run of identical readings
    private float bigStill = 0;            // biggest calm size with these faces (the dice are bigger while rolling)
    private final int[][] liftBox = new int[4][4];
    private int rolledN = 0;               // frames since the last answer that showed a roll
    private boolean mayRepeat = true;      // may answer without a roll first (just started, or after deleting)
    private boolean onGame = false;
    // the answer in flight
    private int answer = -1, misses = 0, moveN = 0;
    private long typedAt = 0, settledAt = 0, settleT = 0, coolUntil = 0, offSince = 0, confirmT = 0;
    private float answerSize = 0;
    private final int[][] aBox = new int[4][4];
    private String how = "";
    private boolean gaveUp = false, typedThisGame = false, unconfirmed = false, checked = false, fastAnswer = false;

    void reset() {
        state = WAIT; pSum = -1; lastSum = -1; runStart = 0; sameStart = 0; bigStill = 0; settleT = 0; rolledN = 0;
        mayRepeat = true; answer = -1; misses = 0; moveN = 0; gaveUp = false; typedThisGame = false; unconfirmed = false;
        coolUntil = 0; offSince = 0; answerSize = 0; rounds = 0; answers = 0; times.setLength(0); onGame = false;
    }

    /** Call when the taps for TYPE were sent (System.nanoTime()). */
    void typed(long now) { typedAt = now; }

    private void say(String s) { status = s; statusSeq++; }

    /** What it sees right now, for the panel. */
    String diag() {
        if (!b.keysOk) return "Looking for the keypad (" + b.why + ")";
        if (!onGame) return "Keypad gone (not the game screen?)";
        if (state == ANSWERED) return "Typed " + answer + ", checking…";
        if (lastSum > 0) return "Dice " + lastSum + " " + Arrays.toString(pPips) + (rolledN >= 6 || mayRepeat ? "" : " (answered)");
        return "Dice: " + lastWhy;
    }

    /** One captured frame (t = its time, ns). Returns NONE, TYPE (value), DELETE (4 backspaces) or OVER (game ended). */
    int onFrame(long t) {
        long ms = t / MS;
        if (!b.keysOk) {
            onGame = false;
            if (!b.findKeys()) return NONE;
            log(String.format(Locale.US, "%d KEYS 1@%.0f,%.0f 9@%.0f,%.0f 0@%.0f,%.0f del@%.0f,%.0f top %d", ms,
                    b.keyX[1], b.keyY[1], b.keyX[9], b.keyY[9], b.keyX[0], b.keyY[0], b.keyX[10], b.keyY[10], b.keyTop));
            offSince = 0;
        }
        onGame = b.gameScreen();
        if (!onGame) {
            if (offSince == 0) { offSince = t; log(ms + " not the game screen"); }
            if (state == WAIT) rolledN++;                              // dice not on screen counts as "not the old dice"
            if (t - offSince > 300 * MS && (state == ANSWERED || unconfirmed)) confirm(t, "game over");
            if (t - offSince > 800 * MS && typedThisGame) {
                log(ms + " GAME OVER " + times);
                lastGame = times.toString();
                say("Done! Bot time per round: " + lastGame);
                state = WAIT; mayRepeat = false; rolledN = 0; b.keysOk = false; rounds = 0; times.setLength(0); typedThisGame = false;
                return OVER;
            }
            if (t - offSince > 1500 * MS) b.keysOk = false;          // look for the keypad again
            return NONE;
        }
        offSince = 0;

        int sum = b.read();
        float size = sum > 0 ? b.size() : 0;
        boolean same = sum > 0 && sum == pSum && Arrays.equals(b.pips, pPips);
        boolean still = same && near(pBox, 1);
        boolean calm = same && near(pBox, 3);
        if (!same) { sameStart = t; bigStill = 0; }
        if (!still) runStart = t;
        if (calm && size >= bigStill) { bigStill = size; for (int k = 0; k < 4; k++) System.arraycopy(b.box[k], 0, liftBox[k], 0, 4); }
        pSum = sum; lastSum = sum;
        if (sum > 0) { System.arraycopy(b.pips, 0, pPips, 0, 4); for (int k = 0; k < 4; k++) System.arraycopy(b.box[k], 0, pBox[k], 0, 4); }
        else lastWhy = b.why;

        if (state == ANSWERED) {
            if (still && sum == answer) { answerSize = size; for (int k = 0; k < 4; k++) System.arraycopy(b.box[k], 0, aBox[k], 0, 4); }
            int yTop = Math.max(aBox[2][3], aBox[3][3]) + 4;
            if (t - typedAt > 30 * MS && b.greenAnswer(answer >= 10 ? 2 : 1, yTop)) { confirm(t, "green"); return NONE; }
            moveN = rolling(sum, size) ? moveN + 1 : 0;
            if (moveN >= 3) { confirm(t, "next roll"); return NONE; }
            if (t - typedAt > 150 * MS && !checked) {
                checked = true;
                float asp = b.numberAspect(yTop);
                if (asp == 0) {                                  // nothing showed up: the taps were ignored, type again
                    misses++; retries++; unconfirmed = true;
                    if (fastAnswer) waitMs = Math.min(150, waitMs + 15);   // the game wasn't taking input yet
                    state = WAIT; runStart = t; coolUntil = t; mayRepeat = misses < 4; gaveUp = misses >= 4;
                    log(ms + " NOTHING TYPED for " + answer + ", wait after landing " + waitMs + "ms" + (gaveUp ? " -> give up" : " -> type again"));
                    say(gaveUp ? "My taps aren't landing. Is Auto Tapper switched on in Accessibility?" : "Taps ignored, typing " + answer + " again");
                    return NONE;
                }
                if (answer >= 10 && asp < 1.0f) {                // only one digit showed up
                    if (fastAnswer) waitMs = Math.min(150, waitMs + 10);   // first digit too early, or
                    gapMs = Math.min(40, gapMs + 6);                       // second digit too soon after the first
                    return notTaken(t, "one digit missing, wait " + waitMs + "ms gap " + gapMs + "ms");
                }
            }
            if (t - typedAt > 400 * MS) return notTaken(t, "not green");
            return NONE;
        }

        // ---------- WAIT ----------
        if (rolling(sum, size)) rolledN++;
        boolean changed = sum != lastLogSum || still != lastLogStill;
        lastLogSum = sum; lastLogStill = still;
        if (sum < 0) { if (changed) log(ms + " -(" + b.why + ")"); return NONE; }
        // still showing the dice we answered long after "right": the game never took it
        if (!mayRepeat && !gaveUp && rolledN < 6 && sum == answer && near(aBox, 2) && t - confirmT > 1600 * MS && t >= coolUntil) {
            undoRound();
            return notTaken(t, "game did not move on");
        }
        boolean atRest = restOk && near(rest, 1) && Math.abs(size - restSize()) <= restSize() * 0.015f;
        boolean shrinking = same && bigStill > 0 && allShrunk(0.95f);          // every die smaller both ways, same faces
        boolean shrunk = still && bigStill > 0 && size <= bigStill * 0.93f;    // resting dice are ~10% smaller
        boolean lifted = bigStill > 0 && size > bigStill * 0.97f;
        boolean steady = same && t - sameStart >= (lifted ? 250 : 120) * MS;   // same faces for a while
        boolean fresh = rolledN >= 6 || mayRepeat;
        if (changed || atRest || shrinking || (steady && fresh && settleT == 0))
            log(String.format(Locale.US, "%d %d%s %.1f same=%b still=%b big=%.1f rest=%b shrinking=%b steady=%b rolled=%d", ms, sum,
                    Arrays.toString(b.pips), size, same, still, bigStill, atRest, shrinking, steady, rolledN));
        if (rolledN >= 6) {
            if (unconfirmed) { confirm(t, "next roll came"); rolledN = 6; }
            misses = 0; gaveUp = false;
        }
        if (!same) settleT = 0;
        if (settleT == 0) {
            if (atRest && same) { how = "rest"; settleT = t; }
            else if (shrinking) { how = "shrinking"; settleT = t; }
            else if (shrunk) { how = "shrink"; settleT = runStart; }
            else if (steady) { how = "steady"; settleT = sameStart; }
        }
        if (!fresh || t < coolUntil || settleT == 0 || t - settleT < waitMs * MS) return NONE;
        settledAt = settleT;
        fastAnswer = !how.equals("steady") && t - settleT < (waitMs + 30) * MS;
        value = answer = sum;
        answerSize = size;
        for (int k = 0; k < 4; k++) System.arraycopy(b.box[k], 0, aBox[k], 0, 4);
        state = ANSWERED; moveN = 0; mayRepeat = false; typedAt = t; typedThisGame = true; rolledN = 0; checked = false;
        answers++;
        log(ms + " TYPE " + sum + " (" + how + ")");
        return TYPE;
    }

    /** Every die is at most f of its size while it sat still bigger (the shrink at the end of a roll). */
    private boolean allShrunk(float f) {
        for (int k = 0; k < 4; k++) {
            int lw = liftBox[k][2] - liftBox[k][0] + 1, lh = liftBox[k][3] - liftBox[k][1] + 1;
            int w = b.box[k][2] - b.box[k][0] + 1, h = b.box[k][3] - b.box[k][1] + 1;
            if (w > lw * f || h > lh * f) return false;
        }
        return true;
    }

    /** A frame that belongs to a roll: unreadable, or dice drawn bigger than when we last answered. */
    private boolean rolling(int sum, float size) { return sum < 0 || (answerSize > 0 && size > answerSize * 1.05f); }

    private float restSize() {
        float s = 0;
        for (int k = 0; k < 4; k++) s += (rest[k][2] - rest[k][0] + 1) + (rest[k][3] - rest[k][1] + 1);
        return s / 8f;
    }

    /** The answer was not accepted: delete it (4 backspaces) and type it again; give up after 4 tries. */
    private int notTaken(long t, String why) {
        misses++; retries++; unconfirmed = true;
        state = WAIT; runStart = t; coolUntil = t + 140 * MS;
        if (misses >= 4) {
            mayRepeat = false; rolledN = 0; gaveUp = true;
            say("I read " + answer + " but it isn't being taken. Type it yourself, I'll do the next ones");
            log(t / MS + " GIVE UP on " + answer + " (" + why + ")");
        } else {
            mayRepeat = true;
            say(answer + " wasn't taken, typing it again");
            log(t / MS + " NOT TAKEN " + answer + " (" + why + ") -> delete and retype");
        }
        return DELETE;
    }

    private void undoRound() {
        if (rounds > 0) rounds--;
        int i = times.lastIndexOf(" · ");
        times.setLength(Math.max(0, i));
    }

    private void confirm(long t, String why) {
        confirmT = t; unconfirmed = false;
        if (gapMs > 16) gapMs--;                               // drift back to fast typing while things work
        rounds++;
        long took = Math.max(0, (typedAt - settledAt) / MS);
        times.append(times.length() > 0 ? " · " : "").append(took).append("ms");
        say("Round " + rounds + ": " + answer + " in " + took + " ms");
        log(t / MS + " RIGHT " + answer + " (" + why + ") " + took + "ms after the dice settled (" + how + ")");
        if (!why.equals("game over") && !(restOk && near(rest, aBox, 0))) {
            for (int k = 0; k < 4; k++) System.arraycopy(aBox[k], 0, rest[k], 0, 4);
            restOk = true; restDirty = true;
        }
        state = WAIT; rolledN = 0; mayRepeat = false; moveN = 0;
    }

    private boolean near(int[][] ref, int tol) { return near(ref, b.box, tol); }
    private static boolean near(int[][] a, int[][] c, int tol) {
        for (int k = 0; k < 4; k++) for (int j = 0; j < 4; j++) if (Math.abs(a[k][j] - c[k][j]) > tol) return false;
        return true;
    }

    private int logLines = 0, lastLogSum = -2;
    private boolean lastLogStill = false;
    void log(String s) {
        if (logLines > 6000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }
}
