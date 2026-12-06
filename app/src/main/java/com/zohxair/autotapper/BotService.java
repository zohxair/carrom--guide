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

/**
 * Plays the "bounce between spiked walls" game: finds the white block, looks at the wall it is
 * heading to, picks the gap between the red spikes and taps whenever the block falls below that gap.
 * Works on a half-resolution copy of the screen for speed.
 */
public class BotService extends Service {
    private static final int SCALE = 2;          // capture at 1/SCALE resolution
    private static final int STEP = 3;           // sample every STEP pixels when looking for the block
    private static final long COOLDOWN_MS = 170; // minimum time between taps

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status, offsetLabel;
    private Button runBtn;
    private DebugView debug;

    private int realW, realH;                 // real screen size
    private volatile boolean running = false;
    private volatile int bias = 0;             // capture px; + makes the bot think the block is higher (flies lower)
    private int top = -1, bottom = -1;        // red limit lines (capture px)

    // tracking state (capture thread)
        private int dir = 1;                       // +1 heading right, -1 heading left
    private long lastTap = 0;
    private int taps = 0;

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

        buildOverlay();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        thread = new HandlerThread("bot");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(BotService.this::stopSelf); }
        }, bg);

        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("spikebot", w, h, m.densityDpi / SCALE,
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
    private static boolean isRed(int c) {
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return r > 170 && g < 130 && b < 130;
    }
    private static boolean isWhite(int c) {
        return (c >> 16 & 0xff) > 235 && (c >> 8 & 0xff) > 235 && (c & 0xff) > 235;
    }

    private void findLimits(int w, int h) {
        int x = w / 5;
        top = -1; bottom = -1;
        for (int y = h / 8; y < h / 2; y++) if (isRed(px(x, y))) { top = y; break; }
        for (int y = h - 1; y > h / 2; y--) if (isRed(px(x, y))) { bottom = y; break; }
        if (top < 0) top = (int) (h * 0.245f);
        if (bottom < 0) bottom = (int) (h * 0.981f);
    }

    /** Spikes on one wall as {centreY, halfHeight, depth} triples. */
    private float[] readSpikes(int w, boolean right) {
        int wx = right ? w - 3 : 2;
        float[] out = new float[3 * 24];
        int n = 0;
        int end = bottom - 4;
        int start = -1;
        for (int y = top + 4; y <= end && n < 24; y++) {
            boolean red = y < end && isRed(px(wx, y));
            if (red && start < 0) start = y;
            if ((!red || y == end) && start >= 0) {
                int s0 = start, s1 = y - 1;
                start = -1;
                if (s1 - s0 < 3) continue;
                int ym = (s0 + s1) / 2, d = 0;
                int maxD = (int) (w * 0.15f);
                while (d < maxD) {
                    int x = right ? w - 1 - d : d;
                    if (!isRed(px(x, ym))) break;
                    d++;
                }
                out[3 * n] = ym; out[3 * n + 1] = (s1 - s0) / 2f + 1; out[3 * n + 2] = Math.max(d, 4);
                n++;
            }
        }
        float[] r = new float[3 * n];
        System.arraycopy(out, 0, r, 0, 3 * n);
        return r;
    }

    // recent block samples for velocity estimates
    private final float[] histT = new float[8], histX = new float[8], histY = new float[8];
    private float lastTapT = -9;               // frame time of our last tap
    private int histN = 0;
    private long t0 = 0;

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
            if (t0 == 0) t0 = img.getTimestamp();
            float t = (img.getTimestamp() - t0) / 1e9f;
            if (top < 0) findLimits(w, h);

            // 1. find the block: centroid of white pixels inside the play area, skipping the score digits
            int y0 = top + 4, y1 = bottom - 4;
            int scoreBottom = top + (int) (h * 0.07f), scoreL = (int) (w * 0.28f), scoreR = (int) (w * 0.72f);
            long sx = 0, sy = 0; int n = 0;
            for (int y = y0; y < y1; y += STEP) {
                boolean inScore = y < scoreBottom;
                for (int x = 6; x < w - 6; x += STEP) {
                    if (inScore && x > scoreL && x < scoreR) continue;
                    if (isWhite(px(x, y))) { sx += x; sy += y; n++; }
                }
            }
            int minSamples = (int) (w * w * 0.004f / (STEP * STEP));
            if (n < minSamples) { histN = 0; lastTapT = -9; post("Looking for the block…", -1, -1, -1); return; }
            float bx = (float) sx / n, by = (float) sy / n - bias;

            // 2. velocities: fit y = y0 + v*t + G*t^2/2 to samples taken after our last tap took effect
            pushHist(t, bx, by);
            float G = G_W * w, V = V_W * w;
            float vx = VX_W * w * dir;
            if (histN >= 3) {
                float dtAll = histT[histN - 1] - histT[histN - 3];   // short window so a wall bounce shows up fast
                if (dtAll > 0.01f) {
                    float mvx = (histX[histN - 1] - histX[histN - 3]) / dtAll;
                    if (Math.abs(mvx) > 0.15f * w) { dir = mvx > 0 ? 1 : -1; vx = mvx; }
                }
            }
            // times relative to now keep the numbers small (float precision)
            float after = lastTapT + LATENCY + 0.02f;
            int m = 0; float su = 0, sz = 0;
            for (int i = 0; i < histN; i++) if (histT[i] > after) {
                float u = histT[i] - t;
                m++; su += u; sz += histY[i] - 0.5f * G * u * u;
            }
            if (m < 3 || t - lastTapT < COOLDOWN_MS / 1000f) { post("Running · taps " + taps, bx, by, -1); return; }
            float mu = su / m, mz = sz / m, num = 0, den = 0;
            for (int i = 0; i < histN; i++) if (histT[i] > after) {
                float u = histT[i] - t, du = u - mu;
                num += du * (histY[i] - 0.5f * G * u * u - mz);
                den += du * du;
            }
            if (den <= 0) return;
            float vy = num / den;                 // vertical speed now
            float ycur = mz - vy * mu;            // smoothed position now (fit evaluated at u = 0)

            // 3. plan
            Planner pl = planner;
            pl.setup(w, top, bottom, G, V, Math.abs(vx), dir, bx, readSpikes(w, false), readSpikes(w, true));
            int latSteps = Math.round(LATENCY / Planner.DT);
            int slack = Math.round(0.05f / Planner.DT);
            boolean waitOk = pl.feasible(ycur, vy, latSteps + slack);
            boolean tap;
            String why;
            if (waitOk) { tap = false; why = "safe"; }
            else if (pl.feasibleTapAt(ycur, vy, latSteps)) { tap = true; why = "tap"; }
            else {
                // no safe plan found: best effort, keep it in the middle of the play area
                tap = ycur + vy * LATENCY > (top + bottom) / 2f && vy > -0.1f * w;
                why = "no safe path";
            }
            if (tap) {
                lastTapT = t;
                taps++;
                main.post(() -> TapAccessibility.tap(realW / 2f, realH * 0.6f));
            }
            post("Running · taps " + taps + " · " + why, bx, by, pl.lastGoal);
        } finally {
            img.close();
        }
    }

    private void pushHist(float t, float x, float y) {
        if (histN == histT.length) {
            System.arraycopy(histT, 1, histT, 0, histN - 1);
            System.arraycopy(histX, 1, histX, 0, histN - 1);
            System.arraycopy(histY, 1, histY, 0, histN - 1);
            histN--;
        }
        histT[histN] = t; histX[histN] = x; histY[histN] = y; histN++;
    }

    // Physics measured from a recording, in screen-widths (capture px / capture width).
    private static final float G_W = 1.20f;    // gravity, widths/s^2
    private static final float V_W = 0.63f;    // upward speed right after a tap, widths/s
    private static final float VX_W = 0.394f;  // horizontal speed, widths/s
    private static final float LATENCY = 0.10f; // from screen frame to the game reacting to our tap, s
    private final Planner planner = new Planner();

    /**
     * Simulates the block forward in time (x bounces between walls, y follows gravity, a tap sets vy=-V)
     * and searches for a tap schedule that never touches a spike triangle or the red lines until the block
     * has bounced off the wall it is heading to and cleared that wall's spikes.
     */
    static class Planner {
        static final float DT = 1f / 120f;
        static final int MAX_STEPS = 480;
        static final int MAX_NODES = 1500;
        static final float COOLDOWN = 0.17f;
        static final int YB = 3;                  // memo bucket size, px

        float G, V, r, yMin, yMax, top, bottom;
        int K;                                   // horizon in steps
        // forbidden y bands per step (up to 4 spikes overlapping a step is plenty)
        final float[][] bandLo = new float[MAX_STEPS][6], bandHi = new float[MAX_STEPS][6];
        final int[] bandN = new int[MAX_STEPS];
        byte[] memo = new byte[0];
        int memoRows, nodes;
        float lastGoal = -1;

        void setup(int w, int top, int bottom, float G, float V, float vx, int dir, float x0,
                   float[] leftSpikes, float[] rightSpikes) {
            this.G = G; this.V = V; this.top = top; this.bottom = bottom;
            r = w * 0.086f;                                  // block as a circle covering its rotating corners + margin
            yMin = top + r + 2;
            yMax = bottom - r - 2;
            float bounce = w * 0.065f;                       // centre-to-wall distance when it bounces
            float x = x0; int d = dir; boolean bounced = false;
            float maxDepthTarget = maxDepth(d > 0 ? rightSpikes : leftSpikes);
            int k;
            float goalSum = 0; int goalN = 0;
            for (k = 0; k < MAX_STEPS; k++) {
                bandN[k] = 0;
                float distL = x, distR = w - x;
                if (distL < r + maxDepth(leftSpikes) + 2) addBands(k, leftSpikes, distL);
                if (distR < r + maxDepth(rightSpikes) + 2) addBands(k, rightSpikes, distR);
                x += d * vx * DT;
                if (d > 0 && x > w - bounce) { x = 2 * (w - bounce) - x; d = -1; bounced = true; }
                else if (d < 0 && x < bounce) { x = 2 * bounce - x; d = 1; bounced = true; }
                if (bounced) {
                    float dist = d > 0 ? x : w - x;          // distance from the wall just hit
                    if (dist > r + maxDepthTarget + 4) { k++; break; }
                }
            }
            K = Math.min(k, MAX_STEPS);
            // goal line for the debug overlay: middle of the widest free gap on the target wall
            lastGoal = widestGapMid(dir > 0 ? rightSpikes : leftSpikes);
            int rows = (int) ((bottom - top) / YB) + 4;
            if (memo.length < K * rows) memo = new byte[K * rows];
            else java.util.Arrays.fill(memo, 0, K * rows, (byte) 0);
            memoRows = rows;
        }

        private static float maxDepth(float[] s) {
            float m = 0;
            for (int i = 0; i < s.length; i += 3) m = Math.max(m, s[i + 2]);
            return m;
        }

        /** Forbidden band for the block centre at horizontal distance dist from a wall with these spikes. */
        private void addBands(int k, float[] s, float dist) {
            for (int i = 0; i < s.length && bandN[k] < 6; i += 3) {
                float ym = s[i], hh = s[i + 1], D = s[i + 2];
                float uLo = Math.max(0, dist - r), uHi = Math.min(D, dist + r);
                if (uLo > uHi) continue;
                float F = -1;
                for (int j = 0; j <= 8; j++) {
                    float u = uLo + (uHi - uLo) * j / 8f;
                    float du = u - dist;
                    float c = (float) Math.sqrt(Math.max(0, r * r - du * du));
                    F = Math.max(F, hh * (1 - u / D) + c);
                }
                if (F <= 0) continue;
                bandLo[k][bandN[k]] = ym - F;
                bandHi[k][bandN[k]] = ym + F;
                bandN[k]++;
            }
        }

        private float widestGapMid(float[] s) {
            float best = -1, bestMid = (top + bottom) / 2f, prev = yMin;
            // spikes are already sorted top to bottom
            for (int i = 0; i <= s.length; i += 3) {
                float lo = i < s.length ? s[i] - s[i + 1] - r : yMax;
                if (lo - prev > best) { best = lo - prev; bestMid = (lo + prev) / 2f; }
                if (i < s.length) prev = Math.max(prev, s[i] + s[i + 1] + r);
            }
            return bestMid;
        }

        private boolean hit(int k, float y) {
            if (y < yMin || y > yMax) return true;
            for (int i = 0; i < bandN[k]; i++) if (y > bandLo[k][i] && y < bandHi[k][i]) return true;
            return false;
        }

        private boolean endOk(float y, float vy) {
            // after clearing the wall the block must be somewhere it can keep flying
            float yf = y + vy * 0.15f + 0.5f * G * 0.0225f;
            return y > yMin + r * 0.3f && y < yMax - r * 0.3f && yf < yMax;
        }

        /** Can it survive if the first tap happens no earlier than step firstTap? */
        boolean feasible(float y, float vy, int firstTap) {
            nodes = 0;
            return search(0, y, vy, firstTap);
        }

        /** Can it survive if we tap so that it takes effect at step kTap? */
        boolean feasibleTapAt(float y, float vy, int kTap) {
            nodes = 0;
            for (int k = 0; k < kTap && k < K; k++) {
                if (hit(k, y)) return false;
                y += vy * DT + 0.5f * G * DT * DT;
                vy += G * DT;
            }
            if (kTap >= K) return endOk(y, vy);
            return tapped(kTap, y);
        }

        private boolean tapped(int k, float y) {
            int b = (int) ((y - top) / YB);
            if (b < 0 || b >= memoRows) return false;
            int idx = k * memoRows + b;
            if (memo[idx] != 0) return memo[idx] == 1;
            boolean ok = search(k, y, -V, k + Math.round((COOLDOWN + 0.05f) / DT));   // follow-up taps we can really manage
            memo[idx] = (byte) (ok ? 1 : 2);
            return ok;
        }

        /** Free flight from step k; tries tapping at the latest useful moments first. */
        private boolean search(int k, float y, float vy, int firstTap) {
            if (++nodes > MAX_NODES) return false;
            float[] ys = new float[K - k + 1];
            int n = 0;
            int crash = -1;
            for (int j = k; j < K; j++) {
                ys[n++] = y;
                if (hit(j, y)) { crash = j; break; }
                y += vy * DT + 0.5f * G * DT * DT;
                vy += G * DT;
            }
            if (crash < 0 && endOk(y, vy)) return true;
            int last = crash < 0 ? K - 1 : crash - 1;
            for (int j = last; j >= Math.max(k, firstTap); j--) {
                float yj = ys[j - k];
                if (tapped(j, yj)) return true;
                if (nodes > MAX_NODES) return false;
            }
            return false;
        }
    }

    private long lastUi = 0;
    private void post(String s, float bx, float by, float target) {
        long now = SystemClock.uptimeMillis();
        if (now - lastUi < 100) return;
        lastUi = now;
        int d = dir;
        main.post(() -> {
            status.setText(s);
            debug.set(bx * SCALE, by * SCALE, target * SCALE, d);
        });
    }

    // ---------- UI ----------
    private void buildOverlay() {
        debug = new DebugView(this);
        WindowManager.LayoutParams dlp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        dlp.gravity = Gravity.TOP | Gravity.START;
        wm.addView(debug, dlp);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(220, 20, 20, 20));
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
        Button minus = button("▲");
        offsetLabel = new TextView(this);
        offsetLabel.setTextColor(Color.WHITE);
        Button plus = button("▼");
        Button close = button("X");
        row.addView(runBtn); row.addView(minus); row.addView(offsetLabel); row.addView(plus); row.addView(close);
        panel.addView(row);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setText("Start a game, then tap START");
        panel.addView(status);
        updateOffsetLabel();

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START");
            if (running) { top = -1; histN = 0; t0 = 0; taps = 0; lastTapT = -9; }
            else status.setText("Stopped");
        });
        // ▲ = fly higher (tap earlier), ▼ = fly lower (tap later)
        minus.setOnClickListener(v -> { bias = Math.max(-60, bias - 4); updateOffsetLabel(); });
        plus.setOnClickListener(v -> { bias = Math.min(60, bias + 4); updateOffsetLabel(); });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (40 * density);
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

    private void updateOffsetLabel() { offsetLabel.setText(" " + (bias > 0 ? "+" : "") + bias + " "); }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int p = (int) (9 * density);
        b.setPadding(p, 0, p, 0);
        return b;
    }

    /** Cyan markers showing what the bot sees. Cyan is never mistaken for the white block or red spikes. */
    private class DebugView extends View {
        float bx = -1, by, target; int dir;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        DebugView(android.content.Context c) {
            super(c);
            p.setColor(Color.CYAN);
            p.setStrokeWidth(4 * density);
            p.setStyle(Paint.Style.STROKE);
        }
        void set(float bx, float by, float target, int dir) {
            this.bx = bx; this.by = by; this.target = target; this.dir = dir; invalidate();
        }
        @Override protected void onDraw(Canvas c) {
            if (bx < 0 || !running) return;
            int[] loc = new int[2];
            getLocationOnScreen(loc);   // convert screen coords to this view's coords
            float ox = -loc[0], oy = -loc[1];
            c.drawCircle(bx + ox, by + oy, 18 * density, p);
            if (target > 0) {
                float x0 = dir > 0 ? getWidth() - 90 * density : 0, x1 = x0 + 90 * density;
                c.drawLine(x0, target + oy, x1, target + oy, p);
            }
        }
    }

    private void startAsForeground() {
        String ch = "bot";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Spike Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Spike Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(2, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (debug != null) wm.removeView(debug);
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
