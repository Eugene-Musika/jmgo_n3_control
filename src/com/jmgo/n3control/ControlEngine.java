package com.jmgo.n3control;

import android.content.Context;
import android.graphics.Color;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Background 2-second control loop:
 * 1) Reads GLS6152C ambient lux, subtracts screen self-reflection, applies median smoothing & hysteresis checkpoints.
 * 2) Detects PlayStation (HDMI) vs Google TV, applies +offset brightness (capped at 10), Dynamic picture mode
 *    (auto SDR/HDR10), and Low Latency mode, then rolls back cleanly upon returning to Google TV.
 */
public final class ControlEngine {
    private static final long LOOP_PERIOD_MS = 2000L;
    private static final long WAKE_GRACE_MS = 3500L;
    private static final long MIN_AUTO_HOLD_MS = 6000L;

    private static ControlEngine instance;

    public static synchronized ControlEngine get(Context ctx) {
        if (instance == null) {
            instance = new ControlEngine(ctx.getApplicationContext());
        }
        return instance;
    }

    private final Context ctx;
    private final JmgoBridge bridge = new JmgoBridge();
    private final ConfigStore store;

    private volatile ConfigStore.Config config;
    private ConfigStore.RollbackState rollback;

    private Thread worker;
    private volatile boolean running = false;

    // Simulation mode for 1-click testing: "auto", "ps5", "gtv"
    private volatile String simulateSource = "auto";
    private volatile boolean forceImmediateEval = true;

    // Calibration state (multi-shade & multi-color full-screen bounce calibration)
    private volatile boolean calibrating = false;
    private volatile boolean calibCancelled = false;
    private volatile String calibrationStep = "";
    private volatile int calibrationColorInt = Color.rgb(16, 16, 16);
    private volatile String calibrationColorHex = "#101010";

    // Live telemetry
    private final ArrayDeque<Double> luxWindow = new ArrayDeque<>();
    private final ArrayDeque<String> eventLog = new ArrayDeque<>();
    private volatile JSONObject latestStatus = new JSONObject();
    private volatile double latestEffectiveLux = -1.0;

    private Integer currentAutoBaseLevel = null;
    private long lastAutoChangeMs = 0L;
    private long lastRampStepMs = 0L;
    private Boolean lastPsActiveState = null;
    private boolean wasAsleep = false;
    private long awakeSinceMs = 0L;
    private long gtvReturnedAtMs = 0L;

    // Quick side-panel preview & manual session overrides
    private volatile Integer quickPreviewBrightness = null;
    private volatile long quickPreviewExpiresMs = 0L;
    private volatile Integer manualPsOverrideLevel = null;

    private ControlEngine(Context ctx) {
        this.ctx = ctx;
        this.store = new ConfigStore(ctx);
        this.config = store.loadConfig();
        this.rollback = store.loadRollback();
        logEvent("Сервис JMGO N3 Control запущен");
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        bridge.ensureBound(ctx);
        worker = new Thread(this::loop, "jmgo-n3-control");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
    }

    public synchronized void wakeNudge() {
        notifyAll();
    }

    public ConfigStore.Config getConfig() {
        return config;
    }

    public boolean isCalibrating() {
        return calibrating;
    }

    public String getCalibrationStep() {
        return calibrationStep;
    }

    public int getCalibrationColorInt() {
        return calibrationColorInt;
    }

    public JSONObject getStatusJson() {
        JSONObject snap = latestStatus;
        try {
            JSONObject out = new JSONObject(snap.toString());
            out.put("calibrating", calibrating);
            out.put("calibrationStep", calibrationStep);
            out.put("calibrationColor", calibrationColorHex);
            Integer qp = quickPreviewBrightness;
            out.put("quickPreviewBrightness", qp != null ? qp : JSONObject.NULL);
            out.put("config", ConfigStore.toJson(config));
            synchronized (eventLog) {
                JSONArray logs = new JSONArray();
                for (String s : eventLog) logs.put(s);
                out.put("logs", logs);
            }
            return out;
        } catch (Throwable t) {
            return snap;
        }
    }

    public synchronized ConfigStore.Config updateConfig(JSONObject json) {
        boolean prevLan = config.lanAccessEnabled;
        config = store.updateFromJson(json);
        forceImmediateEval = true;
        lastRampStepMs = 0L;
        if (prevLan != config.lanAccessEnabled) {
            logEvent("Веб-доступ по локальной сети: " + (config.lanAccessEnabled ? "ВКЛ." : "ВЫКЛ. (только на проекторе)"));
        } else {
            logEvent("Конфигурация обновлена");
        }
        notifyAll();
        return config;
    }

    public synchronized ConfigStore.Config recalculateCurveForCurrentLight(int desiredLevel, Double overrideLux) {
        double luxToUse = (overrideLux != null && overrideLux >= 0) ? overrideLux : latestEffectiveLux;
        if (luxToUse < 0) {
            Float raw = bridge.readAmbientLux();
            Integer brt = bridge.getBrightnessLevel();
            if (raw != null && raw >= 0) {
                double refl = JmgoBridge.estimateReflectedLux(brt != null ? brt : 5, config.reflectionMaxLux);
                luxToUse = Math.max(0.0, raw - refl);
            } else {
                luxToUse = 0.0;
            }
        }
        config = store.recalculateCurveForRoomLight(luxToUse, desiredLevel);
        currentAutoBaseLevel = Math.max(1, Math.min(10, desiredLevel));
        forceImmediateEval = true;
        lastRampStepMs = 0L;
        logEvent(String.format(Locale.ROOT,
                "Кривая пересчитана под текущий свет %.1f lx → %d/10 (ручные точки сохранены)",
                luxToUse, currentAutoBaseLevel));
        notifyAll();
        return config;
    }

    private boolean computePsActiveNow(ConfigStore.Config cfg) {
        boolean realHdmi = bridge.isHdmiActive(ctx, cfg.psSourceFilter);
        String sim = this.simulateSource;
        return "ps5".equals(sim) ? true : ("gtv".equals(sim) ? false : realHdmi);
    }

    public synchronized boolean isPsSourceActive() {
        bridge.ensureBound(ctx);
        return computePsActiveNow(this.config);
    }

    public double getLatestEffectiveLux() {
        return latestEffectiveLux;
    }

    public Integer getQuickPreviewBrightness() {
        Integer qp = quickPreviewBrightness;
        if (qp != null && SystemClock.elapsedRealtime() < quickPreviewExpiresMs) {
            return qp;
        }
        return null;
    }

    public Integer readLiveBrightnessLevel() {
        Integer qp = getQuickPreviewBrightness();
        if (qp != null) return qp;
        bridge.ensureBound(ctx);
        return bridge.getBrightnessLevel();
    }

    public int readLivePictureMode() {
        bridge.ensureBound(ctx);
        return bridge.getPictureMode(ctx);
    }

    public int readLiveLowLatencyMode() {
        bridge.ensureBound(ctx);
        return bridge.getLowLatencyMode();
    }

    public synchronized ConfigStore.Config setAutoBrightnessEnabled(boolean enabled) {
        Integer preview = getQuickPreviewBrightness();
        quickPreviewBrightness = null;
        quickPreviewExpiresMs = 0L;
        if (!enabled && preview != null) {
            if (rollback.active) {
                manualPsOverrideLevel = preview;
            } else {
                rollback.gtvManualBrightness = preview;
                store.saveRollback(rollback);
            }
            bridge.ensureBound(ctx);
            bridge.setBrightnessLevel(preview);
        }
        try {
            JSONObject patch = new JSONObject();
            patch.put("autoBrightnessEnabled", enabled);
            config = store.updateFromJson(patch);
        } catch (Throwable ignored) {}
        if (enabled) {
            bridge.ensureStockAutoBrightnessOff(ctx);
        }
        forceImmediateEval = true;
        lastRampStepMs = 0L;
        logEvent("Автояркость: " + (enabled ? "ВКЛ." : "ВЫКЛ."));
        notifyAll();
        return config;
    }

    public synchronized int setQuickBrightnessLevel(int level) {
        int clamped = Math.max(1, Math.min(10, level));
        bridge.ensureBound(ctx);
        bridge.setBrightnessLevel(clamped);

        ConfigStore.Config cfg = this.config;
        if (cfg.autoBrightnessEnabled) {
            quickPreviewBrightness = clamped;
            quickPreviewExpiresMs = SystemClock.elapsedRealtime() + 30_000L;
            logEvent("Быстрая шторка: предпросмотр яркости " + clamped + "/10");
        } else {
            quickPreviewBrightness = null;
            quickPreviewExpiresMs = 0L;
            boolean psActive = computePsActiveNow(cfg);
            if (psActive && cfg.psProfileEnabled) {
                manualPsOverrideLevel = clamped;
            } else {
                rollback.gtvManualBrightness = clamped;
                store.saveRollback(rollback);
            }
            logEvent("Быстрая шторка: ручная яркость " + clamped + "/10");
        }
        forceImmediateEval = true;
        lastRampStepMs = SystemClock.elapsedRealtime();
        notifyAll();
        return clamped;
    }

    public synchronized void clearQuickBrightnessPreview() {
        if (quickPreviewBrightness != null) {
            quickPreviewBrightness = null;
            quickPreviewExpiresMs = 0L;
            forceImmediateEval = true;
            notifyAll();
        }
    }

    public synchronized ConfigStore.Config pinQuickBrightnessToCurve(int displayedLevel) {
        int clamped = Math.max(1, Math.min(10, displayedLevel));
        ConfigStore.Config cfg = this.config;
        boolean psActive = computePsActiveNow(cfg);
        int appliedOffset = (psActive && cfg.psProfileEnabled) ? cfg.psBrightnessOffset : 0;
        int desiredBaseLevel = Math.max(1, Math.min(10, clamped - appliedOffset));

        quickPreviewBrightness = null;
        quickPreviewExpiresMs = 0L;
        manualPsOverrideLevel = null;

        if (!cfg.autoBrightnessEnabled) {
            try {
                JSONObject patch = new JSONObject();
                patch.put("autoBrightnessEnabled", true);
                config = store.updateFromJson(patch);
            } catch (Throwable ignored) {}
            bridge.ensureStockAutoBrightnessOff(ctx);
        }

        ConfigStore.Config updated = recalculateCurveForCurrentLight(desiredBaseLevel, null);
        int targetFinal = Math.max(1, Math.min(10, desiredBaseLevel + appliedOffset));
        bridge.ensureBound(ctx);
        bridge.setBrightnessLevel(targetFinal);
        lastRampStepMs = SystemClock.elapsedRealtime();
        return updated;
    }

    public synchronized int setQuickPicturePreset(String preset) {
        bridge.ensureBound(ctx);
        int curPm = bridge.getPictureMode(ctx);
        boolean isHdr = JmgoBridge.isHdrPictureMode(curPm);
        int modeId = JmgoBridge.presetToModeId(preset, isHdr);
        if (modeId < 0) return curPm;

        bridge.setPictureMode(ctx, modeId);
        ConfigStore.Config cfg = this.config;
        boolean psActive = computePsActiveNow(cfg);
        if (psActive && cfg.psProfileEnabled) {
            try {
                JSONObject patch = new JSONObject();
                patch.put("psPicturePreset", preset);
                config = store.updateFromJson(patch);
            } catch (Throwable ignored) {}
        } else {
            if (isHdr) rollback.gtvHdrPictureMode = modeId;
            else rollback.gtvSdrPictureMode = modeId;
            store.saveRollback(rollback);
        }
        logEvent("Быстрая шторка: режим картинки → " + JmgoBridge.pictureModeLabel(modeId, true));
        forceImmediateEval = true;
        notifyAll();
        return modeId;
    }

    public synchronized int setQuickLowLatencyMode(int mode) {
        int clamped = (mode == 1) ? 1 : 0;
        bridge.ensureBound(ctx);
        bridge.setLowLatencyMode(clamped);

        ConfigStore.Config cfg = this.config;
        boolean psActive = computePsActiveNow(cfg);
        if (psActive && cfg.psProfileEnabled) {
            try {
                JSONObject patch = new JSONObject();
                patch.put("psLowLatencyMode", clamped);
                config = store.updateFromJson(patch);
            } catch (Throwable ignored) {}
        } else {
            rollback.gtvLowLatency = clamped;
            store.saveRollback(rollback);
        }
        logEvent("Быстрая шторка: игровой отклик → " + (clamped == 1 ? "14 мс (ВКЛ)" : "ВЫКЛ"));
        forceImmediateEval = true;
        notifyAll();
        return clamped;
    }

    public synchronized void setSimulateSource(String mode) {
        if ("ps5".equals(mode) || "gtv".equals(mode)) {
            simulateSource = mode;
            logEvent("Режим теста источника: " + ("ps5".equals(mode) ? "PlayStation (принудительно)" : "Google TV (принудительно)"));
        } else {
            simulateSource = "auto";
            logEvent("Режим теста источника: Авто");
        }
        forceImmediateEval = true;
        notifyAll();
    }

    public boolean startReflectionCalibration() {
        if (calibrating) return false;
        calibrating = true;
        calibCancelled = false;
        setCalibStage("Шаг 1/5: Тёмный базовый экран (1/10)…", "#101010", Color.rgb(16, 16, 16));
        CalibrationActivity.launch(ctx);
        Thread t = new Thread(this::runCalibration, "jmgo-als-calib");
        t.setDaemon(true);
        t.start();
        return true;
    }

    public void cancelCalibration() {
        if (calibrating) {
            calibCancelled = true;
        }
    }

    private void setCalibStage(String step, String hex, int colorInt) {
        this.calibrationStep = step;
        this.calibrationColorHex = hex;
        this.calibrationColorInt = colorInt;
    }

    private boolean sleepCancelable(long durationMs) throws InterruptedException {
        long end = SystemClock.elapsedRealtime() + durationMs;
        while (SystemClock.elapsedRealtime() < end) {
            if (calibCancelled) return false;
            Thread.sleep(Math.min(200L, Math.max(20L, end - SystemClock.elapsedRealtime())));
        }
        return !calibCancelled;
    }

    private double sampleStageLux(int count) throws InterruptedException {
        double sum = 0.0;
        int valid = 0;
        for (int i = 0; i < count; i++) {
            if (calibCancelled) return -1.0;
            Float v = bridge.readAmbientLux();
            if (v != null && v >= 0) {
                sum += v;
                valid++;
            }
            if (i + 1 < count) Thread.sleep(220L);
        }
        return valid > 0 ? (sum / valid) : -1.0;
    }

    private void runCalibration() {
        logEvent("Старт полноэкранной калибровки засветки (оттенки серого, RGB-цвета и 100% белый)…");
        Integer origLevel = bridge.getBrightnessLevel();
        try {
            // Stage 1: Dark neutral screen at 1/10 -> baseline ambient room light
            setCalibStage("Шаг 1/5: Тёмный фон (1/10)…", "#101010", Color.rgb(16, 16, 16));
            bridge.setBrightnessLevel(1);
            if (!sleepCancelable(2900L)) throw new InterruptedException("Отменено пользователем");
            double baseLux = sampleStageLux(3);

            // Stage 2: 50% Mid-Gray at 10/10
            setCalibStage("Шаг 2/5: Серый 50% (10/10)…", "#808080", Color.rgb(128, 128, 128));
            bridge.setBrightnessLevel(10);
            if (!sleepCancelable(2700L)) throw new InterruptedException("Отменено пользователем");
            double grayLux = sampleStageLux(3);

            // Stage 3: Warm Red-Amber color field at 10/10
            setCalibStage("Шаг 3/5: Тёплый цвет (10/10)…", "#E05A2B", Color.rgb(224, 90, 43));
            if (!sleepCancelable(2200L)) throw new InterruptedException("Отменено пользователем");
            double warmLux = sampleStageLux(3);

            // Stage 4: Cool Cyan-Green color field at 10/10
            setCalibStage("Шаг 4/5: Холодный цвет (10/10)…", "#1496C8", Color.rgb(20, 150, 200));
            if (!sleepCancelable(2200L)) throw new InterruptedException("Отменено пользователем");
            double coolLux = sampleStageLux(3);

            // Stage 5: 100% Pure White screen at 10/10 (peak self-reflection)
            setCalibStage("Шаг 5/5: 100% Белый экран (10/10)…", "#FFFFFF", Color.rgb(255, 255, 255));
            if (!sleepCancelable(2700L)) throw new InterruptedException("Отменено пользователем");
            double whiteLux = sampleStageLux(3);

            if (origLevel != null) {
                bridge.setBrightnessLevel(origLevel);
            }

            if (baseLux >= 0 && grayLux >= 0 && warmLux >= 0 && coolLux >= 0 && whiteLux >= 0) {
                double grayDiff = Math.max(0.0, grayLux - baseLux);
                double colorDiff = Math.max(0.0, ((warmLux + coolLux) * 0.5) - baseLux);
                double whiteDiff = Math.max(0.0, whiteLux - baseLux);
                // Weighted realistic content reflection (35% mid-gray, 35% color scenes, 30% peak white)
                double weighted = Math.max(0.0,
                        Math.round((0.35 * grayDiff + 0.35 * colorDiff + 0.30 * whiteDiff) * 10.0) / 10.0);

                synchronized (this) {
                    JSONObject patch = new JSONObject();
                    patch.put("reflectionMaxLux", weighted);
                    config = store.updateFromJson(patch);
                    luxWindow.clear();
                    forceImmediateEval = true;
                    notifyAll();
                }
                logEvent(String.format(Locale.ROOT,
                        "Калибровка завершена: база=%.1f lx | серый=+%.1f, цвета=+%.1f, белый 100%%=+%.1f lx → поправка %.1f lx",
                        baseLux, grayDiff, colorDiff, whiteDiff, weighted));
            } else {
                logEvent("Ошибка калибровки: датчик света не ответил");
            }
        } catch (Throwable e) {
            if (origLevel != null) bridge.setBrightnessLevel(origLevel);
            logEvent(calibCancelled ? "Калибровка отменена — яркость восстановлена" : ("Калибровка прервана: " + e.getMessage()));
        } finally {
            calibrationStep = "";
            calibrationColorHex = "#101010";
            calibrating = false;
            synchronized (this) { notifyAll(); }
        }
    }

    private void logEvent(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        synchronized (eventLog) {
            eventLog.addFirst(ts + " · " + msg);
            while (eventLog.size() > 40) eventLog.removeLast();
        }
    }

    private void loop() {
        awakeSinceMs = SystemClock.elapsedRealtime();
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                tick();
            } catch (Throwable t) {
                // Keep daemon alive across transient Binder hiccups
            }
            synchronized (this) {
                try {
                    wait(LOOP_PERIOD_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    private void tick() throws Exception {
        long nowElapsed = SystemClock.elapsedRealtime();

        if (bridge.isProjectorAsleep(ctx)) {
            if (!wasAsleep) {
                wasAsleep = true;
                luxWindow.clear();
                logEvent("Проектор перешёл в спящий режим — опрос на паузе");
            }
            JSONObject st = new JSONObject();
            st.put("asleep", true);
            st.put("ip", JmgoBridge.getLocalIpAddress(ctx));
            latestStatus = st;
            return;
        }

        if (wasAsleep) {
            wasAsleep = false;
            awakeSinceMs = nowElapsed;
            forceImmediateEval = true;
            logEvent("Проектор проснулся — ожидание готовности оптики");
        }

        if (calibrating) {
            JSONObject st = new JSONObject(latestStatus.toString());
            st.put("calibrating", true);
            st.put("calibrationStep", calibrationStep);
            latestStatus = st;
            return;
        }

        boolean inWakeGrace = (nowElapsed - awakeSinceMs) < WAKE_GRACE_MS;
        bridge.ensureBound(ctx);
        ConfigStore.Config cfg = this.config;

        if (cfg.autoBrightnessEnabled && !inWakeGrace) {
            bridge.ensureStockAutoBrightnessOff(ctx);
        }

        // 1. Read hardware state
        Integer hwBrt = bridge.getBrightnessLevel();
        Integer brtMode = bridge.getBrightnessMode();
        int curPm = bridge.getPictureMode(ctx);
        int curLl = bridge.getLowLatencyMode();
        String fgPkg = bridge.pollForegroundPackage(ctx);
        Integer tvSrc = bridge.tvSettingGet(JmgoBridge.TV_FUNC_GET_INPUT_SOURCE, 0);
        String hdmiSignal = bridge.getHdmiSignalInfo();

        boolean realHdmi = bridge.isHdmiActive(ctx, cfg.psSourceFilter);
        String sim = this.simulateSource;
        boolean psActiveNow = "ps5".equals(sim) ? true : ("gtv".equals(sim) ? false : realHdmi);

        // 2. Read ambient lux & compute compensated + smoothed effective lux
        Float rawLuxObj = bridge.readAmbientLux();
        double rawLux = rawLuxObj != null ? rawLuxObj : -1.0;
        int curLevelForRefl = hwBrt != null ? hwBrt : 5;
        double reflectedLux = rawLux >= 0 ? JmgoBridge.estimateReflectedLux(curLevelForRefl, cfg.reflectionMaxLux) : 0.0;
        double instantEffectiveLux = rawLux >= 0 ? Math.max(0.0, rawLux - reflectedLux) : -1.0;

        double smoothedLux = instantEffectiveLux;
        if (instantEffectiveLux >= 0) {
            int maxSamples = Math.max(2, cfg.smoothingSeconds / 2);
            luxWindow.addLast(instantEffectiveLux);
            while (luxWindow.size() > maxSamples) luxWindow.removeFirst();
            List<Double> sorted = new ArrayList<>(luxWindow);
            Collections.sort(sorted);
            int n = sorted.size();
            if (n >= 5) {
                // Spike-rejected trimmed mean: drops min & max flash outliers AND smooths 6.02 lx ADC steps
                double sum = 0.0;
                for (int i = 1; i < n - 1; i++) sum += sorted.get(i);
                smoothedLux = sum / (n - 2);
            } else {
                double sum = 0.0;
                for (double v : sorted) sum += v;
                smoothedLux = sum / n;
            }
            smoothedLux = Math.round(smoothedLux * 100.0) / 100.0;
            latestEffectiveLux = smoothedLux;
        }

        boolean immediate = forceImmediateEval;
        forceImmediateEval = false;
        boolean sourceJustSwitched = (lastPsActiveState != null && lastPsActiveState != psActiveNow);
        lastPsActiveState = psActiveNow;

        // 3. Handle Google TV <-> PlayStation profile transitions before brightness write
        if (!inWakeGrace) {
            handleSourceProfile(cfg, psActiveNow, curPm, curLl, hwBrt, nowElapsed);
            // Refresh after potential profile switch
            curPm = bridge.getPictureMode(ctx);
            curLl = bridge.getLowLatencyMode();
        }

        // 4. Evaluate target brightness level (1..10)
        int baseLevel;
        if (cfg.autoBrightnessEnabled && smoothedLux >= 0) {
            int candidate = evalCurve(cfg, smoothedLux, currentAutoBaseLevel, immediate);
            if (currentAutoBaseLevel == null) {
                currentAutoBaseLevel = candidate;
                lastAutoChangeMs = nowElapsed;
            } else if (candidate != currentAutoBaseLevel) {
                if (immediate || (nowElapsed - lastAutoChangeMs) >= MIN_AUTO_HOLD_MS) {
                    currentAutoBaseLevel = candidate;
                    lastAutoChangeMs = nowElapsed;
                }
            }
            baseLevel = currentAutoBaseLevel;
        } else {
            baseLevel = (rollback.active)
                    ? rollback.gtvManualBrightness
                    : (hwBrt != null ? hwBrt : rollback.gtvManualBrightness);
        }

        int appliedOffset = (psActiveNow && cfg.psProfileEnabled) ? cfg.psBrightnessOffset : 0;
        Integer activePreview = null;
        if (quickPreviewBrightness != null) {
            if (nowElapsed < quickPreviewExpiresMs) {
                activePreview = quickPreviewBrightness;
            } else {
                quickPreviewBrightness = null;
                quickPreviewExpiresMs = 0L;
            }
        }

        int targetFinalLevel;
        if (activePreview != null) {
            targetFinalLevel = activePreview;
        } else if (!cfg.autoBrightnessEnabled && rollback.active && manualPsOverrideLevel != null) {
            targetFinalLevel = manualPsOverrideLevel;
        } else {
            targetFinalLevel = Math.max(1, Math.min(10, baseLevel + appliedOffset));
        }

        // Write brightness smoothly (1/10 step at a time unless HDMI source is switching, previewing, or rampStepSeconds == 0)
        boolean fixedSpecialMode = (brtMode != null && (brtMode == 15 || brtMode == 22));
        boolean shouldControlBrt = cfg.autoBrightnessEnabled || rollback.active || immediate || activePreview != null;
        boolean rampingNow = false;
        if (!inWakeGrace && shouldControlBrt && !fixedSpecialMode) {
            if (hwBrt == null) {
                if (bridge.setBrightnessLevel(targetFinalLevel)) {
                    hwBrt = targetFinalLevel;
                    lastRampStepMs = nowElapsed;
                }
            } else if (hwBrt != targetFinalLevel) {
                if (sourceJustSwitched || activePreview != null || cfg.rampStepSeconds <= 0) {
                    if (bridge.setBrightnessLevel(targetFinalLevel)) {
                        logEvent(String.format(Locale.ROOT,
                                "Яркость %d → %d/10 (база %d%s, свет %.1f lx)",
                                hwBrt, targetFinalLevel, baseLevel,
                                appliedOffset != 0 ? (appliedOffset > 0 ? " +" + appliedOffset + " PS" : " " + appliedOffset + " PS") : "",
                                Math.max(0.0, smoothedLux)));
                        hwBrt = targetFinalLevel;
                        lastRampStepMs = nowElapsed;
                    }
                } else {
                    long stepIntervalMs = cfg.rampStepSeconds * 1000L;
                    if ((nowElapsed - lastRampStepMs) >= stepIntervalMs) {
                        int nextStep = hwBrt + (targetFinalLevel > hwBrt ? 1 : -1);
                        if (bridge.setBrightnessLevel(nextStep)) {
                            logEvent(String.format(Locale.ROOT,
                                    "Плавный шаг яркости: %d → %d/10 (цель %d/10, свет %.1f lx)",
                                    hwBrt, nextStep, targetFinalLevel, Math.max(0.0, smoothedLux)));
                            hwBrt = nextStep;
                            lastRampStepMs = nowElapsed;
                        }
                    }
                    rampingNow = (hwBrt != targetFinalLevel);
                }
            }
        }

        // 5. Publish live status snapshot for Web / TV UI
        JSONObject st = new JSONObject();
        st.put("asleep", false);
        st.put("calibrating", false);
        st.put("ramping", rampingNow);
        st.put("ip", JmgoBridge.getLocalIpAddress(ctx));
        st.put("rawLux", rawLux >= 0 ? Math.round(rawLux * 100.0) / 100.0 : JSONObject.NULL);
        st.put("reflectedLux", rawLux >= 0 ? Math.round(reflectedLux * 100.0) / 100.0 : 0.0);
        st.put("effectiveLux", smoothedLux >= 0 ? smoothedLux : JSONObject.NULL);
        st.put("baseBrightness", baseLevel);
        st.put("psOffsetApplied", appliedOffset);
        st.put("targetBrightness", targetFinalLevel);
        st.put("currentBrightness", hwBrt != null ? hwBrt : JSONObject.NULL);
        st.put("brightnessMode", brtMode != null ? brtMode : -1);
        st.put("laserRgb", bridge.readLaserRgbSysfs());

        st.put("source", psActiveNow ? "ps5" : "gtv");
        st.put("realHdmi", realHdmi);
        st.put("simulateSource", sim);
        st.put("foregroundPackage", fgPkg);
        st.put("tvInputSource", tvSrc != null ? tvSrc : 0);
        st.put("hdmiSignal", hdmiSignal);

        st.put("pictureMode", curPm);
        st.put("pictureModeLabelRu", JmgoBridge.pictureModeLabel(curPm, true));
        st.put("pictureModeLabelEn", JmgoBridge.pictureModeLabel(curPm, false));
        st.put("isHdr", JmgoBridge.isHdrPictureMode(curPm));
        st.put("lowLatencyMode", curLl);

        JSONObject rb = new JSONObject();
        rb.put("active", rollback.active);
        rb.put("gtvSdrPictureMode", rollback.gtvSdrPictureMode);
        rb.put("gtvSdrLabelRu", JmgoBridge.pictureModeLabel(rollback.gtvSdrPictureMode, true));
        rb.put("gtvSdrLabelEn", JmgoBridge.pictureModeLabel(rollback.gtvSdrPictureMode, false));
        rb.put("gtvHdrPictureMode", rollback.gtvHdrPictureMode);
        rb.put("gtvLowLatency", rollback.gtvLowLatency);
        rb.put("gtvManualBrightness", rollback.gtvManualBrightness);
        st.put("rollback", rb);

        JSONObject perms = new JSONObject();
        perms.put("writeSecureSettings", JmgoBridge.hasWriteSecureSettings(ctx));
        perms.put("usageStats", JmgoBridge.hasUsageStatsPermission(ctx));
        st.put("permissions", perms);

        latestStatus = st;
    }

    private void handleSourceProfile(
            ConfigStore.Config cfg,
            boolean psActiveNow,
            int curPm,
            int curLl,
            Integer hwBrt,
            long nowElapsed
    ) {
        if (psActiveNow && cfg.psProfileEnabled) {
            if (!rollback.active) {
                // Entering PlayStation / HDMI: snapshot Google TV baseline first
                if (curPm >= 0) {
                    if (JmgoBridge.isHdrPictureMode(curPm)) rollback.gtvHdrPictureMode = curPm;
                    else rollback.gtvSdrPictureMode = curPm;
                }
                if (curLl >= 0) rollback.gtvLowLatency = curLl;
                if (hwBrt != null) rollback.gtvManualBrightness = hwBrt;
                rollback.active = true;
                store.saveRollback(rollback);
                forceImmediateEval = true;
                logEvent("Переход на PlayStation (HDMI): сохранены настройки Google TV ("
                        + JmgoBridge.pictureModeLabel(rollback.gtvSdrPictureMode, true)
                        + ", LowLatency=" + rollback.gtvLowLatency + ")");
            }

            // Keep target Picture Mode synchronized with SDR vs HDR10 signal on PS5
            if (!"keep".equalsIgnoreCase(cfg.psPicturePreset)) {
                boolean isHdr = JmgoBridge.isHdrPictureMode(curPm);
                int wantPm = JmgoBridge.presetToModeId(cfg.psPicturePreset, isHdr);
                if (wantPm >= 0 && curPm != wantPm) {
                    boolean ok = bridge.setPictureMode(ctx, wantPm);
                    logEvent("PS профиль → Режим изображения: "
                            + JmgoBridge.pictureModeLabel(wantPm, true) + (ok ? "" : " (нет прав WRITE_SECURE_SETTINGS)"));
                }
            }

            if (cfg.psLowLatencyMode >= 0 && curLl != cfg.psLowLatencyMode) {
                boolean ok = bridge.setLowLatencyMode(cfg.psLowLatencyMode);
                logEvent("PS профиль → Low Latency = " + cfg.psLowLatencyMode + (ok ? "" : " (ошибка вызова)"));
            }
        } else {
            if (rollback.active) {
                // Exiting PlayStation back to Google TV (or profile disabled): full rollback
                rollback.active = false;
                manualPsOverrideLevel = null;
                store.saveRollback(rollback);
                gtvReturnedAtMs = nowElapsed;
                forceImmediateEval = true;

                bridge.setLowLatencyMode(rollback.gtvLowLatency);
                int livePm = bridge.getPictureMode(ctx);
                int restorePm = JmgoBridge.isHdrPictureMode(livePm)
                        ? rollback.gtvHdrPictureMode
                        : rollback.gtvSdrPictureMode;
                bridge.setPictureMode(ctx, restorePm);

                // If auto-brightness is off, restore saved manual Google TV brightness immediately
                if (!cfg.autoBrightnessEnabled) {
                    bridge.setBrightnessLevel(rollback.gtvManualBrightness);
                }

                logEvent("Возврат в Google TV → откат: "
                        + JmgoBridge.pictureModeLabel(restorePm, true)
                        + ", LowLatency=" + rollback.gtvLowLatency);
            } else if ((nowElapsed - gtvReturnedAtMs) < 4500L) {
                // Re-assert rollback during HDMI teardown window if MediaTek delayed resetting PQ
                boolean isHdr = JmgoBridge.isHdrPictureMode(curPm);
                int wantPm = isHdr ? rollback.gtvHdrPictureMode : rollback.gtvSdrPictureMode;
                if (curPm >= 0 && curPm != wantPm) {
                    bridge.setPictureMode(ctx, wantPm);
                }
                if (curLl >= 0 && curLl != rollback.gtvLowLatency) {
                    bridge.setLowLatencyMode(rollback.gtvLowLatency);
                }
            } else {
                // Continuously track user's preferred Google TV settings while watching Google TV
                boolean dirty = false;
                if (curPm >= 0) {
                    if (JmgoBridge.isHdrPictureMode(curPm) && rollback.gtvHdrPictureMode != curPm) {
                        rollback.gtvHdrPictureMode = curPm;
                        dirty = true;
                    } else if (!JmgoBridge.isHdrPictureMode(curPm) && rollback.gtvSdrPictureMode != curPm) {
                        rollback.gtvSdrPictureMode = curPm;
                        dirty = true;
                    }
                }
                if (curLl >= 0 && rollback.gtvLowLatency != curLl) {
                    rollback.gtvLowLatency = curLl;
                    dirty = true;
                }
                if (hwBrt != null && !cfg.autoBrightnessEnabled && rollback.gtvManualBrightness != hwBrt) {
                    rollback.gtvManualBrightness = hwBrt;
                    dirty = true;
                }
                if (dirty) {
                    store.saveRollback(rollback);
                }
            }
        }
    }

    private static double evalLinearCont(List<ConfigStore.Checkpoint> cps, double lux) {
        if (lux <= cps.get(0).lux) return cps.get(0).level;
        if (lux >= cps.get(cps.size() - 1).lux) return cps.get(cps.size() - 1).level;
        for (int i = 0; i < cps.size() - 1; i++) {
            ConfigStore.Checkpoint a = cps.get(i);
            ConfigStore.Checkpoint b = cps.get(i + 1);
            if (lux >= a.lux && lux <= b.lux) {
                double span = Math.max(0.001, b.lux - a.lux);
                return a.level + (lux - a.lux) / span * (b.level - a.level);
            }
        }
        return cps.get(0).level;
    }

    private static int evalCurve(ConfigStore.Config cfg, double lux, Integer prevLevel, boolean immediate) {
        List<ConfigStore.Checkpoint> cps = cfg.checkpoints;
        if (cps == null || cps.isEmpty()) return 5;

        if ("linear".equals(cfg.interpolationMode)) {
            double cont = evalLinearCont(cps, lux);
            if (!immediate && prevLevel != null) {
                double halfBand = Math.max(0.0, cfg.hysteresisLux * 0.5);
                if (cont > prevLevel) {
                    double shifted = evalLinearCont(cps, Math.max(0.0, lux - halfBand));
                    if (shifted - prevLevel < 0.65) return prevLevel;
                } else if (cont < prevLevel) {
                    double shifted = evalLinearCont(cps, lux + halfBand);
                    if (prevLevel - shifted < 0.65) return prevLevel;
                }
            }
            return Math.max(1, Math.min(10, (int) Math.round(cont)));
        }

        // Step mode with symmetric hysteresis deadband around checkpoint thresholds
        int rawIdx = 0;
        for (int i = 0; i < cps.size(); i++) {
            if (lux >= cps.get(i).lux) rawIdx = i;
        }
        int rawLevel = cps.get(rawIdx).level;
        if (immediate || prevLevel == null || cfg.hysteresisLux <= 0.0 || rawLevel == prevLevel) {
            return rawLevel;
        }

        double halfBand = cfg.hysteresisLux * 0.5;
        if (rawLevel > prevLevel) {
            // Require crossing above the threshold for the brighter checkpoint by +halfBand
            double neededLux = cps.get(rawIdx).lux + halfBand;
            if (lux < neededLux) {
                // Find highest checkpoint that DOES satisfy +halfBand
                int best = prevLevel;
                for (ConfigStore.Checkpoint cp : cps) {
                    if (cp.level > prevLevel && lux >= cp.lux + halfBand) {
                        best = cp.level;
                    }
                }
                return best;
            }
            return rawLevel;
        } else {
            // Going dimmer: find threshold where prevLevel started, require dropping below (threshold - halfBand)
            double prevStartLux = cps.get(0).lux;
            for (ConfigStore.Checkpoint cp : cps) {
                if (cp.level >= prevLevel) {
                    prevStartLux = cp.lux;
                    break;
                }
            }
            if (lux > Math.max(0.0, prevStartLux - halfBand)) {
                return prevLevel;
            }
            return rawLevel;
        }
    }
}
