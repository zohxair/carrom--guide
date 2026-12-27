package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.util.Locale;

/** Plays "Speedgolf 2" (reach the last hole as fast as you can). The thinking is in {@link GolfBrain}; here the taps are made and what was learnt is kept. */
public class GolfService extends BotService {
    private final GolfBrain brain = new GolfBrain(); private SharedPreferences prefs; private Thread loader; private String trouble; private int mode, atTee; private double firstTap = -1;
    @Override String tag() { return "golf"; }
    @Override String title() { return "Speedgolf 2"; }
    @Override int id() { return 36; }
    @Override String hint() { return "open Speedgolf 2 (TRY GAME first) and press START at \"Pull away from the ball and release.\". Don't touch the screen after that."; }
    @Override boolean calm() { return true; }
    @Override void size(int w, int h) {
        brain.eyes.w = w; brain.eyes.h = h; prefs = getSharedPreferences("golf2", MODE_PRIVATE);
        if (loader == null) { loader = new Thread(() -> { try { GolfMap.build(0.35); GolfMap.grid(0.35); } catch (Throwable t) { trouble = t.toString(); } }, "golfMap"); loader.start(); }
    }
    @Override void begin(double now) {
        synchronized (brain) {
            // delay and strength were measured in real rounds; small corrections are kept from round to round
            brain.known = true; brain.bold = true; brain.lag = prefs.getFloat("lag", 0.0295f); brain.gain = prefs.getFloat("gain", 1); brain.level = prefs.getInt("level", 0); mode = prefs.getInt("mode", 0); brain.reset(now); atTee = 0; firstTap = -1; down = 0;
brain.note(now, String.format(Locale.US, "round %d, delay %.1f ms, push x%.3f, a hit every %.0f ms, way of tapping %d, screen %.0f Hz%s", prefs.getInt("rounds", 0) + 1, brain.lag * 1000, brain.gain, brain.every * 1000, mode, wm.getDefaultDisplay().getRefreshRate(), trouble == null ? "" : ", trouble: " + trouble));
        }
    }
    @Override int[] rows() { return brain.phase == GolfBrain.RUN ? new int[]{(int) brain.eyes.top, brain.eyes.h - 1} : null; }
    private int down;
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        boolean odd; synchronized (brain) {
            if (!running) return; if (trouble != null) { brain.state = "trouble: " + trouble; return; } brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now);
            if (brain.tap) {
                float x = Math.round((brain.fingerX + 0.5) * SCALE * 4) / 4f, y = Math.round((brain.fingerY + 0.5) * SCALE * 4) / 4f; long ms = Math.round(brain.tapHold * 1000); boolean ok;
                if (mode == 0) ok = TapAccessibility.tap(x, y, ms); else { brain.ballAt(); ok = TapAccessibility.pull((float) (brain.ballX + 0.5) * SCALE, (float) (brain.ballY + 0.5) * SCALE, x, y, ms); }
                double at = System.nanoTime() / 1e9; if (ok) { brain.sent(at); down++; if (firstTap < 0) firstTap = at; } else { failed(); brain.tap = false; }
            }
            // the ball does not move although it was hit several times: this way of tapping does not work here, try the other one
            if (firstTap > 0 && atTee >= 0 && brain.phase == GolfBrain.RUN) { if (Math.hypot(brain.bx() - GolfMap.SX, brain.by() - GolfMap.SY) > 0.4) { atTee = -1; prefs.edit().putInt("mode", mode).apply(); } else if (down >= 5 && now - firstTap > 0.45) { mode = 1 - mode; brain.note(now, "the ball does not move, way of tapping is now " + mode); down = 0; firstTap = now; atTee++; } }
            odd = brain.odd; brain.odd = false;
        }
        if (odd) keep();
    }

    @Override String line() { if (brain.phase != GolfBrain.RUN) return brain.state; return String.format(Locale.US, "%.1f s · speed %.0f · %d hits%s", brain.time(), brain.speed(), brain.hits, brain.falls > 0 ? " · fell " + brain.falls + "x" : ""); }
    @Override boolean over() { return brain.phase == GolfBrain.OVER; }
    @Override String result() {
        if (brain.seenEnough()) { float l = (float) Math.max(0.008, Math.min(0.060, 0.5 * brain.lag + 0.5 * brain.learntLag())), g = (float) Math.max(0.85, Math.min(1.18, 0.5 * brain.gain + 0.5 * brain.learntGain())); prefs.edit().putInt("rounds", prefs.getInt("rounds", 0) + 1).putFloat("lag", l).putFloat("gain", g).putInt("level", brain.level).apply(); }
        return brain.inHole() ? String.format(Locale.US, "In the hole: about %.2f s%s", brain.time(), brain.falls > 0 ? " (fell " + brain.falls + "x)" : "") : "Round over";
    }
    @Override String logText() { synchronized (brain) { return brain.log + "\n" + brain.rec; } }
}
