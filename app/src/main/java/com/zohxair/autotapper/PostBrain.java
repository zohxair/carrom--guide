package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Head of the bot for "Postmark Pop": envelopes ride past under a stamp that swings slowly from side to side; a tap prints at once whatever is under the
 * stamp in that moment. In the middle of the seal it is "PERFECT" (2 points, within 10 pixels of a picture 540 wide), up to about 35 pixels off 1 point,
 * anywhere else the round is over. Bombs pass.
 *
 * Measured from two filmed rounds: the belt starts at 260 pixels a second and gains 9.75 every second; the stamp swings 83 pixels to both sides in
 * 8 seconds. The game judges what it showed about 25 ms after the tap was sent. That delay is corrected after every print: the seal shows how far off it was.
 */
final class PostBrain {
    static final int LOOK = 0, READY = 1, WAIT = 2, PLAY = 3, OVER = 4; int phase = LOOK; String state = "looking for the stamp…";
    static final double GAIN = 9.75, START = 260, PERFECT = 10, REACH = 34; final PostEyes eyes = new PostEyes(); int w, h; double f = 1, since; final StringBuilder log = new StringBuilder();

    /** One seal or bomb on its way over the belt. */
    private static final class Seal {
        final double[] t = new double[64], x = new double[64]; int n, id; double lastT, lastX, sentT = -1, sendAt, rel; final int[] seen = new int[3]; int since3; boolean learnt, lost; double[] marks = new double[24]; int m; int openAfter; double x0, v, at; boolean good;
        void add(double T, double X) { t[n & 63] = T; x[n & 63] = X; n++; lastT = T; lastX = X; }
    }
    private final java.util.ArrayList<Seal> seals = new java.util.ArrayList<>(); private int ids = 0;
    double belt, beltT; private double sure = 60; double stampX, stampV; private final double[] st = new double[64], sx = new double[64]; private int sn = 0; private boolean stampGood;
    double lat = 0.025; int learnt = 0, points = 0, prints = 0, perfect = 0, bombs = 0, again = 0, restarts = 0; double worst = 0;
    // what the service has to do
    boolean tap, first; double tapAt; double startT = -1; private double dimT = -1, pressT, stillT = -1, goneT = -1, lastMove = -1; private int presses = 0; double nextIn = -1;

    void note(double t, String s) { if (log.length() < 150000) log.append(String.format(Locale.US, "%.3f %s\n", t - since, s)); }
    void reset(double now) { phase = LOOK; state = "looking for the stamp…"; since = now; seals.clear(); belt = START * f; beltT = now; sure = 60; sn = 0; points = prints = perfect = bombs = again = restarts = 0; worst = 0; tap = first = false; dimT = stillT = goneT = lastMove = -1; startT = -1; presses = 0; nextIn = -1; frN = 0; stopped = false; busy = -1; queued = null; moved = 0; f = w / 540.0; belt = START * f; eyes.top = -1; }

    void onFrame(double t, double now) { eyes.w = w; eyes.h = h; f = w / 540.0; boolean k = eyes.look(); see(t, now, k); }

    /** One picture: t when it was shown, now: the time it is. */
    void see(double t, double now, boolean ok) {
        tap = first = false; if (phase == OVER) return;
        if (phase != PLAY) {
            if (ok && eyes.dim) {
                if (phase == WAIT) { if (now - pressT > 1.0) { if (presses >= 4) { note(t, "the first tap doesn't work"); phase = LOOK; presses = 0; } else phase = READY; } return; }
                if (Math.abs(eyes.stampX - (w - 1) / 2.0) > 8 * f) { dimT = -1; return; } if (dimT < 0) dimT = t; phase = READY; state = "start screen…"; if (t - dimT > 0.35) { phase = WAIT; first = true; pressT = now; presses++; dimT = -1; state = "first tap"; note(t, String.format(Locale.US, "start screen, beam in row %d: first tap", eyes.top)); }
                return;
            }
            if (!ok) { dimT = -1; if (phase == READY) phase = LOOK; return; } dimT = -1;
            if (phase != WAIT) { stamp(t); follow(t); boolean rides = false; for (Seal s : seals) if (s.good && s.n >= 8 && s.seen[PostEyes.BOMB] == 0) rides = true; if (!rides) return; }      // joining a round that is already on
            else { seals.clear(); sn = 0; belt = START * f; beltT = t; sure = 60; stamp(t); }
            phase = PLAY; startT = t; state = "watching the belt…"; note(t, String.format(Locale.US, "the round is on; stamp at %.1f, beam in row %d", eyes.stampX, eyes.top));
        }
        if (!ok || eyes.dim) { if (goneT < 0) goneT = t; if (t - goneT > 0.5) { if (prints == 0 && ok) { phase = LOOK; goneT = -1; dimT = -1; presses = 0; return; } phase = OVER; state = "over"; note(t, summary()); } return; } goneT = -1;
        stamp(t); follow(t); plan(t, now); frame(t, now);
    }

    // ---------- the stamp ----------
    private void stamp(double t) {
        st[sn & 63] = t; sx[sn & 63] = eyes.stampX; sn++; int m = 0; double s0 = 0, s1 = 0, s2 = 0, r0 = 0, r1 = 0, mid = (w - 1) / 2.0, c = -0.617 * (eyes.stampX - mid);      // it swings: the pull towards the middle is known
        for (int k = sn - 1; k >= 0 && k > sn - 64; k--) { double d = st[k & 63] - t; if (d < -0.35) break; double z = sx[k & 63] - 0.5 * c * d * d; s0++; s1 += d; s2 += d * d; r0 += z; r1 += z * d; m++; }
        double q = s2 + 1e-4; double det = s0 * q - s1 * s1; stampX = (r0 * q - r1 * s1) / det; stampV = (s0 * r1 - s1 * r0) / det; stampGood = m >= 5; if (!stampGood) { stampX = eyes.stampX; stampV = 0; }
    }

    // ---------- the belt ----------
    private double beltAt(double t) { return belt + GAIN * f * (t - beltT); }
    private void follow(double t) {
        double v = beltAt(t); boolean moved = false; int hits = 0;
        for (int i = 0; i < eyes.n; i++) {
            Seal b = null; double best = 1e9; for (Seal s : seals) {
                double dt = t - s.lastT; if (dt <= 0 || dt > 0.3) continue; double vv = s.good ? s.v + GAIN * f * (t - s.at) : v, d = Math.abs(eyes.x[i] - (s.lastX + vv * dt)), lim = (20 + 60 * dt) * f + (s.good ? 0.15 : 0.4) * v * dt;
                double z = Math.abs(eyes.x[i] - s.lastX); if (z < 5 * f) d = Math.min(d, z); if (d < lim && d < best) { best = d; b = s; }
            }
            if (b == null) { b = new Seal(); b.id = ++ids; seals.add(b); }
            if (Math.abs(eyes.x[i] - b.lastX) > 0.3 * f * 1 && b.n > 0) moved = true; b.add(t, eyes.x[i]); b.seen[eyes.kind[i]]++; hits++;
            if (eyes.kind[i] == PostEyes.STAMPED) { if (b.m < b.marks.length) b.marks[b.m++] = eyes.mark[i]; } else if (b.sentT > 0 && t > b.sendAt + lat + 0.018) b.openAfter++;
        }
        for (int i = seals.size() - 1; i >= 0; i--) { Seal s = seals.get(i); if (t - s.lastT > 0.3) { finish(s, t); seals.remove(i); } }
        for (int i = seals.size() - 1; i > 0; i--) for (int k = 0; k < i; k++) {                 // never two tracks of the same seal
            Seal o = seals.get(k), q = seals.get(i); double xo = o.lastX + (o.good ? o.v : v) * (t - o.lastT), xq = q.lastX + (q.good ? q.v : v) * (t - q.lastT); if (Math.abs(xo - xq) > 60 * f) continue;
            Seal keep = o.lastT >= q.lastT && (o.lastT > q.lastT || o.n >= q.n) ? o : q, gone = keep == o ? q : o; if (gone.sentT > keep.sentT) { keep.sentT = gone.sentT; keep.sendAt = gone.sendAt; keep.rel = gone.rel; keep.learnt |= gone.learnt; } if (gone.m > 0 && keep.m == 0) { System.arraycopy(gone.marks, 0, keep.marks, 0, gone.m); keep.m = gone.m; } note(t, String.format(Locale.US, "seal %d and %d are the same", keep.id, gone.id)); seals.remove(gone); break;
        }
        // speed: every seal on its own, all of them ride on the same belt
        double sw = 0, sv = 0; for (Seal s : seals) if (s.lastT == t) { fit(s, t, v); if (s.good) { double q = Math.min(1, (s.n - 4) / 30.0); sw += q; sv += q * s.v; } }
        if (sw > 0.1) { double m = sv / sw; if (m > 90 * f) { double g = sure > 20 ? 0.5 : 0.12; belt = beltAt(t) + g * (m - beltAt(t)); beltT = t; sure = Math.max(5, sure * 0.96); } }
        // after a miss everything stops for a moment, then the belt runs back and the round starts anew
        if (hits > 0 && moved) { stillT = -1; stopped = false; } else if (hits > 0 && stillT < 0) stillT = t;
        if (!stopped && stillT > 0 && t - stillT > 0.25 && t - startT > 0.6) { stopped = true; restarts++; missed(t); note(t, "everything stands still: missed" + (prints > 0 ? " after about " + points + " points" : "")); seals.clear(); belt = START * f; beltT = t; sure = 60; points = 0; }
    }
    private boolean stopped = false;
    private void missed(double t) {
        Seal b = null; for (Seal s : seals) if (s.sentT > 0 && !s.learnt && t - s.sendAt < 1.2 && (b == null || s.sendAt > b.sendAt)) b = s; if (b == null) return; b.learnt = true; double d = stampX - b.lastX, was = lat; if (Math.abs(d) > 140 * f) { note(t, String.format(Locale.US, "seal %d is %.0f away from the stamp", b.id, d / f)); return; }
        lat = Math.max(-0.02, Math.min(0.14, lat - 0.9 * d / Math.max(60 * f, b.rel))); note(t, String.format(Locale.US, "missed seal %d by %+.1f = %+.0f ms: delay %.1f -> %.1f ms", b.id, d / f, 1000 * d / Math.max(60 * f, b.rel), was * 1000, lat * 1000));
    }
    private void fit(Seal s, double t, double v) {
        double a = GAIN * f, s0 = 0, s1 = 0, s2 = 0, r0 = 0, r1 = 0; int m = 0; double b0 = 0, b1 = 0; s.good = false;
        for (int pass = 0; pass < 2; pass++) {
            s0 = s1 = s2 = r0 = r1 = 0; m = 0; for (int k = s.n - 1; k >= 0 && k > s.n - 64; k--) { double d = s.t[k & 63] - t; if (d < -0.35) break; double z = s.x[k & 63] - s.lastX - 0.5 * a * d * d, wt = 1; if (pass > 0) { double e = (z - b0 - b1 * d) / (1.2 * f); wt = 1 / (1 + e * e); } s0 += wt; s1 += wt * d; s2 += wt * d * d; r0 += wt * z; r1 += wt * z * d; m++; }
            double pr = 0.4 / (sure * sure * f); double q = s2 + pr, z1 = r1 + pr * v, det = s0 * q - s1 * s1; if (m < 2 || det <= 0) { s.x0 = s.lastX; s.v = v; s.at = t; return; } b0 = (r0 * q - z1 * s1) / det; b1 = (s0 * z1 - s1 * r0) / det;
        }
        s.x0 = s.lastX + b0; s.v = b1; s.at = t; double own = m > 5 && s0 * s2 - s1 * s1 > 0 ? (s0 * r1 - s1 * r0) / (s0 * s2 - s1 * s1) : 0; s.good = m >= 6 && own > 110 * f && own < 4000 * f;       // really moves to the right
    }
    /** It has left the picture: what did the print look like? */
    private void finish(Seal s, double t) { if (s.sentT > 0 && !s.learnt) learn(s, t); if (s.seen[PostEyes.BOMB] > 6 && !s.lost) { bombs++; note(t, "a bomb has gone past"); } else if (s.sentT < 0 && s.seen[0] > 8 && s.lastX > stampX && !s.lost) note(t, String.format(Locale.US, "seal %d went past without a stamp", s.id)); }
    private void learn(Seal s, double t) {
        s.learnt = true; if (s.m < 3) { note(t, String.format(Locale.US, "seal %d: no print seen (open %d, stamped %d)", s.id, s.seen[0], s.seen[1])); return; }
        double[] q = java.util.Arrays.copyOf(s.marks, s.m); java.util.Arrays.sort(q); double d = q[s.m / 2] / f, was = lat; prints++; boolean p = Math.abs(d) <= PERFECT; points += p ? 2 : 1; if (p) perfect++; if (Math.abs(d) > Math.abs(worst)) worst = d;
        double e = d * f / Math.max(60 * f, s.rel); double g = learnt == 0 ? 0.8 : learnt < 6 ? 0.45 : 0.15; e = Math.max(-0.06, Math.min(0.06, e)); lat = Math.max(-0.02, Math.min(0.11, lat - g * e)); learnt++;
        note(t, String.format(Locale.US, "seal %d: print %+.1f off the middle = %+.0f ms%s, belt %.0f; delay %.1f -> %.1f ms (about %d points)", s.id, d, e * 1000, p ? " PERFECT" : "", beltAt(t) / f, was * 1000, lat * 1000, points));
    }

    // ---------- when to tap ----------
    private double busy = -1;
    private void plan(double t, double now) {
        for (Seal s : seals) if (s.sentT > 0 && !s.learnt && s.m >= 6 && t > s.sendAt + lat + 0.12) learn(s, t);
        nextIn = -1; if (!stampGood) return; Seal b = null; double when = 1e9;
        for (Seal s : seals) {
            if (s.lastT < t - 0.06 || !s.good || s.seen[PostEyes.BOMB] > s.n / 2 || s.sentT > 0 && !(s == queued && now < s.sendAt - 0.012) && !retry(s, t) || s.sentT < 0 && s.seen[PostEyes.STAMPED] > 3 && s.seen[PostEyes.STAMPED] > s.seen[PostEyes.OPEN] / 4) continue;
            double x = s.x0 + s.v * (t - s.at), d = (stampX - x) / Math.max(60 * f, s.v - stampV); for (int it = 0; it < 3; it++) { double c = -0.617 * (stampX - (w - 1) / 2.0), e = stampX + stampV * d + 0.5 * c * d * d - (x + s.v * d + 0.5 * GAIN * f * d * d); d += e / Math.max(60 * f, s.v - stampV); }
            if ((x - stampX) > REACH * f) continue; if (d < when) { when = d; b = s; }
        }
        if (b == null) { state = "waiting for a seal"; return; } nextIn = when; double send = t + when - lat, wait = send - now, rel = b.v - stampV; state = String.format(Locale.US, "next in %.2f s", Math.max(0, when));
        if (wait > 0.060) return;                                               // a later picture knows it better
        if (wait < 0 && -wait * rel > REACH * f) return;                        // too late
        for (Seal s : seals) if (s.seen[PostEyes.BOMB] > 2) { double q = s.x0 + s.v * (t + when - s.at); if (Math.abs(q - stampX - stampV * when) < 60 * f) { note(t, "a bomb is too close: no stamp"); return; } }
        if (b == queued && now <= b.sendAt) {                                                      // the tap is already on its way to the system: only a real change is worth a new one
            if (now > b.sendAt - 0.012 || Math.abs(send - b.sendAt) < 0.0012) return; tap = true; tapAt = b.sendAt = send; b.rel = rel; moved++; return;
        }
        if (now < busy) return; tap = true; tapAt = Math.max(now, send); if (b.sentT > 0) { again++; note(t, String.format(Locale.US, "seal %d: no print, once more", b.id)); } b.sentT = now; b.sendAt = tapAt; b.rel = rel; b.openAfter = 0; busy = tapAt + 0.05; queued = b;
        note(t, String.format(Locale.US, "seal %d: tap in %.0f ms, seal at %.1f, stamp %.1f (%+.0f/s), belt %.0f, %d pictures of it", b.id, (tapAt - now) * 1000, b.x0, stampX, stampV, b.v / f, b.n));
    }
    private Seal queued; private int moved = 0;
    /** The tap got lost: the belt has gone on for some pictures, and there is still no print on the seal. */
    private boolean retry(Seal s, double t) { if (s.lost || s.m > 0 || s.openAfter < 3 || t < s.sendAt + lat + 0.036 || again > 8) return false; return Math.abs(s.x0 + s.v * (t + lat + 0.004 - s.at) - stampX) < 33 * f; }

    String inside(double t) { StringBuilder b = new StringBuilder(String.format(Locale.US, "%.3f belt %.0f sure %.0f stamp %.1f stopped %b |", t - since, beltAt(t), sure, stampX, stopped)); for (Seal s : seals) b.append(String.format(Locale.US, " #%d n%d x%.0f (%.0f ms) v%.0f %s sent %.3f seen %d/%d/%d;", s.id, s.n, s.lastX, (t - s.lastT) * 1000, s.v, s.good ? "good" : "-", s.sentT, s.seen[0], s.seen[1], s.seen[2])); return b.toString(); }
    String line() { if (phase != PLAY) return state; return String.format(Locale.US, "about %d points · belt %.0f · %s · perfect %d of %d", points, beltAt(beltT) / f, state, perfect, prints); }
    private String summary() { return String.format(Locale.US, "OVER: about %d points, %d prints, %d of them perfect, %d bombs passed, worst print %+.1f, %d taps made again, %d moved, the round started anew %d times, delay %.1f ms, belt %.0f", points, prints, perfect, bombs, worst, again, moved, restarts, lat * 1000, belt / f); }

    // ---------- for the debug zip ----------
    private static final int FR = 6000; private final float[][] fr = new float[FR][]; private int frN = 0;
    private void frame(double t, double now) { float[] q = fr[frN % FR]; if (q == null) q = fr[frN % FR] = new float[16]; frN++; java.util.Arrays.fill(q, 0); q[0] = (float) (t - since); q[1] = (float) ((now - t) * 1000); q[2] = (float) eyes.stampX; q[3] = eyes.up ? 1 : 0; for (int i = 0; i < 4 && i < eyes.n; i++) { q[4 + 3 * i] = (float) eyes.x[i]; q[5 + 3 * i] = eyes.kind[i] + 1; q[6 + 3 * i] = (float) eyes.mark[i]; } }
    String logText() {
        StringBuilder b = new StringBuilder(log); b.append(summary()).append("\npicture, age ms, stamp, up, then seals: x, kind (1 open 2 stamped 3 bomb), print\n");
        for (int i = Math.max(0, frN - FR + 1); i < frN; i++) { float[] q = fr[i % FR]; b.append(String.format(Locale.US, "%.4f,%.1f,%.2f,%.0f", q[0], q[1], q[2], q[3])); for (int k = 0; k < 4 && q[5 + 3 * k] > 0; k++) b.append(String.format(Locale.US, ",%.2f,%.0f,%.1f", q[4 + 3 * k], q[5 + 3 * k], q[6 + 3 * k])); b.append('\n'); } return b.toString();
    }
}
