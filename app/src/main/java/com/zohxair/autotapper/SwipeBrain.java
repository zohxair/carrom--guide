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
    static boolean white(int c) { return (c >> 16 & 0xff) > 215 && (c >> 8 & 0xff) > 215 && (c & 0xff) > 215; }
    static boolean boxCol(int c) {
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return r >= 125 && r <= 170 && g >= 50 && g <= 85 && b >= 170 && b <= 220;
    }

    // layout
    boolean layout; final int[] bx0 = new int[4], bx1 = new int[4], by0 = new int[4], by1 = new int[4];
    private int layoutAge = 999, lostFrames = 0;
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

    void reset() { for (int i = 0; i < 4; i++) locked[i] = false; busyUntil = 0; layoutAge = 999; layout = false; swipes = 0; misses = 0; }

    // ---------- seeing ----------
    // Box colours differ from phone to phone (colour modes), so the grid is found from the 4 white arrows instead:
    // four arrow-sized white blobs in a 2×2 rectangle; each box is centred on its arrow (box ≈ 0.93 × the spacing
    // wide, 0.89 × tall in the recording) and its time bar sits just under it.
    final float[] acx = new float[4], acy = new float[4];
    float pitchX, pitchY;
    private boolean[] grid; private int[] stack;
    private final float[] blX = new float[64], blY = new float[64]; private int nBl;

    private boolean findLayout() {
        int gw = w / 2, gh = h / 2;
        if (grid == null || grid.length != gw * gh) { grid = new boolean[gw * gh]; stack = new int[gw * gh]; }
        int y0 = (int) (0.18f * gh), y1 = gh - 2;
        for (int gy = 0; gy < gh; gy++) for (int gx = 0; gx < gw; gx++) grid[gy * gw + gx] = gy >= y0 && gy < y1 && white(px(gx * 2, gy * 2));
        nBl = 0;
        float minS = 0.045f * gw, maxS = 0.20f * gw;
        for (int st = 0; st < gw * gh && nBl < 64; st++) {
            if (!grid[st]) continue;
            int sp = 0; stack[sp++] = st; grid[st] = false;
            int n = 0, ax = gw, bx = -1, ay = gh, by = -1; long sx = 0, sy = 0;
            while (sp > 0) {
                int q = stack[--sp], qx = q % gw, qy = q / gw;
                n++; sx += qx; sy += qy;
                if (qx < ax) ax = qx; if (qx > bx) bx = qx; if (qy < ay) ay = qy; if (qy > by) by = qy;
                if (qx > 0 && grid[q - 1]) { grid[q - 1] = false; stack[sp++] = q - 1; }
                if (qx < gw - 1 && grid[q + 1]) { grid[q + 1] = false; stack[sp++] = q + 1; }
                if (qy > 0 && grid[q - gw]) { grid[q - gw] = false; stack[sp++] = q - gw; }
                if (qy < gh - 1 && grid[q + gw]) { grid[q + gw] = false; stack[sp++] = q + gw; }
            }
            int bw = bx - ax + 1, bh = by - ay + 1;
            if (bw < minS || bh < minS || bw > maxS || bh > maxS) continue;
            float asp = bw / (float) bh, fill = n / (float) (bw * bh);
            if (asp < 0.7f || asp > 1.43f || fill < 0.2f || fill > 0.75f) continue;
            blX[nBl] = (ax + bx + 1) * 1f; blY[nBl] = (ay + by + 1) * 1f; nBl++;    // centre in capture px
        }
        // four blobs at the corners of a rectangle, spacing ≈ 0.3–0.6 of the width, about as tall as wide
        float tol = 0.035f * w, bestErr = Float.MAX_VALUE; int[] best = null;
        for (int i = 0; i < nBl; i++) for (int j = 0; j < nBl; j++) {
            if (j == i) continue;
            float dx = blX[j] - blX[i];
            if (Math.abs(blY[j] - blY[i]) > tol || dx < 0.30f * w || dx > 0.62f * w) continue;      // i top-left, j top-right
            for (int k = 0; k < nBl; k++) {
                if (k == i || k == j) continue;
                float dy = blY[k] - blY[i];
                if (Math.abs(blX[k] - blX[i]) > tol || dy < 0.75f * dx || dy > 1.3f * dx) continue;  // k bottom-left
                for (int l = 0; l < nBl; l++) {
                    if (l == i || l == j || l == k) continue;
                    float e = Math.abs(blX[l] - blX[j]) + Math.abs(blY[l] - blY[k]);
                    if (e > 2 * tol) continue;
                    if (e < bestErr) { bestErr = e; best = new int[]{i, j, k, l}; }
                }
            }
        }
        if (best == null) return false;
        for (int q = 0; q < 4; q++) { acx[q] = blX[best[q]]; acy[q] = blY[best[q]]; }
        pitchX = ((acx[1] - acx[0]) + (acx[3] - acx[2])) * 0.5f;
        pitchY = ((acy[2] - acy[0]) + (acy[3] - acy[1])) * 0.5f;
        for (int q = 0; q < 4; q++) {
            bx0[q] = Math.round(acx[q] - 0.466f * pitchX); bx1[q] = Math.round(acx[q] + 0.466f * pitchX);
            by0[q] = Math.round(acy[q] - 0.44f * pitchY); by1[q] = Math.round(acy[q] + 0.44f * pitchY);
            bx0[q] = Math.max(0, bx0[q]); bx1[q] = Math.min(w - 1, bx1[q]); by0[q] = Math.max(0, by0[q]); by1[q] = Math.min(h - 1, by1[q]);
        }
        return true;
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

    /** Time left in box i's bar (share of the box width still coloured cyan / orange / red), or -1. */
    private float readBar(int i) {
        int x0 = bx0[i] + 2, x1 = bx1[i] - 2;
        int best = 0;
        int ya = by1[i] - (int) (0.03f * pitchY), yb = Math.min(h, by1[i] + (int) (0.10f * pitchY));
        for (int y = ya; y < yb; y++) {
            int rem = 0;
            for (int x = x0; x < x1; x++) {
                int c = px(x, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
                if ((g > 110 && r < 110 && b > 150) || (r > 190 && b < 100 && g < 190)) rem++;
            }
            if (rem > best) best = rem;
        }
        return best < 2 ? -1 : best / (float) (x1 - x0);
    }

    // ---------- deciding ----------
    /** One frame at time t (s). Returns true if a gesture of nSwipe strokes is ready in sx0.. (capture px). */
    boolean onFrame(double t) {
        nSwipe = 0;
        if (!layout || ++layoutAge > 45) {
            boolean ok = findLayout();
            if (ok) { if (!layout) log(String.format(Locale.US, "%.2f grid found: arrows at %.0f,%.0f  spacing %.0f x %.0f", t, acx[0], acy[0], pitchX, pitchY)); layout = true; layoutAge = 0; }
            else if (!layout) { state = "looking for the 4 arrows… (" + nBl + " arrow-like shapes)"; return false; }
        }
        int seen = 0;
        for (int i = 0; i < 4; i++) { dir[i] = readArrow(i); bar[i] = readBar(i); if (dir[i] != '.') seen++; }
        if (seen < 2) { if (++lostFrames > 20) { layout = false; lostFrames = 0; } state = "boxes lost"; return false; }
        lostFrames = 0;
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
