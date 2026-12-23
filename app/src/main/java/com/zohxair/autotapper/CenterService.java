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
import java.util.concurrent.locks.LockSupport;

/**
 * Plays "Center Hit" (logic in {@link CenterBrain}). The control panel sits fixed at the very bottom and the
 * taps go to the empty space above it: the screen capture sees the panel, so it must never cover the bar,
 * and a tap that lands on the panel never reaches the game.
 */
public class CenterService extends Service {
    private static final int SCALE = 2;            // capture at half resolution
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
    private TextView status, delayLabel;
    private Button runBtn;
    private SharedPreferences prefs;

    private int realW, realH, capW, capH;
    private float tapX, tapY;
    private volatile boolean running = false, resetReq = false;
    private final CenterBrain brain = new CenterBrain();
    private byte[] px;

    // flight recorder
    private static final int REC = 150, RS = 3;
    private byte[][] recFrames;
    private final long[] recT = new long[REC];
    private int recW, recH, recPos = 0, recN = 0;
    private long recStart = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("center2", MODE_PRIVATE);
        brain.delay = prefs.getFloat("delay", 0.030f);
        brain.firstCorr = prefs.getFloat("first", 0f);
        brain.trim = prefs.getFloat("trim", 0f);
        brain.onGrid = prefs.getBoolean("grid", false);
        brain.gridOff = prefs.getFloat("gridOff", 0f);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH;
        tapX = realW * 0.5f; tapY = realH * 0.76f;          // empty space under the bar, above the panel
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("center");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        bg.post(CenterService::boostThisThread);
        tapThread = new HandlerThread("centerTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        tapHandler.post(CenterService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(CenterService.this::stopSelf); }
        }, bg);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("centerbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    private static void boostThisThread() {
        try { android.os.Process.setThreadPriority(-19); }
        catch (Throwable t) {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { }
        }
    }

    // ---------- capture thread ----------
    private int frameNo = 0;
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            if (resetReq) { resetReq = false; brain.resetSession(); recStart = 0; }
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

            if (brain.onFrame(ft, now)) tapHandler.post(this::fireTap);
            if ((frameNo++ & 1) == 0) record(ft);
            if (brain.learnedSomething) {
                brain.learnedSomething = false;
                prefs.edit().putFloat("delay", brain.delay).putFloat("first", brain.firstCorr)
                        .putBoolean("grid", brain.onGrid).putFloat("gridOff", brain.gridOff).apply();
                main.post(this::updateDelay);
            }
            if (brain.gameEnded) { brain.gameEnded = false; saveRecording("game over"); }
            post(brain.status);
        } finally {
            img.close();
        }
    }

    /** High-priority thread: sleeps until the exact moment, then taps. */
    private void fireTap() {
        long at = brain.fireAt;
        if (at == 0) return;
        long wait;
        while ((wait = at - System.nanoTime()) > 2_000_000L) LockSupport.parkNanos(wait - 1_500_000L);
        while (System.nanoTime() < at) { /* spin the last ~2 ms for precision */ }
        long sent = System.nanoTime();
        boolean ok = TapAccessibility.tap(tapX, tapY);
        long done = System.nanoTime();
        if (!ok) {
            brain.fireAt = 0;
            main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
            lastUi = SystemClock.uptimeMillis() + 3000;
            return;
        }
        brain.tapped(sent, done);
        brain.fireAt = 0;
        brain.log(String.format(Locale.US, "%d TAP sent (late by %.2f ms, call took %.2f ms)", (sent - recStart) / 1_000_000L,
                (sent - at) / 1e6, (done - sent) / 1e6));
    }

    private volatile long lastUi = 0;
    private void post(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 120) return;
        lastUi = now;
        main.post(() -> status.setText(msg));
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
                + String.format(Locale.US, "v%s screen %dx%d capture %dx%d bar %d-%d x %d-%d centre %.1f delay %.1fms first %+.1fms trim %+.1fms grid %b off %.1fms game step %.1fms\n",
                VERSION, realW, realH, capW, capH, brain.barTop, brain.barBot, brain.barL, brain.barR, brain.centreX,
                brain.delay * 1000, brain.firstCorr * 1000, brain.trim * 1000, brain.onGrid, brain.gridOff * 1000, brain.tg * 1000) + blog;
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "center_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        panel.setBackgroundColor(Color.argb(235, 40, 40, 55));
        int pad = (int) (4 * density);
        panel.setPadding(pad, pad, pad, pad);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        runBtn = button("START CENTER HIT");
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button test = button("TEST"), close = button("X"), earlier = button("EARLIER"), later = button("LATER");
        delayLabel = new TextView(this);
        delayLabel.setTextColor(Color.LTGRAY);
        delayLabel.setTextSize(12);
        row.addView(runBtn); row.addView(earlier); row.addView(delayLabel); row.addView(later); row.addView(test); row.addView(close);
        panel.addView(row);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxLines(2);
        status.setMaxWidth((int) (300 * density));
        status.setText("v" + VERSION + " · open Center Hit, tap START, then play");
        panel.addView(status);
        updateDelay();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START CENTER HIT");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { resetReq = true; status.setText("v" + VERSION + " · watching…"); }
            else { status.setText("Stopped · saved Download/center_debug zip"); saveRecording("stopped"); }
        });
        // EARLIER = tap sooner
        earlier.setOnClickListener(v -> { brain.trim = CenterBrain.clamp(brain.trim + 0.002f, -0.05f, 0.05f); prefs.edit().putFloat("trim", brain.trim).apply(); updateDelay(); });
        later.setOnClickListener(v -> { brain.trim = CenterBrain.clamp(brain.trim - 0.002f, -0.05f, 0.05f); prefs.edit().putFloat("trim", brain.trim).apply(); updateDelay(); });
        close.setOnClickListener(v -> { if (running) saveRecording("closed"); running = false; stopSelf(); });
        // long-press the delay text to forget what it learned
        delayLabel.setOnLongClickListener(v -> {
            brain.latN = 0; brain.firstN = 0; brain.offN = 0; brain.onGrid = false; brain.trim = 0; brain.delay = 0.030f; brain.firstCorr = 0;
            prefs.edit().clear().apply();
            updateDelay();
            status.setText("Learning reset");
            return true;
        });
        // one tap right away where the bot taps, to check the accessibility tapping works
        test.setOnClickListener(v -> main.postDelayed(() -> {
            boolean ok = TapAccessibility.tap(tapX, tapY);
            status.setText(ok ? "Test tap sent OK" : "Tap FAILED: turn Auto Tapper on in Settings > Accessibility");
            lastUi = SystemClock.uptimeMillis() + 3000;
        }, 300));

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.BOTTOM | Gravity.START;    // fixed at the very bottom: never over the bar or the tap spot
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (6 * density);
        preferMaxRefresh(panelLp);
        wm.addView(panel, panelLp);
        panel.addOnLayoutChangeListener((v, l, t, rr, b, ol, ot, orr, ob) -> updatePanelBounds());
    }

    /** Tell the brain where the panel is, so it never reads its pixels. */
    private void updatePanelBounds() {
        int[] loc = new int[2];
        panel.getLocationOnScreen(loc);
        int m = 4 * SCALE;
        brain.exL = (loc[0] - m) / SCALE; brain.exT = (loc[1] - m) / SCALE;
        brain.exR = (loc[0] + panel.getWidth() + m) / SCALE; brain.exB = (loc[1] + panel.getHeight() + m) / SCALE;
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

    private void updateDelay() {
        delayLabel.setText(String.format(Locale.US, " %.0fms%s ", (brain.delay + brain.trim) * 1000,
                brain.onGrid ? " sync" : ""));
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        int p = (int) (6 * density);
        b.setPadding(p, (int) (5 * density), p, (int) (5 * density));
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
        brain.fireAt = 0;
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (tapThread != null) tapThread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
