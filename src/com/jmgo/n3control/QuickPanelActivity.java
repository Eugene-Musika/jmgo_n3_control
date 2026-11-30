package com.jmgo.n3control;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Narrow translucent right-docked native TV Quick Settings sidebar styled after
 * JMGO's native PictureActivity ("Изображение") and Google TV's Quick Settings panel.
 */
public final class QuickPanelActivity extends Activity {
    // JMGO / Google TV neutral charcoal glass & solid-light focus inversion palette
    private static final int COLOR_PANEL_BG = Color.argb(236, 35, 37, 42);        // #EC23252A
    private static final int COLOR_PANEL_EDGE = Color.argb(34, 255, 255, 255);    // subtle hairline
    private static final int COLOR_ROW_BG = Color.argb(198, 52, 54, 60);          // #C634363C
    private static final int COLOR_ROW_FOCUSED_BG = Color.rgb(241, 243, 246);     // #F1F3F6 solid light pill

    private static final int COLOR_TEXT_LIGHT = Color.rgb(232, 234, 237);         // #E8EAED
    private static final int COLOR_TEXT_MUTED = Color.rgb(154, 160, 166);         // #9AA0A6
    private static final int COLOR_TEXT_DARK = Color.rgb(31, 31, 31);             // #1F1F1F (focused)
    private static final int COLOR_TEXT_DARK_MUTED = Color.rgb(74, 77, 82);       // #4A4D52 (focused)

    private static final int COLOR_JMGO_BLUE = Color.rgb(88, 151, 251);           // #5897FB (unfocused value/slider)
    private static final int COLOR_JMGO_BLUE_FOCUSED = Color.rgb(37, 99, 235);    // #2563EB (focused value/slider)
    private static final int COLOR_OK_DARK = Color.rgb(52, 211, 153);             // #34D399
    private static final int COLOR_OK_LIGHT = Color.rgb(4, 120, 87);              // #047857
    private static final int COLOR_WARN_DARK = Color.rgb(251, 191, 36);           // #FBBF24
    private static final int COLOR_WARN_LIGHT = Color.rgb(180, 83, 9);            // #B45309

    private static final Typeface TF_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ControlEngine engine;

    private boolean panelVisible = false;
    private long createdAtMs = 0L;
    private long pinFeedbackUntilMs = 0L;

    // Header views
    private TextView clockView;
    private TextView telemetryView;

    // Row containers & subviews
    private LinearLayout autoRow;
    private TextView autoLabelView;
    private SwitchPillView autoSwitchView;

    private LinearLayout brtRow;
    private TextView brtTitleView;
    private TextView brtValueView;
    private LaserSliderView brtSliderView;

    private LinearLayout pinRow;
    private TextView pinTitleView;
    private TextView pinSubView;

    private LinearLayout pmRow;
    private TextView pmTitleView;
    private TextView pmRangeView;
    private TextView pmPrevView;
    private TextView pmValueView;
    private TextView pmNextView;

    private LinearLayout llRow;
    private TextView llTitleView;
    private TextView llHintView;
    private TextView llPrevView;
    private TextView llValueView;
    private TextView llNextView;

    private LinearLayout fullAppRow;
    private TextView fullAppTextView;
    private TextView fullAppChevronView;

    // Cached UI state
    private int displayedBrightness = 6;
    private String currentPresetSlug = "standard";
    private boolean currentAutoEnabled = true;
    private int currentLowLatency = 0;
    private boolean previewActive = false;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!panelVisible) return;
            refreshUiFromEngine();
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        createdAtMs = SystemClock.elapsedRealtime();

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            lp.dimAmount = 0.20f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }

        ControlService.ensureStarted(this);
        engine = ControlEngine.get(this);

        setContentView(buildLayout());
        refreshUiFromEngine();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (panelVisible && (SystemClock.elapsedRealtime() - createdAtMs) > 250L) {
            finishQuietly();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        panelVisible = true;
        handler.removeCallbacks(refreshRunnable);
        handler.post(refreshRunnable);
    }

    @Override
    protected void onStop() {
        panelVisible = false;
        handler.removeCallbacks(refreshRunnable);
        if (engine != null) {
            engine.clearQuickBrightnessPreview();
        }
        super.onStop();
    }

    private void finishQuietly() {
        finish();
        overridePendingTransition(0, 0);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private float dpF(float v) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private View buildLayout() {
        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(Color.TRANSPARENT);
        backdrop.setFocusable(false);
        backdrop.setOnClickListener(v -> finishQuietly());

        ScrollView scroller = new ScrollView(this);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setFillViewport(false);
        scroller.setFocusable(false);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setShape(GradientDrawable.RECTANGLE);
        cardBg.setCornerRadius(dpF(18));
        cardBg.setColor(COLOR_PANEL_BG);
        cardBg.setStroke(1, COLOR_PANEL_EDGE);
        scroller.setBackground(cardBg);

        // Narrow 280dp panel matching JMGO PictureActivity & Google TV Quick Settings geometry
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                dp(280), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        cardLp.setMargins(dp(16), dp(22), dp(24), dp(22));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(14), dp(12), dp(14));
        card.setClickable(true);

        // 1. Header (Title + Live Clock on right + Lux & Source subtitle)
        LinearLayout headerTop = new LinearLayout(this);
        headerTop.setOrientation(LinearLayout.HORIZONTAL);
        headerTop.setGravity(Gravity.CENTER_VERTICAL);
        headerTop.setPadding(dp(4), 0, dp(4), 0);

        TextView titleView = new TextView(this);
        titleView.setText(R.string.app_name);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        titleView.setTypeface(TF_MEDIUM);
        titleView.setTextColor(COLOR_TEXT_LIGHT);
        headerTop.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clockView = new TextView(this);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        clockView.setTypeface(TF_MEDIUM);
        clockView.setTextColor(COLOR_TEXT_LIGHT);
        headerTop.addView(clockView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(headerTop);

        telemetryView = new TextView(this);
        telemetryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        telemetryView.setTextColor(COLOR_TEXT_MUTED);
        telemetryView.setPadding(dp(4), dp(2), dp(4), dp(10));
        card.addView(telemetryView);

        // 2. Laser Brightness Slider Row (JMGO «Подсветка 10» style — placed at top like JMGO!)
        brtRow = makeFocusableRow(dp(13), dp(10));
        brtRow.setOrientation(LinearLayout.VERTICAL);

        LinearLayout brtTop = new LinearLayout(this);
        brtTop.setOrientation(LinearLayout.HORIZONTAL);
        brtTop.setGravity(Gravity.CENTER_VERTICAL);

        brtTitleView = new TextView(this);
        brtTitleView.setText(R.string.laser_brightness);
        brtTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        brtTitleView.setTypeface(TF_MEDIUM);
        brtTop.addView(brtTitleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        brtValueView = new TextView(this);
        brtValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        brtValueView.setTypeface(TF_MEDIUM);
        brtTop.addView(brtValueView);
        brtRow.addView(brtTop);

        brtSliderView = new LaserSliderView(this);
        LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(15));
        sliderLp.topMargin = dp(6);
        brtRow.addView(brtSliderView, sliderLp);

        brtRow.setOnKeyListener((v, keyCode, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    stepBrightness(-1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    stepBrightness(1);
                    return true;
                }
            }
            return false;
        });
        brtRow.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_UP && v.getWidth() > 0) {
                v.requestFocus();
                float ratio = Math.max(0f, Math.min(1f, ev.getX() / v.getWidth()));
                int target = Math.max(1, Math.min(10, Math.round(ratio * 9f) + 1));
                displayedBrightness = engine.setQuickBrightnessLevel(target);
                refreshUiFromEngine();
                return true;
            }
            return false;
        });
        brtRow.setOnClickListener(v -> stepBrightness(1));
        card.addView(brtRow, rowMargin(0));

        // 3. Auto-Brightness Switch Row (JMGO «Автоматическая яркость» switch style)
        autoRow = makeFocusableRow(dp(13), dp(11));
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);

        autoLabelView = new TextView(this);
        autoLabelView.setText(R.string.auto_brightness);
        autoLabelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        autoLabelView.setTypeface(TF_MEDIUM);
        autoRow.addView(autoLabelView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        autoSwitchView = new SwitchPillView(this);
        autoRow.addView(autoSwitchView, new LinearLayout.LayoutParams(dp(34), dp(18)));
        autoRow.setOnClickListener(v -> toggleAutoBrightness());
        autoRow.setOnKeyListener((v, keyCode, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                toggleAutoBrightness();
                return true;
            }
            return false;
        });
        card.addView(autoRow, rowMargin(dp(7)));

        // 4. Pin Current Brightness to Room-Light Curve Row
        pinRow = makeFocusableRow(dp(13), dp(9));
        pinRow.setOrientation(LinearLayout.VERTICAL);

        pinTitleView = new TextView(this);
        pinTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        pinTitleView.setTypeface(TF_MEDIUM);
        pinRow.addView(pinTitleView);

        pinSubView = new TextView(this);
        pinSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.topMargin = dp(2);
        pinRow.addView(pinSubView, psLp);
        pinRow.setOnClickListener(v -> pinCurrentBrightness());
        card.addView(pinRow, rowMargin(dp(7)));

        // 5. Picture Mode Carousel Row (JMGO «Режим изображения < Кино >» style)
        pmRow = makeFocusableRow(dp(13), dp(9));
        pmRow.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pmTop = new LinearLayout(this);
        pmTop.setOrientation(LinearLayout.HORIZONTAL);
        pmTop.setGravity(Gravity.CENTER_VERTICAL);

        pmTitleView = new TextView(this);
        pmTitleView.setText(R.string.picture_mode);
        pmTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        pmTitleView.setTypeface(TF_MEDIUM);
        pmTop.addView(pmTitleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pmRangeView = new TextView(this);
        pmRangeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        pmTop.addView(pmRangeView);
        pmRow.addView(pmTop);

        LinearLayout pmCarousel = new LinearLayout(this);
        pmCarousel.setOrientation(LinearLayout.HORIZONTAL);
        pmCarousel.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pmcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pmcLp.topMargin = dp(5);

        pmPrevView = makeChevron("‹");
        pmPrevView.setOnClickListener(v -> {
            pmRow.requestFocus();
            cyclePicturePreset(-1);
        });
        pmCarousel.addView(pmPrevView);

        pmValueView = new TextView(this);
        pmValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pmValueView.setTypeface(TF_MEDIUM);
        pmValueView.setGravity(Gravity.CENTER);
        pmCarousel.addView(pmValueView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pmNextView = makeChevron("›");
        pmNextView.setOnClickListener(v -> {
            pmRow.requestFocus();
            cyclePicturePreset(1);
        });
        pmCarousel.addView(pmNextView);

        pmRow.addView(pmCarousel, pmcLp);
        pmRow.setOnKeyListener((v, keyCode, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    cyclePicturePreset(-1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    cyclePicturePreset(1);
                    return true;
                }
            }
            return false;
        });
        pmRow.setOnClickListener(v -> cyclePicturePreset(1));
        card.addView(pmRow, rowMargin(dp(7)));

        // 6. Low Latency 3-Mode Carousel Row (Выкл. / Низкая / Ультранизкая)
        llRow = makeFocusableRow(dp(13), dp(9));
        llRow.setOrientation(LinearLayout.VERTICAL);

        LinearLayout llTop = new LinearLayout(this);
        llTop.setOrientation(LinearLayout.HORIZONTAL);
        llTop.setGravity(Gravity.CENTER_VERTICAL);

        llTitleView = new TextView(this);
        llTitleView.setText(R.string.low_latency);
        llTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        llTitleView.setTypeface(TF_MEDIUM);
        llTop.addView(llTitleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        llHintView = new TextView(this);
        llHintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        llHintView.setGravity(Gravity.END);
        llTop.addView(llHintView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        llRow.addView(llTop);

        LinearLayout llCarousel = new LinearLayout(this);
        llCarousel.setOrientation(LinearLayout.HORIZONTAL);
        llCarousel.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams llcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llcLp.topMargin = dp(5);

        llPrevView = makeChevron("‹");
        llPrevView.setOnClickListener(v -> {
            llRow.requestFocus();
            cycleLowLatency(-1);
        });
        llCarousel.addView(llPrevView);

        llValueView = new TextView(this);
        llValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        llValueView.setTypeface(TF_MEDIUM);
        llValueView.setGravity(Gravity.CENTER);
        llCarousel.addView(llValueView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        llNextView = makeChevron("›");
        llNextView.setOnClickListener(v -> {
            llRow.requestFocus();
            cycleLowLatency(1);
        });
        llCarousel.addView(llNextView);

        llRow.addView(llCarousel, llcLp);
        llRow.setOnKeyListener((v, keyCode, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    cycleLowLatency(-1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    cycleLowLatency(1);
                    return true;
                }
            }
            return false;
        });
        llRow.setOnClickListener(v -> cycleLowLatency(1));
        card.addView(llRow, rowMargin(dp(7)));

        // 7. Footer Row: Open Full Dashboard (JMGO «Расширенные настройки» action style)
        fullAppRow = makeFocusableRow(dp(13), dp(11));
        fullAppRow.setOrientation(LinearLayout.HORIZONTAL);
        fullAppRow.setGravity(Gravity.CENTER_VERTICAL);

        fullAppTextView = new TextView(this);
        fullAppTextView.setText(R.string.open_dashboard);
        fullAppTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        fullAppTextView.setTypeface(TF_MEDIUM);
        fullAppRow.addView(fullAppTextView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        fullAppChevronView = makeChevron("›");
        fullAppChevronView.setClickable(false);
        fullAppRow.addView(fullAppChevronView);
        fullAppRow.setOnClickListener(v -> openFullDashboard());
        card.addView(fullAppRow, rowMargin(dp(7)));

        for (TextView label : new TextView[] {
                telemetryView, brtTitleView, autoLabelView, pinTitleView, pinSubView, pmTitleView,
                pmValueView, llTitleView, llHintView, llValueView, fullAppTextView
        }) {
            label.setMaxLines(2);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        scroller.addView(card);
        backdrop.addView(scroller, cardLp);

        brtRow.post(() -> {
            brtRow.requestFocus();
            applyFocusColors();
        });
        return backdrop;
    }

    private LinearLayout.LayoutParams rowMargin(int topPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topPx;
        return lp;
    }

    private LinearLayout makeFocusableRow(int padH, int padV) {
        LinearLayout row = new LinearLayout(this);
        row.setFocusable(true);
        row.setFocusableInTouchMode(false);
        row.setClickable(true);
        row.setPadding(padH, padV, padH, padV);
        setRowPillBackground(row, false);
        row.setOnFocusChangeListener((v, hasFocus) -> {
            setRowPillBackground(row, hasFocus);
            applyFocusColors();
        });
        return row;
    }

    private void setRowPillBackground(View v, boolean focused) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dpF(13));
        gd.setColor(focused ? COLOR_ROW_FOCUSED_BG : COLOR_ROW_BG);
        v.setBackground(gd);
    }

    private TextView makeChevron(String symbol) {
        TextView tv = new TextView(this);
        tv.setText(symbol);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setGravity(Gravity.CENTER);
        tv.setFocusable(false);
        tv.setPadding(dp(4), 0, dp(4), 0);
        return tv;
    }

    private void applyFocusColors() {
        if (brtRow == null) return;

        // 1. Brightness slider row
        boolean fBrt = brtRow.hasFocus();
        brtTitleView.setTextColor(fBrt ? COLOR_TEXT_DARK : COLOR_TEXT_LIGHT);
        if (previewActive) {
            brtValueView.setTextColor(fBrt ? COLOR_WARN_LIGHT : COLOR_WARN_DARK);
        } else {
            brtValueView.setTextColor(fBrt ? COLOR_TEXT_DARK : COLOR_TEXT_LIGHT);
        }
        brtSliderView.setState(displayedBrightness, fBrt, previewActive);

        // 2. Auto-brightness switch row
        boolean fAuto = autoRow.hasFocus();
        autoLabelView.setTextColor(fAuto ? COLOR_TEXT_DARK : COLOR_TEXT_LIGHT);
        autoSwitchView.setState(currentAutoEnabled, fAuto);

        // 3. Pin to curve row
        boolean fPin = pinRow.hasFocus();
        boolean showSavedToast = SystemClock.elapsedRealtime() < pinFeedbackUntilMs;
        if (showSavedToast) {
            pinTitleView.setTextColor(fPin ? COLOR_OK_LIGHT : COLOR_OK_DARK);
            pinSubView.setTextColor(fPin ? COLOR_OK_LIGHT : COLOR_OK_DARK);
        } else {
            pinTitleView.setTextColor(fPin ? COLOR_TEXT_DARK : COLOR_TEXT_LIGHT);
            pinSubView.setTextColor(fPin ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
        }

        // 4. Picture Mode row
        boolean fPm = pmRow.hasFocus();
        pmTitleView.setTextColor(fPm ? COLOR_TEXT_DARK : COLOR_TEXT_LIGHT);
        pmRangeView.setTextColor(fPm ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
        pmPrevView.setTextColor(fPm ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
        pmNextView.setTextColor(fPm ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
        pmValueView.setTextColor(fPm ? COLOR_JMGO_BLUE_FOCUSED : COLOR_JMGO_BLUE);

        // 5. Low Latency row
        boolean fLl = llRow.hasFocus();
        llTitleView.setTextColor(fLl ? COLOR_TEXT_DARK : COLOR_TEXT_LIGHT);
        llHintView.setTextColor(fLl ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
        llPrevView.setTextColor(fLl ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
        llNextView.setTextColor(fLl ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
        llValueView.setTextColor(fLl ? COLOR_JMGO_BLUE_FOCUSED : COLOR_JMGO_BLUE);

        // 6. Full dashboard row
        boolean fFull = fullAppRow.hasFocus();
        fullAppTextView.setTextColor(fFull ? COLOR_TEXT_DARK : COLOR_TEXT_LIGHT);
        fullAppChevronView.setTextColor(fFull ? COLOR_TEXT_DARK_MUTED : COLOR_TEXT_MUTED);
    }

    private void toggleAutoBrightness() {
        if (engine == null) return;
        engine.setAutoBrightnessEnabled(!currentAutoEnabled);
        refreshUiFromEngine();
    }

    private void stepBrightness(int delta) {
        if (engine == null) return;
        int next = Math.max(1, Math.min(10, displayedBrightness + delta));
        if (next == displayedBrightness && engine.getQuickPreviewBrightness() != null) {
            return;
        }
        displayedBrightness = engine.setQuickBrightnessLevel(next);
        refreshUiFromEngine();
    }

    private void pinCurrentBrightness() {
        if (engine == null) return;
        engine.pinQuickBrightnessToCurve(displayedBrightness);
        pinFeedbackUntilMs = SystemClock.elapsedRealtime() + 2600L;
        refreshUiFromEngine();
    }

    private void cyclePicturePreset(int delta) {
        if (engine == null) return;
        String[] presets = JmgoBridge.PICTURE_PRESETS;
        int idx = 2;
        for (int i = 0; i < presets.length; i++) {
            if (presets[i].equalsIgnoreCase(currentPresetSlug)) {
                idx = i;
                break;
            }
        }
        int nextIdx = (idx + delta + presets.length) % presets.length;
        currentPresetSlug = presets[nextIdx];
        engine.setQuickPicturePreset(currentPresetSlug);
        refreshUiFromEngine();
    }

    private void cycleLowLatency(int delta) {
        if (engine == null) return;
        int next = (currentLowLatency + delta + 3) % 3;
        currentLowLatency = engine.setQuickLowLatencyMode(next);
        refreshUiFromEngine();
    }

    private void openFullDashboard() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        } catch (Throwable ignored) {}
        finishQuietly();
    }

    private String pictureModeName(int mode) {
        String slug = JmgoBridge.pictureModeKey(mode);
        switch (slug) {
            case "dynamic":  return getString(R.string.picture_mode_dynamic);
            case "vivid":    return getString(R.string.picture_mode_vivid);
            case "standard": return getString(R.string.picture_mode_standard);
            case "movie":    return getString(R.string.picture_mode_movie);
            case "soft":     return getString(R.string.picture_mode_soft);
            case "office":   return getString(R.string.picture_mode_office);
            case "game":     return getString(R.string.picture_mode_game);
            case "outdoor":  return getString(R.string.picture_mode_outdoor);
            default:         return mode < 0 ? "—" : getString(R.string.picture_mode_id, mode);
        }
    }

    private int lowLatencyLabel(int mode) {
        switch (mode) {
            case 1:  return R.string.latency_low;
            case 2:  return R.string.latency_ultra;
            default: return R.string.latency_off;
        }
    }

    private String lowLatencyHint(int mode) {
        switch (mode) {
            case 1:  return getString(R.string.latency_hint_low);
            case 2:  return getString(R.string.latency_hint_ultra);
            default: return "";
        }
    }

    private void refreshUiFromEngine() {
        if (engine == null) return;

        clockView.setText(new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date()));

        ConfigStore.Config cfg = engine.getConfig();
        JSONObject st = engine.getStatusJson();

        currentAutoEnabled = cfg.autoBrightnessEnabled;

        double effLux = st.isNull("effectiveLux") ? engine.getLatestEffectiveLux() : st.optDouble("effectiveLux", -1.0);

        boolean psActive = "ps5".equals(st.optString("source", ""))
                || (!st.has("source") && engine.isPsSourceActive());
        int psOffset = (psActive && cfg.psProfileEnabled) ? cfg.psBrightnessOffset : 0;

        String luxStr = effLux >= 0 ? getString(R.string.lux_value, effLux) : "— lx";
        String srcStr = getString(psActive ? R.string.source_ps : R.string.source_gtv);
        telemetryView.setText(getString(R.string.panel_telemetry, luxStr, srcStr));
        telemetryView.setTextColor(psActive ? COLOR_JMGO_BLUE : COLOR_TEXT_MUTED);

        Integer preview = engine.getQuickPreviewBrightness();
        previewActive = (preview != null);
        Integer liveBrt = preview;
        if (liveBrt == null) {
            liveBrt = st.isNull("currentBrightness")
                    ? engine.readLiveBrightnessLevel()
                    : Integer.valueOf(st.optInt("currentBrightness", 6));
        }
        if (liveBrt != null && liveBrt >= 1 && liveBrt <= 10) {
            displayedBrightness = liveBrt;
        }

        if (previewActive) {
            brtTitleView.setText(R.string.brightness_preview);
        } else if (currentAutoEnabled && psOffset != 0) {
            brtTitleView.setText(getString(R.string.brightness_ps_offset, psOffset));
        } else {
            brtTitleView.setText(R.string.laser_brightness);
        }
        brtValueView.setText(String.valueOf(displayedBrightness));

        boolean showSavedToast = SystemClock.elapsedRealtime() < pinFeedbackUntilMs;
        if (showSavedToast) {
            pinTitleView.setText(R.string.pin_saved);
            pinSubView.setText(R.string.pin_saved_detail);
        } else {
            pinTitleView.setText(effLux >= 0
                    ? getString(R.string.pin_brightness_lux, displayedBrightness, getString(R.string.lux_value, effLux))
                    : getString(R.string.pin_brightness, displayedBrightness));
            if (psOffset != 0) {
                int baseLv = Math.max(1, Math.min(10, displayedBrightness - psOffset));
                pinSubView.setText(getString(R.string.pin_recalculate_ps, baseLv));
            } else {
                pinSubView.setText(R.string.pin_recalculate);
            }
        }

        int pmId = st.optInt("pictureMode", -1);
        if (pmId < 0) pmId = engine.readLivePictureMode();
        boolean isHdr = JmgoBridge.isHdrPictureMode(pmId);
        pmRangeView.setText(isHdr ? "HDR10" : "SDR");
        String slug = JmgoBridge.modeIdToPreset(pmId);
        if (!slug.isEmpty()) currentPresetSlug = slug;
        pmValueView.setText(pictureModeName(pmId));

        int ll = st.optInt("lowLatencyMode", -1);
        if (ll < 0) ll = engine.readLiveLowLatencyMode();
        currentLowLatency = Math.max(0, Math.min(2, ll));
        llValueView.setText(lowLatencyLabel(currentLowLatency));
        llHintView.setText(lowLatencyHint(currentLowLatency));

        applyFocusColors();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                finishQuietly();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** Native JMGO-style stadium toggle switch (34dp x 18dp). */
    private final class SwitchPillView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private boolean checked = true;
        private boolean rowFocused = false;

        SwitchPillView(Context ctx) {
            super(ctx);
            setFocusable(false);
        }

        void setState(boolean checked, boolean rowFocused) {
            if (this.checked != checked || this.rowFocused != rowFocused) {
                this.checked = checked;
                this.rowFocused = rowFocused;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            rect.set(0, 0, w, h);
            if (checked) {
                paint.setColor(rowFocused ? COLOR_JMGO_BLUE_FOCUSED : COLOR_JMGO_BLUE);
            } else {
                paint.setColor(rowFocused ? Color.rgb(165, 172, 182) : Color.rgb(95, 99, 104));
            }
            canvas.drawRoundRect(rect, h * 0.5f, h * 0.5f, paint);

            float pad = dpF(2.2f);
            float radius = (h - pad * 2f) * 0.5f;
            float cx = checked ? (w - pad - radius) : (pad + radius);
            float cy = h * 0.5f;
            paint.setColor(checked ? Color.WHITE : Color.rgb(232, 234, 237));
            canvas.drawCircle(cx, cy, radius, paint);
        }
    }

    /** Native JMGO «Подсветка»-style horizontal progress bar with circular thumb (levels 1..10). */
    private final class LaserSliderView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int level = 6;
        private boolean rowFocused = false;
        private boolean preview = false;

        LaserSliderView(Context ctx) {
            super(ctx);
            setFocusable(false);
        }

        void setState(int level, boolean rowFocused, boolean preview) {
            int clamped = Math.max(1, Math.min(10, level));
            if (this.level != clamped || this.rowFocused != rowFocused || this.preview != preview) {
                this.level = clamped;
                this.rowFocused = rowFocused;
                this.preview = preview;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            float thumbRadius = dpF(5.2f);
            float trackH = dpF(4.4f);
            float cy = h * 0.5f;
            float left = thumbRadius;
            float right = w - thumbRadius;
            float span = Math.max(1f, right - left);
            float frac = (level - 1) / 9f;
            float thumbX = left + span * frac;

            // Background track
            rect.set(left, cy - trackH * 0.5f, right, cy + trackH * 0.5f);
            paint.setColor(rowFocused ? Color.rgb(203, 213, 225) : Color.rgb(90, 94, 102));
            canvas.drawRoundRect(rect, trackH * 0.5f, trackH * 0.5f, paint);

            // Active fill bar + round thumb
            int activeColor;
            if (preview) {
                activeColor = rowFocused ? COLOR_WARN_LIGHT : COLOR_WARN_DARK;
            } else {
                activeColor = rowFocused ? COLOR_JMGO_BLUE_FOCUSED : COLOR_JMGO_BLUE;
            }
            rect.set(left, cy - trackH * 0.5f, Math.max(left + trackH, thumbX), cy + trackH * 0.5f);
            paint.setColor(activeColor);
            canvas.drawRoundRect(rect, trackH * 0.5f, trackH * 0.5f, paint);

            canvas.drawCircle(thumbX, cy, thumbRadius, paint);
        }
    }
}
