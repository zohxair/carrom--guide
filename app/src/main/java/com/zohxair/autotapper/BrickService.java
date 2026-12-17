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
 * Plays Brick: when the board is still, reads it, simulates the shot for every aim angle, then drags to aim,
 * reading the game's own dotted aim line and nudging the finger until it points exactly where it should, and
 * releases. Logic in {@link BrickBrain}.
 */
public class BrickService extends Service {
    private static final int SCALE = 2;
    private static final String VERSION = "14.7";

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
    private final BrickBrain brain = new BrickBrain();
    private byte[] px;
    private long cubeGone = 0;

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
        prefs = getSharedPreferences("brick", MODE_PRIVATE);
        model = prefs.getInt("model", 0);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels; realH = m.heightPixels;
        capW = realW / SCALE; capH = realH / SCALE;
        brain.w = capW; brain.h = capH;
        tapX = realW * 0.5f; tapY = realH * 0.6f;
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("brick");
        thread.start();
        Handler bgH = new Handler(thread.getLooper());
        bgH.post(BrickService::boostThisThread);
        tapThread = new HandlerThread("brickTap");
        tapThread.start();
        tapHandler = new Handler(tapThread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(BrickService.this::stopSelf); }
        }, bgH);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bgH);
        display = projection.createVirtualDisplay("brickbot", capW, capH, Math.max(1, m.densityDpi / SCALE),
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
            if (resetReq) { resetReq = false; state = WAIT; shots = 0; lastBoardOk = 0; brain.topY = -1; lastBoard = ""; }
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

            try { step(ft, ms); }
            catch (Throwable e) {
                brain.log(ms + " ERROR " + e);
                if (TapAccessibility.isHeld()) TapAccessibility.release();
                state = WAIT; stateT = ft;
            }
            if ((frameNo++ & 1) == 0) record(ft);
        } finally {
            img.close();
        }
    }

    // ---------- turn logic ----------
    private static final int WAIT = 0, AIM = 1, FLY = 2;
    private int state = WAIT, stable = 0, iter = 0, shots = 0;
    private long stableSince = 0, stateT = 0, lastBoardOk = 0;
    private String lastBoard = "";
    private float target, phi;
    private String bannedFor = "";
    private boolean nudged = false;
    private int model = 0;              // how the game turns the drag into an aim: 1 toward the finger (from the
                                        // launcher), 2 the drag direction, 3 opposite the drag (slingshot); 0 = not known yet
    private int probeStage = 0;
    private float p0x, p0y;             // where the finger went down (screen px)

    private float sx(float x) { return x * SCALE; }
    private float sy(float y) { return y * SCALE; }
    /** Finger position (screen px) that should aim at angle ph under the current model. */
    private float[] finger(float ph) {
        double a = Math.toRadians(ph);
        float c = (float) Math.cos(a), sn = (float) -Math.sin(a);
        float R = 230 * brain.u * SCALE, D = 160 * brain.u * SCALE;
        if (model == 2) return new float[]{p0x + D * c, p0y + D * sn};
        if (model == 3) return new float[]{p0x - D * c, p0y - D * sn};
        float lx = sx(brain.launchX), ly = sy(brain.launchY), m = 12;
        float W = realW - m, Hh = realH - m;
        if (c < -1e-3f) R = Math.min(R, (lx - m) / -c);
        if (c > 1e-3f) R = Math.min(R, (W - lx) / c);
        if (sn < -1e-3f) R = Math.min(R, (ly - m) / -sn);
        if (sn > 1e-3f) R = Math.min(R, (Hh - ly) / sn);
        R = Math.max(R, 30);
        return new float[]{lx + R * c, ly + R * sn};
    }

    private void step(long ft, long ms) {
        if (brain.topY < 0 && !brain.layout()) { post("Waiting for Brick… (" + brain.why + ")"); idle(ft, ms); return; }
        if (state == WAIT) {
            boolean ok = brain.layout() && brain.board();
            if (!ok) { stable = 0; idle(ft, ms); post("Watching… (" + brain.why + ")"); return; }
            if (brain.flying()) { lastBoard = ""; post("Balls still flying…"); return; }
            lastBoardOk = ft;
            String bs = brain.boardString() + brain.balls + "@" + Math.round(brain.launchX);
            if (!bs.equals(lastBoard)) { lastBoard = bs; stableSince = ft; }
            if (ft - stableSince < 350_000_000L || ft - stateT < 700_000_000L) return;
            if (!bs.equals(bannedFor)) { brain.nBanned = 0; bannedFor = bs; }
            brain.aimModel = model;
            long t0 = System.nanoTime();
            float d = brain.plan();
            brain.log(String.format(Locale.US, "%d board (balls %d at x %.0f):%n%s-> aim %.1f deg, score %.0f, clears %d, left on the last row %d (%.0f ms)",
                    ms, brain.balls, brain.launchX, brain.boardString(), d, brain.bestScore, brain.lastKills, brain.lastDanger, (System.nanoTime() - t0) / 1e6));
            target = d; iter = 0; phi = target; nudged = false;
            // finger down: for a known model straight where it should go, else a probe above the launcher
            if (model == 0) { p0x = sx(brain.launchX); p0y = sy(brain.launchY - 400 * brain.u); probeStage = 0; }
            else if (model == 1) {
                // finger down a little short of the spot, then slide onto it (it's a drag game)
                float[] f = finger(phi); float lx = sx(brain.launchX), ly = sy(brain.launchY);
                p0x = lx + (f[0] - lx) * 0.8f; p0y = ly + (f[1] - ly) * 0.8f;
            }
            else { p0x = sx(w2()); p0y = sy(brain.launchY - (model == 3 ? 420 : 300) * brain.u); }
            if (!TapAccessibility.press(p0x, p0y)) { main.post(() -> status.setText("Hold FAILED: turn Auto Tapper on in Settings > Accessibility")); return; }
            if (model >= 1) { TapAccessibility.moveTo(finger(phi)[0], finger(phi)[1], 40); }
            state = AIM; stateT = ft;
            post(String.format(Locale.US, "Aiming %.1f°…", target));
        } else if (state == AIM) {
            if (ft - stateT < 110_000_000L) return;                     // let the game draw the aim line
            if (model == 0) {
                // probe: slide right a little and see which way the aim line points
                if (probeStage == 0) { TapAccessibility.moveTo(p0x + 50 * brain.u * SCALE, p0y, 30); probeStage = 1; stateT = ft; return; }
                if (!brain.readAim()) {
                    if (probeStage == 1) { TapAccessibility.moveTo(p0x + 110 * brain.u * SCALE, p0y, 30); probeStage = 2; stateT = ft; return; }
                    brain.log(ms + " no aim line while dragging; trying 'toward the finger'");
                    model = 1;
                } else {
                    float a = brain.aimSeen;
                    model = (a > 55 && a < 110) ? 1 : (a <= 55 ? 2 : 3);
                    brain.log(String.format(Locale.US, "%d drag probe: aim %.1f -> model %d", ms, a, model));
                }
                prefs.edit().putInt("model", model).apply();
                phi = target;
                float[] f = finger(phi);
                TapAccessibility.moveTo(f[0], f[1], 40);
                stateT = ft; return;
            }
            if (!brain.readAim()) {
                // no aim line: the game may want the finger to move first - slide it a bit further out along the shot
                if (!nudged && ft - stateT > 250_000_000L) {
                    nudged = true;
                    float[] f = finger(phi);
                    float lx = sx(brain.launchX), ly = sy(brain.launchY);
                    TapAccessibility.moveTo(f[0] + (f[0] - lx) * 0.25f, f[1] + (f[1] - ly) * 0.25f, 40);
                    return;
                }
                if (ft - stateT > 700_000_000L) {
                    // still nothing: this angle can't be aimed from here. Lift the finger (no shot) and plan another
                    brain.log(String.format(Locale.US, "%d no aim line for %.1f deg: trying another angle", ms, target));
                    TapAccessibility.release();
                    if (brain.nBanned < brain.banned.length) brain.banned[brain.nBanned++] = target;
                    state = WAIT; stateT = ft - 700_000_000L; stableSince = ft - 400_000_000L;
                }
                return;
            }
            float e = target - brain.aimSeen;
            while (e > 180) e -= 360; while (e < -180) e += 360;
            brain.log(String.format(Locale.US, "%d aim: want %.1f see %.1f (finger for %.1f)", ms, target, brain.aimSeen, phi));
            if (Math.abs(e) < 0.35f || (iter >= 12 && Math.abs(e) < 2f) || iter >= 20) {
                TapAccessibility.release();
                shots++; state = FLY; stateT = ft;
                post(String.format(Locale.US, "Shot %d at %.1f° (clears %d)", shots, brain.aimSeen, brain.lastKills));
                return;
            }
            phi += e;
            if (Math.abs(e) > 25 && iter >= 2) { model = 0; prefs.edit().putInt("model", 0).apply(); }   // model was wrong: re-probe next shot
            float[] f = finger(phi);
            TapAccessibility.moveTo(f[0], f[1], 25);
            iter++; stateT = ft;
        } else if (state == FLY) {
            if (ft - stateT > 800_000_000L) { state = WAIT; stateT = ft - 700_000_000L; lastBoard = ""; }
        }
    }

    private float w2() { return brain.w / 2f; }

    private void idle(long ft, long ms) {
        if (lastBoardOk > 0 && ft - lastBoardOk > 10_000_000_000L && shots > 0) gameOver(ms);
    }

    private static String t(float v) { return v > 9 ? "∞" : String.format(Locale.US, "%.2fs", v); }

    private void gameOver(long ms) {
        brain.log(ms + " GAME OVER after " + shots + " shots");
        if (TapAccessibility.isHeld()) TapAccessibility.release();
        saveRecording("game over");
        shots = 0; lastBoardOk = 0; state = WAIT; brain.topY = -1;
        main.post(() -> status.setText("Game over (debug zip saved)"));
        lastUi = SystemClock.uptimeMillis() + 3000;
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
                + String.format(Locale.US, "v%s screen %dx%d capture %dx%d\n", VERSION, realW, realH, capW, capH) + blog;
        final long t0 = recStart;
        new Thread(() -> {
            try {
                String name = "brick_debug_" + new java.text.SimpleDateFormat("HHmmss", Locale.US).format(new java.util.Date()) + ".zip";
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
        runBtn = button("START");
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setTextSize(11);
        status.setMaxWidth((int) (260 * density));
        status.setText("v" + VERSION + " · open Brick, tap START");
        panel.addView(status);
        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { resetReq = true; status.setText("v" + VERSION + " · watching…"); }
            else {
                if (TapAccessibility.isHeld()) TapAccessibility.release();
                status.setText("Stopped · saved Download/brick_debug zip"); saveRecording("stopped");
            }
        });
        close.setOnClickListener(v -> { if (running) saveRecording("closed"); running = false; if (TapAccessibility.isHeld()) TapAccessibility.release(); stopSelf(); });
        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;       // top-left, in the sky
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
        String ch = "brick";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Brick Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Brick Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(14, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(14, n);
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
