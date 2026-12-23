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
import android.view.Choreographer;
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
 * Plays "Color Reflex": the background changes colour at a random moment; tap as fast as possible.
 * Watches a few background pixels at the screen edges and taps the instant they switch from one bright
 * game colour to another (dark intro/menu screens never trigger a tap, so no early taps).
 * The tap is sent from the capture thread itself. SPEED TEST measures the real delay on this phone for
 * several capture sizes and press lengths and keeps the fastest.
 */
public class ReflexService extends Service {
    // sample points (fractions of the screen), away from the text in the middle
    private static final float[][] PTS = {{0.05f, 0.50f}, {0.95f, 0.50f}, {0.05f, 0.78f}, {0.95f, 0.78f}};

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler bg;
    private DisplayMetrics metrics;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status;
    private Button runBtn;
    private SharedPreferences prefs;

    private int realW, realH;
    private volatile boolean running = false;
    private volatile int capScale = 4;            // capture size divisor (decided by SPEED TEST)
    private volatile long pressMs = 40;

    // detection state (capture thread)
    private int ref = -1;                         // colour we are waiting to change from
    private long lockUntil = 0;
    private int taps = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();
        prefs = getSharedPreferences("reflex", MODE_PRIVATE);
        capScale = prefs.getInt("capScale", 4);
        pressMs = prefs.getLong("pressMs", 40);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(metrics);
        realW = metrics.widthPixels;
        realH = metrics.heightPixels;
        buildPanel();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        thread = new HandlerThread("reflex", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        thread.start();
        bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(ReflexService.this::stopSelf); }
        }, bg);
        int w = realW / capScale, h = realH / capScale;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("reflexbot", w, h, Math.max(1, metrics.densityDpi / capScale),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    private void setCaptureScale(int sc) {
        if (sc == capScale || display == null) return;
        ImageReader old = reader;
        ImageReader nr = ImageReader.newInstance(realW / sc, realH / sc, PixelFormat.RGBA_8888, 2);
        nr.setOnImageAvailableListener(this::onFrame, bg);
        display.resize(realW / sc, realH / sc, Math.max(1, metrics.densityDpi / sc));
        display.setSurface(nr.getSurface());
        reader = nr;
        capScale = sc;
        if (old != null) bg.post(old::close);
    }

    private static int dist(int a, int b) {
        return Math.abs((a >> 16 & 0xff) - (b >> 16 & 0xff)) + Math.abs((a >> 8 & 0xff) - (b >> 8 & 0xff)) + Math.abs((a & 0xff) - (b & 0xff));
    }
    private static boolean bright(int c) { return Math.max(c >> 16 & 0xff, Math.max(c >> 8 & 0xff, c & 0xff)) > 150; }

    private final int[] cols = new int[PTS.length];

    // ---------- capture thread: as little work as possible ----------
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running && !testing) return;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int rs = plane.getRowStride(), ps = plane.getPixelStride();
            int w = img.getWidth(), h = img.getHeight();
            for (int i = 0; i < PTS.length; i++) {
                int x = Math.min(w - 1, (int) (PTS[i][0] * w)), y = Math.min(h - 1, (int) (PTS[i][1] * h));
                int o = y * rs + x * ps;
                cols[i] = ((buf.get(o) & 0xff) << 16) | ((buf.get(o + 1) & 0xff) << 8) | (buf.get(o + 2) & 0xff);
            }
            // the background colour = a colour at least 2 points agree on
            int bgc = -1;
            for (int i = 0; i < cols.length && bgc < 0; i++) {
                int agree = 0;
                for (int j = 0; j < cols.length; j++) if (dist(cols[i], cols[j]) < 40) agree++;
                if (agree >= 2) bgc = cols[i];
            }
            if (bgc < 0) return;
            long now = System.nanoTime();
            if (ref < 0 || !bright(bgc) || !bright(ref)) { ref = bgc; return; }   // dark screens: just follow
            if (dist(bgc, ref) > 60 && now >= lockUntil) {
                // the background changed from one game colour to another: tap right now, from this thread
                ref = bgc;
                lockUntil = now + 150_000_000L;
                boolean ok = TapAccessibility.tap(realW / 2f, realH * 0.62f, pressMs);
                if (testing) return;
                taps++;
                main.post(() -> status.setText(ok ? "Tapped " + taps + " · " + settingText()
                        : "Tap FAILED: turn Auto Tapper on in Settings > Accessibility"));
            } else if (dist(bgc, ref) <= 60) {
                ref = bgc;   // follow tiny shade drift
            }
        } finally {
            img.close();
        }
    }

    private String settingText() {
        return "capture 1/" + capScale + " · press " + pressMs + "ms";
    }

    // ================= SPEED TEST =================
    // A full-screen overlay switches between two bright colours at random moments. The bot reacts exactly as
    // in the game; the overlay records when the touch arrives. Delay = touch time - frame that changed colour.
    private volatile boolean testing = false;
    private View testView;
    private volatile long changeNs = 0;
    private final List<int[]> configs = new ArrayList<>();
    private final List<Long> trial = new ArrayList<>();
    private final float[] result = new float[16];
    private int cfg = 0, tn = 0;
    private static final int TRIALS = 7;
    private static final int[] TEST_COLS = {Color.rgb(34, 202, 166), Color.rgb(248, 195, 19), Color.rgb(87, 211, 237), Color.rgb(244, 117, 82)};
    private int colIdx = 0;

    private void startSpeedTest() {
        boolean wasRunning = running;
        running = false;
        testing = true;
        configs.clear();
        for (int sc : new int[]{1, 2, 4, 8}) for (int pr : new int[]{40, 5}) configs.add(new int[]{sc, pr});
        cfg = 0;
        testView = new View(this) {
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN && testing && changeNs != 0) {
                    trial.add(e.getEventTime() * 1_000_000L - changeNs);
                    changeNs = 0;
                    main.postDelayed(ReflexService.this::nextTrial, 200);
                }
                return true;
            }
        };
        testView.setBackgroundColor(TEST_COLS[0]);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE);
        wm.addView(testView, lp);
        // keep the panel on top so STOP/X still work
        wm.removeView(panel);
        wm.addView(panel, panelLp);
        status.setText("Speed test… don't touch the screen");
        startConfig();
    }

    private void startConfig() {
        int[] c = configs.get(cfg);
        setCaptureScale(c[0]);
        pressMs = c[1];
        trial.clear();
        tn = 0;
        ref = -1;
        status.setText("Speed test " + (cfg + 1) + "/" + configs.size() + " · " + settingText());
        main.postDelayed(this::nextTrial, 700);
    }

    private void nextTrial() {
        if (!testing) return;
        if (tn >= TRIALS) { finishConfig(); return; }
        tn++;
        long wait = 400 + (long) (Math.random() * 500);
        main.postDelayed(() -> Choreographer.getInstance().postFrameCallback(frameNs -> {
            colIdx = (colIdx + 1) % TEST_COLS.length;
            testView.setBackgroundColor(TEST_COLS[colIdx]);       // drawn in this frame
            changeNs = frameNs;
            main.postDelayed(() -> {                               // no tap within 1 s: a miss
                if (testing && changeNs == frameNs) { changeNs = 0; nextTrial(); }
            }, 1000);
        }), wait);
    }

    private void finishConfig() {
        float med = Float.NaN;
        if (trial.size() >= 4) {
            Long[] a = trial.toArray(new Long[0]);
            Arrays.sort(a);
            med = a[a.length / 2] / 1e6f;
        }
        result[cfg] = med;
        cfg++;
        if (cfg < configs.size()) { startConfig(); return; }
        int best = -1;
        for (int i = 0; i < configs.size(); i++)
            if (!Float.isNaN(result[i]) && (best < 0 || result[i] < result[best])) best = i;
        StringBuilder sb = new StringBuilder("Delay from colour change to touch (median):\n");
        for (int i = 0; i < configs.size(); i++) {
            sb.append("capture 1/").append(configs.get(i)[0]).append(" · press ").append(configs.get(i)[1]).append("ms: ")
              .append(Float.isNaN(result[i]) ? "missed" : String.format(Locale.US, "%.0f ms", result[i]))
              .append(i == best ? "  ★" : "").append('\n');
        }
        if (best >= 0) {
            setCaptureScale(configs.get(best)[0]);
            pressMs = configs.get(best)[1];
            prefs.edit().putInt("capScale", capScale).putLong("pressMs", pressMs).apply();
            sb.append("Using ★ from now on.");
        } else sb.append("No taps arrived: is Accessibility on?");
        testing = false;
        ref = -1;
        if (testView != null) { wm.removeView(testView); testView = null; }
        status.setText(sb.toString());
    }

    // ---------- UI ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.argb(235, 30, 30, 30));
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
        runBtn = button("START COLOR REFLEX");
        runBtn.setTextSize(18);
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button speed = button("SPEED TEST");
        Button close = button("X");
        row.addView(runBtn); row.addView(speed); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setMaxWidth((int) (300 * density));
        status.setText("v" + BuildConfig.VERSION_NAME + " · Run SPEED TEST once. Then open Color Reflex, tap START, and start the round. · " + settingText());
        panel.addView(status);

        runBtn.setOnClickListener(v -> {
            if (testing) return;
            running = !running;
            ref = -1;
            runBtn.setText(running ? "STOP" : "START COLOR REFLEX");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            status.setText(running ? "Watching… " + settingText() : "Stopped");
        });
        speed.setOnClickListener(v -> { if (!testing) startSpeedTest(); });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        panelLp.y = (int) (24 * density);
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
        String ch = "reflex";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Color Reflex Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Color Reflex Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(8, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        testing = false;
        if (testView != null) { try { wm.removeView(testView); } catch (Exception ignored) { } }
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
}
