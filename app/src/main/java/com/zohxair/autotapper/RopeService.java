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
 * Plays "Rope Jump": watches the rope's colour flip at the top (it turns bright on the near side), works out
 * when it will sweep under the cube, and taps so the cube is at the top of its jump right then. Taps the
 * start screen too. Logic in {@link RopeBrain}.
 */
public class RopeService extends Service {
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
    private TextView status, trimLabel;
    private Button runBtn;
    private SharedPreferences prefs;

    private int realW, realH, capW, capH;
    private float tapX, tapY;
    private volatile boolean running = false, resetReq = false;
    private final RopeBrain brain = new RopeBrain();
    private byte[] px;
    private long startSeen = 0, lastStartTap = 0, cubeGone = 0;
    private int savedLatN = 0;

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
        prefs = getSharedPreferences("rope", MODE_PRIVATE);
        brain.lat = prefs.getFloat("lat", 0.045f);
        brain.trim = prefs.getFloat("trim", 0f);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH;
        tapX = realW * 0.62f; tapY = realH * 0.80f;          // empty ground below the cube, clear of the panel
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("rope");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(RopeService::boostThisThread);
        tapThread = new HandlerThread("ropeTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        tapHandler.post(RopeService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(RopeService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("ropebot", capW, capH, Math.max(1, m.densityDpi / SCALE),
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
            if (resetReq) { resetReq = false; brain.reset(); brain.calibrated = false; startSeen = 0; cubeGone = 0; }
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

            if (brain.startScreen()) {
                // "Tap to jump the rope." -> start the game (the first tap also jumps over the first pass)
                if (startSeen == 0) startSeen = ft;
                if (ft - startSeen > 500_000_000L && now - lastStartTap > 1_500_000_000L) {
                    lastStartTap = now;
                    brain.reset(); brain.calibrated = false;
                    TapAccessibility.tap(tapX, tapY, 25);
                    brain.log(ms + " START tap");
                }
                post("Start screen: tapping to start…");
            } else {
                startSeen = 0;
                if (!brain.calibrated) {
                    if (brain.calibrate()) {
                        brain.log(String.format(Locale.US, "%d CAL cube %d-%d top %d ground %d cols %d,%d scan %d mid %d", ms,
                                brain.cubeL, brain.cubeR, brain.cubeTop, brain.groundY, brain.colA, brain.colB, brain.scanTop, brain.midY));
                        cubeGone = 0;
                    } else post("Waiting for Rope Jump… (" + brain.why + ")");
                } else {
                    boolean sched = brain.onFrame(ft);
                    if (sched) tapHandler.post(this::fireTap);
                    if (!brain.cubeSeen) {
                        if (cubeGone == 0) cubeGone = ft;
                        if (ft - cubeGone > 700_000_000L) gameOver(ms);
                    } else cubeGone = 0;
                    if (brain.latN != savedLatN) { savedLatN = brain.latN; prefs.edit().putFloat("lat", brain.lat).apply(); }
                    post(String.format(Locale.US, "Jumps %d · rope %.2fs per half · tap→jump %.0fms%s", brain.jumps,
                            brain.dBack, brain.lat * 1000, brain.dead ? " · caught" : ""));
                }
            }
            if ((frameNo++ & 1) == 0) record(ft);
        } finally {
            img.close();
        }
    }

    private void gameOver(long ms) {
        final int j = brain.jumps;
        brain.log(ms + " GAME OVER jumps " + j);
        if (j > 0) saveRecording("game over · " + j + " jumps");
        brain.reset(); brain.calibrated = false; cubeGone = 0;
        main.post(() -> status.setText("Game over · " + j + " jumps (debug zip saved)"));
        lastUi = SystemClock.uptimeMillis() + 3000;          // keep that message up for a few seconds
    }

    /** Tap thread: wait for the exact moment (the brain may still move it), then tap. */
    private void fireTap() {
        long at;
        while (true) {
            at = brain.fireAt;
            if (at == 0) return;
            long wait = at - System.nanoTime();
            if (wait <= 0) break;
            if (wait > 2_000_000L) LockSupport.parkNanos(wait - 1_500_000L);
        }
        brain.firedAt = System.nanoTime();
        if (brain.fireAt == at) brain.fireAt = 0;
        boolean ok = TapAccessibility.tap(tapX, tapY, 25);
        brain.log(String.format(Locale.US, "%d TAP%s", (brain.firedAt - recStart) / 1_000_000L, ok ? "" : " FAILED"));
        if (!ok) main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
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
                + String.format(Locale.US, "v%s screen %dx%d capture %dx%d lat %.0fms k %.3f trim %+.0fms air %.0fms midU %.3f\n", VERSION,
                realW, realH, capW, capH, brain.lat * 1000, brain.k, brain.trim * 1000, brain.air * 1000, brain.midU) + blog;
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "rope_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        runBtn = button("START ROPE JUMP");
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button earlier = button("EARLIER"), later = button("LATER"), close = button("X");
        trimLabel = new TextView(this);
        trimLabel.setTextColor(Color.WHITE);
        trimLabel.setTextSize(12);
        row.addView(runBtn); row.addView(earlier); row.addView(trimLabel); row.addView(later); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (260 * density));
        status.setText("v" + VERSION + " · open Rope Jump, tap START");
        panel.addView(status);
        updateTrim();
        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START ROPE JUMP");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { resetReq = true; status.setText("v" + VERSION + " · watching…"); }
            else { status.setText("Stopped · saved Download/rope_debug zip"); saveRecording("stopped · " + brain.jumps + " jumps"); }
        });
        earlier.setOnClickListener(v -> { brain.trim -= 0.015f; prefs.edit().putFloat("trim", brain.trim).apply(); updateTrim(); });
        later.setOnClickListener(v -> { brain.trim += 0.015f; prefs.edit().putFloat("trim", brain.trim).apply(); updateTrim(); });
        trimLabel.setOnLongClickListener(v -> { brain.trim = 0; prefs.edit().putFloat("trim", 0).apply(); updateTrim(); return true; });
        close.setOnClickListener(v -> { if (running) saveRecording("closed · " + brain.jumps + " jumps"); running = false; stopSelf(); });
        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.BOTTOM | Gravity.START;    // bottom-left: below the ground, away from the rope and cube
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (28 * density);
        preferMaxRefresh(panelLp);
        wm.addView(panel, panelLp);
    }

    private void updateTrim() {
        trimLabel.setText(String.format(Locale.US, " %+.0fms ", brain.trim * 1000));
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
        String ch = "rope";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Rope Jump Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Rope Jump Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(10, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(10, n);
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
