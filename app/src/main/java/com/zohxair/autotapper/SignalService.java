package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.util.Locale;

/** Plays "Signal Drop" (the ball that falls through the gaps, a tap turns it round). {@link SignalEyes} looks, {@link SignalBrain} thinks; here the taps are made. */
public class SignalService extends BotService {
    private SignalBrain brain; private SharedPreferences prefs;
    @Override String tag() { return "signal"; }
    @Override String title() { return "Signal Drop"; }
    @Override int id() { return 38; }
    @Override String hint() { return "press START here first, then TRY GAME. Don't touch the screen after that."; }
    @Override boolean calm() { return true; }
    @Override double recordEvery() { return 0.05; }
    @Override void size(int w, int h) { brain = new SignalBrain(new SignalEyes(w, h)); prefs = getSharedPreferences("signal", MODE_PRIVATE); }
    @Override void begin(double now) {
        synchronized (brain) { brain.lat = prefs.getFloat("lat", 0.045f); brain.tMin = prefs.getFloat("two", 0.045f); brain.begin(now); brain.log.append(String.format(Locale.US, "round %d, delay %.1f ms, two taps %.0f ms, screen %.0f Hz\n", prefs.getInt("rounds", 0) + 1, brain.lat * 1000, brain.tMin * 1000, wm.getDefaultDisplay().getRefreshRate())); }
    }
    @Override int[] rows() { return new int[]{(int) (capH * 0.2f), capH - 1}; }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        boolean odd;
        synchronized (brain) {
            if (!running) return; brain.eyes.look(px, rs, ps); brain.step(t, now); odd = brain.keep; brain.keep = false;
            if (brain.send && !TapAccessibility.tapsAt(realW * 0.5f, realH * 0.40f, brain.at, brain.nAt, 16)) failed();
        }
        if (odd) keep();
    }
    @Override String line() { return brain.line(); }
    @Override boolean over() { return brain.over; }
    @Override String result() {
        if (brain.learnt() > 7) prefs.edit().putInt("rounds", prefs.getInt("rounds", 0) + 1).putFloat("lat", (float) Math.max(0.01, Math.min(0.12, brain.lat))).putFloat("two", (float) brain.tMin).apply();
        return String.format(Locale.US, "Round over: about %d points (%d gates + %d dots)", brain.gates + brain.dots, brain.gates, brain.dots);
    }
    @Override String logText() { synchronized (brain) { return brain.logText(); } }
}
