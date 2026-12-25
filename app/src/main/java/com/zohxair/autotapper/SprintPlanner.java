package com.zohxair.autotapper;

/**
 * Plans the drive for Apex Sprint by differential dynamic programming: the best way on for the next second or so, in steps of a thirtieth of a
 * second, improved a little on every decision. Every cost is in seconds of the second lap. What lies behind the horizon is taken from the same
 * calculation done once for the whole race ({@link #whole}): the best drive and what any deviation from it costs.
 * State: 0 place, 1 offset, 2 angle, 3 slip, 4 steering, 5 speed, 6 cost so far.
 */
final class SprintPlanner {
    static double LIM1 = 3.9, LIM2 = 4.3, WB = 5, RU = 0.01, UM = 0.94, CSW = 0; static final double T = 1 / 60.0; static final int V5 = 5, SLOTS = 10; static int MAXC = 2, MINS = 2;
    private final int n; private final SprintPlanner far; private double[][] X, Y; private double[] U, UY; private final double[] ff, tmp = new double[7], f0 = new double[7], f1 = new double[7], xx = new double[7], xV = new double[7]; private double[][] fb; private final double[][] vx, A = new double[7][6]; private final double[][][] vxx; private final double[] Bu = new double[7];
    private double eoff, eon, eg, gk = SprintTrack.GR, kq = 1, dt0, off0, on0, eg0; private int k0; double cost, mu, gain, tG = -1; private double h1 = 2 * T, eg1; boolean fresh;

    /** The plan for the whole race keeps a little steering in hand, so that being late somewhere can still be put right. */
    private final double um;
    SprintPlanner(int n, SprintPlanner far) { this.n = n; this.far = far; um = far == null ? UM : 1; X = new double[n + 1][7]; Y = new double[n + 1][7]; U = new double[n]; UY = new double[n]; ff = new double[n]; fb = new double[n][6]; vx = new double[n + 1][6]; vxx = new double[n + 1][6][6]; quick(1); eg1 = eg; }
    private void quick(double k) { kq = k; eoff = 1 - Math.exp(-SprintTrack.KOFF * kq * T); eon = 1 - Math.exp(-SprintTrack.KON * kq * T); gk = SprintTrack.GR * kq; eg = 1 - Math.exp(-gk * T); }

    /**
     * Driving too far out, in seconds lost per second. Measured in the first recording with the camera worked out for 304 pictures: the asphalt ends
     * 4.52 m from the middle line of the map everywhere (within 6 cm), the car is slowed down from 4.7 m on, the walls stop it at about 5 m.
     */
    private static double edge(double s, double d) { if (s > 2 * SprintTrack.LEN) return 0; double o = Math.abs(d) - (s < SprintTrack.LEN ? LIM1 : LIM2); if (o <= 0) return 0; double k = Math.abs(d) - KERB; return WB * o * o + (k > 0 ? 20 * k * k : 0); }
    /** How quickly that grows (second derivative). */
    private static double bend(double s, double d) { if (s > 2 * SprintTrack.LEN || Math.abs(d) <= (s < SprintTrack.LEN ? LIM1 : LIM2)) return 0; return 2 * WB + (Math.abs(d) > KERB ? 40 : 0); } static double KERB = 4.7, HOLD = 0.05, HOLDA = 0;
    /** Top speed, with the corner rounded off (over half a metre per second) so that the plan can feel its way there. */
    private static double cap(double w) { double q = w - SprintTrack.VM + ROUND; return q <= 0 ? w : q < 2 * ROUND ? w - q * q / (4 * ROUND) : SprintTrack.VM; } static double ROUND = 0.25, MU0 = 1e-3;
    /** A short time dt; u between -1 and 1 is the share of it a button is held. */
    private void slot(double[] x, double u, double[] o, double T, double eg) {
        double s = x[0], d = x[1], al = x[2], be = x[3], sg = x[4], v = x[5], a = Math.abs(u), r = a * SprintTrack.KON + (1 - a) * SprintTrack.KOFF, q = r * kq * T, E = q * (1 - q / 2 * (1 - q / 3 * (1 - q / 4))), S = sg + (SprintTrack.KON * u / r - sg) * E, M = (sg + S) / 2, B = be * (1 - eg) + SprintTrack.W * M * eg / gk, dp = SprintTrack.W * M * T + be - B;
        double W = v + (SprintTrack.A0 - SprintTrack.loss(v) * M * M) * T; W = cap(W); if (W < 1) W = 1; double mv = (v + W) / 2, c0 = SprintTrack.kappa(s), a2 = al * al, s0 = mv * (1 - a2 / 2) / Math.max(0.3, 1 - c0 * d), kp = SprintTrack.kappa(s + s0 * T / 2), ah = al + (dp - kp * s0 * T) / 2, dh = d + mv * (ah + al) / 4 * T, h2 = ah * ah, sd = mv * (1 - h2 / 2 + h2 * h2 / 24) / Math.max(0.3, 1 - kp * dh), L = al + dp - kp * sd * T, am = (al + L) / 2, D = d + mv * (am - am * am * am / 6) * T;
        if (L > 1.2) L = 1.2; if (L < -1.2) L = -1.2; if (D > 9) D = 9; if (D < -9) D = -9; o[6] = x[6] + (SprintTrack.clock(s + sd * T / 2) + edge(s, D) + RU * (u - sg) * (u - sg)) * T; o[0] = s + sd * T; o[1] = D; o[2] = L; o[3] = B; o[4] = S; o[5] = W;
    }
    /** Step k: a thirtieth of a second, only the first one is what is left until the next point of the time grid. */
    private void two(int k, double[] x, double u, double[] o) { if (k == 0) { slot(x, u, tmp, h1 / 2, eg1); slot(tmp, u, o, h1 / 2, eg1); } else { slot(x, u, tmp, T, eg); slot(tmp, u, o, T, eg); } }

    // ---------- the whole race ----------
    private int[] byMetre;
    /** The best drive for the whole race, starting from a rough one. */
    static SprintPlanner whole(SprintTrack.Plan p, int rounds) {
        SprintPlanner w = new SprintPlanner(740, null); double[] x = w.X[0]; x[1] = -0.05; x[5] = 12.2;
        for (int k = 0; k < w.n; k++) { x = w.X[k]; int i = Math.max(0, Math.min(p.n - 1, (int) Math.round(x[0] / SprintTrack.Plan.DS))); double[] K = p.K[Math.min(i, p.n - 2)]; double u = p.u[i] - K[0] * (x[1] - p.d[i]) - K[1] * (x[2] - p.al[i]) - K[2] * (x[3] - p.be[i]) - K[3] * (x[4] - p.sg[i]); w.U[k] = Math.max(-UM, Math.min(UM, u)); w.two(1, x, w.U[k], w.X[k + 1]); }
        w.h1 = 2 * T; w.eg1 = w.eg; w.cost = w.X[w.n][6]; w.improve(rounds); w.mu = 0; w.back(); w.byMetre = new int[820]; int k = 0; for (int m = 0; m < 820; m++) { while (k < w.n - 1 && w.X[k + 1][0] <= m) k++; w.byMetre[m] = k; } return w;
    }
    double[] at(double s) { int k = index(s); double[] a = X[k], b = X[k + 1], r = new double[7]; double f = (s - a[0]) / Math.max(0.01, b[0] - a[0]); for (int i = 0; i < 7; i++) r[i] = a[i] + (b[i] - a[i]) * f; return r; }
    private int index(double s) { int k = byMetre[Math.max(0, Math.min(819, (int) s))]; while (k < n - 1 && X[k + 1][0] <= s) k++; return k; }
    /** Seconds still to come from any state (exact on the best drive, second order around it). */
    private double value(double[] x) { if (x[0] > 2 * SprintTrack.LEN + 1.2) return 0; int k = index(x[0]); double f = (x[0] - X[k][0]) / Math.max(0.01, X[k + 1][0] - X[k][0]); if (f < 0) f = 0; return (1 - f) * quad(k, x) + f * quad(k + 1, x); }
    private double quad(int k, double[] x) {
        double[] z = X[k], g = vx[k]; double[][] V = vxx[k]; double a0 = x[0] - z[0], a1 = x[1] - z[1], a2 = x[2] - z[2], a3 = x[3] - z[3], a4 = x[4] - z[4], a5 = x[5] - z[5];
        return cost - z[6] + g[0] * a0 + g[1] * a1 + g[2] * a2 + g[3] * a3 + g[4] * a4 + g[5] * a5 + 0.5 * (V[0][0] * a0 * a0 + V[1][1] * a1 * a1 + V[2][2] * a2 * a2 + V[3][3] * a3 * a3 + V[4][4] * a4 * a4 + V[5][5] * a5 * a5) + a0 * (V[0][1] * a1 + V[0][2] * a2 + V[0][3] * a3 + V[0][4] * a4 + V[0][5] * a5) + a1 * (V[1][2] * a2 + V[1][3] * a3 + V[1][4] * a4 + V[1][5] * a5) + a2 * (V[2][3] * a3 + V[2][4] * a4 + V[2][5] * a5) + a3 * (V[3][4] * a4 + V[3][5] * a5) + a4 * V[4][5] * a5;
    }

    // ---------- the next second ----------
    private double toGo(double[] x) { return far == null ? 0 : far.value(x); }
    private double drive(double al, int from) {
        for (int k = 0; k < n; k++) { double u = U[k] + al * ff[k]; if (k >= from) { double[] K = fb[k], a = Y[k], b = X[k]; for (int i = 0; i < 6; i++) u += K[i] * (a[i] - b[i]); } UY[k] = Math.max(-um, Math.min(um, u)); two(k, Y[k], UY[k], Y[k + 1]); }
        return Y[n][6] + toGo(Y[n]);
    }
    private void swap() { double[][] w = X; X = Y; Y = w; double[] v = U; U = UY; UY = v; }
    private void improve(int rounds) {
        for (int r = 0; r < rounds; r++) {
            back(); boolean ok = false; System.arraycopy(X[0], 0, Y[0], 0, 7); double was = cost;
            for (double al = 1; al > 0.1; al *= 0.4) { double c = drive(al, 0); if (c < cost - 1e-7) { if (al < 0.5) mu = Math.max(2 * mu, MU0); else mu = mu < MU0 ? 0 : mu * 0.3; cost = c; swap(); ok = true; break; } }
            if (!ok) { if (mu > 1e4) break; mu = Math.max(5 * mu, MU0); } else if (n > 100 && was - cost < 1e-6 && mu < 1e-2) break;
        }
        double keep = mu; mu = 0; back(); mu = keep;
    }
    /** The control the best drive uses there, corrected for being somewhere else. */
    private double wish(double[] x) { int k = far.index(Math.max(0, x[0])); double u = far.U[k]; double[] K = far.fb[k], z = far.X[k]; for (int i = 1; i < 6; i++) u += K[i] * (x[i] - z[i]); return Math.max(-um, Math.min(um, u)); }
    /** Plans on from this state, which the car will have at time t. */
    void ahead(double t, double s, double d, double al, double be, double sg, double v, double quick, int rounds) {
        double h = 2 * T; if (Math.abs(quick - kq) > 0.01) quick(quick);
        if (tG < 0 || t < tG - 0.03 || t - tG > 0.3) {
            tG = t; h1 = h; eg1 = eg; mu = 0; rounds = Math.max(rounds, 25); double[] x = X[0]; put(x, s, d, al, be, sg, v); for (int k = 0; k < n; k++) { U[k] = wish(X[k]); two(k, X[k], U[k], X[k + 1]); } cost = X[n][6] + toGo(X[n]);
        } else {
            while (t > tG + h - 0.002) {                                         // on to the next point of the grid
                double[] x0 = X[0], k0 = fb[0]; for (int k = 0; k < n; k++) X[k] = X[k + 1]; X[n] = x0; for (int k = 0; k < n - 1; k++) { U[k] = U[k + 1]; fb[k] = fb[k + 1]; } fb[n - 1] = k0; java.util.Arrays.fill(k0, 0); U[n - 1] = wish(X[n - 1]); two(1, X[n - 1], U[n - 1], X[n]); tG += h;
            }
            h1 = tG + h - t; eg1 = 1 - Math.exp(-gk * h1 / 2); put(Y[0], s, d, al, be, sg, v); cost = drive(0, 1); swap();
        }
        improve(rounds); if (!(cost < 1e5)) tG = -1;
    }
    private static void put(double[] x, double s, double d, double al, double be, double sg, double v) { x[0] = s; x[1] = d; x[2] = al; x[3] = be; x[4] = sg; x[5] = v; x[6] = 0; }

    private final double[][] VA = new double[6][6], Q = new double[6][6]; /** What counts as far from the last drive, when a step has to be made smaller. */ private static final double[] NEAR = {0.01, 1, 30, 10, 1, 0.01}; private final double[] reg = new double[6], vb = new double[6], qux = new double[6], qx = new double[6];
    /** Backwards through the drive: what a small change of the state is worth at every step, and what to do about it. */
    private void back() {
        final double e = 1e-5; double[] end = X[n], g = vx[n]; double[][] V = vxx[n]; for (double[] r : V) java.util.Arrays.fill(r, 0); java.util.Arrays.fill(g, 0);
        if (far != null && end[0] < 2 * SprintTrack.LEN + 1.2) { double c0 = toGo(end); System.arraycopy(end, 0, xx, 0, 7); for (int i = 0; i < 6; i++) { xx[i] += e; g[i] = (toGo(xx) - c0) / e; xx[i] = end[i]; } int k = far.index(end[0]); double f = Math.max(0, Math.min(1, (end[0] - far.X[k][0]) / Math.max(0.01, far.X[k + 1][0] - far.X[k][0]))); for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) V[i][j] = (1 - f) * far.vxx[k][i][j] + f * far.vxx[k + 1][i][j]; }
        gain = 0;
        for (int k = n - 1; k >= 0; k--) {
            double[] x = X[k]; double u = U[k], h = k == 0 ? h1 : 2 * T; double[] nx = vx[k + 1]; V = vxx[k + 1]; System.arraycopy(x, 0, xx, 0, 6); xx[6] = 0; two(k, xx, u, f0); for (int i = 0; i < 6; i++) { xx[i] += e; two(k, xx, u, f1); for (int j = 0; j < 7; j++) A[j][i] = (f1[j] - f0[j]) / e; xx[i] = x[i]; } double eu = u > 0 ? -e : e; two(k, xx, u + eu, f1); for (int j = 0; j < 7; j++) Bu[j] = (f1[j] - f0[j]) / eu;
            double qu = Bu[6], quu = 2 * RU * h; for (int i = 0; i < 6; i++) { double a = 0, b = 0; for (int j = 0; j < 6; j++) { a += A[j][i] * nx[j]; b += V[i][j] * Bu[j]; } qx[i] = A[6][i] + a; vb[i] = b; qu += Bu[i] * nx[i]; } for (int i = 0; i < 6; i++) quu += Bu[i] * vb[i];
            for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) { double a = 0; for (int m = 0; m < 6; m++) a += V[i][m] * A[m][j]; VA[i][j] = a; }
            for (int i = 0; i < 6; i++) for (int j = i; j < 6; j++) { double a = 0; for (int m = 0; m < 6; m++) a += A[m][i] * VA[m][j]; Q[i][j] = Q[j][i] = a; } for (int j = 0; j < 6; j++) { double a = 0; for (int m = 0; m < 6; m++) a += Bu[m] * VA[m][j]; qux[j] = a; }
            Q[1][1] += bend(X[k + 1][0], X[k + 1][1]) * h; if (far == null) { Q[1][1] += 2 * HOLD * h; Q[2][2] += 2 * HOLDA * h; }     // (always pulls back to the line a little, also where the road would still have room)
            Q[4][4] += 2 * RU * h; qux[4] -= 2 * RU * h; if (nx[5] < 0) Q[4][4] -= nx[5] * 2 * SprintTrack.loss(x[5]) * h; if (nx[0] < 0) Q[2][2] -= nx[0] * x[5] * h;
            quu = Math.max(quu, 1e-7); double qr = quu; for (int i = 0; i < 6; i++) { double m = mu * NEAR[i] * Bu[i]; qr += m * Bu[i]; for (int j = 0; j < 6; j++) reg[j] = (i == 0 ? qux[j] : reg[j]) + m * A[i][j]; } double d = -qu / qr; boolean stuck = false; if (u + d > um) { d = um - u; stuck = true; } else if (u + d < -um) { d = -um - u; stuck = true; } ff[k] = d; gain += qu * d; double[] K = fb[k]; for (int i = 0; i < 6; i++) K[i] = stuck ? 0 : -reg[i] / qr;
            double[] vv = vx[k]; double[][] R = vxx[k]; for (int i = 0; i < 6; i++) vv[i] = qx[i] + K[i] * (quu * d + qu) + qux[i] * d; for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) R[i][j] = Q[i][j] + K[i] * quu * K[j] + K[i] * qux[j] + qux[i] * K[j];
        }
        System.arraycopy(X[V5], 0, xV, 0, 7);
    }

    // ---------- press, let go or stay? ----------
    private double best0; private int bestB;
    /** Tries all ways to hold and let go over the next 170 ms (at most two changes) and adds what the end point is worth. Returns the button for now, 9 if there is no answer. */
    int decide(int button, boolean may) {
        double[] x = X[0]; k0 = h1 > T + 0.004 ? 0 : 1; dt0 = k0 == 0 ? h1 - T : h1; off0 = 1 - Math.exp(-SprintTrack.KOFF * kq * dt0); on0 = 1 - Math.exp(-SprintTrack.KON * kq * dt0); eg0 = 1 - Math.exp(-gk * dt0);     // the pieces end on the time grid of the plan
        best0 = 1e18; bestB = button; search(k0, x[0], x[1], x[2], x[3], x[4], x[5], button, 0, may ? 9 : 0, 0, button); return best0 < 1e17 ? bestB : 9;
    }
    private void search(int k, double s, double d, double al, double be, double sg, double v, int b, int changes, int since, double cost, int first) {
        if (k == SLOTS) {
            double[] g = vx[V5]; double[][] V = vxx[V5]; double a0 = s - xV[0], a1 = d - xV[1], a2 = al - xV[2], a3 = be - xV[3], a4 = sg - xV[4], a5 = v - xV[5];
            cost += g[0] * a0 + g[1] * a1 + g[2] * a2 + g[3] * a3 + g[4] * a4 + g[5] * a5 + 0.5 * (V[0][0] * a0 * a0 + V[1][1] * a1 * a1 + V[2][2] * a2 * a2 + V[3][3] * a3 * a3 + V[4][4] * a4 * a4 + V[5][5] * a5 * a5) + a0 * (V[0][1] * a1 + V[0][2] * a2 + V[0][3] * a3 + V[0][4] * a4 + V[0][5] * a5) + a1 * (V[1][2] * a2 + V[1][3] * a3 + V[1][4] * a4 + V[1][5] * a5) + a2 * (V[2][3] * a3 + V[2][4] * a4 + V[2][5] * a5) + a3 * (V[3][4] * a4 + V[3][5] * a5) + a4 * V[4][5] * a5;
            if (cost < best0) { best0 = cost; bestB = first; } return;
        }
        double dt = k == k0 ? dt0 : T, gg = k == k0 ? eg0 : eg;
        for (int o = 0; o < 3; o++) {
            int n = o == 0 ? b : o == 1 ? (b == 0 ? -1 : 0) : (b == 1 ? -1 : 1); boolean sw = n != b; if (sw && (changes >= MAXC || since < MINS)) continue;
            double S = sg + (n - sg) * (n == 0 ? k == k0 ? off0 : eoff : k == k0 ? on0 : eon), M = (sg + S) / 2, B = be * (1 - gg) + SprintTrack.W * M * gg / gk, dp = SprintTrack.W * M * dt + be - B, W = Math.max(1, cap(v + (SprintTrack.A0 - SprintTrack.loss(v) * M * M) * dt)), mv = (v + W) / 2, c0 = SprintTrack.kappa(s), a2 = al * al, s0 = mv * (1 - a2 / 2) / Math.max(0.3, 1 - c0 * d), kp = SprintTrack.kappa(s + s0 * dt / 2), ah = al + (dp - kp * s0 * dt) / 2, dh = d + mv * (ah + al) / 4 * dt, h2 = ah * ah, sd = mv * (1 - h2 / 2 + h2 * h2 / 24) / Math.max(0.3, 1 - kp * dh), L = al + dp - kp * sd * dt, am = (al + L) / 2, D = d + mv * (am - am * am * am / 6) * dt;
            search(k + 1, s + sd * dt, D, L, B, S, W, n, sw ? changes + 1 : changes, sw ? 1 : since + 1, cost + (SprintTrack.clock(s + sd * dt / 2) + edge(s, D)) * dt + (sw ? CSW * (k == k0 ? 1.15 : 1) : 0), k == k0 ? n : first);
        }
    }
    double wide() { double m = 0; for (double[] x : X) if (x[0] < 2 * SprintTrack.LEN) m = Math.max(m, Math.abs(x[1])); return m; }
}
