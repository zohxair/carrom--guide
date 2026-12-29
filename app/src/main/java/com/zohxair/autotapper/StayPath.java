package com.zohxair.autotapper;

import java.util.Arrays;

/**
 * The way the circle goes in "Stay In". Measured in a filmed round (1400 pictures, off by 0.1 pixel): sideways it swings evenly around the middle, up and
 * down with a rhythm of its own (0.65 times as quick) that swells a little with the first one. Both swings grow slowly, all in step with one phase p:
 *   u = cu + (A + G·e)·sin p        v = cv + (1 + g·e)·( sin kp·(a1 + a3·sin p + a5·cos p) + cos kp·(a2 + a4·sin p + a6·cos p) )
 * e: seconds since the start. Rhythm and swell look as if they are drawn anew for every round, so they are worked out from what has been seen so far.
 */
final class StayPath {
    static final int Q = 12; final double[] q = new double[Q], base = new double[Q]; boolean swap; double rms = 99; int used = 0;     // swap: up and down is the even swing
    double x, y, dx, dy;                                                       // result of at(): place and its change with the phase
    private double s, c, S, C, V0;

    void set(StayPath o) { System.arraycopy(o.q, 0, q, 0, Q); System.arraycopy(o.base, 0, base, 0, Q); swap = o.swap; rms = o.rms; used = o.used; }
    /** The round that was filmed, for a picture w wide and h high. */
    void film(double w, double h) {
        double f = w / 540, A = 126.336 * f, B = 126.148 * f, b = 1.30665, m = 0.15894; swap = false;
        q[0] = (269.545 + 0.5) * f - 0.5; q[1] = -A; q[2] = -1.1118 * f; q[3] = (779.961 + 0.5) * h / 1170 - 0.5; q[4] = 0.59894 / 126.148; q[5] = 0.64953; q[6] = -B * Math.cos(b); q[7] = -B * Math.sin(b); q[8] = B * m * Math.cos(b); q[9] = B * m * Math.sin(b); q[10] = q[11] = 0; System.arraycopy(q, 0, base, 0, Q);
    }
    void at(double p, double e) {
        double k = q[5]; s = Math.sin(p); c = Math.cos(p); S = Math.sin(k * p); C = Math.cos(k * p); double A = q[1] + q[2] * e, g = 1 + q[4] * e, a = q[6] + s * q[8] + c * q[10], b = q[7] + s * q[9] + c * q[11];
        V0 = S * a + C * b; double u = q[0] + A * s, du = A * c, v = q[3] + g * V0, dv = g * (k * (C * a - S * b) + S * (c * q[8] - s * q[10]) + C * (c * q[9] - s * q[11]));
        if (swap) { x = v; dx = dv; y = u; dy = du; } else { x = u; dx = du; y = v; dy = dv; }
    }
    /** Phase of the point of the path that is closest to (X,Y), looked for near p. */
    double phase(double X, double Y, double e, double p) {
        for (int i = 0; i < 6; i++) { at(p, e); double d = ((X - x) * dx + (Y - y) * dy) / (dx * dx + dy * dy + 4); if (d > 0.35) d = 0.35; if (d < -0.35) d = -0.35; p += d; if (Math.abs(d) < 1e-7) break; } return p;
    }
    /** After at(): how far (X,Y) lies beside the path. */
    double beside(double X, double Y) { double n = Math.sqrt(dx * dx + dy * dy) + 1e-9; return ((X - x) * dy - (Y - y) * dx) / n; }

    // ---------- working out the path ----------
    static final double[] LOOSE = {3, 25, 0.6, 40, 0.004, 0.2, 200, 200, 25, 25, 25, 25}, TIGHT = {0.1, 0.3, 0.02, 0.3, 0.0002, 0.0003, 0.3, 0.3, 0.2, 0.2, 0.2, 0.2};      // how far from the assumed values they may be
    /** One step closer to the points (every point has its own phase, so only the distance beside the path counts). base: values that are assumed when the points say nothing. */
    void refine(double[] X, double[] Y, double[] E, double[] P, int n, double[] base, double[] sigma, int steps, double memory) {
        double[][] N = new double[Q][Q]; double[] b = new double[Q], J = new double[Q], sc = new double[Q]; double now = E[n - 1];
        for (int it = 0; it < steps; it++) {
            for (double[] r : N) Arrays.fill(r, 0); Arrays.fill(b, 0); double sum = 0, ws = 0; double lim = Math.max(0.35, 3 * Math.min(rms, 20));
            for (int i = 0; i < n; i++) {
                P[i] = phase(X[i], Y[i], E[i], P[i]); at(P[i], E[i]); double r = beside(X[i], Y[i]), m = Math.sqrt(dx * dx + dy * dy) + 1e-9, nu = swap ? -dx / m : dy / m, nv = swap ? dy / m : -dx / m, g = 1 + q[4] * E[i], k = q[5];
                double wt = Math.exp((E[i] - now) / memory) / (1 + r * r / (lim * lim)); sum += wt * r * r; ws += wt; wt /= 0.02;
                J[0] = nu; J[1] = nu * s; J[2] = nu * s * E[i]; J[3] = nv; J[4] = nv * E[i] * V0; J[5] = nv * g * P[i] * (C * (q[6] + s * q[8] + c * q[10]) - S * (q[7] + s * q[9] + c * q[11]));
                J[6] = nv * g * S; J[7] = nv * g * C; J[8] = nv * g * s * S; J[9] = nv * g * s * C; J[10] = nv * g * c * S; J[11] = nv * g * c * C;
                for (int a = 0; a < Q; a++) { double z = wt * J[a]; b[a] += z * r; for (int d = 0; d <= a; d++) N[a][d] += z * J[d]; }
            }
            rms = Math.sqrt(sum / Math.max(1e-9, ws)); used = n;
            for (int a = 0; a < Q; a++) { double z = 1 / (sigma[a] * sigma[a]); N[a][a] += z; b[a] += z * (base[a] - q[a]); }
            if (!solve(N, b, sc)) return; for (int a = 0; a < Q; a++) q[a] += b[a];
        }
    }
    /** Solves N·x = b (N symmetric, lower half given), the result replaces b. */
    static boolean solve(double[][] N, double[] b, double[] sc) {
        int n = b.length; for (int i = 0; i < n; i++) { if (!(N[i][i] > 0)) return false; sc[i] = 1 / Math.sqrt(N[i][i]); }
        for (int i = 0; i < n; i++) { for (int j = 0; j <= i; j++) N[i][j] *= sc[i] * sc[j]; b[i] *= sc[i]; }
        for (int i = 0; i < n; i++) for (int j = 0; j <= i; j++) { double v = N[i][j]; for (int k = 0; k < j; k++) v -= N[i][k] * N[j][k]; if (i == j) { if (v < 1e-13) return false; N[i][i] = Math.sqrt(v); } else N[i][j] = v / N[j][j]; }
        for (int i = 0; i < n; i++) { double v = b[i]; for (int k = 0; k < i; k++) v -= N[i][k] * b[k]; b[i] = v / N[i][i]; }
        for (int i = n - 1; i >= 0; i--) { double v = b[i]; for (int k = i + 1; k < n; k++) v -= N[k][i] * b[k]; b[i] = v / N[i][i]; }
        for (int i = 0; i < n; i++) { b[i] *= sc[i]; if (b[i] != b[i]) return false; } return true;
    }

    /** Works out the path from scratch: turning points of the even swing give the phase, then every rhythm is tried for the other one. P gets the phases. */
    boolean guess(double[] X, double[] Y, double[] E, double[] P, int n, boolean sw, double w, double h) {
        swap = sw; rms = 99; if (n < 60) return false; double[] U = sw ? Y : X, V = sw ? X : Y; double f = w / 540;
        // turning points
        int[] ti = new int[64]; int nt = 0, dir = 0, best = 0; double back = 2.5 * f;
        for (int i = 1; i < n && nt < 64; i++) {
            if (dir == 0) { if (Math.abs(U[i] - U[0]) > back) { dir = U[i] > U[0] ? 1 : -1; best = i; } continue; }
            if (dir * (U[i] - U[best]) > 0) best = i; else if (dir * (U[best] - U[i]) > back) { ti[nt++] = best; dir = -dir; best = i; }
        }
        if (nt < 1 || dir == 0) return false; int first = (nt & 1) == 1 ? -dir : dir;                         // direction in which it set off
        // middle and width of the swing
        double[] film = new double[Q]; StayPath t = new StayPath(); t.film(w, h); double mid = sw ? t.q[3] : t.q[0], A = 126.2 * f, G = (sw ? 0.6 : 1.11) * f; double[][] N = new double[3][3]; double[] b = new double[3], sc = new double[3], sg = {sw ? 40 : 4, 30, 0.4}, pr = {mid, A, G};
        for (int j = 0; j < nt; j++) { int i = ti[j]; double z = (j & 1) == 0 ? first : -first; double[] J = {1, z, z * E[i]}; for (int a = 0; a < 3; a++) { b[a] += J[a] * U[i] / 0.05; for (int d = 0; d <= a; d++) N[a][d] += J[a] * J[d] / 0.05; } }
        for (int a = 0; a < 3; a++) { double z = 1 / (sg[a] * sg[a]); N[a][a] += z; b[a] += z * pr[a]; } if (!solve(N, b, sc)) return false; q[0] = b[0]; q[1] = b[1]; q[2] = b[2];
        // phase of every picture: sin p is known, the turning points tell the branch
        int j = 0; for (int i = 0; i < n; i++) { while (j < nt && i > ti[j]) j++; double z = (U[i] - q[0]) / (q[1] + q[2] * E[i]); z = Math.max(-1, Math.min(1, z)); double as = Math.asin(z); int d = (j & 1) == 0 ? first : -first; P[i] = d > 0 ? as + Math.PI * j : -as + Math.PI * j; if (first < 0) P[i] = d > 0 ? as + Math.PI * (j + 1) : Math.PI * (j + 1) - as; else if (d < 0) P[i] = Math.PI * j - as; }
        // the other direction: all rhythms
        double span = P[n - 1] - P[0]; if (span < 1.2) return false; double step = Math.max(0.004, Math.min(0.02, 0.22 / span)); double g = (sw ? 1.11 : 0.6) / 126.2, cost = 1e30; double[] keep = new double[Q]; int M = 7; double[][] L = new double[M][M]; double[] r = new double[M], J = new double[M], s7 = new double[M]; double mv = sw ? t.q[0] : t.q[3], sv = sw ? 4 : 40;
        int m = 0; int[] use = new int[n]; for (int i = 0; i < n; i++) if (Math.abs(Math.sin(P[i])) < 0.975) use[m++] = i; if (m < 40) return false; int hop = Math.max(1, m / 220);
        for (double k = 0.25; k < 2.6; k += step) {
            for (double[] z : L) Arrays.fill(z, 0); Arrays.fill(r, 0); double yy = 0; int cnt = 0;
            for (int z = 0; z < m; z += hop) { int i = use[z]; double a = 1 + g * E[i], S = Math.sin(k * P[i]) * a, C = Math.cos(k * P[i]) * a, s = Math.sin(P[i]), c = Math.cos(P[i]), v = V[i] - mv; J[0] = 1; J[1] = S; J[2] = C; J[3] = s * S; J[4] = s * C; J[5] = c * S; J[6] = c * C; yy += v * v; cnt++; for (int a1 = 0; a1 < M; a1++) { r[a1] += J[a1] * v; for (int d = 0; d <= a1; d++) L[a1][d] += J[a1] * J[d]; } }
            for (int a = 0; a < M; a++) { double sd = a == 0 ? sv : a < 3 ? 130 : 14; L[a][a] += 1 / (sd * sd); } double[] rr = r.clone(); if (!solve(L, r, s7)) continue; double e = yy; for (int a = 0; a < M; a++) e -= r[a] * rr[a];
            if (e < cost) { cost = e; keep[3] = mv + r[0]; keep[5] = k; System.arraycopy(r, 1, keep, 6, 6); }
        }
        if (cost > 1e29) return false; q[3] = keep[3]; q[4] = g; System.arraycopy(keep, 5, q, 5, 7); rms = 6; System.arraycopy(q, 0, base, 0, Q); base[8] = base[9] = base[10] = base[11] = 0; refine(X, Y, E, P, n, base, LOOSE, 7, 1e9); return rms < 3 && Math.abs(q[1]) > 20 * f;
    }
}
