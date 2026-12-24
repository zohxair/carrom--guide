package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Paint Rush ("match the left color to the right"): finds both colour tiles and both sliders, works out where the knobs must stand
 * for the colour on the right, and when the finger has to land. Nothing from Android in here, so it can be tested on a computer.
 *
 * What the filmed round showed: the game judges when a finger lifts. Likeness = 1 - sqrt((hue off by 201° = 1)² + (brightness off by 137 % = 1)²),
 * 85 % is a match. After a match the sliders turn grey for 0.41 s; the match bar shows the next colour 0.23 s before they wake up again.
 */
final class PaintBrain {
    // the picture (RGBA)
    int w, h, rs, ps; byte[] buf;
    final StringBuilder log = new StringBuilder();
    String state = "looking for the game…";

    // ---------- what to do ----------
    /** A gesture: stroke k starts sAt[k] seconds after orderAt (absolute, seconds) and lasts sMs[k]. Places in picture pixels. */
    boolean order; double orderAt; int nS; final float[] sx0 = new float[2], sy0 = new float[2], sx1 = new float[2], sy1 = new float[2]; final double[] sAt = new double[2]; final int[] sMs = new int[2];

    // ---------- learned while playing (kept for the next round) ----------
    float delta = -0.008f;              // when the finger lands, measured from the first picture with bright sliders
    float dur = 34;                     // how long a tap is held, ms
    float grey = 0.412f, flip = 0.317f; // sliders grey → bright, sliders grey → new tile
    float lift = 0.230f;                // finger lifted → sliders grey
    float pipe = 0.035f;                // tap → visible
    float mapM = 1; boolean mapKnown;   // finger place → knob place, seen from the middle of the slider
    int two = 0;                        // two knobs: 0 = two fingers at once, 1 = one after the other
    int style = 0;                      // 0 = tap, 1 = short pull onto the place, 2 = long press
    boolean near;                       // the knob doesn't jump when the finger lands on it: pull it
    float lim = 0.100f;                 // a likeness of 1-lim is good enough

    // ---------- where things are ----------
    boolean lock; float xl, xr, W, H, r, x0, x1; int hy, vy, ty, ta, tb, by; float bx0, bx1, mark; boolean bar;
    private float refMx = 255;

    // ---------- what this picture shows ----------
    boolean vis, bright, dim; float level, kh = -1, kv = -1, fill, endH, endV; boolean endOk;
    float ownH, ownV, tgtH, tgtV; boolean ownFlat, tgtFlat;

    // ---------- the round ----------
    int count, taps, ignored, noMatch; double firstT = -1, lastT; boolean over;
    private double gone = -1, t;
    private int frames;

    void reset() {
        lock = false; count = taps = ignored = noMatch = 0; firstT = -1; over = false; gone = -1; frames = 0; log.setLength(0); order = false; tapOut = false; turn = known = sent = wasDim = false; kh = kv = -1; nD = 0;
        stable = 0; tU = lastUp = -9; vAlone = vBad = okN = 0; okDur = 999; okDelta = 9; greyLv = 0; hOff = 0; vOff = 0; vSeen = false; dFloor = -0.060f; durFloor = 14; misses = 0; tDim = -9; peak = 0; cand = 0; state = "looking for the game…"; ignT = -9; awakeT = -9; bestCycle = 9; sumCycle = 0; nCycle = 0; lastMatch = -9; fixH = fixV = 0;
    }

    // ================= eyes =================
    private int R, G, B, mx, mn;
    private void at(int x, int y) { int o = y * rs + x * ps; R = buf[o] & 255; G = buf[o + 1] & 255; B = buf[o + 2] & 255; mx = Math.max(R, Math.max(G, B)); mn = Math.min(R, Math.min(G, B)); }
    static float hue(int r, int g, int b) {
        int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b)); if (mx == mn) return 0; float d = mx - mn, q = mx == r ? (g - b) / d : mx == g ? 2 + (b - r) / d : 4 + (r - g) / d; q *= 60; return q < 0 ? q + 360 : q;
    }
    static float hd(float a, float b) { float d = Math.abs(a - b) % 360; return d > 180 ? 360 - d : d; }
    private int spread;
    /** Mean colour of a small field. */
    private void mean(float cx, float cy, int hw, int hh, int st) {
        int a = 0, b = 0, c = 0, n = 0, r0 = 255, r1 = 0, g0 = 255, g1 = 0, b0 = 255, b1 = 0, xa = Math.max(0, Math.round(cx) - hw), xb = Math.min(w - 1, Math.round(cx) + hw), ya = Math.max(0, Math.round(cy) - hh), yb = Math.min(h - 1, Math.round(cy) + hh);
        for (int y = ya; y <= yb; y += st) for (int x = xa; x <= xb; x += st) {
            int o = y * rs + x * ps, p = buf[o] & 255, q = buf[o + 1] & 255, s = buf[o + 2] & 255; a += p; b += q; c += s; n++;
            r0 = Math.min(r0, p); r1 = Math.max(r1, p); g0 = Math.min(g0, q); g1 = Math.max(g1, q); b0 = Math.min(b0, s); b1 = Math.max(b1, s);
        }
        if (n == 0) { R = G = B = mx = mn = 0; spread = 255; return; }
        R = (a + n / 2) / n; G = (b + n / 2) / n; B = (c + n / 2) / n; mx = Math.max(R, Math.max(G, B)); mn = Math.min(R, Math.min(G, B)); spread = Math.max(r1 - r0, Math.max(g1 - g0, b1 - b0));
    }

    private int rl, rr;
    /** Is this row the bright rainbow slider? Leaves its ends in rl, rr. */
    private boolean rainbow(int y) {
        int run = 0; rl = rr = -1;
        for (int x = 2; x < w - 2; x += 2) { at(x, y); if (mx >= 215 && mx - mn >= 0.55f * mx) { if (++run >= 4) { if (rl < 0) rl = x - 6; rr = x; } } else run = 0; }
        if (rl < 0 || rr - rl < 0.55f * w) return false;
        while (rl > 1) { at(rl - 1, y); if (mx >= 190 && mx - mn >= 0.5f * mx) rl--; else break; } while (rr < w - 2) { at(rr + 1, y); if (mx >= 190 && mx - mn >= 0.5f * mx) rr++; else break; }
        int good = 0, bad = 0;
        for (int i = 0; i < 24; i++) { float g = (i + 0.5f) / 24; at(Math.round(rl + g * (rr - rl)), y); if (mx >= 215 && mx - mn >= 0.55f * mx) { if (hd(hue(R, G, B), 360 * g) <= 24) good++; else bad++; } }
        return good >= 13 && bad <= 7;
    }
    private boolean tint(float x, int y, int min) { at(Math.round(x), y); return mx >= min && mx - mn >= 0.5f * mx; }
    private boolean white(float x, int y) { at(Math.round(x), y); return mn >= 190; }
    /** The longest evenly coloured stretch in a column: a colour tile. */
    private int[] tile(float fx, int ya, int yb) {
        int x = Math.round(fx), a = -1, best = 0, b0 = 0, b1 = 0, pr = 0, pg = 0, pb = 0;
        for (int y = ya; y < yb; y++) {
            at(x, y); boolean c = mx >= 50 && mx - mn >= 0.45f * mx && (a < 0 || Math.abs(R - pr) <= 9 && Math.abs(G - pg) <= 9 && Math.abs(B - pb) <= 9); pr = R; pg = G; pb = B;
            if (c) { if (a < 0) a = y; if (y - a > best) { best = y - a; b0 = a; b1 = y; } } else a = -1;
        }
        return best > 0 ? new int[]{b0, b1} : null;
    }

    /** Needs the whole picture. */
    private boolean find() {
        int y0 = (int) (0.30f * h), y1 = (int) (0.975f * h), ba = -1, bb = -1, a = -1, last = -1, miss = 0;
        for (int y = y0; y < y1; y += 3) {
            if (rainbow(y)) { if (a < 0) a = y; last = y; miss = 0; } else if (a >= 0 && ++miss > 2) { if (ba < 0 || last - a > bb - ba) { ba = a; bb = last; } a = -1; }
        }
        if (a >= 0 && (ba < 0 || last - a > bb - ba)) { ba = a; bb = last; }
        if (ba < 0) { state = "looking for the rainbow slider…"; return false; }
        while (ba > 1 && rainbow(ba - 1)) ba--; while (bb < h - 2 && rainbow(bb + 1)) bb++;
        hy = (ba + bb) / 2; if (!rainbow(hy)) return false; float c = w / 2f, l = c - rl, q = rr + 1 - c;
        if (Math.abs(l - q) <= 0.05f * w) { l = q = Math.max(l, q); } xl = c - l; xr = c + q; W = xr - xl; H = bb - ba + 1;            // a knob at one end hides that end; the slider sits in the middle
        if (H < 0.07f * W || H > 0.34f * W) { state = "the rainbow slider looks odd"; return false; }
        r = 0.1045f * W;
        // brightness slider below
        float lx = xl + 0.3f * H, rx = xr - 0.3f * H; int va = -1, vb = -1;
        for (int y = Math.round(bb + 0.12f * H); y < Math.min(h - 2, bb + 2.6f * H); y++) {
            boolean wl = white(lx, y), wr = white(rx, y), ok = (wl || tint(lx, y, 45)) && (wr || tint(rx, y, 110)) && !(wl && wr);
            if (ok) { if (va < 0) va = y; vb = y; } else if (va >= 0) { if (vb - va > 0.55f * H) break; va = -1; }
        }
        vy = va >= 0 && vb - va > 0.55f * H ? (va + vb) / 2 : Math.round(hy + 1.497f * H); boolean vFound = va >= 0 && vb - va > 0.55f * H;
        // colour tiles above
        float ca = xl + 0.217f * W, cb = xr - 0.217f * W; int yt = Math.round(ba - 0.3f * H); int[] A = tile(ca, (int) (0.05f * h), yt), C = tile(cb, (int) (0.05f * h), yt);
        if (A == null || C == null || Math.min(A[1], C[1]) - Math.max(A[0], C[0]) < 0.3f * W) { state = "looking for the two colour tiles…"; return false; }
        ty = (Math.max(A[0], C[0]) + Math.min(A[1], C[1])) / 2; ta = Math.round(ca); tb = Math.round(cb); int bot = Math.max(A[1], C[1]);
        // the white mark on the match bar
        bar = false; bx0 = xl - 0.0247f * W; bx1 = xr + 0.0247f * W; int bl = 0; float sx = 0, sy = 0; int n = 0; int[] len = new int[w], mid = new int[w];
        for (int x = Math.round(xl + 0.78f * W); x < xl + 0.95f * W; x++) {
            int s = -1, L = 0, m = 0; for (int y = Math.round(bot + 0.17f * H); y < ba - 0.3f * H; y++) { if (white(x, y)) { if (s < 0) s = y; if (y - s + 1 > L) { L = y - s + 1; m = (s + y) / 2; } } else s = -1; }
            len[x] = L; mid[x] = m; bl = Math.max(bl, L);
        }
        if (bl >= 0.3f * H && bl <= 1.1f * H) { for (int x = 0; x < w; x++) if (len[x] >= 0.85f * bl) { sx += x; sy += mid[x]; n++; } if (n <= 0.04f * W) { mark = sx / n; by = Math.round(sy / n); bar = Math.abs((mark - bx0) / (bx1 - bx0) - 0.85f) < 0.04f; } }
        x0 = xl + r; x1 = xr - r; kh = knob(hy); kv = knob(vy); if (kh < 0 || kv < 0) { state = "can't see both knobs"; return false; }
        float rr1 = ring; if (rr1 > 0.8f * r && rr1 < 1.2f * r) { r = rr1; x0 = xl + r; x1 = xr - r; }
        refMx = 255; lock = true;
        note(String.format(Locale.US, "found the game: slider x %.0f..%.0f height %.0f, rows hue %d brightness %d%s, knob r %.1f at %.1f / %.1f, tiles x %d %d y %d, bar %s", xl, xr, H, hy, vy, vFound ? "" : " (guessed)", r, kh, kv, ta, tb, ty, bar ? "y " + by + " mark " + Math.round(mark) : "not found"));
        return true;
    }

    private final int[] pre = new int[4000]; private float ring;
    /** Middle of the white ring in a slider row, or -1. */
    private float knob(int y) {
        int a = Math.max(0, Math.round(xl) - 3), b = Math.min(w - 1, Math.round(xr) + 3); pre[a] = 0;
        for (int x = a; x <= b; x++) { int v = 0; for (int q = -2; q <= 2; q += 2) { at(x, y + q); v += mn; } pre[x + 1] = pre[x] + (v >= 3 * 185 ? 1 : 0); }
        int th = Math.max(3, Math.round(0.017f * W)), ri = Math.round(r); float best = -1; int bc = -1;
        for (int c = Math.round(xl + r) - 5; c <= Math.round(xr - r) + 5; c++) {
            int l0 = Math.max(a, c - ri - 1), l1 = Math.max(a, c - ri + th), q0 = Math.min(b, c + ri - th), q1 = Math.min(b, c + ri + 1), i0 = Math.max(a, c - ri + th + 4), i1 = Math.min(b, c + ri - th - 4);
            int s1 = pre[l1 + 1] - pre[l0], s2 = pre[q1 + 1] - pre[q0], in = pre[i1 + 1] - pre[i0]; float s = Math.min(s1, s2) * 2 - in * 2; if (s > best) { best = s; bc = c; }
        }
        if (bc < 0 || best < th) return -1;
        float sl = 0, sr = 0; int nl = 0, nr = 0, lo = 9999, hi = -1;
        for (int x = Math.max(a, bc - ri - 4); x <= Math.min(b, bc - ri + th + 5); x++) if (pre[x + 1] > pre[x]) { sl += x; nl++; lo = Math.min(lo, x); }
        for (int x = Math.max(a, bc + ri - th - 5); x <= Math.min(b, bc + ri + 4); x++) if (pre[x + 1] > pre[x]) { sr += x; nr++; hi = Math.max(hi, x); }
        if (nl == 0 || nr == 0) return -1; ring = (hi - lo + 1) / 2f; return (sl / nl + sr / nr) / 2;
    }

    private final float[] lv = new float[12];
    private void eyes() {
        // rainbow: there at all, bright or grey?
        int n = 0, good = 0; float k0 = knob(hy), kn = k0 >= 0 ? k0 : kh;                  // (the knob may just have jumped)
        for (int i = 0; i < 12; i++) {
            float g = (i + 0.5f) / 12, x = xl + g * W; if (kn >= 0 && Math.abs(x - kn) < r + 5) continue; mean(x, hy, 1, 2, 1); lv[n++] = mx; if (mx - mn >= 0.35f * mx && hd(hue(R, G, B), 360 * g) <= 30) good++;
        }
        java.util.Arrays.sort(lv, 0, n); level = n == 0 ? 0 : lv[n / 2] / refMx; vis = n >= 5 && good >= n - 3 && level > 0.3f; bright = vis && level >= 0.9f; dim = vis && level < 0.86f;
        if (!vis) return;
        if (bright) { float b = knob(vy); if (k0 >= 0) kh = k0; if (b >= 0) kv = b; seen = k0 >= 0 && b >= 0; } else seen = false;
        mean(ta, ty, 4, 4, 2); ownFlat = spread <= 12; ownH = hue(R, G, B); ownV = mx / 2.55f; mean(tb, ty, 4, 4, 2); tgtFlat = spread <= 12 && mx - mn >= 0.4f * mx; tgtH = hue(R, G, B); tgtV = mx / 2.55f;
        endOk = false; fill = 0; if (!bar) return;
        int miss = 0, fe = Math.round(bx0); float u = W / 446, half = 5 * u;
        for (int x = Math.round(bx0) + 2; x <= bx1 - 2; x++) { if (Math.abs(x - mark) <= half) continue; at(x, by - 2); int m1 = mx, d1 = mx - mn; at(x, by + 2); if (Math.max(m1, mx) >= 45 || Math.max(d1, mx - mn) >= 25) { fe = x; miss = 0; } else if (++miss >= 4) break; }
        fill = Math.max(0, (fe - bx0) / (bx1 - bx0)); if (fill < 0.06f) return;
        float ex = fe - 7 * u; if (ex > mark - 10 * u && ex < mark + 10 * u) ex = mark - 11 * u; mean(ex, by, Math.round(2 * u), 3, 1); endOk = mx >= 45 && mx - mn >= 0.68f * mx && spread <= 70; endH = hue(R, G, B); endV = mx / 2.55f;          // (a white shimmer runs along the bar: that's no colour)
    }
    private boolean seen, pulled;               // pulled: the knob only arrives when the finger lifts

    // ================= colours and places =================
    static float loss(float dh, float dv) { return (float) Math.sqrt(dh * dh * 0.0000247 + dv * dv * 0.0000533); }
    private float hOff, vOff; private boolean vSeen;
    private float hueAt(float k) { float q = (k - x0) / (x1 - x0) * 360 + hOff; return (q % 360 + 360) % 360; }
    private float valAt(float k) { return 28.7f + (k - x0) / (x1 - x0) * 59.6f + vOff; }
    private float placeH(float hue) { float q = ((hue - hOff) % 360 + 360) % 360; return Math.max(x0 + 1, Math.min(x1 - 1, x0 + q / 360 * (x1 - x0) + fixH)); }
    private float placeV(float val) { return Math.max(x0 + 1, Math.min(x1 - 1, x0 + (val - 28.7f - vOff) / 59.6f * (x1 - x0) + fixV)); }
    private float fixH, fixV;
    /** Where the finger must go so that the knob stands at k. */
    private float finger(float k) {
        float c = (x0 + x1) / 2, d = k - c, m = mapKnown ? mapM : 0.885f;        // unknown at first: between "knob under the finger" and "slider end = finger at the end", right enough for both
        return Math.max(xl + 2, Math.min(xr - 2, c + d / m));
    }

    // ================= playing =================
    private boolean tapOut, turn, known, sent, wasDim; private float shown; private double tDim = -9, tD, tU = -9, lastUp = -9, sawMove; private float fingH, fingV, wantH, wantV, fromH, fromV, newH, newV, oldH, oldV, candH, candV, base, peak; private boolean useH, useV, timed; private int cand, stable, misses, nD; private float stH, stV;
    private float dFloor = -0.060f, durFloor = 14; private double ignT = -9; private float ignOld; private boolean tileSaid;
    float bestCycle = 9, sumCycle; int nCycle; private double lastMatch = -9;

    void onFrame(double tn, double now) {
        t = tn; order = false; frames++; lastT = tn;
        if (over) return;
        if (!lock) { if (!find()) return; }
        eyes();
        if (!vis) {
            if (gone < 0) gone = t; if (tapOut && t > tU + 0.2) tapOut = false; stable = 0;
            if (t - gone > 1.6) { if (count > 0) { over = true; note("the sliders are gone: round over with " + count); } else { lock = false; gone = -1; state = "looking for the game…"; } }
            return;
        }
        gone = -1;
        if (dim) {
            if (!wasDim) { wasDim = true; greyNow(); }
            if (turn) next(now);
            return;
        }
        if (!bright) return;
        if (wasDim) { wasDim = false; awake(); }
        // the same target for two pictures?
        if (tgtFlat && hd(tgtH, stH) < 4 && Math.abs(tgtV - stV) < 3) stable++; else { stable = tgtFlat ? 1 : 0; stH = tgtH; stV = tgtV; }
        learnOwn();
        if (tapOut) check(now);
        if (!tapOut && seen && stable >= 2) aim(now);
        if (!order && !tapOut) state = "watching…";
    }

    /** The left tile shows what a knob place really looks like: keeps the colour tables right on any screen. */
    private double calm; private float cH, cV;
    private void learnOwn() {
        if (!seen || !ownFlat) return; if (Math.abs(kh - cH) > 1.5f || Math.abs(kv - cV) > 1.5f) { cH = kh; cV = kv; calm = t; return; }
        if (t - calm < 0.20 || tapOut && t > tD - 0.01) return;
        float a = ownH - ((kh - x0) / (x1 - x0) * 360 + hOff); a = ((a + 540) % 360 + 360) % 360 - 180; if (Math.abs(a) < 25) hOff = Math.max(-15, Math.min(15, hOff + 0.2f * a));
        float b = ownV - valAt(kv); if (Math.abs(b) < 14) vOff = Math.max(-12, Math.min(12, vOff + (vSeen ? 0.2f : 1f) * b)); vSeen = true;
    }

    /** Which knobs have to move for this colour? A tap on the right place also makes the game judge. */
    private void choose(float ht, float vt, boolean exact) {
        float dh = hd(hueAt(kh), ht), dv = Math.abs(valAt(kv) - vt), lm = exact ? 0.03f : lim;
        useH = useV = false; if (loss(2.5f, dv) <= lm) useH = true; else if (loss(dh, 1.5f) <= lm && vBad < 2) useV = true; else useH = useV = true;
        wantH = useH ? placeH(ht) : kh; float to = vt + Math.max(-4, Math.min(4, 64 - vt)); wantV = useV ? placeV(exact ? vt : to) : kv; if (useH && (ht < 4 || ht > 356) && Math.abs(kh - x0) < Math.abs(kh - x1)) wantH = x0 + 1;
        fromH = kh; fromV = kv; base = 1 - loss(dh, dv);
    }

    private void send(double at, double now) {
        nS = 0; pulled = false; int ms = Math.round(style == 2 ? Math.max(120, dur) : dur); double off = 0;
        if (useV) { put(fingV = finger(wantV), finger(fromV), vy, 0, ms, Math.abs(wantV - fromV)); off = two == 1 ? (ms + 14) / 1000.0 : 0; }
        if (useH) put(fingH = finger(wantH), finger(fromH), hy, off, useV && two == 0 ? ms + 5 : ms, Math.abs(wantH - fromH));
        lastUp = tU; orderAt = Math.max(at, now + 0.002); order = true; tD = orderAt; tU = orderAt + sAt[nS - 1] + sMs[nS - 1] / 1000.0; tapOut = true; sawMove = -1; taps++;
    }
    private void put(float x, float from, int y, double at, int ms, float way) {
        float u = W / 446, s = x, e = y; boolean pull = style == 1;
        if (pull) { float o = (15 + 6 * Math.max(0, misses - 2)) * u; s = way > 14 * u && way < r + 19 * u && misses < 4 ? from : x + (x > (xl + xr) / 2 ? -o : o); e = y + 10 * u; }      // sideways onto the place, then straight down, so that it's there before the finger lifts
        else if (near && way < r + 4 && way > 3) s = from;                                                                     // some sliders don't jump when the finger lands on the knob itself: pull it instead
        if (s != x) pulled = true;
        sx0[nS] = s; sx1[nS] = x; sy0[nS] = y; sy1[nS] = e; sAt[nS] = at; sMs[nS++] = ms;
    }

    /** Sliders are awake and nothing is on its way: tap now. */
    private void aim(double now) {
        choose(tgtH, tgtV, misses >= 2); timed = false;
        if (misses >= 5 && misses % 3 == 2) { useH = true; useV = false; wantV = kv; wantH = kh + (kh > (x0 + x1) / 2 ? -90 : 90) * W / 446; note("nothing works from here: moves the knob away first"); } oldH = tgtH; oldV = tgtV; send(now + 0.002, now); state = "matching…";
        if (count == 0 && misses == 0) note(String.format(Locale.US, "first colour: hue %.0f bright %.0f, own %.0f / %.0f (knobs say %.0f / %.0f)", tgtH, tgtV, ownH, ownV, hueAt(kh), valAt(kv)));
        note(String.format(Locale.US, "%.3f tap%s%s: knobs %.0f %.0f -> %.0f %.0f, held %.0f ms", t, useH ? " hue" : "", useV ? " bright" : "", fromH, fromV, wantH, wantV, dur));
    }

    /** What came of the last tap? */
    private void check(double now) {
        if (t < tD + 0.004) return;
        if (t > tU + 0.02) peak = Math.max(peak, fill);
        boolean mh = useH && Math.abs(kh - fromH) > 2.5f, mv = useV && Math.abs(kv - fromV) > 4.5f, expH = useH && Math.abs(wantH - fromH) > 7, expV = useV && Math.abs(wantV - fromV) > 9;
        double land = pulled ? tU : tD;
        if (sawMove < 0 && (mh || mv)) { sawMove = t; float p = (float) (t - land); if (p > 0.004f && p < 0.12f) pipe += 0.2f * (p - pipe); }
        boolean rising = bar && t > tU && fill > Math.max(0.62f, base + 0.05f);
        if (rising) {                                                               // a match is coming, unless the finger only moved the knob and lifted before the game was listening
            if (t > tU + lift + 0.085) { note(String.format(Locale.US, "%.3f the bar went up but nothing followed", t)); tapOut = false; misses++; noMatch++; if (timed) later(); }
            return;
        }
        double hop = Math.max(0.044, pipe + 0.019);
        if (sawMove < 0 && (expH || expV)) {
            if (t > land + hop + (timed ? 0 : 0.03)) lost(now);                    // the game took no notice of the finger
            return;
        }
        double seq = two == 1 && useH && useV ? sAt[1] : 0;
        if (sawMove > 0 && t > sawMove + 0.012 + seq) learnMap();
        if (expH && expV && two == 0 && sawMove > 0 && mh != mv && t > sawMove + 0.05) { two = 1; note("only one of two fingers counted: one after the other from now on"); tapOut = false; misses++; return; }
        if (t > tU + (bar && base < 0.7f ? pipe + 0.080 : lift + 0.07)) wrong();       // (close from the start: the bar can't tell, only the sliders turning grey does)
    }

    private void lost(double now) {
        ignored++; misses++; tapOut = false; boolean early = timed && tD < awakeT + 0.06; note(String.format(Locale.US, "%.3f no reaction to the tap%s", t, awakeT > 0 ? String.format(Locale.US, " (landed %+.0f ms from waking up)", (tD - awakeT) * 1000) : ""));
        if (early) { ignT = t; ignOld = delta; later(); }
        else if (misses >= 2) { if (Math.abs(wantH - fromH) < r + 4 && useH && !near) { near = true; note("pulls the knob when it is close"); } else { style = (style + 1) % 3; note("tries another kind of touch: " + style); } }
    }
    /** The finger came too early: a little later from now on. */
    private void later() { dFloor = Math.min(0.02f, delta + 0.004f); delta = Math.min(0.06f, delta + 0.012f); calmN = 0; }
    private void wrong() {
        noMatch++; misses++; tapOut = false; float lo = loss(hd(ownH, tgtH), Math.abs(ownV - tgtV)); boolean placed = (!useH || Math.abs(kh - wantH) < 7) && (!useV || Math.abs(kv - wantV) < 10);
        note(String.format(Locale.US, "%.3f no match: likeness should be %.2f, knobs %.0f %.0f wanted %.0f %.0f, own %.0f/%.0f target %.0f/%.0f, bar %.2f, held %.0f", t, 1 - lo, kh, kv, wantH, wantV, ownH, ownV, tgtH, tgtV, fill, dur));
        if (!placed) return;                                                        // the finger map has just been learned, simply again
        if (lo > 0.11f) { float a = tgtH - ownH; a = ((a + 540) % 360 + 360) % 360 - 180; if (Math.abs(a) < 60) fixH = Math.max(-40, Math.min(40, fixH + 0.6f * a / 360 * (x1 - x0))); if (misses >= 2) lim = Math.max(0.03f, lim - 0.03f); }
        else if (lo > 0.06f && misses == 1) lim = Math.max(0.04f, lo - 0.02f);
        else if (useV && !useH && vAlone == 0) { if (++vBad >= 2) note("lifting off the brightness slider doesn't count: always taps the colour slider as well"); }
        else if (misses == 3 || misses == 5) { style = style == 0 ? 1 : 0; note("tries another kind of touch: " + style); }
        else if (timed && dur >= okDur - 0.5f && okN >= 3 && delta < okDelta - 0.0004f) later();        // this hold has worked before, this moment hasn't
        else { durFloor = Math.min(190, dur + Math.max(10, 0.25f * dur)); dur = Math.min(220, dur * 1.7f + 8); }
    }
    private int vAlone, vBad, okN; private float okDur = 999, okDelta = 9;        // the shortest hold and the earliest moment that have worked
    private void learnMap() {
        if (style == 1 || near) return;                                              // pulled, not put
        float c = (x0 + x1) / 2; boolean h1 = useH && Math.abs(wantH - fromH) > 7 && Math.abs(kh - fromH) > 2.5f, v1 = useV && Math.abs(wantV - fromV) > 9 && Math.abs(kv - fromV) > 4.5f; float f = 0, k = 0;
        if (h1 && Math.abs(fingH - c) > 40) { f = fingH - c; k = kh - c; } else if (v1 && Math.abs(fingV - c) > 40) { f = fingV - c; k = kv - c; } else return;
        if (Math.abs(k) > (x1 - x0) / 2 - 3) return; float m = k / f; if (m < 0.6f || m > 1.35f) return;
        if (!mapKnown) { mapM = Math.abs(m - 1) < 0.07f ? 1 : Math.abs(m - (x1 - x0) / W) < 0.05f ? (x1 - x0) / W : m; mapKnown = true; note(String.format(Locale.US, "finger %.0f -> knob %.0f: factor %.3f, takes %.3f", f + c, k + c, m, mapM)); }
        else if (Math.abs(m - mapM) > 0.12f) { mapM += 0.5f * (m - mapM); note(String.format(Locale.US, "finger map corrected to %.3f", mapM)); }
    }

    private double awakeT = -9; private int calmN;
    /** Sliders just turned grey: a match (or the end of the round). */
    private void greyNow() {
        double was = tDim, up = tapOut && t < tU + 0.06 ? lastUp : tU; peak = Math.max(peak, fill); boolean real = (!bar || peak >= 0.7f) && t - up < 0.7;      // at the end of the round they turn grey, too
        if (real && tapOut && misses == 0) { float l = (float) (t - tU); if (l > 0.08f && l < 0.5f) lift += 0.2f * (l - lift); }
        shown = peak; tDim = t; known = sent = tileSaid = false; cand = 0; peak = 0;
        if (!real || taps == 0) { turn = false; tapOut = false; note(String.format(Locale.US, "%.3f sliders grey without a match", t)); return; }
        turn = true; count++; if (firstT < 0) firstT = t; if (lastMatch > 0) { float c = (float) (t - lastMatch); nCycle++; sumCycle += c; bestCycle = Math.min(bestCycle, c); } lastMatch = t;
        note(String.format(Locale.US, "%.3f MATCH %d (lifted %.0f ms before, bar %.2f)%s", t, count, (t - tU) * 1000, shown, nCycle > 0 ? String.format(Locale.US, " after %.3f s", t - was) : ""));
        if (ignT > 0 && t - tU < 0.10 && t - ignT < 0.2) { delta = ignOld; ignT = -9; ignored--; note("that tap had counted after all"); }      // the repeat was not needed
        else if (misses == 0) {
            okN++; okDur = Math.min(okDur, dur); if (useV && !useH) vAlone++; if (timed) okDelta = Math.min(okDelta, delta);
            if (timed) { calmN++; float st = calmN > 8 || dFloor <= -0.055f ? 0.003f : 0.001f; delta = Math.max(dFloor, delta - st); if (calmN > 14) { dFloor = Math.max(-0.150f, dFloor - 0.005f); calmN = 6; } }
            dur = Math.max(durFloor, dur - Math.max(2, 0.1f * dur)); durFloor = Math.max(14, durFloor - 0.4f);
        }
        misses = 0; tapOut = false; state = "matching…"; oldH = tgtH; oldV = tgtV; stable = 0;
    }

    /** While the sliders are grey: read the next colour as soon as the match bar (or the tile) shows it and send the tap for the moment they wake up. */
    private void next(double now) {
        if (t - tDim < 0.06) { greyLv = level; return; } if (level < greyLv - 0.07f) return;        // everything gets darker: that's the end of the round
        boolean e = bar && endOk && differs(endH, endV), q = tgtFlat && differs(tgtH, tgtV);
        if (q) { vote(tgtH, tgtV, 2); } else if (e && !tileSaid) vote(endH, endV, 1); else if (!sent && t - tDim > flip + 0.045 && tgtFlat) { newH = tgtH; newV = tgtV; known = true; }
        if (known && !sent) {
            choose(newH, newV, false); timed = true; double at = tDim + grey + delta; send(at, now); sent = true; planH = newH; planV = newV;
            note(String.format(Locale.US, "%.3f next: hue %.0f bright %.0f from the %s, tap%s%s %.0f %.0f -> %.0f %.0f lands in %.0f ms (delta %.0f, held %.0f)", t, newH, newV, tileSaid ? "tile" : "bar", useH ? " hue" : "", useV ? " bright" : "", fromH, fromV, wantH, wantV, (orderAt - now) * 1000, delta * 1000, dur));
        } else if (sent && tileSaid && loss(hd(planH, newH), Math.abs(planV - newV)) > 0.045f && now < tD - 0.008) {
            choose(newH, newV, false); double at = tD; send(at, now); planH = newH; planV = newV; note(String.format(Locale.US, "%.3f corrected by the tile: hue %.0f bright %.0f", t, newH, newV));
        }
    }
    private float planH, planV, greyLv;
    private boolean differs(float a, float b) { return hd(a, oldH) > 11 || Math.abs(b - oldV) > 7; }
    private void vote(float a, float b, int from) {
        if (cand > 0 && hd(a, candH) < 9 && Math.abs(b - candV) < 7) cand++; else { cand = 1; if (from == 2 && !tileSaid) flipT = t; } candH = a; candV = b;
        if (cand >= 2) { newH = a; newV = b; known = true; if (from == 2) { if (!tileSaid && flipT > tDim) { float f = (float) (flipT - tDim); if (f > 0.15f && f < 0.7f) flip += 0.25f * (f - flip); } tileSaid = true; } }
    }
    private double flipT;

    /** Sliders are bright again. */
    private void awake() {
        awakeT = t; if (turn) { float g = (float) (t - tDim); if (g > 0.25f && g < 0.8f) { nD++; grey += (nD <= 3 ? 0.34f : 0.15f) * (g - grey); } note(String.format(Locale.US, "%.3f awake after %.0f ms (average %.0f)", t, g * 1000, grey * 1000)); }
        turn = false; stable = 0;
    }

    /** For tests: looks without doing anything. */
    boolean see() { if (!lock && !find()) return false; eyes(); return vis; }
    /** For tests on a film: somebody else has just lifted a finger. */
    void lifted(double at) { taps++; tU = lastUp = at; tapOut = true; tD = at - 0.03; misses = 0; useH = useV = false; base = 0; }

    float perMatch() { return nCycle > 0 ? sumCycle / nCycle : 0; }
    void note(String s) { if (log.length() < 60000) log.append(String.format(Locale.US, "[%d] ", frames)).append(s).append('\n'); }

    // rows the bot reads once it has found the game
    private final int[] rows = new int[24]; int nRows() { int n = 0; for (int q = -4; q <= 4; q += 2) rows[n++] = ty + q; for (int q = -3; q <= 3; q++) rows[n++] = by + q; for (int q = -2; q <= 2; q++) { rows[n++] = hy + q; rows[n++] = vy + q; } return n; }
    int row(int i) { return rows[i]; }
}
