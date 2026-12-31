package com.zohxair.autotapper;

/**
 * Looks ahead for the magnet game: tries out in which order the next nuts can be fetched, moves the whole tail along in every trial and takes the way that
 * collects quickly and keeps every nut of the tail away from the blue magnets.
 */
final class MagnetPlan {
    static final int NUTS = 24, STEPS = 400; static double PICK = 34, SAFE = 41, HIT = 34, HEAD = 66;
    double speed = 1500, rate = 9; double[] speeds = {1700, 1000, 600}, slow = {350, 180}; private static final double[] GENTLE = {700, 400}; boolean calm = false; int beam = 3, kids = 3, depth = 3; double horizon = 0.75;
    double left = 51, right = 479, top = 440, bottom = 1083;
    final double[] mx = new double[8], my = new double[8]; int mags = 0; final double[] nx = new double[NUTS], ny = new double[NUTS]; int nuts = 0;

    static final class Node { final MagnetRope rope = new MagnetRope(); final float[] px = new float[STEPS + 1], py = new float[STEPS + 1]; double hx, hy, vx, vy; int k, kf, got, mask, deep; double pen, score, v; final float[] risk = new float[8]; void copy(Node o) { rope.copy(o.rope); System.arraycopy(o.px, 0, px, 0, o.k); System.arraycopy(o.py, 0, py, 0, o.k); hx = o.hx; hy = o.hy; vx = o.vx; vy = o.vy; k = o.k; got = o.got; mask = o.mask; kf = o.kf; v = o.v; deep = o.deep; pen = o.pen; System.arraycopy(o.risk, 0, risk, 0, 8); score = o.score; } }
    private Node[] pool = new Node[0]; private int used; private Node take() { if (used == pool.length) { Node[] p = new Node[pool.length + 32]; System.arraycopy(pool, 0, p, 0, pool.length); for (int i = pool.length; i < p.length; i++) p[i] = new Node(); pool = p; } return pool[used++]; }
    final double[] to = new double[2]; long trials = 0;

    /**
     * One step of the magnet towards (tx, ty). It never goes behind a blue one (between it and the side wall it is nearer to), always round the inner side:
     * otherwise the tail would be wound round it and be pulled onto it later.
     */
    void move(double hx, double hy, double tx, double ty, double m, double[] out) {
        double bestY = 1e9; int by = -1; for (int i = 0; i < mags; i++) { double a = hy - my[i], b = ty - my[i]; if (a * b >= 0) continue; double xc = hx + (tx - hx) * a / (a - b), in = mx[i] < home ? 1 : -1; if ((xc - mx[i]) * in < HEAD * 0.98 && Math.abs(a) < bestY) { bestY = Math.abs(a); by = i; } }
        if (by >= 0) { double in = mx[by] < home ? 1 : -1; tx = mx[by] + in * (HEAD + 1); ty = my[by] + (ty > my[by] ? 3 : -3); }
        double dx = tx - hx, dy = ty - hy, d = Math.sqrt(dx * dx + dy * dy); if (d < 1e-6) { out[0] = hx; out[1] = hy; return; } if (m > d) m = d; double ux = dx / d, uy = dy / d, x = hx + ux * m, y = hy + uy * m;
        for (int i = 0; i < mags; i++) { double ex = x - mx[i], ey = y - my[i], e = Math.sqrt(ex * ex + ey * ey); if (e >= HEAD || e < 1e-6) continue; x = mx[i] + ex / e * HEAD; y = my[i] + ey / e * HEAD; double qx = -ey / e, qy = ex / e; if (qx * ux + qy * uy < 0) { qx = -qx; qy = -qy; } double went = Math.hypot(x - hx, y - hy); if (went < m) { x += qx * (m - went); y += qy * (m - went); } }
        out[0] = x; out[1] = y; clamp(out);
    }
    private void clamp(double[] o) { if (o[0] < left) o[0] = left; else if (o[0] > right) o[0] = right; if (o[1] < top) o[1] = top; else if (o[1] > bottom) o[1] = bottom; }

    /**
     * What the blue magnets are expected to take, as things stand in this step: for each one the worst moment so far counts. The further ahead, the less exactly
     * the tail can be foretold (so more room is needed), but also the more time is left to do something about it.
     */
    static double SIG0 = 5, SIG1 = 11, SIGM = 16, KEEP = 0.4; private final float[] sig = new float[STEPS + 2], weight = new float[STEPS + 2];
    double care = 1;      // how much a nut that may be lost weighs against one that is won
    void tables() { for (int k = 0; k <= STEPS + 1; k++) { double t = k * MagnetRope.DT; sig[k] = (float) Math.min(SIGM, SIG0 + SIG1 * t); weight[k] = (float) Math.max(KEEP * 0.6, 1 - (1 - KEEP) * Math.max(0, t - 0.2) / 1.2); } }
    private void danger(Node q) {
        if (q.k > until) return;
        MagnetRope r = q.rope; int n = r.n; float sg = sig[q.k], wt = weight[q.k], S = (float) HIT + 1.5f * sg, S2 = S * S; double sum = 0;
        for (int m = 0; m < mags; m++) { float cx = (float) mx[m], cy = (float) my[m], worst = q.risk[m]; for (int i = 1; i <= n; i++) { int lose = n - i + 1; if ((lose + 2) * wt <= worst) break; float dx = r.x[i] - cx; if (dx > S || dx < -S) continue; float dy = r.y[i] - cy; if (dy > S || dy < -S) continue; float d2 = dx * dx + dy * dy; if (d2 >= S2) continue; float z = ((float) Math.sqrt(d2) - (float) HIT) / sg, p = z <= -1.5f ? 1 : 0.5f - z / 3, c = (lose + 2) * wt * p * p * (3 - 2 * p); if (c > worst) worst = c; if (p >= 0.98f) break; } q.risk[m] = worst; sum += worst; }
        q.pen = sum * care;
    }
    private boolean fetch(Node a, int j, int maxSteps) {
        double m = a.v * MagnetRope.DT; int k0 = a.k; boolean ok = false;
        for (int s = 0; s < maxSteps && a.k < STEPS && a.k <= until; s++) {
            move(a.hx, a.hy, nx[j], ny[j], m, to); a.hx = to[0]; a.hy = to[1]; a.rope.step(a.hx, a.hy); a.px[a.k] = (float) a.hx; a.py[a.k] = (float) a.hy; a.k++; danger(a);
            pick(a); if ((a.mask >> j & 1) != 0) ok = true;
            if (ok) break;
        }
        trials++; a.kf = a.k; return ok && a.k > k0;
    }
    private void pick(Node a) { if (a.k > until) return; for (int i = 0; i < nuts; i++) if ((a.mask >> i & 1) == 0) { double dx = nx[i] - a.hx, dy = ny[i] - a.hy - 3; if (dx * dx + dy * dy < PICK * PICK) { a.mask |= 1 << i; a.got++; a.rope.add(); } } }
    /** The rest of the last plan, tried again from how things are now. */
    private Node old; private final Node last = new Node(); private int lastAt = -1;
    void follow(int at) { lastAt = at; } void reset() { last.k = 0; lastAt = -1; } int until = 100000;      // steps left in the round: what comes later doesn't count
    private Node again(Node s) {
        if (lastAt < 0 || lastAt >= last.k) return null; Node b = take(); b.copy(s); b.v = last.v; for (int i = lastAt; i < last.k && b.k < STEPS; i++) { b.hx = last.px[i]; b.hy = last.py[i]; b.rope.step(b.hx, b.hy); b.px[b.k] = (float) b.hx; b.py[b.k] = (float) b.hy; b.k++; danger(b); pick(b); } b.kf = Math.max(0, last.kf - lastAt);
        // hang still for as long as with every other plan
        int calm = (int) (settle / MagnetRope.DT); for (int i = 0; i < lastAt && i < calm && b.k < STEPS; i++) { b.rope.step(b.hx, b.hy); b.px[b.k] = (float) b.hx; b.py[b.k] = (float) b.hy; b.k++; danger(b); }
        double time = b.kf * MagnetRope.DT + (b.kf > 0 ? backWeight * Math.abs(b.px[b.kf - 1] - home) / b.v : 0); b.score = b.kf > 0 && b.got > 0 ? worth(b.got - b.pen, time) : worth(0.02 - b.pen, 0.1); return b;
    }
    double home = 265, backWeight = 0.35, settle = 1.6; int checks = 16; boolean safe; private Node back = new Node();
    /** The place that has the most room on both sides for a tail that hangs straight down. */
    void findHome() { double best = -1; for (double x = 90; x <= 450; x += 2) { double c = Math.min(x - 40, 500 - x); for (int m = 0; m < mags; m++) c = Math.min(c, Math.abs(x - mx[m])); if (c > best) { best = c; home = x; } } }
    /** Nuts per second; with more to lose than to win simply the loss. */
    private double worth(double nuts, double time) { return nuts > 0 ? nuts / (time + 0.12) : nuts * 10; }
    /** Goes on from this node back to the middle (to height ty) and waits a moment: does the tail stay clear? Returns what it costs in all; the way is added to the node. */
    private double goBack(Node a, Node b, double ty, double limit) {
        b.copy(a); double m = Math.min(a.v, 1000) * MagnetRope.DT, tx = home; int extra = (int) (settle / MagnetRope.DT), k = 0; ty = Math.max(top, Math.min(bottom, ty));
        while (extra > 0 && b.k < STEPS && b.k <= until + 2) { move(b.hx, b.hy, tx, ty, m, to); b.hx = to[0]; b.hy = to[1]; b.rope.step(b.hx, b.hy); b.px[b.k] = (float) b.hx; b.py[b.k] = (float) b.hy; b.k++; k++; pick(b); if (Math.abs(b.hx - tx) + Math.abs(b.hy - ty) < 3 || k > 90) extra--; danger(b); if (b.pen > limit) return b.pen; }
        b.pen += over(b); return b.pen;
    }
    static double OVER = 0;
    /** Nuts that hang right above a blue magnet in the end will sink onto it. */
    private double over(Node q) {
        MagnetRope r = q.rope; double sum = 0; for (int m = 0; m < mags; m++) { if (q.risk[m] > 1) continue; for (int i = 1; i <= r.n; i++) { double dx = Math.abs(r.x[i] - mx[m]), dy = my[m] - r.y[i]; if (dx > 44 || dy < 0 || dy > 420) continue; double vy = (r.y[i] - r.w[i]) / MagnetRope.DT, vx = (r.x[i] - r.u[i]) / MagnetRope.DT; if (vy < -60 || Math.abs(vx) > 220) continue; double sink = dy / Math.max(120, vy + 60); double mv = Math.abs(r.x[i] + vx * sink * 0.5 - mx[m]); if (mv > 44) continue; sum += OVER * (r.n - i + 3) / (1 + sink); break; } }
        return sum;
    }
    private final double[] ways = {0, 170, -170, 1000, -1000}; int variants = 5;
    /** The best way from here: which nuts in which order and how fast. */
    Node plan(MagnetRope rope, double hx, double hy) {
        if (sig[0] == 0) tables(); used = 0; Node s = take(); s.rope.copy(rope); s.hx = hx; s.hy = hy; s.k = s.got = s.mask = 0; java.util.Arrays.fill(s.risk, 0); s.pen = s.score = 0; java.util.ArrayList<Node> all = new java.util.ArrayList<>();
        for (double v : calm ? GENTLE : speeds) search(s, v, all);
        Node best = again(s); if (best != null && best.score > -1e8) best = choose(s, all, best); else best = choose(s, all, null);
        if (best.score < 0.8) {       // nothing worth it so far: every single nut, and very slowly
            java.util.ArrayList<Node> one = new java.util.ArrayList<>(); for (Node a : all) if (a.deep == 1) one.add(a); int c0 = checks; checks = 3 * c0; best = choose(s, one, best); if (best.score < 0.8) { all.clear(); int d0 = depth; depth = 1; for (double v : slow) search(s, v, all); depth = d0; best = choose(s, all, best); } checks = c0;
            if (best.score < 0.5) { double p0 = near(s.hx, s.hy); for (double v : new double[]{160, 300, 600}) for (double y : new double[]{470, 600, 740, 880, 1040}) { if (Math.abs(y - s.hy) + Math.abs(home - s.hx) < 25) continue; s.v = v; double p = goBack(s, back, y, 0.6); if (p > 0.5) continue; double sc = 0.25 * (near(home, y) - p0) - p; if (sc > best.score && sc > 0.01) { best.copy(back); best.score = Math.min(0.45, sc); best.kf = 0; } } }
        }
        if (best.score < -5) best = rescue(s, best); safe = best.score > 0; last.copy(best); lastAt = 0; return best;
    }
    /** A good part of the tail is about to be lost: which way of pulling it aside, anywhere on the field, saves the most? */
    int rescues = 0;
    private Node rescue(Node s, Node best) {
        rescues++; double low = best.pen;
        for (double v : new double[]{1700, 700}) for (int iy = 0; iy < 6; iy++) for (int ix = 0; ix < 6; ix++) {
            double x = 65 + 80 * ix, y = 450 + 125 * iy; if (Math.hypot(x - s.hx, y - s.hy) < 40) continue; Node b = back; b.copy(s); b.v = v; double m = v * MagnetRope.DT; int k = 0; boolean out = false;
            while (k < 70 && b.k < STEPS) { move(b.hx, b.hy, x, y, m, to); b.hx = to[0]; b.hy = to[1]; b.rope.step(b.hx, b.hy); b.px[b.k] = (float) b.hx; b.py[b.k] = (float) b.hy; b.k++; k++; pick(b); danger(b); if (b.pen >= low) { out = true; break; } if (Math.abs(b.hx - x) + Math.abs(b.hy - y) < 6) break; }
            if (out) continue; b.kf = b.k; Node c = aside; double p = goBack(b, c, b.hy, low); if (p < low - 0.5) { low = p; best.copy(c); best.score = worth(c.got - p, c.kf * MagnetRope.DT + 0.1); } if (low < 1) return best;
        }
        return best;
    }
    private final Node aside = new Node();
    /** How good a place is to go on from: many nuts close by. */
    private double near(double x, double y) { double p = 0; for (int i = 0; i < nuts; i++) p += Math.exp(-Math.hypot(nx[i] - x, ny[i] - y) / 140); return p; }
    private void search(Node s, double v, java.util.ArrayList<Node> all) {
        int max = (int) (horizon * Math.sqrt(1500 / v) / MagnetRope.DT); s.v = v; Node[] cur = {s}; int nc = 1;
        for (int d = 0; d < depth; d++) {
            int kd = d == 0 ? first : kids; Node[] next = new Node[nc * kd]; int nn = 0;
            for (int c = 0; c < nc; c++) {
                Node a = cur[c]; if (a.k >= max) continue; int[] near = new int[kd]; double[] nd = new double[kd]; int k = 0;
                for (int j = 0; j < nuts; j++) if ((a.mask >> j & 1) == 0) { double dd = Math.hypot(nx[j] - a.hx, ny[j] - a.hy); int p = k < kd ? k++ : dd < nd[kd - 1] ? kd - 1 : -1; if (p < 0) continue; while (p > 0 && nd[p - 1] > dd) { nd[p] = nd[p - 1]; near[p] = near[p - 1]; p--; } nd[p] = dd; near[p] = j; }
                for (int q = 0; q < k; q++) { Node b = take(); b.copy(a); if (!fetch(b, near[q], (int) Math.min(330, 135000 / v))) continue; b.score = worth(b.got - b.pen, b.k * MagnetRope.DT + backWeight * Math.abs(b.hx - home) / v); b.deep = d + 1; next[nn++] = b; all.add(b); }
            }
            if (nn == 0) break;
            java.util.Arrays.sort(next, 0, nn, (p, q) -> Double.compare(q.score, p.score)); int keep = 0; Node[] kept = new Node[beam]; for (int i = 0; i < nn && keep < beam; i++) { boolean dup = false; for (int j = 0; j < keep; j++) if (kept[j].mask == next[i].mask && Math.abs(kept[j].hx - next[i].hx) + Math.abs(kept[j].hy - next[i].hy) < 20) dup = true; if (!dup) kept[keep++] = next[i]; }
            cur = kept; nc = keep;
        }
    }
    private Node choose(Node s, java.util.ArrayList<Node> all, Node best) {
        all.sort((p, q) -> Double.compare(q.score, p.score)); double bs = best == null ? -1e9 : best.score; int left = checks;
        for (int i = 0; i < all.size() && left > 0; i++) {
            Node a = all.get(i); if (best != null && a.score <= bs) break; double time = a.k * MagnetRope.DT + backWeight * Math.abs(a.hx - home) / a.v;
            for (int w = 0; w < variants && left > 0; w++) { left--; double p = goBack(a, back, a.hy + ways[w], best == null || bs < 0 ? 1e9 : a.got + 1), sc = worth(back.got - p, time); if (sc > bs) { bs = sc; if (best == null) best = take(); best.copy(back); best.score = sc; } if (p < a.pen + 0.3) break; }
        }
        s.v = 500; if (bs < 0.2) for (int w = 0; w < variants; w++) { double p = goBack(s, back, s.hy + ways[w], 1e9), sc = worth(0.02 - p, 0.1); if (best == null || sc > bs) { if (best == null) best = take(); best.copy(back); best.score = sc; best.got = 0; bs = sc; } if (p < 0.02 || bs > 0) break; }
        return best;
    }
    int first = 12;
    void used0() { used = 0; } boolean fetch0(Node a, int j, int m) { return fetch(a, j, m); } double goBack0(Node a, Node b, double y) { return goBack(a, b, y, 1e9); }
}
