package com.zohxair.autotapper;

import java.util.Locale;

/**
 * Brick (balls vs numbered blocks): reads the board (block numbers by template OCR), simulates every ball of a
 * shot for ~150 aim angles and picks the one that clears the most, always clearing whatever would cross the danger
 * line next turn. Also reads the dotted aim line so the drag can be corrected until the aim is exactly right.
 * Coordinates are capture pixels (half the screen); the layout is measured for a 540-wide capture and scaled.
 */
public class BrickBrain {
    byte[] px; int rs, ps, w, h;
    float u = 1f;
    final StringBuilder log = new StringBuilder();
    private int logLines = 0;
    synchronized void log(String s) {
        if (logLines > 6000) { log.delete(0, log.length() / 2); logLines /= 2; }
        log.append(s).append('\n'); logLines++;
    }

    int rgb(int x, int y) {
        int o = y * rs + x * ps;
        return ((px[o] & 0xff) << 16) | ((px[o + 1] & 0xff) << 8) | (px[o + 2] & 0xff);
    }
    static int R(int c) { return c >> 16 & 0xff; }
    static int G(int c) { return c >> 8 & 0xff; }
    static int B(int c) { return c & 0xff; }
    static int mn(int c) { return Math.min(R(c), Math.min(G(c), B(c))); }
    static int mx(int c) { return Math.max(R(c), Math.max(G(c), B(c))); }
    static boolean bg(int c) { return Math.abs(R(c) - 9) < 14 && Math.abs(G(c) - 40) < 16 && Math.abs(B(c) - 101) < 18; }

    // ---------- layout ----------
    static final int COLS = 6;
    int topY = -1;                      // first row under the white line at the top
    float x0, pitchX, bw, y0, pitchY, bh, dangerY, ballR;
    int rows;
    String why = "";

    boolean layout() {
        u = w / 540f;
        topY = -1;
        for (int y = (int) (h * 0.25f); y < h * 0.5f; y++) {
            int n = 0, k = 0;
            for (int x = w / 10; x < w * 9 / 10; x += 6) { k++; if (mn(rgb(x, y)) > 215) n++; }
            if (n * 10 >= k * 9) { while (y < h && mn(rgb(w / 2, y)) > 150) y++; topY = y; break; }
        }
        if (topY < 0) { why = "no top line"; return false; }
        x0 = 32 * u; pitchX = 81.2f * u; bw = 71 * u;
        y0 = topY + 14 * u; pitchY = 85.4f * u; bh = 66 * u;
        ballR = 11 * u;
        dangerY = y0 + 5 * pitchY + bh;
        rows = 6;
        return true;
    }

    // ---------- board ----------
    final int[][] hp = new int[8][COLS];        // 0 = empty, -1 = +ball pickup, >0 = block number
    int blocks, unread;
    float launchX = -1, launchY = -1; int balls = 0;

    float cellX(int c) { return x0 + c * pitchX; }
    float cellY(int r) { return y0 + r * pitchY; }

    /** Reads the board. Returns false if something looks off (animation, balls in the way). */
    boolean board() {
        blocks = 0; unread = 0;
        for (int r = 0; r < 8; r++) for (int c = 0; c < COLS; c++) hp[r][c] = 0;
        for (int r = 0; r < rows; r++)
            for (int c = 0; c < COLS; c++) {
                int cx = Math.round(cellX(c) + bw / 2), cy = Math.round(cellY(r) + bh / 2);
                int sat = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int col = rgb(cx + Math.round(dx * bw * 0.38f), cy + Math.round(dy * bh * 0.38f));
                        n++; if (mx(col) - mn(col) > 50 && !bg(col)) sat++;
                    }
                if (sat >= 6) {
                    int v = number(Math.round(cellX(c)), Math.round(cellY(r)), Math.round(bw), Math.round(bh), true);
                    if (v <= 0) { v = -2; unread++; }                  // filled in below with a safe guess
                    hp[r][c] = v; blocks++;
                } else if (sat <= 1) {
                    // +1 ball ring: white ring in an empty cell
                    int wn = 0;
                    for (int dx = -(int) (bw * 0.3f); dx <= bw * 0.3f; dx++) if (mn(rgb(cx + dx, cy)) > 200) wn++;
                    if (wn >= 4 && wn < bw * 0.45f) hp[r][c] = -1;
                } else { why = "half a block r" + r + " c" + c; return false; }
            }
        // a number we couldn't read: assume the biggest one on the board (plays it safe)
        if (unread > 0) {
            int mxv = 1;
            for (int r = 0; r < rows; r++) for (int c = 0; c < COLS; c++) if (hp[r][c] > mxv) mxv = hp[r][c];
            for (int r = 0; r < rows; r++) for (int c = 0; c < COLS; c++) if (hp[r][c] == -2) hp[r][c] = mxv;
            if (unread * 2 > blocks) { why = "can't read the numbers"; return false; }
        }
        // launcher: the white disc near the bottom
        launchX = -1;
        int yb = (int) (h * 0.97f), ya = (int) (h * 0.85f);
        long sx = 0, sy = 0; int n = 0;
        for (int y = ya; y < yb; y += 2)
            for (int x = 0; x < w; x += 2) if (mn(rgb(x, y)) > 225) { sx += x; sy += y; n++; }
        if (n < 60 * u * u) { why = "no launcher"; return false; }
        launchX = (float) sx / n; launchY = (float) sy / n;
        balls = number(Math.round(launchX - 24 * u), Math.round(launchY - 18 * u), Math.round(48 * u), Math.round(36 * u), false);
        if (balls <= 0) balls = 1;
        if (balls > 150) balls = 150;      // a misread: keep the simulation quick
        return true;
    }

    /** White balls anywhere in the play area (outside blocks and the launcher) = a shot is still going. */
    boolean flying() {
        int n = 0;
        int yb = (int) (launchY > 0 ? launchY + 30 * u : h * 0.97f);
        for (int y = topY + 2; y < Math.min(h - 1, yb); y += 3)
            for (int x = 2; x < w - 2; x += 3) {
                int c = rgb(x, y);
                if (mn(c) < 230) continue;
                if (launchX > 0 && Math.hypot(x - launchX, y - launchY) < 36 * u) continue;
                int col = (int) Math.floor((x - x0) / pitchX), row = (int) Math.floor((y - y0) / pitchY);
                if (row >= 0 && row < rows && col >= 0 && col < COLS && hp[row][col] != 0
                        && x - cellX(col) < bw && y - cellY(row) < bh) continue;     // digits on a block
                n++;
            }
        return n >= 4;
    }

    // ---------- OCR (templates measured from the game's own digits) ----------
    static final int GW = 10, GH = 14;
    static final float[][] T = {
        {0.00f,0.00f,0.00f,0.62f,1.00f,1.00f,1.00f,0.12f,0.00f,0.00f,0.00f,0.00f,0.75f,1.00f,1.00f,1.00f,1.00f,1.00f,0.12f,0.00f,0.00f,0.25f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.88f,0.00f,0.00f,0.75f,1.00f,0.88f,0.25f,0.25f,0.62f,1.00f,1.00f,0.19f,0.38f,1.00f,1.00f,0.06f,0.00f,0.00f,0.00f,0.56f,1.00f,0.69f,0.50f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.25f,1.00f,0.88f,0.88f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.06f,1.00f,1.00f,1.00f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.00f,1.00f,1.00f,0.50f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.12f,1.00f,1.00f,0.50f,1.00f,0.81f,0.00f,0.00f,0.00f,0.00f,0.31f,1.00f,0.75f,0.12f,1.00f,1.00f,0.31f,0.00f,0.00f,0.00f,0.94f,1.00f,0.50f,0.00f,0.62f,1.00f,1.00f,0.50f,0.50f,0.88f,1.00f,1.00f,0.12f,0.00f,0.12f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.62f,0.00f,0.00f,0.00f,0.25f,0.75f,0.94f,1.00f,0.81f,0.50f,0.06f,0.00f},
        {0.04f,0.04f,0.17f,0.30f,0.43f,0.83f,0.83f,0.96f,1.00f,0.83f,0.83f,0.83f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.96f,1.00f,1.00f,1.00f,1.00f,0.70f,0.87f,1.00f,1.00f,1.00f,0.96f,0.09f,0.09f,0.09f,0.07f,0.00f,0.15f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.13f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.96f,0.00f,0.00f,0.00f,0.00f,0.00f,0.11f,0.96f,1.00f,1.00f,0.96f},
        {0.00f,0.00f,0.50f,1.00f,1.00f,1.00f,1.00f,1.00f,0.33f,0.00f,0.00f,0.50f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.83f,0.00f,0.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.50f,0.67f,1.00f,1.00f,0.83f,0.00f,0.00f,0.17f,1.00f,1.00f,0.67f,1.00f,1.00f,0.92f,0.00f,0.00f,0.00f,0.00f,0.50f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.83f,1.00f,0.67f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.33f,1.00f,1.00f,0.50f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,1.00f,1.00f,1.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.17f,1.00f,1.00f,1.00f,0.50f,0.00f,0.00f,0.00f,0.08f,0.58f,1.00f,1.00f,0.67f,0.25f,0.00f,0.00f,0.00f,0.33f,1.00f,1.00f,1.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.33f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.67f,0.67f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.92f},
        {0.00f,0.00f,0.12f,0.50f,1.00f,1.00f,1.00f,0.88f,0.38f,0.00f,0.00f,0.12f,0.88f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.25f,0.00f,0.50f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.75f,0.12f,0.94f,1.00f,0.94f,0.19f,0.00f,0.19f,0.81f,1.00f,0.81f,0.12f,0.50f,0.75f,0.06f,0.00f,0.00f,0.00f,0.25f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.62f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,1.00f,1.00f,1.00f,1.00f,0.81f,0.06f,0.00f,0.00f,0.00f,0.00f,1.00f,1.00f,1.00f,1.00f,0.88f,0.00f,0.00f,0.00f,0.00f,0.00f,0.50f,0.50f,0.50f,0.88f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.06f,1.00f,1.00f,0.88f,1.00f,1.00f,0.06f,0.00f,0.00f,0.00f,0.19f,1.00f,1.00f,0.00f,1.00f,1.00f,1.00f,0.50f,0.50f,0.50f,0.88f,1.00f,0.88f,0.00f,0.62f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.62f,0.00f,0.12f,0.50f,0.75f,1.00f,1.00f,1.00f,0.81f,0.56f,0.06f},
        {0.00f,0.00f,0.00f,0.00f,0.20f,0.80f,1.00f,1.00f,0.70f,0.00f,0.00f,0.00f,0.00f,0.00f,0.50f,1.00f,1.00f,1.00f,0.70f,0.00f,0.00f,0.00f,0.00f,0.20f,0.80f,1.00f,1.00f,1.00f,0.70f,0.00f,0.00f,0.00f,0.00f,0.30f,1.00f,1.00f,1.00f,1.00f,0.70f,0.00f,0.00f,0.00f,0.05f,1.00f,0.95f,0.20f,0.30f,1.00f,0.70f,0.00f,0.00f,0.00f,0.50f,1.00f,0.70f,0.00f,0.30f,1.00f,0.70f,0.00f,0.00f,0.20f,1.00f,0.80f,0.10f,0.00f,0.30f,1.00f,0.70f,0.00f,0.00f,0.90f,1.00f,0.10f,0.00f,0.00f,0.30f,1.00f,0.70f,0.00f,0.40f,1.00f,0.80f,0.00f,0.00f,0.00f,0.50f,1.00f,0.70f,0.00f,1.00f,1.00f,1.00f,0.95f,0.90f,0.90f,1.00f,1.00f,1.00f,0.80f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.90f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.80f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.50f,1.00f,0.70f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.30f,1.00f,0.65f,0.00f},
        {0.00f,0.60f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.40f,0.00f,0.60f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.40f,0.00f,0.60f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.30f,0.00f,0.80f,1.00f,0.30f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,1.00f,1.00f,0.20f,0.10f,0.30f,0.20f,0.00f,0.00f,0.00f,0.00f,1.00f,1.00f,0.70f,1.00f,1.00f,1.00f,1.00f,0.60f,0.00f,0.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.30f,0.20f,1.00f,1.00f,1.00f,0.40f,0.40f,0.80f,1.00f,1.00f,0.50f,0.00f,0.70f,0.60f,0.20f,0.00f,0.00f,0.00f,1.00f,1.00f,0.90f,0.20f,0.30f,0.20f,0.00f,0.00f,0.00f,0.00f,0.20f,1.00f,0.95f,1.00f,1.00f,1.00f,0.40f,0.00f,0.00f,0.00f,0.80f,1.00f,0.90f,0.40f,1.00f,1.00f,1.00f,0.60f,0.60f,0.70f,1.00f,1.00f,0.70f,0.00f,0.80f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.30f,0.00f,0.15f,0.50f,0.75f,0.95f,1.00f,0.90f,0.70f,0.35f,0.00f},
        {0.00f,0.00f,0.12f,0.75f,1.00f,1.00f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.75f,0.00f,0.00f,0.62f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.12f,0.00f,1.00f,1.00f,0.88f,0.19f,0.00f,0.00f,0.69f,1.00f,0.62f,0.50f,1.00f,0.88f,0.00f,0.00f,0.00f,0.00f,0.00f,0.12f,0.00f,1.00f,1.00f,0.50f,0.00f,0.25f,0.88f,1.00f,0.75f,0.00f,0.00f,1.00f,1.00f,0.56f,0.62f,1.00f,1.00f,1.00f,1.00f,1.00f,0.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.50f,1.00f,1.00f,1.00f,1.00f,0.38f,0.00f,0.00f,0.75f,1.00f,0.75f,0.75f,1.00f,0.94f,0.12f,0.00f,0.00f,0.00f,0.31f,1.00f,1.00f,0.00f,1.00f,1.00f,0.38f,0.00f,0.00f,0.00f,0.38f,1.00f,1.00f,0.00f,0.88f,1.00f,1.00f,0.38f,0.25f,0.25f,0.88f,1.00f,0.62f,0.00f,0.50f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.25f,0.00f,0.00f,0.44f,0.88f,1.00f,1.00f,1.00f,0.88f,0.44f,0.00f},
        {0.50f,0.88f,0.75f,0.75f,0.75f,0.75f,0.75f,0.75f,0.75f,0.75f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.00f,0.25f,0.25f,0.25f,0.25f,0.25f,0.38f,1.00f,1.00f,0.88f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.19f,1.00f,1.00f,0.50f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.75f,1.00f,1.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.12f,1.00f,1.00f,0.88f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.62f,1.00f,1.00f,0.50f,0.00f,0.00f,0.00f,0.00f,0.00f,0.12f,1.00f,1.00f,1.00f,0.12f,0.00f,0.00f,0.00f,0.00f,0.00f,0.62f,1.00f,1.00f,0.50f,0.00f,0.00f,0.00f,0.00f,0.00f,0.12f,1.00f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.38f,1.00f,1.00f,0.38f,0.00f,0.00f,0.00f,0.00f,0.00f,0.00f,0.75f,1.00f,1.00f,0.12f,0.00f,0.00f,0.00f,0.00f,0.00f,0.38f,1.00f,1.00f,0.31f,0.00f,0.00f,0.00f,0.00f},
        {0.00f,0.00f,0.25f,0.75f,1.00f,1.00f,1.00f,0.50f,0.00f,0.00f,0.00f,0.38f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.88f,0.00f,0.00f,0.88f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.12f,0.38f,1.00f,1.00f,0.38f,0.06f,0.00f,0.25f,0.94f,1.00f,0.50f,0.38f,1.00f,1.00f,0.00f,0.00f,0.00f,0.00f,0.56f,1.00f,0.56f,0.00f,0.88f,1.00f,0.50f,0.00f,0.00f,0.12f,1.00f,1.00f,0.12f,0.00f,0.12f,0.94f,1.00f,1.00f,1.00f,1.00f,1.00f,0.50f,0.00f,0.00f,0.25f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.62f,0.00f,0.00f,0.88f,1.00f,0.75f,0.50f,0.50f,0.62f,1.00f,1.00f,0.38f,0.88f,1.00f,0.81f,0.06f,0.00f,0.00f,0.00f,0.50f,1.00f,0.81f,1.00f,1.00f,0.75f,0.00f,0.00f,0.00f,0.00f,0.38f,1.00f,1.00f,0.75f,1.00f,1.00f,0.75f,0.50f,0.50f,0.50f,1.00f,1.00f,0.75f,0.25f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.38f,0.00f,0.25f,0.62f,0.88f,1.00f,1.00f,1.00f,0.81f,0.44f,0.00f},
        {0.00f,0.00f,0.22f,0.72f,1.00f,1.00f,0.72f,0.33f,0.00f,0.00f,0.00f,0.33f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.39f,0.00f,0.00f,0.83f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.94f,0.00f,0.33f,1.00f,0.97f,0.28f,0.06f,0.00f,0.28f,0.92f,1.00f,0.47f,0.89f,1.00f,0.78f,0.00f,0.00f,0.00f,0.00f,0.33f,1.00f,0.75f,0.78f,1.00f,0.83f,0.00f,0.00f,0.00f,0.00f,0.44f,1.00f,0.94f,0.33f,1.00f,1.00f,0.86f,0.39f,0.44f,0.81f,1.00f,1.00f,0.97f,0.00f,0.61f,1.00f,1.00f,1.00f,1.00f,1.00f,0.83f,0.94f,0.94f,0.00f,0.17f,1.00f,1.00f,1.00f,1.00f,0.50f,0.00f,0.94f,0.94f,0.00f,0.00f,0.08f,0.22f,0.22f,0.11f,0.00f,0.06f,1.00f,0.94f,0.11f,0.61f,0.47f,0.00f,0.00f,0.00f,0.00f,0.53f,1.00f,0.58f,0.00f,0.94f,1.00f,0.78f,0.17f,0.11f,0.50f,1.00f,1.00f,0.33f,0.00f,0.50f,1.00f,1.00f,1.00f,1.00f,1.00f,1.00f,0.83f,0.00f,0.00f,0.00f,0.53f,0.72f,1.00f,1.00f,0.86f,0.61f,0.14f,0.00f},
    };
    static final float[] ASP = {1.058f, 0.547f, 0.961f, 0.944f, 1.087f, 0.941f, 0.986f, 0.941f, 1.029f, 0.963f};

    /** Reads the number in a box: white digits on a block (light=true) or dark digits on the white launcher. */
    int number(int bx, int by, int bwi, int bhi, boolean light) {
        int ins = Math.round(4 * u);
        int xa = Math.max(0, bx + ins), xb = Math.min(w - 1, bx + bwi - ins), ya = Math.max(0, by + ins), yb = Math.min(h - 1, by + bhi - ins);
        int W = xb - xa, H = yb - ya;
        if (W <= 4 || H <= 4) return -1;
        boolean[] m = new boolean[W * H];
        boolean[] col = new boolean[W];
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int c = rgb(xa + x, ya + y);
                boolean on = light ? mn(c) > 185 : (mx(c) < 120 && B(c) > R(c) + 10);
                m[y * W + x] = on; if (on) col[x] = true;
            }
        int val = 0, digits = 0;
        int i = 0;
        while (i < W) {
            if (!col[i]) { i++; continue; }
            int j = i;
            while (j < W && col[j]) j++;
            int top = H, bot = -1, cnt = 0;
            for (int y = 0; y < H; y++) for (int x = i; x < j; x++) if (m[y * W + x]) { cnt++; if (y < top) top = y; if (y > bot) bot = y; }
            if (bot - top + 1 >= 8 * u && cnt >= 12) {
                int d = classify(m, W, i, j, top, bot + 1);
                if (d < 0) return -1;
                val = val * 10 + d; digits++;
            }
            i = j;
        }
        return digits == 0 ? -1 : val;
    }

    private int classify(boolean[] m, int W, int x0_, int x1, int y0_, int y1) {
        float gw = x1 - x0_, gh = y1 - y0_;
        float[] f = new float[GW * GH];
        for (int r = 0; r < GH; r++)
            for (int c = 0; c < GW; c++) {
                int ya = y0_ + (int) (r * gh / GH), yb = Math.max(ya + 1, y0_ + (int) ((r + 1) * gh / GH));
                int xa = x0_ + (int) (c * gw / GW), xb = Math.max(xa + 1, x0_ + (int) ((c + 1) * gw / GW));
                int on = 0, n = 0;
                for (int y = ya; y < yb; y++) for (int x = xa; x < xb; x++) { n++; if (m[y * W + x]) on++; }
                f[r * GW + c] = (float) on / n;
            }
        float asp = gw / gh;
        int best = -1; float be = Float.MAX_VALUE;
        for (int d = 0; d < 10; d++) {
            float e = 20 * (asp - ASP[d]) * (asp - ASP[d]);
            for (int k = 0; k < f.length; k++) { float q = f[k] - T[d][k]; e += q * q; }
            if (e < be) { be = e; best = d; }
        }
        return be < 30f ? best : -1;
    }

    // ---------- aim line (the dotted preview while dragging) ----------
    float aimSeen = Float.NaN;          // degrees above horizontal (0 = right, 180 = left)

    /** Reads the dotted aim line: small light dots between the launcher and the danger line. */
    boolean readAim() {
        aimSeen = Float.NaN;
        if (launchX < 0) return false;
        int ya = (int) Math.max(dangerY + 4 * u, launchY - 260 * u), yb = (int) (launchY - 34 * u);
        double sx = 0, sy = 0; int n = 0;
        for (int y = ya; y < yb; y++)
            for (int x = 0; x < w; x++) {
                int c = rgb(x, y);
                if (mn(c) > 150 && B(c) > 200) { sx += x - launchX; sy += launchY - y; n++; }
            }
        if (n < 15) return false;
        aimSeen = (float) Math.toDegrees(Math.atan2(sy / n, sx / n));
        return true;
    }

    // ---------- simulation ----------
    private final int[][] sim = new int[8][COLS];
    float lastScore, firstBack = -1; int lastKills, lastDanger, lastExtra;

    /** Shoots `balls` balls at angle deg from the launcher on a copy of the board; returns a score. */
    float shoot(float deg) {
        for (int r = 0; r < 8; r++) System.arraycopy(hp[r], 0, sim[r], 0, COLS);
        double a = Math.toRadians(deg);
        float dx = (float) Math.cos(a), dy = (float) -Math.sin(a);
        float step = 3f * u, gap = 80f * u;
        int emitEvery = Math.max(1, Math.round(gap / step));
        int n = balls;
        float[] bx = new float[n], by = new float[n], vx = new float[n], vy = new float[n];
        boolean[] live = new boolean[n], done = new boolean[n];
        int kills = 0, extra = 0; float dmg = 0;
        int dangerRow = rows - 1;
        int launched = 0, alive = 0; firstBack = -1;
        float minX = ballR, maxX = w - ballR, minY = topY + ballR;
        for (int tick = 0; tick < 6000 && (launched < n || alive > 0); tick++) {
            if (launched < n && tick % emitEvery == 0) {
                bx[launched] = launchX; by[launched] = launchY - ballR; vx[launched] = dx * step; vy[launched] = dy * step;
                live[launched] = true; launched++; alive++;
            }
            for (int i = 0; i < launched; i++) {
                if (!live[i]) continue;
                float nx = bx[i] + vx[i], ny = by[i] + vy[i];
                if (nx < minX) { nx = 2 * minX - nx; vx[i] = -vx[i]; }
                if (nx > maxX) { nx = 2 * maxX - nx; vx[i] = -vx[i]; }
                if (ny < minY) { ny = 2 * minY - ny; vy[i] = -vy[i]; }
                // blocks: the cell the ball centre enters (blocks grown by the ball radius)
                int c = (int) Math.floor((nx - x0 + pitchX * 0.5f - bw * 0.5f) / pitchX);
                int r = (int) Math.floor((ny - y0 + pitchY * 0.5f - bh * 0.5f) / pitchY);
                for (int rr = r - 1; rr <= r + 1; rr++) {
                    if (rr < 0 || rr >= rows) continue;
                    for (int cc = c - 1; cc <= c + 1; cc++) {
                        if (cc < 0 || cc >= COLS || sim[rr][cc] == 0) continue;
                        float L = cellX(cc) - ballR, Rr = cellX(cc) + bw + ballR, Tt = cellY(rr) - ballR, Bb = cellY(rr) + bh + ballR;
                        if (nx < L || nx > Rr || ny < Tt || ny > Bb) continue;
                        if (sim[rr][cc] < 0) { sim[rr][cc] = 0; extra++; continue; }      // +1 ball: picked up, no bounce
                        boolean wasInX = bx[i] >= L && bx[i] <= Rr, wasInY = by[i] >= Tt && by[i] <= Bb;
                        if (!wasInY) { vy[i] = -vy[i]; ny = by[i]; }
                        else if (!wasInX) { vx[i] = -vx[i]; nx = bx[i]; }
                        else { vx[i] = -vx[i]; vy[i] = -vy[i]; nx = bx[i]; ny = by[i]; }
                        sim[rr][cc]--; dmg += 1 + rr * 0.15f;
                        if (sim[rr][cc] == 0) kills++;
                        rr = 99; break;
                    }
                }
                bx[i] = nx; by[i] = ny;
                if (vy[i] > 0 && by[i] >= launchY - ballR) { live[i] = false; done[i] = true; alive--; if (firstBack < 0) firstBack = bx[i]; }
            }
        }
        int danger = 0; float left = 0;
        for (int c = 0; c < COLS; c++) if (sim[dangerRow][c] > 0) { danger++; left += sim[dangerRow][c]; }
        // what's left counts more the closer it is to the danger line (row 4 is next turn's last row)
        for (int r = 0; r < dangerRow; r++) for (int c = 0; c < COLS; c++) if (sim[r][c] > 0) left += sim[r][c] * RW[Math.min(RW.length - 1, r + (RW.length - dangerRow))];
        lastKills = kills; lastDanger = danger; lastExtra = extra;
        float s = kills * KW + dmg + extra * XW - danger * 1000 - left;
        lastScore = s;
        return s;
    }

    static float KW = 30f, XW = 60f;      // tuned over simulated games
    static float[] RW = {0.05f, 0.1f, 0.3f, 1f, 4f};
    float bestDeg = 90; float bestScore;

    static final float MIN_DEG = 12f, MAX_DEG = 168f;      // very flat shots: the game may not allow them

    /**
     * Tries aim angles every degree, then for the best few checks the angles 0.5 deg either side too and keeps the one
     * whose WORST neighbour is best, so a small aim or model error can't turn a good shot into a bad one.
     */
    /** 1 = the game aims at the finger from the launcher: then the finger has to fit on the screen along the shot. */
    int aimModel = 0;
    final float[] banned = new float[16]; int nBanned = 0;     // angles that didn't work on this board

    /** Can the finger get to where this angle needs it (on screen, far enough from the launcher)? */
    boolean feasible(float deg) {
        if (aimModel != 1) return true;
        double a = Math.toRadians(deg);
        float c = (float) Math.cos(a), sn = (float) Math.sin(a), m = 8 * u, R = 1e9f;
        if (c < -1e-3f) R = Math.min(R, (launchX - m) / -c);
        if (c > 1e-3f) R = Math.min(R, (w - m - launchX) / c);
        if (sn > 1e-3f) R = Math.min(R, (launchY - topY) / sn);
        return R >= 110 * u;
    }

    /** Half-width (deg) of the aim error the plan has to survive; the real shot is never exactly the planned one. */
    static float WIN = 3.0f;
    static int MODE = 1;     // 0 = old sharp plan, 1 = robust plan

    float plan() {
        if (MODE == 0) return planSharp();
        // score every half degree, then judge each angle by the shots around it: a shot that only works if it is
        // exact (threading a gap after three wall bounces) is worth little, a shot that works across the window is
        // what actually happens on the phone
        int nA = (int) ((MAX_DEG - MIN_DEG) * 2) + 1;
        float[] sc = new float[nA]; boolean[] ok = new boolean[nA];
        for (int i = 0; i < nA; i++) { float d = MIN_DEG + i * 0.5f; ok[i] = feasible(d); sc[i] = ok[i] ? shoot(d) : 0; }
        int hw = Math.max(1, Math.round(WIN * 2));
        float best = -Float.MAX_VALUE; float bd = 90;
        for (int i = 0; i < nA; i++) {
            if (!ok[i]) continue;
            float sum = 0, wsum = 0, worst = Float.MAX_VALUE;
            for (int k = -hw; k <= hw; k++) {
                int j = Math.max(0, Math.min(nA - 1, i + k));
                float v = ok[j] ? sc[j] : sc[i] - 500;
                float wt = 1f - Math.abs(k) / (float) (hw + 1);
                sum += v * wt; wsum += wt; worst = Math.min(worst, v);
            }
            float r = 0.75f * sum / wsum + 0.25f * worst;
            if (r > best) { best = r; bd = MIN_DEG + i * 0.5f; }
        }
        if (best == -Float.MAX_VALUE) { bestDeg = 90; bestScore = shoot(90); return 90; }
        bestDeg = bd; bestScore = shoot(bd);
        return bd;
    }

    float planSharp() {
        int nA = (int) (MAX_DEG - MIN_DEG) + 1;
        float[] sc = new float[nA];
        for (int i = 0; i < nA; i++) sc[i] = feasible(MIN_DEG + i) ? shoot(MIN_DEG + i) : -Float.MAX_VALUE;
        Integer[] idx = new Integer[nA];
        for (int i = 0; i < nA; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (x, y) -> Float.compare(sc[y], sc[x]));
        float bd = 90, best = -Float.MAX_VALUE;
        if (sc[idx[0]] == -Float.MAX_VALUE) { bestDeg = 90; bestScore = shoot(90); return 90; }
        for (int k = 0; k < Math.min(10, nA); k++) {
            float base = MIN_DEG + idx[k];
            for (float d = base - 0.6f; d <= base + 0.61f; d += 0.3f) {
                if (d < MIN_DEG || d > MAX_DEG || !feasible(d)) continue;
                float r = Math.min(shoot(d), Math.min(shoot(d - 0.5f), shoot(d + 0.5f)));
                if (r > best) { best = r; bd = d; }
            }
        }
        bestDeg = bd; bestScore = shoot(bd);
        return bd;
    }

    String boardString() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < COLS; c++) sb.append(String.format(Locale.US, "%4s", hp[r][c] == 0 ? "." : hp[r][c] < 0 ? "+" : Integer.toString(hp[r][c])));
            sb.append('\n');
        }
        return sb.toString();
    }
}
