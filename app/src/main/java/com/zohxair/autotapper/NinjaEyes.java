package com.zohxair.autotapper;

/**
 * Eyes for "Ninja Chop": where the bamboo stands, how far the last chop has still to fall, and on which side every visible piece has its branch.
 * The dark rings between the pieces give the height of the tree to the pixel, so every branch is looked for only where it can be.
 */
final class NinjaEyes {
    static final int N = 0, L = 1, R = 2, UNKNOWN = -1, SLOTS = 9;
    byte[] buf; int rs, ps, w, h;

    // learned once: middle and half width of the bright part of the trunk, height of a piece, the ring at the ground
    boolean ok; float cx, half, piece, base; private float lastBase = -99; private int badLooks;
    // of the last picture
    boolean dim;                                    // the start screen lies over the game
    float up;                                       // the tree still hangs this many pixels above its place
    boolean seen;                                   // the tree was found in this picture
    final int[] side = new int[SLOTS]; final float[] sure = new float[SLOTS];   // slot 0 stands on the ground
    float bar = 1;                                  // time left, 0..1
    private float mul = 1, barFull = 0;
    private final float[] prof = new float[4000]; private final float[] ring = new float[40];

    private int px(int x, int y, int c) { return buf[y * rs + x * ps + c] & 0xff; }
    /** Bamboo and its leaves: green to yellow without any blue. The start screen darkens everything to 27 %. */
    private boolean tree(int x, int y) {
        int o = y * rs + x * ps, r = buf[o] & 0xff, g = buf[o + 1] & 0xff, b = buf[o + 2] & 0xff; float m = mul;
        return (Math.min(r, g) - b) * m > 55 && (r - g) * m < 25 && g * m > 85;
    }

    /** Looks at a picture. Returns false when there's no bamboo in it. */
    boolean look() {
        seen = false; if (!ok) { if (!measure()) return false; ok = Math.abs(base - lastBase) < 1.2f; lastBase = base; if (!ok) return false; }        // measured twice the same: it isn't falling right now
        dim = isDim(); mul = dim ? 3.65f : 1; if (!phase()) { if (++badLooks > 40) { ok = false; badLooks = 0; } return false; }
        badLooks = 0; branches(); if (!dim) timeBar(); return seen = true;
    }

    private boolean isDim() {                       // brightness of the trunk
        int s = 0, n = 0; for (int y = (int) (0.40f * h); y < 0.72f * h; y += 7) for (int x = (int) (cx - half / 2); x <= cx + half / 2; x += 5) { s += px(x, y, 1); n++; }
        return s < 95 * n;
    }

    /** Finds the trunk, the rings and the ground. */
    private boolean measure() {
        for (int k = 0; k < 2; k++) {
            mul = k == 0 ? 1 : 3.65f; int y0 = (int) (0.36f * h), y1 = (int) (0.74f * h), a = -1, b = -1, bestA = 0, bestB = -1;
            for (int x = (int) (0.33f * w); x < 0.67f * w; x++) { int n = 0, m = 0; for (int y = y0; y < y1; y += 3) { m++; if (tree(x, y)) n++; } if (n > 0.6f * m) { if (a < 0) a = x; b = x; if (b - a > bestB - bestA) { bestA = a; bestB = b; } } else if (x - b > 2) a = -1; }
            int wide = bestB - bestA + 1; if (wide < 0.05f * w || wide > 0.14f * w || Math.abs((bestA + bestB) / 2f - w / 2f) > 0.05f * w) continue;
            cx = (bestA + bestB) / 2f; half = wide / 2f; int n = rings((int) (0.27f * h), (int) (0.92f * h)); if (n < 6) continue;
            float[] d = new float[n - 1]; for (int i = 0; i + 1 < n; i++) d[i] = ring[i + 1] - ring[i]; java.util.Arrays.sort(d); float p = d[d.length / 2]; if (p < 0.045f * h || p > 0.09f * h) continue;
            int good = 0, last = -1; for (int i = 0; i + 1 < n; i++) if (Math.abs(ring[i + 1] - ring[i] - p) < 0.05f * p) { good++; last = i + 1; } if (good < 5) continue;
            int first = last; while (first > 0 && Math.abs(ring[first] - ring[first - 1] - p) < 0.05f * p) first--; if (last - first < 5) continue;
            piece = (ring[last] - ring[first]) / (last - first); base = ring[last]; if (base < 0.78f * h) continue; findBar(); gameTop = barY > 0 ? hideTop - 18 : 0.26f * h; return true;
        }
        return false;
    }

    /** Dark rings between y0 and y1, from top to bottom, to a fraction of a row. */
    private int rings(int y0, int y1) {
        int a = Math.round(cx - half * 0.86f), b = Math.round(cx + half * 0.86f), m = 0; y0 = Math.max(0, y0); y1 = Math.min(h - 1, y1); float mean = 0;
        for (int y = y0; y <= y1; y++) { int s = 0, c = 0; for (int x = a; x <= b; x += 3) { s += px(x, y, 1); c++; } prof[y] = s * mul / c; mean += prof[y]; }
        mean /= y1 - y0 + 1; float lim = Math.min(90, 0.62f * mean);
        for (int y = y0 + 2; y < y1 - 1; y++) {
            if (prof[y] >= lim) continue; int e = y; while (e < y1 && prof[e] < lim) e++; if (e - y <= Math.max(5, 0.009f * h)) { float s = 0, c = 0; for (int i = y - 1; i <= e; i++) { float v = Math.max(0, lim * 1.35f - prof[i]); s += v * i; c += v; } if (m < ring.length) ring[m++] = s / c; }
            y = e;
        }
        return m;
    }

    /** How far does the tree still hang above its place? Only the upper rings count, further down the cut pieces fly around; a little too low is still "in its place". */
    private boolean phase() {
        int n = rings((int) (0.385f * h), (int) (base - 1.7f * piece)); if (n < 2) return false; double c = 0, s = 0; for (int i = 0; i < n; i++) { double a = 2 * Math.PI * (base - ring[i]) / piece; c += Math.cos(a); s += Math.sin(a); }
        if (Math.hypot(c, s) < 0.75 * n) return false; double a = Math.atan2(s, c); if (a < -0.44) a += 2 * Math.PI; up = (float) (Math.max(0, a) / (2 * Math.PI) * piece); return true;
    }

    private float share(float x0, float x1, float y0, float y1) {
        int a = Math.max(0, Math.round(x0)), b = Math.min(w - 1, Math.round(x1)), n = 0, t = 0; for (int y = Math.max(0, Math.round(y0)); y <= Math.min(h - 1, Math.round(y1)); y += 3) for (int x = a; x <= b; x += 3) { t++; if (tree(x, y)) n++; } return t == 0 ? 0 : n / (float) t;
    }
    /** Height of the twig of a slot: a bit more than a third of a piece above the ring below it. */
    float twig(int slot) { return base - up - slot * piece - 0.372f * piece; }

    /**
     * The parts of a branch that are always full of leaf green, measured on 34 branches: for a row (from the twig, up is minus) from which to which column
     * (from the middle of the trunk outwards). Part 0 is the twig, 1 the lower leaf, 2 the upper leaf. For pieces of 75.65 pixels.
     */
    private static final int[][] SHAPE = {
        {0, -8, 48, 108}, {0, -7, 46, 110}, {0, -6, 44, 108}, {0, -5, 32, 62},
        {1, -8, 124, 140}, {1, -7, 122, 144}, {1, -5, 118, 144}, {1, -3, 116, 146}, {1, -1, 120, 142}, {1, 1, 126, 148}, {1, 3, 130, 152}, {1, 5, 134, 154},
        {2, -29, 140, 156}, {2, -27, 134, 154}, {2, -25, 132, 150}, {2, -23, 128, 146}, {2, -21, 124, 142}, {2, -19, 122, 140}};
    final float[] ev = new float[2 * SLOTS];
    private float hideTop, hideFoot, hideL, hideR;         // the time bar hides what lies behind it
    private final int[] in = new int[3], all = new int[3];
    float gameTop() { return gameTop; } float[] hide() { return new float[]{hideTop, hideFoot, hideL, hideR}; }
    /** How much of a branch is there: 0..1, or -1 if it can't be seen. */
    private float branch(int dir, float y0) {
        float u = piece / 75.65f, best = -1;
        for (int shift = -2; shift <= 2; shift += 2) {
            in[0] = in[1] = in[2] = all[0] = all[1] = all[2] = 0; int want = 0;
            for (int[] p : SHAPE) {
                int y = Math.round(y0 + p[1] * u) + shift; for (float c = p[2]; c <= p[3]; c += 3) {
                    want++; int x = Math.round(cx + dir * c * u); if (x < 0 || x >= w || y < gameTop + 2 || y >= h) continue; if (y >= hideTop && y <= hideFoot && x >= hideL && x <= hideR) continue;
                    all[p[0]]++; if (tree(x, y)) in[p[0]]++;
                }
            }
            int n = in[0] + in[1] + in[2], m = all[0] + all[1] + all[2]; if (m < want * 0.3f) return -1; best = Math.max(best, n / (float) m);
        }
        return best;
    }
    int foot;                                       // the lowest slot that still has wood in it (more than 0 while the tree hangs far up)
    private boolean wood(int slot) { float y = base - up - (slot + 0.5f) * piece; return share(cx - half * 0.8f, cx + half * 0.8f, y - 0.22f * piece, y + 0.22f * piece) > 0.3f; }
    private void branches() {
        // from the top down: a piece that was just cut off flies away right where the ground slot is
        foot = SLOTS - 2; while (foot > 0 && wood(foot - 1)) foot--;
        for (int k = 0; k < SLOTS; k++) {
            float y = twig(k), a = branch(-1, y), b = branch(1, y); ev[2 * k] = a; ev[2 * k + 1] = b; side[k] = UNKNOWN; sure[k] = 0; if (a < 0 || b < 0 || k < foot) continue;
            float hi = Math.max(a, b), lo = Math.min(a, b); if (hi > 0.62f && lo < 0.45f) { side[k] = a > b ? L : R; sure[k] = hi - lo; } else if (hi < 0.28f) { side[k] = N; sure[k] = 1 - 2 * hi; }
        }
    }

    private int barY = -1; private float gameTop;
    private boolean green(int x, int y) { int r = px(x, y, 0), g = px(x, y, 1), c = px(x, y, 2); return g * mul > 130 && r * mul < 112 && c * mul < 112 && (g - r) * mul > 55; }
    /** The full part of the bar: green, then yellow, orange and red. The empty part lets the dark tree shine through, but never so bright. */
    private boolean full(int x, int y) { int r = px(x, y, 0), g = px(x, y, 1), c = px(x, y, 2), m = Math.max(r, g); return m > 146 && c < 118 && m - c > 58; }
    /** Finds the rows of the time bar and what it hides. */
    private void findBar() {
        int y0 = (int) (0.22f * h), y1 = (int) (0.38f * h), a = -1, b = -1; hideTop = hideFoot = -9; barY = -1;
        for (int y = y0; y < y1; y++) { int n = 0, m = 0; for (int x = (int) (cx - 0.16f * w); x < cx - half * 1.6f; x += 4) { m++; if (green(x, y)) n++; } if (n > 0.9f * m) { if (a < 0) a = y; b = y; } else if (a >= 0 && y - b > 3) break; }
        if (a < 0 || b - a < 8) return; barY = (a + b) / 2; int l = (int) cx, r = (int) cx; while (l > 1 && (green(l, barY) || l > cx - 0.1f * w)) l--; r = Math.round(2 * cx - l); hideTop = a - 4; hideFoot = b + 3; hideL = l - 5; hideR = r + 5; barFull = r - l - 1; barL = l + 1;
    }
    private int barL; private float scoreTop() { return barY > 0 ? hideFoot + 5 : 0.32f * h; }
    private void timeBar() {
        if (barY < 0) { findBar(); if (barY < 0) return; }
        int x = barL + 2, gap = 0; float end = barL; while (x < barL + barFull + 6 && x < w && gap < 4) { if (full(x, barY)) { end = x + 1; gap = 0; } else gap++; x++; }
        bar = Math.max(0, Math.min(1, (end - barL) / barFull));
    }

    // ---------- the points ----------
    private final Digits digits = new Digits(); private float[] ink = new float[0]; float good, second;
    /** Reads the points, which are expected to lie between a and b; -1 if they can't be read. */
    static boolean blind = false;                   // for tests
    int points(int a, int b) {
        if (blind) return -1;
        int x0 = (int) ((b < 990 ? 0.22f : 0.12f) * w), x1 = (int) ((b < 990 ? 0.78f : 0.88f) * w), y0 = Math.round(scoreTop()), y1 = Math.min(h, Math.round(y0 + 0.085f * h)), iw = x1 - x0, ih = y1 - y0; if (ink.length < iw * ih) ink = new float[iw * ih]; good = second = 0;
        int k = 0; for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) { int o = y * rs + x * ps, m = Math.min(buf[o] & 0xff, Math.min(buf[o + 1] & 0xff, buf[o + 2] & 0xff)); ink[k++] = m <= 178 ? 0 : m >= 246 ? 1 : (m - 178) / 68f; }
        if (!digits.take(ink, iw, ih)) return -1; float tall = digits.foot - digits.top; if (tall < 0.025f * h || tall > 0.075f * h) return -1;
        int n = digits.read(Math.max(0, a), b, 1); good = digits.good; second = digits.second; return good > 0.80f ? n : -1;
    }
}
