package com.zohxair.autotapper;

import java.util.Arrays;
import java.util.Locale;

/**
 * Ramp Roll: a car drives by itself on a floating road; drag left/right to steer round holes and onto ramps.
 *
 * Measured from the recording (lengths in camera heights "H", distances ahead in car distances "D", ~4.2 m):
 * the scene is plain perspective, so for anything on the road  sideways = (x − centre)/(y − horizon)  and
 * ahead = K/(y − horizon), K = car's wheel row − horizon. The road is 5 lanes of 0.35 H; holes, ramps and gaps all sit
 * on that grid, the road bends in S-curves. The camera sits half as far sideways as the car. The car falls when its
 * middle passes an edge. It answers a drag almost at once (~40 ms). A jump lasts ~1.05 s. The horizon is found from the
 * glow band, so none of this depends on where the game sits on the phone.
 *
 * Every frame: horizon → car → a top-down map of what is road → the safest path through it → where the finger must be.
 */
public abstract class RampBrain {
    abstract int px(int x, int y);
    int w, h;
    boolean skip(int x, int y) { return false; }

    // ------------------------------------------------------------------ camera and car
    float xc, yh, K, kGround, yhGround;            // centre column, horizon row, wheel row − horizon
    float carX, carBottom;                         // car's middle and wheel row on screen (px)
    float Xc;                                      // car's middle sideways of the camera (H) = half its position on the road
    float kh = 1;                                  // camera height over the road (1 on the ground, up to 1.33 in a jump)
    boolean seen; int seenRun, lostRun;
    float speed = 3.0f;                            // D per second
    float Zc = 1, wideRef = 0.283f;                // how far ahead of the camera the car is (1 on the ground; 0.88 on a ramp, up to 1.2 in a jump)
    static final int GROUND = 0, RAMP = 1, AIR = 2;
    int phase = GROUND;
    String state = "";
    final StringBuilder log = new StringBuilder();
    void log(String m) { if (log.length() > 90000) log.delete(0, 30000); log.append(m).append('\n'); }

    static int r(int c) { return c >> 16 & 0xff; }
    static int g(int c) { return c >> 8 & 0xff; }
    static int b(int c) { return c & 0xff; }
    static int max3(int c) { return Math.max(r(c), Math.max(g(c), b(c))); }
    static int dist(int a, int c) { return Math.max(Math.abs(r(a) - r(c)), Math.max(Math.abs(g(a) - g(c)), Math.abs(b(a) - b(c)))); }

    private float[] prof = new float[0];
    /** Horizon row from the glow band seen at both edges of the screen; NaN if there's no such band. */
    float findHorizon() {
        int y0 = (int) (0.36f * h), y1 = (int) (0.74f * h), n = y1 - y0; if (prof.length < n) prof = new float[n];
        int m = Math.max(4, Math.round(0.042f * w));
        for (int i = 0; i < n; i++) {
            int a = 0, c = 0, k = 0;
            for (int x = 1; x < m; x += 3) { int p = px(x, y0 + i), q = px(w - 1 - x, y0 + i); a += r(p) + g(p) + b(p); c += r(q) + g(q) + b(q); k++; }
            prof[i] = Math.min(a, c) / (float) k;                               // the road never covers both edges up here
        }
        int s = Math.max(2, Math.round(h / 400f));
        // peak of the smoothed profile
        float best = -1; int pk = -1;
        for (int i = s; i < n - s; i++) { float v = 0; for (int j = -s; j <= s; j++) v += prof[i + j]; v /= 2 * s + 1; if (v > best) { best = v; pk = i; } }
        int far = Math.round(0.082f * h); if (pk < 0 || pk + far >= n) return Float.NaN;
        float base = prof[pk + far]; if (best - base < 45) return Float.NaN;
        float half = (best + base) / 2; int up = pk, dn = pk;
        while (up > 0 && prof[up] > half) up--;
        while (dn < n - 1 && prof[dn] > half) dn++;
        if (up == 0 || dn - up < 0.03f * h || dn - up > 0.10f * h) return Float.NaN;
        return y0 + (up + dn) / 2f - 0.125f * (dn - up);
    }

    float carWide; private float wsum;                                                // distance over the rear wheels (px)
    private final int[] ra = new int[40], rb = new int[40];
    /** The car: its two black rear wheels, a fixed distance apart, are the lowest part of it. Sets carX, carBottom. */
    boolean findCar(float K0, float expectX, boolean anyHeight) {
        float cw = 0.290f * K0;
        int y0 = Math.max(0, (int) (yh + (anyHeight ? 0.05f : 0.72f) * K0)), y1 = Math.min(h - 1, (int) (yh + 1.12f * K0));
        int x0 = Math.max(0, (int) (expectX - 0.85f * K0)), x1 = Math.min(w - 1, (int) (expectX + 0.85f * K0));
        int run = 0, low = -1; float sum = 0, prev = 0; int need = Math.max(3, Math.round(0.017f * K0)), minW = Math.max(3, Math.round(0.07f * cw));
        for (int y = y1; y >= y0; y -= 2) {
            int n = 0, st = -1;
            for (int x = x0; x <= x1 + 1; x++) {
                boolean d = x <= x1 && max3(px(x, y)) < 60 && !skip(x, y);
                if (d) { if (st < 0) st = x; } else if (st >= 0) { if (x - st >= minW && n < ra.length) { ra[n] = st; rb[n++] = x; } st = -1; }
            }
            float bm = 0, bd = 1e9f; boolean ok = false; float bo = 0;
            for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) {
                float o = rb[j] - ra[i]; if (o < 0.80f * cw || o > 1.14f * cw) continue;
                if (rb[i] - ra[i] > 0.45f * cw && rb[j] - ra[j] > 0.45f * cw) continue;
                float m = (ra[i] + rb[j]) / 2f, d = Math.abs(m - (run > 0 ? prev : expectX)); if (d < bd) { bd = d; bm = m; bo = o; ok = true; }
            }
            if (ok && (run == 0 || Math.abs(bm - prev) < 0.06f * cw + 2)) { if (run == 0) { low = y; wsum = 0; } run++; sum += bm; wsum += bo; prev = bm; if (run >= need) { carX = sum / run; carBottom = low + 2; carWide = wsum / run; return true; } }
            else if (ok) { run = 1; low = y; sum = prev = bm; wsum = bo; }
            else { run = 0; sum = 0; }
        }
        return false;
    }

    // ------------------------------------------------------------------ top-down map
    static final float DZ = 0.1f, DX = 0.025f, XM = 1.7f; static final int NZ = 121, NX = 137;       // Z = 1..13 D ahead of the camera
    static final byte N = 0, R = 1, U = 2;                                                       // no road, road, can't tell
    final byte[][] map = new byte[NZ][NX]; final int[] rowRef = new int[NZ]; int roadRef = 0; private int refBad;
    float rowZ(int j) { return 1 + DZ * j; }
    float colX(int i) { return -XM + DX * i; }
    int colOf(float X) { return Math.max(0, Math.min(NX - 1, Math.round((X + XM) / DX))); }

    /** Road colour with light dust/glow or a faint shade on it still counts as road (a darker shade can be a hole's wall). */
    private static boolean roadLike(int c, int ref, int tol) {
        if (dist(c, ref) <= tol) return true;
        int rr = r(ref), rg = g(ref), rb = b(ref), cr = r(c), cg = g(c), cb = b(c);
        // towards white: c = ref + a(255 − ref)
        float ar = 255 - rr, ag = 255 - rg, ab = 255 - rb, n = ar * ar + ag * ag + ab * ab;
        if (n > 900) { float a = ((cr - rr) * ar + (cg - rg) * ag + (cb - rb) * ab) / n; if (a > 0 && a < 0.72f && Math.abs(cr - rr - a * ar) < 14 && Math.abs(cg - rg - a * ag) < 14 && Math.abs(cb - rb - a * ab) < 14) return true; }
        // towards black, same tint
        float m = rr * rr + rg * rg + rb * rb, k = (cr * rr + cg * rg + cb * rb) / m;
        return k > 0.80f && k < 1 && Math.abs(cr - k * rr) < 12 && Math.abs(cg - k * rg) < 12 && Math.abs(cb - k * rb) < 12;
    }

    private final int[] med = new int[64];
    private int medianColour(int n) { int[] q = new int[n]; int o = 0; for (int sh = 16; sh >= 0; sh -= 8) { for (int i = 0; i < n; i++) q[i] = med[i] >> sh & 0xff; Arrays.sort(q); o |= q[n / 2] << sh; } return o; }

    private int patch(float Z0, float Z1, float X0, float X1) {                      // the colour of a bit of road if it's even, else 0
        int n = 0;
        for (int q = 0; q < 5; q++) for (int k = 0; k < 5; k++) {
            float Z = Z0 + (Z1 - Z0) * q / 4, X = Xc + X0 + (X1 - X0) * k / 4; int y = Math.round(yh + K * kh / Z), x = Math.round(xc + X * K / Z); if (x < 0 || x >= w || y < 0 || y >= h) continue; med[n++] = px(x, y);
        }
        if (n < 12) return 0;
        int c = medianColour(n), same = 0; for (int i = 0; i < n; i++) if (dist(med[i], c) < 14) same++;
        return same > n * 0.7f && max3(c) > 110 && !white(c) && !purple(c) && !skyLike(c, Math.round(yh + K * kh / ((Z0 + Z1) / 2))) ? c : 0;
    }
    private final int[] look = new int[260]; private final int[] pc = new int[4]; private int refAge = 99;
    /** The commonest colour on the road ahead that isn't sky, wall or lip. */
    private int commonest(float Z0, float Z1) {
        int n = 0, all = 0;
        for (int q = 0; q < 14; q++) for (int k = 0; k < 17; k++) {
            float Z = Z0 + (Z1 - Z0) * q / 13, X = -0.8f + 1.6f * k / 16 - Xc; int y = Math.round(yh + K * kh / Z), x = Math.round(xc + X * K / Z); if (x < 0 || x >= w || y < 0 || y >= h) continue; all++;
            int c = px(x, y); if (max3(c) > 150 && !white(c) && !purple(c) && !skyLike(c, y) && n < look.length) look[n++] = c;
        }
        int best = 0, bc = 0; for (int i = 0; i < n; i += 3) { int m = 0; for (int k = 0; k < n; k++) if (dist(look[i], look[k]) < 14) m++; if (m > best) { best = m; bc = look[i]; } }
        return best > all * 0.12f ? bc : 0;
    }
    void updateRoadRef() {
        if (phase == RAMP) return;                                                    // under the wheels is the ramp now
        if (phase == AIR) {                                                           // the colour may change while we fly: look at where we land
            float left = (float) Math.max(0.1, landT - now), Z = 1 + speed * left; int c = commonest(Z * 0.95f, Math.min(12, Z * 0.95f + 2.5f)); refAge = 0;
            airRef = c != 0 && dist(c, roadRef) > 26 ? c : 0; return;
        }
        // where the car stands is road: straight ahead of it, just behind it, and beside it
        pc[0] = patch(1.62f, 1.95f, -0.09f, 0.09f); pc[1] = patch(0.80f, 0.92f, -0.15f, 0.15f); pc[2] = patch(1.05f, 1.30f, -0.24f, -0.19f); pc[3] = patch(1.05f, 1.30f, 0.19f, 0.24f);
        refAge++;
        if (roadRef == 0) { for (int c : pc) if (c != 0) { roadRef = c; return; } return; }
        for (int c : pc) if (c != 0 && dist(c, roadRef) < 26) { roadRef = c; refBad = 0; return; }
        int c = 0, votes = 0; for (int q : pc) if (q != 0) { int v = 0; for (int k : pc) if (k != 0 && dist(k, q) < 26) v++; if (v > votes) { votes = v; c = q; } }
        if (votes >= 2) refBad += refAge < 20 ? 5 : 2; else if (votes == 1) refBad++; else return;
        if (refBad > 8) { roadRef = c; refBad = 0; Arrays.fill(memRow, -1); hn = 0; log(String.format(Locale.US, "%.2f new road colour %06x", now, c)); }
    }
    private int airRef;

    // sky colour per screen row, learned at the screen's edges (starts with the purple sky's own colours)
    private int[] sky; private static final float[] SY = {0, .042f, .080f, .118f, .155f, .193f, .231f, .27f, .31f, .345f, .383f, .42f, .46f};
    private static final int[] SC = {0x8a71a1, 0x634f8a, 0x4f4183, 0x4c3e8a, 0x4b3c8e, 0x4c3c97, 0x503fa3, 0x5341ac, 0x5542b7, 0x5942be, 0x5c45c9, 0x5f47d3, 0x6149d8};
    private void learnSky() {
        if (sky == null || sky.length != h) sky = new int[h];
        for (int y = (int) yh; y < h; y++) {
            if (sky[y] == 0) { float f = (y - yh) / h; int i = 0; while (i < SY.length - 2 && SY[i + 1] < f) i++; sky[y] = SC[f > SY[SY.length - 1] ? SC.length - 1 : f - SY[i] < SY[i + 1] - f ? i : i + 1]; }
        }
        // follow the edge columns down from the horizon until something else (the road) starts
        for (int side = 0; side < 2; side++) {
            int x = side == 0 ? 1 : w - 2, prev = px(x, (int) yh + 6);
            for (int y = (int) yh + 6; y < h; y++) { int c = px(x, y); if (dist(c, prev) > 9 || skip(x, y)) break; prev = c; if (y > yh + 0.03f * h) sky[y] = c; }
        }
    }
    boolean skyLike(int c, int y) { return y >= 0 && y < h && sky != null && sky[y] != 0 && dist(c, sky[y]) < 20; }

    void buildMap() {
        Arrays.fill(rowRef, 0);
        int ref = phase == AIR && airRef != 0 ? airRef : roadRef, j0 = Math.round((1.6f - 1) / DZ), ref0 = ref;
        // colours near → far: the road's colour drifts slowly with distance (theme bands, haze) but is the same across a row
        int gap = 0;
        for (int j = j0; j < NZ; j++) {
            float s = K * kh / rowZ(j); int y = Math.round(yh + s), n = 0;
            int tol = gap > 0 ? 24 : 15; long sr = 0, sg = 0, sb = 0;
            for (int i = 0; i < NX; i += 2) { int x = Math.round(xc + colX(i) * s / kh); if (x < 0 || x >= w || y >= h) continue; int c = px(x, y); if (dist(c, ref) <= tol) { sr += r(c); sg += g(c); sb += b(c); n++; } }
            if (n >= 3) { ref = (int) (sr / n) << 16 | (int) (sg / n) << 8 | (int) (sb / n); gap = 0; }
            else { int c = newColour(y, s / kh); if (c != 0) { ref = c; gap = 0; } else gap++; }
            rowRef[j] = ref;
        }
        for (int j = 0; j < j0; j++) rowRef[j] = rowRef[j0] != 0 ? ref0 : 0;
        float half = 0.20f;
        for (int j = 0; j < NZ; j++) {
            float s = K * kh / rowZ(j), sx = s / kh; int y = Math.round(yh + s); byte[] m = map[j]; ref = rowRef[j];
            boolean carRow = phase == AIR ? y > carBottom - 0.42f * kGround && y < carBottom + 4 : y > carBottom - 0.40f * kGround || rowZ(j) < 1.62f;
            float zr = rowZ(j) / Zc; boolean shadow = (phase == AIR || now - landT < 0.5) && zr > 0.80f && zr < 1.45f;
            for (int i = 0; i < NX; i++) {
                float X = colX(i); int x = Math.round(xc + X * sx);
                if (x < 0 || x >= w || y < 0 || y >= h) { m[i] = N; continue; }
                if ((carRow || shadow) && Math.abs(x - carX) < half * kGround) { m[i] = U; continue; }
                int c = px(x, y);
                m[i] = roadLike(c, ref, 18) ? R : N;
            }
            // specks and dust: fill short gaps between road, drop tiny islands
            fill(m, N, R, Math.max(4, Math.round(2.2f / Math.max(0.6f, sx * DX)) + 1));
            fill(m, R, N, 2);
        }
        for (int i = 0; i < NX; i++) for (int j = 1; j < NZ - 1; j++) if (map[j][i] == N && map[j - 1][i] == R) { int e = j; while (e < NZ && e - j < 4 && map[e][i] == N) e++; if (e < NZ && e - j < 4 && map[e][i] == R) for (int k = j; k < e; k++) map[k][i] = R; }
    }
    private final int[] nc = new int[40];
    /** Commonest bright colour in one row that is neither sky nor wall nor lip; 0 if there's too little of it. */
    private int newColour(int y, float sx) {
        if (y < 0 || y >= h) return 0; int n = 0;
        for (float X = -1.0f - Xc; X <= 1.0f - Xc && n < nc.length; X += 0.055f) { int x = Math.round(xc + X * sx); if (x < 0 || x >= w) continue; int c = px(x, y); if (max3(c) >= 200 && !white(c) && !purple(c) && !skyLike(c, y) && !underLip(x, y)) nc[n++] = c; }
        if (n < 5) return 0;
        int best = 0, bc = 0; for (int i = 0; i < n; i++) { int m = 0; for (int k = 0; k < n; k++) if (dist(nc[i], nc[k]) < 12) m++; if (m > best) { best = m; bc = nc[i]; } }
        return best >= 5 ? bc : 0;
    }
    private static void fill(byte[] m, byte what, byte with, int n) {
        for (int i = 0; i < NX; ) {
            if (m[i] != what) { i++; continue; }
            int j = i; while (j < NX && m[j] == what) j++;
            if (j - i <= n && i > 0 && j < NX && m[i - 1] == with && m[j] == with) for (int k = i; k < j; k++) m[k] = with;
            i = j;
        }
    }

    // ------------------------------------------------------------------ raised roads
    // A fork puts a second road 0.72 H above the ground, with a purple front wall. Its top has exactly the road's colour, and the
    // camera lines up with its side just when the car is in the lane next to it, so in the picture the two can touch. Its place is
    // taken from the front wall while it's still far; from then on whatever lies beyond its side isn't ground.
    static final float RISE = 0.72f; float plL, plR; double plZ, plT = -99; int plN; double odo;    // sides (world), where it starts, how often seen
    private float sideL = Float.NaN, sideR = Float.NaN; private double sideLT = -99, sideRT = -99;
    private static boolean purple(int c) { int rr = r(c), gg = g(c), bb = b(c); return bb > 100 && bb < 212 && rr > 52 && rr < 168 && bb * 100 > rr * 110 && gg * 100 < rr * 64; }   // darker than any road
    private static float grid(float X) { float q = -0.875f + 0.35f * Math.round((X + 0.875f) / 0.35f); return Math.abs(q - X) < 0.10f ? q : X; }
    private void findRaised(float hp) {
        int y0 = Math.round(yh + 0.026f * K), y1 = Math.min(h - 2, Math.round(yh + 0.95f * K));
        for (int y = y1; y > y0; y -= 3) {
            int need = Math.max(12, Math.round(1.2f * (y - yh))), a = -1, ba = 0, be = -1;
            for (int x = 1; x < w + 4; x += 4) { boolean q = x < w && purple(px(x, y)); if (q) { if (a < 0) a = x; } else if (a >= 0) { if (x - a > be - ba) { ba = a; be = x; } a = -1; } }
            if (be - ba < need) continue;
            int len = be - ba, top = y;                                             // up to the wall's upper edge
            while (top > y0 - 4) { int n = 0, all = 0; for (int x = ba + 2; x < be - 2; x += Math.max(2, len / 16)) { all++; if (purple(px(x, top - 1))) n++; } if (n < 0.6f * all) break; top--; }
            int c = px((ba + be) / 2, Math.max(0, top - Math.max(5, Math.round(0.006f * h)))); if (skyLike(c, top - 5) || purple(c)) continue;
            int l = ba, rr = be; while (l > 0 && purple(px(l - 1, top + 1))) l--; while (rr < w - 1 && !purple(px(rr, top + 1)) && rr > l) rr--; while (rr < w - 1 && purple(px(rr + 1, top + 1))) rr++;
            float s = top - 2.5f * h / 1170f - yh; if (s < 5) return;
            if ((rr - l) / s * (1 / hp) * 0.28f < 2.2f && !(l <= 1 || rr >= w - 2)) continue;                // a wall on the ground is never that wide for its height
            float L = l <= 1 ? Float.NaN : grid((l - xc) / s * hp + Xc), Rr = rr >= w - 2 ? Float.NaN : grid((rr + 1 - xc) / s * hp + Xc); double z = odo + hp * K / s;
            boolean same = plN > 0 && Math.abs(z - plZ) < 1.2 && t0(plT) < 1.0; if (!same) { plN = 0; plL = Float.isNaN(L) ? -0.875f : L; plR = Float.isNaN(Rr) ? 0.875f : Rr; plZ = z; }
            float k = 1f / Math.min(++plN, 6); if (!Float.isNaN(L)) plL += k * (L - plL); if (!Float.isNaN(Rr)) plR += k * (Rr - plR); plZ += k * (z - plZ); plT = now; return;
        }
    }
    private double t0(double t) { return now - t; }
    /** A ramp hides the road behind it: those bits come from memory. */
    private void hideBehindRamps() {
        for (int q = 0; q < ramps; q++) {
            float lip = rZ[q] + 0.85f; if (rZ[q] < 0.2f) continue; int j0 = Math.max(0, Math.round((rZ[q] + 0.15f - 1) / DZ)), j1 = Math.min(NZ - 1, Math.round((2.04f * lip - 1) / DZ));
            for (int j = j0; j <= j1; j++) {
                float Z = rowZ(j), lo = 9, hi = -9;
                for (int k = 1; k <= 6; k++) { float u = k / 6f, z = rZ[q] + 0.85f * u; if (z < Z && kh * (1 - z / Z) < 0.51f * u * u + 0.01f) { lo = Math.min(lo, Math.min(rA[q] * Z / z, rA[q])); hi = Math.max(hi, Math.max(rB[q] * Z / z, rB[q])); if (rA[q] > 0) lo = Math.min(lo, rA[q] * Z / z); if (rB[q] < 0) hi = Math.max(hi, rB[q] * Z / z); } }
                if (hi < lo) continue; int a = colOf(lo - 0.015f), b = colOf(hi + 0.015f); for (int i = a; i <= b; i++) map[j][i] = U;
            }
        }
    }
    boolean toUpper, onUpper;
    private void cutRaised() {
        float hp = kh - RISE; if (hp < 0.1f) return;
        findRaised(hp);
        for (int side = -1; side <= 1; side += 2) {
            // rows where the road's colour reaches far outside any road on the ground
            boolean[] out = flag; Arrays.fill(out, false); int first = -1, total = 0, vis0 = -1;
            for (int j = 0; j < NZ; j++) {
                float sx = K / rowZ(j); int y = Math.round(yh + sx * kh), n = 0, rn = 0; if (y >= h || rowRef[j] == 0) continue;
                for (float q = 1.30f; q <= 1.56f; q += 0.05f) { int x = Math.round(xc + (side * q - Xc) * sx); if (x < 1 || x >= w - 1) continue; n++; if (roadLike(px(x, y), rowRef[j], 18)) rn++; }
                if (n < 3) continue; if (vis0 < 0) vis0 = j;
                if (rn >= n - 1) { out[j] = true; total++; if (first < 0) first = j; }
            }
            double age = now - (side < 0 ? sideLT : sideRT);
            if (total < 4) continue;
            if (first == vis0) for (int j = 0; j < vis0; j++) out[j] = true;           // nearer rows: too close to see that far out, but it's the same thing
            float cut = Float.NaN;
            if (plN >= 3 && now - plT < 15 && plZ - odo < 14 * hp + 1) { float e = side < 0 ? plR : plL; if (side * e < 0.6f) cut = e; }
            if (Float.isNaN(cut)) {                                                  // from its own near side, where that can be seen: it's raised, so it shows up 1/hp too far out
                int n = 0; for (int j = first; j < NZ && n < tmp.length; j++) if (out[j]) {
                    int i = side < 0 ? 0 : NX - 1; while (i >= 0 && i < NX && map[j][i] != R) i -= side; int g0 = i; while (i >= 0 && i < NX && map[j][i] == R) i -= side;
                    if (g0 < 0 || g0 >= NX || Math.abs(g0 - (side < 0 ? 0 : NX - 1)) > 4 || i < 0 || i >= NX) continue; float X = Xc + hp * (colX(i) + side * DX / 2), q = -0.875f + 0.35f * Math.round((X + 0.875f) / 0.35f);
                    if (Math.abs(q - X) < 0.055f && Math.abs(q) < 0.6f) tmp[n++] = q;
                }
                if (n >= 5) { Arrays.sort(tmp, 0, n); if (tmp[n / 4] == tmp[3 * n / 4]) cut = tmp[n / 2]; }
            }
            if (Float.isNaN(cut) && age < 1.0) cut = side < 0 ? sideL : sideR;
            if (Float.isNaN(cut)) {                                                  // not seen yet: the narrow road's own edge on the stretch before
                float e = Float.NaN; int wide = 0;
                for (int j = first - 1; j >= Math.max(0, first - 45) && wide < 3; j--) {
                    int l = 0, rr = NX - 1; while (l < NX && map[j][l] != R) l++; while (rr >= 0 && map[j][rr] != R) rr--; if (rr <= l) continue;
                    float L = colX(l) + Xc, Rr = colX(rr) + Xc; if (L < -0.95f || Rr > 0.95f) continue; if (Rr - L > 1.12f) { wide++; continue; } wide = 0; float X = side < 0 ? L : Rr; if (Float.isNaN(e) || side * X > side * e) e = X;
                }
                if (Float.isNaN(e) || side * e > 0.7f) continue; cut = grid(e);
            }
            if (side < 0) { sideL = cut; sideLT = now; } else { sideR = cut; sideRT = now; }
            float in = cut - Xc, hid = in / hp;                                       // ground cells hidden behind its near side
            for (int j = 0; j < NZ; j++) if (out[j]) for (int i = 0; i < NX; i++) { float X = colX(i); if (side * X > side * in - 0.012f) map[j][i] = N; else if (side * X > side * hid - 0.02f && map[j][i] == R) map[j][i] = U; }
        }
    }
    private final float[] tmp = new float[NZ];
    private final boolean[] flag = new boolean[NZ];

    // what was seen of each bit of road, kept in place while we drive on: for road hidden by the car or by a raised road, and so that
    // smoke flying past for a few frames doesn't look like a hole (a spot must look different four times running to change)
    private static final int MR = 256, MC = 113; private static final float MX = 1.4f; private final byte[][] mem = new byte[MR][MC]; private final int[] memRow = new int[MR]; { Arrays.fill(memRow, -1); }
    private void recall() {
        int near = phase == GROUND ? 9 : 0;                                           // rows closer than Z 1.9: taken from when they were further ahead
        for (int j = 0; j < NZ; j++) {
            int z = (int) Math.floor((odo + rowZ(j)) / DZ + 0.5), q = Math.floorMod(z, MR); boolean ours = memRow[q] == z; byte[] m = mem[q];
            if (!ours) { memRow[q] = z; Arrays.fill(m, (byte) 0); }
            for (int i = 0; i < NX; i++) {
                int c = Math.round((colX(i) + Xc + MX) / DX); byte v = map[j][i]; if (c < 0 || c >= MC) { if (v == U) map[j][i] = N; continue; }                 // off any road
                if (j >= near && v != U) { m[c] = (byte) Math.max(-4, Math.min(4, m[c] + (v == R ? 1 : -1))); if (m[c] != 0) map[j][i] = m[c] > 0 ? R : N; continue; }
                if (m[c] != 0) map[j][i] = m[c] > 0 ? R : N; else if (v == U) map[j][i] = j < 9 && phase == GROUND ? R : U;
            }
        }
    }
    // earlier maps, for measuring the speed
    private static final int HB = 24; private final byte[][][] hist = new byte[HB][NZ][NX]; private final double[] hT = new double[HB]; private final float[] hX = new float[HB]; private final double[] hO = new double[HB]; private int hp, hn; double now;
    void remember() {
        for (int j = 0; j < NZ; j++) System.arraycopy(map[j], 0, hist[hp][j], 0, NX);
        hT[hp] = now; hO[hp] = odo; hX[hp] = Xc; hp = (hp + 1) % HB; hn = Math.min(HB, hn + 1);
    }
    /** The game stood still for a moment: match this map with the last one to see how far the car really moved. */
    private void afterFreeze(double gap) {
        if (hn == 0 || phase != GROUND) return; int k = Math.floorMod(hp - 1, HB); if (now - hT[k] > 0.6) return;
        int di = Math.round((Xc - hX[k]) / DX), hi = Math.min(50, (int) (1.35 * speed * gap / DZ) + 3), bs = -1, be = Integer.MAX_VALUE, worst = 0;
        for (int s = 0; s <= hi; s++) { int e = 0; for (int j = 8; j < 60; j++) for (int i = 16; i < NX - 16; i += 2) { int ii = i + di; if (j + s >= NZ || ii < 0 || ii >= NX) continue; byte p = map[j][i], o = hist[k][j + s][ii]; if (p != o && p != U && o != U) e++; } if (e < be) { be = e; bs = s; } worst = Math.max(worst, e); }
        if (worst - be < 60 || be > 0.4f * worst) return;
        double real = hO[k] + bs * DZ; if (Math.abs(real - odo) > 0.12) { log(String.format(Locale.US, "%.2f froze for %.0f ms, moved %.1f instead of %.1f", now, gap * 1000, bs * DZ, odo - hO[k])); double d = real - odo; odo = real; for (Tr q : trs) q.t0 = -9; }
    }
    /** Speed from how far the holes/edges moved towards us since ~0.25 s ago. */
    void measureSpeed() {
        int k = -1; for (int q = 1; q <= hn; q++) { int id = Math.floorMod(hp - q, HB); double d = now - hT[id]; if (d > 0.45) break; k = id; if (d > 0.235) break; }
        if (k < 0) return;
        double d = now - hT[k]; if (d < 0.15) return;
        int di = Math.round((Xc - hX[k]) / DX), bestS = -1, bestE = Integer.MAX_VALUE, worst = 0;
        int lo = Math.max(1, (int) (0.55 * speed * d / DZ)), hi = Math.min(60, (int) (1.6 * speed * d / DZ) + 2); int[] err = new int[hi + 2];
        int jEnd = 45; for (int q = 0; q < ramps; q++) if (rZ[q] > 1.2f) jEnd = Math.min(jEnd, (int) ((rZ[q] - 1) / DZ) - 1);   // a ramp rises, so it doesn't move like the road
        if (jEnd < 20) return;
        for (int s = lo - 1; s <= hi + 1; s++) {
            int e = 0;
            for (int j = 10; j < jEnd; j++) { if (j + s >= NZ || j + s < 0) continue; for (int i = 20; i < NX - 20; i += 2) { int ii = i + di; if (ii < 0 || ii >= NX) continue; byte p = map[j][i], o = hist[k][j + s][ii]; if (p != o && p != U && o != U) e++; } }
            if (s >= 0 && s < err.length) err[s] = e; if (s < lo || s > hi) continue; if (e < bestE) { bestE = e; bestS = s; } if (e > worst) worst = e;
        }
        if (bestS <= lo || bestS >= hi || worst - bestE < 90 || bestE > 0.45f * worst) return;    // plain road: nothing to measure on
        int wing = Math.min(err[Math.max(0, bestS - 3)], err[Math.min(hi + 1, bestS + 3)]) - bestE; if (wing < 30 || wing < bestE * 0.6f) return;
        float a = err[bestS - 1], b0 = err[bestS], c = err[bestS + 1], m = Math.max(a, c) - b0, off = m > 0 ? 0.5f * (a - c) / m : 0;
        takeSpeed((float) ((bestS + off) * DZ / d), 0.10f);
    }
    private float oddV; private int oddN;
    private void takeSpeed(float v, float k) {
        if (v < 1.5f || v > 40) return;
        if (Math.abs(v - speed) > 0.10f * speed) {                                    // not believed until it has been seen a while
            if (oddN > 0 && Math.abs(v - oddV) < 0.07f * oddV) { oddV += 0.2f * (v - oddV); if (++oddN > 14) { speed = oddV; oddN = 0; log(String.format(Locale.US, "%.2f speed corrected to %.1f", now, speed)); } } else { oddV = v; oddN = 1; }
            return;
        }
        if (oddN > 0) oddN--;
        speed += k * (v - speed); vSeen++;
    }
    int vSeen;

    // ------------------------------------------------------------------ ramps
    static final int MAXR = 6; int ramps, lips; final float[] rZ = new float[MAXR], rA = new float[MAXR], rB = new float[MAXR], rLip = new float[MAXR];
    private static boolean white(int c) { return r(c) > 243 && g(c) > 243 && b(c) > 243; }
    /** Each ramp ends in a pure white lip; from the lip walk down its face to where it starts on the road. */
    private final int[] segA = new int[24], segB = new int[24], segY = new int[24]; private int ns; private float bx0, bx1, by0, by1;
    private void findLips() {
        ns = 0; int yTop = Math.round(yh + 0.045f * K), yBot = Math.min(h - 2, Math.round(yh + 1.05f * K));
        bx0 = carX - 0.19f * kGround; bx1 = carX + 0.19f * kGround; by0 = carBottom - 0.40f * kGround; by1 = carBottom + 6;
        for (int y = yTop; y <= yBot; y += 2) {
            int minLen = Math.max(4, Math.round(0.30f * (y - yh))), st = Math.max(2, Math.min(12, Math.round(0.12f * (y - yh))));
            for (int x = 0; x < w; ) {
                if (!white(px(x, y)) || y > by0 && y < by1 && x > bx0 && x < bx1) { x += st; continue; }
                int a = x; while (a > 0 && white(px(a - 1, y))) a--; int e = x; while (e < w - 1 && white(px(e + 1, y))) e++;
                if (e - a >= minLen) {
                    int hit = -1; for (int q = 0; q < ns; q++) if (y - segY[q] <= 4 && a < segB[q] && e > segA[q]) hit = q;
                    if (hit < 0 && ns < 24) { hit = ns++; }
                    if (hit >= 0) { segA[hit] = a; segB[hit] = e; segY[hit] = y; }
                }
                x = e + 2;
            }
        }
        for (int q = 0; q < ns; q++) while (segY[q] < yBot && white(px((segA[q] + segB[q]) / 2, segY[q] + 1))) segY[q]++;
        lips = ns;
    }
    private boolean underLip(int x, int y) { for (int q = 0; q < ns; q++) { int m = Math.round(0.45f * (y - segY[q])) + 4; if (y >= segY[q] - 3 && x > segA[q] - m && x < segB[q] + m) return true; } return false; }
    void findRamps() {
        ramps = 0;
        for (int q = 0; q < ns && ramps < MAXR; q++) {
            float a = segA[q], e = segB[q]; int y = segY[q] + 2; boolean ok = false; int steps = 0;
            for (; y < h - 1; y++) {
                float mid = (a + e) / 2; int xm = Math.round(mid);
                boolean hidden = y > by0 && y < by1 && a < bx1 && e > bx0;
                if (hidden) {                                                   // the car covers part of it: look beside the car
                    float left = bx0 - a, right = e - bx1; if (Math.max(left, right) < 5) { steps++; continue; }
                    xm = Math.round(left > right ? a + left / 2 : e - right / 2);
                }
                int c = px(Math.max(0, Math.min(w - 1, xm)), y);
                float z = K * kh / (y - yh); int jj = Math.round((z - 1) / DZ), ref = jj >= 0 && jj < NZ && rowRef[jj] != 0 ? rowRef[jj] : roadRef;
                if (dist(c, ref) <= 20) { ok = true; break; }
                if (skyLike(c, y)) break;
                int l = xm, rr = xm; while (l > 0 && near(px(l - 1, y), c)) l--; while (rr < w - 1 && near(px(rr + 1, y), c)) rr++;
                if (hidden) { if (xm < carX) a = l; else e = rr; } else { if (rr - l < 0.5f * (e - a)) { if (steps < 3) { steps++; continue; } break; } a = l; e = rr; }
                steps++;
            }
            float s = y - yh;
            if (y >= h - 1) { ok = true; }                                      // it starts below the screen: we're on it
            if (!ok || steps < 2) continue;
            int d = ramps++; rZ[d] = y >= h - 1 ? 0.5f : K * kh / s; rA[d] = (a - 0.5f - xc) * kh / s; rB[d] = (e + 0.5f - xc) * kh / s; rLip[d] = K * kh / (segY[q] - yh);
        }
    }
    private static boolean near(int a, int c) { return dist(a, c) <= 12; }

    // ramps kept in place on the road, so a ramp the car starts to cover (or a one-frame slip) doesn't move
    private static class Tr { float A, B; double z, seen, z0, t0; int n; float v; }
    private final java.util.ArrayList<Tr> trs = new java.util.ArrayList<>();
    void trackRamps() {
        for (int q = 0; q < ramps; q++) {
            float Z = rZ[q], A = rA[q] + Xc, B = rB[q] + Xc; Tr m = null; double bd = 9;
            for (Tr k : trs) { double d = Math.abs(k.z - odo - Z); if (Math.abs(k.A - A) < 0.13f && Math.abs(k.B - B) < 0.13f && d < 0.35 + 0.10 * Z && d < bd) { bd = d; m = k; } }
            if (Z < 1.45f) { if (m != null) m.seen = now; continue; }                    // the car hides part of it from here on
            if (m == null) { if (trs.size() > 12 || B - A < 0.25f) continue; m = new Tr(); m.A = A; m.B = B; m.z = odo + Z; m.z0 = Z; m.t0 = now; trs.add(m); }
            m.n++; m.seen = now; float k = Math.max(0.12f, 1f / m.n), kz = Math.max(Z < 4 ? 0.35f : 0.2f, 1f / m.n); m.A += k * (A - m.A); m.B += k * (B - m.B); m.z += kz * (odo + Z - m.z);
            if (now - m.t0 > 0.16) { if (Z < 9 && m.n > 5 && now - m.t0 < 0.4) takeSpeed((float) ((m.z0 - Z) / (now - m.t0)), 0.12f); m.z0 = Z; m.t0 = now; }
        }
        ramps = 0;
        for (java.util.Iterator<Tr> it = trs.iterator(); it.hasNext(); ) {
            Tr k = it.next(); double Z = k.z - odo;
            if (Z < 0.0 || now - k.seen > (Z < 2.2 ? 0.45 : 0.25)) { it.remove(); continue; }
            if (k.n < 2 || ramps >= MAXR) continue;
            int d = ramps++; rZ[d] = (float) Z; rA[d] = grid(k.A) - Xc; rB[d] = grid(k.B) - Xc;
        }
    }

    // ------------------------------------------------------------------ one look at the picture
    float khAir = 1, khGround = 1;                                                            // camera height over the road we're driving on (less than 1 on a raised road)
    private boolean phaseSlope() { return trN > 0 && trBase - now < 0.05; }          // the wheels rise because we're on a ramp
    boolean guess; private int guessRun; private float lastCarX, expectShift, lastLow = 1;
    /** Any of the car's black parts near its last place? */
    private boolean carStillThere() { int n = 0; for (int y = (int) (yh + 0.62f * kGround); y < yh + 1.0f * kGround; y += 4) for (int x = (int) (lastCarX - 0.17f * kGround); x < lastCarX + 0.17f * kGround; x += 4) if (x >= 0 && x < w && y < h && max3(px(x, y)) < 60) n++; return n > 25 * (kGround / 340f) * (kGround / 340f); }
    double lastSeenT = -1; private double prevT = -1; double airT = -1; float airH;
    /** Everything the picture says. True if the game's road and car are there. */
    boolean perceive(double t) {
        now = t; xc = w / 2f;
        if (sky != null && sky.length != h) sky = null;
        float y = findHorizon(); boolean hor = !Float.isNaN(y);
        float K0 = kGround > 0 ? kGround : 0.2911f * h;                          // 0.291 h in the recording
        if (hor) yh = y; else if (yh <= 0) { seen = false; return false; }
        float ex = seen ? carX : xc;
        boolean car = findCar(K0, ex, phase != GROUND);
        if (!car && phase == GROUND) car = findCar(K0, ex, true);
        // something drawn over a wheel (the game's own white drag hint, sparkles): on the road we know where it must be
        boolean guessed = false;
        if (!car && hor && phase == GROUND && seen && kGround > 0 && guessRun < 40 && carStillThere()) { carBottom = yh + kGround * lastLow; carX = lastCarX + expectShift; car = true; guessed = true; guessRun++; }
        if (car && !guessed) { guessRun = 0; lastCarX = carX; expectShift = 0; }
        guess = guessed;
        if (!car || !hor && lostRun > 4) { lostRun++; seenRun = 0; if (lostRun > 6) seen = false; state = hor ? "Looking for the car…" : "Waiting for the game"; prevT = t; if (!car) return false; }
        lostRun = 0; seenRun++; seen = true; lastSeenT = t;
        double gap = prevT > 0 ? t - prevT : 0; float dt = (float) Math.min(0.25, gap); prevT = t;
        speed += 0.343f * dt; odo += speed * dt;                                 // it speeds up steadily by itself
        float low = carBottom - yh;
        if (kGround > 0 && !guessed) lastLow = low / kGround;
        if (kGround == 0) { kGround = low; yhGround = yh; }
        // on the ground the wheels stay at one row; it drifts slightly as the speed grows
        if (phase == GROUND && Math.abs(low - kGround) < 0.05f * kGround) { kGround += 0.05f * (low - kGround); yhGround += 0.05f * (yh - yhGround); }
        K = kGround;
        if (!guessed && carWide > 0) { float z = wideRef * K / carWide; if (z > 0.7f && z < 1.45f) Zc += (dt > 0 ? 0.45f : 1f) * (z - Zc); }
        if (phase == GROUND && !guessed && t - landT > 1.2 && trN == 0) wideRef += 0.02f * (carWide / K - wideRef);
        if (phase == GROUND && t - landT > 1.2 && trN == 0) Zc += 0.5f * (1 - Zc);
        Xc = (carX - xc) / K * Zc;
        if (phase == GROUND && !onUpper) khGround = 1;
        if (phase == AIR) { airH = Math.max(0, 1 - low / K * Zc) / 0.70f; float k = 1 + 0.30f * airH; khAir += (k - khAir) * (1 - (float) Math.exp(-dt / 0.06f)); kh = khAir; }   // the camera follows 30 % of the car's height, a little late
        else { khAir = 1; kh = onUpper ? khGround : 1; }
        if (phase != AIR) learnSky();
        updateRoadRef();
        if (roadRef == 0) { state = "Looking for the road…"; return false; }
        findLips();
        buildMap();
        findRamps();
        if (phase == GROUND) trackRamps();
        if (gap > 0.055) afterFreeze(gap);
        if (onUpper) { for (int j = 0; j < NZ; j++) for (int i = 0; i < NX; i++) { float X = colX(i) + Xc; if (X < plL - 0.02f || X > plR + 0.02f) map[j][i] = N; } }
        else if (khGround > 0.9f) { cutRaised(); hideBehindRamps(); }
        if (phase == GROUND) measureSpeed();
        remember();                                                                  // as seen, before memory is mixed in
        recall();
        return true;
    }

    // ------------------------------------------------------------------ planning
    // Costs are per 1/60 s of driving. Besides keeping away from edges, a place is worth more the longer the road straight
    // ahead of it lasts, so the car moves over early instead of at the last moment.
    static final float DEAD = 2000, FAST = 7f, CALM = 0.62f; static float RAMP_PRICE = 110, BADW = 9;       // FAST: sideways speed the plan may count on (H/s)
    private final float[][] V = new float[NZ + 1][NX], fr = new float[NZ + 1][NX]; private final byte[][] go = new byte[NZ][NX], m2 = new byte[NZ][NX]; private final boolean[][] bad = new boolean[NZ][NX]; private final byte[][] bd = new byte[NZ][NX];
    private final float[] cl = new float[NX], cr = new float[NX]; float planCost, freeAhead, pathX0; int endRamp = -1; final float[] path = new float[NZ]; int pathN, pathJ, pathSub = 1;
    static float sq(float v) { return v * v; }
    private static float edgeCost(float clear) { return 2.5f * sq(Math.max(0, 1 - clear / 0.13f)) + 0.25f * sq(Math.max(0, 1 - clear / 0.42f)); }

    /** Cheapest way through the map from (Zs, Xs); returns where to be at Zt. Rows before Zfree can't hurt (in the air). */
    float plan(float Zs, float Xs, float Zt, float Zfree) {
        float v0 = Math.max(1.5f, speed); int sub = Math.max(1, Math.round(v0 / 60f / DZ)); pathSub = sub;
        int js = Math.max(0, Math.min(NZ - 14 * sub, Math.round((Zs - 1) / DZ))), jf = Math.round((Zfree - 1) / DZ), NS = (NZ - js) / sub;
        float dt = sub * DZ / v0, kc = 60 * dt;
        for (int j = 0; j < NZ; j++) System.arraycopy(map[j], 0, m2[j], 0, NX);
        int dz = Math.max(1, Math.round((0.05f + 0.03f * speed) / DZ));
        int[] gk = new int[MAXR], ga = new int[MAXR], gb = new int[MAXR];
        for (int q = 0; q < ramps; q++) {
            int gj = Math.round((rZ[q] - 1) / DZ); gk[q] = Math.floorDiv(gj - js, sub); ga[q] = colOf(rA[q] + 0.04f); gb[q] = colOf(rB[q] - 0.04f);
            for (int j = Math.max(0, gj - 1); j <= Math.min(NZ - 1, gj + dz + sub); j++) for (int i = ga[q]; i <= gb[q]; i++) m2[j][i] = R;
        }
        for (int i = 0; i < NX; i++) {                                              // holes, a little longer than they are: when we get there is never exact
            int last = -999; for (int j = 0; j < NZ; j++) { if (m2[j][i] == N && j >= jf) last = j; bad[j][i] = j >= jf && j - last <= dz; bd[j][i] = (byte) Math.min(99, j - last); }
            last = 9999; for (int j = NZ - 1; j >= 0; j--) { if (m2[j][i] == N && j >= jf) last = j; if (j >= jf - dz && last - j <= dz) { bad[j][i] = true; bd[j][i] = (byte) Math.min(bd[j][i], last - j); } }
        }
        Arrays.fill(V[NS], 0); Arrays.fill(fr[NS], CALM);
        int S = Math.max(1, Math.min(12, Math.round(FAST * dt / DX)));
        float[] mv = new float[S + 1]; for (int e = 0; e <= S; e++) { float v = e * DX / dt; mv[e] = kc * (0.022f * v * v + 0.01f * v); }
        for (int k = NS - 1; k >= 0; k--) {
            int j = js + k * sub, j1 = Math.min(NZ - 1, j + sub - 1); float d = 9; float[] f = fr[k], fn = fr[k + 1], vn = V[k + 1], vk = V[k];
            for (int i = 0; i < NX; i++) { boolean x = bad[j][i] || bad[j1][i]; d = x ? 0 : d + DX; cl[i] = d; }
            d = 9; for (int i = NX - 1; i >= 0; i--) { boolean x = bad[j][i] || bad[j1][i]; d = x ? 0 : d + DX; cr[i] = d; }
            // how long the road straight ahead lasts
            for (int i = 0; i < NX; i++) { boolean dead = false; if (j1 >= jf) for (int q = Math.max(j, jf); q <= j1; q++) if (m2[q][i] == N) dead = true; f[i] = dead ? 0 : j1 < jf ? CALM : Math.min(CALM, fn[i] + dt); }
            for (int q = 0; q < ramps; q++) if (k >= gk[q] && k <= gk[q] + 1) for (int i = ga[q]; i <= gb[q]; i++) f[i] = CALM;
            float left = (NS - k) * dt * 1000;                                       // falling later is always better than falling now
            for (int i = 0; i < NX; i++) {
                go[k][i] = 0; boolean dead = false; if (j1 >= jf) for (int q = Math.max(j, jf); q <= j1; q++) if (m2[q][i] == N) dead = true;
                int goal = -1; for (int q = 0; q < ramps; q++) if (k >= gk[q] && k <= gk[q] + 1 && i >= ga[q] && i <= gb[q]) goal = q;
                if (goal >= 0) { float c = Math.min(i - ga[goal], gb[goal] - i) * DX + 0.04f; vk[i] = 25 * edgeCost(c) + RAMP_PRICE; continue; }
                if (dead) { vk[i] = DEAD + left; continue; }
                float c = 0; if (j1 >= jf) { float m = Math.min(cl[i], cr[i]); c = (m2[j][i] == U ? 0.8f : 0) + (m <= 0 ? 2.6f + BADW * sq(1 - (Math.min(bd[j][i], bd[j1][i]) - 0.5f) / (dz + 0.5f)) : edgeCost(m)) + 1.3f * sq(1 - f[i] / CALM); }
                float best = Float.MAX_VALUE; int bi = 0; int e0 = Math.max(-S, -i), e1 = Math.min(S, NX - 1 - i);
                for (int e = e0; e <= e1; e++) { float v = vn[i + e] + mv[e < 0 ? -e : e]; if (v < best) { best = v; bi = e; } }
                vk[i] = c * kc + best; go[k][i] = (byte) bi;
            }
        }
        int i = colOf(Xs);
        if (V[0][i] >= DEAD) { int bi = i; float bv = V[0][i]; for (int e = -10; e <= 10; e++) { int ii = i + e; if (ii >= 0 && ii < NX && V[0][ii] + 3f * Math.abs(e) < bv) { bv = V[0][ii] + 3f * Math.abs(e); bi = ii; } } i = bi; }
        planCost = V[0][i]; pathX0 = colX(i); pathN = 0; endRamp = -1; pathJ = js; float at = (Zt - Zs) / (sub * DZ), Xo = Float.NaN; int k = 0, pi = i;
        for (; k < NS; k++) {
            path[pathN++] = colX(i); if (k >= at && Float.isNaN(Xo)) Xo = k == 0 ? colX(i) : colX(pi) + (colX(i) - colX(pi)) * (at - (k - 1));
            boolean end = false; for (int q = 0; q < ramps; q++) if (k >= gk[q] && k <= gk[q] + 1 && i >= ga[q] && i <= gb[q]) { end = true; endRamp = q; }
            if (end || js + k * sub >= jf && V[k][i] >= DEAD && go[k][i] == 0 && m2[js + k * sub][i] == N) break; pi = i; i = Math.max(0, Math.min(NX - 1, i + go[k][i]));
        }
        if (Float.isNaN(Xo)) Xo = colX(i);
        freeAhead = k * sub * DZ;
        return Xo;
    }

    // ------------------------------------------------------------------ steering
    static final int NONE = 0, PRESS = 1, MOVE = 2, RELEASE = 3;
    float fingerX = -1; boolean down; double downT, lastCmdT;
    float gain;                                                                    // car movement (H) per px of finger
    float lag = 0.075f, tau = 0.04f;                                               // finger → picture delay, and the car's own smoothing
    static final int CN = 256; private final double[] cT = new double[CN]; private final float[] cF = new float[CN]; private int cn;   // finger history
    private static final float[] LS = {0.02f, 0.03f, 0.04f, 0.05f, 0.06f, 0.07f, 0.08f, 0.09f, 0.10f, 0.11f, 0.12f, 0.135f, 0.15f, 0.17f, 0.19f, 0.21f}, TS = {0.012f, 0.025f, 0.04f, 0.055f, 0.075f, 0.10f};
    private final float[] fe = new float[LS.length * TS.length]; private final double[] sWW = new double[fe.length], sWF = new double[fe.length], sFF = new double[fe.length];
    private static final int MN = 64; private final double[] mT = new double[MN]; private final float[] mW = new float[MN]; private final float[][] mF = new float[MN][LS.length * TS.length]; private int mn; private double feT = -1;
    int probe; double probeT; float probeBase, probeW; int bestLag = 32; boolean gainKnown; int noAnswer; float target = Float.NaN, settle, ahead, W0;

    private void addCmd(double t, float f) { cT[cn % CN] = t; cF[cn % CN] = f; cn++; }
    private float fingerAt(double t) { float v = cn > 0 ? cF[Math.max(0, cn - CN) % CN] : 0; for (int q = cn - 1; q >= Math.max(0, cn - CN); q--) if (cT[q % CN] <= t) return cF[q % CN]; else v = cF[q % CN]; return v; }

    /** Learn how the car answers the finger: which delay fits, and how far it moves per pixel. */
    private void learnSteering(double t, float W) {
        double dt = feT > 0 ? Math.min(0.1, t - feT) : 0; int n = fe.length;
        for (int q = 0; q < n; q++) { float f = fingerAt(t - LS[q / TS.length]); if (feT < 0) fe[q] = f; else fe[q] += (f - fe[q]) * (1 - Math.exp(-dt / TS[q % TS.length])); }
        feT = t;
        int id = mn % MN; mT[id] = t; mW[id] = W; System.arraycopy(fe, 0, mF[id], 0, n); mn++;
        int o = -1; for (int q = 2; q < Math.min(mn, MN); q++) { int k = Math.floorMod(mn - 1 - q, MN); if (t - mT[k] > 0.3) break; o = k; if (t - mT[k] >= 0.11) break; }
        if (o < 0 || t - mT[o] < 0.05 || mT[o] < downT + 0.02) return;
        double keep = Math.exp(-dt / 5);
        for (int q = 0; q < n; q++) { double dW = W - mW[o], dF = fe[q] - mF[o][q]; sWW[q] = sWW[q] * keep + dW * dW; sWF[q] = sWF[q] * keep + dW * dF; sFF[q] = sFF[q] * keep + dF * dF; }
        double best = 1e9; int bi = -1;
        for (int q = 0; q < n; q++) if (sFF[q] > 1e-9) { double e = sWW[q] - sWF[q] * sWF[q] / sFF[q]; if (e < best) { best = e; bi = q; } }
        if (bi < 0) return;
        float unit = w / 540f; double need = 900 * unit * unit;
        if (sFF[bi] > need && sWF[bi] > 0 && best < 0.35 * sWW[bi]) {
            float g = (float) (sWF[bi] / sFF[bi]), g0 = 0.0037f / unit;
            if (g > g0 / 8 && g < g0 * 8) { if (!gainKnown) log(String.format(Locale.US, "%.2f steering learned: %.2f road widths per screen width, delay %.0f ms, smoothing %.0f ms", t, g * w / 1.75f, LS[bi / TS.length] * 1000, TS[bi % TS.length] * 1000)); gain += (gainKnown ? 0.15f : 1f) * (g - gain);
                if (!gainKnown) { float end = W + gain * (fingerX - fe[bi]); relative = Math.abs(end - W0 - gain * (fingerX - pressX)) <= Math.abs(end - gain * (fingerX - 0.5f * w)); if (!relative) log("the car follows the finger's place, not the drag"); }
                gainKnown = true; }
            bestLag = bi; lag += 0.1f * (LS[bi / TS.length] - lag); tau += 0.1f * (TS[bi % TS.length] - tau);
        }
    }

    double airStart = -1, landT = -99; private final float[] lows = new float[5]; private int ln; int jumps; double startT = -1; String obit = "";
    float W;                                                                       // car's place on the road (H from the middle line of the start)
    // the ramp we're heading for (world position), kept through the frames where the car hides it
    private float trA, trB; private double trBase = -1, trSeen = -1; private int trN; double commitT = -1, lipT;
    private float medLow() { int n = Math.min(ln, lows.length); if (n == 0) return 1; float[] q = Arrays.copyOf(lows, n); Arrays.sort(q); return q[n / 2]; }

    /** One frame: returns what the finger should do; fingerX says where. */
    int onFrame(double t) {
        boolean ok = perceive(t);
        if (!ok) {
            if (!down) return !seen && waitingToStart(t) ? press(t) : NONE;
            if (startT < 0) {                                                         // finger is down on the start page
                if (t - downT > 1.8) { dimT = -1; return release(t); }
                if (t - downT > 0.25 && dim()) return moveTo(t, pressX + 0.05f * w * (float) Math.sin((t - downT - 0.25) * 9));
                return NONE;
            }
            if (t - lastSeenT > 0.5) { obit = phase == AIR ? "missed the landing" : "fell off the road"; log(String.format(Locale.US, "%.2f CAR GONE after %.1f s: %s", t, t - startT, obit)); return release(t); }
            return NONE;
        }
        W = 2 * Xc;
        if (startT < 0) { startT = t; log(String.format(Locale.US, "%.2f START horizon %.0f wheels %.0f car %.0f road %06x", t, yh, carBottom, carX, roadRef)); }
        float low = noteLow();
        if (!down) { updatePhase(t, low); return regrip ? pressAt(t, regripX) : press(t); }
        learnSteering(t, W);
        settle = W + gain * (fingerX - fe[bestLag]);                              // where the car ends up from what the finger already did
        updatePhase(t, low);
        // first second: two small moves on the safe opening stretch, to learn how the car answers
        if (!gainKnown && probe < 90) return probe(t);
        // where the car will be when a move made now starts to show, with everything already on its way
        float fp = fe[bestLag]; { double from = t - lag; float st = 0.004f; for (float q = 0; q < lag; q += st) fp += (fingerAt(from + q) - fp) * (1 - Math.exp(-st / Math.max(0.008f, tau))); }
        float soon = W + gain * (fp - fe[bestLag]), cam = Xc, want, step = 0.028f, pull = 1f / (float) (1 - Math.exp(-step / Math.max(0.008f, tau)));
        ahead = soon;
        if (phase == RAMP) want = hold();
        else if (phase == AIR && toUpper) want = Math.max(Math.min(plL + 0.18f, (plL + plR) / 2), Math.min(Math.max(plR - 0.18f, (plL + plR) / 2), settle));
        else if (phase == AIR) {
            float left = (float) Math.max(0, landT - t); float X = plan(Zc + speed * lag, soon - cam, Zc + speed * (lag + Math.max(step, left * 0.5f)), 1.12f + speed * left);
            want = planCost < DEAD || freeAhead > speed * left + 1.2f ? cam + X : settle; want = Math.max(settle - 0.4f, Math.min(settle + 0.4f, want));
        } else {
            float X = plan(Zc + speed * lag, soon - cam, Zc + speed * (lag + step), 0), go = X - pathX0;
            want = Math.abs(go) < 0.004f ? cam + pathX0 + (soon - cam - pathX0) * 0.5f : soon + pull * go; if (planCost >= DEAD) want = Math.max(soon - 0.35f, Math.min(soon + 0.35f, want));
            want = Math.max(soon - 0.45f, Math.min(soon + 0.45f, want));
            if (endRamp >= 0 && rZ[endRamp] < 5) {                                    // the plan ends on a ramp: from its foot on, just hold still
                trA = rA[endRamp] + cam; trB = rB[endRamp] + cam; trBase = t + (rZ[endRamp] - Zc) / speed; trSeen = t; trN++;
                if (trN >= 2 && trBase - t < lag + tau * 0.6f && soon > trA - 0.06f && soon < trB + 0.06f) {
                    phase = RAMP; commitT = t; lipT = trBase + 0.85 / speed; want = hold();
                    log(String.format(Locale.US, "%.2f ON RAMP at %.2f (ramp %.2f..%.2f) speed %.1f", t, settle, trA, trB, speed));
                }
            }
        }
        target = want;
        if (phase == GROUND && relative && t - downT > 0.5 && planCost < DEAD && needRoom(want)) { regrip = true; regripX = 0.5f * w - Math.max(-0.28f * w, Math.min(0.28f * w, (0 - W) / gain * 0.8f)); return release(t); }
        return steer(t, want);
    }

    /** The finger is so near the screen's edge that part of the road is out of reach: lift it while nothing needs steering. */
    private boolean needRoom(float want) {
        float right = (0.96f * w - fingerX) * gain, left = (fingerX - 0.04f * w) * gain;
        if (right > Math.min(0.55f, 0.80f - W) && left > Math.min(0.55f, 0.80f + W)) return false;
        if (Math.abs(fingerX - 0.5f * w) < 0.20f * w || Math.abs(settle - W) > 0.03f || Math.abs(want - W) > 0.04f || trN > 0 && trBase - now < 0.35) return false;
        float dt = pathSub * DZ / Math.max(1.5f, speed); int n = Math.min(pathN, Math.round(0.30f / dt)); float x0 = want - Xc;
        for (int k = 0; k < n; k++) if (Math.abs(path[k] - x0) > 0.05f) return false;
        return n > 3;
    }

    private float hold() { float mid = (trA + trB) / 2, half = Math.max(0, (trB - trA) / 2 - 0.13f); return Math.max(mid - half, Math.min(mid + half, settle)); }
    void updatePhase(double t, float low) {
        float ml = medLow();
        if (phase == GROUND) {
            if (t - trSeen > 0.12) trN = 0;
            if (onUpper && Math.abs(ml - khGround) > 0.06f && Math.abs(low - khGround) > 0.06f) { onUpper = false; phase = AIR; airStart = t - 0.45; landT = t + 0.42; khGround = 1; plN = 0; log(String.format(Locale.US, "%.2f off the end of the upper road", t)); }
            else if (ml < 0.60f && khGround > 0.9f) { phase = AIR; airStart = t - 0.05; landT = airStart + 1.0; jumps++; log(String.format(Locale.US, "%.2f IN THE AIR (%.2f)", t, ml)); }
        } else if (phase == RAMP) {
            if (t >= lipT && low < 0.80f || ml < 0.62f) { phase = AIR; airStart = Math.min(t, lipT); landT = airStart + 1.03; jumps++;
                toUpper = !onUpper && plN >= 3 && t - plT < 4 && plZ - odo > -2 && plZ - odo < speed * 1.1f + 1.5f && settle > plL - 0.06f && settle < plR + 0.06f; onUpper = false; if (toUpper) landT = airStart + 0.78;
                log(String.format(Locale.US, "%.2f JUMP %d at %.2f%s", t, jumps, settle, toUpper ? " to the upper road" : "")); }
            else if (t > lipT + 0.20) { phase = GROUND; trN = 0; log(String.format(Locale.US, "%.2f no jump (%.2f)", t, ml)); }
        } else {
            boolean flat = ln > 6 && Math.abs(low - ml) < 0.012f && spread() < 0.02f;
            if (toUpper) {
                if (t - airStart > 0.70 && (flat && ml > 0.35f || ml > 0.96f && ml < 1.05f)) { phase = GROUND; landT = t; onUpper = true; toUpper = false; trN = 0; hn = 0; trs.clear(); Arrays.fill(memRow, -1); khGround = ml > 0.95f ? 1 : ml; log(String.format(Locale.US, "%.2f ON THE UPPER ROAD (%.2f)", t, ml)); }
                else if (t - airStart > 1.25) { toUpper = false; landT = t + 0.05; }
                return;
            }
            if (t - airStart > 0.45 && ml > 0.95f || t - airStart > 0.6 && flat && ml > 0.35f && ml < 0.8f || t - airStart > 1.6) { phase = GROUND; landT = t; trN = 0; hn = 0; khGround = ml > 0.8f ? 1 : ml; if (khGround < 0.9f) { onUpper = true; if (plN < 3) { plL = -0.875f; plR = 0.875f; } } log(String.format(Locale.US, "%.2f LANDED after %.2f s%s", t, t - airStart, ml > 0.95f ? "" : String.format(Locale.US, " on a higher road (%.2f)", ml))); }
        }
    }
    float noteLow() { float low = (carBottom - yh) / K * Zc; lows[ln++ % lows.length] = low; return low; }
    private float spread() { float a = 9, b = -9; for (float v : lows) { a = Math.min(a, v); b = Math.max(b, v); } return b - a; }

    private int probe(double t) {
        float u = w / 540f;
        if (probe == 0) { if (seenRun < 4 || t - downT < 0.05) return NONE; probeBase = fingerX; probeW = W; probe = 1; probeT = t; }
        double e = t - probeT;
        // a smooth push to one side and back
        float amp = 45 * u * (1 + noAnswer), f;
        if (e < 0.10) f = (float) (e / 0.10); else if (e < 0.34) f = 1; else if (e < 0.44) f = (float) (1 - (e - 0.34) / 0.10); else f = 0;
        if (e > 0.60) {
            noAnswer++; probe = 0; log(String.format(Locale.US, "%.2f no clear answer to the test drag (%d): moved %.3f", t, noAnswer, W - probeW));
            if (noAnswer >= 4) { probe = 99; gainKnown = false; }
            return noAnswer % 2 == 1 ? release(t) : NONE;                           // maybe the touch wasn't taken: lift and press again
        }
        return moveTo(t, probeBase + amp * f);
    }

    private int steer(double t, float want) {
        float d = (want - settle) / gain;
        if (Math.abs(want - settle) < 0.008f) { outN = 0; return NONE; }
        // out of screen: lift the finger and put it down on the other side (only if the game counts the drag, not the place)
        float x = fingerX + d; boolean out = x < 0.035f * w && fingerX < 0.06f * w || x > 0.965f * w && fingerX > 0.94f * w;
        outN = out ? outN + 1 : 0;
        if (out && outN > 1 && relative && t - downT > 0.35 && Math.abs(d * gain) > 0.05f) { regrip = true; regripX = d > 0 ? 0.22f * w : 0.78f * w; outN = 0; return release(t); }
        float max = 0.30f * w; d = Math.max(-max, Math.min(max, d));
        return moveTo(t, fingerX + d);
    }
    private int moveTo(double t, float x) {
        x = Math.max(0.04f * w, Math.min(0.96f * w, x));
        if (Math.abs(x - fingerX) < 0.4f || t - lastCmdT < 0.0095) return NONE;
        fingerX = x; addCmd(t, x); lastCmdT = t; return MOVE;
    }
    boolean regrip, relative = true; float regripX, pressX; private int outN;
    private int press(double t) { return pressAt(t, noAnswer > 0 ? 0.5f * w : 0.44f * w); }   // a little off the middle: shows whether the car follows the drag or the place
    private int pressAt(double t, float x) { regrip = false; down = true; downT = t; fingerX = pressX = x; cn = 0; addCmd(t - 1, fingerX); feT = -1; mn = 0; if (gain == 0) gain = 0.0037f * 540f / w; probe = Math.min(probe, 0); W0 = W; return PRESS; }
    private int release(double t) { down = false; feT = -1; mn = 0; return RELEASE; }

    // the dimmed "Steer the car over the ramps" page: the opening road and car, dark
    private double dimT = -1;
    private boolean dim() {
        int ok = 0; for (float fx = 0.12f; fx < 0.95f; fx += 0.19f) { int c = px((int) (fx * w), (int) (0.93f * h)); if (Math.abs(r(c) - 67) < 14 && Math.abs(g(c) - 57) < 14 && Math.abs(b(c) - 25) < 12) ok++; }
        return ok >= 4;
    }
    boolean startPage;
    private boolean waitingToStart(double t) {
        startPage = dim();
        if (startPage) { if (dimT < 0) dimT = t; if (t - dimT > 0.45) { dimT = t + 1.0; return true; } } else dimT = -1;
        return false;
    }
    /** The phone dropped our touch: put the finger down again. */
    void touchLost(double t) { if (!down) return; down = false; feT = -1; mn = 0; regrip = true; regripX = Math.max(0.25f * w, Math.min(0.75f * w, fingerX)); log(String.format(Locale.US, "%.2f touch lost", t)); }

    float gainKnownBefore;                                                         // steering learned in an earlier run: first guess for the next one
    void reset() {
        if (gainKnown) gainKnownBefore = gain;
        seen = false; seenRun = lostRun = 0; phase = GROUND; speed = 3.0f; kGround = 0; roadRef = 0; hn = hp = 0; down = false; fingerX = -1; W = 0; probe = 0; noAnswer = 0; gainKnown = false; startT = -1; prevT = -1; lastSeenT = -1; jumps = 0; Zc = 1; wideRef = 0.283f; khAir = 1; landT = -99; toUpper = onUpper = false; trs.clear(); oddN = 0; plN = 0; plT = -99; sideLT = sideRT = -99; odo = 0; Arrays.fill(memRow, -1); trN = 0; ln = 0; khGround = 1; regrip = false; airStart = -1; dimT = -1; feT = -1; mn = cn = 0; vSeen = 0; yh = 0; obit = "";
        Arrays.fill(sWW, 0); Arrays.fill(sWF, 0); Arrays.fill(sFF, 0); lag = 0.075f; tau = 0.04f; bestLag = 32; lastCmdT = -9;
        if (gainKnownBefore > 0) gain = gainKnownBefore; else gain = 0;
    }
}
