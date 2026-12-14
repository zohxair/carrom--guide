package com.zohxair.autotapper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Plays ZigZag: finds the black ball, measures how far the yellow path continues in the direction the
 * ball is rolling, and taps so the turn lands when the ball is in the corner tile.
 * Nothing is drawn over the game except the small control panel, because the screen capture would see it.
 * Calibrated from a screen recording of the PlayUs ZigZag game (1080x2340).
 */
public class ZigService extends Service {
    private static final int SCALE = 2;            // capture at half resolution
    // Rolling directions on screen near the ball (camera is fixed): measured from the path edges.
    // starting guesses for the two rolling directions; re-measured from the path edges while playing
    private float rx = 0.906f, ry = -0.423f;     // up-right
    private float lx = -0.755f, ly = -0.656f;    // up-left
    private static final float PROBE_START_W = 0.04f;       // start clear of the ball
    private float latency = 0.10f;                 // screen frame -> game reacts to our tap, seconds (learned)

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status, adjLabel;
    private Button runBtn;

    private int realW, realH;
    private volatile boolean running = false;
    private volatile int adjust = 0;               // capture px added to the turn distance (+ = turn earlier)

    // tracking (capture thread)
    // probe history for both directions (to see which one is shrinking = the way it rolls)
    private final float[] pT = new float[5], pR = new float[5], pL = new float[5];
    private int pn = 0;
    private final float[] tT = new float[6], tD = new float[6];   // travel-probe history (speed)
    private int tn = 0;
    private long t0 = 0;
    private int dir = 0;                           // +1 up-right, -1 up-left
    private float vg = 0;                          // speed along the path, capture px/s (kept across turns)
    private float lockUntil = -9, forceUntil = -9;
    private float D0 = -1;                         // corner size, measured when the next branch opens
    private int fresh = 0, glitches = 0, calibN = 0, frameN = 0;
    private final float[][] shortH = new float[2][40];     // usual 'side' probe length, per direction
    private final int[] shortN = new int[2], shortP = new int[2];
    private final float[] cornerH = new float[15];
    private final float[] latH = new float[15];
    private int latN = 0, latP = 0;
    private float tapT = -1, tapAge = 0, newAtTap = 0;   // for measuring when the turn really happened
    private android.content.SharedPreferences prefs;
    private int cornerN = 0, cornerP = 0;
    private int taps = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        prefs = getSharedPreferences("zig", MODE_PRIVATE);
        latency = prefs.getFloat("latency", 0.10f);
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels;
        realH = m.heightPixels;
        buildOverlay();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        thread = new HandlerThread("zig");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(ZigService.this::stopSelf); }
        }, bg);

        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("zigbot", w, h, m.densityDpi / SCALE,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    // ---------- vision ----------
    private ByteBuffer buf;
    private int rs, ps;

    private int px(int x, int y) {
        int o = y * rs + x * ps;
        return ((buf.get(o) & 0xff) << 16) | ((buf.get(o + 1) & 0xff) << 8) | (buf.get(o + 2) & 0xff);
    }
    private static boolean isTop(int c) {          // lit top face of the path
        return (c >> 16 & 0xff) > 200 && (c >> 8 & 0xff) > 170 && (c & 0xff) < 170;
    }
    private static boolean isBall(int c) {
        return (c >> 16 & 0xff) < 70 && (c >> 8 & 0xff) < 70 && (c & 0xff) < 80;
    }

    private int probe(float bx, float by, float dx, float dy, int w, int h) {
        int start = Math.round(w * PROBE_START_W), max = (int) (w * 0.45f), miss = 0;
        for (int k = start; k < max; k++) {
            int x = Math.round(bx + dx * k), y = Math.round(by + dy * k);
            if (x < 0 || y < 0 || x >= w || y >= h) return k - miss;
            if (!isTop(px(x, y))) { if (++miss >= 3) return k - 2; }
            else miss = 0;
        }
        return max;
    }

    /** Measure the two path directions from the slopes of the path's edges above the ball. */
    private void calibrate(float by, int w, int h) {
        int y0 = Math.max(1, (int) (by - 0.30f * h)), y1 = (int) by;
        List<Float> sr = new ArrayList<>(), sl = new ArrayList<>();
        int[] prevEdges = null;
        int[][] edges = new int[(y1 - y0) / 2 + 2][];
        int idx = 0;
        for (int y = y0; y < y1; y += 2) {
            int[] e = new int[64]; int n = 0;
            boolean prev = isTop(px(0, y));
            for (int x = 1; x < w && n < 64; x++) { boolean c = isTop(px(x, y)); if (c != prev) e[n++] = x; prev = c; }
            edges[idx++] = Arrays.copyOf(e, n);
        }
        for (int i = 3; i < idx; i++) {                    // compare with the row 6 px above
            int[] cur = edges[i], up = edges[i - 3];
            for (int x : cur) {
                int found = -1, cnt = 0;
                for (int u : up) if (Math.abs(u - x) <= 18) { found = u; cnt++; }
                if (cnt != 1) continue;
                float m = (found - x) / 6f;
                if (m > 0.25f && m < 4f) sr.add(m); else if (m < -0.25f && m > -4f) sl.add(m);
            }
        }
        if (sr.size() < 20 || sl.size() < 20) return;
        Collections.sort(sr); Collections.sort(sl);
        float mr = sr.get(sr.size() / 2), ml = sl.get(sl.size() / 2);
        float nr = (float) Math.hypot(mr, 1), nl = (float) Math.hypot(ml, 1);
        float a = calibN < 5 ? 0.3f : 0.05f;
        rx = (1 - a) * rx + a * mr / nr; ry = (1 - a) * ry + a * -1f / nr;
        lx = (1 - a) * lx + a * ml / nl; ly = (1 - a) * ly + a * -1f / nl;
        float q = (float) Math.hypot(rx, ry); rx /= q; ry /= q;
        q = (float) Math.hypot(lx, ly); lx /= q; ly /= q;
        calibN++;
    }

    private static float median(float[] a, int n) {
        float[] c = Arrays.copyOf(a, n); Arrays.sort(c); return c[n / 2];
    }
    private static float slope(float[] t, float[] v, int n) {
        float mt = 0, mv = 0;
        for (int i = 0; i < n; i++) { mt += t[i]; mv += v[i]; }
        mt /= n; mv /= n;
        float num = 0, den = 0;
        for (int i = 0; i < n; i++) { num += (t[i] - mt) * (v[i] - mv); den += (t[i] - mt) * (t[i] - mt); }
        return den > 0 ? num / den : 0;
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
            int w = img.getWidth(), h = img.getHeight();
            long nowNs = System.nanoTime(), ftNs = img.getTimestamp();
            if (Math.abs(nowNs - ftNs) > 500_000_000L) ftNs = nowNs - 8_000_000L;
            if (t0 == 0) t0 = ftNs;
            float t = (ftNs - t0) / 1e9f;

            // 1. ball: centroid of near-black pixels in the middle band of the screen
            long sx = 0, sy = 0; int n = 0;
            int y0 = (int) (h * 0.30f), y1 = (int) (h * 0.88f);
            for (int y = y0; y < y1; y += 2)
                for (int x = 4; x < w - 4; x += 2)
                    if (isBall(px(x, y))) { sx += x; sy += y; n++; }
            float expected = 0.00166f * w * w / 4f;
            if (n < expected * 0.3f || n > expected * 4f) { pn = 0; tn = 0; post("Looking for the ball…"); return; }
            float bx = (float) sx / n, by = (float) sy / n;

            // 2. path directions (from the edges), every few frames
            if (frameN++ % 4 == 0) calibrate(by, w, h);

            // 3. how far the path continues along each direction
            int dR = probe(bx, by, rx, ry, w, h), dL = probe(bx, by, lx, ly, w, h);
            if (pn == pT.length) { System.arraycopy(pT, 1, pT, 0, pn - 1); System.arraycopy(pR, 1, pR, 0, pn - 1); System.arraycopy(pL, 1, pL, 0, pn - 1); pn--; }
            pT[pn] = t; pR[pn] = dR; pL[pn] = dL; pn++;
            boolean locked = t < lockUntil;
            if (pn < 3) return;

            // 4. the way it rolls = the probe that is shrinking
            float sR = slope(pT, pR, pn), sL = slope(pT, pL, pn);
            int travel = dir;
            if (!locked && t >= forceUntil && Math.min(sR, sL) < -0.03f * w) travel = sR < sL ? 1 : -1;
            if (travel == 0) { post("Waiting for the ball to roll"); return; }
            float dT = travel > 0 ? dR : dL, dO = travel > 0 ? dL : dR;
            if (travel != dir) { dir = travel; tn = 0; D0 = -1; fresh = 0; }

            // ignore one-frame glitches in the probe (dark specks, the ball's edge)
            if (!locked && tn >= 3) {
                float sl = slope(tT, tD, tn), mt = 0, md = 0;
                for (int i = 0; i < tn; i++) { mt += tT[i]; md += tD[i]; }
                float pred = md / tn + sl * (t - mt / tn);
                if (Math.abs(dT - pred) > 10 && dT < pred && glitches < 2) { glitches++; return; }
                if (glitches >= 2 && Math.abs(dT - pred) > 10) tn = 0;
            }
            if (!locked) {
            glitches = 0;
            if (tn == tT.length) { System.arraycopy(tT, 1, tT, 0, tn - 1); System.arraycopy(tD, 1, tD, 0, tn - 1); tn--; }
            tT[tn] = t; tD[tn] = dT; tn++;
            if (tn >= 3) { float vm = -slope(tT, tD, tn); if (vm > 0) vg = vg == 0 ? vm : 0.7f * vg + 0.3f * vm; }
            }

            if (tapT >= 0) {
                float dNew = dT;                                   // dir was flipped at the tap
                if (!locked && dNew < newAtTap - 6 && vg > 0) {
                    float turnT = t - (newAtTap - dNew) / vg;      // when it started rolling the new way
                    float lat = turnT - tapT - tapAge;
                    if (lat > 0.03f && lat < 0.25f) {
                        latH[latP] = lat; latP = (latP + 1) % latH.length; latN = Math.min(latN + 1, latH.length);
                        if (latN >= 3) latency = Math.max(0.05f, Math.min(0.20f, median(latH, latN)));
                        prefs.edit().putFloat("latency", latency).apply();
                    }
                    tapT = -1;
                } else if (t - tapT > 0.5f) tapT = -1;
            }

            if (locked) { post("Turning…"); return; }

            // 5. corner: when the next branch opens, the distance left ahead is the corner's size
            int oi = travel > 0 ? 1 : 0;                       // index of the other direction
            float usualSide = shortN[oi] >= 5 ? median(shortH[oi], shortN[oi]) : 30f * w / 540f;
            float usualCorner = cornerN >= 3 ? median(cornerH, cornerN) : 50f * w / 540f;
            if (D0 < 0) {
                if (dO > 1.5f * usualSide + 6) {
                    D0 = fresh > 0 ? dT : Math.min(dT, usualCorner);
                    if (fresh > 0) { cornerH[cornerP] = dT; cornerP = (cornerP + 1) % cornerH.length; cornerN = Math.min(cornerN + 1, cornerH.length); }
                } else {
                    shortH[oi][shortP[oi]] = dO; shortP[oi] = (shortP[oi] + 1) % shortH[oi].length; shortN[oi] = Math.min(shortN[oi] + 1, shortH[oi].length);
                    fresh++;
                }
            }

            // 6. turn in the middle of the corner, early by the tap delay
            float lead = vg * (latency + (nowNs - ftNs) / 1e9f);
            if (D0 > 0 && dT - lead <= D0 / 2f + adjust) {
                tapT = t; tapAge = (nowNs - ftNs) / 1e9f; newAtTap = dO;
                boolean ok = TapAccessibility.tap(realW / 2f, realH * 0.75f);
                taps++;
                dir = -dir; tn = 0; D0 = -1; fresh = 0;
                lockUntil = t + latency + 0.03f; forceUntil = t + latency + 0.15f;
                if (!ok) main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
            }
            post("Running · taps " + taps + " · delay " + (int) (latency * 1000) + "ms · corner " + (D0 > 0 ? (int) D0 : 0));
        } finally {
            img.close();
        }
    }

    private long lastUi = 0;
    private void post(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 80) return;
        lastUi = now;
        main.post(() -> status.setText(msg));
    }

    // ---------- UI ----------
    private void buildOverlay() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(230, 120, 120, 135));   // not dark: must never look like the black ball
        int pad = (int) (6 * density);
        panel.setPadding(pad, pad, pad, pad);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView handle = new TextView(this);
        handle.setText(" ≡ ");
        handle.setTextColor(Color.WHITE);
        handle.setTextSize(22);
        row.addView(handle);
        runBtn = button("START");
        runBtn.setTextSize(18);
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        Button earlier = button("EARLIER");
        adjLabel = new TextView(this);
        adjLabel.setTextColor(Color.WHITE);
        Button later = button("LATER");
        row2.addView(earlier); row2.addView(adjLabel); row2.addView(later);
        panel.addView(row2);

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setText("Open ZigZag, tap START, then start the round");
        panel.addView(status);
        updateAdj();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { pn = 0; tn = 0; t0 = 0; dir = 0; D0 = -1; fresh = 0; lockUntil = -9; forceUntil = -9; taps = 0; vg = 0; tapT = -1; }
            else status.setText("Stopped");
        });
        earlier.setOnClickListener(v -> { adjust = Math.min(40, adjust + 2); updateAdj(); });
        later.setOnClickListener(v -> { adjust = Math.max(-20, adjust - 2); updateAdj(); });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (30 * density);
        wm.addView(panel, panelLp);

        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    panelLp.x = ox + (int) (e.getRawX() - sx);
                    panelLp.y = oy + (int) (e.getRawY() - sy);
                    wm.updateViewLayout(panel, panelLp);
                }
                return true;
            }
        });
    }

    private void updateAdj() { adjLabel.setText(" " + (adjust > 0 ? "+" : "") + adjust + " "); }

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
        String ch = "zig";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "ZigZag Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("ZigZag Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(3, n);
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
