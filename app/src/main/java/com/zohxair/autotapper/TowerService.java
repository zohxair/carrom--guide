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
 * Plays "Tower Stack". All the seeing and deciding is in {@link TowerBrain}; this service captures the screen,
 * sends the taps at the exact moment, keeps the learned delay, shows a small panel at the bottom-left (out of
 * the way of the blocks) and keeps a flight recorder that is saved to Downloads when the round ends.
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

    private int realW, realH, capW, capH;
    private float tapX, tapY;
    private volatile boolean running = false;
    private final TowerBrain brain = new TowerBrain();
    private byte[] px;
    private float maxHz = 0;
    private long notGameSince = 0;
    private boolean savedThisRound = false;

    // ---- flight recorder: last ~1-2 s of small frames + every frame's decisions ----
    private static final int REC = 120, RS = 3;
    private byte[][] recFrames;
    private final long[] recT = new long[REC];
    private int recW, recH, recPos = 0, recN = 0;
    private final String[] logRing = new String[2500];
    private int logPos = 0, logN = 0;
    private long recStart = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("tower", MODE_PRIVATE);
        if (prefs.getInt("v", 0) < 3) prefs.edit().clear().putInt("v", 3).apply();   // new bot: forget the old values
        loadDelay();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels;
        realH = m.heightPixels;
        capW = realW / SCALE;
        capH = realH / SCALE;
        brain.setSize(capW, capH);
        tapX = realW * 0.82f;          // anywhere counts as a tap; this spot is clear of the panel and the blocks
        tapY = realH * 0.90f;
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("tower");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(TowerService::boostThisThread);
        tapThread = new HandlerThread("towerTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        tapHandler.post(TowerService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(TowerService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("towerbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bgH);
        return START_NOT_STICKY;
    }

    private static void boostThisThread() {
        try { android.os.Process.setThreadPriority(-19); }
        catch (Throwable t) {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { }
        }
    }

    // ---------- learned delay ----------
    private void loadDelay() {
        brain.trim = prefs.getFloat("trim", 0f);
        String s = prefs.getString("lat", "");
        brain.latN = 0; brain.latPos = 0;
        if (!s.isEmpty()) for (String p : s.split(",")) {
            try {
                float v = Float.parseFloat(p);
                if (v > 0.01f && v < 0.3f && brain.latN < brain.latHist.length) { brain.latHist[brain.latN++] = v; }
            } catch (NumberFormatException ignored) { }
        }
        brain.latPos = brain.latN % brain.latHist.length;
    }

    private void saveDelay() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < brain.latN; i++) { if (i > 0) sb.append(','); sb.append(String.format(Locale.US, "%.4f", brain.latHist[i])); }
        prefs.edit().putString("lat", sb.toString()).putFloat("trim", brain.trim).apply();
    }

    // ---------- capture thread ----------
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int n = buf.remaining();
            if (px == null || px.length < n) px = new byte[n];
            buf.get(px, 0, n);
            brain.px = px;
            brain.rs = plane.getRowStride();
            brain.ps = plane.getPixelStride();
            long now = System.nanoTime();
            long ft = img.getTimestamp();
            if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            if (recStart == 0) recStart = ft;
            record(ft);

            // the round is over (results screen etc.): save the recording once and get ready for the next round
            if (!brain.gameScreen()) {
                if (notGameSince == 0) notGameSince = ft;
                if (ft - notGameSince > 1_200_000_000L && brain.drops > 0 && !savedThisRound) {
                    savedThisRound = true;
                    log(String.format(Locale.US, "%d ROUND OVER drops=%d perfect=%d", (ft - recStart) / 1_000_000L, brain.drops, brain.perfects));
                    final String sum = brain.status;
                    saveRecording("round over · " + sum);
                    brain.reset();
                }
                post("Waiting for the game…");
                return;
            }
            notGameSince = 0;
            savedThisRound = false;

            boolean schedule = brain.onFrame(ft, now);
            if (schedule) tapHandler.post(this::fireTap);
            if (brain.learned) { brain.learned = false; saveDelay(); main.post(this::updateDelay); }
            log(String.format(Locale.US, "%d lag=%.1f %s", (ft - recStart) / 1_000_000L, (now - ft) / 1e6, brain.logLine));
            post(brain.status);
        } finally {
            img.close();
        }
    }

    /** Tap thread: wait for the exact moment (the brain may still move it a little), then tap. */
    private void fireTap() {
        while (true) {
            long at = brain.fireAt;
            if (at == 0) return;
            long wait = at - System.nanoTime();
            if (wait <= 0) break;
            if (wait > 2_000_000L) LockSupport.parkNanos(wait - 1_500_000L);
        }
        brain.firedAt = System.nanoTime();
        boolean ok = TapAccessibility.tap(tapX, tapY, 25);
        log(String.format(Locale.US, "%d TAP sent%s", (brain.firedAt - recStart) / 1_000_000L, ok ? "" : " FAILED"));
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
    private void log(String s) { logRing[logPos] = s; logPos = (logPos + 1) % logRing.length; logN = Math.min(logN + 1, logRing.length); }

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
        final StringBuilder lg = new StringBuilder("reason: " + why + "\n");
        lg.append(String.format(Locale.US, "screen %dx%d capture %dx%d tap at %.0f,%.0f maxHz %.0f delay %.1fms trim %.1fms\n",
                realW, realH, capW, capH, tapX, tapY, maxHz, brain.currentDelay() * 1000, brain.trim * 1000));
        for (int i = 0; i < logN; i++) lg.append(logRing[(logPos - logN + i + logRing.length) % logRing.length]).append('\n');
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "tower_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/zip");
                android.net.Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return;
                try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(getContentResolver().openOutputStream(uri))) {
                    zip.putNextEntry(new java.util.zip.ZipEntry("log.txt"));
                    zip.write(lg.toString().getBytes());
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
                main.post(() -> status.setText("Saved Download/" + name));
            } catch (Exception e) {
                main.post(() -> status.setText("Couldn't save debug file: " + e.getMessage()));
            }
        }).start();
    }

    // ---------- UI ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(230, 40, 40, 40));
        int pad = (int) (5 * density);
        panel.setPadding(pad, pad, pad, pad);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        runBtn = button("START TOWER STACK");
        runBtn.setTextSize(16);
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
        delayLabel.setTextSize(12);
        Button later = button("LATER");
        row2.addView(earlier); row2.addView(delayLabel); row2.addView(later);
        panel.addView(row2);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(12);
        status.setText("v" + BuildConfig.VERSION_NAME + " · Open Tower Stack, tap START, then start the round");
        status.setMaxWidth((int) (210 * density));
        panel.addView(status);
        updateDelay();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START TOWER STACK");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { brain.reset(); savedThisRound = false; notGameSince = 0; status.setText("Watching…"); }
            else {
                brain.fireAt = 0;
                status.setText("Stopped · " + brain.status);
                if (brain.drops > 0) saveRecording("stopped · " + brain.status);
            }
        });
        earlier.setOnClickListener(v -> { brain.trim = Math.min(0.06f, brain.trim + 0.003f); saveDelay(); updateDelay(); });
        later.setOnClickListener(v -> { brain.trim = Math.max(-0.06f, brain.trim - 0.003f); saveDelay(); updateDelay(); });
        close.setOnClickListener(v -> stopSelf());
        delayLabel.setOnLongClickListener(v -> {
            brain.latN = 0; brain.latPos = 0; brain.trim = 0;
            saveDelay(); updateDelay();
            status.setText("Learning reset");
            return true;
        });

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.BOTTOM | Gravity.START;   // fixed: below the blocks, away from the tap spot
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (28 * density);
        preferMaxRefresh(panelLp);
        wm.addView(panel, panelLp);
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> updatePanelBounds());
        main.postDelayed(this::updatePanelBounds, 300);
    }

    /** Ask for the screen's fastest refresh rate while the panel is up: blocks are seen sooner and more often. */
    private void preferMaxRefresh(WindowManager.LayoutParams lp) {
        try {
            android.view.Display d = wm.getDefaultDisplay();
            android.view.Display.Mode cur = d.getMode(), best = cur;
            for (android.view.Display.Mode md : d.getSupportedModes())
                if (md.getPhysicalWidth() == cur.getPhysicalWidth() && md.getPhysicalHeight() == cur.getPhysicalHeight()
                        && md.getRefreshRate() > best.getRefreshRate()) best = md;
            lp.preferredDisplayModeId = best.getModeId();
            lp.preferredRefreshRate = best.getRefreshRate();
            maxHz = best.getRefreshRate();
        } catch (Throwable ignored) { }
    }

    private void updatePanelBounds() {
        int[] loc = new int[2];
        panel.getLocationOnScreen(loc);
        int m = 4 * SCALE;
        brain.panL = (loc[0] - m) / SCALE; brain.panT = (loc[1] - m) / SCALE;
        brain.panR = (loc[0] + panel.getWidth() + m) / SCALE; brain.panB = (loc[1] + panel.getHeight() + m) / SCALE;
    }

    private void updateDelay() {
        delayLabel.setText(String.format(Locale.US, " %.0fms%s ", brain.currentDelay() * 1000,
                brain.trim != 0 ? String.format(Locale.US, " (%+.0f)", brain.trim * 1000) : ""));
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        int p = (int) (8 * density);
        b.setPadding(p, (int) (6 * density), p, (int) (6 * density));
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
