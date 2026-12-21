package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Drift!: a car on a zig-zag road. Released = it drives "straight" (up-left on screen, direction A); held = it drifts
 * right (up-right, direction B). The camera follows the car, so the car stays put on screen and the road slides.
 *
 * From the recording (capture px, 540 wide): the car sits at about (0.49w, 0.62h); A points at 224°, B at −20°
 * (screen angles, y down); speed ~230 px/s; a switch takes ~0.4 s to swing the car round. The player pressed when
 * the road ahead along A had ~100–125 px left and the B direction was open, and released with ~80–200 px of B left
 * once the road back up-left (A) was clear.
 *
 * Each frame: road = grey-ish pixels (the car itself counts as road). Rays from the car along A and B measure how
 * much road is left. Press when A runs out (≤ leadA) and B is open; release when B runs out (≤ leadB) and A is open.
 * Both leads are learned from where the car ends up across the road after each turn.
 */
public abstract class DriftBrain {
    abstract int px(int x, int y);
    int w, h;

    // directions (screen, y down)
    float ax = (float) Math.cos(Math.toRadians(224)), ay = (float) Math.sin(Math.toRadians(224));
    float bx = (float) Math.cos(Math.toRadians(-20)), by = (float) Math.sin(Math.toRadians(-20));

    float leadA = 170;      // press when this much road is left along A (px, 540-wide scale)
    float leadB = 170;      // release when this much road is left along B (and A is clear)
    static final float OPEN = 160, EMERG = 40;

    float halfW = 105;    // half road width across the car (learned)
    boolean seen, held; float cx, cy; int carN;
    float dA, dB; double lastSwitch = -9, startT = -1; int turns;
    // learning: check where the car sits across the road a while after each switch
    double checkAt = -1; boolean checkAfterPress;
    String state = ""; static boolean DEBUG = false;
    final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() > 60000) log.delete(0, 20000); log.append(m).append('\n'); }

    float sc() { return w / 540f; }
    int[] carBox = new int[4];

    static boolean red(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; return r > 170 && g < 130 && b < 120; }
    static boolean grey(int c) { int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff; int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b)); return mx - mn < 45 && mx > 40; }
    boolean road(int x, int y) {
        if (x >= carBox[0] && x <= carBox[2] && y >= carBox[1] && y <= carBox[3]) return true;
        return grey(px(x, y));
    }

    /** Finds the car (red blob below the scoreboard). */
    boolean findCar() {
        long sx = 0, sy = 0; int n = 0, x0 = w, x1 = 0, y0 = h, y1 = 0;
        int ya = (int) (0.35f * h), yb = (int) (0.9f * h);
        for (int y = ya; y < yb; y += 2) for (int x = 0; x < w; x += 2) if (red(px(x, y))) { n++; sx += x; sy += y; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
        carN = n;
        if (n < 60 * sc() * sc()) return false;
        cx = sx / (float) n; cy = sy / (float) n;
        int pad = Math.round(14 * sc());
        carBox[0] = x0 - pad; carBox[1] = y0 - pad; carBox[2] = x1 + pad; carBox[3] = y1 + pad;
        return true;
    }

    /** Road left along direction (dx,dy) from (x,y), in 540-scale px (ignores up to 2 stray pixels). */
    float ray(float x, float y, float dx, float dy, float max) {
        float s = sc(); int miss = 0; float step = 2 * s, lim = max * s;
        for (float d = 0; d < lim; d += step) {
            int xi = Math.round(x + dx * d), yi = Math.round(y + dy * d);
            if (xi < 0 || yi < 0 || xi >= w || yi >= h) return d / s;
            if (road(xi, yi)) miss = 0; else if (++miss >= 3) return (d - 2 * step) / s;
        }
        return max;
    }

    /** Where the car sits across its road, signed toward the outside of the last turn (px, + = near the outer edge). */
    float outerOffset(boolean onB) {
        float tx = onB ? bx : ax, ty = onB ? by : ay;
        // outer side: after A→B (right turn) it's B's left; after B→A (left turn) it's A's right
        float ox = onB ? ty : -ty, oy = onB ? -tx : tx;
        float toOuter = ray(cx, cy, ox, oy, 300);
        if (toOuter >= 300) return Float.NaN;
        return halfW - toOuter;
    }

    /** Learns the road width across the car while it runs straight down the middle of a long stretch. */
    void learnWidth(boolean onB) {
        float tx = onB ? bx : ax, ty = onB ? by : ay;
        if (ray(cx, cy, tx, ty, 200) < 160 || ray(cx, cy, -tx, -ty, 200) < 160) return;
        float l = ray(cx, cy, ty, -tx, 300), r = ray(cx, cy, -ty, tx, 300);
        if (l >= 300 || r >= 300 || l + r < 100 || l + r > 400) return;
        halfW += 0.05f * ((l + r) / 2 - halfW);
    }

    /** One frame. Returns +1 to press, −1 to release, 0 nothing. */
    int onFrame(double t) {
        seen = findCar();
        if (!seen) { state = "no car"; return 0; }
        if (startT < 0) startT = t;
        dA = ray(cx, cy, ax, ay, 320); dB = ray(cx, cy, bx, by, 320);
        int act = 0;
        if (t - lastSwitch > 0.7) learnWidth(held);
        if (checkAt > 0 && t >= checkAt) {
            checkAt = -1;
            float e = outerOffset(checkAfterPress);
            if (DEBUG) log(String.format(Locale.US, "%.2f chk %s e=%.0f held=%b", t, checkAfterPress ? "press" : "release", e, held));
            if (!Float.isNaN(e) && Math.abs(e) < 70) {
                if (checkAfterPress) leadA = Math.max(80, Math.min(260, leadA + 0.5f * e));
                else leadB = Math.max(80, Math.min(260, leadB + 0.5f * e));
                log(String.format(Locale.US, "%.2f after %s offset %+.0f → leadA %.0f leadB %.0f", t, checkAfterPress ? "press" : "release", e, leadA, leadB));
            }
        }
        boolean canSwitch = t - lastSwitch > 0.22;
        if (!held) {
            if (canSwitch && ((dA <= leadA && dB >= OPEN) || dA <= EMERG)) act = 1;
        } else {
            if (canSwitch && ((dB <= leadB && dA >= OPEN) || dB <= EMERG)) act = -1;
        }
        if (act != 0) {
            held = act > 0; lastSwitch = t; turns++;
            checkAt = t + 0.6; checkAfterPress = held;
            log(String.format(Locale.US, "%.2f %s dA %.0f dB %.0f", t, held ? "PRESS" : "RELEASE", dA, dB));
        }
        state = String.format(Locale.US, "%s  A %.0f  B %.0f  lead %.0f/%.0f  turns %d", held ? "drift" : "straight", dA, dB, leadA, leadB, turns);
        return act;
    }

    /** Dimmed "Tap to drift" screen: dark frame with a dim red car in the middle. */
    boolean startScreen() {
        long sum = 0; int n = 0, cnt = 0;
        for (int y = (int) (0.15f * h); y < (int) (0.85f * h); y += 8) for (int x = 0; x < w; x += 8) {
            int c = px(x, y); sum += (c >> 16 & 0xff) + (c >> 8 & 0xff) + (c & 0xff); n++;
        }
        if (sum / (3f * n) > 45) return false;
        // the rules page has a bright purple Start button at the bottom: that one's for the user
        int purple = 0;
        for (int y = (int) (0.84f * h); y < (int) (0.95f * h); y += 4) for (int x = (int) (0.3f * w); x < (int) (0.7f * w); x += 4) {
            int c = px(x, y); if ((c & 0xff) > 180 && (c >> 8 & 0xff) < 130 && (c >> 16 & 0xff) > 70) purple++;
        }
        if (purple > 20) return false;
        for (int y = (int) (0.45f * h); y < (int) (0.8f * h); y += 2) for (int x = (int) (0.25f * w); x < (int) (0.75f * w); x += 2) {
            int c = px(x, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
            if (r > 55 && r < 190 && g < 75 && r > 2 * g && r > 2.5f * b) cnt++;
        }
        return cnt > 40 * sc() * sc();
    }

    void reset() { held = false; lastSwitch = -9; checkAt = -1; startT = -1; turns = 0; }
}
