package com.zohxair.autotapper;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 1;
    private Class<?> mode = TapperService.class;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int p = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(p, p, p, p);

        TextView t = new TextView(this);
        t.setTextSize(16);
        t.setText("Auto Tapper\n\n"
                + "1. Tap a Start button and allow each permission it asks for "
                + "(display over other apps, accessibility, screen capture). For screen capture choose Entire screen.\n"
                + "2. Open your game. Tap + to add tap spots (up to 20) and drag each one where you want it. "
                + "- removes the last one.\n"
                + "3. Tap SET to save the colour under every spot right now.\n"
                + "4. Tap ARM. Whenever a spot's colour changes, that spot is tapped once. "
                + "It taps again only after the colour goes back to the saved colour and changes again.\n"
                + "5. STOP pauses, X closes.\n");
        root.addView(t);

        Button start = new Button(this);
        start.setText("Start Auto Tapper");
        start.setOnClickListener(v -> { mode = TapperService.class; begin(); });
        root.addView(start);

        TextView t2 = new TextView(this);
        t2.setTextSize(16);
        t2.setText("\nZigZag Bot\n\n"
                + "Open the ZigZag game, tap START on the panel, then start the round. "
                + "It watches the ball and taps just before the path ends in front of it. "
                + "The panel shows how much path is left ahead of the ball. "
                + "If it turns too late and falls off the corner, tap EARLIER. "
                + "If it turns too soon and falls off the side, tap LATER. "
                + "Keep the panel near the top of the screen.\n");
        root.addView(t2);

        Button bot = new Button(this);
        bot.setText("Start ZigZag Bot");
        bot.setOnClickListener(v -> { mode = ZigService.class; begin(); });
        root.addView(bot);
        setContentView(root);
    }

    private void begin() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow 'Display over other apps', then come back and tap Start again", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        if (TapAccessibility.instance == null) {
            Toast.makeText(this, "Turn on Auto Tapper under Installed apps, then come back and tap Start again", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen capture is needed to see colours", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, mode);
        i.putExtra("code", result);
        i.putExtra("data", data);
        startForegroundService(i);
        finish();
    }
}
