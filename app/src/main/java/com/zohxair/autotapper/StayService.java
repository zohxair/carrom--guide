package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Plays "Stay In": a finger is held on a wandering circle that shrinks and gets quicker. {@link StayEyes} looks, {@link StayBrain} knows where the circle
 * will be; here the finger is moved, by a thread of its own: at once after every picture, and in between as well when the circle is quick.
 */
public class StayService extends BotService {
    final StayBrain brain = new StayBrain(); private SharedPreferences prefs; private Thread warmer; private java.util.concurrent.ExecutorService worker;
    @Override String tag() { return "stay"; }
    @Override String title() { return "Stay In"; }
    @Override int id() { return 39; }
    @Override String hint() { return "press START here first, then TRY GAME and Start. The bot puts the finger down by itself: don't touch the screen after that."; }
    @Override boolean calm() { return true; }
    @Override double recordEvery() { return 0.2; }
    @Override void size(int w, int h) {
        brain.w = w; brain.h = h; prefs = getSharedPreferences("stay", MODE_PRIVATE); worker = java.util.concurrent.Executors.newSingleThreadExecutor(); brain.worker = worker;
        if (warmer == null) { warmer = new Thread(() -> { try { StayBrain.warm(w, h, 1.5); } catch (Throwable ignored) { } }, "stayWarm"); warmer.start(); }
    }
    @Override void begin(double now) {
        synchronized (brain) { down = false; brain.reset(now); brain.lead = Math.max(0.02, Math.min(0.09, prefs.getFloat("lead", 0.040f))); brain.note(now, String.format(Locale.US, "touches are sent %.1f ms ahead (%s), screen %.0f Hz", brain.lead * 1000, prefs.contains("lead") ? "from the last round" : "a guess", wm.getDefaultDisplay().getRefreshRate())); }
        stopMover(); final Mover m = new Mover(); mover = m; m.start();
    }
    @Override int[] rows() { return new int[]{Math.max(0, (int) (0.307 * capH) - 8), capH - 1}; }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        synchronized (brain) {
            if (!running) return; brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now);
            if (brain.press) { if (TapAccessibility.isHeld()) TapAccessibility.release(); lastX = Math.round((float) (brain.startX + 0.5) * SCALE); lastY = Math.round((float) (brain.startY + 0.5) * SCALE); down = TapAccessibility.press(lastX, lastY); if (!down) failed(); }
            else if (brain.lift) { down = false; TapAccessibility.release(); }
            Mover m = mover; if (m != null && brain.phase == StayBrain.PLAY) m.ring(); brain.think(t);
        }
    }

    // ---------- the finger ----------
    private volatile boolean down; private volatile Mover mover; private int lastX, lastY;
    private final class Mover extends Thread {
        private boolean rung, off; Mover() { super("stayFinger"); }
        synchronized void ring() { rung = true; notify(); }
        synchronized void off() { off = true; notify(); }
        @Override public void run() {
            boostThisThread(); double[] o = new double[2]; long sent = 0;
            while (true) {
                boolean fresh; synchronized (this) { if (!rung && !off) { try { wait(4); } catch (InterruptedException e) { return; } } if (off) return; fresh = rung; rung = false; }
                if (!down || !running) continue; long ns = System.nanoTime(); if (!fresh && ns - sent < (brain.quick() ? 3_600_000L : 9_000_000L)) continue;       // in between only when it matters
                long rest = 2_000_000L - (ns - sent); if (rest > 0) { java.util.concurrent.locks.LockSupport.parkNanos(rest); ns = System.nanoTime(); }      // never two at once
                double now = ns / 1e9; if (!brain.target(now, o)) continue; int x = (int) Math.round((o[0] + 0.5) * SCALE), y = (int) Math.round((o[1] + 0.5) * SCALE); if (x == lastX && y == lastY) continue;      // a stroke that goes nowhere would be refused
                if (TapAccessibility.slide(x, y, 1)) { lastX = x; lastY = y; sent = ns; brain.went(now, o[0], o[1]); } else if (down && running) { down = false; brain.lostFinger(now); }
            }
        }
    }
    private void stopMover() { Mover m = mover; mover = null; if (m != null) m.off(); }
    @Override void lift() { down = false; stopMover(); try { if (TapAccessibility.isHeld()) TapAccessibility.release(); } catch (Throwable ignored) { } }

    @Override String line() { return brain.phase != StayBrain.PLAY ? brain.state : String.format(Locale.US, "%.0f s · circle %.0f · speed %.0f · %s%s", brain.seconds(), brain.radius * SCALE, brain.speed * SCALE, brain.byPath ? "knows the path" : "follows", down ? "" : " · finger lost!"); }
    @Override boolean over() { return brain.phase == StayBrain.OVER; }
    @Override String result() {
        if (brain.seconds() > 6) prefs.edit().putFloat("lead", (float) brain.lead).putInt("rounds", prefs.getInt("rounds", 0) + 1).putFloat("best", Math.max(prefs.getFloat("best", 0), (float) brain.seconds())).apply();
        return String.format(Locale.US, "Round over: about %.1f seconds", brain.seconds());
    }
    @Override String logText() { synchronized (brain) { return brain.log + "\n" + brain.record(); } }
    @Override public void onDestroy() { super.onDestroy(); stopMover(); if (worker != null) worker.shutdown(); }
}
