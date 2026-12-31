package com.zohxair.autotapper;

/**
 * Eyes for the magnet game (a red magnet is dragged over the field, nuts stick to it as a tail, blue magnets steal them). Works on the captured picture:
 * finds the red magnet, the loose nuts, the blue magnets, the nuts of the tail near a given place, the time bar and the number at the top.
 * All measures are for a picture 540 wide.
 */
class MagnetEyes {
    byte[] buf; int rs, ps, w, h; double f = 1;
    boolean field, alive; double bar;            // is the round on? how much time is left (0..1)
    boolean head; double hx, hy, fit;     // the red magnet's middle
    int number = -1;                      // the count at the top, -1 = not readable right now
    private int bgR = 62, bgG = 46, bgB = 135;

    private int o(int x, int y) { return y * rs + x * ps; }
    private int clampX(int x) { return x < 0 ? 0 : x >= w ? w - 1 : x; } private int clampY(int y) { return y < 0 ? 0 : y >= h ? h - 1 : y; }
    private boolean bg(int p) { int r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; return Math.abs(r - bgR) < 13 && Math.abs(g - bgG) < 13 && Math.abs(b - bgB) < 16; }
    private boolean red(int p) { int r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; return r > 215 && g < 125 && b < 111 && r - g > 115; }
    private boolean cream(int p) { int r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; return r > 200 && g > 188 && b > 140 && r - b > 12 && r - b < 64 && r - g < 40; }
    private boolean yellow(int p) { int r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; return r > 200 && g > 135 && b < 165 && r - b > 75 && g - b > 22; }
    private boolean dark(int p) { int r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; return r < 52 && g < 40 && b < 104; }

    // ---------- is it on? ----------
    void look() {
        f = w / 540.0; int good = 0, all = 0; long sr = 0, sg = 0, sb = 0;
        for (int side = 0; side < 2; side++) for (int k = 0; k < 24; k++) { int x = side == 0 ? (int) (4 * f) : w - 1 - (int) (4 * f), y = clampY((int) ((440 + 30 * k) * f)); int p = o(x, y), r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; all++; if (Math.abs(r - 62) < 22 && Math.abs(g - 46) < 22 && Math.abs(b - 135) < 28) { good++; sr += r; sg += g; sb += b; } }
        int y = (int) (331 * f), x0 = (int) (23 * f), x1 = (int) (518 * f), len = 0, rest = 0; for (int x = x0; x < x1; x += 2) { int p = o(x, y), r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; if (r > 215 && g > 160 && b < 130) len++; else if (Math.abs(r - 107) < 22 && Math.abs(g - 89) < 22 && Math.abs(b - 192) < 26) rest++; }
        int n = (x1 - x0 + 1) / 2; field = good >= 0.6 * all && len + rest > 0.9 * n; alive = good >= 0.3 * all && len + rest > 0.45 * n; bar = len + rest > 0.9 * n || !alive ? (double) len / n : Math.min(bar, (double) len / Math.max(1, len + rest)); if (field && good > 0) { bgR = (int) (sr / good); bgG = (int) (sg / good); bgB = (int) (sb / good); }
    }

    // ---------- the red magnet ----------
    private static final int[] RED = {-21, -9, -15, -9, 11, -9, 17, -9, 23, -9, -19, -4, -13, -4, 13, -4, 19, -4, 24, -2, -21, 1, -15, 1, 11, 1, 17, 1, -10, 3, 22, 3, -19, 6, 7, 6, 13, 6, -6, 7, -14, 8, 18, 8, -1, 9, 4, 11, 10, 11, -10, 12, 15, 13, -5, 14, 0, 16, 6, 16, -11, 18, -5, 20};
    private static final int[] TIP = {-21, -33, 17, -33, -15, -31, 23, -31, -27, -29, 11, -29, -21, -27, 17, -27, -15, -25, 23, -25, -29, -23, 9, -23, -23, -21, 15, -21, -17, -19, 21, -19, -29, -17, 9, -17};
    private static final int[] RIM = {-33, -28, 31, -30, -33, -13, 33, -18, 33, -6, -33, -1, 33, 0, -33, 5, 31, 6, -33, 11, 31, 12, -28, 15, 27, 17, -24, 20, 23, 22, -20, 25, 17, 26, -14, 28, 11, 29, -8, 30, 4, 31, -2, 31, 5, -23, -7, -21, 5, -11, -5, -9, 5, -5, -5, -3};
    private double vote(int x, int y) {
        double s = 0; for (int i = 0; i < RED.length; i += 2) if (red(o(clampX(x + (int) Math.round(RED[i] * f)), clampY(y + (int) Math.round(RED[i + 1] * f))))) s++; if (s < 6) return s / 60;
        for (int i = 0; i < TIP.length; i += 2) { int p = o(clampX(x + (int) Math.round(TIP[i] * f)), clampY(y + (int) Math.round(TIP[i + 1] * f))); if ((buf[p] & 255) > 200 && (buf[p + 1] & 255) > 200 && (buf[p + 2] & 255) > 215) s += 0.8; }
        for (int i = 0; i < RIM.length; i += 2) if (dark(o(clampX(x + (int) Math.round(RIM[i] * f)), clampY(y + (int) Math.round(RIM[i + 1] * f))))) s += 0.45; return s / 60;
    }
    /** Looks for the red magnet near (ex, ey), else (or with NaN) in the whole field. */
    void findHead(double ex, double ey) {
        double best = -1; int bx = 0, by = 0;
        if (ex == ex) { int cx = (int) Math.round(ex), cy = (int) Math.round(ey), R = (int) (30 * f); for (int dy = -R; dy <= R; dy += 5) for (int dx = -R; dx <= R; dx += 5) { double v = vote(cx + dx, cy + dy); if (v > best) { best = v; bx = cx + dx; by = cy + dy; } } }
        if (best < 0.42) {
            int[] X = new int[w], Y = new int[h]; int n = 0; for (int y = (int) (400 * f); y < h - 2; y += 4) for (int x = 2; x < w - 2; x += 4) if (red(o(x, y))) { X[x]++; Y[y]++; n++; } if (n < 25) { if (best < 0.25) { head = false; fit = Math.max(0, best); return; } }
            else { int c = 0, mx = 0, my = 0; for (int x = 0; x < w; x++) { c += X[x]; if (c * 2 >= n) { mx = x; break; } } c = 0; for (int y = 0; y < h; y++) { c += Y[y]; if (c * 2 >= n) { my = y; break; } } my -= (int) (5 * f); int R = (int) (18 * f); for (int dy = -R; dy <= R; dy += 4) for (int dx = -R; dx <= R; dx += 4) { double v = vote(mx + dx, my + dy); if (v > best) { best = v; bx = mx + dx; by = my + dy; } } }
        }
        double sx = 0, sy = 0, sw = 0; int cx = bx, cy = by; best = -1; double[][] q = new double[9][9]; for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) { double v = q[dy + 4][dx + 4] = vote(cx + dx, cy + dy); if (v > best) { best = v; bx = cx + dx; by = cy + dy; } }
        for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) { double v = q[dy + 4][dx + 4] - best + 0.06; if (v > 0) { sx += v * (cx + dx); sy += v * (cy + dy); sw += v; } }
        fit = best; head = best > 0.40; if (head) { hx = sx / sw; hy = sy / sw; }
    }

    // ---------- the blue magnets ----------
    final double[] mx = new double[8], my = new double[8]; int mags = 0;
    private boolean blue(int p) { int r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; return b > 200 && r < 110 && g > 70 && g < 180; }
    /** Finds all blue magnets; the middle is that of the glow round them (the magnets themselves turn). Only reliable while no tail is near. */
    int findMags(double[] ox, double[] oy) {
        int n = 0; for (int y = (int) (440 * f); y < h - 4; y += 6) for (int x = 6; x < w - 6; x += 6) {
            if (!blue(o(x, y))) continue; boolean known = false; for (int i = 0; i < n; i++) if (Math.hypot(ox[i] - x, oy[i] - y) < 40 * f) known = true; if (known || n >= 8) continue;
            double cx = x, cy = y; int count = 0, blues = 0; for (int it = 0; it < 9; it++) { double sx = 0, sy = 0; count = blues = 0; double R = 46 * f; for (int yy = (int) (cy - R); yy <= cy + R; yy += 2) for (int xx = (int) (cx - R); xx <= cx + R; xx += 2) { if (xx < 0 || yy < 0 || xx >= w || yy >= h || (xx - cx) * (xx - cx) + (yy - cy) * (yy - cy) > R * R) continue; int p = o(xx, yy), d = Math.abs((buf[p] & 255) - bgR) + Math.abs((buf[p + 1] & 255) - bgG) + Math.abs((buf[p + 2] & 255) - bgB); if (d < 14) continue; if (yellow(p) || cream(p)) { count = -9999; continue; } sx += xx; sy += yy; count++; if (blue(p)) blues++; } if (count <= 0) break; cx = sx / count; cy = sy / count; }
            if (count < 500 * f * f || blues < 50 * f * f) continue; known = false; for (int i = 0; i < n; i++) if (Math.hypot(ox[i] - cx, oy[i] - cy) < 40 * f) known = true; if (known) continue; ox[n] = cx; oy[n++] = cy;
        }
        return n;
    }

    // ---------- loose nuts ----------
    static final int MAXN = 24; final double[] nx = new double[MAXN], ny = new double[MAXN], since = new double[MAXN], seen = new double[MAXN]; final boolean[] full = new boolean[MAXN]; int nuts = 0;
    private static final int[] RING = new int[24]; static { for (int i = 0; i < 12; i++) { RING[2 * i] = (int) Math.round(8 * Math.cos(i * Math.PI / 6)); RING[2 * i + 1] = (int) Math.round(8 * Math.sin(i * Math.PI / 6)); } }
    private final double[] gx = new double[16], gy = new double[16], gt = new double[16]; private int gn = 0;
    /** The magnet has taken the nut at this place: what can still be seen of it for a moment is not a new one. */
    void taken(double x, double y, double t) { int i = gn++ & 15; gx[i] = x; gy[i] = y; gt[i] = t; }
    boolean justTaken(double x, double y, double t) { for (int i = 0; i < 16; i++) if (gt[i] > 0 && t - gt[i] < 0.3 && Math.abs(gx[i] - x) < 14 * f && Math.abs(gy[i] - y) < 14 * f) return true; return false; }
    void drop(int i) { nuts--; nx[i] = nx[nuts]; ny[i] = ny[nuts]; since[i] = since[nuts]; seen[i] = seen[nuts]; full[i] = full[nuts]; }
    private final int[] box = new int[5];
    private boolean box(int cx, int cy) {      // extent of the cream-coloured part around a place
        int R = (int) (17 * f), x0 = 9999, x1 = -1, y0 = 9999, y1 = -1, c = 0; for (int y = Math.max(0, cy - R); y <= Math.min(h - 1, cy + R); y++) for (int x = Math.max(0, cx - R); x <= Math.min(w - 1, cx + R); x++) if (cream(o(x, y))) { c++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
        box[0] = x0; box[1] = x1; box[2] = y0; box[3] = y1; box[4] = c; return c > 10;
    }
    /** Keeps the list of loose nuts: known ones that are gone are dropped, hidden ones stay, new ones are added. */
    void scanNuts(double t) {
        for (int i = nuts - 1; i >= 0; i--) {
            int c = 0, b = 0, cx = (int) Math.round(nx[i]), cy = (int) Math.round(ny[i]); for (int k = 0; k < 24; k += 2) { int p = o(clampX(cx + (int) Math.round(RING[k] * f)), clampY(cy + (int) Math.round(RING[k + 1] * f))); if (cream(p)) c++; else if (bg(p)) b++; }
            if (c >= 5) { seen[i] = t; if (!full[i] && box(cx, cy)) { int W = box[1] - box[0] + 1, H = box[3] - box[2] + 1; nx[i] = (box[0] + box[1]) / 2.0; ny[i] = (box[2] + box[3]) / 2.0; if (W > 20 * f && H > 20 * f && box[4] > 220 * f * f) full[i] = true; } }
            else if (b >= 9 && (full[i] || t - since[i] > 0.2)) { drop(i); continue; }
            if (!full[i] && t - since[i] > 0.4) drop(i);        // a real one has its full size at once
        }
        int step = Math.max(2, (int) (5 * f)); for (int y = (int) (436 * f); y < h - 20 * f; y += step) for (int x = (int) (30 * f); x < w - 30 * f; x += step) { if (!cream(o(x, y))) continue; boolean known = false; for (int i = 0; i < nuts; i++) if (Math.abs(nx[i] - x) < 17 * f && Math.abs(ny[i] - y) < 17 * f) { known = true; break; } if (known || nuts >= MAXN || !box(x, y)) continue;
            double cx = (box[0] + box[1]) / 2.0, cy = (box[2] + box[3]) / 2.0; if (box(((int) cx), (int) cy)) { cx = (box[0] + box[1]) / 2.0; cy = (box[2] + box[3]) / 2.0; } int W = box[1] - box[0] + 1, H = box[3] - box[2] + 1; if (W < 7 * f || H < 7 * f || W > 30 * f || H > 30 * f) continue; for (int i = 0; i < nuts; i++) if (Math.abs(nx[i] - cx) < 12 * f && Math.abs(ny[i] - cy) < 12 * f) known = true; if (known || justTaken(cx, cy, t)) continue;
            nx[nuts] = cx; ny[nuts] = cy; since[nuts] = seen[nuts] = t; full[nuts] = W > 20 * f && H > 20 * f && box[4] > 220 * f * f; nuts++; }
    }

    // ---------- nuts of the tail ----------
    double tx, ty;
    private boolean hole(int p) { int r = buf[p] & 255, g = buf[p + 1] & 255, b = buf[p + 2] & 255; return r < 43 && g < 29 && b < 88; }      // darker than the outlines
    private int nutAt(int x, int y) {
        int q = (int) Math.round(2 * f); if (x < 4 || y < 4 || x >= w - 4 || y >= h - 4) return 0; if (!hole(o(x, y))) return 0; int d = 1; if (hole(o(x - q, y))) d++; if (hole(o(x + q, y))) d++; if (hole(o(x, y - q))) d++; if (hole(o(x, y + q))) d++; if (d < 4) return 0;
        int c = 0; for (int k = 0; k < 24; k += 2) if (yellow(o(clampX(x + (int) Math.round(RING[k] * f)), clampY(y + (int) Math.round(RING[k + 1] * f))))) c++; return c < 8 ? 0 : d + c;
    }
    /** The nearest nut of the tail round (x, y), at most r away; its middle in tx, ty. */
    boolean tailNut(double x, double y, double r) {
        int cx = (int) Math.round(x), cy = (int) Math.round(y), R = (int) Math.round(r * f); double best = 1e9; int bx = 0, by = 0;
        for (int dy = -R; dy <= R; dy += 2) for (int dx = -R; dx <= R; dx += 2) { double d = dx * dx + dy * dy; if (d > R * R || d >= best) continue; int v = nutAt(cx + dx, cy + dy); if (v == 0) continue; d += (17 - v) * 6; if (d < best) { best = d; bx = cx + dx; by = cy + dy; } }
        if (best > 1e8) return false; double sx = 0, sy = 0; int n = 0, q = (int) Math.round(6 * f); for (int yy = by - q; yy <= by + q; yy++) for (int xx = bx - q; xx <= bx + q; xx++) { if (xx < 0 || yy < 0 || xx >= w || yy >= h || (xx - bx) * (xx - bx) + (yy - by) * (yy - by) > q * q) continue; if (dark(o(xx, yy))) { sx += xx; sy += yy; n++; } }
        tx = n > 0 ? sx / n : bx; ty = n > 0 ? sy / n : by; return true;
    }

    private int[] cell = new int[0]; final float[] dirX = new float[MagnetRope.MAX], dirY = new float[MagnetRope.MAX];
    /** Every nut lies partly under the next one: the side on which its yellow is missing points along the tail. 0, 0: nothing missing, the last nut. */
    private void side(int n, double x, double y) {
        double ux = 0, uy = 0; int miss = 0; for (int k = 0; k < 24; k++) { double a = k * Math.PI / 12, c = Math.cos(a), q = Math.sin(a); if (!yellow(o(clampX((int) Math.round(x + 8.3 * f * c)), clampY((int) Math.round(y + 8.3 * f * q))))) { ux += c; uy += q; miss++; } }
        double u = Math.hypot(ux, uy); if (miss < 3 || u < 1.5) { dirX[n] = dirY[n] = 0; return; } dirX[n] = (float) (ux / u); dirY[n] = (float) (uy / u);
    }
    /** All nuts of the tail that can be seen, in no order. */
    int tailAll(float[] X, float[] Y) {
        int gw = (int) (w / (8 * f)) + 2, gh = (int) (h / (8 * f)) + 2, n = 0; if (cell.length != gw * gh) cell = new int[gw * gh]; java.util.Arrays.fill(cell, -1); int st = Math.max(2, (int) (3 * f)); double cs = 8 * f;
        for (int y = (int) (432 * f); y < h - 4; y += st) for (int x = 4; x < w - 4; x += st) {
            if (!dark(o(x, y)) || nutAt(x, y) == 0) continue; double sx = 0, sy = 0; int c = 0, q = (int) Math.round(6 * f); for (int yy = y - q; yy <= y + q; yy++) for (int xx = x - q; xx <= x + q; xx++) { if (xx < 0 || yy < 0 || xx >= w || yy >= h || (xx - x) * (xx - x) + (yy - y) * (yy - y) > q * q) continue; if (hole(o(xx, yy))) { sx += xx; sy += yy; c++; } } if (c < 30 * f * f) continue; sx /= c; sy /= c;
            int a = (int) (sx / cs), b = (int) (sy / cs); boolean known = false; for (int i = Math.max(0, a - 1); i <= Math.min(gw - 1, a + 1) && !known; i++) for (int j = Math.max(0, b - 1); j <= Math.min(gh - 1, b + 1); j++) { int k = cell[j * gw + i]; if (k >= 0 && Math.hypot(X[k] - sx, Y[k] - sy) < 8.5 * f) { known = true; break; } } if (known || n >= X.length) continue; X[n] = (float) sx; Y[n] = (float) sy; side(n, sx, sy); cell[Math.min(gh - 1, b) * gw + Math.min(gw - 1, a)] = n; n++; }
        return n;
    }

    // ---------- the number at the top ----------
    private static final String[] DIGIT = {
        "02799720299999926993399679400497993003999930039979500497599449950799997001599510", "13679500699996006979960011099600000996000009960000099600111996119999999989999999", "01699730289999925993289577400696000028940003996001799510289931116999999969999999",
        "02699740299999937982289711101794000999500007898344100597897238973999999303799630", "00059980001899800069798003974980089249800694049809998999899999992222598200004980", "19999994199999944950000049356520699999934661179733100599897338974999999302699620",
        "01577620189999825983369689203300995999829997699789400499599598217971899999401588620", "99999999999999991111289900004994000089800005993000199810005993000199700006994000", "05999950599999956970079669710796069999604998899489400498997337996999999604699750", "02687510299999607973389499400597698469993999969901552397354017963999998103899710"};
    private static final double[][] DG = new double[10][80]; static { for (int d = 0; d < 10; d++) { String s = DIGIT[d]; if (d == 6) s = "01577620" + "18999982" + "59833696" + "89203300" + "99599982" + "99976997" + "89400499" + "59821797" + "18999994" + "01588620"; for (int i = 0; i < 80; i++) DG[d][i] = (s.charAt(i) - '0') / 9.0; } }
    private boolean white(int x, int y) { int p = o(x, y); return (buf[p] & 255) > 226 && (buf[p + 1] & 255) > 243 && (buf[p + 2] & 255) > 226; }
    void readNumber() {
        number = -1; int x0 = (int) (190 * f), x1 = (int) (372 * f), y0 = (int) (370 * f), y1 = (int) (419 * f), run = -1, val = 0, digits = 0; boolean ok = true; double[] g = new double[80];
        for (int x = x0; x <= x1; x++) { int c = 0; if (x < x1) for (int y = y0; y < y1; y++) if (white(x, y)) c++; if (c >= 2) { if (run < 0) run = x; continue; } if (run < 0) continue; int a = run, b = x; run = -1; if (b - a < 9 * f) continue; if (b - a > 48 * f) { ok = false; continue; }
            int t = -1, u = -1; for (int y = y0; y < y1; y++) { int k = 0; for (int xx = a; xx < b; xx++) if (white(xx, y)) k++; if (k >= 2) { if (t < 0) t = y; u = y; } } if (t < 0 || u - t < 18 * f) continue; int W = b - a, H = u - t + 1;
            for (int i = 0; i < 80; i++) { double xa = a + W * (i % 8) / 8.0, xb = a + W * (i % 8 + 1) / 8.0, ya = t + H * (i / 8) / 10.0, yb = t + H * (i / 8 + 1) / 10.0; int s = 0, n = 0; for (double yy = ya + 0.4; yy < yb; yy += 0.8) for (double xx = xa + 0.4; xx < xb; xx += 0.8) { n++; if (white(Math.min(w - 1, (int) xx), Math.min(h - 1, (int) yy))) s++; } g[i] = n == 0 ? 0 : (double) s / n; }
            int bd = 0; double be = 1e9, se = 1e9; for (int d = 0; d < 10; d++) { double e = 0; for (int i = 0; i < 80; i++) { double q = g[i] - DG[d][i]; e += q * q; } if (e < be) { se = be; be = e; bd = d; } else if (e < se) se = e; } if (be > 8 || se < be * 1.15) ok = false; val = val * 10 + bd; digits++; }
        if (ok && digits > 0 && digits < 4) number = val;
    }
}
