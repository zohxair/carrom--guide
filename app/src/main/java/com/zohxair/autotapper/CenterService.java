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
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

/**
 * Plays "Center Hit": a white line bounces across a coloured bar and you tap when it is at the centre.
 * The bot tracks the line, predicts exactly when it will next cross the centre, and fires the tap early
 * by the phone's touch delay. After each tap it finds the white hit dot the game draws and learns the
 * delay (median of recent taps) and whether the game reads the line only on screen-refresh ticks;
 * if so it aims at the best tick. What it learns is saved.
 * Nothing is drawn over the game except the small control panel, because the screen capture would see it.
 */
public class CenterService extends Service {
    private static final int SCALE = 2;            // capture at half resolution

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private HandlerThread tapThread;
    private Handler tapHandler;

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status, delayLabel;
    private Button runBtn;
    private SharedPreferences prefs;

    private int realW, realH;
    private volatile boolean running = false;
    private volatile float delay = 0.060f;         // learned: seconds from our tap to the game reading the line
    private volatile float trim = 0f;              // manual EARLIER/LATER adjustment, seconds

    // layout (capture px), found when START is pressed
    private int barTop = -1, barBot, barL, barR, scanY;
    private float centreX, minX, maxX;
    private int centreVotes = 0;
    private float centreSum = 0;

    // line tracking (capture thread)
    private final long[] hT = new long[24];
    private final float[] hX = new float[24];
    private int hn = 0;
    private long ignoreUntil = 0;                  // ns: speed changes right after a tap
    private volatile long tapAt = 0;               // ns: scheduled tap time, 0 = none
    private int taps = 0;
    private String lastErr = "";

    // calibration after a tap
    private long checkFrom = 0, checkUntil = 0;
    private float tapDir = 0, tapSpeed = 0, dotBefore = -1;
    private long tapTc = 0;                        // ns: predicted centre crossing for the last tap
    private volatile long tapFired = 0;            // ns: when we actually sent it

    // learning: total delay (our send -> moment the game reads the line) and whether the game only
    // reads it on screen-refresh ticks ("grid"), and at which phase of the tick
    private final float[] latHist = new float[15], phHist = new float[15];
    private int histN = 0, histPos = 0;
    private float frameT = 1f / 60f;               // screen refresh period, s
    private final float[] dts = new float[30];
    private int dtN = 0, dtPos = 0;
    private long prevFt = 0, gridRef = 0;
    private boolean onGrid = false;
    private float gridPhase = 0;                   // s, offset of the game's tick from our capture ticks

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("center", MODE_PRIVATE);
        delay = prefs.getFloat("delay", 0.060f);
        onGrid = prefs.getBoolean("grid", false);
        trim = prefs.getFloat("trim", 0f);
        gridPhase = prefs.getFloat("phase", 0f);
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

        thread = new HandlerThread("center");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        tapThread = new HandlerThread("centerTap", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(CenterService.this::stopSelf); }
        }, bg);

        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("centerbot", w, h, m.densityDpi / SCALE,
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
    private static boolean isWhite(int c) {
        return (c >> 16 & 0xff) > 220 && (c >> 8 & 0xff) > 220 && (c & 0xff) > 220;
    }
    private static boolean isRed(int c) {
        return (c >> 16 & 0xff) > 190 && (c >> 8 & 0xff) < 100 && (c & 0xff) < 100;
    }

    /** Finds the bar: red ends on both sides, scanning down the left red end. */
    private boolean findBar(int w, int h) {
        int x = (int) (w * 0.14f);
        int top = -1, bot = -1;
        for (int y = (int) (h * 0.2f); y < (int) (h * 0.85f); y++) {
            if (isRed(px(x, y))) { if (top < 0) top = y; bot = y; }
            else if (top >= 0 && y - bot > 6) break;
        }
        if (top < 0 || bot - top < h * 0.04f) return false;
        int mid = (top + bot) / 2;
        int l = -1, r = -1;
        for (int i = 0; i < w; i++) if (isRed(px(i, mid))) { l = i; break; }
        for (int i = w - 1; i >= 0; i--) if (isRed(px(i, mid))) { r = i; break; }
        if (l < 0 || r - l < w * 0.5f) return false;
        barTop = top; barBot = bot; barL = l; barR = r;
        scanY = top - Math.max(3, (int) (h * 0.004f));   // the line pokes out above the bar; nothing else is white there
        centreX = (l + r) / 2f;
        centreVotes = 0; centreSum = 0;
        minX = l + 1; maxX = r - 5;                       // where the line bounces (refined as we watch)
        return true;
    }

    /** Thin static white marker inside the bar at the true centre. */
    private void voteCentre(float lineX) {
        int y = barTop + Math.max(2, (barBot - barTop) / 10);
        float guess = (barL + barR) / 2f;
        int from = (int) (guess - (barR - barL) * 0.05f), to = (int) (guess + (barR - barL) * 0.05f);
        int s = -1;
        for (int x = from; x <= to + 1; x++) {
            boolean wv = x <= to && isWhite(px(x, y));
            if (wv && s < 0) s = x;
            if (!wv && s >= 0) {
                float c = (s + x - 1) / 2f;
                if (Math.abs(c - lineX) > 10 && x - s <= 8) { centreSum += c; centreVotes++; }
                s = -1;
            }
        }
        if (centreVotes > 0) centreX = centreSum / centreVotes;
    }

    /** The latest-hit marker: a white dot in the middle of the bar (white there but not above it). */
    private float findDot() {
        int mid = (barTop + barBot) / 2, above = barTop + Math.max(2, (barBot - barTop) / 6);
        int lo = -1, hi = -1;
        for (int x = barL; x <= barR; x++) {
            if (isWhite(px(x, mid)) && !isWhite(px(x, above))) { if (lo < 0) lo = x; hi = x; }
        }
        if (lo < 0 || hi - lo > (barR - barL) * 0.08f) return -1;
        return (lo + hi) / 2f;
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
            long now = System.nanoTime();
            long ft = img.getTimestamp();                 // normally the same clock as System.nanoTime()
            if (Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;   // fall back if the clock differs

            if (prevFt != 0) {
                float d = (ft - prevFt) / 1e9f;
                if (d > 0.004f && d < 0.05f) { dts[dtPos] = d; dtPos = (dtPos + 1) % dts.length; dtN = Math.min(dtN + 1, dts.length); }
                if (dtN >= 10) {
                    float[] c = java.util.Arrays.copyOf(dts, dtN);
                    java.util.Arrays.sort(c);
                    frameT = c[dtN / 5];               // low percentile: ignores dropped frames
                }
            }
            prevFt = ft;
            gridRef = ft;

            if (barTop < 0 && !findBar(w, h)) { post("Can't see the bar yet (open the game screen)"); return; }

            // calibration: after a tap, read where the game says it landed
            if (checkUntil != 0 && now > checkFrom) {
                float dot = findDot();
                if (dot >= 0 && (dotBefore < 0 || Math.abs(dot - dotBefore) > 1.5f)) {
                    float errPx = dot - centreX;
                    float vh = tapDir * tapSpeed;                      // line velocity at the crossing
                    float errT = errPx / vh;                           // + = landed late
                    long tHit = tapTc + (long) (errT * 1e9);           // when the game read the line
                    float lat = (tHit - tapFired) / 1e9f;
                    if (lat > 0 && lat < 0.3f) learn(lat, tHit);
                    lastErr = String.format(Locale.US, " · last %+.0f px", errPx * SCALE);
                    checkUntil = 0;
                    main.post(this::updateDelay);
                } else if (now > checkUntil) checkUntil = 0;
            }

            // the line, just above the bar
            int s = -1; float lineX = -1;
            for (int x = barL - 4; x <= barR + 4 && x < w; x++) {
                boolean wv = x >= 0 && isWhite(px(x, scanY));
                if (wv && s < 0) s = x;
                if (!wv && s >= 0) { lineX = (s + x - 1) / 2f; break; }
            }
            if (lineX < 0) { hn = 0; post("Bar found, can't see the line · taps " + taps); return; }
            if (centreVotes < 30) voteCentre(lineX);
            minX = Math.min(minX, lineX);
            maxX = Math.max(maxX, lineX);

            if (tapAt != 0 || ft < ignoreUntil) { hn = 0; return; }

            // velocity from recent samples (drop history if it bounced)
            if (hn > 0) {
                float lastV = hn >= 2 ? hX[hn - 1] - hX[hn - 2] : 0;
                float nowV = lineX - hX[hn - 1];
                if (lastV != 0 && Math.signum(lastV) != Math.signum(nowV)) hn = 0;
            }
            if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hX, 1, hX, 0, hn - 1); hn--; }
            hT[hn] = ft; hX[hn] = lineX; hn++;
            if (hn < 3) { post("Tracking · taps " + taps); return; }
            // constant speed between bounces: least-squares fit over every sample since the last bounce/tap
            double mt = 0, mx = 0;
            for (int i = 0; i < hn; i++) { mt += (hT[i] - hT[0]) / 1e9; mx += hX[i]; }
            mt /= hn; mx /= hn;
            double num = 0, den = 0;
            for (int i = 0; i < hn; i++) { double du = (hT[i] - hT[0]) / 1e9 - mt; num += du * (hX[i] - mx); den += du * du; }
            if (den <= 0) return;
            float v = (float) (num / den);                                     // px/s, signed
            if (Math.abs(v) < 5) return;
            // position now from the fit (smoother than the last raw sample)
            lineX = (float) (mx + v * ((hT[hn - 1] - hT[0]) / 1e9 - mt));

            // time until the line is next at the centre (constant speed, bouncing at the ends)
            float x = lineX, dtc;
            float L = minX, R = maxX, C = centreX, sp = Math.abs(v);
            if (v > 0) dtc = x <= C ? (C - x) / sp : ((R - x) + (R - C)) / sp;
            else dtc = x >= C ? (x - C) / sp : ((x - L) + (C - L)) / sp;
            long hitAt = ft + (long) (dtc * 1e9);
            long target = hitAt;
            if (onGrid) {
                // the game reads the line on refresh ticks: aim for the tick closest to the centre crossing
                long T = (long) (frameT * 1e9), base = gridRef + (long) (gridPhase * 1e9);
                long k = Math.round((double) (hitAt - base) / T);
                target = base + k * T;
            }
            long fireAt = target - (long) ((delay + trim) * 1e9);
            long untilFire = fireAt - now;

            // commit when the next frame would be too late to improve the estimate
            if (untilFire > 0 && untilFire < 35_000_000L) {
                tapAt = fireAt;
                tapTc = hitAt;
                // direction the line will be moving when it crosses the centre
                if ((v > 0 && x <= C) || (v < 0 && x >= C)) tapDir = Math.signum(v); else tapDir = -Math.signum(v);
                tapSpeed = sp;
                dotBefore = findDot();
                tapHandler.post(this::fireTap);
            }
            post(String.format(Locale.US, "Running · taps %d · speed %.0f%s", taps, sp * SCALE, lastErr));
        } finally {
            img.close();
        }
    }

    /** Runs on a high-priority thread: sleeps until the exact moment, then taps. */
    private void fireTap() {
        long at = tapAt;
        if (at == 0) return;
        long wait;
        while ((wait = at - System.nanoTime()) > 2_000_000L) LockSupport.parkNanos(wait - 1_500_000L);
        while (System.nanoTime() < at) { /* spin the last ~2 ms for precision */ }
        tapFired = System.nanoTime();
        boolean ok = TapAccessibility.tap(realW / 2f, realH * 0.80f);
        long done = System.nanoTime();
        if (!ok) {
            tapAt = 0;
            main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
            lastUi = SystemClock.uptimeMillis() + 3000;   // keep the message visible
            return;
        }
        taps++;
        ignoreUntil = done + 120_000_000L;     // the game speeds up after a tap: re-measure
        checkFrom = done + 60_000_000L;
        checkUntil = done + 700_000_000L;
        tapAt = 0;
    }

    /**
     * lat = time from sending the tap to the moment the game read the line position.
     * If those moments always fall at the same phase of the screen refresh, the game works on refresh
     * ticks: then aim each tap half a tick before the best tick, so small touch-delay wobble can't move it.
     * Otherwise use the median delay directly.
     */
    private void learn(float lat, long tHit) {
        float T = frameT;
        float ph = (float) (((tHit - gridRef) / 1e9) % T);
        if (ph < 0) ph += T;
        latHist[histPos] = lat; phHist[histPos] = ph;
        histPos = (histPos + 1) % latHist.length;
        histN = Math.min(histN + 1, latHist.length);

        double cs = 0, sn = 0;
        for (int i = 0; i < histN; i++) { double a = 2 * Math.PI * phHist[i] / T; cs += Math.cos(a); sn += Math.sin(a); }
        double R = Math.hypot(cs, sn) / histN;                 // 1 = all at the same phase
        if (histN >= 5) onGrid = R > 0.85;                // until then keep what was saved last time
        if (onGrid && histN >= 5) {
            double a = Math.atan2(sn, cs); if (a < 0) a += 2 * Math.PI;
            gridPhase = (float) (a / (2 * Math.PI) * T);
        }
        float[] c = java.util.Arrays.copyOf(latHist, histN);
        java.util.Arrays.sort(c);
        float med = c[histN / 2];
        // Median of measured delays. On the grid this is self-consistent: delays learned while the phase
        // was random average out to mid-tick, and if we ever land a tick off, the median shifts by a tick.
        delay = clamp(histN < 3 ? 0.5f * delay + 0.5f * med : med, 0f, 0.25f);
        prefs.edit().putFloat("delay", delay).putBoolean("grid", onGrid).putFloat("phase", gridPhase).apply();
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    private volatile long lastUi = 0;
    private void post(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 100) return;
        lastUi = now;
        main.post(() -> status.setText(msg));
    }

    // ---------- UI ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(230, 70, 70, 90));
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
        Button test = button("TEST");
        Button close = button("X");
        row.addView(runBtn); row.addView(test); row.addView(close);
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
        status.setText("Open Center Hit, tap START, then play");
        panel.addView(status);
        updateDelay();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { barTop = -1; hn = 0; tapAt = 0; taps = 0; checkUntil = 0; lastErr = ""; }
            else status.setText("Stopped");
        });
        // EARLIER = tap sooner = assume a longer touch delay
        earlier.setOnClickListener(v -> { trim = clamp(trim + 0.002f, -0.05f, 0.05f); prefs.edit().putFloat("trim", trim).apply(); updateDelay(); });
        later.setOnClickListener(v -> { trim = clamp(trim - 0.002f, -0.05f, 0.05f); prefs.edit().putFloat("trim", trim).apply(); updateDelay(); });
        close.setOnClickListener(v -> stopSelf());
        // long-press the delay text to forget what it learned
        delayLabel.setOnLongClickListener(v -> {
            histN = 0; histPos = 0; onGrid = false; trim = 0; delay = 0.060f;
            prefs.edit().clear().apply();
            updateDelay();
            status.setText("Learning reset");
            return true;
        });
        // one tap in an empty area right away, to check the accessibility tapping works
        test.setOnClickListener(v -> main.postDelayed(() -> {
            boolean ok = TapAccessibility.tap(realW / 2f, realH * 0.80f);
            status.setText(ok ? "Test tap sent OK" : "Tap FAILED: turn Auto Tapper on in Settings > Accessibility");
            lastUi = SystemClock.uptimeMillis() + 3000;
        }, 300));

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.BOTTOM | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (90 * density);
        wm.addView(panel, panelLp);

        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    panelLp.x = ox + (int) (e.getRawX() - sx);
                    panelLp.y = oy - (int) (e.getRawY() - sy);   // gravity BOTTOM: y grows upwards
                    wm.updateViewLayout(panel, panelLp);
                }
                return true;
            }
        });
    }

    private void updateDelay() {
        delayLabel.setText(String.format(Locale.US, " %.0fms%s%s ", delay * 1000,
                trim != 0 ? String.format(Locale.US, " %+.0f", trim * 1000) : "", onGrid ? " · sync" : ""));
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
        String ch = "center";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Center Hit Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Center Hit Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(4, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(4, n);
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
