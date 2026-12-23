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
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Plays "Tongue Swing": every frame it finds the chameleon, the barriers and the tongue, then tries thousands of
 * hold/let-go timings a second ahead and keeps the one that stays furthest from everything. Holds and releases
 * the finger itself (press-and-hold gestures). Logic in {@link SwingBrain} / {@link SwingModel}.
 */
public class SwingService extends Service {
    private static final int SCALE = 2;
    private static final String VERSION = BuildConfig.VERSION_NAME;   // the same number on every panel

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
    private TextView status;
    private Button runBtn;
    private SharedPreferences prefs;

    private int realW, realH, capW, capH;
    private float tapX, tapY;
    private volatile boolean running = false, resetReq = false;
    private final SwingBrain brain = new SwingBrain();
    private byte[] px;
    private long startSeen = 0, lastStartTap = 0, cubeGone = 0, bestScore = 0;
    private boolean releasePending = false;

    // flight recorder
    private static final int REC = 150, RS = 3;
    private byte[][] recFrames;
    private final long[] recT = new long[REC];
    private int recW, recH, recPos = 0, recN = 0, frameNo = 0;
    private long recStart = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("swing", MODE_PRIVATE);
        brain.lat = prefs.getFloat("lat", 0.050f);
        brain.dh = prefs.getFloat("dh", 153f);
        brain.g = prefs.getFloat("g", 1250f);
        brain.rho = prefs.getFloat("rho", 155f);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH;
        tapX = realW * 0.72f; tapY = realH * 0.70f;          // anywhere in the game works; middle-right of the play area
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("swing");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(SwingService::boostThisThread);
        tapThread = new HandlerThread("swingTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(SwingService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("swingbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bgH);
        return START_NOT_STICKY;
    }

    private static void boostThisThread() {
        try { android.os.Process.setThreadPriority(-19); }
        catch (Throwable t) {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { }
        }
    }

    // ---------- capture thread ----------
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            if (resetReq) { resetReq = false; brain.reset(); brain.calibrated = false; startSeen = 0; cubeGone = 0; startDist = 0; }
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int n = buf.remaining();
            if (px == null || px.length < n) px = new byte[n];
            buf.get(px, 0, n);
            brain.px = px; brain.rs = plane.getRowStride(); brain.ps = plane.getPixelStride();
            long now = System.nanoTime();
            long ft = img.getTimestamp();
            if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            if (recStart == 0) recStart = ft;
            long ms = (ft - recStart) / 1_000_000L;

            if (!brain.calibrated) {
                if (brain.calibrate()) {
                    brain.log(String.format(Locale.US, "%d CAL ceiling %d floor %d dashes %d", ms, brain.ceilY, brain.floorY, brain.dashY));
                    cubeGone = 0;
                } else post("Waiting for Tongue Swing… (" + brain.why + ")");
            } else if (brain.overlay()) {
                // "Hold to hook. Release to fly." -> a short press starts it
                if (startSeen == 0) startSeen = ft;
                if (ft - startSeen > 400_000_000L && now - lastStartTap > 2_000_000_000L) {
                    lastStartTap = now;
                    brain.reset();
                    TapAccessibility.tap(tapX, tapY, 60);
                    brain.log(ms + " START tap");
                }
                post("Start screen: starting…");
            } else {
                startSeen = 0;
                int act = brain.onFrame(ft, System.nanoTime(), recStart);
                if (act > 0) {
                    if (TapAccessibility.isHeld()) TapAccessibility.release();
                    boolean ok = TapAccessibility.press(tapX, tapY);
                    brain.sent(true, System.nanoTime());
                    if (!ok) main.post(() -> status.setText("Hold FAILED: turn Auto Tapper on in Settings > Accessibility"));
                } else if (act < 0) {
                    TapAccessibility.release();
                    brain.sent(false, System.nanoTime());
                }
                if (!brain.cSeen) {
                    if (cubeGone == 0) cubeGone = ft;
                    if (TapAccessibility.isHeld() && ft - cubeGone > 300_000_000L) { TapAccessibility.release(); brain.sent(false, System.nanoTime()); }
                    if (ft - cubeGone > 1_000_000_000L && brain.frames > 60) gameOver(ms);
                    if (ft - cubeGone > 4_000_000_000L) { brain.calibrated = false; cubeGone = 0; }
                } else cubeGone = 0;
                long score = (long) (brain.distance / (60f * brain.u));
                post(String.format(Locale.US, "≈%d · speed %.0f · gap %.0f · plan %.1fms · tongue %.0fms", Math.max(0, score - startDist),
                        brain.vx / brain.u, brain.lastClear, brain.planMs, brain.lat * 1000));
            }
            if ((frameNo++ & 1) == 0) record(ft);
        } finally {
            img.close();
        }
    }

    private long startDist = 0;
    private void gameOver(long ms) {
        final long j = Math.max(0, (long) (brain.distance / (60f * brain.u)) - startDist);
        brain.log(ms + " GAME OVER ≈" + j);
        saveRecording("game over · ≈" + j);
        prefs.edit().putFloat("lat", brain.lat).putFloat("dh", brain.dh).putFloat("g", brain.g).putFloat("rho", brain.rho).apply();
        brain.reset(); cubeGone = 0; startDist = 0;
        main.post(() -> status.setText("Game over · ≈" + j + " (debug zip saved)"));
        lastUi = SystemClock.uptimeMillis() + 3000;          // keep that message up for a few seconds
    }

    private long lastUi = 0;
    private void post(String msg) {
        long t = SystemClock.uptimeMillis();
        if (t - lastUi < 150) return;
        lastUi = t;
        main.post(() -> { if (!status.getText().toString().startsWith("Tap FAILED")) status.setText(msg); });
    }

    // ---------- flight recorder ----------
    private void record(long ft) {
        if (recFrames == null) { recW = capW / RS; recH = capH / RS; recFrames = new byte[REC][recW * recH * 3]; }
        byte[] d = recFrames[recPos];
        int rs = brain.rs, ps = brain.ps, k = 0;
        for (int y = 0; y < recH; y++) {
            int o0 = (y * RS) * rs;
            for (int x = 0; x < recW; x++) {
                int o = o0 + (x * RS) * ps;
                d[k++] = px[o]; d[k++] = px[o + 1]; d[k++] = px[o + 2];
            }
        }
        recT[recPos] = ft;
        recPos = (recPos + 1) % REC; recN = Math.min(recN + 1, REC);
    }

    private void saveRecording(String why) {
        if (recN == 0) return;
        final int n = recN, start = (recPos - recN + REC) % REC, w = recW, h = recH;
        final byte[][] frames = new byte[n][];
        final long[] ts = new long[n];
        for (int i = 0; i < n; i++) { frames[i] = recFrames[(start + i) % REC].clone(); ts[i] = recT[(start + i) % REC]; }
        String blog;
        try { blog = brain.log.toString(); } catch (Throwable e) { blog = "(log busy)"; }
        final String lg = "reason: " + why + "\n"
                + String.format(Locale.US, "v%s screen %dx%d capture %dx%d lat %.0fms hook ahead %.0f gravity %.0f reel %.0f plan avg %.1fms\n", VERSION,
                realW, realH, capW, capH, brain.lat * 1000, brain.dh, brain.g, brain.rho, brain.planAvg) + blog;
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "swing_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/zip");
                android.net.Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return;
                try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(getContentResolver().openOutputStream(uri))) {
                    zip.putNextEntry(new java.util.zip.ZipEntry("log.txt"));
                    zip.write(lg.getBytes());
                    zip.closeEntry();
                    int[] argb = new int[w * h];
                    for (int i = 0; i < n; i++) {
                        byte[] d = frames[i];
                        for (int p = 0, k = 0; p < w * h; p++, k += 3) argb[p] = 0xff000000 | ((d[k] & 0xff) << 16) | ((d[k + 1] & 0xff) << 8) | (d[k + 2] & 0xff);
                        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(argb, w, h, android.graphics.Bitmap.Config.ARGB_8888);
                        zip.putNextEntry(new java.util.zip.ZipEntry(String.format(Locale.US, "f%03d_%d.jpg", i, (ts[i] - t0) / 1_000_000L)));
                        bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, zip);
                        zip.closeEntry();
                        bm.recycle();
                    }
                }
            } catch (Exception ignored) { }
        }).start();
    }

    // ---------- UI ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(230, 40, 40, 40));
        int pad = (int) (4 * density);
        panel.setPadding(pad, pad, pad, pad);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        runBtn = button("START TONGUE SWING");
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (260 * density));
        status.setText("v" + VERSION + " · open Tongue Swing, tap START");
        panel.addView(status);
        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START TONGUE SWING");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { resetReq = true; status.setText("v" + VERSION + " · watching…"); }
            else {
                if (TapAccessibility.isHeld()) TapAccessibility.release();
                status.setText("Stopped · saved Download/swing_debug zip"); saveRecording("stopped");
            }
        });
        close.setOnClickListener(v -> { if (running) saveRecording("closed"); running = false; if (TapAccessibility.isHeld()) TapAccessibility.release(); stopSelf(); });
        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;       // top-left, above the play area
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (34 * density);
        preferMaxRefresh(panelLp);
        wm.addView(panel, panelLp);
    }

    private void preferMaxRefresh(WindowManager.LayoutParams lp) {
        try {
            android.view.Display d = wm.getDefaultDisplay();
            android.view.Display.Mode cur = d.getMode(), best = cur;
            for (android.view.Display.Mode md : d.getSupportedModes())
                if (md.getPhysicalWidth() == cur.getPhysicalWidth() && md.getPhysicalHeight() == cur.getPhysicalHeight()
                        && md.getRefreshRate() > best.getRefreshRate()) best = md;
            lp.preferredDisplayModeId = best.getModeId();
            lp.preferredRefreshRate = best.getRefreshRate();
        } catch (Throwable ignored) { }
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        int p = (int) (7 * density);
        b.setPadding(p, (int) (5 * density), p, (int) (5 * density));
        return b;
    }

    private void startAsForeground() {
        String ch = "swing";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Tongue Swing Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Tongue Swing Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(11, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(11, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (TapAccessibility.isHeld()) TapAccessibility.release();
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (tapThread != null) tapThread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
