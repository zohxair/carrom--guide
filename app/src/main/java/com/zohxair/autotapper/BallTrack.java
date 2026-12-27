package com.zohxair.autotapper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Ballracer: the track, how the ball moves, and what every state of the ball is worth.
 *
 * Everything was measured in a filmed practice race. The little map in the corner is true to scale, so all lengths are points of that map (1/3 of a
 * pixel on the filmed iPhone): one lap is 651 long, the road 26 wide. The stick pushes the ball with 95 per second squared in its direction, and the ball
 * loses 35 % of its speed per second. The three tight bends have a rail on the outside; there the ball bounces back with half of its speed.
 * The asset ballracer.bin holds two tables with the seconds that are left to the finish for every place, offset and speed. They were worked out backwards
 * from the finish line on a computer: table 0 uses the rails at any speed, table 1 only touches them as gently as the player in the film did.
 */
final class BallTrack {
    static final double A = 95, C = 0.35, E = 0.5, MU = 0.3, EDGE = 11.0, PENALTY = 0.01;
    static int NC, NS, NX, ND, NT, NN; static double DS, LEN, START; static double[] cx, cy, tx, ty, rail; static double D0, DSP, T0, TS, N0, NSP, SSP;
    static short[][] V; static double[] plus; static volatile boolean ready;

    static synchronized void load(InputStream in) throws java.io.IOException {
        if (ready) return; ByteArrayOutputStream o = new ByteArrayOutputStream(6_000_000); byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); ByteBuffer f = ByteBuffer.wrap(o.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        if (f.getInt() != 0x4c4c4142 || f.getInt() != 1) throw new java.io.IOException("wrong track file");
        NC = f.getInt(); DS = f.getFloat(); double fin = f.getFloat(); f.getFloat(); LEN = DS * NC; START = LEN - fin; cx = row(f); cy = row(f); tx = row(f); ty = row(f); rail = row(f);
        NS = f.getInt(); NX = f.getInt(); ND = f.getInt(); NT = f.getInt(); NN = f.getInt(); D0 = f.getFloat(); DSP = f.getFloat(); T0 = f.getFloat(); TS = f.getFloat(); N0 = f.getFloat(); NSP = f.getFloat(); SSP = LEN / NS;
        int k = f.getInt(), all = (NS + NX + 1) * ND * NT * NN; V = new short[k][all]; plus = new double[k]; for (int i = 0; i < k; i++) { f.asShortBuffer().get(V[i]); f.position(f.position() + 2 * all); }
        for (int i = 0; i < k; i++) { double[] q = new double[245]; int c = 0; int it = (int) ((85 - T0) / TS); for (int d = ND / 2 - 3; d <= ND / 2 + 3; d++) for (int t = it - 2; t <= it + 2; t++) for (int m = 0; m < 5; m++) { int nn = (int) (-N0 / NSP) - 2 + m; q[c++] = v(i, -NX + 1, d, t, nn) - v(i, NS - NX + 1, d, t, nn); } double[] r = java.util.Arrays.copyOf(q, c); java.util.Arrays.sort(r); plus[i] = r[c / 2]; }
        ready = true;
    }
    private static double[] row(ByteBuffer f) { double[] r = new double[NC]; for (int i = 0; i < NC; i++) r[i] = f.getFloat(); return r; }
    private static double v(int tab, int s, int d, int t, int n) { return (V[tab][(((s + NX) * ND + d) * NT + t) * NN + n] & 0xffff) * 0.00025; }

    /** Nearest point of the middle line, looking around k; k < 0: everywhere. */
    static int near(double x, double y, int k) {
        if (k < 0) { double m = 1e18; k = 0; for (int i = 0; i < NC; i++) { double a = x - cx[i], b = y - cy[i], d = a * a + b * b; if (d < m) { m = d; k = i; } } return k; }
        double a = x - cx[k], b = y - cy[k], m = a * a + b * b; final int w = NC - 1;
        while (true) { int p = (k + 1) & w, q = (k - 1) & w; double ua = x - cx[p], ub = y - cy[p], u = ua * ua + ub * ub, va = x - cx[q], vb = y - cy[q], v = va * va + vb * vb; if (u < m && u <= v) { m = u; k = p; } else if (v < m) { m = v; k = q; } else return k; }
    }
    static double off(double x, double y, int k) { return -(x - cx[k]) * ty[k] + (y - cy[k]) * tx[k]; }             // to the right of the middle line
    static double along(double x, double y, int k) { return k * DS + (x - cx[k]) * tx[k] + (y - cy[k]) * ty[k]; }

    /** A ball that can be run ahead. lap: -1 in the first lap, 0 in the second, 1 after the finish. */
    static final class Ball {
        double x, y, vx, vy, hit; int k, lap, hits; boolean fell;
        void set(Ball b) { x = b.x; y = b.y; vx = b.vx; vy = b.vy; k = b.k; lap = b.lap; hit = b.hit; hits = b.hits; fell = b.fell; }
        /** One small step h with the stick at (ux, uy); eh, gh: what drag leaves of the speed, and of a push. */
        void step(double ux, double uy, double h, double eh, double gh, double a, double edge) {
            double wx = vx * eh + a * ux * gh, wy = vy * eh + a * uy * gh; x += (vx + wx) * 0.5 * h; y += (vy + wy) * 0.5 * h; vx = wx; vy = wy; int kb = k; k = near(x, y, k);
            if (kb > NC * 3 / 4 && k < NC / 4) lap++; else if (kb < NC / 4 && k > NC * 3 / 4) lap--;
            double d = BallTrack.off(x, y, k), lim = d < 0 ? rail[k] : 0;
            if (lim > 0) {
                if (-d > lim) {
                    if (-d > lim + 3) { fell = true; return; } double nx = -ty[k], ny = tx[k], vn = -(vx * nx + vy * ny), vt = vx * tx[k] + vy * ty[k]; x -= (d + lim) * nx; y -= (d + lim) * ny;
                    if (vn > 0) { double dv = (1 + E) * vn, q = vt > 0 ? Math.max(0, vt - MU * dv) : Math.min(0, vt + MU * dv), back = E * vn; vx = back * nx + q * tx[k]; vy = back * ny + q * ty[k]; hit = Math.max(hit, vn); hits++; }
                }
            } else if (Math.abs(d) > edge) fell = true;
        }
        double place() { return lap * LEN + along(x, y, k); }
        double off() { return BallTrack.off(x, y, k); }
        /** Seconds left to the finish. */
        double left(int tab) {
            double s = lap * LEN + along(x, y, k), p = 0; if (lap > 0) return 0; if (s < -NX * SSP) { s += LEN; p = plus[tab]; }
            double fs = s / SSP + NX, fd = (off() - D0) / DSP, ft = (vx * tx[k] + vy * ty[k] - T0) / TS, fn = (-vx * ty[k] + vy * tx[k] - N0) / NSP; int is = (int) fs, id = (int) fd, it = (int) ft, in = (int) fn;
            if (fs < 0) { fs = is = 0; } if (is > NS + NX - 1) is = NS + NX - 1; fs -= is; if (fd < 0) { fd = id = 0; } if (id > ND - 2) id = ND - 2; fd -= id; if (fd > 1) fd = 1; if (ft < 0) { ft = it = 0; } if (it > NT - 2) it = NT - 2; ft -= it; if (ft > 1) ft = 1; if (fn < 0) { fn = in = 0; } if (in > NN - 2) in = NN - 2; fn -= in; if (fn > 1) fn = 1;
            short[] v = V[tab]; int a = ((is * ND + id) * NT + it) * NN + in, st = NN, sd = NT * NN, ss = ND * sd; double g = 1 - fn;
            double r = (1 - fs) * ((1 - fd) * ((1 - ft) * two(v, a, g, fn) + ft * two(v, a + st, g, fn)) + fd * ((1 - ft) * two(v, a + sd, g, fn) + ft * two(v, a + sd + st, g, fn)));
            a += ss; r += fs * ((1 - fd) * ((1 - ft) * two(v, a, g, fn) + ft * two(v, a + st, g, fn)) + fd * ((1 - ft) * two(v, a + sd, g, fn) + ft * two(v, a + sd + st, g, fn))); return r * 0.00025 + p;
        }
        private static double two(short[] v, int a, double g, double f) { return (v[a] & 0xffff) * g + (v[a + 1] & 0xffff) * f; }
    }

    // ---------- where to push next ----------
    static final int N1 = 48, N2 = 24, SUB = 4; static double DT = 0.07; static double GENTLE = 38; private static final double[] U1 = new double[N1], W1 = new double[N1], U2 = new double[N2], W2 = new double[N2];
    static { for (int i = 0; i < N1; i++) { U1[i] = Math.cos(2 * Math.PI * i / N1); W1[i] = Math.sin(2 * Math.PI * i / N1); } for (int i = 0; i < N2; i++) { U2[i] = Math.cos(2 * Math.PI * i / N2); W2[i] = Math.sin(2 * Math.PI * i / N2); } }
    /** Tries all directions for the next 70 ms, each with all directions for the 70 ms after that, and looks up what the end is worth. */
    static final class Planner {
        private final Ball a = new Ball(), b = new Ball(); double ux, uy, best; private final double[] val = new double[N1];
        private double run(Ball z, double u, double w, double h, double eh, double gh, double g, int tab) {
            z.hit = 0; z.hits = 0; for (int j = 0; j < SUB; j++) { z.step(u, w, h, eh, gh, g, EDGE); if (z.fell) return 1e3; if (z.lap > 0) { double v = z.vx * tx[z.k] + z.vy * ty[z.k], over = along(z.x, z.y, z.k) / Math.max(5, v); return (j + 1) * h - Math.max(0, Math.min(h, over)) + cost(z, tab); } } return SUB * h + cost(z, tab);
        }
        private static double cost(Ball z, int tab) { if (z.hits == 0) return 0; double o = tab == 1 ? Math.max(0, z.hit - GENTLE) : 0; return PENALTY + 0.004 * o * o; }
        private double one(Ball from, double u, double w, double h, double eh, double gh, double g, int tab) {
            a.set(from); a.fell = false; double t = run(a, u, w, h, eh, gh, g, tab); if (t > 1e2 || a.lap > 0) return t; double m = 1e9;
            for (int i = 0; i < N2; i++) { b.set(a); double q = run(b, U2[i], W2[i], h, eh, gh, g, tab); if (q < 1e2 && b.lap <= 0) q += b.left(tab); if (q < m) m = q; } return t + m;
        }
        /** Best direction from this state; result in ux, uy and best (seconds to the finish). */
        void plan(Ball from, int tab, double gain, double oldX, double oldY) {
            double h = DT / SUB, eh = Math.exp(-C * h), gh = (1 - eh) / C, g = A * gain; int m = 0; for (int i = 0; i < N1; i++) { val[i] = one(from, U1[i], W1[i], h, eh, gh, g, tab) + 0.0006 * (1 - U1[i] * oldX - W1[i] * oldY); if (val[i] < val[m]) m = i; }
            double l = val[(m + N1 - 1) % N1], r = val[(m + 1) % N1], c = val[m], q = l + r - 2 * c, f = q > 1e-6 && l < 1e2 && r < 1e2 ? Math.max(-0.5, Math.min(0.5, (l - r) / (2 * q))) : 0, an = 2 * Math.PI * (m + f) / N1; ux = Math.cos(an); uy = Math.sin(an); best = c;
        }
    }
}
