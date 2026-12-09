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
}
