package com.zohxair.autotapper;

import java.util.Locale;

/** Eyes of the Ballracer bot: finds the little map in the corner and the joystick, and measures the dot on the map to a few hundredths of a pixel. */
final class BallEyes {
    int w, h, rs, ps; byte[] buf;
    private int at(int x, int y, int c) { return buf[y * rs + x * ps + c] & 255; }
    private int gb(int x, int y) { if (x < 0 || y < 0 || x >= w || y >= h) return 0; int o = y * rs + x * ps; return (buf[o + 1] & 255) + (buf[o + 2] & 255); }
    private double gbf(double x, double y) { if (x < 0 || y < 0 || x > w - 2 || y > h - 2) return 0; int i = (int) x, j = (int) y; double f = x - i, g = y - j; return (gb(i, j) * (1 - f) + gb(i + 1, j) * f) * (1 - g) + (gb(i, j + 1) * (1 - f) + gb(i + 1, j + 1) * f) * g; }

    // ---------- the little map ----------
    static final double FILM = 540 / 1180.0, HALF = 13.02;                     // picture points per map point in the film; half the width of the drawn road
    boolean mapOk; double sc, ox, oy, fitErr, contrast; String why = "";
    private static final int M = 128; private double[] mx, my, nx, ny; private boolean[][] free;
    private void prepare() {
        if (mx != null) return; double[] a = new double[M], b = new double[M]; nx = new double[M]; ny = new double[M]; free = new boolean[M][2];
        for (int i = 0; i < M; i++) { int k = i * BallTrack.NC / M; a[i] = BallTrack.cx[k]; b[i] = BallTrack.cy[k]; nx[i] = -BallTrack.ty[k]; ny[i] = BallTrack.tx[k]; }
        for (int i = 0; i < M; i++) { int k = i * BallTrack.NC / M; for (int s = 0; s < 2; s++) { double q = s == 0 ? -17.5 : 17.5, x = BallTrack.cx[k] + q * nx[i], y = BallTrack.cy[k] + q * ny[i]; int j = BallTrack.near(x, y, -1); free[i][s] = Math.hypot(x - BallTrack.cx[j], y - BallTrack.cy[j]) > 16; } } my = b; mx = a;
    }
    /** How much lighter the drawn road is than what is next to it, as a share. */
    private double score(double s, double x, double y, int step) {
        double in = 0, out = 0; int n = 0, good = 0;
        for (int i = 0; i < M; i += step) for (int q = 0; q < 2; q++) { if (!free[i][q]) continue; double u = q == 0 ? -1 : 1; int a = gb((int) (x + s * (mx[i] + 7 * u * nx[i]) + 0.5), (int) (y + s * (my[i] + 7 * u * ny[i]) + 0.5)), b = gb((int) (x + s * (mx[i] + 17 * u * nx[i]) + 0.5), (int) (y + s * (my[i] + 17 * u * ny[i]) + 0.5)); in += a; out += b; n++; if (a > b + 3) good++; }
        double share = good / (double) n; if (share < 0.6) return 0; return (in - out) / (in + out + 1) * share * share;
    }
    boolean findMap() {
        prepare(); double best = 0, bs = 0, bx = 0, by = 0, f = w / 540.0;
        for (double s = FILM * f * 0.86; s <= FILM * f * 1.14; s += FILM * f * 0.02) { double right = w - 34.3 * f * (s / (FILM * f)) - 245 * s; for (double x = right - 14 * f; x <= right + 14 * f; x += 2) for (double y = 0.12 * h; y < 0.46 * h; y += 2) { double q = score(s, x, y, 8); if (q > best) { best = q; bs = s; bx = x; by = y; } } }
        if (best < 0.07) { why = "looking for the little map…"; return false; }
        for (double d = 1.5; d > 0.2; d *= 0.6) for (int k = 0; k < 8; k++) { boolean up = false; double z = 0.006 * d; double[][] t = {{0, d, 0}, {0, -d, 0}, {0, 0, d}, {0, 0, -d}, {z, -130 * z, -120 * z}, {-z, 130 * z, 120 * z}}; for (double[] e : t) { double q = score(bs + e[0], bx + e[1], by + e[2], 1); if (q > best) { best = q; bs += e[0]; bx += e[1]; by += e[2]; up = true; } } if (!up) break; }
        sc = bs; ox = bx; oy = by; contrast = best; if (!fit(-99, -99)) { why = "the little map looks different"; return false; } mapOk = true; return true;
    }
    /** Fine adjustment: where exactly are the edges of the road? Points around the dot are left out. */
    boolean fit(double dx, double dy) {
        double s0 = sc, x0 = ox, y0 = oy, err = 9;
        for (int it = 0; it < 7; it++) {
            double[][] A = new double[3][4]; double se = 0; int n = 0;
            for (int i = 0; i < M; i++) for (int q = 0; q < 2; q++) {
                if (!free[i][q]) continue; double u = q == 0 ? -1 : 1, ax = u * nx[i], ay = u * ny[i], ex = mx[i] + HALF * ax, ey = my[i] + HALF * ay; if (Math.hypot(ex - dx, ey - dy) < 15) continue;
                double in = 0, out = 0; for (int k = 0; k < 3; k++) { in += p(mx[i] + (7.5 + k) * ax, my[i] + (7.5 + k) * ay); out += p(mx[i] + (15.5 + k * 0.8) * ax, my[i] + (15.5 + k * 0.8) * ay); } in /= 3; out /= 3; if (in - out < 0.05 * (in + out) || in - out < 8) continue;
                double mid = (in + out) / 2, prev = in, r = -1; for (double d = 9.6; d <= 16.6; d += 0.5) { double v = p(mx[i] + d * ax, my[i] + d * ay); if (v < mid) { r = d - 0.5 + 0.5 * (prev - mid) / Math.max(1e-6, prev - v); break; } prev = v; } if (r < 0) continue; double e = r - HALF; if (Math.abs(e) > (it < 2 ? 4 : it < 4 ? 1.5 : 0.8)) continue;
                double[] g = {(ex - 130) * ax + (ey - 120) * ay, ax, ay}; double t = e * sc; for (int a = 0; a < 3; a++) { for (int b = 0; b < 3; b++) A[a][b] += g[a] * g[b]; A[a][3] += g[a] * t; } se += t * t; n++;
            }
            if (n < 60) { sc = s0; ox = x0; oy = y0; return false; } err = Math.sqrt(se / n);
            for (int a = 0; a < 3; a++) { double v = A[a][a]; if (Math.abs(v) < 1e-9) { sc = s0; ox = x0; oy = y0; return false; } for (int b = a; b < 4; b++) A[a][b] /= v; for (int c = 0; c < 3; c++) if (c != a) { double m = A[c][a]; for (int b = a; b < 4; b++) A[c][b] -= m * A[a][b]; } }
            sc += A[0][3]; ox += A[1][3] - 130 * A[0][3]; oy += A[2][3] - 120 * A[0][3];
        }
        if (err > 0.6 || Math.abs(sc / s0 - 1) > 0.05 || Math.abs(ox + 130 * sc - x0 - 130 * s0) > 5 || Math.abs(oy + 120 * sc - y0 - 120 * s0) > 5) { sc = s0; ox = x0; oy = y0; return false; } fitErr = err; return true;
    }
    private double p(double x, double y) { return gbf(ox + sc * x, oy + sc * y); }
    int rowTop() { return Math.max(0, (int) (oy + sc * 8)); } int rowBottom() { return Math.min(h - 1, (int) (oy + sc * 236)); }

    /** Brightness of the drawn road, away from the dot: tells the dark pictures after a fall and the dimmed start screen. */
    double light(double dx, double dy) { double s = 0; int n = 0; for (int i = 0; i < M; i += 6) { if (Math.hypot(mx[i] - dx, my[i] - dy) < 16) continue; int x = (int) (ox + sc * mx[i] + 0.5), y = (int) (oy + sc * my[i] + 0.5); if (x < 0 || y < 0 || x >= w || y >= h) continue; s += at(x, y, 0); n++; } return n == 0 ? 0 : s / n; }

    // ---------- the dot ----------
    /** How red and green go down from the middle of the dot outwards, every quarter of a picture point (540 wide). */
    private static final double[] PR = {254, 254, 254, 254, 254, 254, 253, 252, 250, 245, 235, 215, 178, 132, 87, 54, 37, 34, 44}, PG = {199, 199, 199, 199, 199, 199, 199, 199, 199, 199, 195, 182, 154, 116, 79, 53, 40, 38, 47}; private static final double RIM = 4.3;
    double dotX, dotY, dotErr;
    /** Looks for the dot around (gx, gy) in map points. dim: brightness compared with the normal picture. */
    boolean findDot(double gx, double gy, double reach, double dim) {
        double z = sc / FILM, rr = 4.1 * z, best = 0; int bx = 0, by = 0, x0 = (int) Math.max(6, ox + sc * Math.max(2, gx - reach)), x1 = (int) Math.min(w - 7, ox + sc * Math.min(258, gx + reach) + 1), y0 = (int) Math.max(rowTop() + 5, oy + sc * (gy - reach)), y1 = (int) Math.min(rowBottom() - 5, oy + sc * (gy + reach) + 1); int d = (int) Math.round(rr), e = (int) Math.round(rr * 0.707);
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
            int c = at(x, y, 0); if (c < 170 * dim) continue; int m = c - Math.max(Math.max(at(x + d, y, 0), at(x - d, y, 0)), Math.max(at(x, y + d, 0), at(x, y - d, 0))); if (m < 50 * dim) continue;
            double s = c * 2 + at(x + 1, y, 0) + at(x - 1, y, 0) + at(x, y + 1, 0) + at(x, y - 1, 0) - (at(x + d, y, 0) + at(x - d, y, 0) + at(x, y + d, 0) + at(x, y - d, 0) + at(x + e, y + e, 0) + at(x - e, y + e, 0) + at(x + e, y - e, 0) + at(x - e, y - e, 0)) * 0.75 - at(x, y, 2) * 0.8; if (s > best) { best = s; bx = x; by = y; }
        }
        if (best < 420 * dim) return false; double X = bx, Y = by, k = dim;
        for (int it = 0; it < 9; it++) {
            double a = 0, b = 0, c = 0, ga = 0, gb = 0, kk = 0, ke = 0, err = 0; int n = 0; double lim = RIM * z; int r = (int) (lim + 1.5);
            for (int y = (int) Y - r; y <= Y + r + 1; y++) for (int x = (int) X - r; x <= X + r + 1; x++) {
                if (x < 0 || y < 0 || x >= w || y >= h) continue; double ex = x - X, ey = y - Y, q = Math.sqrt(ex * ex + ey * ey); if (q > lim) continue; double f = q / z * 4; int i = Math.min(17, (int) f); f -= i; if (f > 1) f = 1; double wt = Math.min(1, (lim - q) * 1.5);
                for (int ch = 0; ch < 2; ch++) { double[] P = ch == 0 ? PR : PG; double m = P[i] + (P[i + 1] - P[i]) * f, g = (P[i + 1] - P[i]) * 4 / z * k, v = at(x, y, ch) - k * m; if (q > 1e-6) { double jx = -g * ex / q, jy = -g * ey / q; a += wt * jx * jx; b += wt * jx * jy; c += wt * jy * jy; ga += wt * jx * v; gb += wt * jy * v; } kk += wt * m * m; ke += wt * m * at(x, y, ch); err += wt * v * v; n++; }
            }
            double det = a * c - b * b; if (n < 20 || det < 1e-6) return false; double sx = (c * ga - b * gb) / det, sy = (a * gb - b * ga) / det, l = Math.hypot(sx, sy); if (l > 1) { sx /= l; sy /= l; } X += sx; Y += sy; if (it > 0) k = ke / kk; dotErr = Math.sqrt(err / n) / Math.max(0.05, k); if (l < 0.002 && it > 2) break;
        }
        if (Math.hypot(X - bx, Y - by) > 2.2 || dotErr > 45) return false; dotX = (X - ox) / sc; dotY = (Y - oy) / sc; return true;
    }

    // ---------- the joystick ----------
    double knobX, knobY, knobSure; static final double KNOB = 94, FULL = 210;            // radius of the knob, and how far it goes, in map points
    /** The knob rests in the middle of its circle before the start: a light disc. */
    boolean findKnob() {
        double r = KNOB * sc, best = 0; for (int y = (int) (0.68 * h); y < h - r * 1.1; y += 2) for (int x = (int) (0.5 * w - 0.05 * w); x <= 0.5 * w + 0.05 * w; x += 2) { double q = disc(x, y, r); if (q > best) { best = q; knobX = x; knobY = y; } }
        knobSure = best; if (best <= 5) return false; double R = r;
        for (int it = 0; it < 6; it++) {                                        // now its rim, seen from the middle in 36 directions
            double sx = 0, sy = 0, sr = 0; int n = 0; double[] e = new double[36]; boolean[] ok = new boolean[36];
            for (int i = 0; i < 36; i++) {
                double an = 2 * Math.PI * i / 36, c = Math.cos(an), t = Math.sin(an), in = 0, out = 0; for (int k = 0; k < 3; k++) { double q = r * (0.80 + 0.03 * k), u = r * (1.14 + 0.03 * k); in += gbf(knobX + q * c, knobY + q * t); out += gbf(knobX + u * c, knobY + u * t); } in /= 3; out /= 3; if (in - out < 3) continue;
                double mid = (in + out) / 2, prev = in; for (double q = r * 0.84; q < r * 1.16; q += 0.5) { double v = gbf(knobX + q * c, knobY + q * t); if (v < mid) { e[i] = q - 0.5 + 0.5 * (prev - mid) / Math.max(1e-6, prev - v); ok[i] = true; break; } prev = v; }
                if (ok[i]) { sr += e[i]; n++; }
            }
            if (n < 20) return false; R = sr / n; for (int i = 0; i < 36; i++) if (ok[i]) { sx += (e[i] - R) * Math.cos(2 * Math.PI * i / 36); sy += (e[i] - R) * Math.sin(2 * Math.PI * i / 36); } knobX += 2 * sx / n; knobY += 2 * sy / n; if (Math.hypot(sx, sy) * 2 / n < 0.02) break;
        }
        return Math.abs(knobX - 0.5 * w) < 0.04 * w && Math.abs(R / r - 1) < 0.12;
    }
    private double disc(double x, double y, double r) {
        double s = 0; int bad = 0; for (int i = 0; i < 24; i++) { double a = 2 * Math.PI * i / 24, c = Math.cos(a), t = Math.sin(a), in = 0, out = 0; for (int k = 0; k < 2; k++) { in += gbf(x + r * (0.90 - 0.08 * k) * c, y + r * (0.90 - 0.08 * k) * t); out += gbf(x + r * (1.10 + 0.08 * k) * c, y + r * (1.10 + 0.08 * k) * t); } double d = (in - out) / 2; if (d < 2 && ++bad > 3) return 0; s += Math.min(d, 60); } return s / 24;
    }
    String text() { return String.format(Locale.US, "map: scale %.4f (film %.4f) at %.2f / %.2f, contrast %.2f, edges fit to %.3f px", sc, FILM * w / 540, ox, oy, contrast, fitErr); }
}
