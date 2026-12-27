package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Tries out shortcuts of Ballracer in a practice race and writes down what happens. First it rolls back over the line and forward again (does the game count that as a lap?),
 * then it jumps from the lower road over the neck of the left arm onto the upper road, again and again from different places. Everything else is driven as usual.
 */
final class BallTest {
    static final int START = 0, AGAIN = 1, DRIVE = 2, RUN = 3, AIR = 4, BACK = 5, DOWN = 6; int step = START;
    /** Where the jumps leave the lower road (x), how much they point to the right, and what the stick does in the air (0 on, 1 up and right, 2 brakes at once, 3 brakes after a tenth of a second). */
static final double[][] TRY = {{100, 0.06, 3}, {95, 0.08, 0}, {104, 0.04, 2}, {92, 0.05, 3}, {98, 0.14, 1}, {100, 0.06, 2}, {96, -0.04, 3}, {102, 0.10, 0}};
    int n, landed; double ux, uy; private double since, ex, ey, dx, dy, airT, upT = -1, maxUp; private int falls; private final double t0; boolean goodLast; double best = -1;
    BallTest(double t) { t0 = since = t; }

    /** Height (y) of the edge towards the void at this x: lower road (places 425 to 485) or upper road (596 to 650). */
    private static double edge(double x, boolean upper) {
        int a = (int) ((upper ? 596 : 425) / BallTrack.DS), b = (int) ((upper ? 650 : 485) / BallTrack.DS); double q = 1e9, y = 0;
        for (int i = a; i < b; i++) { double u = BallTrack.cx[i] - 13 * BallTrack.ty[i], v = BallTrack.cy[i] + 13 * BallTrack.tx[i], d = Math.abs(u - x); if (d < q) { q = d; y = v; } } return y;
    }
    private void aim(BallBrain b, double t) { double[] q = TRY[n % TRY.length]; ex = q[0]; ey = edge(ex, false); double l = Math.hypot(q[1], 1); dx = q[1] / l; dy = -1 / l; b.note(t, String.format(Locale.US, "JUMP %d: leaves the road at %.0f %.1f, direction %+.2f, stick in the air %.0f, the other side is at y %.1f", n + 1, ex, ey, q[1], q[2], edge(ex + q[1] * (ey - edge(ex, true)), true))); }

    /** z: where the ball will be when a new command acts. True: the stick goes to ux, uy; false: the usual driving. */
    boolean steer(BallBrain b, BallTrack.Ball z, double t) {
        double s = BallTrack.along(z.x, z.y, z.k), o = z.off(), v = Math.hypot(z.vx, z.vy); if (t - t0 > 75 && step != RUN && step != AIR) return false;
        if (step == START) {
            int k = (int) (633 / BallTrack.DS); if (s > 560 && s < 639 && v > 5) { b.note(t, String.format(Locale.US, "TEST: back behind the line at %.0f, now forward over it again", s)); step = AGAIN; since = t; b.lapIs(-1); return false; }
            if (t - since > 6) { b.note(t, "TEST: did not get back over the line"); step = DRIVE; return false; } go(z, BallTrack.cx[k], BallTrack.cy[k], 6, 3.2); return true;
        }
        if (step == AGAIN) { if (s < 200 && s > 6) { b.odd = true; b.note(t, String.format(Locale.US, "TEST: over the line forward again, %.2f s after turning round", t - since)); step = DRIVE; b.lapIs(-1); } return false; }
        if (step == DRIVE) { if (n < TRY.length && s > 372 && s < 402 && Math.abs(o) < 11) { step = RUN; since = t; falls = b.falls; aim(b, t); } else return false; }
        if (step == BACK) {
            if (Math.hypot(z.x - 96.5, z.y - 186) < 7 && v < 22 || t - since > 5) { step = RUN; since = t; falls = b.falls; aim(b, t); } else { go(z, z.y < 135 ? 97 : 96.5, z.y < 135 ? 150 : 186, 9, 4.6); return true; }
        }
        if (step == RUN) {
            double px = z.x - ex, py = z.y - ey, c = px * dy - py * dx, cv = z.vx * dy - z.vy * dx, w = (-60 * c - 14 * cv) / BallTrack.A; w = Math.max(-0.75, Math.min(0.75, w)); double f = Math.sqrt(1 - w * w); ux = f * dx + w * dy; uy = f * dy - w * dx;
            if (px * dx + py * dy > 1) { step = AIR; airT = t; upT = -1; maxUp = -1e9; maxY = 999; b.note(t, String.format(Locale.US, "JUMP %d: over the edge at %.1f %.1f with speed %.0f (%+.0f %+.0f)", n + 1, z.x, z.y, v, z.vx, z.vy)); b.odd = true; }
            else if (t - since > 5 || b.falls > falls) { b.note(t, String.format(Locale.US, "JUMP %d: did not get to the edge", n + 1)); n++; step = BACK; since = t; } return true;
        }
        if (step == AIR || step == DOWN) {
            double x = b.lastX, y = b.lastY; int k = BallTrack.near(x, y, -1); double p = BallTrack.along(x, y, k), q = BallTrack.off(x, y, k);
            if (b.falls > falls) { // the picture went dark: where does the game put the ball back?
                if (!b.back) return true; falls = b.falls; boolean up = p > 590; b.note(t, String.format(Locale.US, "JUMP %d %s: got as far as y %.1f, %.1f beyond the edge of the upper road; the game put it back at place %.0f%s", n + 1, step == DOWN ? "FELL AGAIN" : "FAILED", maxY, maxUp, p, up ? " = ON THE UPPER ROAD" : "")); if (up) landed++; n++;
                step = n < TRY.length && !up && p > 375 && p < 480 ? BACK : DRIVE; since = t; if (n >= TRY.length) b.note(t, "TEST: all jumps tried, " + landed + " reached the upper road"); if (step == DRIVE) { b.onRoad(k); return false; } return steer(b, z, t); }
            if (p > 590) { if (maxUp < -1e8 || 13 - q > maxUp) { maxUp = 13 - q; maxY = y; } } else if (maxUp < -1e8) maxY = Math.min(maxY, y);
            if (step == AIR && p > 590 && Math.abs(q) < 12.4) { step = DOWN; upT = t; b.odd = true; b.note(t, String.format(Locale.US, "JUMP %d REACHES THE UPPER ROAD: %.2f s after the edge at place %.0f, offset %+.1f, speed %.0f (%+.0f %+.0f)", n + 1, t - airT, p, q, v, z.vx, z.vy)); b.onRoad(k); }
            if (step == DOWN) { if (t - upT > 1.0) { landed++; b.note(t, String.format(Locale.US, "JUMP %d LANDED AND STAYED: now at place %.0f, offset %+.1f, speed %.0f", n + 1, p, q, v)); b.odd = true; n++; step = DRIVE; } return false; }
            if (t - airT > 1.3 && Math.abs(q) < 11) { b.note(t, String.format(Locale.US, "JUMP %d: back on the road at place %.0f", n + 1, p)); n++; step = n < TRY.length && p > 375 && p < 480 ? BACK : DRIVE; since = t; b.onRoad(k); return false; }
            int a = (int) TRY[n % TRY.length][2]; if (a == 3) a = t - airT > 0.10 ? 2 : 0; if (a == 1) { ux = 0.6; uy = -0.8; } else if (a == 2) { ux = 0.5; uy = 0.866; } else { ux = dx; uy = dy; } return true;
        }
        return false;
    }
    private double maxY;
    /** Goes to a place and stops there. */
    private void go(BallTrack.Ball z, double x, double y, double kp, double kd) { double a = kp * (x - z.x) - kd * z.vx, c = kp * (y - z.y) - kd * z.vy, l = Math.hypot(a, c); if (l < 1e-6) { ux = 1; uy = 0; } else { ux = a / l; uy = c / l; } }
}
