package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.io.InputStream;
import java.util.Locale;

/** Plays "Ballracer" (two laps, the faster one counts). The driving is in {@link BallBrain}; here a finger is held on the joystick and slid around. */
public class BallService extends BotService {
    private final BallBrain brain = new BallBrain(); private SharedPreferences prefs; private Thread loader; private String trouble;
    @Override String tag() { return "ball"; }
    @Override String title() { return "Ballracer"; }
    @Override int id() { return 35; }
    @Override String hint() { return "open Ballracer (TRY FIRST first) and press START at \"2 laps. Fastest lap counts.\". Don't touch the screen after that."; }
    @Override boolean calm() { return true; }
    @Override void size(int w, int h) {
        brain.w = w; brain.h = h; prefs = getSharedPreferences("ball", MODE_PRIVATE);
        if (loader == null) { loader = new Thread(() -> { try (InputStream in = getAssets().open("ballracer.bin")) { BallTrack.load(in); warm(); } catch (Throwable t) { trouble = t.toString(); } }, "ballLoad"); loader.start(); }
    }
    /** Lets the planner run for a moment, so that the phone has compiled it before the race. */
    private volatile boolean warm; private double msPlan;
    private void warm() {
        boostThisThread(); BallTrack.Planner p = new BallTrack.Planner(); BallTrack.Ball b = new BallTrack.Ball(); long end = System.nanoTime() + 1_500_000_000L; int n = 0; long t0 = 0;
        for (int i = 0; System.nanoTime() < end; i++) { int k = i * 37 % BallTrack.NC; b.k = k; b.lap = 0; b.x = BallTrack.cx[k]; b.y = BallTrack.cy[k]; b.vx = 80 * BallTrack.tx[k]; b.vy = 80 * BallTrack.ty[k]; b.fell = false; if (i == 200) t0 = System.nanoTime(); p.plan(b, 0, 1, 1, 0); if (i >= 200) n++; }
        msPlan = n > 0 ? (System.nanoTime() - t0) / 1e6 / n : -1; warm = true;
    }
    @Override void begin(double now) {
        synchronized (brain) {
            brain.reset(now); brain.known = prefs.getInt("races", 0) > 0; if (brain.known) brain.lag0 = prefs.getFloat("lag", (float) brain.lag0); brain.table = prefs.getInt("plan", 0);
            brain.note(now, String.format(Locale.US, "plan %d, delay of the stick %.0f ms%s, one decision takes %.2f ms, screen %.0f Hz%s", brain.table, brain.lag0 * 1000, brain.known ? "" : " (guess)", msPlan, wm.getDefaultDisplay().getRefreshRate(), trouble == null ? "" : ", trouble: " + trouble));
        }
    }
    @Override int[] rows() { return brain.phase == BallBrain.RACE ? new int[]{brain.eyes.rowTop(), brain.eyes.rowBottom()} : null; }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        boolean odd; synchronized (brain) {
            if (!running) return; if (!warm) { brain.state = trouble == null ? "warming up…" : "trouble: " + trouble; return; }
            if (held && now - touched > 0.045 && !TapAccessibility.isHeld()) { held = false; brain.lifted(now); }
            brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now); int act = brain.act; float x = Math.round((brain.fingerX + 0.5) * SCALE * 4) / 4f, y = Math.round((brain.fingerY + 0.5) * SCALE * 4) / 4f; boolean ok = true; double at = System.nanoTime() / 1e9;
            if (act == BallBrain.PRESS) { if (TapAccessibility.isHeld()) TapAccessibility.release(); ok = TapAccessibility.press(x, y); held = ok; touched = at; }
            else if (act == BallBrain.MOVE) { ok = TapAccessibility.slide(x, y, 2); if (ok) touched = at; else { held = false; brain.lifted(at); ok = true; brain.act = BallBrain.NONE; } }
            else if (act == BallBrain.LIFT) { TapAccessibility.release(); held = false; }
            if (ok) brain.sent(at); else { failed(); brain.act = BallBrain.NONE; }
            brain.seen(t, now); odd = brain.odd; brain.odd = false; if (brain.table != prefs.getInt("plan", 0)) prefs.edit().putInt("plan", brain.table).apply();
        }
        if (odd) keep();
    }
    private boolean held; private double touched;
    @Override void lift() { try { if (TapAccessibility.isHeld()) TapAccessibility.release(); } catch (Throwable ignored) { } held = false; }

    @Override String line() {
        if (brain.phase != BallBrain.RACE) return brain.state; double a = brain.lapOne();
        return String.format(Locale.US, "lap %d · speed %.0f%s%s", brain.lap(), brain.speed(), a > 0 ? String.format(Locale.US, " · lap 1: %.2f s", a) : "", brain.falls > 0 ? " · fell " + brain.falls + "x" : "");
    }
    @Override boolean over() { return brain.phase == BallBrain.OVER; }
    @Override String result() {
        double a = brain.lapOne(), b = brain.lapTwo(); if (a > 5) prefs.edit().putInt("races", prefs.getInt("races", 0) + 1).putFloat("lag", (float) brain.lag0).putInt("plan", brain.table).apply();
        return a > 0 && b > 0 ? String.format(Locale.US, "Race over: about %.2f s and %.2f s", a, b) : "Race over";
    }
    @Override String logText() { synchronized (brain) { return brain.log + "\n" + brain.record(); } }
}
