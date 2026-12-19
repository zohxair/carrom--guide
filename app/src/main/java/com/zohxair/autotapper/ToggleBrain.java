package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Toggle: one teal switch at a time; slide its white knob to the other end and the next switch pops up ~50 ms
 * later. From the recording: a switch flips as soon as the knob has moved a bit, so a short fast swipe from the
 * knob past the far end is enough. Each frame: find the fully grown teal switch, its orientation and which end
 * the knob is at, and swipe it once; then wait for it to vanish (or retry after a short timeout).
 * Units: capture pixels (half the screen).
 */
public abstract class ToggleBrain {
    abstract int px(int x, int y);
    int w, h;

    static boolean teal(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return g > 170 && r < 130 && b > 140 && g - r > 80; }
    static boolean white(int c) { return (c >> 16 & 0xff) > 225 && (c >> 8 & 0xff) > 225 && (c & 0xff) > 225; }

    // the switch we see
    boolean found; int x0, x1, y0, y1; float kx, ky; boolean vertical;
    // swipe to send: from (sx0,sy0) to (sx1,sy1)
    float sx0, sy0, sx1, sy1;
    private long sentAt = 0; private float sentCx, sentCy, sentKx, sentKy;
    int swipes = 0, retries = 0;
    String state = "";

    void reset() { sentAt = 0; swipes = 0; retries = 0; }

    private boolean find() {
        // teal pixels on a 3-px grid below the top bar; take the bounding box of the biggest cluster around the densest row
        int yA = (int) (h * 0.22f), yB = (int) (h * 0.97f);
        int n = 0; long sx = 0, sy = 0;
        for (int y = yA; y < yB; y += 3) for (int x = 2; x < w - 2; x += 3) if (teal(px(x, y))) { n++; sx += x; sy += y; }
        float exp = (0.30f * w) * (0.14f * w) / 9f;            // a full-size switch: ~162 x 76 capture px
        if (n < exp * 0.6f) return false;                      // none, or still growing in
        int cx = (int) (sx / n), cy = (int) (sy / n);
        // grow a box from the centre along rows/columns that still have teal
        int L = cx, R = cx, T = cy, B = cy;
        int lim = (int) (w * 0.35f);
        while (L > 2 && cx - L < lim && colHas(L - 2, T - (int) (0.08f * w), B + (int) (0.08f * w))) L -= 2;
        while (R < w - 3 && R - cx < lim && colHas(R + 2, T - (int) (0.08f * w), B + (int) (0.08f * w))) R += 2;
        while (T > yA && cy - T < lim && rowHas(T - 2, L, R)) T -= 2;
        while (B < yB && B - cy < lim && rowHas(B + 2, L, R)) B += 2;
        // the knob may cover the teal at the ends: widen to include white touching the box
        x0 = L; x1 = R; y0 = T; y1 = B;
        vertical = (y1 - y0) > (x1 - x0);
        // knob: white pixels inside (slightly grown) box
        int pad = (int) (0.02f * w); long kxs = 0, kys = 0; int kn = 0;
        for (int y = y0 - pad; y <= y1 + pad; y += 2) for (int x = x0 - pad; x <= x1 + pad; x += 2) {
            if (x < 0 || y < 0 || x >= w || y >= h) continue;
            if (white(px(x, y))) { kxs += x; kys += y; kn++; }
        }
        if (kn < 15) return false;
        kx = (float) kxs / kn; ky = (float) kys / kn;
        return true;
    }
    private boolean rowHas(int y, int a, int b) { for (int x = Math.max(0, a); x <= Math.min(w - 1, b); x += 3) { int c = px(x, y); if (teal(c) || white(c)) return true; } return false; }
    private boolean colHas(int x, int a, int b) { for (int y = Math.max(0, a); y <= Math.min(h - 1, b); y += 3) { int c = px(x, y); if (teal(c) || white(c)) return true; } return false; }

    /** One frame (now: ms). Returns true when a swipe (sx0..sy1, capture px) should be sent now. */
    boolean onFrame(long nowMs) {
        found = find();
        if (!found) { state = swipes == 0 ? "Waiting for a switch…" : "Next switch…"; return false; }
        float cx = (x0 + x1) / 2f, cy = (y0 + y1) / 2f;
        if (sentAt != 0) {
            boolean same = Math.abs(cx - sentCx) < w * 0.05f && Math.abs(cy - sentCy) < w * 0.05f;
            boolean knobMoved = Math.abs(kx - sentKx) + Math.abs(ky - sentKy) > w * 0.05f;
            if (same && !knobMoved && nowMs - sentAt < 220) { state = "Sliding…"; return false; }
            if (same && knobMoved && nowMs - sentAt < 300) { state = "Sliding…"; return false; }
            if (same) retries++;
        }
        // swipe from the knob past the other end
        float len = vertical ? (y1 - y0) : (x1 - x0);
        float thick = vertical ? (x1 - x0) : (y1 - y0);
        float travel = (len - thick) + thick * 0.6f;
        sx0 = kx; sy0 = ky;
        if (vertical) { sx1 = kx; sy1 = ky + (ky < cy ? travel : -travel); }
        else { sy1 = ky; sx1 = kx + (kx < cx ? travel : -travel); }
        sentAt = nowMs; sentCx = cx; sentCy = cy; sentKx = kx; sentKy = ky; swipes++;
        state = String.format(Locale.US, "Switches %d · %s", swipes, vertical ? "vertical" : "horizontal");
        return true;
    }

    final StringBuilder log = new StringBuilder();
    synchronized void log(String s) { if (log.length() > 100_000) log.delete(0, 30_000); log.append(s).append('\n'); }
}
