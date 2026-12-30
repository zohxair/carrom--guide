package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.util.Locale;

/** Plays "Bouncy" (draw lines to bounce the ball). {@link BouncyEyes} looks, {@link BouncyBrain} works out where the ball comes down; here the lines are drawn. */
public class BouncyService extends BotService {
    final BouncyBrain brain = new BouncyBrain(); private SharedPreferences prefs;
    @Override String tag() { return "bouncy"; }
    @Override String title() { return "Bouncy"; }
    @Override int id() { return 40; }
    @Override String hint() { return "press START here first, then TRY GAME and Start. The bot also makes the first touch."; }
    @Override boolean quiet() { return true; }
    @Override double recordEvery() { return 0.1; }
    @Override void size(int w, int h) { brain.w = w; brain.h = h; prefs = getSharedPreferences("bouncy", MODE_PRIVATE); }
    @Override void begin(double now) {
        synchronized (brain) { brain.log.setLength(0); brain.reset(now); brain.setShift(prefs.getFloat("shift", 0), prefs.getInt("shifts", 0)); brain.note(now, String.format(Locale.US, "lines come out %+.1f beside the finger (%s), screen %.0f Hz", brain.getShift(), prefs.contains("shift") ? "learnt" : "not known yet", wm.getDefaultDisplay().getRefreshRate())); }
    }
    @Override int[] rows() { return new int[]{(int) (0.255f * capH), capH - 1}; }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        synchronized (brain) {
            if (!running) return; brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now); boolean ok = true;
            if (brain.first) ok = TapAccessibility.tap(realW * 0.5f, realH * 0.75f, 50);
            else if (brain.draw) ok = TapAccessibility.swipe((float) (brain.x0 + 0.5) * SCALE, (float) (brain.y0 + 0.5) * SCALE, (float) (brain.x1 + 0.5) * SCALE, (float) (brain.y0 + 0.5) * SCALE, brain.drawMs); if (!ok) failed();
        }
    }
    @Override String line() { return brain.line(); }
    @Override boolean over() { return brain.phase == BouncyBrain.OVER; }
    private void save() { synchronized (brain) { if (brain.bounces > 2) prefs.edit().putFloat("shift", (float) brain.getShift()).putInt("shifts", 3).apply(); } }
    @Override void lift() { if (prefs != null) save(); }
    @Override String result() { save(); return String.format(Locale.US, "Round over: %d bounces, %d in the red middle", brain.bounces, brain.red); }
    @Override String logText() { synchronized (brain) { return brain.logText(); } }
}
