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

    /** Shorter presses register sooner in games that react when the finger lifts. */
    static boolean tap(float x, float y, long pressMs) {
        if (instance == null) return false;
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, pressMs))
                .build();
        return instance.dispatchGesture(g, null, null);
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
}
