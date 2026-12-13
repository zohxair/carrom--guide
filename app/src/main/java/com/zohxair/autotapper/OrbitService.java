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
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Plays the orbit game: a ball circles on an outer or inner ring, red arcs appear on the rings about 135
 * degrees ahead, and a tap switches rings. Every frame the bot reads the ball and all arcs, then plans
 * (exact search over time, both rings, the switch duration and the tap delay) whether some sequence of
 * switches gets past everything visible. It only taps when waiting would leave no safe route, with a
 * safety buffer. It measures the real tap delay and switch time from its own switches (saved).
 * Nothing is drawn over the game except the small control panel, because the screen capture would see it.
 */
public class OrbitService extends Service {
    private static final int SCALE = 2;
    private static final float SLACK = 0.12f;          // s of spare time kept before the last safe moment
    private static final float HORIZON_DEG = 150f;     // arcs appear ~135 deg ahead
    private static final float[] MARGIN_DEG = {5f, 6f}; // ball size + safety, outer / inner ring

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

    private int realW, realH;
    private volatile boolean running = false;
    private volatile int panL = -1, panT = -1, panR = -1, panB = -1;

    // geometry (capture px), from this phone's layout, refined from the ball's path
    private float cx, cy, rOut, rIn;
    private final List<float[]> ringPts = new ArrayList<>();

    // learned timing
    private float lat = 0.07f, tsw = 0.13f;
    private final float[] latH = new float[15], tswH = new float[15];
    private int latN = 0, latP = 0, tswN = 0, tswP = 0;

    // tracking
    private final double[] hT = new double[12], hA = new double[12];
    private int hn = 0;
    private double t0ns = 0;
    private int lastRing = -1;
    private double tapDecisionT = -1, transStartT = -1;
    private int tapFromRing = -1;
    private int taps = 0;
    private String why = "";

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("orbit", MODE_PRIVATE);
        lat = prefs.getFloat("lat", 0.07f);
        tsw = prefs.getFloat("tsw", 0.13f);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        realW = m.widthPixels;
        realH = m.heightPixels;
        int w = realW / SCALE, h = realH / SCALE;
        // layout measured on a 1080x2340 screen
        cx = 0.5f * w; cy = 0.6256f * h; rOut = 0.398f * w; rIn = 0.2407f * w;
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("orbit", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(OrbitService.this::stopSelf); }
        }, bg);
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("orbitbot", w, h, m.densityDpi / SCALE,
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
    private static int minCh(int c) { return Math.min(c >> 16 & 0xff, Math.min(c >> 8 & 0xff, c & 0xff)); }
    private static boolean isRed(int c) { return (c >> 16 & 0xff) > 190 && (c >> 8 & 0xff) < 120 && (c & 0xff) < 170; }

    /** Red arcs on a ring as [start, end] angles in degrees (end may exceed 360). */
    private List<float[]> readArcs(float R) {
        boolean[] red = new boolean[720];
        for (int i = 0; i < 720; i++) {
            double a = Math.toRadians(i * 0.5);
            double ca = Math.cos(a), sa = Math.sin(a);
            for (int dr = -3; dr <= 3; dr += 3) {
                int x = (int) Math.round(cx + (R + dr) * ca), y = (int) Math.round(cy + (R + dr) * sa);
                if (x < 0 || y < 0 || x >= W || y >= H || inPanel(x, y)) continue;
                if (isRed(px(x, y))) { red[i] = true; break; }
            }
        }
        // close 1-2 bin gaps
        for (int i = 0; i < 720; i++) if (!red[i] && red[(i + 719) % 720] && (red[(i + 1) % 720] || red[(i + 2) % 720])) red[i] = true;
        List<float[]> out = new ArrayList<>();
        int start = -1;
        for (int i = 0; i < 720; i++) if (!red[i]) { start = i; break; }
        if (start < 0) { out.add(new float[]{0, 360}); return out; }
        int n = 0;
        while (n < 720) {
            int j = (start + n) % 720;
            if (red[j]) {
                int s = start + n;
                while (n < 720 && red[(start + n) % 720]) n++;
                int e = start + n - 1;
                if (e - s >= 2) out.add(new float[]{(s % 720) * 0.5f, (s % 720) * 0.5f + (e - s) * 0.5f});
            } else n++;
        }
        return out;
    }

    // ---------- main loop ----------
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
            long ftn = img.getTimestamp(), nown = System.nanoTime();
            if (Math.abs(nown - ftn) > 500_000_000L) ftn = nown - 8_000_000L;
            if (t0ns == 0) t0ns = ftn;
            double t = (ftn - t0ns) / 1e9;

            // ball: brightest near-white spot between the rings, then the centre of its bright core
            float gap = rOut - rIn;
            float rMin = rIn - 0.3f * gap, rMax = rOut + 0.3f * gap;
            int x0 = Math.max(0, (int) (cx - rMax)), x1 = Math.min(W - 1, (int) (cx + rMax));
            int y0 = Math.max(0, (int) (cy - rMax)), y1 = Math.min(H - 1, (int) (cy + rMax));
            int cand = 0, peak = -1, px0 = -1, py0 = -1;
            for (int y = y0; y <= y1; y += 2) {
                float dy = y - cy;
                for (int x = x0; x <= x1; x += 2) {
                    float dx = x - cx, d2 = dx * dx + dy * dy;
                    if (d2 < rMin * rMin || d2 > rMax * rMax || inPanel(x, y)) continue;
                    int mn = minCh(px(x, y));
                    if (mn > 190) { cand++; if (mn > peak) { peak = mn; px0 = x; py0 = y; } }
                }
            }
            // none = no ball; lots = a text/menu screen, not the game
            if (cand == 0 || cand > 300) { hn = 0; post(cand == 0 ? "Looking for the ball…" : "Waiting for the game"); return; }
            for (int y = Math.max(0, py0 - 2); y <= Math.min(H - 1, py0 + 2); y++)          // exact peak nearby
                for (int x = Math.max(0, px0 - 2); x <= Math.min(W - 1, px0 + 2); x++) {
                    int mn = minCh(px(x, y)); if (mn > peak) { peak = mn; px0 = x; py0 = y; }
                }
            long sx = 0, sy = 0; int n = 0;
            for (int y = Math.max(0, py0 - 12); y <= Math.min(H - 1, py0 + 12); y++)
                for (int x = Math.max(0, px0 - 12); x <= Math.min(W - 1, px0 + 12); x++)
                    if (minCh(px(x, y)) >= peak - 30) { sx += x; sy += y; n++; }
            float bx = (float) sx / n, by = (float) sy / n;
            float br = (float) Math.hypot(bx - cx, by - cy);
            double ang = Math.toDegrees(Math.atan2(by - cy, bx - cx));
            if (ang < 0) ang += 360;

            int ring = Math.abs(br - rOut) < 0.22f * gap ? 0 : (Math.abs(br - rIn) < 0.22f * gap ? 1 : -1);
            if (ring >= 0) refineGeometry(bx, by, br, ring);

            // angular speed from recent samples (unwrapped)
            if (hn > 0) { double prev = hA[hn - 1]; double d = ang - (prev % 360 + 360) % 360; if (d > 180) d -= 360; if (d < -180) d += 360; ang = prev + d; }
            if (hn == hT.length) { System.arraycopy(hT, 1, hT, 0, hn - 1); System.arraycopy(hA, 1, hA, 0, hn - 1); hn--; }
            hT[hn] = t; hA[hn] = ang; hn++;
            if (hn < 4) { post("Tracking…"); return; }
            double mt = 0, ma = 0;
            for (int i = 0; i < hn; i++) { mt += hT[i]; ma += hA[i]; }
            mt /= hn; ma /= hn;
            double num = 0, den = 0;
            for (int i = 0; i < hn; i++) { num += (hT[i] - mt) * (hA[i] - ma); den += (hT[i] - mt) * (hT[i] - mt); }
            if (den <= 0) return;
            float omega = (float) (num / den);
            float theta = (float) (((ma + omega * (t - mt)) % 360 + 360) % 360);

            // learn tap delay and switch time from our own switches
            if (tapDecisionT >= 0) {
                // start = ball leaves its ring, end = ball reaches the other ring (tight bands, above the noise)
                float rSrc = tapFromRing == 0 ? rOut : rIn, rDst = tapFromRing == 0 ? rIn : rOut;
                if (transStartT < 0 && Math.abs(br - rSrc) > 0.08f * gap) { transStartT = t; addLat((float) (t - tapDecisionT)); }
                if (transStartT >= 0 && Math.abs(br - rDst) < 0.08f * gap) {
                    addTsw((float) (t - transStartT));
                    if (ring == 1 - tapFromRing) { tapDecisionT = -1; transStartT = -1; }
                }
                if (tapDecisionT >= 0 && t - tapDecisionT > 0.6) { tapDecisionT = -1; transStartT = -1; }   // tap didn't register
                post(String.format(Locale.US, "Switching… taps %d · delay %.0fms · switch %.0fms", taps, lat * 1000, tsw * 1000));
                return;
            }
            if (ring < 0) { post("Between rings"); return; }

            List<float[]> outArcs = readArcs(rOut), inArcs = readArcs(rIn);
            Planner.Result res = Planner.decide(theta, omega, ring, outArcs, inArcs, lat, tsw, SLACK);
            if (res.tap) {
                tapDecisionT = t; transStartT = -1; tapFromRing = ring;
                if (TapAccessibility.tap(realW / 2f, realH * 0.93f)) taps++;
                else main.post(() -> status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
            }
            why = res.why;
            post(String.format(Locale.US, "%s · %s · %.0f°/s · taps %d · delay %.0fms · switch %.0fms",
                    ring == 0 ? "outer" : "inner", why, Math.abs(omega), taps, lat * 1000, tsw * 1000));
        } finally {
            img.close();
        }
    }

    /** Fit a circle to recent ball positions on one ring to correct the centre and ring sizes. */
    private void refineGeometry(float bx, float by, float br, int ring) {
        ringPts.add(new float[]{bx, by, ring});
        if (ringPts.size() < 60) return;
        double sx = 0, sy = 0, sxx = 0, syy = 0, sxy = 0, sxz = 0, syz = 0, sz = 0;
        int n = 0, want = (int) ringPts.get(ringPts.size() - 1)[2];
        for (float[] p : ringPts) {
            if ((int) p[2] != want) continue;
            double x = p[0], y = p[1], z = x * x + y * y;
            sx += x; sy += y; sxx += x * x; syy += y * y; sxy += x * y; sxz += x * z; syz += y * z; sz += z; n++;
        }
        ringPts.clear();
        if (n < 40) return;
        // Kasa fit: solve for a, b, c in x^2+y^2 + a x + b y + c = 0
        double[][] A = {{sxx, sxy, sx}, {sxy, syy, sy}, {sx, sy, n}};
        double[] B = {-sxz, -syz, -sz};
        double[] s = solve3(A, B);
        if (s == null) return;
        double ncx = -s[0] / 2, ncy = -s[1] / 2, nr = Math.sqrt(Math.max(0, ncx * ncx + ncy * ncy - s[2]));
        // only accept small, sensible corrections (needs points spread round the ring)
        if (Math.hypot(ncx - cx, ncy - cy) > 0.05 * W) return;
        double expect = want == 0 ? rOut : rIn;
        if (Math.abs(nr - expect) > 0.12 * expect) return;
        cx = (float) (0.7 * cx + 0.3 * ncx); cy = (float) (0.7 * cy + 0.3 * ncy);
        if (want == 0) rOut = (float) (0.7 * rOut + 0.3 * nr); else rIn = (float) (0.7 * rIn + 0.3 * nr);
    }

    private static double[] solve3(double[][] a, double[] b) {
        double det = a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1]) - a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0]) + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]);
        if (Math.abs(det) < 1e-9) return null;
        double[] x = new double[3];
        for (int c = 0; c < 3; c++) {
            double[][] m = {a[0].clone(), a[1].clone(), a[2].clone()};
            for (int r = 0; r < 3; r++) m[r][c] = b[r];
            x[c] = (m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1]) - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0]) + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0])) / det;
        }
        return x;
    }

    private void addLat(float v) {
        if (v <= 0 || v > 0.4f) return;
        latH[latP] = v; latP = (latP + 1) % latH.length; latN = Math.min(latN + 1, latH.length);
        float[] c = Arrays.copyOf(latH, latN); Arrays.sort(c); lat = c[latN / 2];
        prefs.edit().putFloat("lat", lat).apply();
    }
    private void addTsw(float v) {
        if (v <= 0 || v > 0.4f) return;
        tswH[tswP] = v; tswP = (tswP + 1) % tswH.length; tswN = Math.min(tswN + 1, tswH.length);
        float[] c = Arrays.copyOf(tswH, tswN); Arrays.sort(c); tsw = c[tswN / 2];
        prefs.edit().putFloat("tsw", tsw).apply();
    }

    /**
     * Exact search over time steps: F[r][k] = from step k, settled on ring r, there is a way to survive to the
     * horizon. A switch started at step k counts as on the old ring for its first 35% and on the new ring
     * from 65%; after landing, the next switch can start only after our real tap delay + a little.
     */
    static class Planner {
        static final float DT = 1f / 120f;
        static final int MAXK = 600, PAD = 160;
        static final boolean[][] bl = new boolean[2][MAXK + PAD];
        static final boolean[][] F = new boolean[2][MAXK + 1];
        static class Result { boolean tap; String why; }

        static boolean inArc(List<float[]> arcs, float ang, float margin) {
            for (float[] a : arcs) {
                float s = a[0] - margin, len = a[1] - a[0] + 2 * margin;
                float d = ((ang - s) % 360 + 360) % 360;
                if (d <= len) return true;
            }
            return false;
        }

        static Result decide(float theta, float omega, int ring, List<float[]> outA, List<float[]> inA,
                             float L, float Tsw, float slack) {
            Result res = new Result();
            if (Math.abs(omega) < 5) { res.why = "waiting"; return res; }
            int K = Math.min(MAXK, (int) (HORIZON_DEG / Math.abs(omega) / DT) + 1);
            for (int k = 0; k < K + PAD; k++) {
                float ang = theta + omega * k * DT;
                bl[0][k] = inArc(outA, ang, MARGIN_DEG[0]);
                bl[1][k] = inArc(inA, ang, MARGIN_DEG[1]);
            }
            int nsw = Math.max(1, Math.round(Tsw / DT)), nsrc = (int) (0.35f * nsw), ndst = (int) (0.65f * nsw);
            int cool = Math.round((0.03f + L) / DT);
            F[0][K] = !bl[0][K]; F[1][K] = !bl[1][K];
            for (int k = K - 1; k >= 0; k--)
                for (int r = 0; r < 2; r++)
                    F[r][k] = !bl[r][k] && (F[r][k + 1] || canSwitch(k, r, K, nsw, nsrc, ndst, cool));
            int kL = Math.round(L / DT), ks = kL + Math.round(slack / DT);
            if (stayOk(ring, ks, K)) { res.why = "safe"; return res; }
            if (kL < K && clear(ring, 0, kL) && canSwitch(kL, ring, K, nsw, nsrc, ndst, cool)) { res.tap = true; res.why = "switch"; return res; }
            // no safe route: do whatever survives longer
            int stay = 0; while (stay < K && !bl[ring][stay]) stay++;
            int go = 0;
            while (go < K) {
                int rr = go <= kL + nsrc ? ring : (go >= kL + ndst ? 1 - ring : -1);
                if (rr >= 0 && bl[rr][go]) break;
                go++;
            }
            res.tap = go > stay;
            res.why = "no safe route!";
            return res;
        }

        static boolean clear(int r, int from, int to) {
            for (int j = from; j < to; j++) if (bl[r][j]) return false;
            return true;
        }

        static boolean stayOk(int r, int m, int K) {
            if (m >= K) return clear(r, 0, K + 1);
            return clear(r, 0, m) && F[r][m];
        }

        static boolean canSwitch(int k, int r, int K, int nsw, int nsrc, int ndst, int cool) {
            int o = 1 - r;
            for (int j = 0; j <= nsrc; j++) if (bl[r][k + j]) return false;
            for (int j = ndst; j <= nsw; j++) if (bl[o][k + j]) return false;
            int land = k + nsw + cool;
            if (land >= K) { for (int i = k + nsw; i <= K; i++) if (bl[o][i]) return false; return true; }
            for (int i = k + nsw; i <= land; i++) if (bl[o][i]) return false;
            return F[o][land];
        }
    }

    private long lastUi = 0;
    private void post(String msg) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 120) return;
        lastUi = now;
        main.post(() -> { if (!status.getText().toString().startsWith("Tap FAILED")) status.setText(msg); });
    }

    // ---------- UI ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(230, 40, 40, 40));
        int pad = (int) (6 * density);
        panel.setPadding(pad, pad, pad, pad);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView handle = new TextView(this);
        handle.setText(" ≡ ");
        handle.setTextColor(Color.LTGRAY);
        handle.setTextSize(22);
        row.addView(handle);
        runBtn = button("START");
        runBtn.setTextSize(18);
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setMaxWidth((int) (230 * density));
        status.setText("Open the orbit game, tap START, then start the round");
        panel.addView(status);

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { hn = 0; t0ns = 0; taps = 0; tapDecisionT = -1; transStartT = -1; }
            else status.setText("Stopped");
        });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (4 * density);
        panelLp.y = (int) (24 * density);
        wm.addView(panel, panelLp);
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> updatePanelBounds());
        main.postDelayed(this::updatePanelBounds, 300);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    panelLp.x = ox + (int) (e.getRawX() - sx);
                    panelLp.y = oy + (int) (e.getRawY() - sy);
                    wm.updateViewLayout(panel, panelLp);
                    main.postDelayed(OrbitService.this::updatePanelBounds, 50);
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
        String ch = "orbit";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Orbit Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Orbit Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(7, n);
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
