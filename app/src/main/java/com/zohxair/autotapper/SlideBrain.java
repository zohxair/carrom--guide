package com.zohxair.autotapper;

import java.util.Locale;

/**
 * The hills game (hold to dive, let go to fly): finds the ball and the line of the hills every frame and holds
 * while the ball is on (or about to land on) a downhill, lets go on uphills and while it is rising. That is how the
 * ball builds speed (and gets "Perfect slide!") instead of ploughing into the next hill.
 * Coordinates are capture pixels (half the screen).
 */
public class SlideBrain {
    static final long MS = 1_000_000L;
    byte[] px; int rs, ps, w, h;
    float u = 1f;

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    static int R(int c) { return c >> 16 & 0xff; }
    static int G(int c) { return c >> 8 & 0xff; }
    static int B(int c) { return c & 0xff; }
    static int dist(int a, int b) { return Math.abs(R(a) - R(b)) + Math.abs(G(a) - G(b)) + Math.abs(B(a) - B(b)); }
    /** The ball's lavender fill (and its white rim). */
    static boolean ballPx(int c) {
        int r = R(c), g = G(c), b = B(c);
        if (r > 225 && g > 225 && b > 225) return true;
        return b > 140 && b > r + 15 && b > g + 25 && r > 100 && g > 85;
    }

    // ---------- terrain ----------
    static final int STEP = 2;
    int[] surf;                         // surface row per column/STEP (-1 = none)
    int groundRef;
    boolean terrainOk;

    void terrain() {
        int n = w / STEP;
        if (surf == null || surf.length != n) surf = new int[n];
        int yTop = (int) (h * 0.30f), yRef = (int) (h * 0.92f);
        int good = 0;
        for (int i = 0; i < n; i++) {
            int x = i * STEP;
            int ref = rgb(x, yRef);
            int s = -1;
            for (int y = yTop; y < yRef - 8; y += 2) {
                if (dist(rgb(x, y), ref) < 70 && dist(rgb(x, y + 3), ref) < 70 && dist(rgb(x, y + 7), ref) < 70) {
                    // refine to the exact edge
                    int yy = y;
                    while (yy > yTop && dist(rgb(x, yy - 1), ref) < 70) yy--;
                    s = yy; break;
                }
            }
            surf[i] = s;
            if (s > 0) good++;
        }
        terrainOk = good > n * 0.8f;
    }

    float surfaceAt(float x) {
        int i = Math.round(x / STEP);
        if (i < 0 || i >= surf.length) return -1;
        // median of 3 to skip a stray column
        int a = surf[Math.max(0, i - 1)], b = surf[i], c = surf[Math.min(surf.length - 1, i + 1)];
        int m = Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
        return m;
    }

    /** Ground slope (dy/dx, + = downhill to the right) around x, fitted over +-span px. NaN if unknown. */
    float slopeAt(float x, float span) {
        int i0 = Math.max(0, Math.round((x - span) / STEP)), i1 = Math.min(surf.length - 1, Math.round((x + span) / STEP));
        int n = 0; double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (int i = i0; i <= i1; i++) {
            if (surf[i] < 0) continue;
            double xx = i * STEP, yy = surf[i];
            n++; sx += xx; sy += yy; sxx += xx * xx; sxy += xx * yy;
        }
        if (n < 4) return Float.NaN;
        double d = n * sxx - sx * sx;
        return (float) ((n * sxy - sx * sy) / d);
    }

    // ---------- ball ----------
    boolean ballSeen; float bx, by, br;
    private int[] gridCnt; private int gw, gh;

    void ball() {
        int cell = (int) (16 * u);
        gw = w / cell + 1; gh = h / cell + 1;
        if (gridCnt == null || gridCnt.length != gw * gh) gridCnt = new int[gw * gh];
        java.util.Arrays.fill(gridCnt, 0);
        int yTop = (int) (h * 0.10f), yBot = (int) (h * 0.95f);
        for (int y = yTop; y < yBot; y += 2)
            for (int x = 0; x < w; x += 2) {
                int c = rgb(x, y);
                if (!ballPx(c)) continue;
                float s = surfaceAt(x);
                if (s > 0 && y > s - 1) continue;                 // in or under the ground
                if (R(c) > 225 && G(c) > 225 && B(c) > 225 && y < h * 0.34f) continue;   // white HUD text
                gridCnt[(y / cell) * gw + x / cell]++;
            }
        // best 2x2 block of cells
        int best = 0, bi = -1;
        for (int j = 0; j < gh - 1; j++)
            for (int i = 0; i < gw - 1; i++) {
                int v = gridCnt[j * gw + i] + gridCnt[j * gw + i + 1] + gridCnt[(j + 1) * gw + i] + gridCnt[(j + 1) * gw + i + 1];
                if (v > best) { best = v; bi = j * gw + i; }
            }
        ballSeen = best >= 12;
        if (!ballSeen) return;
        int ci = bi % gw, cj = bi / gw;
        int x0 = Math.max(0, (ci - 1) * cell), x1 = Math.min(w - 1, (ci + 3) * cell), y0 = Math.max(0, (cj - 1) * cell), y1 = Math.min(h - 1, (cj + 3) * cell);
        long sx = 0, sy = 0; int n = 0, minX = w, maxX = 0, minY = h, maxY = 0;
        for (int y = y0; y <= y1; y++)
            for (int x = x0; x <= x1; x++) {
                int c = rgb(x, y);
                if (!ballPx(c)) continue;
                float s = surfaceAt(x);
                if (s > 0 && y > s - 1) continue;
                sx += x; sy += y; n++;
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y;
            }
        if (n < 10) { ballSeen = false; return; }
        bx = (float) sx / n; by = (float) sy / n;
        br = Math.max(4, Math.min(maxX - minX, maxY - minY) / 2f);
    }

    // ---------- scroll of the hills (to look ahead by the ball's speed) ----------
    private int[] prevSurf;
    float scrollRate = 0;        // px/s the hills move left on screen
    private void scroll(float dt) {
        if (prevSurf == null || prevSurf.length != surf.length) { prevSurf = surf.clone(); return; }
        int n = surf.length, best = 0; long bestE = Long.MAX_VALUE;
        int maxS = (int) (40 * u / STEP) + 2;
        for (int s = -2; s <= maxS; s++) {
            long e = 0; int k = 0;
            for (int i = Math.max(0, -s); i < n && i + s < n; i += 2) {
                int a = surf[i], b = prevSurf[i + s];
                if (a < 0 || b < 0) continue;
                e += Math.abs(a - b); k++;
            }
            if (k < n / 4) continue;
            e = e * 1000 / k;
            if (e < bestE) { bestE = e; best = s; }
        }
        float r = best * STEP / Math.max(1e-3f, dt);
        if (r >= 0 && r < 4000 * u && (scrollRate < 50 * u || r < scrollRate * 2.5f)) scrollRate += (r - scrollRate) * 0.12f;
        System.arraycopy(surf, 0, prevSurf, 0, n);
    }

    // ---------- decisions ----------
    float lat = 0.06f;           // finger -> game, s
    boolean holding = false;
    float heightAbove, hRate, slopeNow, slopeAim;
    boolean onGround;
    private long lastFt = 0, lastToggle = 0;
    private final float[] hh = new float[16]; private final long[] ht = new long[16]; private int hp = 0, hc = 0;
    int frames = 0;
    final StringBuilder log = new StringBuilder();
    private int logLines = 0;
    synchronized void log(String s) {
        if (logLines > 6000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }

    void reset() { holding = false; lastFt = 0; prevSurf = null; scrollRate = 0; frames = 0; hc = 0; lastToggle = 0; }

    /** +1 press, -1 release, 0 keep. */
    int onFrame(long ft, long t0) {
        u = w / 540f;
        terrain();
        if (!terrainOk) return holding ? -1 : 0;
        float dt = lastFt > 0 ? (ft - lastFt) / 1e9f : 1 / 120f;
        if (dt <= 0 || dt > 0.2f) dt = 1 / 120f;
        lastFt = ft;
        scroll(dt);
        ball();
        frames++;
        if (!ballSeen) return holding ? -1 : 0;
        float s = surfaceAt(bx);
        if (s < 0) return 0;
        heightAbove = s - (by + br);
        // rise/fall rate: straight-line fit over the last ~80 ms
        hh[hp] = heightAbove; ht[hp] = ft; hp = (hp + 1) % hh.length; hc = Math.min(hc + 1, hh.length);
        {
            int n = 0; double sx = 0, sy = 0, sxx = 0, sxy = 0;
            for (int i = 1; i <= hc; i++) {
                int k = (hp - i + hh.length) % hh.length;
                double t = (ht[k] - ft) / 1e9;
                if (-t > 0.08) break;
                n++; sx += t; sy += hh[k]; sxx += t * t; sxy += t * hh[k];
            }
            double d = n * sxx - sx * sx;
            if (n >= 3 && Math.abs(d) > 1e-12) hRate = (float) ((n * sxy - sx * sy) / d);
        }
        onGround = heightAbove < 5 * u + br * 0.3f;
        boolean nearGround = heightAbove < 22 * u + br * 0.5f;    // skipping over a bump: still follow the ground
        // where the ball will be when a command lands
        float ahead = scrollRate * (lat + 0.02f);
        slopeNow = slopeAt(bx + ahead, 14 * u);
        boolean want;
        if (onGround || (nearGround && hRate < 150 * u)) {
            want = !Float.isNaN(slopeNow) && (holding ? slopeNow > -0.03f : slopeNow > 0.06f);
        } else if (hRate > 40 * u) {
            want = false;                                     // still rising: let it fly
        } else {
            // falling: aim for where it will touch down; hold to dive onto a downhill (only when landing is close,
            // high up it just glides)
            float tl = hRate < -30 * u ? heightAbove / -hRate : 9f;
            if (tl > 0.40f) { want = false; slopeAim = Float.NaN; }
            else {
                float xa = bx + scrollRate * (tl + lat);
                slopeAim = slopeAt(Math.min(w - 4, xa), 18 * u);
                want = !Float.isNaN(slopeAim) && (holding ? slopeAim > 0.0f : slopeAim > 0.08f);
            }
        }
        if (want == holding) return 0;
        if (ft - lastToggle < 60 * MS) return 0;                // no flicker
        lastToggle = ft;
        holding = want;
        log(String.format(Locale.US, "%d %s ball (%.0f,%.0f) up %.0f rate %.0f ground %b slope %.2f aim %.2f scroll %.0f", (ft - t0) / MS,
                want ? "HOLD" : "LET GO", bx, by, heightAbove, hRate, onGround, slopeNow, slopeAim, scrollRate));
        return want ? 1 : -1;
    }
}
