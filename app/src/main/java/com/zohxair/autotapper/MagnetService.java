package com.zohxair.autotapper;

import android.content.SharedPreferences;

import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

/**
 * Plays the game with the red magnet that collects nuts. {@link MagnetEyes} looks, {@link MagnetBrain} keeps track of the tail and plans the way; here the
 * finger is moved, by a thread of its own, and another one does the planning.
 */
public class MagnetService extends BotService {
    final MagnetBrain brain = new MagnetBrain(); private SharedPreferences prefs;
    @Override String tag() { return "magnet"; }
    @Override String title() { return "Magnet"; }
    @Override int id() { return 41; }
    @Override String hint() { return "press START here first, then TRY GAME and Start. The bot takes the magnet by itself: don't touch the screen after that."; }
    @Override boolean quiet() { return true; }
    @Override double recordEvery() { return 0.2; }
    @Override void size(int w, int h) { brain.w = w; brain.h = h; prefs = getSharedPreferences("magnet", MODE_PRIVATE); }
    @Override void begin(double now) {
        synchronized (brain) { brain.log.setLength(0); brain.reset(now); brain.lag = Math.max(0.02, Math.min(0.11, prefs.getFloat("lag", 0.045f))); brain.note(now, String.format(Locale.US, "touches take %.0f ms (%s), screen %.0f Hz", brain.lag * 1000, prefs.contains("lag") ? "from the last round" : "a guess", wm.getDefaultDisplay().getRefreshRate())); }
        stopThreads(); Worker a = new Worker(true), b = new Worker(false); finger = a; planner = b; a.start(); b.start();
    }
    @Override int[] rows() { return new int[]{(int) (0.28f * capH), capH - 1}; }
    @Override void picture(byte[] px, int rs, int ps, double t, double now) {
        synchronized (brain) {
            if (!running) return; brain.eyes.buf = px; brain.eyes.rs = rs; brain.eyes.ps = ps; brain.onFrame(t, now);
            if (brain.press) { if (TapAccessibility.isHeld()) TapAccessibility.release(); lastX = Math.round((float) (brain.pressX + 0.5) * SCALE); lastY = Math.round((float) (brain.pressY + 0.5) * SCALE); boolean ok = TapAccessibility.press(lastX, lastY); if (ok) { brain.went(now, brain.pressX, brain.pressY); brain.down = true; } else { failed(); brain.lostFinger(now); } }
        }
        Worker p = planner; if (p != null) LockSupport.unpark(p);
    }

    // ---------- the finger and the planning ----------
    private volatile Worker finger, planner; private volatile int lastX, lastY;
    private final class Worker extends Thread {
        final boolean moves; volatile boolean off; Worker(boolean moves) { super(moves ? "magnetFinger" : "magnetPlan"); this.moves = moves; }
        @Override public void run() { boostThisThread(); try { if (moves) move(); else plan(); } catch (Throwable e) { synchronized (brain) { brain.note(System.nanoTime() / 1e9, "ERROR in " + getName() + ": " + android.util.Log.getStackTraceString(e)); } } }
        private void move() {
            double[] o = new double[2]; long next = System.nanoTime();
            while (!off) {
                next += 8_000_000L; long ns = System.nanoTime(); if (next < ns - 8_000_000L) next = ns; while ((ns = System.nanoTime()) < next && !off) LockSupport.parkNanos(next - ns); if (off || !running || !brain.down) continue;
                double now = System.nanoTime() / 1e9; if (!brain.target(now, o)) continue; int x = (int) Math.round((o[0] + 0.5) * SCALE), y = (int) Math.round((o[1] + 0.5) * SCALE); if (x == lastX && y == lastY) continue;      // a stroke that goes nowhere would be refused
                if (TapAccessibility.slide(x, y, 1)) { lastX = x; lastY = y; brain.went(now, x / (double) SCALE - 0.5, y / (double) SCALE - 0.5); } else if (brain.down && running && !off) brain.lostFinger(now);
            }
        }
        private void plan() {
            long last = 0; while (!off) { long rest = 22_000_000L - (System.nanoTime() - last); if (rest > 0) { LockSupport.parkNanos(rest); continue; } if (!running || !brain.down || !brain.prepare(System.nanoTime() / 1e9)) { LockSupport.parkNanos(4_000_000L); continue; } last = System.nanoTime(); brain.compute(); if (!off) brain.publish(System.nanoTime() / 1e9); }
        }
    }
    private void stopThreads() { Worker a = finger, b = planner; finger = planner = null; if (a != null) { a.off = true; LockSupport.unpark(a); } if (b != null) { b.off = true; LockSupport.unpark(b); } }
    @Override void lift() { brain.down = false; stopThreads(); try { if (TapAccessibility.isHeld()) TapAccessibility.release(); } catch (Throwable ignored) { } }

    @Override String line() { return brain.line(); }
    @Override boolean over() { return brain.phase == MagnetBrain.OVER; }
    @Override String result() { if (brain.picked > 5) prefs.edit().putFloat("lag", (float) brain.lag).putInt("best", Math.max(prefs.getInt("best", 0), brain.number)).apply(); return String.format(Locale.US, "Round over: %d nuts (highest %d)", Math.max(0, brain.number), brain.best); }
    @Override String logText() { synchronized (brain) { return brain.logText(); } }
    @Override public void onDestroy() { super.onDestroy(); stopThreads(); }
}
