package com.zohxair.autotapper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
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
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class TapperService extends Service {
    private static final int THRESHOLD = 60;     // how different a colour must be (sum of R,G,B differences)
    private static final int MAX_SPOTS = 20;
    private static final long PRESS_MS = 5;      // short press: counts sooner in games that react when the finger lifts
    private static final long TAP_GAP_MS = 15;   // spacing between queued taps so they don't cancel each other

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;

    private final List<Spot> spots = new ArrayList<>();   // only changed on the main thread
    private volatile Spot[] snapshot = new Spot[0];      // read by the capture thread
    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView status;
    private Button armBtn;

    private volatile boolean haveFrame = false;

    // speed settings (picked by SPEED TEST, saved)
    private android.content.SharedPreferences prefs;
    private volatile int capScale = 4;            // capture size divisor: 1 = full, 2 = half, 4, 8
    private volatile boolean tapOnCapture = true; // tap straight from the capture thread (vs UI thread)
    private volatile long pressMs = PRESS_MS;
    private float maxHz = 0;                      // fastest refresh rate this screen has
    private TextView info;
    private DisplayMetrics metrics;
    private Handler bgHandler;

    // speed test state
    private volatile boolean testing = false, testFired = false;
    private volatile int testX = -1, testY = -1;  // screen px
    private volatile long testChangeNs = 0;
    private volatile boolean armed = false;
    private boolean baseSet = false;
    private long nextTapAt = 0;
    private int tapCount = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        buildPanel();
        addSpot();

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        int code = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        projection = mpm.getMediaProjection(code, data);
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        thread = new HandlerThread("capture");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        bg.post(TapperService::boostThisThread);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(TapperService.this::stopSelf); }
        }, bg);

        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        metrics = m;
        bgHandler = bg;
        prefs = getSharedPreferences("tapper", MODE_PRIVATE);
        capScale = prefs.getInt("cap", 4);               // new keys: old test results were for the slower setup
        tapOnCapture = prefs.getBoolean("direct", true);
        pressMs = PRESS_MS;
        reader = ImageReader.newInstance(m.widthPixels / capScale, m.heightPixels / capScale, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("autotapper", m.widthPixels / capScale, m.heightPixels / capScale,
                Math.max(1, m.densityDpi / capScale),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        main.postDelayed(this::updateInfo, 1500);
        return START_NOT_STICKY;
    }

    /** Run the capture thread at the highest priority the phone allows, so it wakes the instant a frame lands. */
    private static void boostThisThread() {
        try { android.os.Process.setThreadPriority(-19); }
        catch (Throwable t) {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { }
        }
    }

    /** Ask for the screen's fastest refresh rate (120 Hz) while the panel is showing: the change reaches us sooner. */
    private void preferMaxRefresh(WindowManager.LayoutParams lp) {
        try {
            android.view.Display d = wm.getDefaultDisplay();
            android.view.Display.Mode cur = d.getMode(), best = cur;
            for (android.view.Display.Mode md : d.getSupportedModes()) {
                if (md.getPhysicalWidth() == cur.getPhysicalWidth() && md.getPhysicalHeight() == cur.getPhysicalHeight()
                        && md.getRefreshRate() > best.getRefreshRate()) best = md;
            }
            lp.preferredDisplayModeId = best.getModeId();
            lp.preferredRefreshRate = best.getRefreshRate();
            maxHz = best.getRefreshRate();
        } catch (Throwable ignored) { }
    }

    private void updateInfo() {
        if (info == null) return;
        int hz = Math.round(wm.getDefaultDisplay().getRefreshRate());
        String s = "Screen " + hz + " Hz · capture 1/" + capScale + (tapOnCapture ? " · direct" : " · via UI") + " · press " + pressMs + "ms";
        if (maxHz > 0 && hz < Math.round(maxHz) - 1)
            s += "\nScreen is not at " + Math.round(maxHz) + " Hz: Settings > Display > Motion smoothness > Adaptive, and Power saving off";
        info.setText(s);
    }

    /** Switch capture resolution without a new screen-capture permission (resize the same virtual display). */
    private void setCaptureScale(int sc) {
        if (sc == capScale || display == null) return;
        ImageReader old = reader;
        ImageReader nr = ImageReader.newInstance(metrics.widthPixels / sc, metrics.heightPixels / sc, PixelFormat.RGBA_8888, 2);
        nr.setOnImageAvailableListener(this::onFrame, bgHandler);
        display.resize(metrics.widthPixels / sc, metrics.heightPixels / sc, Math.max(1, metrics.densityDpi / sc));
        display.setSurface(nr.getSurface());
        reader = nr;
        capScale = sc;
        if (old != null) bgHandler.post(old::close);
    }

    // ---- capture thread ----
    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int rs = plane.getRowStride(), ps = plane.getPixelStride();
            int w = img.getWidth(), h = img.getHeight();
            int sc = Math.max(1, Math.round((float) metrics.widthPixels / w));
            long frameNs = img.getTimestamp();          // when the phone made this screen image
            if (testing && !testFired && testChangeNs != 0 && testX >= 0) {
                int tx = testX / sc, ty = testY / sc;
                if (tx < w && ty < h) {
                    int off = ty * rs + tx * ps;
                    int g = buf.get(off + 1) & 0xff, rr = buf.get(off) & 0xff;
                    if (g > 180 && rr < 100) {                 // the test square turned green
                        testFired = true;
                        if (tapOnCapture) TapAccessibility.tap(testX, testY, pressMs);
                        else main.post(() -> TapAccessibility.tap(testX, testY, pressMs));
                    }
                }
            }
            for (Spot s : snapshot) {
                int x = s.x / sc, y = s.y / sc;
                if (x < 0 || y < 0 || x >= w || y >= h) continue;
                int off = y * rs + x * ps;
                int c = Color.rgb(buf.get(off) & 0xff, buf.get(off + 1) & 0xff, buf.get(off + 2) & 0xff);
                s.live = c;
                if (!armed) continue;
                boolean changed = diff(c, s.base) > THRESHOLD;
                if (s.ready && changed) {
                    s.ready = false;                 // tap once, then wait for the colour to return
                    tapNow(s, frameNs);
                } else if (!s.ready && !changed) {
                    s.ready = true;                  // back to the saved colour: re-arm this spot
                }
            }
            haveFrame = true;
        } finally {
            img.close();
        }
    }

    // ---- capture thread: tap immediately, no hand-off to the UI thread ----
    private long lastTapNs = 0;
    private void tapNow(Spot s, long frameNs) {
        long now = System.nanoTime();
        if (now - lastTapNs < TAP_GAP_MS * 1_000_000L) { main.post(() -> queueTap(s)); return; }   // another tap still in progress
        lastTapNs = now;
        if (!tapOnCapture) { main.post(() -> queueTap(s)); return; }
        boolean ok = TapAccessibility.tap(s.x, s.y, pressMs);
        long botNs = System.nanoTime() - frameNs;      // from the screen image being made to our tap being sent
        main.post(() -> {
            if (ok) {
                tapCount++;
                String bot = botNs > 0 && botNs < 200_000_000L ? String.format(java.util.Locale.US, " · bot %.1f ms", botNs / 1e6) : "";
                status.setText("Armed · taps: " + tapCount + " (spot " + s.number + ")" + bot);
            }
            else status.setText("Tap failed: turn Auto Tapper on in Accessibility");
        });
    }

    // ---- main thread ----
    private void queueTap(Spot s) {
        if (!armed) return;
        long now = SystemClock.uptimeMillis();
        long at = Math.max(now, nextTapAt);
        nextTapAt = at + TAP_GAP_MS;
        int x = s.x, y = s.y;
        main.postAtTime(() -> {
            if (!armed) return;
            lastTapNs = System.nanoTime();
            if (TapAccessibility.tap(x, y, pressMs)) {
                tapCount++;
                status.setText("Armed · taps: " + tapCount + " (last: spot " + s.number + ")");
            } else {
                status.setText("Tap failed: turn Auto Tapper on in Accessibility");
            }
        }, at);
    }

    // ================= SPEED TEST =================
    // A square appears; at a random moment it turns green. The bot (watching it like a spot) taps it, and the
    // square records when the touch arrived. Delay = touch time - the frame in which it turned green.
    // Tries capture sizes full, 1/2, 1/4, 1/8 (smaller = less work for the phone), then the UI-thread tap at the best size.
    private View testView;
    private final java.util.List<int[]> configs = new java.util.ArrayList<>();   // {capture divisor, direct 1/0}
    private final java.util.List<Float> results = new java.util.ArrayList<>();
    private final java.util.List<Long> trialDelays = new java.util.ArrayList<>();
    private int cfgIdx = 0, trial = 0;
    private boolean uiAdded = false;
    private static final int TRIALS = 7;

    private void startSpeedTest() {
        testing = true;
        configs.clear(); results.clear();
        for (int sc : new int[]{1, 2, 4, 8}) configs.add(new int[]{sc, 1});
        uiAdded = false;
        cfgIdx = 0;
        setAllArmedLook(true);                      // rings hidden during the test, same as when armed
        int size = (int) (140 * density);
        testView = new View(this) {
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN && testing && testChangeNs != 0) {
                    long t = Build.VERSION.SDK_INT >= 34 ? e.getEventTimeNanos() : e.getEventTime() * 1_000_000L;
                    trialDelays.add(t - testChangeNs);                     // both on the uptime clock
                    testChangeNs = 0;
                    setBackgroundColor(Color.rgb(200, 30, 30));
                    main.postDelayed(TapperService.this::nextTrial, 250);
                }
                return true;
            }
        };
        testView.setBackgroundColor(Color.rgb(200, 30, 30));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE);
        lp.gravity = Gravity.CENTER;
        wm.addView(testView, lp);
        main.postDelayed(() -> {
            int[] loc = new int[2];
            testView.getLocationOnScreen(loc);
            testX = loc[0] + testView.getWidth() / 2;
            testY = loc[1] + testView.getHeight() / 2;
            startConfig();
        }, 400);
    }

    private void startConfig() {
        int[] c = configs.get(cfgIdx);
        setCaptureScale(c[0]);
        tapOnCapture = c[1] == 1;
        trial = 0;
        trialDelays.clear();
        status.setText("Speed test " + (cfgIdx + 1) + "/5…");
        main.postDelayed(this::nextTrial, 600);          // let the new capture size settle
    }

    private void nextTrial() {
        if (!testing) return;
        if (trial >= TRIALS) { finishConfig(); return; }
        trial++;
        testFired = false;
        long wait = 300 + (long) (Math.random() * 400);
        main.postDelayed(() -> android.view.Choreographer.getInstance().postFrameCallback(frameNs -> {
            testView.setBackgroundColor(Color.rgb(30, 220, 60));   // drawn in this frame
            testChangeNs = frameNs;
            main.postDelayed(() -> {                                // no tap within 1 s: count as a miss
                if (testing && testChangeNs == frameNs) {
                    testChangeNs = 0;
                    testView.setBackgroundColor(Color.rgb(200, 30, 30));
                    nextTrial();
                }
            }, 1000);
        }), wait);
    }

    private void finishConfig() {
        float med = Float.NaN;
        if (trialDelays.size() >= 3) {
            Long[] a = trialDelays.toArray(new Long[0]);
            java.util.Arrays.sort(a);
            med = a[a.length / 2] / 1e6f;
        }
        results.add(med);
        cfgIdx++;
        if (cfgIdx == configs.size() && !uiAdded) {        // also try handing the tap to the UI thread, at the best size
            uiAdded = true;
            int bi = bestIndex();
            if (bi >= 0) configs.add(new int[]{configs.get(bi)[0], 0});
        }
        if (cfgIdx < configs.size()) { startConfig(); return; }
        int best = bestIndex();
        int hz = Math.round(wm.getDefaultDisplay().getRefreshRate());
        StringBuilder sb = new StringBuilder("Touch delay, median of " + TRIALS + " (screen " + hz + " Hz):\n");
        for (int i = 0; i < results.size(); i++) {
            int[] c = configs.get(i);
            sb.append("capture 1/").append(c[0]).append(c[1] == 1 ? " · direct: " : " · via UI: ")
              .append(Float.isNaN(results.get(i)) ? "missed" : String.format(java.util.Locale.US, "%.0f ms", results.get(i)))
              .append(i == best ? "  ★" : "").append("\n");
        }
        if (best >= 0) {
            int[] c = configs.get(best);
            setCaptureScale(c[0]);
            tapOnCapture = c[1] == 1;
            prefs.edit().putInt("cap", c[0]).putBoolean("direct", tapOnCapture).apply();
            sb.append("Using ★ from now on.");
        } else sb.append("No taps arrived: is Accessibility on?");
        testing = false;
        testX = -1;
        if (testView != null) { wm.removeView(testView); testView = null; }
        setAllArmedLook(false);
        status.setText(sb.toString());
        updateInfo();
    }

    /** Fastest setting so far; within 0.5 ms prefer tapping straight from the capture thread. */
    private int bestIndex() {
        int best = -1;
        for (int i = 0; i < results.size(); i++) {
            float r = results.get(i);
            if (Float.isNaN(r)) continue;
            if (best < 0) { best = i; continue; }
            float b = results.get(best);
            if (r < b - 0.5f || (Math.abs(r - b) <= 0.5f && configs.get(i)[1] > configs.get(best)[1])) best = i;
        }
        return best;
    }

    private static int diff(int a, int b) {
        return Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b))
                + Math.abs(Color.blue(a) - Color.blue(b));
    }

    private void refreshSnapshot() { snapshot = spots.toArray(new Spot[0]); }

    private void addSpot() {
        if (spots.size() >= MAX_SPOTS) { toast("Max " + MAX_SPOTS + " spots"); return; }
        DisplayMetrics m = getResources().getDisplayMetrics();
        int n = spots.size();
        int cx = m.widthPixels / 2 + ((n % 3) - 1) * (int) (70 * density);
        int cy = m.heightPixels / 2 + ((n / 3) % 4 - 1) * (int) (70 * density);
        spots.add(new Spot(this, n + 1, cx, cy));
        refreshSnapshot();
        baseSet = false;
        status.setText(spots.size() + " spot(s). Place them, then SET");
    }

    private void removeSpot() {
        if (spots.isEmpty()) return;
        spots.remove(spots.size() - 1).remove();
        refreshSnapshot();
        status.setText(spots.size() + " spot(s)");
    }

    private void setAllArmedLook(boolean armedLook) { for (Spot s : spots) s.setArmedLook(armedLook); }

    private void buildPanel() {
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

        Button add = button("+");
        Button del = button("−");
        Button set = button("SET");
        armBtn = button("ARM");
        Button close = button("X");
        row.addView(add); row.addView(del); row.addView(set); row.addView(armBtn); row.addView(close);
        panel.addView(row);

        Button speed = button("SPEED TEST");
        panel.addView(speed);
        speed.setOnClickListener(v -> { if (!armed && !testing) startSpeedTest(); });

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        panel.addView(status);

        info = new TextView(this);
        info.setTextColor(Color.rgb(140, 200, 255));
        info.setTextSize(11);
        panel.addView(info);

        add.setOnClickListener(v -> { if (!armed) addSpot(); });
        del.setOnClickListener(v -> { if (!armed) removeSpot(); });
        set.setOnClickListener(v -> {
            if (armed) return;
            if (spots.isEmpty()) { toast("Add a spot with +"); return; }
            for (Spot s : spots) s.updatePos();
            if (!haveFrame) { toast("No screen image yet. Wait a second and try again"); return; }
            // give the capture thread a moment to read the new positions, then save colours
            main.postDelayed(() -> {
                for (Spot s : spots) { s.base = s.live; s.ready = true; s.invalidate(); }
                baseSet = true;
                status.setText("Colours saved for " + spots.size() + " spot(s). Tap ARM");
            }, 250);
        });
        armBtn.setOnClickListener(v -> {
            if (armed) {
                armed = false;
                armBtn.setText("ARM");
                setAllArmedLook(false);
                status.setText("Stopped · taps: " + tapCount);
                return;
            }
            if (!baseSet) { toast("Tap SET first"); return; }
            for (Spot s : spots) s.ready = true;
            tapCount = 0;
            setAllArmedLook(true);
            armBtn.setText("STOP");
            status.setText("Armed: watching " + spots.size() + " spot(s) (rings hidden for speed)…");
            updateInfo();
            armed = true;
        });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (60 * density);
        preferMaxRefresh(panelLp);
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
        int p = (int) (9 * density);
        b.setPadding(p, 0, p, 0);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void startAsForeground() {
        String ch = "tapper";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Auto Tapper", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Auto Tapper is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    @Override
    public void onDestroy() {
        testing = false;
        if (testView != null) { try { wm.removeView(testView); } catch (Exception ignored) { } testView = null; }
        armed = false;
        snapshot = new Spot[0];
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        for (Spot s : spots) s.remove();
        spots.clear();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }

    /** A draggable numbered ring. It watches the pixel at its centre and taps there. The centre is left empty. */
    private class Spot extends View {
        final int number;
        final WindowManager.LayoutParams lp;
        final int size;
        final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        volatile int x = -1, y = -1;
        volatile int live, base;
        volatile boolean ready = true;

        Spot(Context c, int number, int cx, int cy) {
            super(c);
            this.number = number;
            size = (int) (56 * density);
            ring.setColor(Color.GREEN);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(3 * density);
            text.setColor(Color.GREEN);
            text.setTextSize(13 * density);
            text.setFakeBoldText(true);
            lp = new WindowManager.LayoutParams(size, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = cx - size / 2;
            lp.y = cy - size / 2;
            wm.addView(this, lp);
            main.postDelayed(this::updatePos, 200);
        }

        @Override
        protected void onDraw(Canvas c) {
            float h = size / 2f, r = h - 3 * density, gap = 7 * density;
            c.drawCircle(h, h, r, ring);
            c.drawLine(h, h - r, h, h - gap, ring);
            c.drawLine(h, h + gap, h, h + r, ring);
            c.drawLine(h - r, h, h - gap, h, ring);
            c.drawLine(h + gap, h, h + r, h, ring);
            c.drawText(String.valueOf(number), 3 * density, 14 * density, text);
            if (baseSet) {   // small square in the corner showing this spot's saved colour
                fill.setColor(base);
                float q = 9 * density;
                c.drawRect(size - q - 2 * density, 2 * density, size - 2 * density, 2 * density + q, fill);
            }
        }

        float sx, sy; int ox, oy;
        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y;
            } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                lp.x = ox + (int) (e.getRawX() - sx);
                lp.y = oy + (int) (e.getRawY() - sy);
                wm.updateViewLayout(this, lp);
            } else if (e.getAction() == MotionEvent.ACTION_UP) {
                main.postDelayed(this::updatePos, 50);
                if (baseSet) { baseSet = false; status.setText("Spot moved: tap SET again"); invalidate(); }
            }
            return true;
        }

        void updatePos() {
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            x = loc[0] + size / 2;
            y = loc[1] + size / 2;
        }

        /** While armed the ring is invisible and lets touches through: one less layer for the phone to draw. */
        void setArmedLook(boolean armedLook) {
            if (armedLook) lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            lp.alpha = armedLook ? 0f : 1f;
            wm.updateViewLayout(this, lp);
        }

        void remove() { wm.removeView(this); }
    }
}
