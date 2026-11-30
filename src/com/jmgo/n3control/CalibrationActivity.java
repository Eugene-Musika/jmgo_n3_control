package com.jmgo.n3control;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Full-screen blank shade & color test-sheet Activity displayed on the projector during
 * self-reflection calibration so dark UI chrome does not underestimate screen bounce.
 */
public final class CalibrationActivity extends Activity {
    private FrameLayout root;
    private TextView caption;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean active = false;

    public static void launch(Context ctx) {
        try {
            Intent i = new Intent(ctx, CalibrationActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            ctx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    private final Runnable uiPoller = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            ControlEngine eng = ControlEngine.get(CalibrationActivity.this);
            if (!eng.isCalibrating()) {
                finish();
                overridePendingTransition(0, 0);
                return;
            }
            int bg = eng.getCalibrationColorInt();
            root.setBackgroundColor(bg);

            // Contrast-aware subtle corner label (<0.2% screen area)
            int r = Color.red(bg), g = Color.green(bg), b = Color.blue(bg);
            int lum = (r * 299 + g * 587 + b * 114) / 1000;
            caption.setTextColor(lum > 140 ? Color.argb(120, 15, 23, 42) : Color.argb(120, 226, 232, 240));
            caption.setText(getString(R.string.calibration_caption, stageLabel(eng.getCalibrationStage())));

            handler.postDelayed(this, 200L);
        }
    };

    private String stageLabel(int stage) {
        switch (stage) {
            case 1: return getString(R.string.calibration_stage_1);
            case 2: return getString(R.string.calibration_stage_2);
            case 3: return getString(R.string.calibration_stage_3);
            case 4: return getString(R.string.calibration_stage_4);
            case 5: return getString(R.string.calibration_stage_5);
            default: return getString(R.string.calibration_in_progress);
        }
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemBars();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(16, 16, 16));

        caption = new TextView(this);
        caption.setTextSize(12f);
        caption.setPadding(24, 16, 24, 16);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        root.addView(caption, lp);
        setContentView(root);
    }

    private void hideSystemBars() {
        try {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        active = true;
        handler.post(uiPoller);
    }

    @Override
    protected void onPause() {
        active = false;
        handler.removeCallbacks(uiPoller);
        super.onPause();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                ControlEngine.get(this).cancelCalibration();
                finish();
                overridePendingTransition(0, 0);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}
