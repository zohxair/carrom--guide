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
 * Plays "Telephone" (v14.9: types ahead from the digit stream instead of one press per screen check). Reads the strip, and presses the
 * matching keypad keys left to right. It waits until each press shows up on screen (the digit turns
 * grey) before the next one, so it never presses the same digit twice.
 * Digit shapes were learned from a screen recording of the game.
 */
public class PhoneService extends Service {
    private static final int SCALE = 2;

    // Digit shapes (0-9) learned from the game's orange digits: 32x32, 0-f = ink, aspect = width/height
    static final String[] TPL = {
        "000000000148adfffea9410000000000000000015befffffffffec71000000000000003aeffffffffffffffb40000000000005cfffffffffffffffffd610000000005cfffffffffffffffffffe6000000003cfffffffffffffffffffffd400000018fffffffffffffffffffffffb1000004efffffffffecccefffffffffe5000017ffffffffea411149effffffffb10003dfffffffe810000016efffffffe30004efffffffb1000000019ffffffff80006effffffe60000000003dfffffffb000bfffffffd20000000001cfffffffd000dfffffffb10000000001afffffffe000efffffffa000000000009ffffffff000ffffffffa000000000008ffffffff000ffffffffa000000000009ffffffff000efffffffa000000000009ffffffff000dfffffffb10000000001afffffffe000bfffffffc20000000001cfffffffd0007effffffe60000000003dfffffffb0004efffffffa1000000019ffffffff80003dfffffffe810000016efffffffe400018ffffffffeb521249effffffffb100004effffffffffdcdefffffffffe50000018fffffffffffffffffffffffa10000003cfffffffffffffffffffffd4000000004cfffffffffffffffffffd500000000004cfffffffffffffffffd50000000000003aeffffffffffffffb40000000000000015befffffffffeb5100000000000000000138aacfdaa8310000000000",
        "000000012489dfffffffe400000000000002359bdeffffffffffe40000000000029deeffffffffffffffe4000000000003dfffffffffffffffffe4000000000003dfffffffffffffffffe4000000000003dfffffffffffffffffe4000000000003dfffffffffffffffffe4000000000003dfffffffffffffffffe4000000000003dfffffdcceffffffffe4000000000003cbb954211affffffffe4000000000001210000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe4000000000000000000000affffffffe5000000000006766666667dfffffffffa76666666000ffffffffffffffffffffffffffffe100ffffffffffffffffffffffffffffe100ffffffffffffffffffffffffffffe100ffffffffffffffffffffffffffffe100fffffffffffffffffffffffffffff100fffffffffffffffffffffffffffff100fffffffffffffffffffffffffffff10",
        "0000000001359beffffda841000000000000000049deffffffffffeb6100000000000039efffffffffffffffeb400000000016dfffffffffffffffffffd6000000017efffffffffffffffffffffd40000005efffffffffffffffffffffffb200003dffffffffffffffffffffffffe500029ffffffffffc9999befffffffffc2003dffffffffe72000016effffffffd3006efffffffe7100000018efffffffe400cffffffffc2000000003dfffffffe400ddeeeeeed70000000003dfffffffe40022222222210000000018efffffffd3000000000000000000005dffffffffa100000000000000000005dffffffffe400000000000000000028dfffffffff91000000000000000015bffffffffffa2000000000000000039effffffffffa200000000000000028dffffffffffe920000000000000016cfffffffffffc51000000000000014aeffffffffffd82000000000000004aeffffffffffd930000000000000028dffffffffffe930000000000000015cfffffffffffa41000000000000004aeffffffffffffcaaaaaaaaaaaaaa00bffffffffffffffffffffffffffffe00bffffffffffffffffffffffffffffe00bffffffffffffffffffffffffffffe00bffffffffffffffffffffffffffffe00bffffffffffffffffffffffffffffe00bffffffffffffffffffffffffffffe00bffffffffffffffffffffffffffffe0",
        "000000000137adfffffca73100000000000000025befffffffffffeb610000000000015cfffffffffffffffffb410000000029efffffffffffffffffffd610000002aefffffffffffffffffffffd40000018ffffffffffffffffffffffffb200004efffffffffffeefffffffffffe40002afffffffffc863369dffffffffe70003dffffffffa20000004cffffffff90004efffffffc2000000009ffffffff700037888888850000000009fffffffe40000000000000000000004cfffffffb2000000000000014444459dfffffffd4000000000000005effffffffffffeb40000000000000006effffffffffeb6200000000000000006effffffffffb51000000000000000006efffffffffffec820000000000000006effffffffffffffb3000000000000004bccccdefffffffffc30000000000000011111148dffffffff800011111111100000000006efffffffe100dddddddda10000000002cffffffff100ffffffffe60000000005dffffffff100dffffffffd610000013bfffffffff1009fffffffffec877779dfffffffffe1003dffffffffffffffffffffffffff900016effffffffffffffffffffffffd3000018effffffffffffffffffffffe500000018effffffffffffffffffffd50000000015bfffffffffffffffffe930000000000016aefffffffffffed94100000000000000136aaeffffba942000000000",
        "00000000000003cfffffffffffb200000000000000001aefffffffffffb200000000000000017effffffffffffb20000000000000006dfffffffffffffb2000000000000003cffffffffffffffb200000000000001aeffffffffffffffb200000000000018efffffffffffffffb20000000000006dffffffffffffffffb2000000000004cffffffe9affffffffb200000000003afffffff925efffffffb200000000018effffffb205ffffffffb20000000006effffffd5005efffffffb2000000004cffffffe71005efffffffb200000002bfffffffa20005efffffffb200000028fffffffc300005efffffffb20000015effffffe5000005efffffffb2000004dfffffff71000005efffffffb200003bfffffffa20000005efffffffb20000aeffffffd522222227ffffffffc42210efffffffeddddddddefffffffffdddb4ffffffffffffffffffffffffffffffe4ffffffffffffffffffffffffffffffd4ffffffffffffffffffffffffffffffd5ffffffffffffffffffffffffffffffd5ffffffffffffffffffffffffffffffd4ffffffffffffffffffffffffffffffe567777777777777777bffffffffd87762000000000000000005ffffffffb20000000000000000000005ffffffffb20000000000000000000005efffffffb20000000000000000000005efffffffb20000000000000000000006efffffffb20000",
        "00017fffffffffffffffffffffffc20000017fffffffffffffffffffffffc2000002bfffffffffffffffffffffffc2000004dfffffffffffffffffffffffc2000004ffffffffffffffffffffffffc2000005ffffffffffffffffffffffffc2000006fffffffeeeeeeeeeeeeeeeeeb1000006ffffffa3333333333333333320000019ffffff7000000000000000000000003cfffffe4000000000000000000000003efffffd2001337999853200000000004ffffffd226beeffffffec83000000004ffffffd8cfffffffffffffd820000005ffffffffffffffffffffffffc3000018fffffffffffffffffffffffffc20002bffffffffffffffffffffffffff91003dfffffffffebaaaabefffffffffe5004efffffffe941000014bfffffffffb0027888888851000000003cffffffffd00000000000000000000006effffffff00000000000000000000005effffffff01555555555100000000017fffffffff02ffffffffe81000000004dffffffffe01fffffffffe831000025bfffffffffc00affffffffffeca99acefffffffffe7004dffffffffffffffffffffffffffb20016effffffffffffffffffffffffd4000029fffffffffffffffffffffffe600000018effffffffffffffffffffd60000000014beffffffffffffffffe9300000000000149deffffffffffec830000000000000000359abeffeaa842000000000",
        "0000000000269befffdb9510000000000000000026cefffffffffeb72000000000000016cfffffffffffffffb51000000000029efffffffffffffffffe710000000029efffffffffffffffffffe7100000018efffffffffffffffffffffd50000006effffffffffedeffffffffffb200003cffffffffe963236aefffffffd500016ffffffffc410000015ceeeeeee81002cfffffffc30000000002333333320004effffffe600000000000000000000008effffffb10000358999742000000000cfffffff80015aeffffffed931000000effffffe604aefffffffffffd8200000fffffffe45dffffffffffffffe920000ffffffffdeffffffffffffffffe71000fffffffffffffffffffffffffffd4000fffffffffffffffeefffffffffffa100effffffffffeb75347beffffffffd200dfffffffffb410000018efffffffe3008efffffff92000000002cfffffffe3004effffffe60000000001bffffffff4002cfffffffb2000000002cfffffffe30016ffffffff9200000018efffffffd20003cffffffffc732224aeffffffffc100006efffffffffddddefffffffffe60000019fffffffffffffffffffffffa200000029fffffffffffffffffffffc30000000029effffffffffffffffffb4000000000016dfffffffffffffffe92000000000000027cefffffffffed9410000000000000000159adffeba952000000000",
        "bffffffffffffffffffffffffffffff0bffffffffffffffffffffffffffffff0bffffffffffffffffffffffffffffff0bffffffffffffffffffffffffffffff0bffffffffffffffffffffffffffffff0bffffffffffffffffffffffffffffff0bffffffffffffffffffffffffffffff09ccccccccccccccccccefffffffffff011111111111111111129ffffffffffb00000000000000000003efffffffffd30000000000000000002afffffffffe600000000000000000016efffffffffb10000000000000000003dfffffffffe40000000000000000001affffffffff800000000000000000016efffffffffc20000000000000000002cffffffffff600000000000000000019efffffffffa10000000000000000005dfffffffffd40000000000000000002bffffffffff800000000000000000009efffffffffb20000000000000000005dfffffffffe60000000000000000001affffffffff910000000000000000008efffffffffd30000000000000000004cfffffffffe700000000000000000029ffffffffffb10000000000000000007efffffffffe40000000000000000004bffffffffff900000000000000000018ffffffffffd20000000000000000005efffffffffe70000000000000000003bffffffffffb10000000000000000017ffffffffffd40000000000000000004dffffffffff9100000000000000",
        "0000000036aaeffffffba841000000000000014adeffffffffffffeb6200000000003aeffffffffffffffffffc5100000004cfffffffffffffffffffffe71000003cfffffffffffffffffffffffe5000017fffffffffffffffffffffffffb20003cfffffffffffffffffffffffffe50004effffffffea777779dfffffffff81005efffffffd510000003bffffffff91004efffffff90000000007efffffffa1004efffffff91000000007effffffe71002bfffffffd610000003bfffffffd400005efffffffeca6569bdffffffff81000017efffffffffffffffffffffe9200000015befffffffffffffffffeb610000000003bfffffffffffffffffc410000000028dfffffffffffffffffffe930000003bfffffffffffffffffffffffd510002affffffffffeccceffffffffffc30006efffffffea53111359effffffffa100bffffffff81000000005dfffffffd200efffffffd30000000001cffffffff200ffffffffd40000000002cffffffff300fffffffffb3100000028effffffff300dfffffffffda777779deffffffffe2008effffffffffffffffffffffffffc1004dfffffffffffffffffffffffffe710017effffffffffffffffffffffffb2000018effffffffffffffffffffffb300000017dfffffffffffffffffffe8200000000027befffffffffffffec8300000000000001369aaefffebaa73100000000",
        "00000000259aeffffca631000000000000000038deffffffffffda4100000000000017dfffffffffffffffea300000000002aeffffffffffffffffffc5000000002afffffffffffffffffffffc500000016fffffffffffffffffffffffc4000003dfffffffffeddddefffffffffa200007effffffffb422225aefffffffe60000dffffffffb200000017dfffffffb3000ffffffffe50000000018effffffd5000ffffffffd30000000002cffffffea200ffffffffe50000000017dfffffffd300effffffffb300000029effffffffd300cfffffffffd86667adffffffffffd4005effffffffffffffffffffffffffd4002bffffffffffffffffffffffffffd50004effffffffffffffffeceffffffe500016dffffffffffffffe83cffffffd4000014cffffffffffffc512cffffffd400000027cefffffeec72003dffffffd300000000135899853200018effffffd30000000000000000000002bffffffe910013333333210000000029effffffd50003deeeeeed9200000039efffffffa20003dffffffffc866668cffffffffe6000017ffffffffffffffffffffffff92000003cffffffffffffffffffffffb400000004dffffffffffffffffffffb40000000005dfffffffffffffffffea4000000000004aeffffffffffffffd82000000000000015aeeffffffffec9410000000000000000136abdfebaa6200000000000",
    };
    static final float[] TPL_AR = {0.904f, 0.899f, 0.930f, 0.904f, 0.971f, 0.930f, 0.918f, 0.957f, 0.917f, 0.918f};
    private static final int N = 32;
    private static final float[][] TPLF = new float[10][N * N];
    static {
        for (int d = 0; d < 10; d++)
            for (int i = 0; i < N * N; i++)
                TPLF[d][i] = Character.digit(TPL[d].charAt(i), 16) / 15f;
    }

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

    // keypad centres (capture px), index = digit
    private final float[] keyX = new float[10], keyY = new float[10];
    private boolean keysFound = false;

    // typing state. The strip shows the last few digits of one long stream: grey = typed, orange = still to type.
    // We keep the whole stream (seq) as it arrives and type from it at our own pace, so a blurry frame while the
    // strip slides doesn't stop the typing; the grey/orange split tells us how many presses the game has taken.
    private static final int SEQ = 4096, AHEAD = 4;
    private static final long GAP_MS = 50, PRESS_MS = 22, LOST_MS = 380;
    private final int[] seq = new int[SEQ];
    private final long[] sentAt = new long[SEQ];
    private int seqLen = 0, sent = 0, confirmed = 0, presses = 0;
    private long lastTap = 0, lastClean = 0;
    private final int[] win = new int[12]; private int winN = 0, winOrange = 0;

    /** All digits in the strip read cleanly (no blur, even spacing)? Fills win[] and winOrange. */
    private boolean readWindow(List<Glyph> gl, int w) {
        winN = 0; winOrange = 0;
        if (gl.isEmpty() || gl.size() > win.length) return false;
        for (Glyph g : gl) if (g.digit < 0 && g.orange) return false;     // a grey digit we can't read is a wildcard
        float pitch = gl.size() > 1 ? (gl.get(gl.size() - 1).x - gl.get(0).x) / (gl.size() - 1) : w;
        if (pitch < w * 0.08f) return false;
        boolean seenOrange = false;
        for (int i = 0; i < gl.size(); i++) {
            Glyph g = gl.get(i);
            if (i > 0) { float d = g.x - gl.get(i - 1).x; if (d < 0.8f * pitch || d > 1.2f * pitch) return false; }
            if (g.orange) { seenOrange = true; winOrange++; } else if (seenOrange) return false;   // grey after orange: misread
            win[winN++] = g.digit;
        }
        return true;
    }

    /** Line the window up with the stream we have, append the new digits, update how many the game has taken. */
    private void learn(long now) {
        lastClean = now;
        if (seqLen == 0) {
            for (int i = 0; i < winN; i++) seq[i] = win[i];
            seqLen = winN; confirmed = sent = winN - winOrange;
            return;
        }
        int pending = 0;                 // presses sent recently enough that they may not show yet
        for (int i = sent; i > confirmed && i > sent - AHEAD - 2; i--) if (now - sentAt[i % SEQ] < LOST_MS) pending++;
        int pick = -1;
        for (int pass = 0; pass < 2 && pick < 0; pass++)
            for (int add = 0; add <= Math.min(winN, 6); add++) {
                int o = winN - add;                     // digits of the window already in seq
                if (o > seqLen) continue;
                boolean match = true;
                for (int i = 0; i < o && match; i++) match = win[i] < 0 || seq[(seqLen - o + i) % SEQ] < 0 || seq[(seqLen - o + i) % SEQ] == win[i];
                if (!match) continue;
                int T = seqLen + add - winOrange;       // typed so far according to the colours
                if (pass == 0 && (T > sent || T < sent - pending)) continue;
                pick = add; break;
            }
        if (pick < 0) return;
        for (int i = winN - pick; i < winN; i++) seq[(seqLen++) % SEQ] = win[i];
        int T = seqLen - winOrange;
        confirmed = Math.max(0, T);
        if (T > sent) sent = T;                         // the game took more than we sent (manual taps): follow it
        else if (T < sent && now - sentAt[(T + 1) % SEQ] > LOST_MS) { sent = T; lastTap = now - GAP_MS + 30; }   // the oldest press never showed: lost, type from there again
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
        thread = new HandlerThread("phone");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(PhoneService.this::stopSelf); }
        }, bg);
        int w = realW / SCALE, h = realH / SCALE;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("phonebot", w, h, m.densityDpi / SCALE,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    // ---------- pixels ----------
    private ByteBuffer buf;
    private int rs, ps;
    private int px(int x, int y) {
        int o = y * rs + x * ps;
        return ((buf.get(o) & 0xff) << 16) | ((buf.get(o + 1) & 0xff) << 8) | (buf.get(o + 2) & 0xff);
    }
    private static boolean isOrange(int c) {      // solid orange = not yet typed (fading-in digits don't count)
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return Math.abs(r - 242) < 18 && Math.abs(g - 124) < 22 && Math.abs(b - 72) < 28;
    }
    private static boolean isGrey(int c) {        // already typed
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        return Math.abs(r - g) < 20 && Math.abs(g - b) < 25 && r > 150 && r < 228;
    }
    private static boolean isInk(int c) {         // dark brown keypad digits
        return (c >> 16 & 0xff) < 140 && (c >> 8 & 0xff) < 110 && (c & 0xff) < 100;
    }

    // ---------- keypad ----------
    private void findKeys(int w, int h) {
        int y0 = (int) (h * 0.58f), y1 = (int) (h * 0.985f);
        int[] rowC = new int[h];
        for (int y = y0; y < y1; y++) for (int x = 0; x < w; x += 2) if (isInk(px(x, y))) rowC[y]++;
        List<int[]> rows = runs(rowC, y0, y1, 2, 6);
        if (rows.size() == 4) {
            int[] colC = new int[w];
            for (int y = rows.get(0)[0]; y <= rows.get(2)[1]; y++) for (int x = 0; x < w; x++) if (isInk(px(x, y))) colC[x]++;
            List<int[]> cols = runs(colC, 0, w, 2, 10);
            if (cols.size() == 3) {
                float[] cx = new float[3], cy = new float[4];
                for (int i = 0; i < 3; i++) cx[i] = (cols.get(i)[0] + cols.get(i)[1]) / 2f;
                for (int i = 0; i < 4; i++) cy[i] = (rows.get(i)[0] + rows.get(i)[1]) / 2f;
                for (int d = 1; d <= 9; d++) { keyX[d] = cx[(d - 1) % 3]; keyY[d] = cy[(d - 1) / 3]; }
                keyX[0] = cx[1]; keyY[0] = cy[3];
                keysFound = true;
                return;
            }
        }
        // fallback: positions measured on a 1080x2340 phone
        float[] fx = {0.176f, 0.5f, 0.822f}, fy = {0.651f, 0.742f, 0.832f, 0.923f};
        for (int d = 1; d <= 9; d++) { keyX[d] = fx[(d - 1) % 3] * w; keyY[d] = fy[(d - 1) / 3] * h; }
        keyX[0] = 0.5f * w; keyY[0] = fy[3] * h;
        keysFound = true;
    }

    /** Runs of counts >= minCount, merging gaps shorter than gap. */
    private static List<int[]> runs(int[] c, int from, int to, int minCount, int gap) {
        List<int[]> out = new ArrayList<>();
        int s = -1, last = -1;
        for (int i = from; i < to; i++) {
            if (c[i] >= minCount) {
                if (s < 0) s = i;
                else if (i - last > gap) { out.add(new int[]{s, last}); s = i; }
                last = i;
            }
        }
        if (s >= 0) out.add(new int[]{s, last});
        return out;
    }

    // ---------- strip ----------
    /** One digit in the strip: centre x, orange or grey, and (if orange) which digit. */
    private static class Glyph { float x; boolean orange; int digit = -1; float score = 9; }

    private List<Glyph> readStrip(int w, int h) {
        int y0 = (int) (h * 0.33f), y1 = (int) (h * 0.56f), bh = y1 - y0;
        int[] co = new int[w], cg = new int[w];
        for (int y = y0; y < y1; y++)
            for (int x = 0; x < w; x++) {
                int c = px(x, y);
                if (isOrange(c)) co[x]++; else if (isGrey(c)) cg[x]++;
            }
        // segments of columns containing digit ink
        List<int[]> segs = new ArrayList<>();
        int x = 0;
        while (x < w) {
            if (co[x] + cg[x] >= 3) {
                int s = x;
                while (x < w && co[x] + cg[x] >= 3) x++;
                segs.add(new int[]{s, x - 1});
            }
            x++;
        }
        List<Glyph> res = new ArrayList<>();
        if (segs.isEmpty()) return res;
        // vertical extents, to drop partial (sliding / cut) digits
        int[] top = new int[segs.size()], bot = new int[segs.size()];
        boolean[] isO = new boolean[segs.size()];
        int H = 0;
        for (int k = 0; k < segs.size(); k++) {
            int s = segs.get(k)[0], e = segs.get(k)[1];
            int so = 0, sg = 0;
            for (int i = s; i <= e; i++) { so += co[i]; sg += cg[i]; }
            isO[k] = so > sg;
            top[k] = -1; bot[k] = -1;
            for (int y = y0; y < y1; y++) {
                boolean any = false;
                for (int i = s; i <= e && !any; i++) { int c = px(i, y); any = isO[k] ? isOrange(c) : isGrey(c); }
                if (any) { if (top[k] < 0) top[k] = y; bot[k] = y; }
            }
            if (top[k] >= 0) H = Math.max(H, bot[k] - top[k] + 1);
        }
        float exp = 0.92f * H;
        for (int k = 0; k < segs.size(); k++) {
            if (top[k] < 0 || bot[k] - top[k] + 1 < 0.85f * H) continue;
            int s = segs.get(k)[0], e = segs.get(k)[1], wd = e - s + 1;
            int parts = Math.max(1, Math.round(wd / exp));
            if (parts == 1 && wd < 0.6f * exp) continue;
            int[] cuts = new int[parts + 1];
            cuts[0] = s; cuts[parts] = e + 1;
            for (int j = 1; j < parts; j++) {           // touching digits: split at the thinnest column
                int c0 = s + j * wd / parts, lo = Math.max(s + 1, c0 - (int) (exp * 0.25f)), hi = Math.min(e, c0 + (int) (exp * 0.25f));
                int best = c0, bv = Integer.MAX_VALUE;
                for (int i = lo; i < hi; i++) { int v = isO[k] ? co[i] : cg[i]; if (v < bv) { bv = v; best = i; } }
                cuts[j] = best;
            }
            for (int j = 0; j < parts; j++) {
                Glyph g = new Glyph();
                g.x = (cuts[j] + cuts[j + 1] - 1) / 2f;
                g.orange = isO[k];
                classify(g, cuts[j], cuts[j + 1] - 1, top[k], bot[k]);
                res.add(g);
            }
        }
        return res;
    }

    private final float[] canvas = new float[N * N];

    /** Scale the digit into 32x32 (keeping its shape) and compare with each learned digit. */
    private boolean ink(Glyph g, int c) { return g.orange ? isOrange(c) : isGrey(c); }

    private void classify(Glyph g, int x0, int x1, int y0, int y1) {
        // tight box of orange ink
        int l = x1, r = x0, t = y1, b = y0;
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++)
            if (ink(g, px(x, y))) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y; }
        if (r < l || b < t) return;
        int bw = r - l + 1, bhh = b - t + 1;
        float sc = (float) N / Math.max(bw, bhh);
        int ow = Math.max(1, Math.round(bw * sc)), oh = Math.max(1, Math.round(bhh * sc));
        int ox = (N - ow) / 2, oy = (N - oh) / 2;
        java.util.Arrays.fill(canvas, 0);
        for (int j = 0; j < oh; j++) {
            int sy0 = t + (int) (j / sc), sy1 = Math.max(sy0 + 1, t + (int) ((j + 1) / sc));
            for (int i = 0; i < ow; i++) {
                int sx0 = l + (int) (i / sc), sx1 = Math.max(sx0 + 1, l + (int) ((i + 1) / sc));
                int on = 0, tot = 0;
                for (int yy = sy0; yy < sy1 && yy <= b; yy++) for (int xx = sx0; xx < sx1 && xx <= r; xx++) { tot++; if (ink(g, px(xx, yy))) on++; }
                canvas[(oy + j) * N + ox + i] = tot > 0 ? (float) on / tot : 0;
            }
        }
        float ar = (float) bw / bhh;
        float best = 9, second = 9; int bd = -1;
        for (int d = 0; d < 10; d++) {
            float sum = 0;
            float[] tp = TPLF[d];
            for (int i = 0; i < N * N; i++) sum += Math.abs(canvas[i] - tp[i]);
            float score = sum / (N * N) + 0.3f * (float) Math.abs(Math.log(ar / TPL_AR[d]));
            if (score < best) { second = best; best = score; bd = d; } else if (score < second) second = score;
        }
        if (best < 0.17f && second - best > 0.03f) { g.digit = bd; g.score = best; }
    }

    // ---------- main loop ----------
    private void onFrame(ImageReader rd) {
        Image img = rd.acquireLatestImage();
        if (img == null) return;
        try {
            if (!running) return;
            Image.Plane plane = img.getPlanes()[0];
            buf = plane.getBuffer();
            rs = plane.getRowStride();
            ps = plane.getPixelStride();
            int w = img.getWidth(), h = img.getHeight();
            if (!keysFound) findKeys(w, h);

            List<Glyph> gl = readStrip(w, h);
            long now = SystemClock.uptimeMillis();
            boolean clean = readWindow(gl, w);
            if (clean) learn(now);
            else if (seqLen > 0 && now - lastClean > 1500) { seqLen = 0; post("Lost track - re-reading…  presses " + presses); }
            if (seqLen > 0 && sent < seqLen && sent - confirmed < AHEAD && now - lastTap >= GAP_MS) {
                int d = seq[sent % SEQ];
                if (d < 0) { seqLen = 0; return; }
                sent++; presses++; lastTap = now;
                sentAt[sent % SEQ] = now;
                final float tx = keyX[d] * SCALE, ty = keyY[d] * SCALE;
                main.post(() -> {
                    if (!TapAccessibility.tap(tx, ty, PRESS_MS)) status.setText("Tap FAILED: turn Auto Tapper on in Settings > Accessibility");
                });
            }
            post(seqLen == 0 ? "Reading…  presses " + presses : "Queue " + Math.max(0, seqLen - sent) + " · typed " + confirmed + " · presses " + presses);
        } finally {
            img.close();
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
        panel.setBackgroundColor(Color.argb(230, 60, 60, 80));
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
        runBtn = button("START TELEPHONE");
        runBtn.setTextSize(18);
        runBtn.setBackgroundColor(Color.rgb(30, 140, 70));
        Button close = button("X");
        row.addView(runBtn); row.addView(close);
        panel.addView(row);
        status = new TextView(this);
        status.setTextColor(Color.LTGRAY);
        status.setText("v" + BuildConfig.VERSION_NAME + " · Open Telephone, tap START, then start the round");
        panel.addView(status);

        runBtn.setOnClickListener(v -> {
            running = !running;
            runBtn.setText(running ? "STOP" : "START TELEPHONE");
            runBtn.setBackgroundColor(running ? Color.rgb(170, 40, 40) : Color.rgb(30, 140, 70));
            if (running) { keysFound = false; seqLen = 0; sent = 0; confirmed = 0; presses = 0; lastTap = 0; }
            else status.setText("Stopped");
        });
        close.setOnClickListener(v -> stopSelf());

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (8 * density);
        panelLp.y = (int) (100 * density);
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
        String ch = "phone";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch, "Telephone Bot", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("Telephone Bot is running")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(5, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(5, n);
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
