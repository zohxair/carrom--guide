package com.zohxair.carromguide;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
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
        t.setText("Carrom Guide\n\n"
                + "1. Tap Start and allow 'Display over other apps'.\n"
                + "2. Open Carrom. A small panel appears.\n"
                + "3. EDIT mode: drag the corner circles onto the board corners, "
                + "drag the white circle onto your striker, drag anywhere else to aim.\n"
                + "4. Tap LOCK so your taps go to the game.\n"
                + "5. Tap X to close.\n");
        root.addView(t);

        Button start = new Button(this);
        start.setText("Start");
        start.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else {
                startService(new Intent(this, OverlayService.class));
                finish();
            }
        });
        root.addView(start);
        setContentView(root);
    }
}
