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
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays "Piano": white tiles scroll down 4 lanes; tap each before it leaves the bottom; tapping empty space
 * ends the game. Each frame the bot finds the white tiles, measures the scroll speed, and taps the lowest
 * untapped tile in the middle of where it will be when the tap lands. Safety: it only taps on the game
 * screen (dark purple background) while the tiles are actually scrolling, never taps the same tile twice,
 * and stops for good when a red tile (game over) appears.
 * Calibrated from a screen recording of the game on a 1080x2340 phone.
 */
public class PianoService extends Service {
    private static final int SCALE = 2;
    private static final float TOP_F = 0.244f;       // play area starts under the score bar
    private static final float TILE_F = 0.189f;      // tile height as a fraction of screen height
    private static final float LATENCY = 0.07f;      // s, frame -> tap lands
    private static final long PRESS_MS = 30, GAP_NS = 45_000_000L;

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

    private int realW, realH;
    private volatile boolean running = false;
    private volatile int panL = -1, panT = -1, panR = -1, panB = -1;

    // tracking (capture thread)
    private float v = 0;                    // scroll speed, capture px/s
    private long prevFt = 0;
    private int[][] prevTiles = null;
    private final List<float[]> pending = new ArrayList<>();   // {lane, y, timeNs}
    private long lastTapNs = 0;
    private int taps = 0;

    // ---- flight recorder: last ~2 s of small frames + decisions, saved to Downloads at game over ----
    private static final int REC = 120, RS = 3;          // frames kept, extra downscale
    private byte[][] recFrames;
    private final long[] recT = new long[REC];
    private int recW, recH, recPos = 0, recN = 0;
    private final String[] logRing = new String[1500];
    private int logPos = 0, logN = 0;
    private long recStart = 0;
    private void log(String s) { logRing[logPos] = s; logPos = (logPos + 1) % logRing.length; logN = Math.min(logN + 1, logRing.length); }

    private void record(long ft) {
        if (recFrames == null) { recW = W / RS; recH = H / RS; recFrames = new byte[REC][recW * recH * 3]; }
        byte[] d = recFrames[recPos];
        int k = 0;
        for (int y = 0; y < recH; y++) {
            int o0 = (y * RS) * rs;
            for (int x = 0; x < recW; x++) {
                int o = o0 + (x * RS) * ps;
                d[k++] = buf.get(o); d[k++] = buf.get(o + 1); d[k++] = buf.get(o + 2);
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
        for (int i = 0; i < logN; i++) lg.append(logRing[(logPos - logN + i + logRing.length) % logRing.length]).append('\n');
        new Thread(() -> {
            try {
                String name = "piano_debug_" + new java.text.SimpleDateFormat("HHmmss", java.util.Locale.US).format(new java.util.Date()) + ".zip";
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
                        zip.putNextEntry(new java.util.zip.ZipEntry(String.format(java.util.Locale.US, "f%03d_%d.jpg", i, (ts[i] - recStart) / 1_000_000L)));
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

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels;
        realH = m.heightPixels;
        buildPanel();
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("piano", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(PianoService.this::stopSelf); }
        }, bg);
        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("pianobot", w, h, m.densityDpi / SCALE,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    // ---------- pixels ----------
    private ByteBuffer buf;
    private int rs, ps, W, H;
    private int px(int x, int y) {
        int o = y * rs + x * ps;
        return ((buf.get(o) & 0xff) << 16) | ((buf.get(o + 1) & 0xff) << 8) | (buf.get(o + 2) & 0xff);
    }
    private boolean inPanel(int x, int y) { return x >= panL && x <= panR && y >= panT && y <= panB; }
    private static boolean isWhite(int c) { return Math.min(c >> 16 & 0xff, Math.min(c >> 8 & 0xff, c & 0xff)) > 215; }
    private static boolean isBg(int c) {           // any dark background (the theme may change as it speeds up)
        return Math.max(c >> 16 & 0xff, Math.max(c >> 8 & 0xff, c & 0xff)) < 110;
    }
    private static boolean isRed(int c) { return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) < 110 && (c & 0xff) < 110; }

    /** White tiles as {lane, top, bottom} (capture px), only runs tall enough to be tiles. */
    private int[][] findTiles(int top) {
        List<int[]> out = new ArrayList<>();
        int minRun = (int) (0.08f * H);
        for (int lane = 0; lane < 4; lane++) {
            int xa = (int) ((lane + 0.25f) * W / 4), xb = (int) ((lane + 0.5f) * W / 4), xc = (int) ((lane + 0.75f) * W / 4);
            int s = -1;
            for (int y = top; y <= H; y++) {
                boolean wv = y < H && !inPanel(xb, y) && isWhite(px(xa, y)) && isWhite(px(xb, y)) && isWhite(px(xc, y));
                if (wv && s < 0) s = y;
                if (!wv && s >= 0) {
                    int len = y - s;
                    if (len >= minRun) {
                        // two tiles touching in one lane look like one long tile: split it
                        int k = Math.max(1, Math.round(len / (TILE_F * H)));
                        if (len < 1.3f * TILE_F * H) k = 1;
                        for (int j = 0; j < k; j++) out.add(new int[]{lane, s + j * len / k, s + (j + 1) * len / k - 1});
                    }
                    s = -1;
                }
            }
        }
        return out.toArray(new int[0][]);
    }

    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            Image.Plane plane = img.getPlanes()[0];
            buf = plane.getBuffer();
            rs = plane.getRowStride();
            ps = plane.getPixelStride();
            W = img.getWidth(); H = img.getHeight();
            long now = System.nanoTime(), ft = img.getTimestamp();
            if (Math.abs(now - ft) > 500_000_000L) ft = now - 8_000_000L;
            int top = (int) (TOP_F * H);
            float tile = TILE_F * H;
            if (recStart == 0) recStart = ft;
            record(ft);

            // is this the game screen? (mostly dark purple play area) and is a red tile showing?
            int bgN = 0, all = 0, redN = 0;
            for (int gy = 0; gy < 24; gy++) {
                int y = top + 10 + gy * (H - top - 20) / 23;
                for (int gx = 0; gx < 16; gx++) {
                    int x = 10 + gx * (W - 20) / 15;
                    if (inPanel(x, y)) continue;
                    int c = px(x, y);
                    all++;
                    if (isBg(c)) bgN++;
                    if (isRed(c)) redN++;
                }
            }
            if (all == 0 || bgN < all / 2) {
                if (taps > 0) log(String.format(java.util.Locale.US, "%d NOT GAME SCREEN bg=%d/%d", (ft - recStart) / 1_000_000L, bgN, all));
                prevTiles = null; v = 0; post("Waiting for the game screen…"); return;
            }
            if (redN >= 3) {
                if (taps > 0) {           // a red tile = game over: stop so we never tap the menus
                    running = false;
                    log(String.format(java.util.Locale.US, "%d RED (game over) red=%d", (ft - recStart) / 1_000_000L, redN));
                    saveRecording("red tile seen after " + taps + " taps");
                    main.post(() -> {
                        runBtn.setText("START PIANO");
                        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
                        status.setText("Game over · " + taps + " taps · stopped");
                    });
                }
                return;
            }

            int[][] tiles = findTiles(top);

            // scroll speed from tile edges that are fully on screen, matched to the previous frame
            if (prevTiles != null && ft > prevFt) {
                float dt = (ft - prevFt) / 1e9f;
                List<Float> ds = new ArrayList<>();
                for (int[] t : tiles)
                    for (int[] p : prevTiles) {
                        if (p[0] != t[0]) continue;
                        int de = t[2] - p[2], dsx = t[1] - p[1];
                        if (t[2] < H - 2 && p[2] < H - 2 && de >= 0 && de < 0.3f * tile) ds.add(de / dt);
                        else if (t[1] > top + 2 && p[1] > top + 2 && dsx >= 0 && dsx < 0.3f * tile) ds.add(dsx / dt);
                    }
                if (!ds.isEmpty()) {
                    java.util.Collections.sort(ds);
                    float med = ds.get(ds.size() / 2);
                    if (med >= 0 && med < 5000) v = v > 0 ? 0.6f * v + 0.4f * med : med;
                }
            }
            prevTiles = tiles; prevFt = ft;
            StringBuilder tl = new StringBuilder();
            for (int[] t : tiles) tl.append(' ').append(t[0]).append(':').append(t[1]).append('-').append(t[2]);
            log(String.format(java.util.Locale.US, "%d v=%.0f lag=%.1fms tiles%s", (ft - recStart) / 1_000_000L, v, (now - ft) / 1e6, tl));
            if (tiles.length == 0) { post("No tiles · taps " + taps); return; }
            if (v < 50) { post("Waiting for tiles to scroll…"); return; }

            // forget old taps, move remembered ones with the scroll
            for (int i = pending.size() - 1; i >= 0; i--) if (now - (long) pending.get(i)[2] > 300_000_000L) pending.remove(i);

            // lowest tile first
            java.util.Arrays.sort(tiles, (a, b) -> b[2] - a[2]);
            for (int[] t : tiles) {
                int lane = t[0];
                float c = (t[1] + t[2]) / 2f;
                boolean done = false;
                for (float[] p : pending) {
                    float py = p[1] + v * (now - (long) p[2]) / 1e9f;
                    if ((int) p[0] == lane && Math.abs(py - c) < 0.6f * tile) { done = true; break; }
                }
                if (done) continue;                                    // already tapped, waiting for it to dim
                if (t[2] - t[1] < 0.5f * tile && t[2] < H - 3) break;  // still entering at the top
                if (now - lastTapNs < GAP_NS) break;
                float ahead = v * ((now - ft) / 1e9f + LATENCY);       // how far it moves before the tap lands
                float ty = Math.min(c + ahead, Math.min(t[2] + ahead - 0.1f * tile, H - 8));
                ty = Math.max(ty, top + 4);
                float tx = (lane + 0.5f) * W / 4;
                lastTapNs = now;
                pending.add(new float[]{lane, ty - ahead, now});
                log(String.format(java.util.Locale.US, "   TAP lane %d at y=%.0f (tile %d-%d, ahead %.0f)", lane, ty, t[1], t[2], ahead));
                if (TapAccessibility.tap(tx * SCALE, ty * SCALE, PRESS_MS)) taps++;
                else main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
                break;
            }
            post("Playing · taps " + taps + " · speed " + (int) (v * SCALE));
        } finally {
            img.close();
        }
    }

    private long lastUi = 0;
    private void post(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 150) return;
        lastUi = now;
        main.post(() -> { if (!status.getText().toString().startsWith("Tap FAILED")) status.setText(msg); });
    }

    // ---------- UI ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(235, 70, 70, 70));
        int pad = (int) (4 * density);
        panel.setPadding(pad, pad, pad, pad);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView handle = new TextView(this);
        handle.setText(" ≡ ");
        handle.setTextColor(Color.LTGRAY);
        handle.setTextSize(20);
        row.addView(handle);
        runBtn = button("START PIANO");
        runBtn.setTextSize(16);
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setMaxWidth((int) (200 * density));
        status.setText("v" + BuildConfig.VERSION_NAME + " · Tap START, then start Piano");
        panel.addView(status);

        runBtn.setOnClickListener(v0 -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START PIANO");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { taps = 0; v = 0; prevTiles = null; pending.clear(); recN = 0; logN = 0; recStart = 0; status.setText("Waiting for the game screen…"); }
            else { status.setText("Stopped"); if (taps > 0) saveRecording("stopped by user after " + taps + " taps"); }
        });
        close.setOnClickListener(v0 -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (30 * density);
        wm.addView(panel, panelLp);
        panel.addOnLayoutChangeListener((vv, l, t, r, b, ol, ot, orr, ob) -> updatePanelBounds());
        main.postDelayed(this::updatePanelBounds, 300);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View vv, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    panelLp.x = ox + (int) (e.getRawX() - sx);
                    panelLp.y = oy + (int) (e.getRawY() - sy);
                    wm.updateViewLayout(panel, panelLp);
                    main.postDelayed(PianoService.this::updatePanelBounds, 50);
                }
                return true;
            }
        });
    }

    private void updatePanelBounds() {
        int[] loc = new int[2];
        panel.getLocationOnScreen(loc);
        int m = 4 * SCALE;
        panL = (loc[0] - m) / SCALE; panT = (loc[1] - m) / SCALE;
        panR = (loc[0] + panel.getWidth() + m) / SCALE; panB = (loc[1] + panel.getHeight() + m) / SCALE;
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int p = (int) (8 * density);
        b.setPadding(p, 0, p, 0);
        return b;
    }

    private void startAsForeground() {
        String ch = "piano";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Piano Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Piano Bot is running")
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
