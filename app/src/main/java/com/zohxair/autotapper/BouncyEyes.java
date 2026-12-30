package com.zohxair.autotapper;

/** Eyes of the Bouncy bot: the white ball (not the dots of its trail), the line with its red middle, and which screen is shown. Pixels of a picture half the size of the screen. */
final class BouncyEyes {
    byte[] buf; int rs, ps, w, h; double f = 1;
    boolean field, dim, ball, line; double x, y, r; double lx, ly, l0, l1; int points = 0;      // field: the round is on; dim: start screen; points: how wide the number on top is
    static final double BALL = 13.9;

    private int o(int X, int Y) { return Y * rs + X * ps; }
    private int g(int X, int Y) { return buf[Y * rs + X * ps + 1] & 255; }
    private boolean in(double X, double Y) { return X >= 0 && Y >= 0 && X < w - 1 && Y < h - 1; }

    void look(double ex, double ey) {
        f = w / 540.0; field = dim = ball = line = false; int bright = 0, dark = 0; double[] px = {0.045, 0.955, 0.06, 0.94, 0.5}, py = {0.56, 0.56, 0.86, 0.86, 0.62};
        for (int i = 0; i < 5; i++) { int p = o((int) (px[i] * w), (int) (py[i] * h)), R = buf[p] & 255, G = buf[p + 1] & 255, B = buf[p + 2] & 255; if (R > 60 && R < 125 && G < 70 && B > 125 && B < 225) bright++; if (R < 50 && G < 26 && B > 30 && B < 85 && B > R) dark++; }
        if (bright < 3 && dark < 4) return; int white = 0, grey = 0, n = 0;                      // the spikes: on the start screen grey, in the round white
        for (int k = -1; k <= 1; k++) { int Y = Math.min(h - 2, (int) ((0.9915 + 0.003 * k) * h)); for (int X = 2; X < w; X += 3) { int p = o(X, Y), R = buf[p] & 255, G = buf[p + 1] & 255, B = buf[p + 2] & 255; n++; if (G > 190) white++; else if (G > 50 && G < 110 && Math.abs(R - G) < 14 && Math.abs(B - G) < 14) grey++; } }
        if (bright >= 3 && white > 0.25 * n && white < 0.92 * n) field = true; else if (dark >= 4 && grey > 0.25 * n && grey < 0.92 * n) dim = true; if (!field) return;
        findBall(ex, ey); findLine();
    }

    // ---------- the ball ----------
    private static final int IN = 16; private final double[] cs = new double[48], sn = new double[48]; { for (int i = 0; i < 48; i++) { cs[i] = Math.cos(i * Math.PI / 24); sn[i] = Math.sin(i * Math.PI / 24); } }
    private double cx, cy, cr;
    int top() { return (int) (0.262 * h); } int bottom() { return (int) (0.962 * h); }
    private void findBall(double ex, double ey) {
        double best = -1e9, R = BALL * f; int a = -1, half = (int) ((38 + 34 * Math.max(0, String.valueOf(Math.max(0, points)).length() - 1)) * f), y0 = (int) (0.289 * h), y1 = (int) (0.371 * h);      // the number on top is white as well
        for (int Y = top(); Y < bottom(); Y += 2) {
            int q = o(0, Y) + 1; a = -1; for (int X = 0; X <= w; X++, q += ps) {
                boolean on = X < w && (buf[q] & 255) > 150; if (on) { if (a < 0) a = X; continue; } if (a < 0) continue; int L = X - a; double mx = a + (L - 1) / 2.0; a = -1; if (L < 1.72 * R || L > 2.25 * R) continue;
                if (Math.abs(mx - w / 2.0) < half && Y > y0 && Y < y1) continue; if (!round(mx, Y)) continue; double d = ex == ex ? Math.hypot(cx - ex, cy - ey) / (90 * f) : 0, s = 10 - 3 * miss - d; if (s > best) { best = s; x = cx; y = cy; r = cr; ball = true; }
            }
        }
    }
    private double miss;
    /** Is there a full disc of the right size around (X,Y)? Then its middle to a fraction of a pixel. */
    private boolean round(double X, double Y) {
        double R = BALL * f; for (int it = 0; it < 3; it++) {
            double a11 = 0, a12 = 0, a13 = 0, a22 = 0, a23 = 0, b1 = 0, b2 = 0, b3 = 0, sum = 0; int m = 0, open = 0;
            for (int i = 0; i < 48; i++) {
                double c = cs[i], s = sn[i], last = 255, hit = -1; for (double q = 0.62 * R; q < 1.62 * R; q += 1) { double X1 = X + q * c, Y1 = Y + q * s; if (!in(X1, Y1)) { hit = -2; break; } double v = at(X1, Y1); if (v < 140) { hit = last > v ? q - 1 + (last - 140) / (last - v) : q; break; } last = v; }
                if (hit == -1) { open++; continue; } if (hit == -2) continue; double e = hit - R; if (it == 0 ? hit < 0.66 * R : Math.abs(e) > (it == 1 ? 3 : 1.4) * f) { if (hit < 0.70 * R) sum += 1; continue; }
                a11 += c * c; a12 += c * s; a13 += c; a22 += s * s; a23 += s; b1 += c * e; b2 += s * e; b3 += e; m++;
            }
            if (m < 22) return false; double n = m, d = a11 * (a22 * n - a23 * a23) - a12 * (a12 * n - a23 * a13) + a13 * (a12 * a23 - a22 * a13); if (Math.abs(d) < 1e-6) return false;
            double dx = (b1 * (a22 * n - a23 * a23) - a12 * (b2 * n - a23 * b3) + a13 * (b2 * a23 - a22 * b3)) / d, dy = (a11 * (b2 * n - b3 * a23) - b1 * (a12 * n - a23 * a13) + a13 * (a12 * b3 - b2 * a13)) / d, dr = (a11 * (a22 * b3 - a23 * b2) - a12 * (a12 * b3 - b2 * a13) + b1 * (a12 * a23 - a22 * a13)) / d;
            X += dx; Y += dy; if (it > 0) R = Math.max(12.2 * f, Math.min(15.6 * f, R + dr)); miss = (48 - m) / 48.0;
        }
        cx = X; cy = Y; cr = R; return Math.abs(R - BALL * f) < 1.3 * f;
    }
    private double at(double X, double Y) { int a = (int) X, b = (int) Y; double u = X - a, v = Y - b; int p = o(a, b) + 1, q = p + rs; return (1 - v) * ((1 - u) * (buf[p] & 255) + u * (buf[p + ps] & 255)) + v * ((1 - u) * (buf[q] & 255) + u * (buf[q + ps] & 255)); }

    // ---------- the line ----------
    private boolean red(int X, int Y) { int p = o(X, Y); return (buf[p] & 255) > 185 && (buf[p + 1] & 255) < 105 && (buf[p + 2] & 255) < 115; }
    private boolean bar(int X, int Y) { return (buf[o(X, Y)] & 255) > 178; }      // white, red and everything between them; the field has only 90
    private void findLine() {
        for (int Y = (int) (0.40 * h); Y < bottom() && !line; Y += 4) for (int X = 2; X < w - 2; X += 5) {
            if (!red(X, Y)) continue; int a = X, b = X, c = Y, d = Y; while (a > 0 && red(a - 1, Y)) a--; while (b < w - 1 && red(b + 1, Y)) b++; int m = (a + b) / 2; while (c > 0 && red(m, c - 1)) c--; while (d < h - 1 && red(m, d + 1)) d++;
            if (d - c + 1 < 6 * f || d - c + 1 > 16 * f || b - a + 1 > 22 * f || b - a + 1 < 2) { X = b; continue; } int mid = (c + d) / 2, p = a, q = b; while (p > 0 && bar(p - 1, mid)) p--; while (q < w - 1 && bar(q + 1, mid)) q++;
            line = true; ly = (c + d) / 2.0; l0 = p; l1 = q; lx = (p + q) / 2.0; break;
        }
    }
}
