package com.zohxair.autotapper;

import java.util.Locale;

/** Plays "Ninja Chop". Eyes in {@link NinjaEyes}, plan in {@link NinjaBrain}; here the taps go out, one at a time. */
public class NinjaService extends BotService {
    private final NinjaBrain brain = new NinjaBrain();
    @Override String tag() { return "ninja"; }
    @Override String title() { return "Ninja Chop"; }
    @Override int id() { return 33; }
    @Override String hint() { return "open Ninja Chop (TRY FIRST first) and press START at \"Tap left or right to chop!\". Don't touch the screen after that."; }
    @Override double recordEvery() { return 0.1; }
    @Override boolean calm() { return true; }
    @Override void size(int w, int h) { brain.w = w; brain.h = h; }
    @Override int[] rows() { return brain.phase == NinjaBrain.PLAY ? new int[]{(int) (0.20f * capH), (int) (0.90f * capH)} : null; }

    @Override void begin(double now) { synchronized (brain) { gen++; busy = false; cut = 0; brain.reset(now); } }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        boolean odd; synchronized (brain) { brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now); brain.seen(t, now); odd = brain.odd; brain.odd = false; }
        if (odd) keep(); pump();
    }

    // ---------- the finger ----------
    private static final int PRESS = 12;
    private boolean busy; private int gen, cut; private final float[] x = new float[1], y = new float[1];
    /** Sends the next tap if the last one is done. Called after every picture and as soon as the finger is free. */
    private void pump() {
        synchronized (brain) {
            double now = System.nanoTime() / 1e9; if (busy && brain.open == 0 && now - brain.lastTap > 0.06) { busy = false; gen++; }      // the chop shows, so the finger has done its work, report or not
            if (busy || !running || dead || brain.plan(now) == 0) return;
            x[0] = (brain.go[0] == NinjaBrain.L ? 0.25f : 0.75f) * realW; y[0] = 0.86f * realH; final int g = ++gen; busy = true;
            boolean ok = TapAccessibility.taps(x, y, 1, brain.waitMs, brain.gapMs, PRESS, whole -> { synchronized (brain) { double t = System.nanoTime() / 1e9; if (whole) brain.done(t); else { cut++; brain.note(t, "the system cut off a tap"); } } free(g); }, tapHandler);
            if (!ok) { busy = false; failed(); return; }
            int wait = brain.waitMs + PRESS + 900; brain.went(now); tapHandler.postDelayed(() -> free(g), wait);                      // a new gesture would cut off one that is still waiting, so give the system time
        }
    }
    private void free(int g) { synchronized (brain) { if (g != gen || !busy) return; busy = false; } pump(); }

    @Override String line() { return brain.phase == NinjaBrain.PLAY ? String.format(Locale.US, "%d points · time %.0f %%%s", brain.points, brain.bar * 100, brain.hangs > 0 ? " · game hung " + brain.hangs + "x" : "") : brain.state; }
    @Override boolean over() { return brain.phase == NinjaBrain.OVER; }
    @Override String result() { return "Round over: " + brain.points + " points"; }
    @Override String logText() { synchronized (brain) { return brain.log + String.format(Locale.US, "\n%d taps cut off by the system\n", cut) + brain.record(); } }
}
