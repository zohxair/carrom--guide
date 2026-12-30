package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Plays "Postmark Pop" (tap when a seal is under the stamp, let bombs pass). {@link PostEyes} looks, {@link PostBrain} thinks; here the taps are made.
 * 120 pictures a second, so that the moment of a tap is known well, but a quiet panel: the belt moves all the time, nothing has to blink.
 */
public class PostService extends BotService {
    final PostBrain brain = new PostBrain(); private SharedPreferences prefs; private final double[] at = new double[1];
    @Override String tag() { return "postmark"; }
    @Override String title() { return "Postmark Pop"; }
    @Override int id() { return 21; }
    @Override String hint() { return "press START here first, then TRY GAME and Start. The bot also makes the first tap."; }
    @Override boolean quiet() { return true; }
    @Override double recordEvery() { return 0.08; }
    @Override void size(int w, int h) { brain.w = w; brain.h = h; prefs = getSharedPreferences("postmark", MODE_PRIVATE); }
    @Override void begin(double now) {
        synchronized (brain) { brain.log.setLength(0); brain.reset(now); brain.learnt = Math.min(8, prefs.getInt("learnt2", 0)); brain.lat = brain.learnt > 0 ? prefs.getFloat("lat2", 0.025f) : 0.025; brain.note(now, String.format(Locale.US, "taps count %.1f ms after they are sent (%s), screen %.0f Hz", brain.lat * 1000, brain.learnt > 0 ? "learnt" : "a guess", wm.getDefaultDisplay().getRefreshRate())); }
    }
    @Override int[] rows() { int t = brain.eyes.top; return t > 0 && brain.phase == PostBrain.PLAY ? new int[]{Math.max(0, t - 8), Math.min(capH - 1, (int) brain.eyes.sealRow() + (int) (64 * capW / 540f))} : new int[]{(int) (0.23f * capH), (int) (0.88f * capH)}; }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        synchronized (brain) {
            if (!running) return; brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now); boolean ok = true;
            if (brain.first) ok = TapAccessibility.tap(realW * 0.5f, realH * 0.62f, 40); else if (brain.tap) { at[0] = brain.tapAt; ok = TapAccessibility.tapsAt(realW * 0.5f, realH * 0.62f, at, 1, 16); } if (!ok) failed();
        }
    }
    @Override String line() { return brain.line(); }
    @Override boolean over() { return brain.phase == PostBrain.OVER; }
    @Override String result() { save(); return String.format(Locale.US, "Round over: about %d points, %d of %d stamps perfect", brain.points, brain.perfect, brain.prints); }
    private void save() { if (brain.prints > 1) prefs.edit().putFloat("lat2", (float) brain.lat).putInt("learnt2", Math.min(20, brain.learnt)).apply(); }
    @Override void lift() { if (prefs != null) save(); }
    @Override String logText() { synchronized (brain) { return brain.logText(); } }
}
