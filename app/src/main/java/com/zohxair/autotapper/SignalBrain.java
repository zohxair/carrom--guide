package com.zohxair.autotapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Plays SIGNAL DROP. The ball rolls left or right, every tap turns it round, and pairs of ledges scroll up past it: it has to be in the gap each time.
 *
 * Measured from two recordings (one of them up to 143 points):
 *  - the ball moves sideways 0.78 pixels for every pixel the ledges move up, whatever the speed is. So the way it goes can be planned on a map that scrolls:
 *    "place" is the scrolled distance, and the ball draws a zigzag with a fixed slope into it;
 *  - the game looks only once at every pair of ledges: in the first of its pictures in which their middle has passed the middle of the ball. The ball must
 *    then be 19 pixels away from both ends; before and after that it may brush the corners. A gold dot counts within 29 pixels at the same moment;
 *  - a tap turns the ball exactly at a place that was shown in a picture, so all places the ball can ever get to form a lattice, known in advance;
 *  - speed 272 at the start, 330 after 10 s, 433 after 30 s, 554 after 60 s. The gap shrinks by 1.34 pixels a second (214 -> 129 after 65 s), the distance
 *    between the ledges from 302 to 214; about every fourth distance is only 0.615 of that. A gap lies at most 0.55 of the distance to the side.
 *
 * The plan is worked out backwards on that lattice from the last ledges in sight. It counts with taps that come one picture too early or too late.
 */
final class SignalBrain {
    static final class Edge { double x, v, s; int n, odd; }
    static final class Gate { double s; float left, right; int seen, hit; boolean dot, passed; double cl = 1e9; final Edge l = new Edge(), r = new Edge(); float dotX; double vl, vr; }
    private static final class Tap { final double sent; double place; int late; Tap(double sent, double place) { this.sent = sent; this.place = place; } }

    final SignalEyes eyes; final int w, h;
    double lat = 0.045, ratio = 0.78, tMin = 0.06;                               // from sending a tap to the turn, sideways per scrolled pixel, shortest time between two taps
    double place, speed; boolean moving, playing, over; int score, gates, dots, taps; double begun, began, startPlace;
    float ballY = -1; private double x; private int dir; private double lastT, lastNow;
    final List<Gate> list = new ArrayList<>(); private final List<Tap> open = new ArrayList<>(); private double lastTurn = -1e9;
    boolean send; final double[] at = new double[6]; int nAt;                    // the answer: from now on tap at these times (instead of those that were asked for before)
    static final double PRESS = 0.016, HANDS_OFF = 0.015;                        // a finger stays down so long; taps that are this near are not changed any more
    private int seenWhat; private final List<Tap> wish = new ArrayList<>(); private double lostSince, startTap, darkSince; private Gate before; private double worst = 1e9; double margin;
    boolean keep;                                                                // something to look at: the pictures around this moment are worth keeping
    final StringBuilder log = new StringBuilder(); private static final int RW = 30, RN = 900; private final float[] ring = new float[RW * RN]; private int ringN = 0;

    SignalBrain(SignalEyes e) { eyes = e; w = e.w; h = e.h; }

    void begin(double t) {
        eyes.reset(); list.clear(); open.clear(); wish.clear(); waitTap = null; seenWhat = 0; hungAt = jumpAt = 0; off = 0; place = 0; speed = 0; moving = playing = over = false; score = gates = dots = taps = 0; begun = t; ballY = -1; dir = 0; lastT = 0; hn = xn = 0; frame = 0; stepN = 0; lastTurn = -1e9; lostSince = darkSince = 0; jumps = 0; fitN = 0; tNew = t; before = null; startTap = t; worst = 1e9; close = 0; slips = 0; log.setLength(0); ringN = 0; latN = 0;
    }
    private void say(double t, String f, Object... a) { if (log.length() < 200_000) log.append(String.format(Locale.US, "%.3f ", t - begun)).append(String.format(Locale.US, f, a)).append('\n'); }

    // ---------- history: place over time, and the ball's line since its last turn ----------
    private static final int HN = 48; private final double[] ht = new double[HN], hs = new double[HN]; private int hn = 0;
    private double ft0, fs0;                                                     // straight line through the last places: place(t) = fs0 + speed * (t - ft0)
    private int jumps = 0; private double jumpAt, jump, usual = 0.0167, tNew; private boolean hang;
    /** Times of pictures are a few ms off, and now and then the phone hangs: the line follows slowly, but jumps after two pictures that say the same. */
    double frame = 0;                                                            // the ball can only turn at a place that is shown in a picture: these are so far apart
    private final double[] steps = new double[24], sorted = new double[24]; private int stepN = 0;
    /** The usual way from one picture to the next (some pictures are missing: then it is two or three times as long). */
    private void frames(double inc) {
        if (inc < 1) return; steps[stepN++ % steps.length] = inc; int n = Math.min(stepN, steps.length); System.arraycopy(steps, 0, sorted, 0, n); java.util.Arrays.sort(sorted, 0, n); double u = sorted[(int) (n * 0.3)], sum = 0; int c = 0;
        for (int i = 0; i < n; i++) { int z = (int) Math.round(sorted[i] / u); if (z >= 1 && z <= 4 && Math.abs(sorted[i] - z * u) < 0.2 * u + 0.3) { sum += sorted[i] / z; c++; } } frame = c > 0 ? sum / c : u;
    }
    private double usualSpeed(double t) { double x = Math.max(0, t - began); return (x < 10 ? 272 + 5.8 * x : x < 60 ? 330 + 4.45 * (x - 10) : 552 + 3.3 * (x - 60)) * eyes.scale; }
    private void sane(double t) { if (!playing) return; double u = usualSpeed(t); boolean first = t - began < 0.4; if (!(speed > (first ? 0.62 : 0.3) * u && speed < (first ? 1.6 : 4) * u)) speed = u; }
    private void fit(double t) { line(t); sane(t); }
    private void line(double t) {
        if (hn > 0 && playing) frames(place - hs[hn - 1]);
        if (hn == HN) { System.arraycopy(ht, 1, ht, 0, HN - 1); System.arraycopy(hs, 1, hs, 0, HN - 1); hn--; } ht[hn] = t; hs[hn++] = place;
        if (hn < 14 || !playing) {
            int a = hn - 1; while (a > 0 && t - ht[a - 1] < 0.36) a--; int n = hn - a; if (n < 3 || t - ht[a] < 0.05) { ft0 = t; fs0 = place; if (n >= 2 && t > ht[a]) speed = (place - hs[a]) / (t - ht[a]); return; }
            double mt = 0, ms = 0; for (int i = a; i < hn; i++) { mt += ht[i]; ms += hs[i]; } mt /= n; ms /= n; double tt = 0, ts = 0; for (int i = a; i < hn; i++) { tt += (ht[i] - mt) * (ht[i] - mt); ts += (ht[i] - mt) * (hs[i] - ms); }
            speed = ts / tt; fs0 = ms + speed * (t - mt); ft0 = t; jumps = 0; return;
        }
        double dt = t - ft0, want = placeAt(t), err = place - want, lim = Math.max(5, speed * 0.013); fitN++;
        if (Math.abs(err) > lim) { if (hang || jumps > 0 && jump * err > 0) { say(t, "jump of %.0f px", err); fs0 = place; ft0 = t; jumps = 0; fitN = 0; hang = true; hungAt = t; if (t - jumpAt < 1) { if (++jumpN > 4) { jumpN = 0; hn = 0; say(t, "measuring the speed again"); } } else jumpN = 0; jumpAt = t; } else { jumps = 1; jump = err; } return; }
        jumps = 0; double q = Math.min(0.3, 9 * dt), v = q * q / (2 - q); q = Math.max(q, 1.0 / (fitN + 1)); fs0 = want + q * err; ft0 = t; if (fitN > 6) speed += v * err / Math.max(0.006, dt);
    }
    private int fitN = 0, jumpN = 0;
    double placeAt(double t) { return fs0 + speed * (t - ft0); }
    double timeAt(double s) { return speed > 1 ? ft0 + (s - fs0) / speed : 1e18; }

    private static final int XN = 14; private final double[] xs = new double[XN], xx = new double[XN]; private int xn = 0; private double turnPlace = -1e9;
    private double lineX(double s) { double m = 0, c = 0; for (int i = 0; i < xn; i++) { double g = xs[i] - turnPlace < 22 * eyes.scale ? 0.15 : 1; m += g * (xx[i] - dir * ratio * (xs[i] - s)); c += g; } return m / c; }

    // ---------- one picture ----------
    void step(double t, double now) {
        send = false; nAt = 0; if (over) return; if (lastT != 0 && t <= lastT) return; double dt = lastT == 0 ? 0 : t - lastT; lastT = t; hang = false; if (dt > 0.003 && dt < 0.1) usual += 0.05 * (dt - usual); lastNow = now; SignalEyes e = eyes;
        if (e.walls && (seenWhat & 1) == 0) { seenWhat |= 1; say(t, "field found: walls %.1f %.1f, size %.3f", e.wallL, e.wallR, e.scale); } if (e.ball && (seenWhat & 2) == 0) { seenWhat |= 2; keep = true; say(t, "ball found: %.1f %.1f r %.1f, rolls %s, %d ledges in sight", e.bx, e.by, e.br, e.dir > 0 ? "right" : "left", e.n); }
        if (!playing && !e.walls && e.start) {                                   // "Tap to switch direction": the round begins with a tap
            if (darkSince == 0) { darkSince = t; keep = true; say(t, "start screen"); } if (t - darkSince > 0.6 && t - startTap > 1.2) { startTap = t; send = true; nAt = 1; at[0] = now; say(t, "tap to start"); } note(t, 3); return;
        }
        if (!e.walls || !e.ball) {
            if (lostSince == 0) lostSince = t; if (playing) { place = placeAt(t); if (t - lostSince > 0.9) end(t, "ball gone"); } note(t, 1); return;
        }
        lostSince = 0; if (ballY < 0) { ballY = e.by; x = e.bx; dir = e.dir; } else if (Math.abs(e.by - ballY) < 6) ballY += 0.03f * (e.by - ballY); else if (!playing) ballY = e.by;
        // how far everything has scrolled since the last picture
        double guess = playing && speed > 0 ? placeAt(t) : place, p = scrolled(guess, playing ? speed * Math.min(0.6, dt + 0.05) + 170 * e.scale : 1e9); if (!Double.isNaN(p)) place = Math.max(place, p); else if (playing && t - tNew < 0.3) place = Math.max(place, guess);
        for (int i = 0; i < e.n; i++) {
            double y = (e.top[i] + e.bot[i]) / 2 - ballY, s = place + y; Gate g = near(s, 24 * e.scale); if (g == null) { if (y < 20 * e.scale) continue; g = new Gate(); g.s = s; int k = list.size(); while (k > 0 && list.get(k - 1).s > s) k--; list.add(k, g); }
            if (y < 26 * e.scale) continue;                                      // next to the ball its edge may be hidden
            g.seen++; double q = Math.max(0.04, 1.0 / g.seen); g.s += q * (s - g.s); edges(g, e.left[i], e.right[i]);
        }
        for (int i = 0; i < e.nd; i++) { double s = place + e.dotY[i] - ballY; Gate g = near(s, 14 * e.scale); if (g != null) { g.dot = true; g.dotX = e.dotX[i]; } }
        double inc = hn > 0 ? place - hs[hn - 1] : 1e9; if (playing && inc < 0.2 * Math.max(1.5, frame)) { if (stand(t)) return; wait(t, now); note(t, 2); return; }
        hang = playing && t - tNew > 0.045 && t - tNew > 2.6 * usual; if (hang) { hungAt = t; say(t, "nothing new for %.0f ms", (t - tNew) * 1000); } tNew = t;
        fit(t);
        double run = hn > 6 ? hs[hn - 1] - hs[Math.max(0, hn - 12)] : 0, rt = hn > 6 ? ht[hn - 1] - ht[Math.max(0, hn - 12)] : 1; boolean m = run > 6 && run / rt > 40; if (m && !moving) { moving = true; if (!playing) { int c = Math.min(hn, 5); while (c > 2 && hs[hn - c + 1] - hs[hn - c] < 1) c--; System.arraycopy(ht, hn - c, ht, 0, c); System.arraycopy(hs, hn - c, hs, 0, c); hn = c; speed = c > 1 ? (hs[c - 1] - hs[0]) / (ht[c - 1] - ht[0]) : 270 * e.scale; ft0 = t; fs0 = place; playing = true; keep = true; began = t; sane(t); startPlace = place; say(t, "rolling: speed %.0f, walls %.1f %.1f, size %.3f, ball %.1f %.1f r %.1f", speed, e.wallL, e.wallR, e.scale, e.bx, e.by, e.br); } }
        due(now); ball(t, now, e);
        for (Gate g : list) if (!g.passed) pass(t, g, e);
        while (list.size() > 0 && list.get(0).s < place - 330 * e.scale) list.remove(0);
        if (!playing) { if (t - startTap > 1.3 && t - begun > 1.3) { startTap = t; send = true; nAt = 1; at[0] = now; say(t, "nothing moves: tap to start"); } note(t, 3); return; }
        plan(t, now); note(t, 0);
    }

    /** The game hangs (the same picture again and again): taps that were asked for would now turn the ball at a wrong place, so they are taken back until it goes on. */
    private void wait(double t, double now) {
        double P = frame > 0.8 ? frame / speed : 0.0167; if (t - tNew < Math.max(0.022, 2.4 * P) || wish.isEmpty() || wish.get(0).sent > now + 0.4 || wish.get(0).sent < now + 0.008) return; for (Tap p : open) if (now < p.sent + PRESS + 0.004) return;
        wish.clear(); wish.add(new Tap(now + 0.7, 0)); at[0] = now + 0.7; nAt = 1; send = true; say(t, "the game stands still, taps held back");
    }
    private boolean stand(double t) { if (t - tNew > 0.75) { end(t, "stands still"); return true; } return false; }

    private final double[] fits = new double[SignalEyes.MAX];
    /** Which place fits the ledges in this picture? They must stand where they are known to be, and the ends of the gaps must be the same (so no ledge is taken for its neighbour, even after a hang). */
    private double scrolled(double guess, double most) {
        SignalEyes e = eyes; double best = -1e9, at = Double.NaN;
        for (int i = 0; i < e.n; i++) for (int j = 0; j < list.size(); j++) {
            double p = list.get(j).s - (e.top[i] + e.bot[i]) / 2 + ballY; if (p < place - 3 || p > place + most) continue; double v = -0.3 * Math.abs(p - guess) / e.scale; int n = 0;
            for (int q = 0; q < e.n; q++) { double y = (e.top[q] + e.bot[q]) / 2 - ballY; Gate g = near(p + y, 7 * e.scale); if (g == null) { if (p + y < list.get(list.size() - 1).s - 10 * e.scale && y > 0) v -= 60; continue; } boolean l = Float.isNaN(e.left[q]) || g.l.n == 0 || Math.abs(e.left[q] - g.left) < 9 * e.scale, r = Float.isNaN(e.right[q]) || g.r.n == 0 || Math.abs(e.right[q] - g.right) < 9 * e.scale; v += l && r ? 100 : y > 20 * e.scale ? -100 : 0; fits[n++] = g.s - y; }
            if (v > best && n > 0) { best = v; java.util.Arrays.sort(fits, 0, n); at = (fits[n / 2] + fits[(n - 1) / 2]) / 2; }
        }
        return best > -40 ? at : Double.NaN;
    }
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
            if (L > -0.03 && L < 0.15 && !hung(t)) { boolean spreadOut = dither(); latN++; double P = frame > 0.8 ? frame / speed : 0.0167, off = L - lat; if (!spreadOut) slips += 0.04 * ((Math.abs(off) > 0.6 * P ? 1 : 0) - slips); lat += Math.max(0.03, 1.0 / (latN + known)) * Math.max(-0.025, Math.min(0.025, off)); }
            say(t, "tap took %.1f ms, off by %.1f px (delay now %.1f)", L * 1000, sTurn - placeAt(waitTap.sent + lat), lat * 1000); waitTap = null;
        }
        // a tap that should have turned the ball long ago is lost (after a hang of the phone it still may come)
        if (open.size() > 0) { Tap p = open.get(0); if (hang) p.late = 0; else if (t > p.sent + lat + 0.02) p.late++;
            if (p.late > 4 && t > p.sent + lat + 0.07) { open.remove(0); say(t, "tap of %.3f LOST", p.sent - begun); keep = true; double g = p.sent - prevSent(p); if (g < 0.13 && g > 0 && !hung(t)) { tMin = Math.min(0.14, Math.max(tMin, g + 0.012)); say(t, "two taps need %.0f ms", tMin * 1000); } } }
    }
    double learnt() { return latN; }
    int known = 1;                                                               // how much the delay from earlier rounds counts
    private double hungAt; private boolean hung(double t) { return t - hungAt < 0.3; }
    private final double[] sentAt = new double[8]; private int sentN = 0;
    private double prevSent(Tap p) { double b = -1e9; for (double v : sentAt) if (v < p.sent - 1e-6 && v > b) b = v; return b; }
    private Tap waitTap; private int waitDir; private double waitOld, waitPlace;

    private void pass(double t, Gate g, SignalEyes e) {
        if (place < g.s) return; double L = g.left + g.vl * (place - g.l.s), R = g.right + g.vr * (place - g.r.s);
        if (g.hit == 0) { g.hit = 1; g.cl = Math.min(x - L, R - x) - RIM * e.scale; if (g.dot && Math.abs(x - g.dotX) < 29 * e.scale) g.hit = 2; }
        if (place < g.s + 11 * e.scale) return; g.passed = true; if (g.seen == 0) return;
        gates++; if (g.hit == 2) dots++; before = g; score = gates + dots; worst = Math.min(worst, g.cl); if (g.cl < 3 * e.scale) close++;
        say(t, "gate %d at %.0f: gap %.0f (%.0f..%.0f)%s%s, x %.0f, %.0f px to spare, speed %.0f", gates, g.s - startPlace, g.right - g.left, g.left, g.right, g.dot ? g.hit == 2 ? " dot" : " dot MISSED" : "", g.vl != 0 || g.vr != 0 ? String.format(Locale.US, " slides %.2f %.2f", g.vl, g.vr) : "", x - dir * ratio * (place - g.s), g.cl, speed);
    }
    int close;                                                                   // passes with less than 3 pixels to spare

    // ---------- the plan ----------
    /** One row for every picture the game will draw, one column for every place the ball can be in: cost, best cost to come if it rolls left / right, sums along the slopes. */
    private float[] cost, vL, vR, pL, pR; private int nb; private final float[] miss = new float[1200]; private double k;
    private static final float DEAD = 1000f, OUT = 6000f; float TURN = 0.6f, DOT = 10f; double RIM = 19.3, NOISE = 1.9, SOFT = 5, SLIP = 0.08;
    double plannedTurn; private double slips = 0;                                // share of the taps that came a picture too early or too late

    /** Taps asked for before this time are as good as done. */
    void wishClear() { wish.clear(); }                                           // (test with a recording: somebody else plays)
    private void due(double time) { for (int i = 0; i < wish.size(); i++) if (wish.get(i).sent < time) { Tap p = wish.remove(i--); open.add(p); taps++; sentAt[sentN++ & 7] = p.sent; } }

    /** Price of crossing a pair of ledges with u pixels to spare: the chance to die of it, and a little for being close. */
    private float price(double u) { int i = (int) ((u + 100) * 4); return miss[i < 0 ? 0 : i >= miss.length ? miss.length - 1 : i]; }
    private void prices() { for (int i = 0; i < miss.length; i++) { double u = i / 4.0 - 100, z = u / (NOISE * k); miss[i] = (float) (DEAD * normal(-z) + (u < 0 ? -25 * u / k : 0) + SOFT * Math.exp(-Math.max(0, u) / (9 * k))); } }
    private static double normal(double z) { double t = 1 / (1 + 0.2316419 * Math.abs(z)), d = 0.3989423 * Math.exp(-z * z / 2), q = d * t * (0.3193815 + t * (-0.3565638 + t * (1.781478 + t * (-1.821256 + t * 1.330274)))); return z > 0 ? 1 - q : q; }

    /** Turned here (rolling to side d until now): what comes, for a tap that is on time. */
    private float turned(int o, int b, int d, int m) {
        int e = b - d * m; if (e < 0 || e >= nb || b - d < 0 || b - d >= nb) return OUT; int o1 = o + nb, om = o + m * nb;
        return d < 0 ? pR[o1 + b + 1] - pR[om + e] + vR[om + e] : pL[o1 + b - 1] - pL[om + e] + vL[om + e];
    }
    /** The same with taps that may come one picture early or late: the ball then is two columns further to one side. */
    private float turnedAbout(int o, int b, int d, int m, float p) {
        float a = turned(o, b, d, m), l = b + 2 * d >= 0 && b + 2 * d < nb ? turned(o, b + 2 * d, d, m) : OUT, y = b - 2 * d >= 0 && b - 2 * d < nb ? turned(o, b - 2 * d, d, m) : OUT; return TURN + (1 - 2 * p) * a + p * (l + y);
    }

    private void plan(double t, double now) {
        SignalEyes e = eyes; k = e.scale; if (miss[0] == 0) prices(); double F = frame > 0.8 ? frame : speed / 60, P = Math.max(0.006, Math.min(0.04, F / speed)); int g = 1; while (F * g < 2.6 * k) g++; double ds = F * g, q = ds * ratio;
        // from here on a new tap can count
        int soon = (int) Math.ceil((placeAt(now + HANDS_OFF + 0.002 + lat) - place) / F);
        due(Math.max(now + HANDS_OFF, timeAt(place + soon * F) - lat - 0.3 * P)); // what was asked for earlier than anything new can come stays as it is
        for (Tap p : open) p.place = placeAt(p.sent + lat);
        int m = Math.max(1, (int) Math.ceil(tMin / P / g - 0.05)), j = 0, last = (int) Math.round((lastTurn - place) / F); double cx = x; int cd = dir;
        for (Tap p : open) { int a = Math.max(j, (int) Math.round((p.place - place) / F)); cx += cd * ratio * F * (a - j); j = a; cd = -cd; last = a; }
        int j0 = Math.max(j, Math.max(soon, last + m * g)); cx += cd * ratio * F * (j0 - j);
        double xMin = e.wallL + 25 * k, xMax = e.wallR - 25 * k; cx = Math.max(xMin, Math.min(xMax, cx)); int b0 = (int) ((cx - xMin) / q); nb = b0 + (int) ((xMax - cx) / q) + 1; double left = cx - b0 * q;
        double end = place; for (Gate a : list) end = Math.max(end, a.s); int n = Math.max(m + 2, Math.min(420, (int) Math.ceil((end - place) / F - j0) / g + 3));
        int z = (n + m + 2) * nb; if (cost == null || cost.length < z) { z += z / 2; cost = new float[z]; vL = new float[z]; vR = new float[z]; pL = new float[z]; pR = new float[z]; } java.util.Arrays.fill(cost, 0, (n + m + 2) * nb, 0);
        for (Gate a : list) {
            if (a.seen == 0 || a.passed) continue; double f = (a.s - place) / F; int r0 = (int) Math.ceil(f - 0.14), r1 = (int) Math.ceil(f + 0.14); if (r1 < j0) continue;
            for (int r = Math.max(r0, j0); r <= r1; r++) {
                int i = (r - j0 + g - 1) / g; if (i > n) continue; double sr = place + r * F, L = a.left + a.vl * (sr - a.l.s) + RIM * k, R = a.right + a.vr * (sr - a.r.s) - RIM * k; int o = i * nb;
                for (int b = 0; b < nb; b++) { double xb = left + b * q; float c = price(Math.min(xb - L, R - xb)); if (a.dot) { double u = Math.abs(xb - a.dotX) / k; c += u < 21 ? 0 : u > 29 ? DOT : DOT * (float) ((u - 21) / 8); } if (r > r0) cost[o + b] = Math.max(cost[o + b], c); else cost[o + b] += c; }
            }
        }
        for (int b = 0; b < nb; b++) { double u = Math.min(b, nb - 1 - b) * q / k; if (u < 14) { float c = (float) (4 * Math.exp(-u / 4)); for (int i = 0; i <= n; i++) cost[i * nb + b] += c; } }
        // backwards: best way from every place
        java.util.Arrays.fill(vL, n * nb, (n + m + 2) * nb, 0); java.util.Arrays.fill(vR, n * nb, (n + m + 2) * nb, 0); java.util.Arrays.fill(pL, n * nb, (n + m + 2) * nb, 0); java.util.Arrays.fill(pR, n * nb, (n + m + 2) * nb, 0);
        boolean dither = dither(); double sl = Math.max(SLIP, Math.min(0.3, slips)) / 2 + (dither ? 0.12 : 0); float p = (float) (sl / g);
        for (int i = n - 1; i >= 0; i--) {
            int o = i * nb, o1 = o + nb; pL[o] = cost[o] + OUT; pR[o + nb - 1] = cost[o + nb - 1] + OUT; for (int b = 1; b < nb; b++) pL[o + b] = cost[o + b] + pL[o1 + b - 1]; for (int b = 0; b < nb - 1; b++) pR[o + b] = cost[o + b] + pR[o1 + b + 1];
            for (int b = 0; b < nb; b++) { float c = cost[o + b]; vL[o + b] = c + Math.min(b > 0 ? vL[o1 + b - 1] : OUT, turnedAbout(o, b, -1, m, p)); vR[o + b] = c + Math.min(b < nb - 1 ? vR[o1 + b + 1] : OUT, turnedAbout(o, b, 1, m, p)); }
        }
        // follow the plan and write down its turns
        int b = b0, d = cd, nt = 0; margin = cd < 0 ? vL[b] : vR[b]; plannedTurn = -1;
        for (int i = 0; i < n && nt < at.length; ) {
            int o = i * nb; float keepOn = d < 0 ? b > 0 ? vL[o + nb + b - 1] : OUT : b < nb - 1 ? vR[o + nb + b + 1] : OUT;
            if (turnedAbout(o, b, d, m, p) < keepOn) { double sT = place + (j0 + i * g) * F, tT = timeAt(sT) - lat; if (nt > 0 && tT > now + 0.35) break; if (nt == 0) plannedTurn = sT; if (dither) tT += (((taps + nt) * 0.618034) % 1 - 0.5) * P; at[nt++] = Math.max(tT, now + HANDS_OFF + 0.001); d = -d; b += d * m; i += m; if (b < 0 || b >= nb) break; } else { b += d; i++; if (b < 0 || b >= nb) break; }
        }
        // hand it over: one gesture with all taps to come takes the place of the one before - but not while a finger is down or about to go down
        for (Tap a : open) if (now < a.sent + PRESS + 0.004) return; if (nt == 0) return;
        boolean same = wish.size() == nt || wish.size() > 0 && now + 0.25 < at[0]; for (int i = 0; i < nt && i < wish.size() && same; i++) if (Math.abs(wish.get(i).sent - at[i]) > (at[i] - now < 0.06 ? 0.0012 : 0.003)) same = false; if (same) return;
        wish.clear(); for (int i = 0; i < nt; i++) wish.add(new Tap(at[i], 0)); nAt = nt; send = true;
    }
    /** In the easy beginning the taps are spread over the time between two pictures: only so the delay can be measured to the millisecond. */
    private boolean dither() { return spread && latN < 34 && speed < 440 * k; }
    boolean spread = true;
    private static double sq(double v) { return v * v; }

    // ---------- the end ----------
    private void end(double t, String why) { over = true; say(t, "END (%s): %d gates + %d dots, %.1f s, speed %.0f, closest %.0f px, %d passes with less than 3 px, delay %.1f ms, %.0f%% of the taps a picture off", why, gates, dots, t - began, speed, worst > 1e8 ? 0 : worst, close, lat * 1000, slips * 100); }
    /** What was seen and decided in this picture, as plain numbers (writing text a hundred times a second would cost too much). */
    private void note(double t, int what) {
        int o = ringN++ % RN * RW, i = o; float[] q = ring; q[i++] = (float) (t - begun); q[i++] = (float) (place - startPlace); q[i++] = (float) speed; q[i++] = (float) frame; q[i++] = eyes.ball ? eyes.bx : -1; q[i++] = dir; q[i++] = what; q[i++] = (float) margin; q[i++] = plannedTurn < 0 ? -1 : (float) (plannedTurn - place);
        q[i++] = open.size(); q[i++] = send ? nAt : 0; for (int j = 0; j < 3; j++) q[i++] = send && j < nAt ? (float) ((at[j] - lastNow) * 1000) : 0; int n = 0, at0 = i++; for (int j = 0; j < list.size() && n < 3; j++) { Gate g = list.get(j); if (g.s <= place - 30) continue; q[i++] = (float) (g.s - place); q[i++] = g.left; q[i++] = g.right; q[i++] = g.dot ? 1 : 0; n++; } q[at0] = n;
    }
    String logText() {
        StringBuilder b = new StringBuilder(log); b.append("--- last pictures: time, place, speed/step, ball, [ledges ahead: left end-right end, * = dot], cost, next turn in, taps in ms ---\n"); int n = Math.min(ringN, RN);
        for (int z = ringN - n; z < ringN; z++) {
            int i = z % RN * RW; float[] q = ring; b.append(String.format(Locale.US, "%.3f p %.1f v %.0f/%.2f x %.1f%s", q[i], q[i + 1], q[i + 2], q[i + 3], q[i + 4], q[i + 5] > 0 ? ">" : "<")); int what = (int) q[i + 6]; if (what > 0) b.append(what == 1 ? " no ball" : what == 2 ? " same" : " waiting");
            int m = (int) q[i + 14]; for (int j = 0; j < m; j++) { int g = i + 15 + 4 * j; b.append(String.format(Locale.US, " [%.0f %.0f-%.0f%s]", q[g], q[g + 1], q[g + 2], q[g + 3] > 0 ? "*" : "")); }
            b.append(String.format(Locale.US, " c%.1f t%.0f", q[i + 7], q[i + 8])); int c = (int) q[i + 10]; if (c > 0) { b.append(" TAPS"); for (int j = 0; j < Math.min(3, c); j++) b.append(String.format(Locale.US, " +%.0f", q[i + 11 + j])); } if (q[i + 9] > 0) b.append(" open ").append((int) q[i + 9]); b.append('\n');
        }
        return b.toString();
    }
    String line() { return !eyes.walls ? eyes.start ? "start screen: tapping…" : "looking for the game…" : !eyes.ball ? "looking for the ball…" : !playing ? "waiting for the start…" : String.format(Locale.US, "%d gates + %d dots · speed %.0f · delay %.0f ms", gates, dots, speed, lat * 1000); }
}
