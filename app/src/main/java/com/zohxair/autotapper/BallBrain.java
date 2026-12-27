package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Drives Ballracer. The dot on the little map shows where the ball is ({@link BallEyes}). From that and from the stick commands it has sent itself the
 * bot works out the ball's speed, how late a command takes effect and how strong the push is; it runs the ball ahead to the moment when the next
 * command will act and lets the planner in {@link BallTrack} choose the direction.
 * Nothing from Android in here, so whole races can be simulated on a computer.
 */
final class BallBrain {
    final BallEyes eyes = new BallEyes(); int w, h;
    static final int LOOK = 0, READY = 1, RACE = 2, OVER = 3; int phase = LOOK; String state = "looking for the little map…"; final StringBuilder log = new StringBuilder();
    private double t0; void note(double t, String s) { if (log.length() > 150000) log.replace(30000, 90000, "\n[...]\n"); log.append(String.format(Locale.US, "%.3f %s\n", t - t0, s)); }

    // ---------- kept from race to race ----------
    double lag0 = 0.080; boolean known; int table = 0;                          // delay of the stick; which plan: 0 bounces off the rails at any speed, 1 only gently

    // ---------- the finger ----------
    static final int NONE = 0, PRESS = 1, MOVE = 2, LIFT = 3; int act; double fingerX, fingerY; private double ux, uy, lastMove = -9, pressT; private boolean down;
    private static final int CN = 8192; private final double[] cT = new double[CN], cX = new double[CN], cY = new double[CN]; private int nC;
    private int cmdAt(double t) { for (int i = nC - 1; i >= 0 && i > nC - CN; i--) if (cT[i % CN] <= t) return i; return -1; }
    private double after(int i) { return i + 1 < nC ? cT[(i + 1) % CN] : 1e18; }

    // ---------- where is the ball? ----------
    /** One explanation of what is seen: how late the stick acts and how hard it pushes, with the ball that follows from it. */
    static final class Guess { double lag, gain, t, bad, ex, ey; final BallTrack.Ball b = new BallTrack.Ball(); final double[][] P = new double[4][4]; }
    private Guess[] all; Guess best; private final double[] ph = new double[4], hh = new double[4]; static double SEE = 0.09, JIT = 0.007, DRIFT = 40, SEEV = 0.35;
    private void run(Guess g, double to) {
        double t = g.t; int i = cmdAt(t - g.lag + 1e-7);
        while (t < to - 1e-7) {
            while (after(i) + g.lag <= t + 1e-7) i++; double dt = Math.min(1 / 200.0, to - t), nx = after(i) + g.lag - t; if (nx < dt) dt = nx; double x = i < 0 ? 0 : cX[i % CN], y = i < 0 ? 0 : cY[i % CN]; double q = BallTrack.C * dt, eh = 1 - q + q * q / 2, gh = (1 - eh) / BallTrack.C;
            BallTrack.Ball b = g.b; b.hit = 0; b.hits = 0; b.fell = false; b.step(x, y, dt, eh, gh, BallTrack.A * g.gain, 1e9); double[][] P = g.P;
            for (int c = 0; c < 4; c++) { P[0][c] += gh * P[2][c]; P[1][c] += gh * P[3][c]; P[2][c] *= eh; P[3][c] *= eh; } for (int c = 0; c < 4; c++) { P[c][0] += gh * P[c][2]; P[c][1] += gh * P[c][3]; P[c][2] *= eh; P[c][3] *= eh; } P[2][2] += DRIFT * dt; P[3][3] += DRIFT * dt;
            if (b.hits > 0) { double s = 4 + SEEV * b.hit; P[2][2] += s * s; P[3][3] += s * s; P[0][0] += 0.2; P[1][1] += 0.2; } t += dt;
        } g.t = to;
    }
    private void see(Guess g, double t, double x, double y) {
        run(g, t); BallTrack.Ball b = g.b; double v = Math.hypot(b.vx, b.vy), c = v > 3 ? b.vx / v : 1, s = v > 3 ? b.vy / v : 0; g.ex = (x - b.x) * c + (y - b.y) * s; g.ey = -(x - b.x) * s + (y - b.y) * c;
        one(g, c, s, g.ex, SEE * SEE + v * v * JIT * JIT); one(g, -s, c, -(x - b.x) * s + (y - b.y) * c, SEE * SEE); int k = BallTrack.near(b.x, b.y, b.k); if (b.k > BallTrack.NC * 3 / 4 && k < BallTrack.NC / 4) b.lap++; else if (b.k < BallTrack.NC / 4 && k > BallTrack.NC * 3 / 4) b.lap--; b.k = k;
    }
    private void one(Guess g, double a, double b, double e, double r) {
        double[][] P = g.P; for (int i = 0; i < 4; i++) ph[i] = P[i][0] * a + P[i][1] * b; double S = a * ph[0] + b * ph[1] + r, n = e * e / S; g.bad = 0.994 * g.bad + Math.min(25, n) + 0.5 * Math.log(S);
        if (n > 40) { double q = e * e; P[0][0] += q * 0.3; P[1][1] += q * 0.3; P[2][2] += 400; P[3][3] += 400; for (int i = 0; i < 4; i++) ph[i] = P[i][0] * a + P[i][1] * b; S = a * ph[0] + b * ph[1] + r; }
        BallTrack.Ball z = g.b; z.x += ph[0] / S * e; z.y += ph[1] / S * e; z.vx += ph[2] / S * e; z.vy += ph[3] / S * e; for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) P[i][j] -= ph[i] * ph[j] / S;
    }
    private void place(double t, double x, double y, double sv, boolean fresh) {
        if (all == null || fresh) {
            double[] gains = {0.92, 1, 1.08}; int nl = 15; all = new Guess[nl * gains.length]; int k = 0; for (double q : gains) for (int i = 0; i < nl; i++) { Guess g = all[k++] = new Guess(); g.lag = 0.03 + 0.01 * i; g.gain = q; double d = (g.lag - lag0) / (known ? 0.012 : 0.03); g.bad = d * d + (q == 1 ? 0 : 2); }
        }
        int k = BallTrack.near(x, y, -1); double s = BallTrack.along(x, y, k); int lap = place > 1e8 ? -1 : (int) Math.rint((place - s) / BallTrack.LEN); if (lap < -1) lap = -1;
        for (Guess g : all) { g.t = t; g.b.x = x; g.b.y = y; g.b.vx = g.b.vy = 0; g.b.k = k; g.b.lap = lap; for (double[] r : g.P) java.util.Arrays.fill(r, 0); g.P[0][0] = g.P[1][1] = 0.02; g.P[2][2] = g.P[3][3] = sv * sv; } choose();
    }
    private void choose() { Guess b = all[0]; for (Guess g : all) if (g.bad < b.bad) b = g; if (best == null || b.bad < best.bad - 1.5) best = b; }

    /** Only for trying out shortcuts in a practice race. */
    boolean testing, back; BallTest test;
    /** The ball is in this lap (the test drives back over the line). */
    void lapIs(int lap) { for (Guess g : all) g.b.lap = lap; place = best.b.place(); lineT = -1; }
    /** The ball came down on another part of the road. */
    void onRoad(int k) { int lap = best.b.lap; for (Guess g : all) { g.b.k = k; g.b.lap = lap; } place = best.b.place(); }

    // ---------- the race ----------
    private final BallTrack.Planner planner = new BallTrack.Planner(); private final BallTrack.Ball ahead = new BallTrack.Ball();
    double place = 1e9, startT = -1, lineT = -1, endT = -1, lit = 205; double lastX, lastY; private double readyT, seenT, darkT = -1, mapT, lastNote, hitT = -9, hitV, tellT; private boolean started, refit; int falls, hits, lost; private int miss; int moves; double planLeft; private BallTrack.Ball was = new BallTrack.Ball(); boolean odd;
    int lap() { return best == null || best.b.lap < 0 ? 1 : 2; } double speed() { return best == null ? 0 : Math.hypot(best.b.vx, best.b.vy); }
    double lapOne() { return lineT > 0 && startT > 0 ? lineT - startT : -1; } double lapTwo() { return endT > 0 && lineT > 0 ? endT - lineT : -1; }

    void reset(double now) { phase = LOOK; state = "looking for the little map…"; log.setLength(0); t0 = now; eyes.mapOk = false; act = NONE; down = false; nC = 0; all = null; best = null; place = 1e9; startT = lineT = endT = darkT = -1; started = refit = false; test = null; falls = hits = lost = miss = moves = 0; hitT = lastMove = overT = -9; mapT = 0; knob = false; readyT = -1; frN = 0; odd = false; lastNote = 0; }
    private boolean knob; private double knobT;

    /** A new picture taken at t, handled at now. Afterwards act says what the finger has to do. */
    void onFrame(double t, double now) {
        eyes.w = w; eyes.h = h; act = NONE; if (phase == OVER) return;
        if (!BallTrack.ready) { state = "loading the track…"; return; }
        if (!eyes.mapOk) { if (t < mapT + 0.12) return; mapT = t; if (!eyes.findMap()) { state = eyes.why; return; } note(t, eyes.text()); knobT = t; }
        if (!knob) {
            if (eyes.findKnob()) { knob = true; note(t, String.format(Locale.US, "joystick at %.1f / %.1f of %d x %d, contrast %.0f", eyes.knobX, eyes.knobY, w, h, eyes.knobSure)); }
            else if (t - knobT > 1.2) { eyes.knobX = 0.5 * w; eyes.knobY = h - 133.5 * 3 * eyes.sc; knob = true; note(t, String.format(Locale.US, "joystick not seen, uses %.0f / %.0f", eyes.knobX, eyes.knobY)); } else { state = "looking for the joystick…"; return; }
        }
        double gx = 130, gy = 120, reach = 150; if (phase == RACE && best != null && started && darkT < 0 && miss < 6) { ahead.set(best.b); Guess g = best; tmp.lag = g.lag; tmp.gain = g.gain; tmp.t = g.t; tmp.b.set(g.b); run(tmp, t); gx = tmp.b.x; gy = tmp.b.y; reach = 7 + 5 * miss; }
        double light = eyes.light(phase == RACE ? gx : -99, gy); boolean dark = light < 0.55 * lit; double dim = Math.max(0.12, Math.min(1.1, light / 205));
        if (phase == LOOK) {
            if (!eyes.findDot(130, 120, 150, dim)) { state = "looking for the dot…"; return; } double s = BallTrack.along(eyes.dotX, eyes.dotY, BallTrack.near(eyes.dotX, eyes.dotY, -1)); phase = READY; readyT = t; state = "ready"; note(t, String.format(Locale.US, "dot at %.2f / %.2f, %.1f after the line, light %.0f%s", eyes.dotX, eyes.dotY, s, light, dark ? " (start screen)" : "")); return;
        }
        if (phase == READY) {
            if (t - readyT < (dark ? 0.25 : 0.05)) return; if (!eyes.findDot(130, 120, 150, dim)) { if (t - readyT > 1) phase = LOOK; return; }
            place = 1e9; place(t, eyes.dotX, eyes.dotY, dark ? 0.5 : 20, true); lastX = eyes.dotX; lastY = eyes.dotY; started = !dark; phase = RACE; pressT = now; startT = now + lag0 * 0.6; seenT = t; ahead.set(best.b); planner.plan(ahead, table, best.gain, 0, 0); push(planner.ux, planner.uy, PRESS); note(t, String.format(Locale.US, "go: stick %+.2f %+.2f, plan says %.2f s to the finish, plan %d, delay of the stick %.0f ms%s", ux, uy, planner.best, table, lag0 * 1000, known ? " (known)" : " (guess)")); state = "go"; return;
        }
        // racing
        if (!started) {
            if (dark) { if (now - pressT > 1.3) { note(t, "the touch didn't start the race, once more"); act = LIFT; down = false; nC = 0; phase = READY; readyT = t + 0.1; } return; }
            started = true; note(t, String.format(Locale.US, "race on, %.0f ms after the touch", (t - pressT) * 1000)); refit = true;
        }
        if (dark) {
            if (testing && darkT > 0 && t - darkT > 2.5) { finish(t, "dark for long, the game has ended the race"); return; }
            if (darkT < 0) { darkT = t; back = false; if (place > -5 && place > BallTrack.LEN - 30) { finish(t, "the picture went dark behind the line"); return; } falls++; odd = true; BallTrack.Ball b = best.b; double d = b.off();
                note(t, String.format(Locale.US, "FELL: last seen %.1f from the line, offset %+.1f, speed %.0f%s", BallTrack.along(lastX, lastY, BallTrack.near(lastX, lastY, -1)), BallTrack.off(lastX, lastY, BallTrack.near(lastX, lastY, -1)), speed(), t - hitT < 1.2 ? String.format(Locale.US, ", %.2f s after hitting the rail with %.0f", t - hitT, hitV) : ""));
                if (t - overT < 1.2 && table == 0) { table = 1; note(t, String.format(Locale.US, "a rail didn't hold at %.0f: only gentle bounces from now on", overV)); } }
            return;
        }
        if (refit) { refit = false; double a = eyes.sc, b = eyes.ox, c = eyes.oy; if (eyes.fit(lastX, lastY)) note(t, "bright " + eyes.text()); else { eyes.sc = a; eyes.ox = b; eyes.oy = c; } }
        lit += 0.02 * (Math.max(150, light) - lit);
        if (darkT > 0) {
            if (!eyes.findDot(130, 120, 150, 1)) return; note(t, String.format(Locale.US, "back on the road %.1f from the line, offset %+.1f, after %.2f s", BallTrack.along(eyes.dotX, eyes.dotY, BallTrack.near(eyes.dotX, eyes.dotY, -1)), BallTrack.off(eyes.dotX, eyes.dotY, BallTrack.near(eyes.dotX, eyes.dotY, -1)), t - darkT)); darkT = -1; place(t, eyes.dotX, eyes.dotY, 15, false); miss = 0; back = true; lastX = eyes.dotX; lastY = eyes.dotY;
        } else if (!eyes.findDot(gx, gy, reach, dim)) { miss++; lost++; if (miss > 60 && place > BallTrack.LEN - 60) { finish(t, "the map is gone"); return; } if (miss > 300) { finish(t, "the map is gone"); return; } if (best.b.lap > 0) { finish(t, "over the line"); return; } think(t, now); return; }
        double x = eyes.dotX, y = eyes.dotY; miss = 0; seenT = t; was.set(best.b); int lapWas = best.b.lap; double before = best.t, placeWas = best.b.place();
        for (Guess g : all) see(g, t, x, y); choose(); lastX = x; lastY = y; BallTrack.Ball b = best.b; if (known || t - pressT > 2) lag0 = best.lag; place = b.place();
        { int q = BallTrack.near(x, y, b.k); double o = BallTrack.off(x, y, q); if (o < -12.6 && BallTrack.rail[q] > 0 && BallTrack.rail[(q + 8) % BallTrack.NC] > 0 && BallTrack.rail[(q + BallTrack.NC - 8) % BallTrack.NC] > 0 && t - overT > 1) { overT = t; overV = Math.max(t - hitT < 0.3 ? hitV : 0, Math.abs(-was.vx * BallTrack.ty[q] + was.vy * BallTrack.tx[q])); note(t, String.format(Locale.US, "beyond the rail, %.1f from the line, speed across %.0f", place, overV)); } }
        // hits: the speed across turns round next to a rail
        double vn = -b.vx * BallTrack.ty[b.k] + b.vy * BallTrack.tx[b.k], vw = -was.vx * BallTrack.ty[was.k] + was.vy * BallTrack.tx[was.k]; if (vw < -8 && vn > -3 && BallTrack.off(x, y, b.k) < -8 && BallTrack.rail[b.k] > 0 && t - hitT > 0.15) { hits++; hitT = t; hitV = -vw; tellT = t + 0.10; hitA = was.vx * BallTrack.tx[was.k] + was.vy * BallTrack.ty[was.k]; }
        if (tellT > 0 && t > tellT) { tellT = 0; note(t, String.format(Locale.US, "bounce %.0f from the line: across %.0f, now %+.0f; along %.0f, now %.0f", place < 0 ? place + BallTrack.LEN : place, -hitV, vn, hitA, b.vx * BallTrack.tx[b.k] + b.vy * BallTrack.ty[b.k])); }
        if (lapWas < 0 && b.lap >= 0) { lineT = cross(before, t, placeWas, place, 0); note(t, String.format(Locale.US, "LAP ONE %.2f s", lapOne())); }
        if (b.lap > 0) { if (lineT < 0) lineT = t; endT = cross(before, t, placeWas, place, BallTrack.LEN); finish(t, "over the line"); return; }
        if (t - lastNote > 0.24) { lastNote = t; note(t, String.format(Locale.US, "%6.1f off %+5.1f speed %3.0f (%+.0f %+.0f) stick %+.2f %+.2f left %.2f delay %.0f push x%.2f miss %+.2f %+.2f", place, b.off(), speed(), b.vx, b.vy, ux, uy, planLeft, best.lag * 1000, best.gain, best.ex, best.ey)); }
        think(t, now);
    }
    private double hitA, overT = -9, overV; private final Guess tmp = new Guess();
    private static double cross(double a, double b, double p, double q, double at) { double f = q - p > 0.01 ? (at - p) / (q - p) : 1; return a + (b - a) * Math.max(0, Math.min(1, f)); }
    private void finish(double t, String why) { phase = OVER; act = LIFT; state = "over"; note(t, String.format(Locale.US, "RACE OVER: %s. Lap one about %.2f s, lap two about %.2f s; %d falls, %d bounces, %d moves of the finger, dot lost %d times, plan %d, the stick acts after %.0f ms, push x%.2f", why, lapOne(), lapTwo(), falls, hits, moves, lost, table, lag0 * 1000, best == null ? 1 : best.gain)); }

    /** Chooses the direction for the moment when a new command will act. */
    private void think(double t, double now) {
        Guess g = tmp; g.lag = best.lag; g.gain = best.gain; g.t = best.t; g.b.set(best.b); for (double[] r : g.P) java.util.Arrays.fill(r, 0); run(g, Math.max(best.t, now + best.lag + 0.004)); if (testing) { if (test == null) test = new BallTest(t); if (test.steer(this, g.b, t)) { double turn = Math.abs(Math.atan2(ux * test.uy - uy * test.ux, ux * test.ux + uy * test.uy)); if (now - lastMove < 0.0125 || turn < 0.03 && down) return; push(test.ux, test.uy, down ? MOVE : PRESS); return; } } if (g.b.lap > 0) return;
        double o = Math.abs(g.b.off()); if (o > 12.4) return; if (o > BallTrack.EDGE - 0.05 && BallTrack.rail[g.b.k] <= 0) { double f = (BallTrack.EDGE - 0.05) / o, cx = BallTrack.cx[g.b.k], cy = BallTrack.cy[g.b.k]; g.b.x = cx + (g.b.x - cx) * f; g.b.y = cy + (g.b.y - cy) * f; }      // a little too far out: plans as if it were just inside
        planner.plan(g.b, table, best.gain, ux, uy); planLeft = planner.best; if (planner.best > 900) return; double turn = Math.abs(Math.atan2(ux * planner.uy - uy * planner.ux, ux * planner.ux + uy * planner.uy));
        if (now - lastMove < (turn > 0.5 ? 0.0095 : 0.0125) || turn < 0.03 && down) return; push(planner.ux, planner.uy, down ? MOVE : PRESS);
    }
    private void push(double x, double y, int what) { ux = x; uy = y; double r = 1.10 * BallEyes.FULL * eyes.sc; fingerX = eyes.knobX + r * x; fingerY = eyes.knobY + r * y; act = what; }
    /** The finger has done it at time now. */
    void sent(double now) { if (act == LIFT) { down = false; return; } if (act == NONE) return; down = true; moves++; lastMove = now; cT[nC % CN] = now; cX[nC % CN] = ux; cY[nC % CN] = uy; nC++; }
    /** The system has lifted the finger: put it down again. */
    void lifted(double now) { if (!down) return; down = false; cT[nC % CN] = now; cX[nC % CN] = 0; cY[nC % CN] = 0; nC++; note(now, "the system lifted the finger"); }

    // ---------- for the debug zip ----------
    private static final int FR = 9000, FF = 14; private final float[][] fr = new float[FR][]; private int frN;
    void seen(double t, double now) {
        if (phase != RACE && phase != OVER || best == null) return; float[] f = fr[frN % FR]; if (f == null) f = fr[frN % FR] = new float[FF]; frN++; f[0] = (float) (t - t0); f[1] = (float) eyes.dotX; f[2] = (float) eyes.dotY; f[3] = (float) eyes.dotErr; f[4] = darkT > 0 ? 1 : miss > 0 ? 2 : 0; f[5] = (float) place; f[6] = (float) best.b.off(); f[7] = (float) best.b.vx; f[8] = (float) best.b.vy; f[9] = (float) ux; f[10] = (float) uy; f[11] = (float) best.lag; f[12] = (float) (now - t); f[13] = (float) planLeft;
    }
    String record() {
        StringBuilder b = new StringBuilder("stick: sent at, x, y\n"); for (int i = Math.max(0, nC - 5000); i < nC; i++) b.append(String.format(Locale.US, "%.4f,%.3f,%.3f\n", cT[i % CN] - t0, cX[i % CN], cY[i % CN]));
        b.append("picture, dot x, dot y, fit, dark, place, offset, vx, vy, stick x, stick y, delay, age, left\n"); for (int i = Math.max(0, frN - FR + 1); i < frN; i++) { float[] f = fr[i % FR]; b.append(String.format(Locale.US, "%.4f,%.3f,%.3f,%.0f,%.0f,%.1f,%.2f,%.1f,%.1f,%.2f,%.2f,%.3f,%.4f,%.2f\n", f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], f[12], f[13])); } return b.toString();
    }
}
