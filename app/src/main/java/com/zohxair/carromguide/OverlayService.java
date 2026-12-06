package com.zohxair.carromguide;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;

public class OverlayService extends Service {
    private WindowManager wm;
    private GuideView guide;
    private LinearLayout panel;
    private WindowManager.LayoutParams guideLp, panelLp;
    private boolean editing = true;
    private float density;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        startAsForeground();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;

        guide = new GuideView(this);
        guideLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        guideLp.gravity = Gravity.TOP | Gravity.START;
        wm.addView(guide, guideLp);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setBackgroundColor(Color.argb(200, 20, 20, 20));
        Button mode = makeButton("LOCK");
        Button hide = makeButton("HIDE");
        Button close = makeButton("X");
        panel.addView(mode); panel.addView(hide); panel.addView(close);

        mode.setOnClickListener(v -> {
            editing = !editing;
            mode.setText(editing ? "LOCK" : "EDIT");
            if (editing) guideLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else guideLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            guide.editing = editing;
            wm.updateViewLayout(guide, guideLp);
            guide.invalidate();
        });
        hide.setOnClickListener(v -> {
            boolean visible = guide.getVisibility() == View.VISIBLE;
            guide.setVisibility(visible ? View.GONE : View.VISIBLE);
            hide.setText(visible ? "SHOW" : "HIDE");
        });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (80 * density);
        wm.addView(panel, panelLp);
    }

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int p = (int) (10 * density);
        b.setPadding(p, 0, p, 0);
        // long-press-and-drag on any button moves the panel
        b.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y; moved = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                        if (Math.abs(dx) + Math.abs(dy) > 20 * density) moved = true;
                        if (moved) {
                            panelLp.x = ox + (int) dx; panelLp.y = oy + (int) dy;
                            wm.updateViewLayout(panel, panelLp);
                            return true;
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                        if (moved) return true;
                        break;
                }
                return false;
            }
        });
        return b;
    }

    private void startAsForeground() {
        String ch = "guide";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Carrom Guide", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Carrom Guide is running")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    @Override
    public void onDestroy() {
        if (guide != null) wm.removeView(guide);
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }

    /** Draws the board outline, striker, aim line and up to 4 rebounds off the board edges. */
    static class GuideView extends View {
        boolean editing = true;
        float left, top, right, bottom;   // board playing area
        float sx, sy;                     // striker centre
        float ax, ay;                     // aim direction (unit vector)
        private int dragging = 0;         // 0 aim, 1 striker, 2 top-left, 3 bottom-right
        private final float d;
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bounce = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint board = new Paint(Paint.ANTI_ALIAS_FLAG);

        GuideView(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            DisplayMetrics m = c.getResources().getDisplayMetrics();
            float w = m.widthPixels, h = m.heightPixels;
            float size = w * 0.9f;
            left = (w - size) / 2; right = left + size;
            top = (h - size) / 2; bottom = top + size;
            sx = w / 2; sy = bottom - size * 0.13f;
            ax = 0; ay = -1;

            line.setColor(Color.argb(230, 0, 255, 120));
            line.setStrokeWidth(2.5f * d);
            bounce.setColor(Color.argb(200, 255, 220, 0));
            bounce.setStrokeWidth(2f * d);
            handle.setStyle(Paint.Style.STROKE);
            handle.setStrokeWidth(2f * d);
            board.setStyle(Paint.Style.STROKE);
            board.setStrokeWidth(1.5f * d);
            board.setColor(Color.argb(150, 255, 255, 255));
        }

        @Override
        protected void onDraw(Canvas c) {
            if (editing) c.drawRect(left, top, right, bottom, board);

            float x = sx, y = sy, dx = ax, dy = ay;
            for (int seg = 0; seg < 5; seg++) {
                float tx = dx > 0 ? (right - x) / dx : dx < 0 ? (left - x) / dx : Float.MAX_VALUE;
                float ty = dy > 0 ? (bottom - y) / dy : dy < 0 ? (top - y) / dy : Float.MAX_VALUE;
                float t = Math.min(tx, ty);
                if (t <= 0 || t == Float.MAX_VALUE) break;
                float nx = x + dx * t, ny = y + dy * t;
                c.drawLine(x, y, nx, ny, seg == 0 ? line : bounce);
                if (tx <= ty) dx = -dx;
                if (ty <= tx) dy = -dy;
                x = nx; y = ny;
            }

            float r = 14 * d;
            handle.setColor(Color.WHITE);
            c.drawCircle(sx, sy, r, handle);
            if (editing) {
                handle.setColor(Color.CYAN);
                c.drawCircle(left, top, r, handle);
                c.drawCircle(right, bottom, r, handle);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            float grab = 30 * d;
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                if (near(x, y, left, top, grab)) dragging = 2;
                else if (near(x, y, right, bottom, grab)) dragging = 3;
                else if (near(x, y, sx, sy, grab)) dragging = 1;
                else dragging = 0;
            }
            switch (dragging) {
                case 1: sx = x; sy = y; break;
                case 2: left = Math.min(x, right - grab); top = Math.min(y, bottom - grab); break;
                case 3: right = Math.max(x, left + grab); bottom = Math.max(y, top + grab); break;
                default:
                    float vx = x - sx, vy = y - sy;
                    float len = (float) Math.hypot(vx, vy);
                    if (len > 10 * d) { ax = vx / len; ay = vy / len; }
            }
            invalidate();
            return true;
        }

        private static boolean near(float x, float y, float px, float py, float r) {
            return Math.hypot(x - px, y - py) < r;
        }
    }
}
