package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Plays "Signal Drop" (the ball that falls through the gaps, a tap turns it round). {@link SignalEyes} looks, {@link SignalBrain} thinks; here the taps are made.
 * Not "calm": at 120 pictures a second a tap can be placed twice as exactly, and the phone was filmed playing a whole minute that way without a stutter.
 */
public class SignalService extends BotService {
    private SignalBrain brain; private SharedPreferences prefs;
    @Override String tag() { return "signal"; }
    @Override String title() { return "Signal Drop"; }
    @Override int id() { return 38; }
    @Override String hint() { return "press START here first, then TRY GAME. The bot also makes the first tap."; }
    @Override double recordEvery() { return 0.05; }
    @Override void size(int w, int h) { brain = new SignalBrain(new SignalEyes(w, h)); prefs = getSharedPreferences("signal", MODE_PRIVATE); }
    @Override void begin(double now) {
        synchronized (brain) { brain.lat = prefs.getFloat("lat", 0.045f); brain.tMin = prefs.getFloat("tapGap", 0.06f); brain.known = Math.min(10, 1 + prefs.getInt("learnt", 0)); brain.begin(now); brain.log.append(String.format(Locale.US, "round %d, delay %.1f ms, two taps %.0f ms, screen %.0f Hz\n", prefs.getInt("rounds", 0) + 1, brain.lat * 1000, brain.tMin * 1000, wm.getDefaultDisplay().getRefreshRate())); }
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
        if (brain.learnt() > 7) prefs.edit().putInt("rounds", prefs.getInt("rounds", 0) + 1).putInt("learnt", (int) brain.learnt()).putFloat("lat", (float) Math.max(0.01, Math.min(0.12, brain.lat))).putFloat("tapGap", (float) brain.tMin).apply();
        return String.format(Locale.US, "Round over: about %d points (%d gates + %d dots)", brain.gates + brain.dots, brain.gates, brain.dots);
    }
    @Override String logText() { synchronized (brain) { return brain.logText(); } }
}
