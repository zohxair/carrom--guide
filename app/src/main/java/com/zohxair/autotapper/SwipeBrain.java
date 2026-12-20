package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Swipe Fast: four purple boxes in a 2×2 grid, each with a white arrow and a time bar under it. Swiping a box the
 * way its arrow points refills that box's bar and gives it a new arrow (which can point the same way again); a bar
 * running out ends the game. From the recording: the new arrow and the refill show in the same frame, the bar
 * refills over ~0.2 s, a pressed box shows a faded arrow, and the bars drain faster as the game goes on.
 *
 * Each frame: find the boxes, read each arrow (the arrow head is the end whose cross-section is widest) and bar.
 * Every box with a readable arrow that isn't waiting on an earlier swipe gets swiped; boxes go out as one gesture of
 * staggered strokes (lowest bar first), and a box stays locked until its bar jumps up or its arrow changes.
 * Units: capture pixels (half the screen).
 */
public abstract class SwipeBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean DBG = false;
    static boolean white(int c) { return (c >> 16 & 0xff) > 225 && (c >> 8 & 0xff) > 225 && (c & 0xff) > 225; }
    static boolean boxCol(int c) {
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return r >= 125 && r <= 170 && g >= 50 && g <= 85 && b >= 170 && b <= 220;
    }

    // layout
    boolean layout; final int[] bx0 = new int[4], bx1 = new int[4], by0 = new int[4], by1 = new int[4];
    private int layoutAge = 999;
    // per box
    final char[] dir = new char[4]; final float[] bar = new float[4]; final int[] whiteN = new int[4];
    final boolean[] locked = new boolean[4]; final char[] lockDir = new char[4]; final float[] lockBar = new float[4];
    final double[] lockFrom = new double[4], lockUntil = new double[4];
    int swipes = 0, misses = 0;
    double busyUntil = 0, lastSeen = 0;
    String state = "";
    final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() > 60000) log.delete(0, 20000); log.append(m).append('\n'); }

    // gesture to send
    static final long STROKE_MS = 40, GAP_MS = 55;
    final float[] sx0 = new float[4], sy0 = new float[4], sx1 = new float[4], sy1 = new float[4];
    int nSwipe = 0;

    void reset() { for (int i = 0; i < 4; i++) locked[i] = false; busyUntil = 0; layoutAge = 999; swipes = 0; misses = 0; }

    // ---------- seeing ----------
    /** Two runs of box-coloured columns and two of rows = the grid. */
    private boolean findLayout() {
        int y0 = (int) (0.25f * h), y1 = (int) (0.97f * h);
        int[] col = new int[w], row = new int[h];
        for (int y = y0; y < y1; y += 2) for (int x = 0; x < w; x += 2) if (boxCol(px(x, y))) { col[x]++; row[y]++; }
        int[] cr = runs(col, 0, w, 2, (int) (0.12f * (y1 - y0) / 2));
        int[] rr = runs(row, y0, y1, 2, (int) (0.12f * w / 2));
        if (cr == null || rr == null) return false;
        int bw = cr[1] - cr[0], bh = rr[1] - rr[0];
        if (bw < 0.25f * w || bh < 0.10f * h || Math.abs((cr[3] - cr[2]) - bw) > 0.08f * w || Math.abs((rr[3] - rr[2]) - bh) > 0.05f * h) return false;
        for (int r = 0; r < 2; r++) for (int c = 0; c < 2; c++) {
            int i = r * 2 + c;
            bx0[i] = cr[2 * c]; bx1[i] = cr[2 * c + 1]; by0[i] = rr[2 * r]; by1[i] = rr[2 * r + 1];
        }
        return true;
    }
    /** The two longest runs of indices whose count is ≥ min (gaps of a few px allowed), in order. */
    private static int[] runs(int[] a, int from, int to, int step, int min) {
        int[] best = new int[4]; int nb = 0;
        int[] all = new int[40]; int na = 0;
        int s = -1, last = -1;
        for (int i = from; i < to; i += step) {
            if (a[i] >= min) { if (s < 0) s = i; last = i; }
            else if (s >= 0 && i - last > 8) { if (na < 40) { all[na++] = s; all[na++] = last + step; } s = -1; }
        }
        if (s >= 0 && na < 40) { all[na++] = s; all[na++] = last + step; }
        // two longest
        int i1 = -1, i2 = -1;
        for (int k = 0; k < na; k += 2) {
            int len = all[k + 1] - all[k];
            if (i1 < 0 || len > all[i1 + 1] - all[i1]) { i2 = i1; i1 = k; }
            else if (i2 < 0 || len > all[i2 + 1] - all[i2]) i2 = k;
        }
        if (i1 < 0 || i2 < 0) return null;
        int a1 = Math.min(i1, i2), a2 = Math.max(i1, i2);
        best[0] = all[a1]; best[1] = all[a1 + 1]; best[2] = all[a2]; best[3] = all[a2 + 1];
        return best;
    }

    /** Arrow direction in box i: 'U','D','L','R', '.' (none / faded). */
    private char readArrow(int i) {
        int x0 = bx0[i] + 6, x1 = bx1[i] - 6, y0 = by0[i] + 6, y1 = by1[i] - 8;
        int n = 0, ax = w, bxm = -1, ay = h, bym = -1;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) if (white(px(x, y))) {
            n++; if (x < ax) ax = x; if (x > bxm) bxm = x; if (y < ay) ay = y; if (y > bym) bym = y;
        }
        whiteN[i] = n;
        int bw = bx1[i] - bx0[i];
        if (n < 0.012f * bw * bw) return '.';
        // the arrow is ~10% longer than it is wide, and its mass sits toward the head (the chevron's two wings)
        int ww = bxm - ax + 1, hh = bym - ay + 1;
        long sx = 0, sy = 0;
        for (int y = ay; y <= bym; y++) for (int x = ax; x <= bxm; x++) if (white(px(x, y))) { sx += x; sy += y; }
        float ox = sx / (float) n - (ax + bxm) * 0.5f, oy = sy / (float) n - (ay + bym) * 0.5f;
        float unit = Math.max(ww, hh) / 56f;                  // offsets measured ≈ 2.4 px on a 56-px arrow
        if (DBG) System.out.println("box " + i + " n " + n + " w " + ww + " h " + hh + " ox " + ox + " oy " + oy);
        boolean vertical = hh > ww + 2 * unit ? true : ww > hh + 2 * unit ? false : Math.abs(oy) > Math.abs(ox);
        float o = vertical ? oy : ox;
        if (Math.abs(o) < 1.0f * unit) return '.';
        if (vertical) return o < 0 ? 'U' : 'D';
        return o < 0 ? 'L' : 'R';
    }

    /** How many rows (cols=true: over columns a..b) / columns (over rows a..b) contain white. */
    private int span(int a, int b, int c0, int c1, boolean cols) {
        int n = 0;
        if (cols) { for (int y = c0; y <= c1; y++) { for (int x = a; x < b; x++) if (white(px(x, y))) { n++; break; } } }
        else { for (int x = c0; x <= c1; x++) { for (int y = a; y < b; y++) if (white(px(x, y))) { n++; break; } } }
        return n;
    }

    /** Time left in box i's bar (0..1 of the bar's length), or -1. */
    private float readBar(int i) {
        int x0 = bx0[i] + 4, x1 = bx1[i] - 4;
        float best = -1; int bestTot = 0;
        for (int y = by1[i] - 4; y < Math.min(h, by1[i] + 16); y++) {
            int rem = 0, dark = 0;
            for (int x = x0; x < x1; x++) {
                int c = px(x, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
                if (g > 90 || r > 180) rem++;
                else if (r < 108 && g < 60 && b > 105 && b < 150) dark++;
            }
            int tot = rem + dark;
            if (tot > bestTot) { bestTot = tot; best = rem / (float) Math.max(1, x1 - x0); }
        }
        return bestTot > 0.3f * (x1 - x0) ? best : -1;
    }

    // ---------- deciding ----------
    /** One frame at time t (s). Returns true if a gesture of nSwipe strokes is ready in sx0.. (capture px). */
    boolean onFrame(double t) {
        nSwipe = 0;
        if (!layout || ++layoutAge > 60) {
            boolean ok = findLayout();
            if (ok) { layout = true; layoutAge = 0; }
            else if (!layout || layoutAge > 90) { layout = false; state = "no boxes"; return false; }
        }
        int seen = 0;
        for (int i = 0; i < 4; i++) { dir[i] = readArrow(i); bar[i] = readBar(i); if (dir[i] != '.' || bar[i] >= 0) seen++; }
        if (seen < 3) { layoutAge = 999; state = "no boxes"; return false; }
        lastSeen = t;
        // unlock boxes whose swipe has landed (bar jumped up / new arrow) or timed out
        for (int i = 0; i < 4; i++) {
            if (!locked[i]) continue;
            boolean landed = t >= lockFrom[i] && ((bar[i] >= 0 && bar[i] > lockBar[i] + 0.03f) || (dir[i] != '.' && dir[i] != lockDir[i]));
            if (landed) { locked[i] = false; swipes++; }
            else if (t > lockUntil[i]) { locked[i] = false; misses++; log(String.format(Locale.US, "%.2f box %d: swipe %c didn't land", t, i, lockDir[i])); }
            else if (bar[i] >= 0 && bar[i] < lockBar[i] - 0.001f) lockBar[i] = Math.max(bar[i], lockBar[i] - 0.05f);
        }
        if (t < busyUntil) { status(); return false; }
        // ready boxes, lowest bar first
        int[] order = new int[4]; int n = 0;
        for (int i = 0; i < 4; i++) if (!locked[i] && dir[i] != '.') order[n++] = i;
        for (int a = 1; a < n; a++) for (int b = a; b > 0 && bar[order[b]] < bar[order[b - 1]]; b--) { int tmp = order[b]; order[b] = order[b - 1]; order[b - 1] = tmp; }
        for (int k = 0; k < n; k++) {
            int i = order[k];
            float cx = (bx0[i] + bx1[i]) * 0.5f, cy = (by0[i] + by1[i]) * 0.5f;
            float d = 0.22f * (bx1[i] - bx0[i]);
            float dx = dir[i] == 'L' ? -1 : dir[i] == 'R' ? 1 : 0, dy = dir[i] == 'U' ? -1 : dir[i] == 'D' ? 1 : 0;
            sx0[k] = cx - dx * d; sy0[k] = cy - dy * d; sx1[k] = cx + dx * d; sy1[k] = cy + dy * d;
            locked[i] = true; lockDir[i] = dir[i]; lockBar[i] = bar[i] < 0 ? 1 : bar[i];
            double end = t + (k * GAP_MS + STROKE_MS) / 1000.0;
            lockFrom[i] = end - 0.01; lockUntil[i] = end + 0.30;
        }
        nSwipe = n;
        if (n > 0) busyUntil = t + ((n - 1) * GAP_MS + STROKE_MS + 12) / 1000.0;
        status();
        return n > 0;
    }

    private void status() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) sb.append(dir[i]).append(locked[i] ? "*" : "").append(String.format(Locale.US, "%.0f ", Math.max(0, bar[i]) * 100));
        state = "swipes " + swipes + (misses > 0 ? " missed " + misses : "") + " · " + sb;
    }
}
