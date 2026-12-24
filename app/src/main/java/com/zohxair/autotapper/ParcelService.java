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
 * Plays "Parcel Panic" (swipe every parcel left, up or right by colour). Logic in {@link ParcelBrain}, free test rounds in {@link ParcelTest}.
 */
public class ParcelService extends Service {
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
    private Button runBtn, testBtn;
    private SharedPreferences prefs;

    private int realW, realH, capW, capH;
    private volatile boolean running = false, resetReq = false;
    private final ParcelBrain brain = new ParcelBrain(); private float msFrame;         // how long one picture takes to work through
    private volatile boolean testing = false, trusted = false; private ParcelTest test;  // trusted: the player says that these rounds are free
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
        prefs = getSharedPreferences("parcel", MODE_PRIVATE);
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
        thread = new HandlerThread("parcel");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(ParcelService::boostThisThread);
        tapThread = new HandlerThread("parcelTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        tapHandler.post(ParcelService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(ParcelService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("parcelbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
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
            if (resetReq) { resetReq = false; begin(); }
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int n = buf.remaining(), rs = plane.getRowStride();
            if (px == null || px.length < n) px = new byte[n];
            boolean rec = (frameNo++ & 1) == 0;
            // decide first on just the rows the bot reads; copy the rest only for the recorder
            int y0 = Math.min(n, brain.firstRow() * rs), y1 = Math.min(n, brain.lastRow() * rs);
            buf.position(y0); buf.get(px, y0, y1 - y0);
            brain.buf = px; brain.rs = rs; brain.ps = plane.getPixelStride();
            long now = System.nanoTime();
            long ft = img.getTimestamp();
            if (ft <= 0 || Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            if (recStart == 0) recStart = ft;
            double tn = ft / 1e9;

            synchronized (went) { for (double[] w : went) brain.sentAt((int) w[0], w[1]); went.clear(); }
            long c0 = System.nanoTime(); double dn = c0 / 1e9 + 0.001;
            brain.onFrame(tn, dn); if (test != null) test.onFrame(tn, dn);
            if (testing && test == null && brain.field && tn > nextLook) {               // are these rounds really free?
                nextLook = tn + 0.3; float q = trusted ? 1 : ParcelTest.pill(brain); looks++; brain.log(String.format(Locale.US, "'Counts from 5 Pts': %.2f%s", q, trusted ? ", the player says it's free" : ""));
                if (q > 0.5f || trusted) { test = new ParcelTest(brain); brain.hands = true; } else if (looks >= 8) { needPill = true; saveSoon = true; stopFrom("v" + VERSION + " · I can't see 'Counts from 5 Pts', so I won't risk your try. If these rounds are free anyway (practice), press TEST again."); }
            }
            if (brain.flush || brain.nq > 0 || test != null && test.wrongDir >= 0) order(test != null ? test.wrongDir : -1);
            msFrame += 0.05f * ((System.nanoTime() - c0) / 1e6f - msFrame);

            if (brain.lock) note(tn);
            if (test != null && test.done) testOver();
            else if (test == null) {
                if (brain.ends != ends) { ends = brain.ends; endN = brain.endN; endT = tn; }
                if (endT > 0 && tn - endT > 2.6) {                                       // was that really the end? After a hiccup, or in the next free round, the bot is long playing again
                    endT = -1; if (brain.lock && !brain.over) carry = endN + carry >= 5 ? carry + endN : 0; else { roundOver(carry + endN); carry = 0; }
                }
            }
            if (running && SystemClock.uptimeMillis() - lastUi >= 150) post(line());
            if (rec || saveSoon) { buf.position(0); buf.get(px, 0, y0); if (y1 < n) { buf.position(y1); buf.get(px, y1, n - y1); } record(ft); if (saveSoon) { saveSoon = false; saveRecording("no free rounds"); } }
        } finally {
            img.close();
        }
    }
    private int ends, endN, carry; private double endT = -1;

    /** START or TEST was pressed. */
    private void begin() {
        brain.reset(); teleN = 0; ends = brain.ends; endT = -1; carry = 0; test = null; tapHandler.post(() -> queue.clear()); synchronized (went) { went.clear(); }
        brain.limit = Integer.MAX_VALUE; brain.maxAhead = 6; brain.burst = 0; brain.strict = false; brain.freshOnly = false; brain.learn = true; brain.hands = !testing; looks = 0; nextLook = 0;
        brain.level = Math.max(0, Math.min(1, prefs.getInt("level", 1))); brain.lat = prefs.getFloat("delay", brain.lat);      // starts with safe swipes in any case and gets quicker by itself
        int top = prefs.getInt("top", ParcelBrain.LEVEL.length - 1); for (int i = top + 1; i < ParcelBrain.LEVEL.length; i++) brain.blocked[i] = true;           // lengths that failed in the test stay out
    }
    private boolean saveSoon; private int looks; private double nextLook;

    private String line() {
        String v = "v" + VERSION + " · ";
        if (testing && test == null) return v + brain.state;
        if (test != null) return v + test.state;
        if (!brain.lock) return v + (last != null ? last + "\n" : "") + brain.state;
        return String.format(Locale.US, "%s%d sorted · %.1f per second · delay %.0f ms · %.1f ms%s", v, carry + brain.conf, brain.v / (80.7f * brain.s), brain.lat * 1000, msFrame, brain.retries > 0 ? " · " + brain.retries + " repeated" : "");
    }
    private String last;

    private void testOver() {
        final String m = test.report + (test.ok ? "\nNow press PLAY." : "\nDon't play for real yet. Send the parcel_debug zip from Download.");
        if (test.ok) prefs.edit().putInt("level", Math.min(1, test.single)).putInt("top", test.burstLevel >= 0 ? test.burstLevel : Math.max(0, test.single - 1)).putFloat("delay", brain.lat).apply();
        saveRecording("test"); test = null; stopFrom("v" + VERSION + " · " + m);
    }

    private void roundOver(final int n) {
        brain.log(String.format(Locale.US, "ROUND OVER: %d sorted, %d sent, %.1f per second, %d repeated, %d risky, delay %.3f, swipes of %d ms, good %s bad %s", n, brain.sent, brain.v / (80.7f * brain.s), brain.retries, brain.risky, brain.lat, ParcelBrain.LEVEL[brain.level][0], java.util.Arrays.toString(brain.good), java.util.Arrays.toString(brain.bad)));
        last = n + " sorted in the last round"; saveRecording("round over");
        if (n >= 5) stopFrom(String.format(Locale.US, "v%s · Round over: about %d sorted, %.1f per second at the end\n(details saved in Download/parcel_debug)", VERSION, n, brain.v / (80.7f * brain.s)));      // that one counted: hands off now
    }
    /** Stops the bot from the capture thread and leaves a message. */
    private void stopFrom(final String msg) {
        running = false; testing = false; main.post(() -> { buttons(); status.setText(msg); });
    }

    // ---------- the finger: swipes go out one after another, never two gestures at a time ----------
    private final java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>(); private boolean busy; private int gen; private final java.util.ArrayList<double[]> went = new java.util.ArrayList<>();
    private void order(int wrong) {
        final int n = brain.nq; final int[][] q = new int[n + (wrong >= 0 ? 1 : 0)][]; for (int i = 0; i < n; i++) q[i] = new int[]{brain.qId[i], brain.qDir[i], brain.level}; if (wrong >= 0) q[n] = new int[]{-1, wrong, 0};
        final boolean clear = brain.flush; tapHandler.post(() -> { if (clear) queue.clear(); for (int[] a : q) queue.add(a); pump(); });
    }
    private final float[] x0 = new float[10], fy0 = new float[10], x1 = new float[10], fy1 = new float[10];
    private void pump() {
        if (busy || queue.isEmpty()) return;
        int lv = queue.peek()[2], n = 0, ms = ParcelBrain.LEVEL[lv][0], every = ms + ParcelBrain.LEVEL[lv][1]; int[] ids = new int[8];
        while (n < 8 && !queue.isEmpty() && queue.peek()[2] == lv) {
            int[] q = queue.poll(); float y = 0.86f * realH, a = 0.16f * realW, c = 0.5f * realW;
            x0[n] = q[1] == ParcelBrain.LEFT ? c + a : q[1] == ParcelBrain.RIGHT ? c - a : c; x1[n] = q[1] == ParcelBrain.LEFT ? c - a : q[1] == ParcelBrain.RIGHT ? c + a : c;
            fy0[n] = q[1] == ParcelBrain.UP ? 0.90f * realH : y; fy1[n] = q[1] == ParcelBrain.UP ? 0.90f * realH - 2.1f * a : y; ids[n++] = q[0];
        }
        final int g = ++gen; busy = true; double t0 = System.nanoTime() / 1e9;
        boolean ok = TapAccessibility.swipes(x0, fy0, x1, fy1, n, ms, every, () -> tapHandler.postDelayed(() -> free(g), 2), tapHandler);
        synchronized (went) { for (int k = 0; k < n; k++) if (ids[k] >= 0) went.add(new double[]{ids[k], t0 + k * every / 1000.0}); }
        if (!ok) { busy = false; main.post(() -> status.setText("Swipe FAILED: turn Auto Tapper on in Settings > Accessibility")); return; }
        tapHandler.postDelayed(() -> free(g), n * every + 80);          // in case the system never reports back
    }
    private void free(int g) { if (g != gen || !busy) return; busy = false; pump(); }

    // last seconds of what the bot saw and wanted, for the debug zip
    private static final int TN = 900; private final float[][] tele = new float[TN][]; private int teleN = 0;
    private void note(double t) {
        float[] f = tele[teleN % TN]; if (f == null) f = tele[teleN % TN] = new float[14]; teleN++;
        f[0] = (float) (t - brain.startT); f[1] = brain.conf; f[2] = brain.sent; f[3] = brain.tgt; f[4] = (float) brain.place(brain.conf); f[5] = brain.v; f[6] = brain.colour(brain.conf); f[7] = brain.colour(brain.conf + 1); f[8] = brain.nq; f[9] = brain.nq > 0 ? brain.qDir[0] : -1; f[10] = brain.lat * 1000; f[11] = brain.level; f[12] = msFrame; f[13] = brain.risky;
    }
    private String teleText() {
        StringBuilder b = new StringBuilder("\nt, sorted, sent, bracket, place, speed, colour, next, swipes, dir, delay, level, ms, risky\n");
        for (int i = Math.max(0, teleN - TN); i < teleN; i++) { float[] f = tele[i % TN]; for (int k = 0; k < f.length; k++) b.append(k > 0 ? "," : "").append(String.format(Locale.US, k == 0 ? "%.3f" : k == 4 || k == 5 || k == 12 ? "%.1f" : "%.0f", f[k])); b.append('\n'); }
        return b.toString();
    }

    private long lastUi = 0;
    private void post(String msg) {
        long t = SystemClock.uptimeMillis();
        if (t - lastUi < 150) return;
        lastUi = t;
        main.post(() -> { if (!status.getText().toString().startsWith("Swipe FAILED")) status.setText(msg); });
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
                String name = "parcel_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        testBtn = button("TEST (free)"); runBtn = button("PLAY PARCEL PANIC");
        Button close = button("X");
        row.addView(testBtn); row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (260 * density));
        status.setText("v" + VERSION + " · open Parcel Panic. While it says 'Counts from 5 Pts', press TEST first");
        panel.addView(status); buttons();
        testBtn.setOnClickListener(v -> { if (running) { stopByHand(); return; } if (needPill) { trusted = true; needPill = false; } testing = true; last = null; resetReq = true; running = true; buttons(); status.setText("v" + VERSION + " · looking…"); });
        runBtn.setOnClickListener(v -> { if (running) { stopByHand(); return; } testing = needPill = trusted = false; last = null; resetReq = true; running = true; buttons(); status.setText("v" + VERSION + " · watching…"); });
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

    private volatile boolean needPill;
    private void stopByHand() { running = false; testing = false; buttons(); status.setText("Stopped · saved Download/parcel_debug zip"); saveRecording("stopped"); }
    private void buttons() {
        testBtn.setText(running ? "STOP" : "TEST (free)"); testBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(40, 90, 160));
        runBtn.setVisibility(running ? android.view.View.GONE : android.view.View.VISIBLE); runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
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
        String ch = "parcel";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Parcel Panic Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Parcel Panic Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(30, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(30, n);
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
