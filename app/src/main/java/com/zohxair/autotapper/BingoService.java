package com.zohxair.autotapper;

import java.util.Locale;

/** Plays "Bingo!": reading and deciding in {@link BingoBrain}. */
public class BingoService extends BotService {
    private final BingoBrain brain = new BingoBrain();
    @Override String tag() { return "bingo"; }
    @Override String title() { return "Bingo"; }
    @Override int id() { return 34; }
    @Override String hint() { return "open Bingo (TRY FIRST first) and press START at \"Tap your tile when its number appears!\". Don't touch the screen after that."; }
    @Override void size(int w, int h) { brain.w = w; brain.h = h; }
    @Override int[] rows() { return null; }

    @Override void begin(double now) { synchronized (brain) { gen++; busy = false; brain.reset(now); } }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        synchronized (brain) {
            brain.buf = px; brain.rs = rs; brain.ps = ps; brain.onFrame(t, now); if (brain.lifeLost) keep(); if (brain.nGo > 0 && !busy) tap(now);
        }
    }

    private boolean busy; private int gen; private final float[] x = new float[16], y = new float[16];
    private void tap(double now) {
        int n = brain.nGo; for (int i = 0; i < n; i++) { x[i] = (brain.goX[i] + 0.5f) * SCALE; y[i] = (brain.goY[i] + 0.5f) * SCALE; }
        final int g = ++gen; busy = true; boolean ok = TapAccessibility.taps(x, y, n, 0, 35, 20, whole -> { synchronized (brain) { if (!whole) brain.note(System.nanoTime() / 1e9, "the system cut off a tap"); if (g == gen) busy = false; } }, tapHandler);
        if (!ok) { busy = false; failed(); return; }
        brain.went(now, n); tapHandler.postDelayed(() -> { synchronized (brain) { if (g == gen) busy = false; } }, n * 35 + 80);
    }

    @Override String line() { return brain.phase == BingoBrain.PLAY ? String.format(Locale.US, "%d points · %d tapped · %.1f balls per second%s", brain.score(), brain.matched, -brain.speed / Math.max(1, brain.size * 1.47f), brain.lives >= 0 ? " · lives " + brain.lives : "") : brain.state; }
    @Override boolean over() { return brain.phase == BingoBrain.OVER; }
    @Override String result() { return "Round over: " + brain.score() + " points"; }
    @Override String logText() { synchronized (brain) { return brain.log + "\n" + brain.summary() + "\n"; } }
}
