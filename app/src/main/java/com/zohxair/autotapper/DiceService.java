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
 * Plays "Dice Roll": reads the four dice the moment they land (see {@link DiceBrain}), and types the total on
 * the keypad straight from the capture thread. When to answer, and checking that the answer turned green, is
 * in {@link DicePlayer} (tested off the phone).
 */
public class DiceService extends Service {
    private static final int SCALE = 2;
    private static final long PRESS_MS = 8;
    private static final String VERSION = BuildConfig.VERSION_NAME;   // the same number on every panel

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status;
    private Button runBtn;
    private SharedPreferences prefs;

    private int realW, realH, capW, capH;
    private volatile boolean running = false, resetReq = false;
    private final DiceBrain brain = new DiceBrain();
    private final DicePlayer player = new DicePlayer(brain);
    private byte[] px;
    private long savedGap, savedWait;

    // flight recorder
    private static final int REC = 150, RS = 3;          // every 2nd frame -> the last ~2.5 s
    private int frameNo = 0, fpsCount = 0, fps = 0;
    private long fpsT = 0, lastDiagT = 0;
    private int shownSeq = -1;
    private long seqAt = 0;
    private byte[][] recFrames;
    private final long[] recT = new long[REC];
    private int recW, recH, recPos = 0, recN = 0;
    private long recStart = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("dice", MODE_PRIVATE);
        player.gapMs = savedGap = prefs.getLong("gap", 16);
        player.waitMs = savedWait = prefs.getLong("wait", 0);
        String r = prefs.getString("rest", "");
        if (!r.isEmpty()) {
            try {
                String[] p = r.split(",");
                if (p.length == 16) { for (int i = 0; i < 16; i++) player.rest[i / 4][i % 4] = Integer.parseInt(p[i]); player.restOk = true; }
            } catch (NumberFormatException ignored) { }
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH;
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("dice");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(DiceService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(DiceService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("dicebot", capW, capH, Math.max(1, m.densityDpi / SCALE),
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
            if (resetReq) { resetReq = false; player.reset(); brain.keysOk = false; recStart = 0; }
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

            int act = player.onFrame(ft);
            if (act == DicePlayer.TYPE) {
                typeNumber(player.value);
                player.typed(System.nanoTime());
            } else if (act == DicePlayer.DELETE) {
                float x = brain.keyX[10] * SCALE, y = brain.keyY[10] * SCALE;
                TapAccessibility.tapSeq(new float[]{x, x, x, x}, new float[]{y, y, y, y}, 4, PRESS_MS, 25);
            }
            if ((frameNo++ & 1) == 0 || act != DicePlayer.NONE) record(ft);
            if (act == DicePlayer.OVER) saveRecording("game over: " + player.lastGame);
            showStatus(now);
            persist();
        } finally {
            img.close();
        }
    }

    private void typeNumber(int v) {
        float[] xs = new float[2], ys = new float[2];
        int n = 0;
        if (v >= 10) { xs[n] = brain.keyX[v / 10] * SCALE; ys[n] = brain.keyY[v / 10] * SCALE; n++; }
        xs[n] = brain.keyX[v % 10] * SCALE; ys[n] = brain.keyY[v % 10] * SCALE; n++;
        if (!TapAccessibility.tapSeq(xs, ys, n, PRESS_MS, player.gapMs))
            main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
    }

    private void persist() {
        if (!player.restDirty && player.gapMs == savedGap && player.waitMs == savedWait) return;
        SharedPreferences.Editor e = prefs.edit();
        if (player.restDirty) {
            player.restDirty = false;
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < 16; k++) { if (k > 0) sb.append(','); sb.append(player.rest[k / 4][k % 4]); }
            e.putString("rest", sb.toString());
        }
        savedGap = player.gapMs; savedWait = player.waitMs;
        e.putLong("gap", savedGap).putLong("wait", savedWait).apply();
    }

    /** Panel text: the latest event for a few seconds, otherwise what the bot sees right now. */
    private void showStatus(long now) {
        fpsCount++;
        if (now - fpsT >= 1_000_000_000L) { fps = fpsCount; fpsCount = 0; fpsT = now; }
        if (player.statusSeq != shownSeq) { shownSeq = player.statusSeq; seqAt = now; post(player.status); return; }
        if (now - seqAt < 2_500_000_000L || now - lastDiagT < 250_000_000L) return;
        lastDiagT = now;
        post(fps + " fps · " + player.diag());
    }

    private void post(String msg) {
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
        String plog;
        try { plog = player.log.toString(); } catch (Throwable e) { plog = "(log busy)"; }
        final String lg = "reason: " + why + "\n"
                + String.format(Locale.US, "v" + VERSION + " screen %dx%d capture %dx%d fps %d gap %dms wait %dms answers %d retries %d keys %b 1@%.0f,%.0f 0@%.0f,%.0f\n",
                realW, realH, capW, capH, fps, player.gapMs, player.waitMs, player.answers, player.retries, brain.keysOk, brain.keyX[1], brain.keyY[1], brain.keyX[0], brain.keyY[0])
                + plog;
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "dice_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        runBtn = button("START DICE ROLL");
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (150 * density));
        status.setText("v" + VERSION + " · open Dice Roll, tap START, then play");
        panel.addView(status);
        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START DICE ROLL");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { resetReq = true; status.setText("v" + VERSION + " · watching…"); }
            else { status.setText("Stopped · saved Download/dice_debug zip"); saveRecording("stopped: " + player.diag()); }
        });
        // long-press START: forget what was learned (resting spot, typing gap, wait)
        runBtn.setOnLongClickListener(v -> {
            prefs.edit().clear().apply();
            player.restOk = false; player.gapMs = savedGap = 16; player.waitMs = savedWait = 0;
            status.setText("Forgot the learned settings");
            return true;
        });
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> updatePanelBounds());
        close.setOnClickListener(v -> { if (running) saveRecording("closed: " + player.diag()); running = false; stopSelf(); });
        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;      // top-left corner: away from the dice and the keypad
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (36 * density);
        preferMaxRefresh(panelLp);
        wm.addView(panel, panelLp);
    }

    /** Tell the reader where our own panel is, so its text is never mistaken for dice or digits. */
    private void updatePanelBounds() {
        int[] loc = new int[2];
        panel.getLocationOnScreen(loc);
        int m = 6 * SCALE;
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

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        int p = (int) (8 * density);
        b.setPadding(p, (int) (5 * density), p, (int) (5 * density));
        return b;
    }

    private void startAsForeground() {
        String ch = "dice";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Dice Roll Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Dice Roll Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(9, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(9, n);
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
