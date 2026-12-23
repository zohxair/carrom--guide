package com.zohxair.autotapper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Plays ZigZag (v15.1): plans the next corners from every frame and times each tap to the millisecond so the ball
 * turns in the middle of the corner tile; logic in {@link ZigBrain}.
 * Nothing is drawn over the game except the small control panel, because the screen capture would see it.
 * Calibrated from a screen recording of the PlayUs ZigZag game (1080x2340).
 */
public class ZigService extends Service {
    private static final int SCALE = 2;            // capture at half resolution
    private static final long PRESS_MS = 20;

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status, adjLabel;
    private Button runBtn;

    private int realW, realH;
    private volatile boolean running = false;
    private volatile int adjust = 0;               // ms the player nudged the timing (+ = later)

    private android.content.SharedPreferences prefs;
    private int taps = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        prefs = getSharedPreferences("zig", MODE_PRIVATE);
        brain.lat = prefs.getFloat("lat2", 0.075f);
        brain.bias = prefs.getFloat("bias2", 0f);
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels;
        realH = m.heightPixels;
        buildOverlay();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        thread = new HandlerThread("zig");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(ZigService.this::stopSelf); }
        }, bg);

        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("zigbot", w, h, m.densityDpi / SCALE,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    // ---------- vision + play: see ZigBrain ----------
    private ByteBuffer buf;
    private int rs, ps;
    private final ZigBrain brain = new ZigBrain() {
        @Override int px(int x, int y) {
            int o = y * rs + x * ps;
            return ((buf.get(o) & 0xff) << 16) | ((buf.get(o + 1) & 0xff) << 8) | (buf.get(o + 2) & 0xff);
        }
    };
    private long lastSave = 0;

    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            Image.Plane plane = img.getPlanes()[0];
            buf = plane.getBuffer();
            rs = plane.getRowStride();
            ps = plane.getPixelStride();
            brain.w = img.getWidth(); brain.h = img.getHeight();
            long nowNs = System.nanoTime(), ftNs = img.getTimestamp();
            if (Math.abs(nowNs - ftNs) > 500_000_000L) ftNs = nowNs - 8_000_000L;
            int n = brain.onFrame(ftNs / 1e9, nowNs / 1e9);
            for (int i = 0; i < n; i++) {
                long d = Math.round(brain.out[i] * 1000);
                boolean ok = TapAccessibility.tapAfter(realW / 2f, realH * 0.75f, d, PRESS_MS);
                taps++;
                if (!ok) main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
            }
            if (nowNs - lastSave > 5_000_000_000L && brain.fixes > 0) {
                lastSave = nowNs;
                prefs.edit().putFloat("lat2", brain.lat).putFloat("bias2", brain.bias).apply();
            }
            post(brain.state + " · turns " + brain.turns);
        } finally {
            img.close();
        }
    }

    private long lastUi = 0;
    private void post(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 80) return;
        lastUi = now;
        main.post(() -> status.setText(msg));
    }

    // ---------- UI ----------
    private void buildOverlay() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(230, 120, 120, 135));   // not dark: must never look like the black ball
        int pad = (int) (6 * density);
        panel.setPadding(pad, pad, pad, pad);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView handle = new TextView(this);
        handle.setText(" ≡ ");
        handle.setTextColor(Color.WHITE);
        handle.setTextSize(22);
        row.addView(handle);
        runBtn = button("START ZIGZAG");
        runBtn.setTextSize(18);
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        Button earlier = button("EARLIER");
        adjLabel = new TextView(this);
        adjLabel.setTextColor(Color.WHITE);
        Button later = button("LATER");
        row2.addView(earlier); row2.addView(adjLabel); row2.addView(later);
        panel.addView(row2);

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setText("v" + BuildConfig.VERSION_NAME + " · Open ZigZag, tap START, then start the round");
        panel.addView(status);
        updateAdj();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START ZIGZAG");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { brain.reset(); taps = 0; }
            else status.setText("Stopped");
        });
        earlier.setOnClickListener(v -> { adjust -= 5; brain.bias -= 0.005f; updateAdj(); });
        later.setOnClickListener(v -> { adjust += 5; brain.bias += 0.005f; updateAdj(); });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (30 * density);
        wm.addView(panel, panelLp);

        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    panelLp.x = ox + (int) (e.getRawX() - sx);
                    panelLp.y = oy + (int) (e.getRawY() - sy);
                    wm.updateViewLayout(panel, panelLp);
                }
                return true;
            }
        });
    }

    private void updateAdj() { adjLabel.setText(" " + (adjust > 0 ? "+" : "") + adjust + "ms "); }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int p = (int) (8 * density);
        b.setPadding(p, 0, p, 0);
        return b;
    }

    private void startAsForeground() {
        String ch = "zig";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "ZigZag Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("ZigZag Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(3, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
