package com.jmgo.n3control;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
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
 * Translucent right-docked native TV Quick Settings sidebar (Variant B).
 * Can be bound directly in tvQuickActions Free as an exported Activity without adding
 * a second icon to Google TV Home or interrupting PlayStation HDMI audio/profile state.
 */
public final class QuickPanelActivity extends Activity {
    private static final int COLOR_CARD_BG = Color.argb(238, 15, 23, 42);       // #EE0F172A
    private static final int COLOR_CARD_BORDER = Color.argb(72, 148, 163, 184); // subtle slate border
    private static final int COLOR_ROW_BG = Color.argb(210, 30, 41, 59);        // #D21E293B
    private static final int COLOR_ROW_FOCUSED_BG = Color.argb(245, 30, 58, 95);// #F51E3A5F
    private static final int COLOR_FOCUS_RING = Color.rgb(56, 189, 248);        // #38BDF8
    private static final int COLOR_ROW_BORDER = Color.argb(60, 148, 163, 184);
    private static final int COLOR_TEXT_PRIMARY = Color.rgb(248, 250, 252);     // #F8FAFC
    private static final int COLOR_TEXT_SECONDARY = Color.rgb(148, 163, 184);   // #94A3B8
    private static final int COLOR_ACCENT_SKY = Color.rgb(56, 189, 248);        // #38BDF8
    private static final int COLOR_ACCENT_GREEN = Color.rgb(16, 185, 129);      // #10B981
    private static final int COLOR_ACCENT_AMBER = Color.rgb(251, 191, 36);      // #FBBF24

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ControlEngine engine;

    private boolean panelVisible = false;
    private long createdAtMs = 0L;
    private long pinFeedbackUntilMs = 0L;

    // UI references
    private TextView clockView;
    private TextView telemetryView;
    private TextView autoBadgeView;
    private TextView brtHintView;
    private TextView brtValueView;
    private View[] brtBars;
    private TextView pinTitleView;
    private TextView pinSubView;
    private TextView pmRangeBadgeView;
    private TextView pmValueView;
    private TextView llOffBadge;
    private TextView llOnBadge;

    // Cached state for quick D-pad stepping
    private int displayedBrightness = 6;
    private String currentPresetSlug = "standard";
    private boolean currentAutoEnabled = true;
    private int currentLowLatency = 0;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!panelVisible) return;
            refreshUiFromEngine();
            handler.postDelayed(this, 1000L);
        }
    };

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
            lp.dimAmount = 0.32f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }

        ControlService.ensureStarted(this);
        engine = ControlEngine.get(this);

        View content = buildLayout();
        setContentView(content);
        refreshUiFromEngine();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // Repeating the mapped tvQuickActions shortcut while the side panel is visible closes it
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
        cardBg.setCornerRadius(dp(22));
        cardBg.setColor(COLOR_CARD_BG);
        cardBg.setStroke(dp(1.2f), COLOR_CARD_BORDER);
        scroller.setBackground(cardBg);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                dp(360), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        cardLp.setMargins(dp(16), dp(14), dp(18), dp(14));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setClickable(true); // Consume clicks inside the card so backdrop doesn't close

        // 1. Header: Title + Clock + Live Lux & Source
        LinearLayout headerTop = new LinearLayout(this);
        headerTop.setOrientation(LinearLayout.HORIZONTAL);
        headerTop.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleView = new TextView(this);
        titleView.setText("JMGO N3 Control");
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(COLOR_TEXT_PRIMARY);
        headerTop.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clockView = new TextView(this);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        clockView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        clockView.setTextColor(Color.rgb(203, 213, 225));
        headerTop.addView(clockView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(headerTop);

        telemetryView = new TextView(this);
        telemetryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        telemetryView.setTextColor(COLOR_TEXT_SECONDARY);
        LinearLayout.LayoutParams telLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        telLp.topMargin = dp(3);
        card.addView(telemetryView, telLp);

        card.addView(makeDivider());

        // 2. Auto-Brightness Toggle Row
        LinearLayout autoRow = makeFocusableRow(dp(12), dp(10));
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView autoLabel = new TextView(this);
        autoLabel.setText("Автояркость");
        autoLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        autoLabel.setTypeface(Typeface.DEFAULT_BOLD);
        autoLabel.setTextColor(COLOR_TEXT_PRIMARY);
        autoRow.addView(autoLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        autoBadgeView = makePillBadge("ВКЛ");
        autoRow.addView(autoBadgeView);
        autoRow.setOnClickListener(v -> toggleAutoBrightness());
        autoRow.setOnKeyListener((v, keyCode, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                toggleAutoBrightness();
                return true;
            }
            return false;
        });
        card.addView(autoRow, rowMargin(0));

        // 3. Laser Brightness Stepper Row (1..10, Left/Right D-pad)
        LinearLayout brtRow = makeFocusableRow(dp(12), dp(9));
        brtRow.setOrientation(LinearLayout.VERTICAL);

        LinearLayout brtHeader = new LinearLayout(this);
        brtHeader.setOrientation(LinearLayout.HORIZONTAL);
        brtHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView brtTitle = new TextView(this);
        brtTitle.setText("Яркость лазера");
        brtTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        brtTitle.setTextColor(COLOR_TEXT_SECONDARY);
        brtHeader.addView(brtTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        brtHintView = new TextView(this);
        brtHintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        brtHintView.setTextColor(COLOR_TEXT_SECONDARY);
        brtHeader.addView(brtHintView);
        brtRow.addView(brtHeader);

        LinearLayout brtControls = new LinearLayout(this);
        brtControls.setOrientation(LinearLayout.HORIZONTAL);
        brtControls.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bcLp.topMargin = dp(5);

        TextView minusBtn = makeStepArrow("−");
        minusBtn.setOnClickListener(v -> {
            brtRow.requestFocus();
            stepBrightness(-1);
        });
        brtControls.addView(minusBtn);

        LinearLayout centerBrtBox = new LinearLayout(this);
        centerBrtBox.setOrientation(LinearLayout.VERTICAL);
        centerBrtBox.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cbLp.setMargins(dp(10), 0, dp(10), 0);

        brtValueView = new TextView(this);
        brtValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        brtValueView.setTypeface(Typeface.DEFAULT_BOLD);
        brtValueView.setTextColor(COLOR_TEXT_PRIMARY);
        brtValueView.setGravity(Gravity.CENTER);
        centerBrtBox.addView(brtValueView);

        LinearLayout barStrip = new LinearLayout(this);
        barStrip.setOrientation(LinearLayout.HORIZONTAL);
        barStrip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        stripLp.topMargin = dp(4);
        brtBars = new View[10];
        for (int i = 0; i < 10; i++) {
            View seg = new View(this);
            LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) segLp.leftMargin = dp(2.5f);
            barStrip.addView(seg, segLp);
            brtBars[i] = seg;
        }
        centerBrtBox.addView(barStrip, stripLp);
        brtControls.addView(centerBrtBox, cbLp);

        TextView plusBtn = makeStepArrow("+");
        plusBtn.setOnClickListener(v -> {
            brtRow.requestFocus();
            stepBrightness(1);
        });
        brtControls.addView(plusBtn);

        brtRow.addView(brtControls, bcLp);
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
        brtRow.setOnClickListener(v -> stepBrightness(1));
        card.addView(brtRow, rowMargin(dp(7)));

        // 4. Pin Current Brightness to Room-Light Curve Button
        LinearLayout pinRow = makeFocusableRow(dp(12), dp(8));
        pinRow.setOrientation(LinearLayout.VERTICAL);

        pinTitleView = new TextView(this);
        pinTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        pinTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        pinTitleView.setTextColor(Color.rgb(224, 242, 254));
        pinRow.addView(pinTitleView);

        pinSubView = new TextView(this);
        pinSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        pinSubView.setTextColor(COLOR_ACCENT_SKY);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.topMargin = dp(1);
        pinRow.addView(pinSubView, psLp);

        pinRow.setOnClickListener(v -> pinCurrentBrightness());
        card.addView(pinRow, rowMargin(dp(7)));

        // 5. Picture Mode Selector Row (Left/Right D-pad)
        LinearLayout pmRow = makeFocusableRow(dp(12), dp(9));
        pmRow.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pmHeader = new LinearLayout(this);
        pmHeader.setOrientation(LinearLayout.HORIZONTAL);
        pmHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView pmTitle = new TextView(this);
        pmTitle.setText("Режим картинки");
        pmTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        pmTitle.setTextColor(COLOR_TEXT_SECONDARY);
        pmHeader.addView(pmTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pmRangeBadgeView = makePillBadge("SDR");
        pmHeader.addView(pmRangeBadgeView);
        pmRow.addView(pmHeader);

        LinearLayout pmControls = new LinearLayout(this);
        pmControls.setOrientation(LinearLayout.HORIZONTAL);
        pmControls.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pmcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pmcLp.topMargin = dp(4);

        TextView pmPrevBtn = makeStepArrow("‹");
        pmPrevBtn.setOnClickListener(v -> {
            pmRow.requestFocus();
            cyclePicturePreset(-1);
        });
        pmControls.addView(pmPrevBtn);

        pmValueView = new TextView(this);
        pmValueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        pmValueView.setTypeface(Typeface.DEFAULT_BOLD);
        pmValueView.setTextColor(COLOR_TEXT_PRIMARY);
        pmValueView.setGravity(Gravity.CENTER);
        pmControls.addView(pmValueView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pmNextBtn = makeStepArrow("›");
        pmNextBtn.setOnClickListener(v -> {
            pmRow.requestFocus();
            cyclePicturePreset(1);
        });
        pmControls.addView(pmNextBtn);

        pmRow.addView(pmControls, pmcLp);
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

        // 6. Low Latency (Keystone-Safe 14 ms) Row
        LinearLayout llRow = makeFocusableRow(dp(12), dp(10));
        llRow.setOrientation(LinearLayout.HORIZONTAL);
        llRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView llLabel = new TextView(this);
        llLabel.setText("Игровой отклик");
        llLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        llLabel.setTypeface(Typeface.DEFAULT_BOLD);
        llLabel.setTextColor(COLOR_TEXT_PRIMARY);
        llRow.addView(llLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        llOffBadge = makePillBadge("ВЫКЛ");
        llOnBadge = makePillBadge("14 мс");
        LinearLayout.LayoutParams llOnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llOnLp.leftMargin = dp(5);
        llRow.addView(llOffBadge);
        llRow.addView(llOnBadge, llOnLp);

        llRow.setOnClickListener(v -> toggleLowLatency());
        llRow.setOnKeyListener((v, keyCode, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && currentLowLatency != 0) {
                    setLowLatency(0);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && currentLowLatency != 1) {
                    setLowLatency(1);
                    return true;
                }
            }
            return false;
        });
        card.addView(llRow, rowMargin(dp(7)));

        card.addView(makeDivider());

        // 7. Footer: Open Full Dashboard
        LinearLayout fullAppRow = makeFocusableRow(dp(12), dp(9));
        fullAppRow.setOrientation(LinearLayout.HORIZONTAL);
        fullAppRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView fullAppText = new TextView(this);
        fullAppText.setText("Все настройки дашборда");
        fullAppText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        fullAppText.setTypeface(Typeface.DEFAULT_BOLD);
        fullAppText.setTextColor(Color.rgb(203, 213, 225));
        fullAppRow.addView(fullAppText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrowText = new TextView(this);
        arrowText.setText("→");
        arrowText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        arrowText.setTypeface(Typeface.DEFAULT_BOLD);
        arrowText.setTextColor(COLOR_ACCENT_SKY);
        fullAppRow.addView(arrowText);

        fullAppRow.setOnClickListener(v -> openFullDashboard());
        card.addView(fullAppRow, rowMargin(0));

        scroller.addView(card);
        backdrop.addView(scroller, cardLp);

        // Default initial D-pad focus on Brightness row for fastest 1-click adjustment
        brtRow.post(brtRow::requestFocus);
        return backdrop;
    }

    private View makeDivider() {
        View d = new View(this);
        d.setBackgroundColor(Color.argb(90, 51, 65, 85));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(9);
        lp.bottomMargin = dp(9);
        d.setLayoutParams(lp);
        return d;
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
        applyRowBackground(row, false);
        row.setOnFocusChangeListener((v, hasFocus) -> applyRowBackground(row, hasFocus));
        return row;
    }

    private void applyRowBackground(View v, boolean focused) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(12));
        gd.setColor(focused ? COLOR_ROW_FOCUSED_BG : COLOR_ROW_BG);
        gd.setStroke(dp(focused ? 2.2f : 1.0f), focused ? COLOR_FOCUS_RING : COLOR_ROW_BORDER);
        v.setBackground(gd);
    }

    private TextView makeStepArrow(String symbol) {
        TextView tv = new TextView(this);
        tv.setText(symbol);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(COLOR_ACCENT_SKY);
        tv.setGravity(Gravity.CENTER);
        tv.setFocusable(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(8));
        bg.setColor(Color.argb(140, 15, 23, 42));
        bg.setStroke(dp(1), Color.argb(70, 56, 189, 248));
        tv.setBackground(bg);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(28)));
        return tv;
    }

    private TextView makePillBadge(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(8), dp(3), dp(8), dp(3));
        styleBadge(tv, Color.argb(180, 51, 65, 85), COLOR_TEXT_SECONDARY);
        return tv;
    }

    private void styleBadge(TextView tv, int bgColor, int textColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(999));
        gd.setColor(bgColor);
        tv.setBackground(gd);
        tv.setTextColor(textColor);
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
        int idx = 2; // default "standard"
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

    private void toggleLowLatency() {
        setLowLatency(currentLowLatency == 1 ? 0 : 1);
    }

    private void setLowLatency(int mode) {
        if (engine == null) return;
        currentLowLatency = engine.setQuickLowLatencyMode(mode);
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

    private static String presetDisplayNameRu(String slug) {
        switch (slug) {
            case "dynamic":  return "Динамический";
            case "vivid":    return "Яркий / Vivid";
            case "standard": return "Стандартный";
            case "movie":    return "Кино / Movie";
            case "soft":     return "Мягкий / Soft";
            case "office":   return "Офис / Спорт";
            default:         return "Пользовательский";
        }
    }

    private void refreshUiFromEngine() {
        if (engine == null) return;

        clockView.setText(new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date()));

        ConfigStore.Config cfg = engine.getConfig();
        JSONObject st = engine.getStatusJson();

        currentAutoEnabled = cfg.autoBrightnessEnabled;
        if (currentAutoEnabled) {
            autoBadgeView.setText("ВКЛ");
            styleBadge(autoBadgeView, Color.argb(210, 6, 95, 70), Color.rgb(167, 243, 208));
        } else {
            autoBadgeView.setText("ВЫКЛ");
            styleBadge(autoBadgeView, Color.argb(180, 51, 65, 85), COLOR_TEXT_SECONDARY);
        }

        double effLux = st.isNull("effectiveLux") ? engine.getLatestEffectiveLux() : st.optDouble("effectiveLux", -1.0);

        boolean psActive = "ps5".equals(st.optString("source", ""))
                || (!st.has("source") && engine.isPsSourceActive());
        int psOffset = (psActive && cfg.psProfileEnabled) ? cfg.psBrightnessOffset : 0;

        String luxStr = effLux >= 0
                ? String.format(Locale.ROOT, "%.1f lx", effLux)
                : "— lx";
        String srcStr = psActive ? "HDMI · PlayStation" : "Google TV";
        telemetryView.setText("Свет: " + luxStr + "   ·   " + srcStr);
        telemetryView.setTextColor(psActive ? COLOR_ACCENT_SKY : COLOR_TEXT_SECONDARY);

        Integer preview = engine.getQuickPreviewBrightness();
        Integer liveBrt = preview != null ? preview : (
                !st.isNull("currentBrightness") ? st.optInt("currentBrightness", 6) : engine.readLiveBrightnessLevel()
        );
        if (liveBrt != null && liveBrt >= 1 && liveBrt <= 10) {
            displayedBrightness = liveBrt;
        }

        brtValueView.setText(displayedBrightness + " / 10");
        for (int i = 0; i < brtBars.length; i++) {
            GradientDrawable segBg = new GradientDrawable();
            segBg.setShape(GradientDrawable.RECTANGLE);
            segBg.setCornerRadius(dp(2));
            boolean lit = (i < displayedBrightness);
            int litColor = (preview != null) ? COLOR_ACCENT_AMBER : COLOR_ACCENT_SKY;
            segBg.setColor(lit ? litColor : Color.argb(95, 71, 85, 105));
            brtBars[i].setBackground(segBg);
        }

        if (preview != null) {
            brtHintView.setText("Предпросмотр");
            brtHintView.setTextColor(COLOR_ACCENT_AMBER);
        } else if (currentAutoEnabled) {
            if (psOffset != 0) {
                brtHintView.setText("Авто (" + (psOffset > 0 ? "+" : "") + psOffset + " PS)");
            } else {
                brtHintView.setText("По кривой");
            }
            brtHintView.setTextColor(COLOR_TEXT_SECONDARY);
        } else {
            brtHintView.setText("Ручной режим");
            brtHintView.setTextColor(COLOR_TEXT_SECONDARY);
        }

        boolean showSavedToast = SystemClock.elapsedRealtime() < pinFeedbackUntilMs;
        if (showSavedToast) {
            pinTitleView.setText("✓ Точка закреплена в кривой");
            pinTitleView.setTextColor(COLOR_ACCENT_GREEN);
            pinSubView.setText("Автоматические точки плавно пересчитаны");
            pinSubView.setTextColor(Color.rgb(110, 231, 183));
        } else {
            String pinLuxLabel = effLux >= 0
                    ? String.format(Locale.ROOT, "%.1f lx", effLux)
                    : "текущего света";
            pinTitleView.setText("Закрепить " + displayedBrightness + "/10 для " + pinLuxLabel);
            pinTitleView.setTextColor(Color.rgb(224, 242, 254));
            if (psOffset != 0) {
                int baseLv = Math.max(1, Math.min(10, displayedBrightness - psOffset));
                pinSubView.setText("Пересчитать авто-кривую (база " + baseLv + "/10 с учётом PS)");
            } else {
                pinSubView.setText("Пересчитать авто-кривую с сохранением ручных точек");
            }
            pinSubView.setTextColor(COLOR_ACCENT_SKY);
        }

        int pmId = st.optInt("pictureMode", -1);
        if (pmId < 0) pmId = engine.readLivePictureMode();
        boolean isHdr = JmgoBridge.isHdrPictureMode(pmId);
        if (isHdr) {
            pmRangeBadgeView.setText("HDR10");
            styleBadge(pmRangeBadgeView, Color.argb(210, 120, 53, 15), Color.rgb(253, 230, 138));
        } else {
            pmRangeBadgeView.setText("SDR");
            styleBadge(pmRangeBadgeView, Color.argb(180, 51, 65, 85), COLOR_TEXT_SECONDARY);
        }
        String slug = JmgoBridge.modeIdToPreset(pmId);
        if (!slug.isEmpty()) {
            currentPresetSlug = slug;
            pmValueView.setText(presetDisplayNameRu(slug));
        } else {
            pmValueView.setText(JmgoBridge.pictureModeLabel(pmId, true));
        }

        int ll = st.optInt("lowLatencyMode", -1);
        if (ll < 0) ll = engine.readLiveLowLatencyMode();
        currentLowLatency = (ll == 1) ? 1 : 0;
        if (currentLowLatency == 1) {
            styleBadge(llOffBadge, Color.argb(120, 51, 65, 85), COLOR_TEXT_SECONDARY);
            styleBadge(llOnBadge, Color.argb(225, 3, 105, 161), Color.rgb(224, 242, 254));
        } else {
            styleBadge(llOffBadge, Color.argb(210, 71, 85, 105), COLOR_TEXT_PRIMARY);
            styleBadge(llOnBadge, Color.argb(120, 51, 65, 85), COLOR_TEXT_SECONDARY);
        }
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
}
