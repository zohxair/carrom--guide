package com.zohxair.autotapper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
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
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

/**
 * Plays "Tower Stack". The camera keeps the tower's top corner in one place; each new block appears at the
 * top-left or top-right and slides straight toward it. The block's top corner is always the highest thing
 * on screen, so the bot tracks that corner, predicts the exact moment it is directly above the tower's top
 * corner, and taps early by the phone's touch delay. After each drop it sees where the block actually
 * stopped and learns the delay (median of recent drops, saved).
 * Nothing is drawn over the game except the small control panel, because the screen capture would see it.
 */
public class TowerService extends Service {
    private static final int SCALE = 2;

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread, tapThread;
    private Handler tapHandler;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status, delayLabel;
    private Button runBtn;
    private SharedPreferences prefs;

    private int realW, realH;
    private volatile int panL = -1, panT = -1, panR = -1, panB = -1;   // our panel, capture px (never treat it as a block)
    private volatile boolean running = false;
    private volatile float delay = 0.060f;      // learned: our tap -> game drops the block, seconds
    private volatile float trim = 0f;           // manual EARLIER/LATER

    // background colour per row (the backdrop is a vertical gradient)
    private int[] bg = null;

    // tracking (capture thread)
    private final long[] hT = new long[20];
    private final float[] hX = new float[20];
    private int hn = 0;
    private float prevBx = -1;
    private float towerX = -1;                  // tower's top corner x for the current block
    private boolean dropped = false;            // already tapped for the current block
    private volatile long tapAt = 0;
    private long firedAt = 0;
    private float firedV = 0;
    private float stopPrev = -1;
    private int drops = 0;
    private String lastErr = "";
    private final float[] latHist = new float[15];
    private int latN = 0, latPos = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("tower", MODE_PRIVATE);
        if (prefs.getInt("v", 0) < 2) prefs.edit().clear().putInt("v", 2).apply();   // forget values learned while the panel bug was there
        delay = prefs.getFloat("delay", 0.060f);
        trim = prefs.getFloat("trim", 0f);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels;
        realH = m.heightPixels;
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("tower");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        tapThread = new HandlerThread("towerTap", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(TowerService.this::stopSelf); }
        }, bgH);
        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("towerbot", w, h, m.densityDpi / SCALE,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bgH);
        return START_NOT_STICKY;
    }

    // ---------- pixels ----------
    private ByteBuffer buf;
    private int rs, ps;
    private int px(int x, int y) {
        int o = y * rs + x * ps;
        return ((buf.get(o) & 0xff) << 16) | ((buf.get(o + 1) & 0xff) << 8) | (buf.get(o + 2) & 0xff);
    }
    private static int dist(int a, int b) {
        return Math.abs((a >> 16 & 0xff) - (b >> 16 & 0xff)) + Math.abs((a >> 8 & 0xff) - (b >> 8 & 0xff)) + Math.abs((a & 0xff) - (b & 0xff));
    }
    private static boolean isWhite(int c) {     // score digits
        return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) > 200 && (c & 0xff) > 200;
    }
    private boolean isObj(int x, int y) {
        int c = px(x, y);
        return !isWhite(c) && dist(c, bg[y]) > 45;
    }

    /** Learn the backdrop colour of each row from the screen edges (where they agree). */
    private void updateBackground(int w, int h) {
        if (bg == null) { bg = new int[h]; Arrays.fill(bg, -1); }
        for (int y = 0; y < h; y++) {
            int l = px(1, y), r = px(w - 2, y);
            if (dist(l, r) < 25) bg[y] = l;
            else if (bg[y] == -1) bg[y] = dist(l, 0x4b3f9a) < dist(r, 0x4b3f9a) ? l : r;
        }
    }

    // ---------- main loop ----------
    private final int[] ytop = new int[4096];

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
            long now = System.nanoTime();
            long ft = img.getTimestamp();
            if (Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            updateBackground(w, h);

            // highest object pixel in each column
            // new blocks appear high up at the sides; the score sits in the middle above 31% height
            int y0 = (int) (h * 0.20f), y1 = (int) (h * 0.95f), yScore = (int) (h * 0.31f);
            int sL = (int) (w * 0.22f), sR = (int) (w * 0.78f);
            int minY = Integer.MAX_VALUE;
            for (int x = 3; x < w - 3; x++) {
                int yt = Integer.MAX_VALUE;
                int ys = (x > sL && x < sR) ? yScore : y0;
                boolean underPanel = x >= panL && x <= panR;
                for (int y = ys; y < y1; y++) {
                    if (underPanel && y >= panT && y <= panB) continue;
                    if (isObj(x, y)) { yt = y; break; }
                }
                ytop[x] = yt;
                if (yt < minY) minY = yt;
            }
            if (minY == Integer.MAX_VALUE) { post("Can't see the tower"); return; }
            float bx = peakX(w, minY, -1, 0);

            // a new block appeared: the highest point jumped sideways
            if (prevBx >= 0 && Math.abs(bx - prevBx) > w * 0.25f) newBlock(w, bx);
            prevBx = bx;
            if (towerX < 0) {
                if (Math.abs(bx - w / 2f) > w * 0.3f) newBlock(w, bx);
                else { post("Waiting for a block to appear"); return; }
            }

            // after our drop: where did the block stop? learn the delay from it
            if (dropped && firedAt != 0 && now - firedAt > 40_000_000L) {
                if (stopPrev >= 0 && Math.abs(bx - stopPrev) < 0.6f) {
                    float errPx = bx - towerX;
                    float errT = errPx / firedV;                 // + = dropped late
                    float lat = delay + trim + errT;
                    if (Math.abs(errT) < 0.12f && lat > 0 && lat < 0.3f) learn(lat - trim);
                    lastErr = String.format(Locale.US, " · last %+.0f px", errPx * SCALE);
                    firedAt = 0;
                    main.post(this::updateDelay);
                }
                stopPrev = bx;
                if (now - firedAt > 600_000_000L) firedAt = 0;
            }
            if (dropped || tapAt != 0) { post("Drops " + drops + lastErr); return; }

            // track the block's corner and predict when it is above the tower's corner
            if (hn >= 2) {                     // it turned round at the end of its slide: start a fresh fit
                float d1 = hX[hn - 1] - hX[hn - 2], d2 = bx - hX[hn - 1];
                if (Math.abs(d2) > 0.5f && Math.abs(d1) > 0.5f && Math.signum(d1) != Math.signum(d2)) hn = 0;
            }
            if (hn >= 1 && Math.abs(bx - hX[hn - 1]) < 0.3f) hn = 0;   // not moving yet (appearing)
            if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hX, 1, hX, 0, hn - 1); hn--; }
            hT[hn] = ft; hX[hn] = bx; hn++;
            if (hn < 4) { post("Tracking · drops " + drops + lastErr); return; }
            double mt = 0, mx = 0;
            for (int i = 0; i < hn; i++) { mt += (hT[i] - hT[0]) / 1e9; mx += hX[i]; }
            mt /= hn; mx /= hn;
            double num = 0, den = 0;
            for (int i = 0; i < hn; i++) { double du = (hT[i] - hT[0]) / 1e9 - mt; num += du * (hX[i] - mx); den += du * du; }
            if (den <= 0) return;
            float v = (float) (num / den);
            if (Math.abs(v) < 5) return;
            float xNow = (float) (mx + v * ((hT[hn - 1] - hT[0]) / 1e9 - mt));
            float dt = (towerX - xNow) / v;
            if (dt < -0.02f) { hn = 0; post("Missed it, waiting for it to come back"); return; }   // already past
            long hitAt = hT[hn - 1] + (long) (dt * 1e9);
            long fireAt = hitAt - (long) ((delay + trim) * 1e9);
            long until = fireAt - now;
            if (until < 35_000_000L) {
                tapAt = Math.max(fireAt, now);
                firedV = v;
                dropped = true;
                tapHandler.post(this::fireTap);
            }
            post(String.format(Locale.US, "Drops %d · speed %.0f%s", drops, Math.abs(v) * SCALE, lastErr));
        } finally {
            img.close();
        }
    }

    /** x of the highest point among columns within 1px of level, optionally away from column 'avoid'. */
    private float peakX(int w, int level, float avoid, float minGap) {
        float sum = 0; int n = 0;
        for (int x = 3; x < w - 3; x++) {
            if (avoid >= 0 && Math.abs(x - avoid) <= minGap) continue;
            if (ytop[x] <= level + 1) { sum += x; n++; }
        }
        return n > 0 ? sum / n : -1;
    }

    /** A block just appeared at bx: the tower's top corner is the highest point well away from it. */
    private void newBlock(int w, float bx) {
        float gap = w * 0.25f;
        int best = Integer.MAX_VALUE;
        for (int x = 3; x < w - 3; x++) if (Math.abs(x - bx) > gap && ytop[x] < best) best = ytop[x];
        if (best == Integer.MAX_VALUE) return;
        towerX = peakX(w, best, bx, gap);
        hn = 0;
        dropped = false;
        tapAt = 0;
    }

    private void fireTap() {
        long at = tapAt;
        if (at == 0) return;
        long wait;
        while ((wait = at - System.nanoTime()) > 2_000_000L) LockSupport.parkNanos(wait - 1_500_000L);
        while (System.nanoTime() < at) { }
        firedAt = System.nanoTime();
        boolean ok = TapAccessibility.tap(realW / 2f, realH * 0.85f);
        if (!ok) main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
        else drops++;
        stopPrev = -1;
        tapAt = 0;
    }

    private void learn(float lat) {
        latHist[latPos] = lat;
        latPos = (latPos + 1) % latHist.length;
        latN = Math.min(latN + 1, latHist.length);
        float[] c = Arrays.copyOf(latHist, latN);
        Arrays.sort(c);
        float med = c[latN / 2];
        delay = clamp(latN < 3 ? 0.5f * delay + 0.5f * med : med, 0f, 0.25f);
        prefs.edit().putFloat("delay", delay).apply();
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    private long lastUi = 0;
    private void post(String msg) {
        long t = SystemClock.uptimeMillis();
        if (t - lastUi < 120) return;
        lastUi = t;
        main.post(() -> { if (!status.getText().toString().startsWith("Tap FAILED")) status.setText(msg); });
    }

    // ---------- UI ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(230, 40, 40, 40));
        int pad = (int) (6 * density);
        panel.setPadding(pad, pad, pad, pad);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView handle = new TextView(this);
        handle.setText(" ≡ ");
        handle.setTextColor(Color.LTGRAY);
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
        delayLabel = new TextView(this);
        delayLabel.setTextColor(Color.LTGRAY);
        Button later = button("LATER");
        row2.addView(earlier); row2.addView(delayLabel); row2.addView(later);
        panel.addView(row2);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setText("Open Tower Stack, tap START, then start the round");
        status.setMaxWidth((int) (260 * density));
        panel.addView(status);
        updateDelay();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { towerX = -1; prevBx = -1; hn = 0; dropped = false; tapAt = 0; drops = 0; lastErr = ""; firedAt = 0; }
            else status.setText("Stopped");
        });
        earlier.setOnClickListener(v -> { trim = clamp(trim + 0.002f, -0.05f, 0.05f); prefs.edit().putFloat("trim", trim).apply(); updateDelay(); });
        later.setOnClickListener(v -> { trim = clamp(trim - 0.002f, -0.05f, 0.05f); prefs.edit().putFloat("trim", trim).apply(); updateDelay(); });
        close.setOnClickListener(v -> stopSelf());
        delayLabel.setOnLongClickListener(v -> {
            latN = 0; latPos = 0; trim = 0; delay = 0.060f;
            prefs.edit().clear().apply();
            updateDelay();
            status.setText("Learning reset");
            return true;
        });

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.BOTTOM | Gravity.START;
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (24 * density);
        wm.addView(panel, panelLp);
        // keep the bot from ever mistaking its own panel for a block
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> updatePanelBounds());
        main.postDelayed(this::updatePanelBounds, 300);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    panelLp.x = ox + (int) (e.getRawX() - sx);
                    panelLp.y = oy - (int) (e.getRawY() - sy);   // gravity BOTTOM: y grows upwards
                    wm.updateViewLayout(panel, panelLp);
                    main.postDelayed(TowerService.this::updatePanelBounds, 50);
                }
                return true;
            }
        });
    }

    private void updatePanelBounds() {
        int[] loc = new int[2];
        panel.getLocationOnScreen(loc);
        int m = 4 * SCALE;
        panL = (loc[0] - m) / SCALE; panT = (loc[1] - m) / SCALE;
        panR = (loc[0] + panel.getWidth() + m) / SCALE; panB = (loc[1] + panel.getHeight() + m) / SCALE;
    }

    private void updateDelay() {
        delayLabel.setText(String.format(Locale.US, " %.0fms%s ", delay * 1000,
                trim != 0 ? String.format(Locale.US, " %+.0f", trim * 1000) : ""));
    }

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
        String ch = "tower";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Tower Stack Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Tower Stack Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(6, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(6, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        tapAt = 0;
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (tapThread != null) tapThread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
