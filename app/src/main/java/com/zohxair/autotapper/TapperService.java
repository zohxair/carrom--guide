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

public class TapperService extends Service {
    private static final int THRESHOLD = 60;   // how different the colour must be (sum of R,G,B differences)

    private WindowManager wm;
    private float density;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;

    private Marker watch, target;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private View savedSwatch, liveSwatch;
    private TextView status;
    private Button armBtn;

    private volatile int watchX, watchY;
    private volatile int liveColour;
    private volatile boolean haveFrame = false;
    private volatile int baseColour;
    private boolean baseSet = false;
    private volatile boolean armed = false;
    private long lastUiUpdate = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;
        startAsForeground();

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        buildOverlay();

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
        reader = ImageReader.newInstance(m.widthPixels, m.heightPixels, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("autotapper", m.widthPixels, m.heightPixels, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    private void onFrame(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            int x = watchX, y = watchY;
            if (x < 0 || y < 0 || x >= img.getWidth() || y >= img.getHeight()) return;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int off = y * plane.getRowStride() + x * plane.getPixelStride();
            int c = Color.rgb(buf.get(off) & 0xff, buf.get(off + 1) & 0xff, buf.get(off + 2) & 0xff);
            liveColour = c;
            haveFrame = true;

            if (armed && diff(c, baseColour) > THRESHOLD) {
                armed = false;
                main.post(this::fire);
            }
            long now = System.currentTimeMillis();
            if (now - lastUiUpdate > 200) {
                lastUiUpdate = now;
                main.post(() -> liveSwatch.setBackgroundColor(c));
            }
        } finally {
            img.close();
        }
    }

    private void fire() {
        int[] t = target.centre();
        boolean ok = TapAccessibility.tap(t[0], t[1]);
        status.setText(ok ? "Tapped!" : "Tap failed: turn Accessibility on");
        armBtn.setText("ARM");
        // keep markers untouchable a moment so the tap lands on the game, then make them draggable again
        main.postDelayed(() -> { watch.setTouchable(true); target.setTouchable(true); }, 300);
    }

    private static int diff(int a, int b) {
        return Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b))
                + Math.abs(Color.blue(a) - Color.blue(b));
    }

    private void updateWatchPoint() {
        int[] c = watch.centre();
        watchX = c[0];
        watchY = c[1];
    }

    private void buildOverlay() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        watch = new Marker(this, Color.RED, "W", m.widthPixels / 3, m.heightPixels / 2);
        target = new Marker(this, Color.GREEN, "T", m.widthPixels * 2 / 3, m.heightPixels / 2);
        watch.onMoved = this::updateWatchPoint;
        main.postDelayed(this::updateWatchPoint, 300);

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

        int sw = (int) (22 * density);
        savedSwatch = new View(this);
        savedSwatch.setBackgroundColor(Color.DKGRAY);
        row.addView(savedSwatch, new LinearLayout.LayoutParams(sw, sw));
        liveSwatch = new View(this);
        liveSwatch.setBackgroundColor(Color.DKGRAY);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(sw, sw);
        lp2.leftMargin = (int) (4 * density);
        row.addView(liveSwatch, lp2);

        Button set = button("SET");
        armBtn = button("ARM");
        Button close = button("X");
        row.addView(set);
        row.addView(armBtn);
        row.addView(close);
        panel.addView(row);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setText("Place W and T, then SET");
        panel.addView(status);

        set.setOnClickListener(v -> {
            if (armed) return;
            updateWatchPoint();
            if (!haveFrame) { toast("No screen image yet. Scroll or wait a second and try again"); return; }
            baseColour = liveColour;
            baseSet = true;
            savedSwatch.setBackgroundColor(baseColour);
            status.setText("Colour saved. Tap ARM");
        });
        armBtn.setOnClickListener(v -> {
            if (armed) {
                armed = false;
                armBtn.setText("ARM");
                watch.setTouchable(true);
                target.setTouchable(true);
                status.setText("Stopped");
                return;
            }
            if (!baseSet) { toast("Tap SET first"); return; }
            updateWatchPoint();
            watch.setTouchable(false);
            target.setTouchable(false);
            armBtn.setText("STOP");
            status.setText("Armed: watching…");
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
        int p = (int) (10 * density);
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
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (reader != null) reader.close();
        if (thread != null) thread.quitSafely();
        if (watch != null) watch.remove();
        if (target != null) target.remove();
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }

    /** A draggable ring marker. Its centre is left empty so it never covers the watched pixel. */
    private class Marker extends View {
        final WindowManager.LayoutParams lp;
        final int size;
        final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        final String label;
        Runnable onMoved;

        Marker(Context c, int colour, String label, int cx, int cy) {
            super(c);
            this.label = label;
            size = (int) (56 * density);
            ring.setColor(colour);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(3 * density);
            text.setColor(colour);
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
        }

        @Override
        protected void onDraw(Canvas c) {
            float h = size / 2f, r = h - 3 * density, gap = 7 * density;
            c.drawCircle(h, h, r, ring);
            c.drawLine(h, h - r, h, h - gap, ring);
            c.drawLine(h, h + gap, h, h + r, ring);
            c.drawLine(h - r, h, h - gap, h, ring);
            c.drawLine(h + gap, h, h + r, h, ring);
            c.drawText(label, 4 * density, 14 * density, text);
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
                main.postDelayed(() -> { if (onMoved != null) onMoved.run(); }, 50);
            }
            return true;
        }

        int[] centre() {
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            return new int[]{loc[0] + size / 2, loc[1] + size / 2};
        }

        void setTouchable(boolean t) {
            if (t) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            wm.updateViewLayout(this, lp);
        }

        void remove() { wm.removeView(this); }
    }
}
