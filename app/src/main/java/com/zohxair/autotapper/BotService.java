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
 * Plays the "bounce between spiked walls" game: finds the white block, looks at the wall it is
 * heading to, picks the gap between the red spikes and taps whenever the block falls below that gap.
 * Works on a half-resolution copy of the screen for speed.
 */
public class BotService extends Service {
    private static final int SCALE = 2;          // capture at 1/SCALE resolution
    private static final int STEP = 3;           // sample every STEP pixels when looking for the block
    private static final long COOLDOWN_MS = 170; // minimum time between taps

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status, offsetLabel;
    private Button runBtn;
    private DebugView debug;

    private int realW, realH;                 // real screen size
    private volatile boolean running = false;
    private volatile int offset = 24;         // capture px: tap when block is this far below the target (bigger = flies lower)
    private int top = -1, bottom = -1;        // red limit lines (capture px)

    // tracking state (capture thread)
    private float prevX = -1, prevY = -1;
    private long prevT = 0;
    private float vyS = 0;                      // smoothed vertical speed (capture px/s, + = falling)
    private int dir = 1;                       // +1 heading right, -1 heading left
    private long lastTap = 0;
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

        thread = new HandlerThread("bot");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(BotService.this::stopSelf); }
        }, bg);

        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("spikebot", w, h, m.densityDpi / SCALE,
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
    private static boolean isRed(int c) {
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return r > 170 && g < 130 && b < 130;
    }
    private static boolean isWhite(int c) {
        return (c >> 16 & 0xff) > 235 && (c >> 8 & 0xff) > 235 && (c & 0xff) > 235;
    }

    private void findLimits(int w, int h) {
        int x = w / 5;
        top = -1; bottom = -1;
        for (int y = h / 8; y < h / 2; y++) if (isRed(px(x, y))) { top = y; break; }
        for (int y = h - 1; y > h / 2; y--) if (isRed(px(x, y))) { bottom = y; break; }
        if (top < 0) top = (int) (h * 0.245f);
        if (bottom < 0) bottom = (int) (h * 0.981f);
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
            long t = img.getTimestamp();
            if (top < 0) findLimits(w, h);

            // 1. find the block: centroid of white pixels inside the play area, skipping the score digits
            int y0 = top + 4, y1 = bottom - 4;
            int scoreBottom = top + (int) (h * 0.07f), scoreL = (int) (w * 0.28f), scoreR = (int) (w * 0.72f);
            long sx = 0, sy = 0; int n = 0, minY = Integer.MAX_VALUE, maxY = 0;
            for (int y = y0; y < y1; y += STEP) {
                boolean inScore = y < scoreBottom;
                for (int x = 6; x < w - 6; x += STEP) {
                    if (inScore && x > scoreL && x < scoreR) continue;
                    if (isWhite(px(x, y))) { sx += x; sy += y; n++; if (y < minY) minY = y; if (y > maxY) maxY = y; }
                }
            }
            int minSamples = (int) (w * w * 0.004f / (STEP * STEP));   // block is roughly 11% of screen width
            if (n < minSamples) { prevX = -1; vyS = 0; post("Looking for the block…", -1, -1, -1); return; }
            float bx = (float) sx / n, by = (float) sy / n;
            int half = (int) (w * 0.075f);   // block half-size incl. rotation (measured size jumps around with its trail)

            // 2. direction and vertical speed
            float vy = 0;
            if (prevX >= 0 && t > prevT) {
                float dt = (t - prevT) / 1e9f;
                float dx = bx - prevX;
                if (Math.abs(dx) > 1) dir = dx > 0 ? 1 : -1;
                vy = (by - prevY) / dt;
                vyS = 0.6f * vy + 0.4f * vyS;
            }
            vy = vyS;
            prevX = bx; prevY = by; prevT = t;

            // 3. spikes on the wall we're heading to -> safe gap
            int wallX = dir > 0 ? w - 3 : 2;
            int pad = half + (int) (h * 0.008f);
            int lo = top + pad, hi = bottom - pad - (int) (h * 0.03f);   // extra room above the bottom line
            int bestLo = lo, bestHi = hi; float bestScore = Float.MAX_VALUE;
            int gapStart = lo;
            boolean inSpike = false; int spikeStart = 0;
            int scanEnd = bottom - 4;   // skip the red limit lines themselves
            for (int y = top + 4; y <= scanEnd; y++) {
                boolean red = y < scanEnd && isRed(px(wallX, y));
                if (red && !inSpike) { inSpike = true; spikeStart = y; }
                if ((!red || y == scanEnd) && inSpike) {
                    inSpike = false;
                    int sLo = spikeStart - pad, sHi = y + pad;     // spike plus clearance
                    float sc = consider(gapStart, Math.min(sLo, hi), by);
                    if (sc < bestScore) { bestScore = sc; bestLo = gapStart; bestHi = Math.min(sLo, hi); }
                    gapStart = Math.max(gapStart, sHi);
                }
            }
            float sc = consider(gapStart, hi, by);
            if (sc < bestScore) { bestLo = gapStart; bestHi = hi; }
            float target = bestHi > bestLo ? (bestLo + bestHi) / 2f : (lo + hi) / 2f;

            // never let it sink near the bottom line or float into the top line
            float tapLine = Math.min(target + offset, hi);
            tapLine = Math.max(tapLine, lo + offset * 0.3f);

            // 4. tap, judging by where the block will be when the tap actually reaches the game
            final float lat = 0.13f;                         // capture + tap + game reaction, seconds
            float predY = by + vy * lat;
            float predBottom = maxY + vy * lat;              // block's lower edge (trail is above it while falling)
            boolean floorDanger = predBottom > bottom - h * 0.035f;
            long now = SystemClock.uptimeMillis();
            if ((predY > tapLine || floorDanger) && vy > -80 && now - lastTap > COOLDOWN_MS) {
                lastTap = now;
                taps++;
                main.post(() -> TapAccessibility.tap(realW / 2f, realH * 0.6f));
            }
            post("Running · taps " + taps, bx, by, target);
        } finally {
            img.close();
        }
    }

    /** Lower is better: distance from the block to the gap, with gaps too small to fit heavily penalised. */
    private float consider(int a, int b, float by) {
        if (b - a < 4) return Float.MAX_VALUE;
        float d = by < a ? a - by : by > b ? by - b : 0;
        if (b - a < offset * 1.5f) d += 10000;
        return d - (b - a) * 0.05f;
    }

    private long lastUi = 0;
    private void post(String s, float bx, float by, float target) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 100) return;
        lastUi = now;
        int d = dir;
        main.post(() -> {
            status.setText(s);
            debug.set(bx * SCALE, by * SCALE, target * SCALE, d);
        });
    }

    // ---------- UI ----------
    private void buildOverlay() {
        debug = new DebugView(this);
        WindowManager.LayoutParams dlp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        dlp.gravity = Gravity.TOP | Gravity.START;
        wm.addView(debug, dlp);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(220, 20, 20, 20));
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
        Button minus = button("▲");
        offsetLabel = new TextView(this);
        offsetLabel.setTextColor(Color.WHITE);
        Button plus = button("▼");
        Button close = button("X");
        row.addView(runBtn); row.addView(minus); row.addView(offsetLabel); row.addView(plus); row.addView(close);
        panel.addView(row);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setText("Start a game, then tap START");
        panel.addView(status);
        updateOffsetLabel();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            if (running) { top = -1; prevX = -1; vyS = 0; taps = 0; }
            else status.setText("Stopped");
        });
        // ▲ = fly higher (tap earlier), ▼ = fly lower (tap later)
        minus.setOnClickListener(v -> { offset = Math.max(0, offset - 8); updateOffsetLabel(); });
        plus.setOnClickListener(v -> { offset = Math.min(200, offset + 8); updateOffsetLabel(); });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (40 * density);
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

    private void updateOffsetLabel() { offsetLabel.setText(" " + offset + " "); }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int p = (int) (9 * density);
        b.setPadding(p, 0, p, 0);
        return b;
    }

    /** Cyan markers showing what the bot sees. Cyan is never mistaken for the white block or red spikes. */
    private class DebugView extends View {
        float bx = -1, by, target; int dir;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        DebugView(android.content.Context c) {
            super(c);
            p.setColor(Color.CYAN);
            p.setStrokeWidth(4 * density);
            p.setStyle(Paint.Style.STROKE);
        }
        void set(float bx, float by, float target, int dir) {
            this.bx = bx; this.by = by; this.target = target; this.dir = dir; invalidate();
        }
        @Override protected void onDraw(Canvas c) {
            if (bx < 0 || !running) return;
            int[] loc = new int[2];
            getLocationOnScreen(loc);   // convert screen coords to this view's coords
            float ox = -loc[0], oy = -loc[1];
            c.drawCircle(bx + ox, by + oy, 18 * density, p);
            float x0 = dir > 0 ? getWidth() - 90 * density : 0, x1 = x0 + 90 * density;
            c.drawLine(x0, target + oy, x1, target + oy, p);
        }
    }

    private void startAsForeground() {
        String ch = "bot";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Spike Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Spike Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(2, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (debug != null) wm.removeView(debug);
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
