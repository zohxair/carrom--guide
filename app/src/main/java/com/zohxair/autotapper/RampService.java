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
 * Plays Ramp Roll (drag to steer the car round holes and onto ramps). Logic in {@link RampBrain}.
 */
public class RampService extends Service {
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
    private float fingerY;
    private volatile boolean running = false, resetReq = false;
    static class Brain extends RampBrain {
        byte[] px; int rs, ps;
        @Override int px(int x, int y) { int o = y * rs + x * ps; return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff); }
    }
    private final Brain brain = new Brain();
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
        prefs = getSharedPreferences("ramproll", MODE_PRIVATE);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH;
        brain.gainKnownBefore = prefs.getFloat("gain", 0);
        fingerY = realH * 0.84f;                                                     // on the road below the car, clear of the game's buttons
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("ramp");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(RampService::boostThisThread);
        tapThread = new HandlerThread("rampTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(RampService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("rampbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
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
            if (resetReq) { resetReq = false; if (TapAccessibility.isHeld()) TapAccessibility.release(); brain.reset(); playing = false; teleN = 0; }
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int n = buf.remaining(), rs = plane.getRowStride();
            if (px == null || px.length < n) px = new byte[n];
            boolean rec = (frameNo++ & 1) == 0;
            // decide first on just the rows the bot reads; copy the rest only for the recorder
            int y0 = Math.min(n, (int) (capH * 0.33f) * rs);
            buf.position(y0); buf.get(px, y0, n - y0);
            brain.px = px; brain.rs = rs; brain.ps = plane.getPixelStride();
            long now = System.nanoTime();
            long ft = img.getTimestamp();
            if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            if (recStart == 0) recStart = ft;
            double tn = ft / 1e9;

            int act = brain.onFrame(tn);
            if (act == RampBrain.PRESS) {
                if (!TapAccessibility.press(brain.fingerX * SCALE, fingerY)) { brain.touchLost(tn); main.post(() -> status.setText("Touch FAILED: turn Auto Tapper on in Settings > Accessibility")); }
                else lastMove = System.nanoTime();
            } else if (act == RampBrain.MOVE) {
                long wait = 9_000_000L - (System.nanoTime() - lastMove);
                if (wait > 0 && wait <= 9_000_000L) java.util.concurrent.locks.LockSupport.parkNanos(wait);
                if (!TapAccessibility.isHeld() || !TapAccessibility.moveTo(brain.fingerX * SCALE, fingerY, 8)) brain.touchLost(tn);
                lastMove = System.nanoTime();
            } else if (act == RampBrain.RELEASE) TapAccessibility.release();

            if (brain.startT > 0 && !playing) { playing = true; lastResult = null; }
            if (playing) note(tn, act);
            if (act == RampBrain.RELEASE && playing && !brain.obit.isEmpty()) gameOver();
            if (SystemClock.uptimeMillis() - lastUi >= 150) post(lastResult != null ? lastResult : line());
            if (rec) { buf.position(0); buf.get(px, 0, y0); record(ft); }
        } finally {
            img.close();
        }
    }

    private String line() {
        if (!playing) return "v" + VERSION + " · " + (brain.startPage ? "starting…" : "waiting for the road");
        return String.format(Locale.US, "v%s · ~%.0f m · speed %.0f km/h · %s", VERSION, brain.odo * 4.2, brain.speed * 15.1f,
                !brain.gainKnown ? "testing the steering" : brain.phase == RampBrain.AIR ? "in the air" : brain.phase == RampBrain.RAMP ? "on a ramp" : String.format(Locale.US, "delay %.0f ms", (brain.lag + brain.tau) * 1000));
    }

    private boolean playing = false; private long lastMove = 0; private String lastResult;

    private void gameOver() {
        playing = false;
        final double m = brain.odo * 4.2; final String why = brain.obit;
        brain.log(String.format(Locale.US, "GAME OVER at about %.0f m · speed %.1f · jumps %d · steering %.5f lag %.3f tau %.3f relative %b", m, brain.speed, brain.jumps, brain.gain, brain.lag, brain.tau, brain.relative));
        if (brain.gainKnown) prefs.edit().putFloat("gain", brain.gain).apply();
        saveRecording("game over");
        brain.reset();
        lastResult = String.format(Locale.US, "v%s · Run over at about %.0f m\nWhy: %s\n(details saved in Download/ramp_debug)", VERSION, m, why);
        final String msg = lastResult;
        main.post(() -> status.setText(msg));
    }

    // last seconds of what the bot saw and wanted, for the debug zip
    private static final int TN = 420; private final float[][] tele = new float[TN][]; private int teleN = 0;
    private void note(double t, int act) {
        float[] f = tele[teleN % TN]; if (f == null) f = tele[teleN % TN] = new float[24]; teleN++;
        f[0] = (float) (t - brain.startT); f[1] = brain.W; f[2] = brain.target; f[3] = brain.settle; f[4] = brain.ahead; f[5] = brain.fingerX; f[6] = brain.phase; f[7] = brain.speed;
        f[8] = brain.planCost; f[9] = brain.freeAhead; f[10] = brain.ramps; f[11] = brain.Zc; f[12] = brain.yh; f[13] = brain.carBottom; f[14] = act; f[15] = (float) brain.odo;
        f[16] = !brain.real ? 0 : brain.byWheels ? 1 : 2; f[17] = brain.seenW; f[18] = brain.lag; f[19] = brain.tau; f[20] = brain.ramps > 0 ? brain.rA[0] + brain.Xc : 9; f[21] = brain.ramps > 0 ? brain.rZ[0] : 0; f[22] = brain.carWide / Math.max(1, brain.K); f[23] = brain.unc;
    }
    private String teleText() {
        StringBuilder b = new StringBuilder("\nt, place, want, settle, soon, finger, phase, speed, cost, free, ramps, Zc, horizon, wheels, action, odo, seen, seenPlace, delay, smoothing, rampLeft, rampAhead, size, unsure\n");
        for (int i = Math.max(0, teleN - TN); i < teleN; i++) { float[] f = tele[i % TN]; for (int k = 0; k < f.length; k++) b.append(k > 0 ? "," : "").append(String.format(Locale.US, k == 5 || k > 11 && k < 15 || k == 6 || k == 10 || k == 16 ? "%.0f" : "%.3f", f[k])); b.append('\n'); }
        return b.toString();
    }

    private long lastUi = 0;
    private void post(String msg) {
        long t = SystemClock.uptimeMillis();
        if (t - lastUi < 150) return;
        lastUi = t;
        main.post(() -> { if (!status.getText().toString().startsWith("Touch FAILED")) status.setText(msg); });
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
                String name = "ramp_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        runBtn = button("START RAMP ROLL");
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (260 * density));
        status.setText("v" + VERSION + " · open Ramp Roll, tap START");
        panel.addView(status);
        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START RAMP ROLL");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { resetReq = true; status.setText("v" + VERSION + " · watching…"); }
            else {
                if (TapAccessibility.isHeld()) TapAccessibility.release();
                status.setText("Stopped · saved Download/ramp_debug zip"); saveRecording("stopped");
            }
        });
        close.setOnClickListener(v -> { if (running) saveRecording("closed"); running = false; if (TapAccessibility.isHeld()) TapAccessibility.release(); stopSelf(); });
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
        String ch = "ramp";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Ramp Roll Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Ramp Roll Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(28, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(28, n);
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
