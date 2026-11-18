package com.jmgo.n3control;

import android.content.Context;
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

    // Calibration state
    private volatile boolean calibrating = false;
    private volatile String calibrationStep = "";

    // Live telemetry
    private final ArrayDeque<Double> luxWindow = new ArrayDeque<>();
    private final ArrayDeque<String> eventLog = new ArrayDeque<>();
    private volatile JSONObject latestStatus = new JSONObject();

    private Integer currentAutoBaseLevel = null;
    private long lastAutoChangeMs = 0L;
    private boolean wasAsleep = false;
    private long awakeSinceMs = 0L;
    private long gtvReturnedAtMs = 0L;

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

    public JSONObject getStatusJson() {
        JSONObject snap = latestStatus;
        try {
            JSONObject out = new JSONObject(snap.toString());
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
        config = store.updateFromJson(json);
        forceImmediateEval = true;
        logEvent("Конфигурация обновлена");
        notifyAll();
        return config;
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
        calibrationStep = "Подготовка (яркость 1/10)…";
        Thread t = new Thread(this::runCalibration, "jmgo-als-calib");
        t.setDaemon(true);
        t.start();
        return true;
    }

    private void runCalibration() {
        logEvent("Старт автокалибровки засветки экрана (8 сек)…");
        Integer origLevel = bridge.getBrightnessLevel();
        try {
            calibrationStep = "Замер на минимальной яркости 1/10…";
            bridge.setBrightnessLevel(1);
            Thread.sleep(4000L);
            Float l1 = bridge.readAmbientLux();
            Float l1b = bridge.readAmbientLux();
            double lowLux = averageNonNull(l1, l1b);

            calibrationStep = "Замер на максимальной яркости 10/10…";
            bridge.setBrightnessLevel(10);
            Thread.sleep(4000L);
            Float h1 = bridge.readAmbientLux();
            Float h1b = bridge.readAmbientLux();
            double highLux = averageNonNull(h1, h1b);

            if (origLevel != null) {
                bridge.setBrightnessLevel(origLevel);
            }
            if (lowLux >= 0 && highLux >= 0) {
                double diff = Math.max(0.0, Math.round((highLux - lowLux) * 10.0) / 10.0);
                synchronized (this) {
                    JSONObject patch = new JSONObject();
                    patch.put("reflectionMaxLux", diff);
                    config = store.updateFromJson(patch);
                    luxWindow.clear();
                    forceImmediateEval = true;
                    notifyAll();
                }
                logEvent(String.format(Locale.ROOT,
                        "Калибровка завершена: 1/10=%.1f lx, 10/10=%.1f lx → засветка=%.1f lx",
                        lowLux, highLux, diff));
            } else {
                logEvent("Ошибка калибровки: датчик света не ответил");
            }
        } catch (Throwable e) {
            if (origLevel != null) bridge.setBrightnessLevel(origLevel);
            logEvent("Калибровка прервана: " + e.getMessage());
        } finally {
            calibrationStep = "";
            calibrating = false;
        }
    }

    private static double averageNonNull(Float a, Float b) {
        if (a != null && b != null) return (a + b) / 2.0;
        if (a != null) return a;
        if (b != null) return b;
        return -1.0;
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
            int maxSamples = Math.max(1, cfg.smoothingSeconds / 2);
            luxWindow.addLast(instantEffectiveLux);
            while (luxWindow.size() > maxSamples) luxWindow.removeFirst();
            List<Double> sorted = new ArrayList<>(luxWindow);
            Collections.sort(sorted);
            int mid = sorted.size() / 2;
            smoothedLux = (sorted.size() % 2 == 1)
                    ? sorted.get(mid)
                    : (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
            smoothedLux = Math.round(smoothedLux * 100.0) / 100.0;
        }

        boolean immediate = forceImmediateEval;
        forceImmediateEval = false;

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
        int targetFinalLevel = Math.max(1, Math.min(10, baseLevel + appliedOffset));

        // Write brightness if needed (do not fight Boost mode 15 or white screen 22 unless auto/PS profile wants 1..10)
        boolean fixedSpecialMode = (brtMode != null && (brtMode == 15 || brtMode == 22));
        boolean shouldControlBrt = cfg.autoBrightnessEnabled || rollback.active || immediate;
        if (!inWakeGrace && shouldControlBrt && !fixedSpecialMode) {
            if (hwBrt == null || hwBrt != targetFinalLevel) {
                if (bridge.setBrightnessLevel(targetFinalLevel)) {
                    logEvent(String.format(Locale.ROOT,
                            "Яркость %s → %d/10 (база %d%s, свет %.1f lx)",
                            hwBrt == null ? "?" : String.valueOf(hwBrt),
                            targetFinalLevel,
                            baseLevel,
                            appliedOffset != 0 ? (appliedOffset > 0 ? " +" + appliedOffset + " PS" : " " + appliedOffset + " PS") : "",
                            Math.max(0.0, smoothedLux)));
                    hwBrt = targetFinalLevel;
                }
            }
        }

        // 5. Publish live status snapshot for Web / TV UI
        JSONObject st = new JSONObject();
        st.put("asleep", false);
        st.put("calibrating", false);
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

    private static int evalCurve(ConfigStore.Config cfg, double lux, Integer prevLevel, boolean immediate) {
        List<ConfigStore.Checkpoint> cps = cfg.checkpoints;
        if (cps == null || cps.isEmpty()) return 5;

        if ("linear".equals(cfg.interpolationMode)) {
            double cont;
            if (lux <= cps.get(0).lux) {
                cont = cps.get(0).level;
            } else if (lux >= cps.get(cps.size() - 1).lux) {
                cont = cps.get(cps.size() - 1).level;
            } else {
                cont = cps.get(0).level;
                for (int i = 0; i < cps.size() - 1; i++) {
                    ConfigStore.Checkpoint a = cps.get(i);
                    ConfigStore.Checkpoint b = cps.get(i + 1);
                    if (lux >= a.lux && lux <= b.lux) {
                        double span = Math.max(0.001, b.lux - a.lux);
                        cont = a.level + (lux - a.lux) / span * (b.level - a.level);
                        break;
                    }
                }
            }
            if (!immediate && prevLevel != null && Math.abs(cont - prevLevel) < 0.65) {
                return prevLevel;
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
