package com.zohxair.autotapper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;

/** Performs the actual tap. Must be switched on in Accessibility settings. */
public class TapAccessibility extends AccessibilityService {
    static TapAccessibility instance;

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
    @Override public void onDestroy() { instance = null; super.onDestroy(); }

    static boolean tap(float x, float y) { return tap(x, y, 40); }

    /** One tap that starts after delayMs (lets a tap land between frames). */
    static boolean tapAfter(float x, float y, long delayMs, long pressMs) {
        TapAccessibility svc = instance;
        if (svc == null) return false;
        try {
            Path p = new Path();
            p.moveTo(cx(x), cy(y));
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, Math.max(0, delayMs), pressMs))
                    .build();
            return svc.dispatchGesture(g, null, null);
        } catch (RuntimeException e) { return false; }
    }

    /** A straight swipe from (x0,y0) to (x1,y1) over ms. */
    static boolean swipe(float x0, float y0, float x1, float y1, long ms) {
        TapAccessibility svc = instance;
        if (svc == null) return false;
        try {
            Path p = new Path();
            p.moveTo(cx(x0), cy(y0));
            p.lineTo(cx(x1), cy(y1));
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(10, ms)))
                    .build();
            return svc.dispatchGesture(g, null, null);
        } catch (RuntimeException e) { return false; }
    }

    /** Several swipes in one gesture, one after another: swipe k starts at k·gapMs and lasts ms. */
    static boolean swipeSeq(float[] x0, float[] y0, float[] x1, float[] y1, int n, long ms, long gapMs) {
        TapAccessibility svc = instance;
        if (svc == null || n <= 0) return false;
        try {
            GestureDescription.Builder b = new GestureDescription.Builder();
            for (int k = 0; k < n && k < 10; k++) {
                Path p = new Path();
                p.moveTo(cx(x0[k]), cy(y0[k]));
                p.lineTo(cx(x1[k]), cy(y1[k]));
                b.addStroke(new GestureDescription.StrokeDescription(p, k * gapMs, Math.max(10, ms)));
            }
            return svc.dispatchGesture(b.build(), null, null);
        } catch (RuntimeException e) { return false; }
    }

    /** Several swipes in one gesture (swipe k starts at k·everyMs and lasts ms). done runs on h when the system has finished with it. */
    static boolean swipes(float[] x0, float[] y0, float[] x1, float[] y1, int n, long ms, long everyMs, final Runnable done, android.os.Handler h) {
        TapAccessibility svc = instance;
        if (svc == null || n <= 0) return false;
        try {
            GestureDescription.Builder b = new GestureDescription.Builder();
            for (int k = 0; k < n && k < 10; k++) {
                Path p = new Path();
                p.moveTo(cx(x0[k]), cy(y0[k]));
                p.lineTo(cx(x1[k]), cy(y1[k]));
                b.addStroke(new GestureDescription.StrokeDescription(p, k * everyMs, ms));
            }
            return svc.dispatchGesture(b.build(), new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription g) { done.run(); }
                @Override public void onCancelled(GestureDescription g) { done.run(); }
            }, h);
        } catch (RuntimeException e) { return false; }
    }

    /** Several strokes in one gesture, each with its own start and length (at the same time = several fingers). First sideways, then up or down. */
    static boolean strokes(float[] x0, float[] y0, float[] x1, float[] y1, long[] at, long[] ms, int n) {
        TapAccessibility svc = instance;
        if (svc == null || n <= 0) return false;
        try {
            GestureDescription.Builder b = new GestureDescription.Builder();
            for (int k = 0; k < n && k < GestureDescription.getMaxStrokeCount(); k++) {
                Path p = new Path();
                p.moveTo(cx(x0[k]), cy(y0[k]));
                if (x0[k] != x1[k]) p.lineTo(cx(x1[k]), cy(y0[k]));
                if (y0[k] != y1[k]) p.lineTo(cx(x1[k]), cy(y1[k]));
                b.addStroke(new GestureDescription.StrokeDescription(p, Math.max(0, at[k]), Math.max(1, ms[k])));
            }
            return svc.dispatchGesture(b.build(), null, null);
        } catch (RuntimeException e) { return false; }
    }

    /** Shorter presses register sooner in games that react when the finger lifts. */
    static boolean tap(float x, float y, long pressMs) {
        if (instance == null) return false;
        try {
            Path p = new Path();
            p.moveTo(cx(x), cy(y));
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, pressMs))
                    .build();
            return instance.dispatchGesture(g, null, null);
        } catch (Throwable t) { return false; }
    }

    // ---------- press and hold (for "hold to ..." games) ----------
    private static GestureDescription.StrokeDescription held;
    private static float heldX, heldY;
    private static int holdGen = 0;

    static synchronized boolean isHeld() { return held != null; }

    /** Puts a finger down and keeps it there until {@link #release()} (a stroke that "will continue"). */
    /** Keeps a point on the screen (a gesture with a negative coordinate throws). */
    static float cx(float x) {
        int w = 10000;
        try { if (instance != null) w = instance.getResources().getDisplayMetrics().widthPixels; } catch (Throwable ignored) { }
        return Math.max(1f, Math.min(Math.max(2, w) - 2f, x));
    }
    static float cy(float y) { return Math.max(1f, y); }

    static synchronized boolean press(float x, float y) {
        if (instance == null) return false;
        if (held != null) return true;
        x = cx(x); y = cy(y);
        Path p = new Path();
        p.moveTo(x, y);
        final GestureDescription.StrokeDescription s;
        try { s = new GestureDescription.StrokeDescription(p, 0, 8, true); }
        catch (Throwable t) { return false; }
        final int gen = ++holdGen;
        held = s; heldX = x; heldY = y;
        boolean ok;
        try { ok = instance.dispatchGesture(new GestureDescription.Builder().addStroke(s).build(),
                new GestureResultCallback() {
                    @Override public void onCancelled(GestureDescription g) {
                        synchronized (TapAccessibility.class) { if (holdGen == gen && held == s) held = null; }
                    }
                }, null); }
        catch (Throwable t) { ok = false; }
        if (!ok) held = null;
        return ok;
    }

    /** Slides the held finger to (x,y) over ms milliseconds, keeping it down. */
    static synchronized boolean moveTo(float x, float y, long ms) {
        if (instance == null || held == null) return false;
        x = cx(x); y = cy(y);
        Path p = new Path();
        p.moveTo(heldX, heldY);
        p.lineTo(x, y);
        GestureDescription.StrokeDescription s;
        try { s = held.continueStroke(p, 0, Math.max(1, ms), true); }
        catch (Throwable t) { return false; }
        held = s; heldX = x; heldY = y;
        try { return instance.dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), null, null); }
        catch (Throwable t) { return false; }
    }

    /** Like {@link #moveTo}, for a finger that is steered all the time: notices when the system has taken the finger away (then {@link #isHeld} is false and it has to be put down again). */
    static synchronized boolean slide(float x, float y, long ms) {
        if (instance == null || held == null) return false;
        x = cx(x); y = cy(y);
        Path p = new Path();
        p.moveTo(heldX, heldY);
        p.lineTo(x, y);
        final GestureDescription.StrokeDescription s;
        try { s = held.continueStroke(p, 0, Math.max(1, ms), true); }
        catch (Throwable t) { held = null; return false; }
        held = s; heldX = x; heldY = y;
        boolean ok;
        try { ok = instance.dispatchGesture(new GestureDescription.Builder().addStroke(s).build(),
                new GestureResultCallback() {
                    @Override public void onCancelled(GestureDescription g) {
                        synchronized (TapAccessibility.class) { if (held == s) { held = null; holdGen++; } }
                    }
                }, null); }
        catch (Throwable t) { ok = false; }
        if (!ok) held = null;
        return ok;
    }

    /** Pulls from (x0,y0) to (x1,y1) in a few milliseconds, waits there and lifts the finger: two gestures, the second carries on the first. */
    static boolean pull(float x0, float y0, float x1, float y1, long ms) {
        TapAccessibility svc = instance;
        if (svc == null) return false;
        x0 = Math.round(cx(x0)); y0 = Math.round(cy(y0)); x1 = Math.round(cx(x1)); y1 = Math.round(cy(y1));
        try {
            Path p = new Path(); p.moveTo(x0, y0); p.lineTo(x1, y1);
            GestureDescription.StrokeDescription a = new GestureDescription.StrokeDescription(p, 0, 6, true);
            Path q = new Path(); q.moveTo(x1, y1);
            GestureDescription.StrokeDescription b = a.continueStroke(q, 0, Math.max(2, ms - 6), false);
            boolean ok = svc.dispatchGesture(new GestureDescription.Builder().addStroke(a).build(), null, null);
            return svc.dispatchGesture(new GestureDescription.Builder().addStroke(b).build(), null, null) && ok;
        } catch (Throwable t) { return false; }
    }

    private static int hopFails = 0;
    static boolean hopsWork() { return hopFails < 2; }
    /** Lifts the held finger and puts it down again at (x,y) two milliseconds later, in one gesture (as two gestures the second would cut off the first). */
    static synchronized boolean hop(float x, float y) {
        if (instance == null) return false;
        if (held == null) return press(x, y);
        x = cx(x); y = cy(y);
        Path up = new Path(); up.moveTo(heldX, heldY);
        Path down = new Path(); down.moveTo(x, y);
        final GestureDescription.StrokeDescription a, s;
        try { a = held.continueStroke(up, 0, 1, false); s = new GestureDescription.StrokeDescription(down, 2, 8, true); }
        catch (Throwable t) { hopFails++; return release(); }
        final int gen = ++holdGen;
        held = s; heldX = x; heldY = y;
        boolean ok;
        try { ok = instance.dispatchGesture(new GestureDescription.Builder().addStroke(a).addStroke(s).build(),
                new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription g) { hopFails = 0; }
                    @Override public void onCancelled(GestureDescription g) {
                        synchronized (TapAccessibility.class) { if (holdGen == gen && held == s) { held = null; hopFails++; } }
                    }
                }, null); }
        catch (Throwable t) { ok = false; }
        if (!ok) { held = null; hopFails++; }
        return ok;
    }

    /** Lifts the finger put down by {@link #press}. */
    static synchronized boolean release() {
        if (instance == null || held == null) { held = null; return false; }
        Path p = new Path();
        p.moveTo(heldX, heldY);
        GestureDescription.StrokeDescription s;
        try { s = held.continueStroke(p, 0, 1, false); }
        catch (Throwable t) { held = null; return false; }
        held = null;
        holdGen++;
        try { return instance.dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), null, null); }
        catch (Throwable t) { return false; }
    }

    /** Several quick taps in one gesture, one after another (gapMs apart), so none cancels another. */
    static boolean tapSeq(float[] xs, float[] ys, int n, long pressMs, long gapMs) {
        if (instance == null || n <= 0) return false;
        GestureDescription.Builder b = new GestureDescription.Builder();
        for (int i = 0; i < n; i++) {
            Path p = new Path();
            p.moveTo(xs[i], ys[i]);
            b.addStroke(new GestureDescription.StrokeDescription(p, i * gapMs, pressMs));
        }
        return instance.dispatchGesture(b.build(), null, null);
    }

    /** Taps in the same place at the given times (seconds of System.nanoTime), all in one gesture. It takes the place of the gesture before: taps of that one that have not begun are dropped. */
    static boolean tapsAt(float x, float y, double[] at, int n, long pressMs) {
        TapAccessibility svc = instance;
        if (svc == null || n <= 0) return false;
        try {
            GestureDescription.Builder b = new GestureDescription.Builder(); double now = System.nanoTime() / 1e9; long next = 0;
            for (int k = 0; k < n && k < GestureDescription.getMaxStrokeCount(); k++) {
                Path p = new Path(); p.moveTo(cx(x), cy(y)); long ms = Math.max(next, Math.round((at[k] - now) * 1000)); next = ms + pressMs + 2;
                b.addStroke(new GestureDescription.StrokeDescription(p, ms, pressMs));
            }
            return svc.dispatchGesture(b.build(), null, null);
        } catch (RuntimeException e) { return false; }
    }

    interface Done { void done(boolean whole); }
    /** Several taps in one gesture: the first one after firstMs, then one every everyMs. done runs on h when the system is through with them (whole: none was cut off). */
    static boolean taps(float[] xs, float[] ys, int n, long firstMs, long everyMs, long pressMs, final Done done, android.os.Handler h) {
        TapAccessibility svc = instance;
        if (svc == null || n <= 0) return false;
        try {
            GestureDescription.Builder b = new GestureDescription.Builder();
            for (int k = 0; k < n && k < GestureDescription.getMaxStrokeCount(); k++) {
                Path p = new Path(); p.moveTo(cx(xs[k]), cy(ys[k]));
                b.addStroke(new GestureDescription.StrokeDescription(p, Math.max(0, firstMs) + k * everyMs, Math.max(1, pressMs)));
            }
            return svc.dispatchGesture(b.build(), new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription g) { done.done(true); }
                @Override public void onCancelled(GestureDescription g) { done.done(false); }
            }, h);
        } catch (RuntimeException e) { return false; }
    }
}
