package com.zohxair.autotapper;

/**
 * The tail of nuts behind the red magnet: points that keep their distance from each other, fall slowly and are slowed down by the air.
 * Fitted to a filmed round (pictures 540 wide): distance 19.5, gravity about 410 a second², air 1.35 a second, floor at 1154.7. New nuts join at the front.
 */
final class MagnetRope {
    static final int MAX = 700; static final double DT = 1 / 120.0; static double GRAV = 410, DRAG = 1.35, LEN = 19.5, AX = 2.5, AY = -0.8, FLOOR = 1154.7; static int ROUNDS = 2;
    final float[] x = new float[MAX + 1], y = new float[MAX + 1], u = new float[MAX + 1], w = new float[MAX + 1]; int n = 0;      // 0 is the magnet itself; u, w: where it was one step before
    private static float KEEP = (float) Math.exp(-DRAG * DT), FALL = (float) (GRAV * DT * DT); static void set(double g, double d, int k, double l) { GRAV = g; DRAG = d; ROUNDS = k; LEN = l; KEEP = (float) Math.exp(-d * DT); FALL = (float) (g * DT * DT); }

    void head(double hx, double hy) { x[0] = (float) (hx + AX); y[0] = (float) (hy + AY); }
    void copy(MagnetRope o) { n = o.n; int k = n + 1; System.arraycopy(o.x, 0, x, 0, k); System.arraycopy(o.y, 0, y, 0, k); System.arraycopy(o.u, 0, u, 0, k); System.arraycopy(o.w, 0, w, 0, k); }
    /** One more nut, right behind the magnet. */
    void add() { if (n >= MAX) return; n++; for (int i = n; i > 1; i--) { x[i] = x[i - 1]; y[i] = y[i - 1]; u[i] = u[i - 1]; w[i] = w[i - 1]; } x[1] = u[1] = x[0]; y[1] = w[1] = y[0]; }
    /** One step of 1/120 s with the magnet moving to (hx, hy). */
    void step(double hx, double hy) { step(hx, hy, KEEP, FALL, ROUNDS); }
    void step(double hx, double hy, final float KEEP, final float FALL, final int ROUNDS) {
        final float L = (float) LEN; head(hx, hy);
        for (int i = 1; i <= n; i++) { float vx = (x[i] - u[i]) * KEEP, vy = (y[i] - w[i]) * KEEP; u[i] = x[i]; w[i] = y[i]; x[i] += vx; y[i] += vy + FALL; }
        for (int k = 0; k < ROUNDS; k++) {
            float ax = x[0], ay = y[0];
            for (int i = 1; i <= n; i++) {
                float bx = x[i], by = y[i], dx = bx - ax, dy = by - ay, d2 = dx * dx + dy * dy; if (d2 < 1e-6f) { ax = bx; ay = by; continue; } float f = 1 - L / (float) Math.sqrt(d2);
                if (i > 1) { f *= 0.5f; x[i - 1] = ax + dx * f; y[i - 1] = ay + dy * f; } ax = bx - dx * f; ay = by - dy * f; x[i] = ax; y[i] = ay;
            }
        }
        for (int i = 1; i <= n; i++) { if (y[i] > FLOOR) y[i] = (float) FLOOR; if (x[i] < 1) x[i] = 1; else if (x[i] > 538) x[i] = 538; }
    }
}
