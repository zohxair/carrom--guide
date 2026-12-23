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
 * Plays "Dangerwall" (tap to jump; the box bounces between spiked walls). Logic in {@link DangerBrain}.
 */
public class DangerService extends Service {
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
    private final DangerBrain brain = new DangerBrain(); private float msFrame;         // how long one picture takes to work through
    private byte[] px;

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
        prefs = getSharedPreferences("danger", MODE_PRIVATE);
        brain.lat = prefs.getFloat("delay2", brain.lat); brain.kg = prefs.getFloat("gravity2", brain.kg); brain.jump = prefs.getFloat("jump2", brain.jump);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH;
        tapX = realW * 0.5f; tapY = realH * 0.74f;           // anywhere on the field jumps; here there's no button on the result page
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("danger");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(DangerService::boostThisThread);
        tapThread = new HandlerThread("dangerTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(DangerService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("dangerbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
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
            if (resetReq) { resetReq = false; brain.reset(); playing = false; teleN = 0; pauseUntil = 0; }
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int n = buf.remaining(), rs = plane.getRowStride();
            if (px == null || px.length < n) px = new byte[n];
            boolean rec = (frameNo++ & 1) == 0;
            // decide first on just the rows the bot reads; copy the rest only for the recorder
            int y0 = Math.min(n, (int) (capH * 0.09f) * rs);
            buf.position(y0); buf.get(px, y0, n - y0);
            brain.buf = px; brain.rs = rs; brain.ps = plane.getPixelStride();
            long now = System.nanoTime();
            long ft = img.getTimestamp();
            if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            if (recStart == 0) recStart = ft;
            double tn = ft / 1e9;

            if (tn < pauseUntil) return;
            long c0 = System.nanoTime(); boolean tap = brain.onFrame(tn, c0 / 1e9 + 0.002); msFrame += 0.05f * ((System.nanoTime() - c0) / 1e6f - msFrame);
            if (tap && !TapAccessibility.tap(tapX, tapY, 10))
                main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));

            if (brain.playing() && !playing) { playing = true; lastResult = null; }
            if (playing) note(tn, tap);
            if (playing && tn - brain.lastSeen > 1.2) { gameOver(); pauseUntil = tn + 1; }
            if (SystemClock.uptimeMillis() - lastUi >= 150) post(lastResult != null ? lastResult : line());
            if (rec) { buf.position(0); buf.get(px, 0, y0); record(ft); }
        } finally {
            img.close();
        }
    }

    private String line() {
        if (!playing) return "v" + VERSION + " · " + brain.state;
        return String.format(Locale.US, "v%s · %d points · speed %.2f · delay %.0f ms · %.1f ms%s", VERSION, brain.bounces, brain.v, brain.lat * 1000, msFrame, brain.lost > 0 ? " · " + brain.lost + " lost" : "");
    }

    private boolean playing = false; private double pauseUntil = 0; private String lastResult;

    private void gameOver() {
        playing = false;
        final int points = brain.bounces; final String why = brain.lastWords();
        brain.log(String.format(Locale.US, "GAME OVER at about %d points · %s · taps %d (%d double) lost %d · delay %.3f · gravity %.2f · jump %.3f", points, why, brain.taps, brain.twins, brain.lost, brain.lat, brain.kg, brain.jump));
        if (brain.taps > 12) prefs.edit().putFloat("delay2", brain.lat).putFloat("gravity2", brain.kg).putFloat("jump2", brain.jump).apply();
        saveRecording("game over");
        brain.reset();
        lastResult = String.format(Locale.US, "v%s · Run over at about %d points\nWhy: %s\n(details saved in Download/dangerwall_debug)", VERSION, points, why);
        final String msg = lastResult;
        main.post(() -> status.setText(msg));
    }

    // last seconds of what the bot saw and wanted, for the debug zip
    private static final int TN = 420; private final float[][] tele = new float[TN][]; private int teleN = 0;
    private void note(double t, boolean tap) {
        float[] f = tele[teleN % TN]; if (f == null) f = tele[teleN % TN] = new float[18]; teleN++;
        f[0] = (float) (t - brain.startT); f[1] = brain.x; f[2] = brain.y; f[3] = brain.vy; f[4] = brain.v; f[5] = brain.cx; f[6] = brain.cy; f[7] = tap ? 1 : 0; f[8] = brain.lat; f[9] = brain.cost; f[10] = brain.room;
        f[11] = brain.bounces; f[12] = brain.taps; f[13] = brain.lost; f[14] = brain.nL; f[15] = brain.nR; f[16] = brain.seen ? 1 : 0; f[17] = msFrame;
    }
    private String teleText() {
        StringBuilder b = new StringBuilder("\nt, x, y, vy, speed, seenX, seenY, tap, delay, cost, room, points, taps, lost, left, right, seen, ms\n");
        for (int i = Math.max(0, teleN - TN); i < teleN; i++) { float[] f = tele[i % TN]; for (int k = 0; k < f.length; k++) b.append(k > 0 ? "," : "").append(String.format(Locale.US, k == 0 || k == 4 || k == 8 ? "%.3f" : k == 7 || k > 10 && k < 17 ? "%.0f" : "%.1f", f[k])); b.append('\n'); }
        return b.toString();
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
                + String.format(Locale.US, "v%s screen %dx%d capture %dx%d\n", VERSION, realW, realH, capW, capH) + blog + teleText();
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "dangerwall_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        runBtn = button("START DANGERWALL");
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (260 * density));
        status.setText("v" + VERSION + " · open Dangerwall, tap START");
        panel.addView(status);
        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START DANGERWALL");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { resetReq = true; status.setText("v" + VERSION + " · watching…"); }
            else {
                status.setText("Stopped · saved Download/dangerwall_debug zip"); saveRecording("stopped");
            }
        });
        close.setOnClickListener(v -> { if (running) saveRecording("closed"); running = false; stopSelf(); });
        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;       // top-left, over the status area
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
        String ch = "danger";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Dangerwall Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Dangerwall Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(19, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(19, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (tapThread != null) tapThread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
