package com.zohxair.autotapper;

/**
 * Looks at one picture of SIGNAL DROP: the two side walls, the ledges with the gap between them, the gold dots and the ball.
 * Everything in pixels of the picture (half the screen). Pink and blue may sit on either side.
 */
final class SignalEyes {
    static final int MAX = 8;
    final int w, h; private byte[] px; private int rs, ps;
    boolean walls; float wallL, wallR, scale = 1;                               // middle of the wall lines, size of things compared with a field 487 wide
    int n; final float[] top = new float[MAX], bot = new float[MAX], left = new float[MAX], right = new float[MAX];
    int nd; final float[] dotX = new float[MAX], dotY = new float[MAX];
    boolean ball; float bx, by, br = 17.5f; int dir;                            // dir: 1 = blue = rolls right, -1 = pink = rolls left
    private int seenWalls = 0; private float lastX = -1, lastY = -1; private int lost = 99;

    SignalEyes(int w, int h) { this.w = w; this.h = h; }
    void reset() { walls = false; seenWalls = 0; lastX = lastY = -1; lost = 99; }

    private int r(int x, int y) { return px[y * rs + x * ps] & 0xff; }
    private int g(int x, int y) { return px[y * rs + x * ps + 1] & 0xff; }
    private int b(int x, int y) { return px[y * rs + x * ps + 2] & 0xff; }

    void look(byte[] px, int rs, int ps) {
        this.px = px; this.rs = rs; this.ps = ps; n = nd = 0; ball = false;
        if (!walls || ++seenWalls % 40 == 0) findWalls();
        if (!walls) { if (++blind % 5 == 0) start = startScreen(); return; } start = false;
        findLedges(); findBall(); findDots();
    }

    // ---------- the dark screen before the round: "Tap to switch direction" ----------
    boolean start; private int blind = 0;
    /** White writing in the middle, and the two walls 70 % darker than later. */
    boolean startScreen() {
        int white = 0; for (int y = (int) (h * 0.38f); y < h * 0.72f; y += 2) for (int x = (int) (w * 0.15f); x < w * 0.85f; x += 2) if (r(x, y) > 232 && g(x, y) > 232 && b(x, y) > 232) white++;
        if (white < 220 || white > 12000) return false; int a = dark(2, (int) (w * 0.12f)), z = dark((int) (w * 0.88f), w - 3); return a != 0 && z != 0 && a != z;
    }
    /** 1 / -1 if there is a dark pink / dark blue line from top to bottom between these columns. */
    private int dark(int x0, int x1) {
        for (int x = x0; x <= x1; x++) { int pink = 0, blue = 0, rows = 0; for (int y = (int) (h * 0.45f); y < h * 0.92f; y += 9) { rows++; int d = r(x, y) - g(x, y), v = b(x, y); if (v > 30 && v < 150) { if (d > 15) pink++; else if (d < -15) blue++; } } if (pink > rows * 0.6f) return 1; if (blue > rows * 0.6f) return -1; }
        return 0;
    }

    // ---------- walls ----------
    private float line(int x0, int x1) {
        int y0 = (int) (h * 0.34f), y1 = (int) (h * 0.93f), best = 0, bx = -1; int[] c = new int[x1 - x0 + 1]; int rows = 0;
        for (int y = y0; y < y1; y += 6) { rows++; for (int x = x0; x <= x1; x++) if (Math.abs(r(x, y) - g(x, y)) > 60 && b(x, y) > 120) c[x - x0]++; }
        for (int k = 0; k < c.length; k++) if (c[k] > best) { best = c[k]; bx = k; }
        if (best < rows * 0.6f) return -1;
        float s = 0, sx = 0; for (int k = Math.max(0, bx - 3); k <= Math.min(c.length - 1, bx + 3); k++) if (c[k] > best * 0.5f) { s += c[k]; sx += c[k] * k; }
        return x0 + sx / s;
    }
    private void findWalls() {
        float a = line(2, (int) (w * 0.16f)), z = line((int) (w * 0.84f), w - 3);
        if (a < 0 || z < 0) { if (seenWalls % 40 == 0 && walls && ++wallMiss > 3) walls = false; return; }
        wallMiss = 0; if (!walls) { wallL = a; wallR = z; walls = true; } else { wallL += 0.3f * (a - wallL); wallR += 0.3f * (z - wallR); }
        scale = (wallR - wallL) / 487f;
    }
    private int wallMiss = 0;

    // ---------- ledges ----------
    private final float[] ln = new float[40], tl = new float[MAX], tr = new float[MAX], bl = new float[MAX], bR = new float[MAX];
    /** Rows with the bright outline of a ledge next to a wall; pairs of them, one ledge thick, are ledges. */
    private float[] col;
    private int pairs(int xa, float[] t, float[] u) {
        int y0 = (int) (h * 0.22f), k = 0, m = 0, d = Math.max(3, Math.round(4 * scale)); if (col == null) col = new float[h];
        for (int y = y0 - d; y < h; y++) { float v = 0; for (int x = xa; x < xa + 3; x++) v += Math.abs(r(x, y) - g(x, y)); col[y] = v / 3; }
        for (int y = y0; y < h - 3 && k < ln.length; y++) {
            float v = col[y]; if (v < 42 || v < col[y - 1] || v < col[y + 1]) continue; float p = col[y - d], q = col[Math.min(h - 1, y + d)];
            if (v - Math.min(p, q) < 28 || v - Math.max(p, q) < 12) continue; if (k > 0 && y - ln[k - 1] < d) { if (col[Math.round(ln[k - 1])] >= v) continue; k--; }
            float base = Math.max(Math.min(p, q), v - 45), s = 0, sy = 0; for (int z = y - 2; z <= y + 2; z++) { float c = Math.max(0, col[z] - base); s += c; sy += c * z; } ln[k++] = sy / s;
        }
        float T = 22.1f * scale;
        for (int i = 0; i + 1 < k && m < MAX; i++) if (Math.abs(ln[i + 1] - ln[i] - T) < 3.2f) { t[m] = ln[i]; u[m++] = ln[i + 1]; i++; }
        return m;
    }
    /** Where the ledge that starts at this wall ends (sg: 1 = it grows to the right). */
    private float tip(float ya, float yb, int sg) {
        int x0 = sg > 0 ? Math.round(wallL) + 8 : Math.round(wallR) - 8, end = sg > 0 ? (int) wallR - 6 : (int) wallL + 6, far = x0;
        boolean pink = r(x0, Math.round(ya)) > g(x0, Math.round(ya));
        for (int q = 0; q < 2; q++) {
            int y = Math.round(q == 0 ? ya : yb), last = x0, miss = 0;
            for (int x = x0; x != end; x += sg) {
                int best = -255; for (int d = -1; d <= 1; d++) { int yy = Math.min(h - 1, Math.max(0, y + d)); int v = r(x, yy) - g(x, yy); best = Math.max(best, pink ? v : -v); }
                if (best > 34) { last = x; miss = 0; } else if (++miss > 3) break;
            }
            if (sg > 0 ? last > far : last < far) far = last;
        }
        // the middle of the rounded end is a little further out: where the colour falls to half
        int ym = Math.round((ya + yb) / 2); float ref = 0; for (int d = 2; d < 8; d++) ref = Math.max(ref, tone(far - sg * d, ym, pink));
        int x = far - sg * 3; int guard = 0; while (guard++ < 30 && x > 3 && x < w - 4 && tone(x, ym, pink) > 0.5f * ref) x += sg;
        int p = x - sg; float a = tone(p, ym, pink), c = tone(x, ym, pink); return p + sg * (a - 0.5f * ref) / Math.max(1e-3f, a - c);
    }
    private float tone(int x, int ym, boolean pink) { x = Math.max(0, Math.min(w - 1, x)); float s = 0; for (int y = ym - 2; y <= ym + 2; y++) { int yy = Math.max(0, Math.min(h - 1, y)); s += r(x, yy) - g(x, yy); } return (pink ? s : -s) / 5; }

    private void findLedges() {
        int a = pairs(Math.round(wallL) + 5, tl, bl), c = pairs(Math.round(wallR) - 7, tr, bR); int i = 0, j = 0;
        while ((i < a || j < c) && n < MAX) {
            boolean useL = i < a && (j >= c || tl[i] < tr[j] + 6), useR = j < c && (i >= a || tr[j] < tl[i] + 6); float t = 0, u = 0; int m = 0;
            if (useL) { t += tl[i]; u += bl[i]; m++; } if (useR) { t += tr[j]; u += bR[j]; m++; } t /= m; u /= m;
            top[n] = t; bot[n] = u; left[n] = useL ? tip(tl[i], bl[i], 1) : Float.NaN; right[n] = useR ? tip(tr[j], bR[j], -1) : Float.NaN; if (useL) i++; if (useR) j++;      // NaN: no ledge seen on that side
            if (!(right[n] - left[n] < 20 * scale)) n++;
        }
    }

    // ---------- the ball ----------
    private boolean pinkBall(int x, int y) { int o = y * rs + x * ps, r = px[o] & 0xff, g = px[o + 1] & 0xff, b = px[o + 2] & 0xff; return r > 215 && g > 126 && g < 232 && b > 185 && r - g > 28 && b - g > 10; }
    private boolean blueBall(int x, int y) { int o = y * rs + x * ps, r = px[o] & 0xff, g = px[o + 1] & 0xff, b = px[o + 2] & 0xff; return b > 205 && r > 88 && r < 196 && g > 118 && b - r > 52; }
    private boolean of(int x, int y, boolean blue) { return blue ? blueBall(x, y) : pinkBall(x, y); }

    private int[] sum = new int[4096];
    private void findBall() {
        float R = 17.5f * scale; int x0 = Math.round(wallL) + 3, x1 = Math.round(wallR) - 3; float cx = -1, cy = -1; boolean blue = false; int best = 0;
        // a coarse look: the place with the most pixels of one of the two ball colours in a box as big as the ball
        int st = 4, box = Math.max(3, Math.round(2 * R / st) - 1), xEnd = x1;
        for (int pass = lost == 0 && lastX > 0 ? 0 : 1; pass < 2 && best < box * box * 0.55f; pass++) {
            int xa = pass == 0 ? Math.max(x0, Math.round(lastX - 62 * scale)) : x0, xz = pass == 0 ? Math.min(xEnd, Math.round(lastX + 62 * scale)) : xEnd, y0 = (int) (h * 0.36f), y1 = (int) (h * 0.84f); if (lastY > 0 && lost < 40) { y0 = (int) (lastY - 1.3f * R); y1 = (int) (lastY + 1.3f * R); } best = 0;
            int cols = (xz - xa) / st + 1, rowsN = (y1 - y0) / st + 1, W = cols + 1; if (sum.length < (rowsN + 1) * W) sum = new int[(rowsN + 1) * W * 2];
            for (int q = 0; q < 2; q++) {
                for (int i = 0; i < W; i++) sum[i] = 0;
                for (int j = 0; j < rowsN; j++) { int run = 0, y = Math.min(h - 1, y0 + j * st), o = (j + 1) * W; sum[o] = 0; for (int i = 0; i < cols; i++) { if (of(xa + i * st, y, q == 1)) run++; sum[o + i + 1] = sum[o - W + i + 1] + run; } }
                for (int j = 0; j + box <= rowsN; j++) for (int i = 0; i + box <= cols; i++) { int c = sum[(j + box) * W + i + box] - sum[j * W + i + box] - sum[(j + box) * W + i] + sum[j * W + i]; if (c > best) { best = c; cx = xa + (i + (box - 1) / 2f) * st; cy = y0 + (j + (box - 1) / 2f) * st; blue = q == 1; } }
            }
        }
        if (best < box * box * 0.55f) { lost++; return; }
        // exact: middle of the coloured run in every row, then of the rows
        for (int it = 0; it < 2; it++) {
            double sx = 0, sy = 0, s = 0, wmax = 0; int a = Math.max(0, Math.round(cy - R - 4)), z = Math.min(h - 1, Math.round(cy + R + 4));
            for (int y = a; y <= z; y++) {
                int m = Math.round(cx), l = m, rr = m, miss = 0; if (!of(m, y, blue)) { int d = 1; for (; d < 10; d++) if (of(m - d, y, blue) || of(m + d, y, blue)) break; if (d == 10) continue; m = of(m - d, y, blue) ? m - d : m + d; l = rr = m; }
                for (int x = m; x > cx - R - 7 && x > 1; x--) { if (of(x, y, blue)) { l = x; miss = 0; } else if (++miss > 4) break; } miss = 0;
                for (int x = m; x < cx + R + 7 && x < w - 2; x++) { if (of(x, y, blue)) { rr = x; miss = 0; } else if (++miss > 4) break; }
                int len = rr - l + 1; if (len < 6) continue; sx += (l + rr) / 2.0 * len; sy += (double) y * len; s += len; wmax = Math.max(wmax, len);
            }
            if (s < 1.6 * R * R) { lost++; return; } cx = (float) (sx / s); cy = (float) (sy / s); if (it == 1) br += 0.05f * ((float) Math.sqrt(s / Math.PI) - br);
        }
        ball = true; bx = cx; by = cy; dir = blue ? 1 : -1; lastX = bx; lastY = by; lost = 0;
    }

    // ---------- gold dots ----------
    private boolean gold(int x, int y) { int o = y * rs + x * ps, r = px[o] & 0xff, g = px[o + 1] & 0xff, b = px[o + 2] & 0xff; return r > 200 && g > 135 && b < 160 && r - b > 70 && g - b > 25; }
    private void findDots() {
        int y0 = lastY > 0 ? Math.round(lastY - 10 * scale) : h / 2, st = 5; int R = Math.round(8.5f * scale);
        for (int y = y0; y < h - 12 && nd < MAX; y += st) for (int x = Math.round(wallL) + 8; x < wallR - 8 && nd < MAX; x += st) {
            if (!gold(x, y)) continue; boolean known = false; for (int k = 0; k < nd; k++) if (Math.abs(dotX[k] - x) < 22 * scale && Math.abs(dotY[k] - y) < 22 * scale) known = true; if (known) continue;
            float cx = x, cy = y; int c = 0; for (int it = 0; it < 3; it++) { float sx = 0, sy = 0; c = 0; for (int yy = Math.round(cy) - R - 3; yy <= Math.round(cy) + R + 3; yy++) for (int xx = Math.round(cx) - R - 3; xx <= Math.round(cx) + R + 3; xx++) if (yy > 0 && yy < h && xx > 0 && xx < w && gold(xx, yy)) { sx += xx; sy += yy; c++; } if (c == 0) break; cx = sx / c; cy = sy / c; }
            if (c > 0.45f * Math.PI * R * R) { dotX[nd] = cx; dotY[nd++] = cy; }
        }
    }
}
