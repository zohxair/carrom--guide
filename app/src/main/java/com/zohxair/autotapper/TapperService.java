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
    private static final long PRESS_MS = 5;       // very short press: counts on touch-down and lift almost at once
    private static final long TAP_GAP_MS = 25;   // spacing between queued taps so they don't cancel each other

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
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(TapperService.this::stopSelf); }
        }, bg);

        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        // half resolution: a quarter of the pixels to copy per frame, so each frame is ready sooner
        reader = ImageReader.newInstance(m.widthPixels / 2, m.heightPixels / 2, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("autotapper", m.widthPixels / 2, m.heightPixels / 2, m.densityDpi / 2,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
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
            for (Spot s : snapshot) {
                int x = s.x / 2, y = s.y / 2;
                if (x < 0 || y < 0 || x >= w || y >= h) continue;
                int off = y * rs + x * ps;
                int c = Color.rgb(buf.get(off) & 0xff, buf.get(off + 1) & 0xff, buf.get(off + 2) & 0xff);
                s.live = c;
                if (!armed) continue;
                boolean changed = diff(c, s.base) > THRESHOLD;
                if (s.ready && changed) {
                    s.ready = false;                 // tap once, then wait for the colour to return
                    tapNow(s);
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
    private void tapNow(Spot s) {
        long now = System.nanoTime();
        if (now - lastTapNs < TAP_GAP_MS * 1_000_000L) { main.post(() -> queueTap(s)); return; }   // another tap still in progress
        lastTapNs = now;
        boolean ok = TapAccessibility.tap(s.x, s.y, PRESS_MS);
        main.post(() -> {
            if (ok) { tapCount++; status.setText("Armed · taps: " + tapCount + " (last: spot " + s.number + ")"); }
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
            if (TapAccessibility.tap(x, y, PRESS_MS)) {
                tapCount++;
                status.setText("Armed · taps: " + tapCount + " (last: spot " + s.number + ")");
            } else {
                status.setText("Tap failed: turn Auto Tapper on in Accessibility");
            }
        }, at);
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

    private void setAllTouchable(boolean t) { for (Spot s : spots) s.setTouchable(t); }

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

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        panel.addView(status);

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
                setAllTouchable(true);
                status.setText("Stopped · taps: " + tapCount);
                return;
            }
            if (!baseSet) { toast("Tap SET first"); return; }
            for (Spot s : spots) s.ready = true;
            tapCount = 0;
            setAllTouchable(false);
            armBtn.setText("STOP");
            status.setText("Armed: watching " + spots.size() + " spot(s)…");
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

        void setTouchable(boolean t) {
            if (t) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            wm.updateViewLayout(this, lp);
        }

        void remove() { wm.removeView(this); }
    }
}
