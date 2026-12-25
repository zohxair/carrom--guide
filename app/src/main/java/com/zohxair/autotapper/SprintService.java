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
 * Plays "Apex Sprint" (two laps, the faster one counts). Eyes, car model and driving in {@link SprintBrain}; one thread looks at the pictures,
 * a second one decides about 200 times a second and moves the finger.
 */
public class SprintService extends Service {
    private static final int SCALE = 2;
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
    private volatile boolean running = false, resetReq = false, dead = false;
    private final SprintBrain brain = new SprintBrain(); private float msFrame; private volatile float msTick;         // how long a picture and a decision take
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
        prefs = getSharedPreferences("sprint", MODE_PRIVATE);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH; brain.ready = false;
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("sprint");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(SprintService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(SprintService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("sprintbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bgH);
        Thread w = new Thread(this::warm, "sprintWarm"); w.start();
        return START_NOT_STICKY;
    }

    private static void boostThisThread() {
        try { android.os.Process.setThreadPriority(-19); }
        catch (Throwable t) {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { }
        }
    }

    /** Works out the best drive for the whole race, then lets the driver run on its own for a moment, so that the phone has compiled it before the start. */
    private double warmMs;
    private void warm() {
        boostThisThread(); try { SprintBrain.race(); warmMs = SprintBrain.warmUp(1.5); } catch (Throwable t) { warmMs = -1; } brain.ready = true;
    }

    // ---------- capture thread ----------
    private double nextLook;
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int n = buf.remaining(), rs = plane.getRowStride(), ps = plane.getPixelStride();
            if (px == null || px.length < n) px = new byte[n];
            long now = System.nanoTime(), ft = img.getTimestamp();
            if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            if (resetReq) { resetReq = false; begin(); }
            if (recStart == 0) recStart = ft;
            double tn = ft / 1e9;
            synchronized (brain) { brain.saw(tn); }
            boolean all = false;
            if (!brain.mapOk || !brain.buttonsOk) {                      // still looking for the map and the buttons: the whole picture, a few times a second
                if (tn < nextLook) return; nextLook = tn + 0.15;
                buf.position(0); buf.get(px, 0, n); all = true;
            } else {                                                     // after that only the rows of the map
                int a = brain.rowTop(), b = brain.rowBottom(), o = a * rs, len = Math.min(n, (b + 1) * rs) - o; if (len > 0) { buf.position(o); buf.get(px, o, len); }
            }
            long c0 = System.nanoTime(); boolean tap, over; float tx, ty;
            synchronized (brain) {
                if (!running) return;
                brain.buf = px; brain.rs = rs; brain.ps = ps;
                brain.onFrame(tn, c0 / 1e9);
                tap = brain.startTap; brain.startTap = false; tx = brain.startX; ty = brain.startY; over = brain.over; note(tn, now);
            }
            if (tap && !TapAccessibility.tap((tx + 0.5f) * SCALE, (ty + 0.5f) * SCALE, 40)) main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
            msFrame += 0.05f * ((System.nanoTime() - c0) / 1e6f - msFrame);
            if (SystemClock.uptimeMillis() - lastUi >= 200) post(line(tn));
            if (over || tn - lastRec > 0.17) { lastRec = tn; if (!all) { buf.position(0); buf.get(px, 0, n); } record(ft); }
            if (over) raceOver();
        } finally {
            img.close();
        }
    }
    private double lastRec;

    /** START was pressed. */
    private void begin() {
        synchronized (brain) {
            teleN = 0; nextLook = lastRec = 0; recN = recPos = 0; recStart = 0; lifted = 0; hops = 0; brain.reset(); boolean known = prefs.getInt("races", 0) > 0;
            brain.known = known; if (known) { brain.lag = prefs.getFloat("lag", (float) brain.lag); brain.quick = prefs.getFloat("quick", (float) brain.quick); }
            brain.note(String.format(Locale.US, "starts with: a touch shows after %.0f ms%s, steering x%.1f, decision %.2f ms, screen %.0f Hz", brain.lag * 1000, known ? "" : " (guess)", brain.quick, warmMs, wm.getDefaultDisplay().getRefreshRate()));
        }
    }
    private void remember() { if (brain.lapOne() > 5) prefs.edit().putInt("races", prefs.getInt("races", 0) + 1).putFloat("lag", (float) brain.lag).putFloat("quick", (float) brain.quick).apply(); }

    private String line(double t) {
        String v = "v" + VERSION + " · ";
        if (!brain.racing) return v + (brain.ready ? brain.state : "warming up…");
        double one = brain.lapOne(); return String.format(Locale.US, "%slap %d · %.1f s · %.0f km/h%s", v, brain.lap(), brain.clock(t), brain.speed() * 3.6, one > 0 ? String.format(Locale.US, " · lap 1: %.2f", one) : "");
    }

    private void raceOver() {
        final double a = brain.lapOne(), b = brain.lapTwo(); String s;
        synchronized (brain) { brain.note(String.format(Locale.US, "RACE OVER: laps about %.2f and %.2f s, %d button changes, %d switches, lifted by the system %d times, off the line %d times, a touch shows after %.0f ms, steering x%.1f, %.2f ms per picture, %.2f ms per decision", a, b, brain.presses, hops, lifted, brain.rescues, brain.lag * 1000, brain.quick, msFrame, msTick)); }
        s = a > 0 && b > 0 ? String.format(Locale.US, "Race over: about %.2f s and %.2f s", a, b) : "Stopped: " + brain.state;
        if (a > 0) remember();
        running = false; saveRecording("race over"); final String msg = "v" + VERSION + " · " + s + "\n(details saved in Download/sprint_debug)"; main.post(() -> { buttons(); status.setText(msg); });
    }

    // ---------- the finger ----------
    private int hops, lifted;
    /** Decides every few milliseconds and moves the finger to the button that is wanted. */
    private void drive() {
        final int me = ++driver; boostThisThread(); int down = 0; double lastUp = 0, lastTouch = 0; if (TapAccessibility.isHeld()) TapAccessibility.release();
        while (running && !dead && me == driver) {
            long c0 = System.nanoTime(); double now = c0 / 1e9; int want; boolean again; float x, y;
            synchronized (brain) {
                if (down != 0 && now - lastTouch > 0.04 && !TapAccessibility.isHeld()) { down = 0; lifted++; brain.lostFinger(now); brain.note(String.format(Locale.US, "%.3f the system lifted the finger", now)); }
                brain.tick(now); want = brain.over || !brain.racing ? 0 : brain.button; again = brain.resend; brain.resend = false; x = (want < 0 ? brain.leftX : brain.rightX) + 0.5f; y = brain.buttonY + 0.5f;
            }
            if (!running || me != driver) break;
            if (want != down || again && want != 0) {
                boolean ok = true;
                if (want == 0) { TapAccessibility.release(); down = 0; lastUp = now; }
                else if (down == 0) { if (now - lastUp >= 0.006) { ok = TapAccessibility.press(x * SCALE, y * SCALE); if (ok) { down = want; lastTouch = now; } } }
                else if (TapAccessibility.hopsWork()) { ok = TapAccessibility.hop(x * SCALE, y * SCALE); if (ok) { down = want; lastTouch = now; hops++; } }
                else { TapAccessibility.release(); down = 0; lastUp = now; }
                if (!ok) main.post(() -> status.setText("Touch FAILED: turn Auto Tapper on in Settings > Accessibility"));
            }
            long used = System.nanoTime() - c0; msTick += 0.02f * (used / 1e6f - msTick); java.util.concurrent.locks.LockSupport.parkNanos(Math.max(1_000_000L, 4_500_000L - used));
        }
        if (me == driver && TapAccessibility.isHeld()) TapAccessibility.release();
    }
    private volatile int driver;

    // what the bot saw, for the debug zip
    private static final int TN = 4200, TF = 17; private final float[][] tele = new float[TN][]; private int teleN = 0;
    private void note(double t, long now) {
        if (!brain.racing && !brain.over) return; float[] f = tele[teleN % TN]; if (f == null) f = tele[teleN % TN] = new float[TF]; teleN++; brain.what(f, t);
        f[0] = (float) (t - brain.t0); f[15] = (float) (now / 1e6 - t * 1e3); f[16] = msTick;
    }
    private String teleText() {
        StringBuilder b = new StringBuilder("\nt, dot x, dot y, visible, measured, button, s, x, y, v, steer, lag, quick, miss along, miss across, picture age ms, decision ms\n");
        for (int i = Math.max(0, teleN - TN); i < teleN; i++) { float[] f = tele[i % TN]; for (int k = 0; k < TF; k++) { if (k > 0) b.append(','); b.append(k == 4 || k == 5 || k == 11 || k == 12 ? Integer.toString(Math.round(f[k])) : Float.toString(Math.round(f[k] * 1000) / 1000f)); } b.append('\n'); }
        return b.toString();
    }

    private long lastUi = 0;
    private void post(String msg) {
        long t = SystemClock.uptimeMillis();
        if (t - lastUi < 200) return;
        lastUi = t;
        main.post(() -> { if (running && !status.getText().toString().contains("FAILED")) status.setText(msg); });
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
        synchronized (brain) { blog = brain.log.toString(); }
        final String lg = "reason: " + why + "\n"
                + String.format(Locale.US, "v%s screen %dx%d capture %dx%d\n", VERSION, realW, realH, capW, capH) + blog + brain.touches() + teleText();
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "sprint_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        runBtn = button("START APEX SPRINT");
        dot = new android.view.View(this);
        Button close = button("X");
        row.addView(runBtn); row.addView(close); row.addView(dot, new LinearLayout.LayoutParams(4, 4));
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (230 * density));
        status.setText("v" + VERSION + " · open Apex Sprint (TRY FIRST first) and press START at \"Hold < or > to steer\". Don't touch the screen after that.");
        panel.addView(status); buttons();
        runBtn.setOnClickListener(v -> { if (running) { stopByHand(); return; } resetReq = true; running = true; buttons(); status.setText("v" + VERSION + " · looking…"); beat(); new Thread(this::drive, "sprintDrive").start(); });
        close.setOnClickListener(v -> { if (running) saveRecording("closed"); running = false; stopSelf(); });
        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;       // top-left, over the status area
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (34 * density);
        preferSixty(panelLp);
        wm.addView(panel, panelLp);
    }

    /** The phone only sends pictures while something moves on the screen: a tiny blinking dot keeps them coming. */
    private android.view.View dot; private int tick; private boolean beating;
    private void beat() { if (beating) return; beating = true; android.view.Choreographer.getInstance().postFrameCallback(this::blink); }
    private void blink(long t) {
        if (!running || dot == null) { beating = false; return; }
        dot.setBackgroundColor((tick++ & 1) == 0 ? Color.rgb(60, 60, 60) : Color.rgb(70, 70, 70)); android.view.Choreographer.getInstance().postFrameCallback(this::blink);
    }
    private void stopByHand() { running = false; buttons(); status.setText("Stopped · saved Download/sprint_debug zip"); saveRecording("stopped"); }
    private void buttons() { runBtn.setText(running ? "STOP" : "START APEX SPRINT"); runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70)); }

    /** The car was measured at 60 pictures a second, so the race should run at 60 here too. */
    private void preferSixty(WindowManager.LayoutParams lp) {
        try {
            android.view.Display d = wm.getDefaultDisplay();
            android.view.Display.Mode cur = d.getMode(), best = null;
            for (android.view.Display.Mode md : d.getSupportedModes())
                if (md.getPhysicalWidth() == cur.getPhysicalWidth() && md.getPhysicalHeight() == cur.getPhysicalHeight() && md.getRefreshRate() > 55
                        && (best == null || Math.abs(md.getRefreshRate() - 60) < Math.abs(best.getRefreshRate() - 60))) best = md;
            if (best == null) return;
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
        String ch = "sprint";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Apex Sprint Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Apex Sprint Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(32, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(32, n);
    }

    @Override
    public void onDestroy() {
        running = false; dead = true;
        if (TapAccessibility.isHeld()) TapAccessibility.release();
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
