package com.zohxair.autotapper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What every bot needs: pictures of the screen, a small panel with START / STOP, taps, and a zip with what the bot saw. The game itself is in the
 * classes that extend this one.
 */
abstract class BotService extends Service {
    static final int SCALE = 2;
    static final String VERSION = BuildConfig.VERSION_NAME;     // the same number on every panel

    // ---------- what a game has to tell ----------
    abstract String tag();                                      // short name, also of the zip
    abstract String title();                                    // name of the game
    abstract int id();                                          // number of the notification
    abstract String hint();                                     // shown before the start
    abstract void size(int w, int h);                           // size of the pictures
    abstract void begin(double now);                            // START was pressed
    abstract int[] rows();                                      // rows that are looked at, null for the whole picture
    abstract void picture(byte[] px, int rowStride, int pixelStride, double t, double now);
    abstract String line();                                     // what the panel shows while playing
    abstract boolean over();                                    // the round has ended
    abstract String result();
    abstract String logText();
    double recordEvery() { return 0.12; }
    /** For games that hang when the phone has too much to do: 60 pictures a second instead of 120, and the panel changes less often. */
    boolean calm() { return false; }
    /** The panel changes less often; for games in which something moves all the time anyway. */
    boolean quiet() { return calm(); }
    /** The bot has been stopped: a finger that is still down has to be lifted. */
    void lift() { }

    WindowManager wm; float density; final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection; private VirtualDisplay display; private ImageReader reader; private HandlerThread thread, tapThread; Handler tapHandler;
    private LinearLayout panel; private WindowManager.LayoutParams panelLp; private TextView status; private Button runBtn;
    int realW, realH, capW, capH; volatile boolean running = false, dead = false; private volatile boolean resetReq = false; private byte[] px; private int curRs, curPs; float msFrame;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE); density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics(); wm.getDefaultDisplay().getRealMetrics(m); realW = m.widthPixels; realH = m.heightPixels; capW = realW / SCALE; capH = realH / SCALE; size(capW, capH);
        buildPanel();
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        tapThread = new HandlerThread(tag() + "Tap"); tapThread.start(); tapHandler = new Handler(tapThread.getLooper()); tapHandler.post(BotService::boostThisThread);
        thread = new HandlerThread(tag()); thread.start(); Handler bg = new Handler(thread.getLooper()); bg.post(BotService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() { @Override public void onStop() { main.post(BotService.this::stopSelf); } }, bg);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2); reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay(tag() + "bot", capW, capH, Math.max(1, m.densityDpi / SCALE), DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    static void boostThisThread() {
        try { android.os.Process.setThreadPriority(-19); }
        catch (Throwable t) { try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { } }
    }

    // ---------- pictures ----------
    private double lastRec;
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage(); if (img == null) return;
        try {
            if (!running) return;
            Image.Plane plane = img.getPlanes()[0]; ByteBuffer buf = plane.getBuffer(); buf.rewind(); int n = buf.remaining(), rs = plane.getRowStride(), ps = plane.getPixelStride(); if (px == null || px.length < n) px = new byte[n]; curRs = rs; curPs = ps;
            long now = System.nanoTime(), ft = img.getTimestamp(); if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L; double tn = ft / 1e9;
            if (resetReq) { resetReq = false; recN = recPos = 0; recStart = ft; lastRec = 0; kept.clear(); keepNext = 0; begin(tn); }
            int[] q = rows(); int a = q == null ? 0 : Math.min(n, Math.max(0, q[0]) * rs), b = q == null ? n : Math.min(n, (q[1] + 1) * rs); buf.position(a); buf.get(px, a, b - a);
            long c0 = System.nanoTime(); picture(px, rs, ps, tn, c0 / 1e9); msFrame += 0.05f * ((System.nanoTime() - c0) / 1e6f - msFrame);
            boolean end = over(); if (SystemClock.uptimeMillis() - lastUi >= (quiet() ? 500 : 150)) post("v" + VERSION + " · " + line());
            if (end || tn - lastRec >= recordEvery()) { lastRec = tn; if (a > 0) { buf.position(0); buf.get(px, 0, a); } if (b < n) { buf.position(b); buf.get(px, b, n - b); } record(ft); }
            if (end && running) { running = false; lift(); final String msg = "v" + VERSION + " · " + result() + "\n(details saved in Download/" + tag() + "_debug)"; save("round over"); main.post(() -> { buttons(); status.setText(msg); }); }
        } finally { img.close(); }
    }

    // ---------- flight recorder: small pictures of the last seconds, and some that are kept for good ----------
    private static final int REC = 150, RS = 3; private byte[][] recFrames; private final long[] recT = new long[REC]; private int recW, recH, recPos = 0, recN = 0; private long recStart = 0;
    private final List<Object[]> kept = new ArrayList<>(); private int keepNext = 0;
    private void record(long ft) {
        if (recFrames == null) { recW = capW / RS; recH = capH / RS; recFrames = new byte[REC][recW * recH * 3]; }
        byte[] d = recFrames[recPos]; int k = 0; for (int y = 0; y < recH; y++) { int o0 = y * RS * curRs; for (int x = 0; x < recW; x++) { int o = o0 + x * RS * curPs; d[k++] = px[o]; d[k++] = px[o + 1]; d[k++] = px[o + 2]; } }
        recT[recPos] = ft; if (keepNext > 0) { keepNext--; kept.add(new Object[]{d.clone(), ft}); } recPos = (recPos + 1) % REC; recN = Math.min(recN + 1, REC);
    }
    /** Something went wrong: the pictures around this moment stay in the zip even if the round goes on for long. */
    void keep() { if (kept.size() > 48) return; int n = Math.min(8, recN); for (int i = n; i > 0; i--) { int p = (recPos - i + REC) % REC; kept.add(new Object[]{recFrames[p].clone(), recT[p]}); } keepNext = 6; }

    void save(String why) {
        if (recN == 0) return; final int n = recN, start = (recPos - recN + REC) % REC, w = recW, h = recH; final List<Object[]> all = new ArrayList<>(); final int k0 = kept.size(); all.addAll(kept);
        for (int i = 0; i < n; i++) all.add(new Object[]{recFrames[(start + i) % REC].clone(), recT[(start + i) % REC]});
        final String lg = "reason: " + why + "\n" + String.format(Locale.US, "v%s screen %dx%d capture %dx%d, %.2f ms per picture\n", VERSION, realW, realH, capW, capH, msFrame) + logText(); final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = tag() + "_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
                android.content.ContentValues cv = new android.content.ContentValues(); cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name); cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/zip");
                android.net.Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv); if (uri == null) return;
                try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(getContentResolver().openOutputStream(uri))) {
                    zip.putNextEntry(new java.util.zip.ZipEntry("log.txt")); zip.write(lg.getBytes()); zip.closeEntry(); int[] argb = new int[w * h];
                    for (int i = 0; i < all.size(); i++) {
                        byte[] d = (byte[]) all.get(i)[0]; long ts = (Long) all.get(i)[1]; for (int p = 0, k = 0; p < w * h; p++, k += 3) argb[p] = 0xff000000 | ((d[k] & 0xff) << 16) | ((d[k + 1] & 0xff) << 8) | (d[k + 2] & 0xff);
                        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(argb, w, h, android.graphics.Bitmap.Config.ARGB_8888);
                        zip.putNextEntry(new java.util.zip.ZipEntry(String.format(Locale.US, "%s%03d_%d.jpg", i < k0 ? "k" : "f", i < k0 ? i : i - k0, (ts - t0) / 1_000_000L))); bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, zip); zip.closeEntry(); bm.recycle();
                    }
                }
            } catch (Exception ignored) { }
        }).start();
    }

    // ---------- panel ----------
    private long lastUi = 0;
    void post(final String msg) { lastUi = SystemClock.uptimeMillis(); main.post(() -> { if (running && !status.getText().toString().contains("FAILED")) status.setText(msg); }); }
    void failed() { main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility")); }

    private void buildPanel() {
        panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL); panel.setBackgroundColor(Color.argb(230, 40, 40, 40)); int pad = (int) (4 * density); panel.setPadding(pad, pad, pad, pad);
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        runBtn = button("START"); dot = new android.view.View(this); Button close = button("X"); row.addView(runBtn); row.addView(close); row.addView(dot, new LinearLayout.LayoutParams(4, 4)); panel.addView(row);
        status = new TextView(this); status.setTextColor(Color.LTGRAY); status.setTextSize(11); status.setMaxWidth((int) (230 * density)); status.setText("v" + VERSION + " · " + hint()); panel.addView(status); buttons();
        runBtn.setOnClickListener(v -> { if (running) { running = false; lift(); buttons(); status.setText("Stopped · saved Download/" + tag() + "_debug zip"); save("stopped"); return; } resetReq = true; running = true; buttons(); status.setText("v" + VERSION + " · looking…"); beat(); });
        close.setOnClickListener(v -> { if (running) save("closed"); running = false; lift(); stopSelf(); });
        panelLp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START; panelLp.x = (int) (4 * density); panelLp.y = (int) (34 * density);       // top-left, over the status area
        preferRefresh(panelLp); wm.addView(panel, panelLp);
    }
    private void buttons() { runBtn.setText(running ? "STOP" : "START " + title().toUpperCase(Locale.US)); runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70)); }

    /** The phone only sends pictures while something moves on the screen: a tiny blinking dot keeps them coming. */
    private android.view.View dot; private int tick; private boolean beating;
    private void beat() { if (beating) return; beating = true; android.view.Choreographer.getInstance().postFrameCallback(this::blink); }
    private void blink(long t) {
        if (!running || dot == null) { beating = false; return; }
        dot.setBackgroundColor((tick++ & 1) == 0 ? Color.rgb(60, 60, 60) : Color.rgb(70, 70, 70));
        if (quiet()) main.postDelayed(() -> blink(0), 60); else android.view.Choreographer.getInstance().postFrameCallback(this::blink);
    }
    /** Asks for the quickest screen mode, or for the one closest to 60 pictures a second. */
    private void preferRefresh(WindowManager.LayoutParams lp) {
        try {
            android.view.Display d = wm.getDefaultDisplay(); android.view.Display.Mode cur = d.getMode(), best = cur;
            for (android.view.Display.Mode md : d.getSupportedModes()) {
                if (md.getPhysicalWidth() != cur.getPhysicalWidth() || md.getPhysicalHeight() != cur.getPhysicalHeight()) continue; float a = md.getRefreshRate(), b = best.getRefreshRate();
                if (calm() ? Math.abs(a - 60) < Math.abs(b - 60) : a > b) best = md;
            }
            lp.preferredDisplayModeId = best.getModeId(); lp.preferredRefreshRate = best.getRefreshRate();
        } catch (Throwable ignored) { }
    }
    private Button button(String text) {
        Button b = new Button(this); b.setText(text); b.setTextColor(Color.WHITE); b.setTextSize(12); b.setBackgroundColor(Color.TRANSPARENT); b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        int p = (int) (7 * density); b.setPadding(p, (int) (5 * density), p, (int) (5 * density)); return b;
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE); nm.createNotificationChannel(new NotificationChannel(tag(), title() + " Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, tag()).setContentTitle(title() + " Bot is running").setSmallIcon(android.R.drawable.ic_menu_view).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(id(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION); else startForeground(id(), n);
    }

    @Override
    public void onDestroy() {
        running = false; dead = true; lift();
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (tapThread != null) tapThread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
