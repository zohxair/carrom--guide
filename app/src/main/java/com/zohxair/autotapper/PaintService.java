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
 * Plays "Paint Rush" (match the left colour to the right with two sliders). Eyes, colours and timing in {@link PaintBrain}.
 */
public class PaintService extends Service {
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
    private volatile boolean running = false, resetReq = false;
    private final PaintBrain brain = new PaintBrain(); private float msFrame;         // how long one picture takes to work through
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
        prefs = getSharedPreferences("paint2", MODE_PRIVATE);          // (what v15.24 had learned about the timing was wrong)
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH; brain.maxStrokes = Math.max(2, Math.min(20, android.accessibilityservice.GestureDescription.getMaxStrokeCount()));
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("paint");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(PaintService::boostThisThread);
        tapThread = new HandlerThread("paintTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        tapHandler.post(PaintService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(PaintService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("paintbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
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
    private double nextLook;
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            if (resetReq) { resetReq = false; begin(); }
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int n = buf.remaining(), rs = plane.getRowStride(), ps = plane.getPixelStride();
            if (px == null || px.length < n) px = new byte[n];
            long now = System.nanoTime(), ft = img.getTimestamp();
            if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            if (recStart == 0) recStart = ft;
            double tn = ft / 1e9;
            boolean all = false;
            if (!brain.lock) {                                           // still looking: needs the whole picture, ten times a second will do
                if (tn < nextLook) return; nextLook = tn + 0.08;
                buf.position(0); buf.get(px, 0, n); all = true;
            } else {                                                     // playing: only the few rows it reads
                int k = brain.nRows(), len = Math.min(rs, capW * ps);
                for (int i = 0; i < k; i++) { int o = brain.row(i) * rs; if (o >= 0 && o + len <= n) { buf.position(o); buf.get(px, o, len); } }
            }
            brain.buf = px; brain.rs = rs; brain.ps = ps;
            long c0 = System.nanoTime();
            brain.onFrame(tn, c0 / 1e9 + 0.0005);
            if (brain.order) touch();
            msFrame += 0.05f * ((System.nanoTime() - c0) / 1e6f - msFrame);
            note(tn);
            if (brain.count != shownCount) { shownCount = brain.count; lastUi = 0; }
            if (SystemClock.uptimeMillis() - lastUi >= 150) post(line());
            if (brain.over || tn - lastRec > 0.06) { lastRec = tn; if (!all) { buf.position(0); buf.get(px, 0, n); } record(ft); }
            if (brain.over) roundOver();
        } finally {
            img.close();
        }
    }
    private int shownCount; private double lastRec;

    /** START was pressed. */
    private void begin() {
        teleN = 0; shownCount = 0; nextLook = lastRec = 0; brain.reset();
        // what earlier rounds have taught it about this phone
        if (prefs.getInt("rounds", 0) > 0) {
            brain.adv = prefs.getFloat("adv", brain.adv); brain.dur = prefs.getFloat("dur", brain.dur); brain.span = Math.max(0.07f, prefs.getFloat("span", brain.span)); brain.single = prefs.getFloat("single", brain.single); brain.grey = prefs.getFloat("grey", brain.grey); brain.flip = prefs.getFloat("flip", brain.flip);
            brain.lift = prefs.getFloat("lift", brain.lift); brain.pipe = prefs.getFloat("pipe", brain.pipe); brain.pipeKnown = true;
            brain.mapM = prefs.getFloat("map", 1); brain.mapKnown = prefs.getBoolean("mapKnown", false); brain.two = prefs.getInt("two", 0); brain.style = prefs.getInt("style", 0); brain.near = prefs.getBoolean("near", false); brain.lim = prefs.getFloat("lim", brain.lim);
        }
        brain.note(String.format(Locale.US, "starts with: %.0f ms ahead, held %.0f, row %.0f, grey %.0f, seen after %.0f%s, map %.3f two %d style %d lim %.3f, %d strokes allowed", brain.adv * 1000, brain.dur, brain.span * 1000, brain.grey * 1000, brain.pipe * 1000, brain.pipeKnown ? "" : " (guess)", brain.mapM, brain.two, brain.style, brain.lim, brain.maxStrokes));
    }
    private void remember() {
        prefs.edit().putInt("rounds", prefs.getInt("rounds", 0) + 1).putFloat("adv", brain.adv).putFloat("dur", brain.dur).putFloat("span", brain.span).putFloat("single", brain.single).putFloat("grey", brain.grey).putFloat("flip", brain.flip).putFloat("lift", brain.lift).putFloat("pipe", brain.pipe)
                .putFloat("map", brain.mapM).putBoolean("mapKnown", brain.mapKnown).putInt("two", brain.two).putInt("style", brain.style).putBoolean("near", brain.near).putFloat("lim", brain.lim).apply();
    }

    private String line() {
        String v = "v" + VERSION + " · ";
        if (!brain.lock || brain.count == 0) return v + brain.state;
        return String.format(Locale.US, "%s%d matched · %.2f s each · %d missed", v, brain.count, brain.perMatch(), brain.ignored + brain.noMatch);
    }

    private void roundOver() {
        final int n = brain.count;
        brain.note(String.format(Locale.US, "ROUND OVER: %d matched, %d taps, %d ignored, %d without a match, %.3f s each (best %.3f), %.0f ms ahead, held %.0f, row %.0f, grey %.0f, seen after %.0f, %.2f ms per picture", n, brain.taps, brain.ignored, brain.noMatch, brain.perMatch(), brain.bestCycle, brain.adv * 1000, brain.dur, brain.span * 1000, brain.grey * 1000, brain.pipe * 1000, msFrame));
        if (n >= 8) remember();
        saveRecording("round over");
        stopFrom(String.format(Locale.US, "v%s · Round over: %d matched, %.2f s each\n(details saved in Download/paint_debug)", VERSION, n, brain.perMatch()));
    }
    /** Stops the bot from the capture thread and leaves a message. */
    private void stopFrom(final String msg) {
        running = false; main.post(() -> { buttons(); status.setText(msg); });
    }

    // ---------- the finger ----------
    private void touch() {
        final int n = brain.nS; final float[] a = new float[n], b = new float[n], c = new float[n], d = new float[n]; final long[] at = new long[n], ms = new long[n]; final double when = brain.orderAt;
        for (int k = 0; k < n; k++) { a[k] = (brain.sx0[k] + 0.5f) * SCALE; b[k] = (brain.sy0[k] + 0.5f) * SCALE; c[k] = (brain.sx1[k] + 0.5f) * SCALE; d[k] = (brain.sy1[k] + 0.5f) * SCALE; ms[k] = brain.sMs[k]; at[k] = Math.round(brain.sAt[k] * 1000); }
        tapHandler.post(() -> {
            long wait = Math.max(0, Math.round((when - System.nanoTime() / 1e9) * 1000) - 1); for (int k = 0; k < n; k++) at[k] += wait;
            if (!TapAccessibility.strokes(a, b, c, d, at, ms, n)) main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
        });
    }

    // what the bot saw, for the debug zip
    private static final int TN = 3600; private final float[][] tele = new float[TN][]; private int teleN = 0;
    private void note(double t) {
        if (!brain.lock) return; float[] f = tele[teleN % TN]; if (f == null) f = tele[teleN % TN] = new float[12]; teleN++;
        f[0] = (float) (t - recStart / 1e9); f[1] = brain.count; f[2] = !brain.vis ? -1 : brain.bright ? 1 : 0; f[3] = brain.kh; f[4] = brain.kv; f[5] = brain.ownH; f[6] = brain.ownV; f[7] = brain.tgtH; f[8] = brain.tgtV; f[9] = brain.fill * 100; f[10] = brain.endOk ? brain.endH : -1; f[11] = msFrame * 100;
    }
    private String teleText() {
        StringBuilder b = new StringBuilder("\nt, matched, bright, hue knob, brightness knob, own hue, own bright, target hue, target bright, bar %, bar end hue, ms*100\n");
        for (int i = Math.max(0, teleN - TN); i < teleN; i++) { float[] f = tele[i % TN]; for (int k = 0; k < f.length; k++) b.append(k > 0 ? "," : "").append(String.format(Locale.US, k == 0 ? "%.3f" : "%.0f", f[k])); b.append('\n'); }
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
                String name = "paint_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        runBtn = button("START PAINT RUSH");
        dot = new android.view.View(this);
        Button close = button("X");
        row.addView(runBtn); row.addView(close); row.addView(dot, new LinearLayout.LayoutParams(4, 4));
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (260 * density));
        status.setText("v" + VERSION + " · open Paint Rush and press START when both colours are on the screen (Practice mode first)");
        panel.addView(status); buttons();
        runBtn.setOnClickListener(v -> { if (running) { stopByHand(); return; } resetReq = true; running = true; buttons(); status.setText("v" + VERSION + " · looking…"); beat(); });
        close.setOnClickListener(v -> { if (running) saveRecording("closed"); running = false; stopSelf(); });
        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;       // top-left, over the status area
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (34 * density);
        preferMaxRefresh(panelLp);
        wm.addView(panel, panelLp);
    }

    /** The phone only sends pictures while something moves on the screen, and Paint Rush stands still until the first touch: a tiny blinking dot keeps them coming. */
    private android.view.View dot; private int tick; private boolean beating;
    private void beat() { if (beating) return; beating = true; android.view.Choreographer.getInstance().postFrameCallback(this::blink); }
    private void blink(long t) {
        if (!running || dot == null) { beating = false; return; }
        dot.setBackgroundColor((tick++ & 1) == 0 ? Color.rgb(60, 60, 60) : Color.rgb(70, 70, 70)); android.view.Choreographer.getInstance().postFrameCallback(this::blink);
    }
    private void stopByHand() { running = false; buttons(); if (brain.count >= 8) remember(); status.setText("Stopped · saved Download/paint_debug zip"); saveRecording("stopped"); }
    private void buttons() { runBtn.setText(running ? "STOP" : "START PAINT RUSH"); runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70)); }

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
        String ch = "paint";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Paint Rush Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Paint Rush Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(31, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(31, n);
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
