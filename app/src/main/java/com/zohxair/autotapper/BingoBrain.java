package com.zohxair.autotapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Head of the bot for "Bingo!". A row of numbered balls runs to the left above a grid of numbers. As soon as a ball shows a number that is in the
 * grid, that tile has to be tapped; a wrong tap or a match that gets past the line costs one of three lives. Every ball that is dealt with is a point.
 *
 * Nothing is taken for granted about the grid: every dark number on a white tile below the row counts, however many there are.
 */
final class BingoBrain {
    byte[] buf; int rs, ps, w, h;

    static final class Ball { int id; float x; double t, first; float[] votes = new float[100]; int num = -1, reads = 0; float sure = 0; boolean seen; boolean full; double tapped = -9; int looks = 0; double t0 = -1; float x0; }
    static final class Tile { float x, y, l, r, a, b; int num = -1, same = 0; long hash; double tapT = -9; int tapNum = -1; boolean seen; double since; int tries = 0; float good; }

    final List<Ball> balls = new ArrayList<>(); final List<Tile> tiles = new ArrayList<>();
    // the row
    boolean lane; int laneTop, laneFoot, laneL, laneR; float lineX, size; private double laneT = -9, laneLook = -9;
    float speed = 0; private int ids = 0; int passed = 0, matched = 0, wrong = 0;
    final StringBuilder log = new StringBuilder(); private double since; int lives = -1; private float heartFull = 0; boolean lifeLost = false;

    static final int LOOK = 0, START = 1, PLAY = 2, OVER = 3; int phase = LOOK; String state = "looking for the row of balls…"; private double dimSince = -1, startTap = -9; double lat = 0.075;

    // what to tap
    static final int MAXGO = 6; final float[] goX = new float[MAXGO], goY = new float[MAXGO]; int nGo = 0; private final Tile[] goTile = new Tile[MAXGO]; private final Ball[] goBall = new Ball[MAXGO]; boolean goStart = false;

    private final Digits digits = new Digits(); private float[] ink = new float[0];

    void note(double t, String s) { if (log.length() > 160000) log.replace(20000, 90000, "\n[...]\n"); log.append(String.format(Locale.US, "%.3f %s\n", t - since, s)); }
    void reset(double now) { balls.clear(); tiles.clear(); lane = false; laneT = laneLook = -9; speed = 0; passed = matched = wrong = 0; since = now; lives = -1; heartFull = 0; points = pointsMiss = 0; pointsLook = -9; phase = LOOK; dimSince = -1; startTap = -9; nGo = 0; goStart = false; state = "looking for the row of balls…"; lifeLost = false; }

    private int px(int x, int y, int c) { return buf[y * rs + x * ps + c] & 0xff; }
    /** The pale blue-green of the row; the page behind it is a little redder and bluer. */
    private boolean laneAt(int x, int y) { int o = y * rs + x * ps, r = buf[o] & 0xff, g = buf[o + 1] & 0xff, b = buf[o + 2] & 0xff; return g - r >= 9 && g - r <= 30 && b - g <= 4 && b - g >= -8 && r > 195 && r < 242 && g > 225; }

    void onFrame(double t, double now) {
        nGo = 0; goStart = false; lifeLost = false; if (phase == OVER) return;
        if (!lane || t - laneLook > 1.0) { boolean had = lane; laneLook = t; lane = findLane(); if (lane && !had) note(t, String.format(Locale.US, "row %d..%d, %d..%d, line at %.0f", laneTop, laneFoot, laneL, laneR, lineX)); }
        else if (!laneStill()) lane = false;
        if (!lane) { noLane(t, now); return; }
        laneT = t; dimSince = -1; if (phase != PLAY) { phase = PLAY; state = "playing"; note(t, "the row is there"); }
        hearts(t); if (t - pointsLook > 0.2) { pointsLook = t; readPoints(t); } findBalls(t); findTiles(t); decide(t, now);
    }

    private void noLane(double t, double now) {
        for (Ball b : balls) b.seen = false;
        if (phase == PLAY) { if (t - laneT > 1.5) { phase = OVER; state = "over"; note(t, summary()); } return; }
        // the start screen: everything dark grey, a pulsing dot shows where to tap
        if (dark(0.02f, 0.36f) && dark(0.98f, 0.36f) && dark(0.02f, 0.52f) && dark(0.98f, 0.52f) && dark(0.02f, 0.66f) && dark(0.98f, 0.66f)) {
            if (dimSince < 0) dimSince = t; phase = START; state = "start screen";
            if (t - dimSince > 0.5 && now - startTap > 1.2) { goX[0] = 0.5f * w; goY[0] = dotY(); nGo = 1; goStart = true; }
        } else { dimSince = -1; if (phase == START && now - startTap > 1.5) phase = LOOK; if (phase == LOOK) state = "looking for the row of balls…"; }
    }
    String summary() { return String.format(Locale.US, "OVER at %d points: %d tiles tapped, %d lives left, speed %.0f px/s (%.2f of the width)", points, matched, Math.max(0, lives), -speed, -speed / w); }
    private boolean dark(float fx, float fy) { int x = Math.max(1, Math.min(w - 2, (int) (fx * w))), y = (int) (fy * h), r = px(x, y, 0), g = px(x, y, 1), b = px(x, y, 2); return r > 40 && r < 95 && Math.abs(r - g) < 8 && b - r >= 0 && b - r < 12; }
    private float dotY() { double s = 0; int n = 0, x = w / 2; for (int y = (int) (0.70f * h); y < 0.95f * h; y++) { int r = px(x, y, 0), g = px(x, y, 1), b = px(x, y, 2); if (r > 105 && Math.abs(r - g) < 8 && Math.abs(g - b) < 8) { s += y; n++; } } return n > 0.015f * h && n < 0.09f * h ? (float) (s / n) : 0.8265f * h; }

    // ---------- the row ----------
    private boolean findLane() {
        int a = -1, b = -1, bestA = 0, bestB = -1, miss = 0, step = Math.max(1, w / 90);
        for (int y = (int) (0.20f * h); y < 0.62f * h; y++) {
            int n = 0, m = 0; for (int x = (int) (0.05f * w); x < 0.95f * w; x += step) { m++; if (laneAt(x, y)) n++; }
            if (n > 0.18f * m) { if (a < 0) a = y; b = y; miss = 0; if (b - a > bestB - bestA) { bestA = a; bestB = b; } } else if (a >= 0 && ++miss > 2) a = -1;
        }
        int tall = bestB - bestA + 1; if (tall < 0.05f * h || tall > 0.16f * h) return false;
        laneTop = bestA; laneFoot = bestB; laneL = w; laneR = 0; for (int y = laneTop + 1; y < laneFoot; y += 2) { for (int x = 0; x < laneL && x < w; x++) if (laneAt(x, y)) { laneL = x; break; } for (int x = w - 1; x > laneR; x--) if (laneAt(x, y)) { laneR = x; break; } }
        if (laneR - laneL < 0.7f * w) return false;
        size = tall * 0.717f;
        // the line where a ball counts: a thin darker stroke near the left end, seen above and below the balls
        int best = -1, bestN = 0; for (int x = laneL + (int) (0.03f * w); x < laneL + 0.35f * w; x++) { int n = 0; for (int k = 0; k < 6; k++) { int y = k < 3 ? laneTop + 3 + k * 2 : laneFoot - 3 - (k - 3) * 2; if (px(x, y, 0) < 212 && px(x, y, 0) < px(x - 3, y, 0) - 12 && px(x, y, 0) < px(x + 3, y, 0) - 12) n++; } if (n > bestN) { bestN = n; best = x; } }
        lineX = bestN >= 4 ? best : laneL + 0.096f * w; return true;
    }
    /** Is the row still where it was? A few quick samples at its edges. */
    private boolean laneStill() { int n = 0, m = 0, y0 = laneTop + 3, y1 = laneFoot - 3; for (int x = laneL + laneFoot - laneTop; x < laneR - (laneFoot - laneTop); x += w / 24) { m += 2; if (laneAt(x, y0)) n++; if (laneAt(x, y1)) n++; } return n > 0.7f * m; }

    int points = 0; private double pointsLook = -9; private int pointsMiss = 0; float pointsGood;
    /** For the panel: the points as read, or the counted balls if they can't be read. */
    int score() { return pointsMiss > 15 ? Math.max(points, passed) : points; }
    /** The points stand above the row, dark green on the page. */
    private void readPoints(double t) {
        int x0 = (int) (0.30f * w), x1 = (int) (0.70f * w), y1 = laneTop - (int) (0.012f * h), y0 = Math.max(0, laneTop - (int) (0.085f * h)), iw = x1 - x0, ih = y1 - y0; if (ink.length < iw * ih) ink = new float[iw * ih];
        int k = 0; for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) { int g = px(x, y, 0); ink[k++] = g >= 215 ? 0 : g <= 60 ? 1 : (215 - g) / 155f; }
        if (!digits.take(ink, iw, ih)) { pointsMiss++; return; } float tall = digits.foot - digits.top; if (tall < 0.015f * h || tall > 0.06f * h) { pointsMiss++; return; }
        int n = digits.read(points, points + 6 + 10 * Math.min(20, pointsMiss), 1); pointsGood = digits.good; if (n >= 0 && digits.good > 0.84f) { points = n; pointsMiss = 0; } else pointsMiss++;
    }
    private void hearts(double t) {
        int n = 0; int y1 = laneTop - (int) (0.005f * h), y0 = Math.max(0, laneTop - (int) (0.085f * h)); for (int y = y0; y < y1; y += 2) for (int x = 2; x < 0.26f * w; x += 2) { int r = px(x, y, 0), g = px(x, y, 1), b = px(x, y, 2); if (r > 200 && g < 150 && b < 150 && r - g > 80) n++; }
        if (n > heartFull) heartFull = n; if (heartFull < 60) return; int l = Math.round(3f * n / heartFull); if (l != lives) { if (lives >= 0 && l < lives) { lifeLost = true; note(t, "LOST A LIFE at " + points + " points: " + l + " left; " + describe()); } lives = l; }
    }
    String describe() { StringBuilder s = new StringBuilder("row"); for (Ball b : balls) s.append(String.format(Locale.US, " %d@%.0f", b.num, b.x)); s.append(" tiles"); for (Tile q : tiles) s.append(" ").append(q.num); return s.toString(); }

    // ---------- the balls ----------
    /** 1 the full colour of a waiting ball, 2 red (missed), 0 anything else. */
    private int fill(int x, int y) { int o = y * rs + x * ps, r = buf[o] & 0xff, g = buf[o + 1] & 0xff, b = buf[o + 2] & 0xff, hi = Math.max(r, Math.max(g, b)), lo = Math.min(r, Math.min(g, b)); if (hi - lo < 75) return 0; return r > 165 && g < 135 && b < 135 ? 2 : 1; }
    private void findBalls(double t) {
        float cy = (laneTop + laneFoot) / 2f, rad = size / 2, off = 0.63f * rad, half = (float) Math.sqrt(rad * rad - off * off); int ya = Math.round(cy - off), yb = Math.round(cy + off);
        for (Ball b : balls) b.seen = false;
        int a = -1, last = -1, kind = 0; for (int x = laneL; x <= laneR + 1; x++) {
            int k = x > laneR ? 0 : fill(x, ya); if (k != 0 && fill(x, yb) != k) k = 0;
            if (k != 0) { if (a < 0) { a = x; kind = k; } last = x; } else if (a >= 0 && x - last > 2) { ball(t, a, last, kind, half, cy); a = -1; }
        }
        for (int i = balls.size() - 1; i >= 0; i--) { Ball b = balls.get(i); if (!b.seen && t - b.t > 0.12) { balls.remove(i); passed++; if (b.num >= 0 && b.x > lineX + 0.05f * w && b.tapped < 0) note(t, "ball " + b.num + " vanished at " + Math.round(b.x)); } }
    }
    private void ball(double t, int a, int b, int kind, float half, float cy) {
        int len = b - a + 1; if (kind == 2 || len < 0.5f * half) return; boolean full = len > 1.78f * half; float x = full ? (a + b) / 2f : b > laneR - 0.6f * size ? a + half : b - half;
        Ball best = null; float bd = 0.62f * size; for (Ball q : balls) { float d = Math.abs(q.x + speed * (float) (t - q.t) - x); if (!q.seen && d < bd) { bd = d; best = q; } }
        if (best == null) { if (x < lineX + 0.1f * w && !balls.isEmpty()) return; best = new Ball(); best.id = ++ids; best.x = x; best.t = best.first = t; balls.add(best); }
        else { best.x = x; best.t = t; if (full) { if (best.t0 < 0 || t - best.t0 > 1.2) { best.t0 = t; best.x0 = x; } else if (t - best.t0 > 0.12) { float v = (float) ((x - best.x0) / (t - best.t0)); if (v > -8 * w) speed += (Math.min(0, v) - speed) * (speed == 0 ? 1 : 0.10f); } } }
        best.seen = true; best.full = full; if (!full) return;
        if (best.reads < 3 || best.sure < 0.75f && best.looks < 60) { best.looks++; int n = readBall(x, cy); if (n > 0) { best.votes[n] += digits.good - 0.6f + 2 * Math.max(0, digits.good - digits.second); best.reads++; vote(best, t); } }
    }
    private void vote(Ball b, double t) { int m = -1; float s = 0; for (int i = 1; i < 100; i++) { s += b.votes[i]; if (m < 0 || b.votes[i] > b.votes[m]) m = i; } b.sure = s > 0 ? b.votes[m] / s : 0; int was = b.num; b.num = b.sure > 0.6f ? m : -1; if (b.num != was && b.reads > 1) note(t, "ball is " + b.num + (was > 0 ? ", not " + was : "")); if (b.reads == 1) note(t, String.format(Locale.US, "ball %d at %.0f (%.2f, next %.2f)", b.num, b.x, digits.good, digits.second)); }
    private int readBall(float x, float cy) {
        int x0 = Math.round(x - 0.42f * size), x1 = Math.round(x + 0.42f * size), y0 = Math.round(cy - 0.22f * size), y1 = Math.round(cy + 0.22f * size); if (x0 < 0 || x1 >= w) return -1;
        int iw = x1 - x0 + 1, ih = y1 - y0 + 1; if (ink.length < iw * ih) ink = new float[iw * ih]; int k = 0; float inside = 0.2f * size * size; for (int y = y0; y <= y1; y++) for (int q = x0; q <= x1; q++) { int o = y * rs + q * ps, m = Math.min(buf[o] & 0xff, Math.min(buf[o + 1] & 0xff, buf[o + 2] & 0xff)); float ex = q - x, ey = y - cy; ink[k++] = m <= 90 || ex * ex + ey * ey > inside ? 0 : m >= 235 ? 1 : (m - 90) / 145f; }
        if (!digits.take(ink, iw, ih)) return -1; float tall = digits.foot - digits.top; if (tall < 0.18f * size || tall > 0.42f * size) return -1; int n = digits.read(1, 99, 0); return digits.good > 0.72f ? n : -1;
    }

    // ---------- the tiles ----------
    private boolean[] cell = new boolean[0]; private int[] stack = new int[0];
    private boolean text(int x, int y) { int o = y * rs + x * ps; return (buf[o] & 0xff) < 118 && (buf[o + 1] & 0xff) < 118 && (buf[o + 2] & 0xff) < 118; }
    private void findTiles(double t) {
        for (Tile q : tiles) q.seen = false;
        final int S = 4; int y0 = laneFoot + (int) (0.015f * h), y1 = (int) (0.94f * h), cw = w / S, ch = (y1 - y0) / S; if (cell.length < cw * ch) { cell = new boolean[cw * ch]; stack = new int[cw * ch]; } Arrays.fill(cell, 0, cw * ch, false);
        for (int j = 0; j < ch; j++) { int y = y0 + j * S; for (int i = 0; i < cw; i++) { int x = i * S; if (text(x + 1, y + 1) || text(x + 3, y + 3)) cell[j * cw + i] = true; } }
        for (int c0 = 0; c0 < cw * ch; c0++) {
            if (!cell[c0]) continue; int sp = 0, l = cw, r = 0, a = ch, b = 0; stack[sp++] = c0; cell[c0] = false;
            while (sp > 0) { int c = stack[--sp], i = c % cw, j = c / cw; if (i < l) l = i; if (i > r) r = i; if (j < a) a = j; if (j > b) b = j; for (int dj = -1; dj <= 1; dj++) for (int di = -3; di <= 3; di++) { int u = i + di, v = j + dj; if (u < 0 || v < 0 || u >= cw || v >= ch) continue; int q = v * cw + u; if (cell[q]) { cell[q] = false; stack[sp++] = q; } } }
            tile(t, Math.max(0, l * S - 3), Math.min(w - 1, r * S + S + 3), y0 + a * S - 3, Math.min(h - 1, y0 + b * S + S + 3));
        }
        for (int i = tiles.size() - 1; i >= 0; i--) { Tile q = tiles.get(i); if (!q.seen) { q.num = -1; q.same = 0; q.hash = 0; if (t - q.since > 2.5) tiles.remove(i); } else q.since = t; }
    }
    private void tile(double t, int l, int r, int a, int b) {
        int iw = r - l + 1, ih = b - a + 1; if (ih < 0.014f * h || ih > 0.095f * h || iw > 3.4f * ih || iw < 0.25f * ih) return;
        // a number stands on white (or for a moment on pink); anything else down there is not a tile
        int m = Math.max(4, ih / 4); for (int k = 0; k < 8; k++) { int x = k < 3 ? l + (r - l) * k / 2 : k < 6 ? l + (r - l) * (k - 3) / 2 : k == 6 ? l - m : r + m, y = k < 3 ? a - m : k < 6 ? b + m : (a + b) / 2; if (x < 0 || y < 0 || x >= w || y >= h || Math.min(px(x, y, 0), Math.min(px(x, y, 1), px(x, y, 2))) < 212) return; }
        float cx = (l + r) / 2f, cy = (a + b) / 2f; Tile q = null; for (Tile z : tiles) if (Math.abs(z.x - cx) < 0.6f * ih + 6 && Math.abs(z.y - cy) < 0.5f * ih + 6) q = z;
        if (q == null) { q = new Tile(); tiles.add(q); q.x = cx; q.y = cy; q.since = t; } q.seen = true; q.y = cy;
        long hash = 17; for (int y = a; y <= b; y += 2) for (int x = l; x <= r; x += 3) hash = hash * 31 + (buf[y * rs + x * ps] & 0xf0) + (y - a) * 7L; hash = hash * 31 + iw * 1000L + ih;
        if (hash == q.hash) { q.same++; return; }
        q.hash = hash; if (ink.length < iw * ih) ink = new float[iw * ih]; int k = 0; for (int y = a; y <= b; y++) for (int x = l; x <= r; x++) { int o = y * rs + x * ps, v = Math.max(buf[o] & 0xff, Math.max(buf[o + 1] & 0xff, buf[o + 2] & 0xff)); ink[k++] = v >= 225 ? 0 : v <= 80 ? 1 : (225 - v) / 145f; }
        int n = digits.take(ink, iw, ih) ? digits.read(1, 99, 0) : -1; if (digits.good < 0.78f || digits.good - digits.second < 0.015f) n = -1;
        if (n != q.num) { if (n > 0) { note(t, String.format(Locale.US, "tile %.0f,%.0f: %d (%.2f, next %.2f)%s", cx, cy, n, digits.good, digits.second, q.num > 0 ? " was " + q.num : "")); q.tries = 0; } q.num = n; q.same = 0; } else q.same++;
        q.x = cx; q.good = digits.good;
    }

    // ---------- what to tap ----------
    private void decide(double t, double now) {
        for (Tile q : tiles) {
            if (!q.seen || q.num < 1 || q.same < 1 || nGo >= MAXGO) continue;
            Ball hit = null; for (Ball b : balls) if (b.seen && b.full && b.num == q.num && (hit == null || b.x < hit.x)) hit = b; if (hit == null) continue;
            // with time to spare both numbers have to be beyond doubt; close to the line the first good look has to do
            double left = speed < -1 ? (hit.x - lineX) / -speed : 9; boolean certain = hit.reads >= 3 && hit.sure > 0.9f && q.same >= 3 && q.good > 0.84f, quick = hit.reads >= 2 || hit.reads >= 1 && hit.sure > 0.99f && -speed > 1.2f * w; if (!(certain || quick && left < 0.8)) continue;
            boolean used = false; for (int i = 0; i < nGo; i++) if (goBall[i] == hit) used = true; if (used) continue;    // one ball, one tile
            if (q.tapNum == q.num && now - q.tapT < 0.45) continue;                                                      // already tapped, the game hasn't shown it yet
            if (hit.tapped > 0 && now - hit.tapped < 0.45) continue;
            float there = hit.x + speed * (float) (now + lat - t); if (there < lineX + 0.004f * w) continue;             // too late, a tap would only cost a second life
            goX[nGo] = q.x; goY[nGo] = q.y; goTile[nGo] = q; goBall[nGo++] = hit;
        }
    }
    /** The taps of this picture have gone out. */
    void went(double now, int n) {
        if (goStart) { startTap = now; note(now, "tapped the start screen"); return; }
        for (int i = 0; i < n; i++) { Tile q = goTile[i]; q.tapT = now; q.tapNum = q.num; q.tries++; goBall[i].tapped = now; if (q.tries == 1) matched++; note(now, String.format(Locale.US, "TAP %d at %.0f,%.0f, ball at %.0f%s", q.num, q.x, q.y, goBall[i].x, q.tries > 1 ? ", try " + q.tries : "")); }
    }
}
