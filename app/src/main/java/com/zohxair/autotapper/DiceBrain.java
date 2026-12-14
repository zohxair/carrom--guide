package com.zohxair.autotapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads the "Dice Roll" game: four white dice in a 2x2 block, a keypad underneath. Plain Java (no Android
 * classes) so it can be tested on recorded frames.
 *
 *  - Dice: white pixels between the timer and the keypad. Row and column profiles give the 2x2 grid; each die
 *    must be a proper upright square (while they tumble they are tilted and shaded, so they fail that), and
 *    the dark blobs inside it are its pips. The same reading in two frames in a row = settled.
 *  - Keypad: the white digits near the bottom form 4 rows (1 2 3 / 4 5 6 / 7 8 9 / 0 ⌫) and 3 columns.
 */
final class DiceBrain {
    byte[] px;
    int rs, ps, w, h;

    // keypad centres in capture px (index = digit, 10 = backspace)
    final float[] keyX = new float[11], keyY = new float[11];
    boolean keysOk = false;
    int keyTop = -1;                       // top of the keypad (dice are above this)

    // the bot's own panel (capture px): ignored when looking for white
    volatile int exL = -1, exT = -1, exR = -1, exB = -1;

    // last reading
    final int[] pips = new int[4];
    final int[][] box = new int[4][4];     // x0,y0,x1,y1 per die (TL, TR, BL, BR)
    String why = "";

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    /** White, and not on the bot's own panel. */
    boolean wpx(int x, int y) { return !(x >= exL && x <= exR && y >= exT && y <= exB) && white(rgb(x, y)); }
    static boolean white(int c) { return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) > 200 && (c & 0xff) > 200; }
    /** pip ink: clearly darker than the white face (navy on screen; washed-out blue on camera footage) */
    static boolean dark(int c) { return (c >> 16 & 0xff) + (c >> 8 & 0xff) + (c & 0xff) < 560; }
    float squareTol = 0.12f;               // how far from square a settled die may be

    /** Runs of counts >= minCount, merging gaps up to gap. */
    static List<int[]> runs(int[] c, int from, int to, int minCount, int gap) {
        List<int[]> out = new ArrayList<>();
        int s = -1, last = -1;
        for (int i = from; i < to; i++) {
            if (c[i] >= minCount) {
                if (s < 0) s = i;
                else if (i - last > gap) { out.add(new int[]{s, last}); s = i; }
                last = i;
            }
        }
        if (s >= 0) out.add(new int[]{s, last});
        return out;
    }

    // ================= keypad =================
    /**
     * The keypad: rows 1 2 3 / 4 5 6 / 7 8 9 have white digits on purple keys, three per row. The bottom row
     * (0 and backspace) is styled differently (dimmer digit, pink icon), so it is placed one row-spacing below
     * the 7 8 9 row instead of being looked for.
     */
    boolean findKeys() {
        int y0 = (int) (h * 0.45f), y1 = (int) (h * 0.985f);
        int[] rowC = new int[h];
        for (int y = y0; y < y1; y++) for (int x = 0; x < w; x += 2) if (white(rgb(x, y))) rowC[y]++;
        List<int[]> rows = runs(rowC, y0, y1, 2, 4);
        // glyph-sized rows (not dice, not the big typed number) that hold three separate digits
        List<int[]> glyph = new ArrayList<>();
        List<float[]> glyphX = new ArrayList<>();
        for (int[] r : rows) {
            int hh = r[1] - r[0] + 1;
            if (hh < h * 0.008f || hh > h * 0.04f) continue;
            int[] colC = new int[w];
            for (int y = r[0]; y <= r[1]; y++) for (int x = 0; x < w; x++) if (white(rgb(x, y))) colC[x]++;
            List<int[]> cols = runs(colC, 0, w, 1, (int) (w * 0.04f));
            if (cols.size() != 3) continue;
            glyph.add(r);
            glyphX.add(new float[]{mid(cols.get(0)), mid(cols.get(1)), mid(cols.get(2))});
        }
        if (glyph.size() < 3) { why = "digit rows " + glyph.size(); return false; }
        // the lowest three evenly spaced rows with matching columns
        for (int end = glyph.size(); end >= 3; end--) {
            int i0 = end - 3;
            float m0 = mid(glyph.get(i0)), m1 = mid(glyph.get(i0 + 1)), m2 = mid(glyph.get(i0 + 2));
            float d1 = m1 - m0, d2 = m2 - m1;
            if (d1 < h * 0.03f || d1 > h * 0.15f || Math.abs(d1 - d2) > 0.2f * d1) { why = "keypad spacing"; continue; }
            float[] cx = new float[3];
            boolean ok = true;
            for (int c = 0; c < 3; c++) {
                float a0 = glyphX.get(i0)[c], a1 = glyphX.get(i0 + 1)[c], a2 = glyphX.get(i0 + 2)[c];
                if (Math.abs(a0 - a1) > w * 0.04f || Math.abs(a1 - a2) > w * 0.04f) ok = false;
                cx[c] = (a0 + a1 + a2) / 3f;
            }
            if (!ok) { why = "keypad columns"; continue; }
            float sp = (m2 - m0) / 2f;
            float[] cy = {m0, m1, m2, m2 + sp};
            if (cy[3] >= h - 2) { why = "keypad off screen"; continue; }
            for (int d = 1; d <= 9; d++) { keyX[d] = cx[(d - 1) % 3]; keyY[d] = cy[(d - 1) / 3]; }
            keyX[0] = cx[1]; keyY[0] = cy[3];
            keyX[10] = cx[2]; keyY[10] = cy[3];
            keyTop = glyph.get(i0)[0];
            keysOk = true;
            learnScreen(cx);
            why = "";
            return true;
        }
        return false;
    }
    static float mid(int[] r) { return (r[0] + r[1]) / 2f; }

    // ================= screen state =================
    // Colours sampled on the keypad when it was found (on each key, beside its digit). The game is on screen
    // while most of them still match; the results screen has no keypad. No fixed colours, so a darker or
    // lighter theme doesn't matter.
    private final int[] refX = new int[10], refY = new int[10], refC = new int[10];

    private void learnScreen(float[] cx) {
        int dx = (int) ((cx[1] - cx[0]) * 0.30f);
        for (int d = 0; d <= 9; d++) {
            refX[d] = Math.min(w - 1, (int) keyX[d] + dx);
            refY[d] = (int) keyY[d];
            refC[d] = rgb(refX[d], refY[d]);
        }
    }

    boolean gameScreen() {
        if (!keysOk) return false;
        int ok = 0;
        for (int d = 0; d <= 9; d++) {
            int c = rgb(refX[d], refY[d]), r = refC[d];
            int diff = Math.abs((c >> 16 & 0xff) - (r >> 16 & 0xff)) + Math.abs((c >> 8 & 0xff) - (r >> 8 & 0xff)) + Math.abs((c & 0xff) - (r & 0xff));
            if (diff <= 70) ok++;
        }
        return ok >= 7;
    }

    /** Mean die size (px) of the last reading. */
    float size() {
        float s = 0;
        for (int k = 0; k < 4; k++) s += (box[k][2] - box[k][0] + 1) + (box[k][3] - box[k][1] + 1);
        return s / 8f;
    }

    /**
     * The typed number turns green when it is right. A correct first digit can show green on its own, so for a
     * two-digit answer the green has to be as wide as two digits. yTop = just below the dice.
     */
    boolean greenAnswer(int digits, int yTop) {
        float a = scanNumber(yTop, true);
        return a > 0 && (digits < 2 || a >= 1.0f);
    }

    /** Width/height of whatever number is typed (white or green); 0 if nothing is typed. */
    float numberAspect(int yTop) { return scanNumber(yTop, false); }

    private float scanNumber(int yTop, boolean greenOnly) {
        int y0 = Math.max(0, yTop), y1 = keyTop > 0 ? keyTop - 2 : (int) (h * 0.7f);
        int c = 0, x0 = w, x1 = -1, ya = h, yb = -1;
        for (int y = y0; y < y1; y += 2) for (int x = w / 8; x < w * 7 / 8; x += 2) {
            int v = rgb(x, y), r = v >> 16 & 0xff, g = v >> 8 & 0xff, b = v & 0xff;
            boolean green = g > 150 && g - r > 45 && g - b > 35;
            if (green || (!greenOnly && r > 200 && g > 200 && b > 200)) {
                c++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < ya) ya = y; if (y > yb) yb = y;
            }
        }
        if (c < 20) return 0;
        return (x1 - x0 + 2f) / (yb - ya + 2f);
    }


    // ================= dice =================
    private final int[] rowW = new int[4096], colW = new int[4096];

    /** Reads the four dice. Returns the total (4..24) or -1 with the reason in 'why'. */
    int read() {
        // from below the header (badge, timer text and dots are thinner than a die) down to the keypad
        int yA = (int) (h * 0.10f), yB = keyTop > 0 ? keyTop - (int) (h * 0.02f) : (int) (h * 0.66f);
        int eL = exL, eT = exT, eR = exR, eB = exB;
        for (int y = yA; y < yB; y++) {
            int c = 0;
            boolean inEx = y >= eT && y <= eB;
            for (int x = 0; x < w; x += 2) {
                if (inEx && x >= eL && x <= eR) continue;
                if (white(rgb(x, y))) c++;
            }
            rowW[y] = c;
        }
        int minRow = Math.max(4, (int) (w * 0.04f));          // a die row is wide: two dice side by side
        List<int[]> rows = runs(rowW, yA, yB, minRow, 3);
        List<int[]> big = new ArrayList<>();
        for (int[] r : rows) if (r[1] - r[0] + 1 >= h * 0.055f) big.add(r);
        if (big.size() < 2) { why = "rows " + big.size(); return -1; }
        int total = 0;
        for (int ri = 0; ri < 2; ri++) {
            int[] r = big.get(ri);
            for (int x = 0; x < w; x++) colW[x] = 0;
            for (int y = r[0]; y <= r[1]; y += 2) for (int x = 0; x < w; x++) if (wpx(x, y)) colW[x]++;
            List<int[]> cols = runs(colW, 0, w, Math.max(2, (r[1] - r[0]) / 8), 3);
            List<int[]> dice = new ArrayList<>();
            for (int[] c : cols) if (c[1] - c[0] + 1 >= w * 0.06f) dice.add(c);
            if (dice.size() != 2) { why = "row " + ri + " dice " + dice.size(); return -1; }
            for (int ci = 0; ci < 2; ci++) {
                int[] c = dice.get(ci);
                int k = ri * 2 + ci;
                // tight box of this die's white pixels
                int x0 = w, x1 = -1, y0 = h, y1 = -1, wc = 0;
                for (int y = r[0]; y <= r[1]; y++) for (int x = c[0]; x <= c[1]; x++) if (wpx(x, y)) {
                    if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; wc++;
                }
                int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
                if (bw < 12 || bh < 12) { why = "die " + k + " small"; return -1; }
                // upright square, mostly white (tumbling dice are tilted, shaded and lopsided)
                if (Math.abs(bw - bh) > squareTol * Math.max(bw, bh)) { why = String.format(Locale.US, "die %d not square %dx%d", k, bw, bh); return -1; }
                box[k][0] = x0; box[k][1] = y0; box[k][2] = x1; box[k][3] = y1;
                int n = countPips(x0, y0, x1, y1);
                float fill = (wc + darkArea) / (float) (bw * bh);
                if (fill < 0.78f) { why = String.format(Locale.US, "die %d fill %.2f", k, fill); return -1; }
                if (n < 1 || n > 6) { why = "die " + k + " pips " + n; return -1; }
                pips[k] = n;
                total += n;
            }
        }
        why = "";
        return total;
    }

    private int darkArea;
    private int[] stack = new int[8192];
    private boolean[] seen = new boolean[256 * 256];

    /** Dark blobs inside the die (inset a little from the rounded edge), of pip size. */
    private int countPips(int x0, int y0, int x1, int y1) {
        int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
        int ix = Math.max(1, bw / 14), iy = Math.max(1, bh / 14);
        int ax = x0 + ix, ay = y0 + iy, bx = x1 - ix, by = y1 - iy;
        int gw = bx - ax + 1, gh = by - ay + 1;
        if (gw * gh > seen.length) seen = new boolean[gw * gh];
        java.util.Arrays.fill(seen, 0, gw * gh, false);
        int count = 0; darkArea = 0;
        float area = bw * bh, minA = area * 0.004f, maxA = area * 0.06f;
        for (int y = ay; y <= by; y++) for (int x = ax; x <= bx; x++) {
            int i = (y - ay) * gw + (x - ax);
            if (seen[i] || !dark(rgb(x, y))) continue;
            // flood fill this blob
            int sp = 0, a = 0;
            stack[sp++] = i; seen[i] = true;
            while (sp > 0) {
                int j = stack[--sp]; a++;
                int jx = j % gw, jy = j / gw;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int nx = jx + dx, ny = jy + dy;
                    if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue;
                    int q = ny * gw + nx;
                    if (seen[q]) continue;
                    if (!dark(rgb(ax + nx, ay + ny))) continue;
                    seen[q] = true;
                    if (sp >= stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2);
                    stack[sp++] = q;
                }
            }
            darkArea += a;
            if (a >= minA && a <= maxA) count++;
            else if (a > maxA) return -1;                // a big dark area: not a clean die face
        }
        return count;
    }
}
