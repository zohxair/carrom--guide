package com.zohxair.autotapper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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

/**
 * Plays ZigZag: finds the black ball, measures how far the yellow path continues in the direction the
 * ball is rolling, and taps so the turn lands when the ball is in the corner tile.
 * Nothing is drawn over the game except the small control panel, because the screen capture would see it.
 * Calibrated from a screen recording of the PlayUs ZigZag game (1080x2340).
 */
public class ZigService extends Service {
    private static final int SCALE = 2;            // capture at half resolution
    // Rolling directions on screen near the ball (camera is fixed): measured from the path edges.
    private static final float RX = 0.906f, RY = -0.423f;   // rolling to the right (shallow)
    private static final float LX = -0.755f, LY = -0.656f;  // rolling to the left (steep)
    private static final float TURN_W = 0.0426f;   // turn when the edge ahead is this far from the ball centre (widths)
    private static final float PROBE_START_W = 0.028f;      // skip the ball itself
    private static final float LATENCY = 0.10f;    // screen frame -> game reacts to our tap, seconds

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
    private volatile int adjust = 0;               // capture px added to the turn distance (+ = turn earlier)

    // tracking (capture thread)
    private final float[] hT = new float[6], hX = new float[6];
    private int hn = 0;
    private long t0 = 0;
    private int dir = 0;                           // +1 right, -1 left, 0 unknown
    private float lastTapT = -9;
    private int expectDir = 0;
    private int taps = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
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

    // ---------- vision ----------
    private ByteBuffer buf;
    private int rs, ps;

    private int px(int x, int y) {
        int o = y * rs + x * ps;
        return ((buf.get(o) & 0xff) << 16) | ((buf.get(o + 1) & 0xff) << 8) | (buf.get(o + 2) & 0xff);
    }
    private static boolean isTop(int c) {          // lit top face of the path
        return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) > 170 && (c & 0xff) < 170;
    }
    private static boolean isBall(int c) {
        return (c >> 16 & 0xff) < 70 && (c >> 8 & 0xff) < 70 && (c & 0xff) < 80;
    }

    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            Image.Plane plane = img.getPlanes()[0];
            buf = plane.getBuffer();
            rs = plane.getRowStride();
            ps = plane.getPixelStride();
            int w = img.getWidth(), h = img.getHeight();
            if (t0 == 0) t0 = img.getTimestamp();
            float t = (img.getTimestamp() - t0) / 1e9f;

            // 1. ball: centroid of near-black pixels in the middle band of the screen
            long sx = 0, sy = 0; int n = 0;
            int y0 = (int) (h * 0.30f), y1 = (int) (h * 0.88f);
            for (int y = y0; y < y1; y += 2)
                for (int x = 4; x < w - 4; x += 2)
                    if (isBall(px(x, y))) { sx += x; sy += y; n++; }
            float expected = 0.00166f * w * w / 4f;          // ball area / sample spacing^2
            if (n < expected * 0.3f || n > expected * 4f) { hn = 0; post("Looking for the ball…", -1, 0, 0, 0); return; }
            float bx = (float) sx / n, by = (float) sy / n;

            // 2. which way it is rolling, and how fast
            if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hX, 1, hX, 0, hn - 1); hn--; }
            hT[hn] = t; hX[hn] = bx; hn++;
            if (hn < 3) { post("Tracking…", bx, by, 0, 0); return; }
            int k = Math.max(0, hn - 4);
            float dt = hT[hn - 1] - hT[k];
            if (dt <= 0) return;
            float vx = (hX[hn - 1] - hX[k]) / dt;
            int measured = vx > 0.03f * w ? 1 : (vx < -0.03f * w ? -1 : 0);

            boolean locked = t - lastTapT < LATENCY + 0.08f;
            if (!locked) {
                if (expectDir != 0 && measured != expectDir && t - lastTapT < 0.45f) {
                    post("Turning…", bx, by, 0, 0);
                    return;                                   // wait until the turn shows up
                }
                expectDir = 0;
                if (measured != 0) dir = measured;
            }
            if (dir == 0) { post("Waiting for the ball to move", bx, by, 0, 0); return; }

            // 3. how far the path continues ahead of the ball
            float dxr = dir > 0 ? RX : LX, dyr = dir > 0 ? RY : LY;
            int start = Math.round(w * PROBE_START_W), maxS = (int) (w * 0.45f);
            int s;
            for (s = start; s < maxS; s++) {
                int x = Math.round(bx + dxr * s), y = Math.round(by + dyr * s);
                if (x < 0 || y < 0 || x >= w || y >= h || !isTop(px(x, y))) break;
            }
            float speed = Math.abs(vx) / Math.abs(dxr);       // along the path, capture px/s
            float turnAt = w * TURN_W + adjust;

            // 4. tap so the turn lands when the edge is turnAt away
            if (!locked && expectDir == 0 && s - speed * LATENCY <= turnAt) {
                lastTapT = t;
                expectDir = -dir;
                dir = -dir;
                taps++;
                main.post(() -> TapAccessibility.tap(realW / 2f, realH * 0.75f));
            }
            post("Running · taps " + taps + " · path ahead " + s, bx, by, dxr * s, dyr * s);
        } finally {
            img.close();
        }
    }

    private long lastUi = 0;
    private void post(String msg, float bx, float by, float ex, float ey) {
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
        runBtn = button("START");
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
        status.setText("Open ZigZag, tap START, then start the round");
        panel.addView(status);
        updateAdj();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { hn = 0; t0 = 0; dir = 0; expectDir = 0; lastTapT = -9; taps = 0; }
            else status.setText("Stopped");
        });
        earlier.setOnClickListener(v -> { adjust = Math.min(40, adjust + 2); updateAdj(); });
        later.setOnClickListener(v -> { adjust = Math.max(-20, adjust - 2); updateAdj(); });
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

    private void updateAdj() { adjLabel.setText(" " + (adjust > 0 ? "+" : "") + adjust + " "); }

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
