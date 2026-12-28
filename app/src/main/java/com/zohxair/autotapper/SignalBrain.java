package com.zohxair.autotapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Plays SIGNAL DROP. The ball rolls left or right, every tap turns it round, and pairs of ledges scroll up past it: it has to be in the gap each time.
 *
 * Measured from a recording: the ball moves sideways 0.78 pixels for every pixel the ledges move up, whatever the speed is, so the way it goes can be
 * planned on a map that scrolls: "place" is the scrolled distance, and the ball draws a zigzag with a fixed slope into it. Every picture gives the exact
 * place, the gaps ahead and the ball; the best zigzag through all gaps in sight is worked out backwards from the last one, and a tap is sent
 * as long before the turn as the phone needs to carry it out. That delay is measured again with every turn.
 */
final class SignalBrain {
    static final class Edge { double x, v, s; int n, odd; }
    static final class Gate { double s; float left, right; int seen, hit; boolean dot, passed; double cl = 1e9; final Edge l = new Edge(), r = new Edge(); float dotX; double vl, vr; }
    private static final class Tap { final double sent; double place; int late; Tap(double sent, double place) { this.sent = sent; this.place = place; } }

    final SignalEyes eyes; final int w, h;
    double lat = 0.045, ratio = 0.78, tMin = 0.045;                              // from sending a tap to the turn, sideways per scrolled pixel, shortest time between two taps
    double place, speed; boolean moving, playing, over; int score, gates, dots, taps; double begun, began, startPlace;
    float ballY = -1; private double x; private int dir; private double lastT, lastNow;
    final List<Gate> list = new ArrayList<>(); private final List<Tap> open = new ArrayList<>(); private double lastTurn = -1e9;
    boolean send; final double[] at = new double[6]; int nAt;                    // the answer: from now on tap at these times (instead of those that were asked for before)
    static final double PRESS = 0.016, HANDS_OFF = 0.018;                        // a finger stays down so long; taps that are this near are not changed any more
    private int seenWhat; private final List<Tap> wish = new ArrayList<>(); private double lostSince, startTap; private Gate before; private double worst = 1e9; double margin;
    boolean keep;                                                                // something to look at: the pictures around this moment are worth keeping
    final StringBuilder log = new StringBuilder(); private final String[] ring = new String[420]; private int ringN = 0;

    SignalBrain(SignalEyes e) { eyes = e; w = e.w; h = e.h; }

    void begin(double t) {
        eyes.reset(); list.clear(); open.clear(); wish.clear(); waitTap = null; seenWhat = 0; hungAt = jumpAt = 0; off = 0; place = 0; speed = 0; moving = playing = over = false; score = gates = dots = taps = 0; begun = t; ballY = -1; dir = 0; lastT = 0; hn = xn = 0; frame = 0; regular = 0; lastTurn = -1e9; lostSince = 0; jumps = 0; fitN = 0; tNew = t; before = null; shift = 180 * Math.max(0.9, eyes.scale); startTap = t; worst = 1e9; log.setLength(0); ringN = 0; latN = 0;
    }
    private void say(double t, String f, Object... a) { if (log.length() < 200_000) log.append(String.format(Locale.US, "%.3f ", t - begun)).append(String.format(Locale.US, f, a)).append('\n'); }

    // ---------- history: place over time, and the ball's line since its last turn ----------
    private static final int HN = 48; private final double[] ht = new double[HN], hs = new double[HN]; private int hn = 0;
    private double ft0, fs0;                                                     // straight line through the last places: place(t) = fs0 + speed * (t - ft0)
    private int jumps = 0; private double jumpAt, jump, usual = 0.0167, tNew; private boolean hang;
    /** Times of pictures are a few ms off, and now and then the phone hangs: the line follows slowly, but jumps after two pictures that say the same. */
    double frame = 0; private int regular = 0;                                   // the ball can only turn at a place that is shown in a picture: these are so far apart
    private void frames(double inc) {
        if (inc < 1.2) return; if (frame == 0) { frame = inc; return; } double m = inc / frame; int z = (int) Math.round(m);
        if (m < 0.72) { if (--regular < -6) { frame = inc; regular = 0; } return; } if (z >= 1 && z <= 6 && Math.abs(inc - z * frame) < Math.max(0.6, 0.16 * frame)) { frame += (z == 1 ? 0.08 : 0.03) * (inc / z - frame); if (regular < 40) regular++; } else if (regular > -6) regular -= 3;
    }
    private boolean locked() { return regular > 14 && latN >= 8 && lock; }
    boolean lock = true;
    private void fit(double t) {
        if (hn > 0 && playing) frames(place - hs[hn - 1]);
        if (hn == HN) { System.arraycopy(ht, 1, ht, 0, HN - 1); System.arraycopy(hs, 1, hs, 0, HN - 1); hn--; } ht[hn] = t; hs[hn++] = place;
        if (hn < 14 || !playing) {
            int a = hn - 1; while (a > 0 && t - ht[a - 1] < 0.36) a--; int n = hn - a; if (n < 3 || t - ht[a] < 0.03) { ft0 = t; fs0 = place; if (n >= 2 && t > ht[a]) speed = (place - hs[a]) / (t - ht[a]); return; }
            double mt = 0, ms = 0; for (int i = a; i < hn; i++) { mt += ht[i]; ms += hs[i]; } mt /= n; ms /= n; double tt = 0, ts = 0; for (int i = a; i < hn; i++) { tt += (ht[i] - mt) * (ht[i] - mt); ts += (ht[i] - mt) * (hs[i] - ms); }
            speed = ts / tt; fs0 = ms + speed * (t - mt); ft0 = t; jumps = 0; return;
        }
        double dt = t - ft0, want = placeAt(t), err = place - want, lim = Math.max(5, speed * 0.013); fitN++;
        if (Math.abs(err) > lim) { if (hang || jumps > 0 && jump * err > 0) { say(t, "jump of %.0f px", err); fs0 = place; ft0 = t; jumps = 0; fitN = 0; hang = true; hungAt = t; if (t - jumpAt < 0.25) { hn = 0; say(t, "measuring the speed again"); } jumpAt = t; } else { jumps = 1; jump = err; } return; }
        jumps = 0; double q = Math.min(0.3, 9 * dt), v = q * q / (2 - q); q = Math.max(q, 1.0 / (fitN + 1)); fs0 = want + q * err; ft0 = t; if (fitN > 6) speed += v * err / Math.max(0.006, dt);
    }
    private int fitN = 0;
    double placeAt(double t) { return fs0 + speed * (t - ft0); }
    double timeAt(double s) { return speed > 1 ? ft0 + (s - fs0) / speed : 1e18; }

    private static final int XN = 14; private final double[] xs = new double[XN], xx = new double[XN]; private int xn = 0; private double turnPlace = -1e9;
    private double lineX(double s) { double m = 0, c = 0; for (int i = 0; i < xn; i++) { double g = xs[i] - turnPlace < 22 * eyes.scale ? 0.15 : 1; m += g * (xx[i] - dir * ratio * (xs[i] - s)); c += g; } return m / c; }

    // ---------- one picture ----------
    void step(double t, double now) {
        send = false; nAt = 0; if (over) return; if (lastT != 0 && t <= lastT) return; double dt = lastT == 0 ? 0 : t - lastT; lastT = t; hang = false; if (dt > 0.003 && dt < 0.1) usual += 0.05 * (dt - usual); lastNow = now; SignalEyes e = eyes;
        if (e.walls && (seenWhat & 1) == 0) { seenWhat |= 1; say(t, "field found: walls %.1f %.1f, size %.3f", e.wallL, e.wallR, e.scale); } if (e.ball && (seenWhat & 2) == 0) { seenWhat |= 2; keep = true; say(t, "ball found: %.1f %.1f r %.1f, rolls %s, %d ledges in sight", e.bx, e.by, e.br, e.dir > 0 ? "right" : "left", e.n); }
        if (!e.walls || !e.ball) {
            if (lostSince == 0) lostSince = t; if (playing) { place = placeAt(t); if (t - lostSince > 0.9) end(t, "ball gone"); } note(t, "no ball"); return;
        }
        lostSince = 0; if (ballY < 0) { ballY = e.by; x = e.bx; dir = e.dir; } else if (Math.abs(e.by - ballY) < 6) ballY += 0.03f * (e.by - ballY); else if (!playing) ballY = e.by;
        // how far everything has scrolled since the last picture
        double guess = playing && speed > 0 ? placeAt(t) : place; double[] d = new double[SignalEyes.MAX]; int nd = 0;
        for (int i = 0; i < e.n; i++) { double y = (e.top[i] + e.bot[i]) / 2 - ballY; Gate g = near(guess + y, 95 * e.scale); if (g != null) d[nd++] = g.s - y; }
        if (nd > 0) { java.util.Arrays.sort(d, 0, nd); double p = (d[nd / 2] + d[(nd - 1) / 2]) / 2; if (p > place - 3) place = Math.max(place, p); } else if (playing) place = Math.max(place, guess);
        for (int i = 0; i < e.n; i++) {
            double y = (e.top[i] + e.bot[i]) / 2 - ballY, s = place + y; Gate g = near(s, 40 * e.scale); if (g == null) { if (y < 20 * e.scale) continue; g = new Gate(); g.s = s; int k = list.size(); while (k > 0 && list.get(k - 1).s > s) k--; list.add(k, g); }
            if (y < 26 * e.scale) continue;                                      // next to the ball its edge may be hidden
            g.seen++; double q = Math.max(0.04, 1.0 / g.seen); g.s += q * (s - g.s); edges(g, e.left[i], e.right[i]);
        }
        for (int i = 0; i < e.nd; i++) { double s = place + e.dotY[i] - ballY; Gate g = near(s, 14 * e.scale); if (g != null) { g.dot = true; g.dotX = e.dotX[i]; } }
        double inc = hn > 0 ? place - hs[hn - 1] : 1; if (playing && inc < 0.2 * Math.max(1.5, frame)) { if (stand(t)) return; note(t, "same"); return; }
        hang = playing && t - tNew > 0.045 && t - tNew > 2.6 * usual; if (hang) { hungAt = t; say(t, "nothing new for %.0f ms", (t - tNew) * 1000); } tNew = t;
        fit(t);
        double run = hn > 6 ? hs[hn - 1] - hs[Math.max(0, hn - 12)] : 0, rt = hn > 6 ? ht[hn - 1] - ht[Math.max(0, hn - 12)] : 1; boolean m = run > 6 && run / rt > 40; if (m && !moving) { moving = true; if (!playing) { int c = Math.min(hn, 5); while (c > 2 && hs[hn - c + 1] - hs[hn - c] < 1) c--; System.arraycopy(ht, hn - c, ht, 0, c); System.arraycopy(hs, hn - c, hs, 0, c); hn = c; speed = c > 1 ? (hs[c - 1] - hs[0]) / (ht[c - 1] - ht[0]) : 270 * e.scale; ft0 = t; fs0 = place; playing = true; keep = true; began = t; startPlace = place; say(t, "rolling: speed %.0f, walls %.1f %.1f, size %.3f, ball %.1f %.1f r %.1f", speed, e.wallL, e.wallR, e.scale, e.bx, e.by, e.br); } }
        due(now); ball(t, now, e);
        for (Gate g : list) if (!g.passed) pass(t, g, e);
        while (list.size() > 0 && list.get(0).s < place - 330 * e.scale) list.remove(0);
        if (!playing) { if (t - startTap > 1.3 && t - begun > 1.3) { startTap = t; send = true; nAt = 1; at[0] = now; say(t, "nothing moves: tap to start"); } note(t, "waiting"); return; }
        plan(t, now); note(t, null);
    }

    private boolean stand(double t) { if (t - tNew > 0.75) { end(t, "stands still"); return true; } return false; }

    private Gate near(double s, double tol) { Gate b = null; double bd = tol; for (Gate g : list) { double d = Math.abs(g.s - s); if (d < bd) { bd = d; b = g; } } return b; }

    /** Edges of the gap, smoothed; and how they wander if the ledges slide sideways. A side where no ledge is seen again and again is open up to the wall. */
    private void edges(Gate g, float l, float r) {
        edge(g.l, l); edge(g.r, r); g.left = g.l.n > 0 ? (float) g.l.x : eyes.wallL; g.right = g.r.n > 0 ? (float) g.r.x : eyes.wallR; g.vl = slide(g.l); g.vr = slide(g.r);
        if (g.l.n > 0 && g.r.n == 0 && g.seen < 4) g.right = Math.min(eyes.wallR, g.left + (before != null ? before.right - before.left : 200 * eyes.scale)); if (g.r.n > 0 && g.l.n == 0 && g.seen < 4) g.left = Math.max(eyes.wallL, g.right - (before != null ? before.right - before.left : 200 * eyes.scale));
    }
    private void edge(Edge e, float m) {
        if (Float.isNaN(m)) return; double ds = place - e.s, p = e.x + e.v * ds, err = m - p; if (e.n > 0 && Math.abs(err) > 7 * eyes.scale) { if (++e.odd < 3) return; e.n = 0; }
        e.odd = 0; if (e.n++ == 0) { e.x = m; e.v = 0; e.s = place; return; } double q = Math.max(0.3, 1.0 / e.n); e.x = p + q * err; e.s = place; if (e.n > 3 && ds > 1) e.v += 0.07 * err / ds;
    }
    private static double slide(Edge e) { return e.n > 8 && Math.abs(e.v) > 0.05 ? e.v : 0; }

    // ---------- the ball: where it is, which way it rolls, and which taps have turned it ----------
    private double latN = 0, lastPlace; private int off;
    private void ball(double t, double now, SignalEyes e) {
        if (dir == 0) dir = e.dir; for (Tap p : open) p.place = placeAt(p.sent + lat);
        if (hang && xn > 0) {
            int due = 0; for (Tap p : open) if (p.sent + lat < t + 0.004) due++;
            if (due > 0 && (due % 2 == 0) == (e.dir == dir)) { say(t, "%d turns during the hang", due); for (int j = 0; j < due; j++) open.remove(0); xn = 0; waitTap = null; off = 0; turnPlace = lastTurn = place; dir = e.dir; xs[xn] = place; xx[xn++] = e.bx; x = e.bx; lastPlace = place; return; }
        }
        // how many of the open taps have been carried out? The way rolled and the direction have to fit (after a hang it can be two at once)
        if (xn > 0) {
            double s = lastPlace, x0 = lineX(s), xq = x0, err = 1e9; int dq = dir, done = -1;
            for (int j = 0; ; j++) {
                if (dq == e.dir) { double er = Math.abs(xq + dq * ratio * (place - s) - e.bx) + 3 * j * e.scale; if (er < err) { err = er; done = j; } }
                if (j == open.size()) break; double q = Math.max(s, Math.min(place, open.get(j).place)); xq += dq * ratio * (q - s); s = q; dq = -dq;
            }
            if (done != 0) {
                double old = x0 + dir * ratio * (place - lastPlace); waitTap = null;
                if (done < 0) { say(t, "turned without a tap of mine"); turnPlace = place - Math.max(0, (old - e.bx) * dir) / (2 * ratio); }
                else { Tap p = null; for (int j = 0; j < done; j++) p = open.remove(0); if (done == 1) { waitTap = p; waitDir = dir; waitOld = old; waitPlace = place; turnPlace = Math.max(lastPlace, place - Math.max(0, (old - e.bx) * dir) / (2 * ratio)); } else { say(t, "%d turns at once", done); turnPlace = p.place; } }
                lastTurn = Math.min(place, turnPlace); dir = e.dir; xn = 0; off = 0;
            } else if (Math.abs(x0 + dir * ratio * (place - lastPlace) - e.bx) > 7 * e.scale) { if (++off > 2) { keep = true; say(t, "ball is %.0f px off its line", e.bx - x0 - dir * ratio * (place - lastPlace)); xn = 0; off = 0; waitTap = null; } } else off = 0;
        } else dir = e.dir;
        if (off == 0 || xn == 0) { if (xn == XN) { System.arraycopy(xs, 1, xs, 0, XN - 1); System.arraycopy(xx, 1, xx, 0, XN - 1); xn--; } xs[xn] = place; xx[xn++] = e.bx; } x = lineX(place); lastPlace = place;
        if (waitTap != null && place - turnPlace > 34 * e.scale) {
            // now the new line is known well: exact turn, and so the delay of that tap
            double back = x - dir * ratio * (place - waitPlace), sTurn = waitPlace - Math.max(-30, (waitOld - back) * waitDir) / (2 * ratio); double L = timeAt(sTurn) - waitTap.sent; turnPlace = sTurn; lastTurn = Math.min(place, sTurn);
            if (L > -0.03 && L < 0.15 && !hung(t)) { latN++; double q = Math.max(0.08, 1.0 / (latN + 2)); lat += q * Math.max(-0.02, Math.min(0.02, L - lat)); }
            say(t, "tap took %.1f ms, off by %.1f px (delay now %.1f)", L * 1000, sTurn - placeAt(waitTap.sent + lat), lat * 1000); waitTap = null;
        }
        // a tap that should have turned the ball long ago is lost (after a hang of the phone it still may come)
        if (open.size() > 0) { Tap p = open.get(0); if (hang) p.late = 0; else if (t > p.sent + lat + 0.02) p.late++;
            if (p.late > 4 && t > p.sent + lat + 0.07) { open.remove(0); say(t, "tap of %.3f LOST", p.sent - begun); keep = true; double g = p.sent - prevSent(p); if (g < 0.13 && g > 0 && !hung(t)) { tMin = Math.min(0.14, Math.max(tMin, g + 0.012)); say(t, "two taps need %.0f ms", tMin * 1000); } } }
    }
    double learnt() { return latN; }
    private double hungAt; private boolean hung(double t) { return t - hungAt < 0.3; }
    private final double[] sentAt = new double[8]; private int sentN = 0;
    private double prevSent(Tap p) { double b = -1e9; for (double v : sentAt) if (v < p.sent - 1e-6 && v > b) b = v; return b; }
    private Tap waitTap; private int waitDir; private double waitOld, waitPlace;

    private void pass(double t, Gate g, SignalEyes e) {
        double half = 11.1 * e.scale, r = e.br; double d = g.s - place;
        if (Math.abs(d) < half + r) { double dy = Math.max(0, Math.abs(d) - half), L = g.left + g.vl * (place - g.l.s), R = g.right + g.vr * (place - g.r.s), c = Math.min(Math.hypot(Math.max(0, x - L), dy), Math.hypot(Math.max(0, R - x), dy)) - r; if (g.hit == 0) g.hit = 1; g.cl = Math.min(g.cl, c); if (g.dot && Math.hypot(x - g.dotX, d) < 26 * e.scale && g.hit == 1) { g.hit = 2; dots++; } }
        else if (d < -(half + r)) { g.passed = true; if (g.hit > 0 && g.cl < -5 * e.scale) { say(t, "ledge touched: gap %.0f..%.0f, %.0f px", g.left, g.right, g.cl); keep = true; return; } gates++; if (before != null) shift = Math.max(shift, 1.04 * Math.abs(g.left + g.right - before.left - before.right) / 2); before = g; score = gates + dots; if (g.hit > 0) worst = Math.min(worst, g.cl); say(t, "gate %d at %.0f: gap %.0f (%.0f..%.0f)%s%s, %.0f px to spare, speed %.0f", gates, g.s - startPlace, g.right - g.left, g.left, g.right, g.dot ? g.hit == 2 ? " dot" : " dot MISSED" : "", g.vl != 0 || g.vr != 0 ? String.format(Locale.US, " slides %.2f %.2f", g.vl, g.vr) : "", g.hit > 0 ? g.cl : 99, speed); }
    }

    // ---------- the plan ----------
    /** Costs and best costs, one row for every step down the map: cost[step * nb + column]; L / R = the ball rolls left / right. */
    private float[] cost, vL, vR, pL, pR, aL, aR, line; private final float[] risk = new float[1000]; private int nb; private double ds, dx, xMin, xMax, r, k, from;
    private static final float BIG = 6000f, OUT = 1e7f; float TURN = 3f; double RISK0 = 150, RISK1 = 3.6, RISK2 = 0.0045;
    double plannedTurn, sight;                                                   // how far ahead a ledge comes into the picture
    static final double[] GUESS = {-1, -0.5, 0.5, 1, 0};                         // the last one is also what the plan beyond that moment is made for
    private double shift = 180;                                                  // the furthest a gap was from the one before

    private void gate(float[] c, double s, double L0, double R0, double vl, double vr, double s1, boolean dot, double dotX, int i0, int i1, float hit) {
        double half = 11.1 * k, reach = half + r + 60 * k; int a = Math.max(i0, (int) Math.ceil((s - reach - from) / ds)), z = Math.min(i1, (int) Math.floor((s + reach - from) / ds)); int mid = (int) Math.round((s - from) / ds);
        for (int i = a; i <= z; i++) {
            double d = from + i * ds - s, dy = Math.max(0, Math.abs(d) - half), d2 = dy * dy, L = L0 + vl * (d + s - s1), R = R0 + vr * (d + s - s1), c0 = (L + R) / 2, room = Math.max(20, (R - L) / 2 - r); int o = i * nb;
            for (int b = 0; b < nb; b++) {
                double xb = xMin + b * dx, q = Math.max(0, Math.min(xb - L, R - xb)), e = (dy == 0 ? q : Math.sqrt(q * q + d2)) - r; if (e < 0) c[o + b] += hit * (float) (0.05 - e / r); else if (e < 60 * k) c[o + b] += risk[(int) (e * 4)];
                if (i == mid) { double f = Math.abs(xb - c0) / room; c[o + b] += (float) (4 * f * f); if (dot) { f = Math.abs(xb - dotX) / (16 * k); c[o + b] += (float) (f < 1 ? 6 * f * f : 6 + Math.min(34, 34 * (f - 1))); } }
            }
        }
    }
    /** Backwards from row i1 - 1 to row i0: go on, or turn (then m steps pass before the next turn). Rows from i1 to i1 + m are given. */
    private void sweep(int i0, int i1, int m) {
        final int nb = this.nb; final float[] cost = this.cost, vL = this.vL, vR = this.vR, pL = this.pL, pR = this.pR;
        for (int i = i1 - 1; i >= i0; i--) {
            int o = i * nb, o1 = o + nb, om = (i + m) * nb;
            pL[o] = cost[o] + OUT; for (int b = 1; b < nb; b++) pL[o + b] = cost[o + b] + pL[o1 + b - 1]; pR[o + nb - 1] = cost[o + nb - 1] + OUT; for (int b = 0; b < nb - 1; b++) pR[o + b] = cost[o + b] + pR[o1 + b + 1];
            for (int b = 0; b < nb; b++) {
                float c = cost[o + b], keepL = b > 0 ? c + vL[o1 + b - 1] : OUT, keepR = b < nb - 1 ? c + vR[o1 + b + 1] : OUT;
                float toL = b >= m ? TURN + pL[o + b] - pL[om + b - m] + vL[om + b - m] : OUT, toR = b + m < nb ? TURN + pR[o + b] - pR[om + b + m] + vR[om + b + m] : OUT;
                vL[o + b] = keepL < toR ? keepL : toR; vR[o + b] = keepR < toL ? keepR : toL;
            }
        }
    }
    private void last(int i0, int i1) { double mid = (nb - 1) / 2.0; for (int i = i0; i <= i1; i++) for (int b = 0; b < nb; b++) { int o = i * nb + b; float f = (float) (10 * sq((b - mid) / mid)); vL[o] = vR[o] = f; pL[o] = pR[o] = 0; } }

    /** Taps asked for before this time are as good as done. */
    void wishClear() { wish.clear(); }                                           // (test with a recording: somebody else plays)
    private void due(double time) { for (int i = 0; i < wish.size(); i++) if (wish.get(i).sent < time) { Tap p = wish.remove(i--); open.add(p); taps++; sentAt[sentN++ & 7] = p.sent; } }

    private void plan(double t, double now) {
        SignalEyes e = eyes; k = e.scale; ds = 3 * k; dx = ds * ratio; r = e.br * 0.96; xMin = e.wallL + r + 2; xMax = e.wallR - r - 2; nb = (int) ((xMax - xMin) / dx) + 1;
        // from here on a new tap can count
        due(now + HANDS_OFF);
        for (Tap p : open) p.place = placeAt(p.sent + lat);
        double place = this.place, s = place, cx = x; int cd = dir; from = Math.max(place, placeAt(now + HANDS_OFF + 0.002 + lat)); for (Tap p : open) { double q = Math.max(p.place, s); if (q > from) from = q; }
        double before = open.size() > 0 ? open.get(open.size() - 1).place : lastTurn; if (before + tMin * speed > from) from = before + tMin * speed;
        for (Tap p : open) { double q = Math.max(p.place, s); cx += cd * ratio * (q - s); s = q; cd = -cd; } cx += cd * ratio * (from - s); cx = Math.max(xMin, Math.min(xMax, cx));
        // the last ledge in sight, and where the next one will come into sight
        sight = h - 14 * k - ballY; Gate g1 = null, g0 = null; for (Gate g : list) { g0 = g1; g1 = g; } double gap = g0 != null ? Math.max(240 * k, Math.min(340 * k, g1.s - g0.s)) : 295 * k; double sEnd = g1 != null ? g1.s : place, sNext = sEnd + gap; while (sNext < place + 0.5 * sight) sNext += gap;
        double see = Math.max(from, sNext - sight); int m = Math.max(2, (int) Math.ceil(tMin * speed / ds)), iSee = Math.min(260, (int) Math.ceil((see - from) / ds)), n = Math.min(520, (int) Math.ceil((sNext + 32 * k - from) / ds)); if (iSee + m >= n) iSee = Math.max(0, n - m - 1);
        int z = (n + m + 2) * nb; if (cost == null || cost.length < z) { z += z / 3; cost = new float[z]; vL = new float[z]; vR = new float[z]; pL = new float[z]; pR = new float[z]; }
        double near = (RISK1 + speed / k * RISK2) * k; for (int i = 0; i < risk.length; i++) risk[i] = (float) (RISK0 * Math.exp(-i / 4.0 / near)); if (line == null || line.length < nb) line = new float[nb]; for (int b = 0; b < nb; b++) line[b] = risk[(int) (Math.min(999, 4 * Math.min(b * dx, (nb - 1 - b) * dx)))];
        for (int i = 0; i <= n + m; i++) { if (i <= n) System.arraycopy(line, 0, cost, i * nb, nb); else java.util.Arrays.fill(cost, i * nb, i * nb + nb, 0); }
        for (Gate g : list) if (g.s > from - 60 * k && g.seen > 0) gate(cost, g.s, g.left, g.right, g.vl, g.vr, g.l.s, g.dot, g.dotX, 0, n, BIG);
        // nobody knows yet where the next gap will be: from the moment it can be seen on, the average over some places
        double wide = g1 != null ? (g1.right - g1.left) - 1.5 * k : 200 * k, lo = e.wallL + 29 * k + wide / 2, hi = e.wallR - 29 * k - wide / 2; int q = (m + 1) * nb; if (aL == null || aL.length < q) { aL = new float[q * 2]; aR = new float[q * 2]; } java.util.Arrays.fill(aL, 0, q, 0); java.util.Arrays.fill(aR, 0, q, 0);
        int z0 = Math.max(iSee, (int) ((sNext - 95 * k - from) / ds)), keep = (n + 1 - z0) * nb; if (hold == null || hold.length < keep) hold = new float[keep * 2]; System.arraycopy(cost, z0 * nb, hold, 0, keep);
        for (double f : GUESS) {
            double c = Math.max(lo, Math.min(hi, g1 != null ? (g1.left + g1.right) / 2 + f * shift : (lo + hi) / 2 + f * 100 * k)); System.arraycopy(hold, 0, cost, z0 * nb, keep); gate(cost, sNext, c - wide / 2, c + wide / 2, 0, 0, 0, false, 0, z0, n, 600); last(n, n + m); sweep(iSee, n, m);
            int o = iSee * nb; for (int i = 0; i < q; i++) { aL[i] += vL[o + i] / GUESS.length; aR[i] += vR[o + i] / GUESS.length; }
        }
        System.arraycopy(aL, 0, vL, iSee * nb, q); System.arraycopy(aR, 0, vR, iSee * nb, q); sweep(0, iSee, m);
        // follow the plan and write down its turns; each of them at a place where the game will draw a picture
        double col = Math.max(0, Math.min(nb - 1.001, (cx - xMin) / dx)), step = locked() ? frame : 0; margin = val(cd < 0 ? vL : vR, 0, col); plannedTurn = -1; int nt = 0, d = cd, i = 0;
        while (i < n - 1 && nt < at.length) {
            double best = 1e12, sum = 0, c0 = col, bc = 0, bs = 0; int bi = -1;
            for (int j = i; j < n - 1; j++) {
                double cc = c0 + d * (j - i); if (cc < 0 || cc > nb - 1.001) break; double si = from + j * ds; boolean can = true;
                if (step > 0) { double f = (si - this.place) / step, near1 = Math.round(f) * step + this.place; can = Math.abs(near1 - si) <= ds / 2 && near1 >= from - ds / 2; if (can) si = near1; }
                if (can) { double v = sum + after(j, cc, d, m); if (v < best - 1e-4 * Math.max(1, Math.abs(best))) { best = v; bi = j; bs = si; bc = cc; } }
                if (sum > best) break; sum += val(cost, j, cc);
            }
            if (bi < 0) break; double tT = timeAt(bs) - lat; if (nt > 0 && tT > now + 0.35) break; if (nt == 0) plannedTurn = bs; at[nt++] = Math.max(tT, now + HANDS_OFF + 0.002); d = -d; col = bc + d * m; i = bi + m; if (col < 0 || col > nb - 1.001) break;
        }
        // hand it over: one gesture with all taps to come takes the place of the one before - but not while a finger is down or about to go down
        for (Tap p : open) if (now < p.sent + PRESS + 0.004) return; if (nt == 0) return;
        boolean same = wish.size() == nt || wish.size() > 0 && now + 0.25 < at[0]; for (int j = 0; j < nt && j < wish.size() && same; j++) if (Math.abs(wish.get(j).sent - at[j]) > (at[j] - now < 0.06 ? 0.0015 : 0.004)) same = false; if (same) return;
        wish.clear(); for (int j = 0; j < nt; j++) wish.add(new Tap(at[j], 0)); nAt = nt; send = true;
    }
    private float[] hold;
    private double val(float[] v, int row, double c) { int b = (int) c; double f = c - b; int o = row * nb + b; return v[o] * (1 - f) + (f > 0 ? v[o + 1] * f : 0); }
    /** Best cost if the ball, rolling to side d, is turned at this place. */
    private double after(int row, double c, int d, int m) {
        double e = c - d * m; if (e < 0 || e > nb - 1.001) return OUT; float[] p = d < 0 ? pR : pL, v = d < 0 ? vR : vL; return TURN + val(p, row, c) - val(p, row + m, e) + val(v, row + m, e);
    }
    private static double sq(double v) { return v * v; }

    // ---------- the end ----------
    private void end(double t, String why) { over = true; say(t, "END (%s): %d gates + %d dots, %.1f s, speed %.0f, closest %.0f px, delay %.1f ms", why, gates, dots, t - began, speed, worst > 1e8 ? 0 : worst, lat * 1000); }
    private void note(double t, String s) {
        StringBuilder b = new StringBuilder(); b.append(String.format(Locale.US, "%.3f p %.1f v %.0f/%.1f%s x %.1f%s", t - begun, place - startPlace, speed, frame, locked() ? "!" : "", eyes.ball ? eyes.bx : -1, dir > 0 ? ">" : "<")); if (s != null) b.append(' ').append(s);
        for (Gate g : list) if (g.s > place - 30) b.append(String.format(Locale.US, " [%.0f %.0f-%.0f%s]", g.s - place, g.left, g.right, g.dot ? "*" : "")); if (playing) b.append(String.format(Locale.US, " c%.1f t%.0f", margin, plannedTurn < 0 ? -1 : plannedTurn - place)); if (send) { b.append(" TAPS"); for (int i = 0; i < nAt; i++) b.append(String.format(Locale.US, " +%.0f", (at[i] - lastNow) * 1000)); } if (open.size() > 0) b.append(" open ").append(open.size()); ring[ringN++ % ring.length] = b.toString();
    }
    String logText() {
        StringBuilder b = new StringBuilder(log); b.append("--- last pictures (time, place, speed, ball, gaps ahead) ---\n"); int n = Math.min(ringN, ring.length); for (int i = ringN - n; i < ringN; i++) b.append(ring[i % ring.length]).append('\n'); return b.toString();
    }
    String line() { return !eyes.walls ? "looking for the game…" : !eyes.ball ? "looking for the ball…" : !playing ? "waiting for the start…" : String.format(Locale.US, "%d gates + %d dots · speed %.0f · delay %.0f ms", gates, dots, speed, lat * 1000); }
}
