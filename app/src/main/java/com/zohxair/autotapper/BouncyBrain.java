package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Head of the bot for "Bouncy": a ball falls, a line drawn with the finger throws it back up and is gone after that; without a line the ball lands on the spikes.
 *
 * Measured in a filmed round (pictures 540 wide): every line is level and at most 177 long, the ball bounces when its lower edge reaches it. The upward
 * speed doesn't depend on the fall, but grows with every bounce (353, 395, 446, 494, 547, 591, 618), and so does gravity (about 800 to 1200), so a flight
 * always takes about a second. Sideways it goes the way it is off the middle of the line; in the red middle nearly straight up. Walls throw it back.
 * So: watch the flight, work out where it comes down, and draw the line with its red middle just there, about half a second before.
 */
final class BouncyBrain {
    static final int LOOK = 0, READY = 1, WAIT = 2, PLAY = 3, OVER = 4; int phase = LOOK; String state = "looking for the game…"; final BouncyEyes eyes = new BouncyEyes(); int w, h; double f = 1, since; final StringBuilder log = new StringBuilder();
    static final double UNDER = 14.4, WALL = 16.2, AHEAD = 0.55; double lineY;    // ball's middle above the line when it bounces; distance from the wall when it turns; how long before the bounce the line is drawn

    // what the service has to do
    boolean first, draw; double x0, x1, y0; int drawMs = 70;
    // the flight since the last bounce
    private static final int N = 512; private final double[] T = new double[N], X = new double[N], Y = new double[N]; private int n = 0, from = 0; private double lastSeen = -1, hitT = -1, lowest; private boolean falling = false;
    double g, up, vx, landX, landT; private boolean known = false; private double gWas = 0, late = 9e-6, upWas = 0, lastPic = -1, gSeg, sSeg, vSeg; private int seg = 0, hangs = 0; private boolean vSure;    // late: how far the times of the pictures are off (seconds², from the flights so far)
    // the line
    private double drawnT = -1, doneT = -1, wantC, wantHalf, shift = 0, hitOff = 0; private int tries = 0, shifts = 0, steady = 0; private double was0, was1, lineC = Double.NaN, lineSeen = -1; private boolean measured;
    int bounces = 0, red = 0, lines = 0, again = 0; double worst = 0; private double dimT = -1, pressT, goneT = -1; private int presses = 0;

    void note(double t, String s) { if (log.length() < 150000) log.append(String.format(Locale.US, "%.3f %s\n", t - since, s)); }
    void reset(double now) { phase = LOOK; state = "looking for the game…"; since = now; n = from = 0; lastSeen = hitT = -1; falling = false; known = false; gWas = 0; late = 9e-6; upWas = 0; lastPic = -1; seg = hangs = odd = turns = 0; topY = 0; tTop = 1e18; gSeg = sSeg = 0; vSure = false; drawnT = doneT = -1; tries = 0; steady = 0; lineC = Double.NaN; lineSeen = -1; measured = false; bounces = red = lines = again = 0; worst = 0; dimT = goneT = -1; presses = 0; first = draw = false; frN = 0; f = w / 540.0; lineY = 0.868 * h; eyes.points = 0; }

    void onFrame(double t, double now) {
        eyes.w = w; eyes.h = h; f = w / 540.0; double ex = Double.NaN, ey = 0; if (phase == PLAY && n > 0 && t - lastSeen < 0.1) { int a = (n - 1) & (N - 1); ex = X[a]; ey = Y[a]; if (known) { ex += vx * (t - T[a]); ey = yAt(t); } } eyes.points = bounces; eyes.look(ex, ey); see(t, now);
    }
    void see(double t, double now) {
        first = draw = false; if (phase == OVER) return;
        if (phase != PLAY) {
            if (eyes.dim) {
                if (phase == WAIT) { if (now - pressT > 1.0) { if (presses >= 4) { note(t, "the first touch doesn't work"); presses = 0; phase = LOOK; dimT = -1; } else { phase = READY; dimT = t - 0.3; } } return; }
                if (dimT < 0) dimT = t; phase = READY; state = "start screen…"; if (t - dimT > 0.35) { first = true; phase = WAIT; pressT = now; presses++; state = "first touch"; note(t, "start screen: first touch"); } return;
            }
            if (!eyes.field) { if (phase == READY) phase = LOOK; dimT = -1; return; }
            phase = PLAY; lastSeen = t; state = "the ball is falling"; note(t, "the round is on");
        }
        if (!eyes.field) { if (goneT < 0) goneT = t; if (t - goneT > 0.4) over(t, "the round has ended"); return; } goneT = -1;
        // the pictures stood still for a moment: the game's clock may have lost time, so the parabola starts afresh behind the gap (gravity and sideways speed stay)
        if (lastPic > 0 && t - lastPic > 0.045 && n > from) { afresh(); hangs++; } lastPic = t;
        line(t); if (eyes.ball) ball(t, eyes.x, eyes.y); else if (t - lastSeen > 2.5) { over(t, "the ball is gone"); return; } plan(t, now); frame(t, now);
    }

    // ---------- the flight ----------
    private double yAt(double t) { double d = t - tRef + (t > tTop ? skip : 0); return fy0 + fv * d + 0.5 * g * d * d; } private double topY = 0, tTop = 1e18, skip = 0, tRef, fy0, fv, fx0, xFrom;
    private void afresh() { if (known && n - seg >= 12) { gSeg = g; sSeg = 40 * f; } vSeg = vx; vSure = known && n - seg >= 8; seg = n; odd = 0; } private int odd = 0, turns = 0;
    private void ball(double t, double x, double y) {
        if (n > from) { int a = (n - 1) & (N - 1); double dt = t - T[a]; if (dt <= 0) return;
            if (!falling) { if (n - from >= 3 && y - Y[(n - 3) & (N - 1)] > 3 * f) { falling = true; lowest = y; } }
            else { if (y > lowest) lowest = y; else if (lowest - y > 3 * f && y > 0.3 * h) { bounce(t, x, y); return; } }
            // something else than the line turned it round: a new parabola from there. If it came back too early from above, the field has a top it bounces off; how high that is follows from the time it saved
            if (known && n - seg >= 8 && y < lineY - 45 * f) { double v = fv + g * (t - tRef), e = y - yAt(t); if (Math.abs(e) > 12 * f + 5 * Math.sqrt(late) * Math.max(Math.abs(v), upWas / 2)) { if (++odd < 2) { lastSeen = t; return; }
                    double dd = fv * fv - 2 * g * (fy0 - y), early = dd > 0 ? tRef + (-fv + Math.sqrt(dd)) / g - t : 0, v1 = early * g / 2, yc = fy0 - fv * fv / (2 * g) + v1 * v1 / (2 * g); boolean top = e > 0 && early > 0.03 && tRef - fv / g + early > t - 0.1 && yc > 0.18 * h && yc < 0.55 * h; if (top) topY = topY > 0 ? 0.6 * topY + 0.4 * yc : yc;
                    if (turns++ < 60) note(t, String.format(Locale.US, "off its way by %.0f at %.0f / %.0f: %s", e / f, x / f, y / f, top ? String.format(Locale.US, "it bounces off the top at %.0f", yc / f) : "a new parabola")); afresh(); } else odd = 0; }
        }
        put(t, x, y);
    }
    private void put(double t, double x, double y) { if (n - from >= N - 2) { from = n - N / 2; seg = Math.max(seg, from); } int a = n & (N - 1); T[a] = t; X[a] = x; Y[a] = y; n++; lastSeen = t; if (falling && y > lowest) lowest = y; fit(t); }
    private void bounce(double t, double x, double y) {
        if (hitT > 0 && t - hitT < 0.1) { from = seg = n; falling = known = false; odd = 0; put(t, x, y); return; }     // still the same one
        int a = (n - 1) & (N - 1); bounces++; double hx = known && Math.abs(landT - t) < 0.12 ? xAt(landT) : X[a], off = lineC == lineC ? hx - lineC : Double.NaN; hitOff = off / f; if (Math.abs(hitOff) < 7) red++; if (off == off && Math.abs(hitOff) > Math.abs(worst)) worst = hitOff;
        note(t, String.format(Locale.US, "bounce %d at %.0f / %.0f%s; the flight took %.2f s, up %.0f, gravity %.0f, sideways %+.0f", bounces, hx / f, lowest / f, off == off ? String.format(Locale.US, ", %+.1f off the middle", hitOff) : ", no line seen", hitT > 0 ? t - hitT : 0, -up / f, g / f, vx / f));
        if (known) late(); gWas = known ? (gWas > 0 ? gWas + 75 * f + Math.max(-150 * f, Math.min(150 * f, g - gWas - 75 * f)) : g) : gWas > 0 ? gWas + 75 * f : 0; upWas = Math.max(300 * f, Math.min(3000 * f, known && bounces > 1 ? Math.abs(up) + 45 * f : 350 * f)); hitT = t; from = seg = n; gSeg = sSeg = 0; vSure = false; odd = 0; falling = false; known = false; tries = 0; drawnT = doneT = -1; lineC = Double.NaN; measured = false; steady = 0; put(t, x, y);
    }
    /** How well did the last flight follow its parabola? */
    private void late() {
        double r = 0, v = 0; int c = 0; for (int k = seg; k < n - 2; k++) { int a = k & (N - 1); double d = T[a] - tRef, e = Y[a] - fy0 - fv * d - 0.5 * g * d * d, u = fv + g * d; r += e * e; v += u * u; c++; } if (c < 12 || v <= 0) return;
        double q = Math.max(0, r / c - 0.1 * f * f) / (v / c); late = Math.min(2e-4, Math.max(2.5e-7, 0.5 * late + 0.5 * q));
    }
    private double xAt(double t) { double x = fx0 + vx * (t - xFrom), v = vx, L = WALL * f, R = w - 1 - WALL * f; for (int i = 0; i < 4; i++) { if (x < L) { x = L + (L - x) * 1.25; } else if (x > R) { x = R - (x - R) * 1.25; } else break; } return x; }
    /** Parabola for the height, a straight way sideways since the last bounce or wall. */
    private void fit(double t) {
        if (seg < from) seg = from; int m = n - seg; if (m < 5) { if (seg == from) known = false; return; } known = false; double t0 = T[seg & (N - 1)], s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0, r0 = 0, r1 = 0, r2 = 0; double yb = Y[seg & (N - 1)];
        for (int k = seg; k < n; k++) { int a = k & (N - 1); double d = T[a] - t0, z = Y[a] - yb, u = 0.5 * d * d; s0++; s1 += d; s2 += d * d; s3 += d * u; s4 += u * u; r0 += z; r1 += z * d; r2 += z * u; }
        double gp = gWas > 0 ? gWas + 75 * f : 750 * f, sg = gWas > 0 ? 90 * f : 220 * f; if (sSeg > 0) { gp = gSeg; sg = sSeg; } double q = (0.16 * f * f + late * upWas * upWas / 2) / (sg * sg); double[][] A = {{s0, 0, 0}, {s1, s2 + 1e-9, 0}, {s2 / 2, s3, s4 + q}}; double[] b = {r0, r1, r2 + q * gp}; if (!StayPath.solve(A, b, new double[3])) return; tRef = t0; fy0 = yb + b[0]; fv = b[1]; g = b[2]; if (g < 100 * f) return; up = fv;
        // sideways: only since the last wall
        int s = seg; for (int k = seg + 2; k < n; k++) { double a = X[(k - 2) & (N - 1)], c = X[(k - 1) & (N - 1)], e = X[k & (N - 1)]; if ((c < WALL * f + 9 * f && a > c && e > c) || (c > w - 1 - WALL * f - 9 * f && a < c && e < c)) s = k - 1; }
        double back = 0, sure = 0; if (s > seg + 4) { side(seg, s, vSeg, vSure ? 1 : 0); back = -1.28 * vx; sure = 1; } else if (vSure) { back = s > seg ? -1.28 * vSeg : vSeg; sure = 1; } side(s, n, back, sure);
        double yl = (lineC == lineC && eyes.line ? eyes.ly : lineY) - UNDER * f, disc = fv * fv - 2 * g * (fy0 - yl); if (disc < 0) return; landT = t0 + (-fv + Math.sqrt(disc)) / g; tTop = 1e18; double dt = fv * fv - 2 * g * (fy0 - topY); if (topY > 0 && dt > 0 && fv + g * (t - t0) < 0) { double v1 = Math.sqrt(dt), a = t0 + (-fv - v1) / g; if (a > t - 0.02) { tTop = a; skip = 2 * v1 / g; landT -= skip; } } landX = xAt(landT); known = true;
    }

    /** Straight way sideways through the pictures a … b; when `sure`, the speed is already known to about 45 px/s. */
    private void side(int s, int b, double back, double sure) {
        double q = sure > 0 ? 0.16 / (45 * 45) : 1e-4, a0 = 0, a1 = 0, a2 = q, c0 = 0, c1 = q * back; xFrom = T[s & (N - 1)]; for (int k = s; k < b; k++) { int a = k & (N - 1); double d = T[a] - xFrom; a0++; a1 += d; a2 += d * d; c0 += X[a]; c1 += X[a] * d; }
        double det = a0 * a2 - a1 * a1; if (a0 < 4 && sure == 0 || a0 < 1 || det <= 0) { vx = 0; fx0 = X[(b - 1) & (N - 1)]; xFrom = T[(b - 1) & (N - 1)]; } else { fx0 = (c0 * a2 - c1 * a1) / det; vx = (a0 * c1 - a1 * c0) / det; }
    }

    // ---------- the line ----------
    private void line(double t) {
        if (!eyes.line) { if (t - lineSeen > 0.05) { steady = 0; if (drawnT < 0) lineC = Double.NaN; } return; }
        lineSeen = t; if (Math.abs(eyes.l0 - was0) < 1.5 && Math.abs(eyes.l1 - was1) < 1.5) steady++; else steady = 0; was0 = eyes.l0; was1 = eyes.l1; lineC = eyes.lx;
        if (!measured && drawnT > 0 && steady >= 4 && t > doneT + 0.03 && !(eyes.ball && Math.abs(eyes.y - eyes.ly) < 22 * f)) {      // where is it really? The next one is drawn accordingly
            measured = true; double e = eyes.lx - wantC, half = (eyes.l1 - eyes.l0) / 2; if (Math.abs(e) < 24 * f) { shifts++; shift = Math.max(-24 * f, Math.min(24 * f, shift + (shifts == 1 ? 0.9 : 0.4) * e)); } note(t, String.format(Locale.US, "line from %.0f to %.0f at %.0f: %+.1f beside the wanted place, half length %.0f (wanted %.0f)", eyes.l0 / f, eyes.l1 / f, eyes.ly / f, e / f, half / f, wantHalf / f));
        }
    }
    private void plan(double t, double now) {
        if (!known || t - lastSeen > 1.8) { state = "watching the ball"; return; } double left = landT - now; state = String.format(Locale.US, "lands in %.2f s at %.0f", Math.max(0, left), landX / f);
        double d0 = t - T[from & (N - 1)], high = lineY - UNDER * f - yAt(t), ds = t - tRef; if (left > AHEAD || left < 0.10 || n - from < 6 || d0 < 0.13 && left > 0.33 || high < 34 * f && !falling && fv + g * ds < 0) return;
        boolean there = eyes.line && steady >= 2; if (drawnT > 0) {
            if (now < doneT + 0.085 || eyes.line && steady < 2 && now < doneT + 0.20) return; if (there && Math.abs(landX - eyes.lx) < Math.max(12 * f, (eyes.l1 - eyes.l0) / 2 - 16 * f)) return; if (tries >= 4 || left < 0.13) return; again++; note(t, there ? String.format(Locale.US, "the line is in the wrong place (%.0f, the ball comes down at %.0f): once more", eyes.lx / f, landX / f) : "no line to be seen: once more");
        } else if (there && Math.abs(landX - eyes.lx) < (eyes.l1 - eyes.l0) / 2 - 16 * f && steady > 8) return;                                // there is a good one already
        // into the red middle; only a little beside it, so that the ball comes back towards the middle of the picture, and clearly beside it near a wall
        double far = landX - w / 2.0, edge = 0.29 * w, off = Math.abs(far) < edge ? Math.max(-6 * f, Math.min(6 * f, -0.06 * far)) : -Math.signum(far) * Math.min(40 * f, 10 * f + 0.4 * (Math.abs(far) - edge));
        double c = landX - off, L = 6 * f, R = w - 1 - 6 * f, half = Math.min(70 * f, Math.min(c - L, R - c)); if (half < 30 * f) { half = 30 * f; c = Math.max(L + half, Math.min(R - half, c)); }
        wantC = c; wantHalf = half; x0 = c - half - shift; x1 = c + half - shift; x0 = Math.max(3 * f, x0); x1 = Math.min(w - 4 * f, x1); if (x1 - x0 < 40 * f) { if (x0 < w / 2.0) x1 = x0 + 40 * f; else x0 = x1 - 40 * f; } y0 = lineY; draw = true; drawMs = left > 0.3 ? 70 : 45; drawnT = now; doneT = now + drawMs / 1000.0; tries++; lines++; measured = false; steady = 0;
    }

    void over(double t, String why) { if (phase == OVER) return; phase = OVER; state = "over"; note(t, summary(why)); }
    private String summary(String why) { return String.format(Locale.US, "OVER (%s): %d bounces, %d of them in the red middle, worst %+.0f beside it, %d lines, %d drawn again, lines come out %+.1f beside the finger, %d hangs, times ±%.1f ms", why, bounces, red, worst, lines, again, shift / f, hangs, Math.sqrt(late) * 1000); }
    String line() { return phase != PLAY ? state : String.format(Locale.US, "%d bounces · %s · %d in the red", bounces, state, red); }
    double getShift() { return shift / f; } void setShift(double v, int k) { shift = v * f; shifts = k; }

    // ---------- for the debug zip ----------
    private static final int FR = 8000; private final float[][] fr = new float[FR][]; private int frN = 0;
    private void frame(double t, double now) { float[] q = fr[frN % FR]; if (q == null) q = fr[frN % FR] = new float[9]; frN++; q[0] = (float) (t - since); q[1] = (float) ((now - t) * 1000); q[2] = eyes.ball ? (float) eyes.x : -1; q[3] = eyes.ball ? (float) eyes.y : -1; q[4] = eyes.line ? (float) eyes.l0 : -1; q[5] = eyes.line ? (float) eyes.l1 : -1; q[6] = eyes.line ? (float) eyes.ly : -1; q[7] = known ? (float) landX : -1; q[8] = known ? (float) (landT - since) : -1; }
    String logText() { StringBuilder b = new StringBuilder(log); b.append(summary("now")).append("\npicture, age ms, ball x, y, line from, to, at, comes down at x, when\n"); for (int i = Math.max(0, frN - FR + 1); i < frN; i++) { float[] q = fr[i % FR]; b.append(String.format(Locale.US, "%.4f,%.1f,%.2f,%.2f,%.1f,%.1f,%.1f,%.1f,%.3f\n", q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7], q[8])); } return b.toString(); }
}
