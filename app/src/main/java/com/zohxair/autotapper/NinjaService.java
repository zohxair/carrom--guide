package com.zohxair.autotapper;

import java.util.Locale;

/** Plays "Ninja Chop". Eyes in {@link NinjaEyes}, plan in {@link NinjaBrain}; here the bursts of taps go out, one after another. */
public class NinjaService extends BotService {
    private final NinjaBrain brain = new NinjaBrain();
    @Override String tag() { return "ninja"; }
    @Override String title() { return "Ninja Chop"; }
    @Override int id() { return 33; }
    @Override String hint() { return "open Ninja Chop (TRY FIRST first) and press START at \"Tap left or right to chop!\". Don't touch the screen after that."; }
    @Override double recordEvery() { return 0.07; }
    @Override void size(int w, int h) { brain.w = w; brain.h = h; }
    @Override int[] rows() { return brain.phase == NinjaBrain.PLAY ? new int[]{(int) (0.20f * capH), (int) (0.90f * capH)} : null; }

    @Override void begin(double now) { synchronized (brain) { gen++; busy = false; bursts = cut = 0; brain.reset(now); } }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        synchronized (brain) { brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now); brain.seen(t, now); }
        pump();
    }

    // ---------- the finger ----------
    private boolean busy; private int gen, bursts, cut; private final float[] x = new float[16], y = new float[16];
    /** Sends the next burst if the last one is done. Called after every picture and as soon as a burst has gone through. */
    private void pump() {
        synchronized (brain) {
            if (busy || !running || dead) return; double now = System.nanoTime() / 1e9; int n = brain.plan(now); if (n == 0) return;
            for (int i = 0; i < n; i++) { x[i] = (brain.go[i] == NinjaBrain.L ? 0.25f : 0.75f) * realW; y[i] = 0.86f * realH; }
            int gap = brain.gapMs, press = Math.max(5, Math.min(24, gap * 6 / 10)); final int g = ++gen; busy = true; bursts++;
            boolean ok = TapAccessibility.taps(x, y, n, brain.waitMs, gap, press, whole -> { synchronized (brain) { if (!whole) { cut++; brain.note(System.nanoTime() / 1e9, "the system cut off a burst"); } } free(g); }, tapHandler);
            if (!ok) { busy = false; failed(); return; }
            int wait = brain.waitMs + (n - 1) * gap + press + 60; brain.went(now); tapHandler.postDelayed(() -> free(g), wait);                      // in case the system never reports back
        }
    }
    private void free(int g) { synchronized (brain) { if (g != gen || !busy) return; busy = false; } pump(); }

    @Override String line() { return brain.phase == NinjaBrain.PLAY ? String.format(Locale.US, "%d points · a tap every %d ms · time %.0f %%%s", brain.points, NinjaBrain.GAPS[brain.best], brain.bar * 100, brain.lost > 0 ? " · " + brain.lost + " lost" : "") : brain.state; }
    @Override boolean over() { return brain.phase == NinjaBrain.OVER; }
    @Override String result() { return "Round over: " + brain.points + " points"; }
    @Override String logText() { synchronized (brain) { return brain.log + String.format(Locale.US, "\n%d bursts, %d cut off\n", bursts, cut) + brain.record(); } }
}
