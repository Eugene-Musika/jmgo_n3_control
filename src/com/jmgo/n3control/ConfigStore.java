package com.jmgo.n3control;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Persistent configuration and rollback state store for JMGO N3 Control.
 */
public final class ConfigStore {
    private static final String PREF_NAME = "n3_control_prefs";

    public static final class Checkpoint {
        public final double lux;
        public final int level;
        public final boolean manual;

        public Checkpoint(double lux, int level) {
            this(lux, level, false);
        }

        public Checkpoint(double lux, int level, boolean manual) {
            this.lux = Math.max(0.0, Math.round(lux * 10.0) / 10.0);
            this.level = Math.max(1, Math.min(10, level));
            this.manual = manual;
        }
    }

    public static final class Config {
        public String language = LocaleHelper.AUTO;
        public boolean lanAccessEnabled = true;
        public boolean autoBrightnessEnabled = true;
        public String interpolationMode = "step"; // "step" or "linear"
        public double hysteresisLux = 3.5;
        public int smoothingSeconds = 12;
        public int rampStepSeconds = 4; // 0 = instant, 1..15 = seconds per 1/10 brightness step
        public double reflectionMaxLux = 1.5;
        public List<Checkpoint> checkpoints = defaultCheckpoints();

        public boolean psProfileEnabled = true;
        public String psSourceFilter = "any_hdmi"; // "any_hdmi" or "hdmi2_only"
        public int psBrightnessOffset = 2;
        public String psPicturePreset = "dynamic"; // "dynamic", "vivid", "standard", "movie", "soft", "office", "keep"
        public int psLowLatencyMode = 1; // 1 = Low Latency, 0 = Off, 2 = Ultra-low, -1 = Keep
    }

    public static final class RollbackState {
        public boolean active = false;
        public int gtvSdrPictureMode = 9;  // Movie (SDR)
        public int gtvHdrPictureMode = 19; // Movie (HDR10)
        public int gtvLowLatency = 0;      // Off
        public int gtvManualBrightness = 5;
    }

    public static final class KeystoneSnapshot {
        public int[] trapezoid;
        public int[] zoomMove;
        public boolean ultraActive = false;
    }

    private final SharedPreferences prefs;

    public ConfigStore(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static List<Checkpoint> defaultCheckpoints() {
        List<Checkpoint> list = new ArrayList<>();
        list.add(new Checkpoint(0.0, 2, false));
        list.add(new Checkpoint(2.0, 4, false));
        list.add(new Checkpoint(5.0, 5, false));
        list.add(new Checkpoint(15.0, 7, false));
        list.add(new Checkpoint(40.0, 9, false));
        list.add(new Checkpoint(80.0, 10, false));
        return list;
    }

    private static double logLux(double lux) {
        return Math.log(1.0 + Math.max(0.0, lux) / 6.0);
    }

    private static double refCurve(double lux) {
        return 2.0 + 3.05 * logLux(lux);
    }

    /**
     * Pins (roomLux -> desiredLevel) as a manual checkpoint and recalculates all automatic (manual == false)
     * checkpoints smoothly in perceptual log-lux space without modifying any other manual checkpoints.
     */
    public synchronized Config recalculateCurveForRoomLight(double roomLux, int desiredLevel) {
        Config cfg = loadConfig();
        double anchorLux = Math.max(0.0, Math.round(roomLux * 10.0) / 10.0);
        int anchorLevel = clampInt(desiredLevel, 1, 10);

        List<Checkpoint> work = new ArrayList<>();
        boolean mergedAnchor = false;
        for (Checkpoint cp : cfg.checkpoints) {
            if (!mergedAnchor && Math.abs(cp.lux - anchorLux) <= 2.2) {
                work.add(new Checkpoint(anchorLux, anchorLevel, true));
                mergedAnchor = true;
            } else {
                work.add(cp);
            }
        }
        if (!mergedAnchor) {
            work.add(new Checkpoint(anchorLux, anchorLevel, true));
        }
        Collections.sort(work, Comparator.comparingDouble(a -> a.lux));

        List<Checkpoint> manuals = new ArrayList<>();
        for (Checkpoint cp : work) {
            if (cp.manual) manuals.add(cp);
        }

        List<Checkpoint> out = new ArrayList<>(work.size());
        for (Checkpoint cp : work) {
            if (cp.manual || manuals.isEmpty()) {
                out.add(cp);
                continue;
            }
            double l = cp.lux;
            double ul = logLux(l);
            double est;

            Checkpoint firstM = manuals.get(0);
            Checkpoint lastM = manuals.get(manuals.size() - 1);

            if (l <= firstM.lux) {
                double u1 = logLux(firstM.lux);
                if (u1 <= 0.05) {
                    est = firstM.level;
                } else {
                    double baseDrop = refCurve(firstM.lux) - refCurve(0.0);
                    double darkTarget = Math.max(1.0, Math.min(firstM.level, firstM.level - baseDrop));
                    est = darkTarget + (firstM.level - darkTarget) * (ul / u1);
                }
            } else if (l >= lastM.lux) {
                double uk = logLux(lastM.lux);
                double rise = 3.05 * (ul - uk);
                est = Math.max(lastM.level, Math.min(10.0, lastM.level + rise));
            } else {
                Checkpoint left = firstM;
                Checkpoint right = lastM;
                for (int i = 0; i < manuals.size() - 1; i++) {
                    Checkpoint a = manuals.get(i);
                    Checkpoint b = manuals.get(i + 1);
                    if (l >= a.lux && l <= b.lux) {
                        left = a;
                        right = b;
                        break;
                    }
                }
                double ua = logLux(left.lux);
                double ub = logLux(right.lux);
                double t = (ub - ua) > 1e-6 ? (ul - ua) / (ub - ua) : 0.0;
                est = left.level + t * (right.level - left.level);
            }
            int newLevel = clampInt((int) Math.round(est), 1, 10);
            out.add(new Checkpoint(cp.lux, newLevel, false));
        }

        Collections.sort(out, Comparator.comparingDouble(a -> a.lux));
        cfg.checkpoints = out;
        saveConfig(cfg);
        return cfg;
    }

    public synchronized Config loadConfig() {
        Config c = new Config();
        String raw = prefs.getString("config_json", null);
        if (raw == null || raw.isEmpty()) return c;
        try {
            return parseConfigJson(new JSONObject(raw), c);
        } catch (Throwable t) {
            return c;
        }
    }

    public synchronized Config updateFromJson(JSONObject in) {
        Config base = loadConfig();
        Config updated = parseConfigJson(in, base);
        if (in.has("language")) {
            SharedPreferences.Editor edit = prefs.edit().putString("config_json", toJson(updated).toString());
            if (!edit.commit()) {
                saveConfig(base);
                throw new UncheckedIOException(new IOException("Could not save the language setting"));
            }
        } else {
            saveConfig(updated);
        }
        return updated;
    }

    public synchronized void saveConfig(Config c) {
        try {
            prefs.edit().putString("config_json", toJson(c).toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static Config parseConfigJson(JSONObject j, Config base) {
        Config c = new Config();
        String language = j.optString("language", base.language);
        if (LocaleHelper.AUTO.equals(language) || LocaleHelper.isSupported(language)) {
            c.language = language;
        } else {
            Log.w("N3Control", "Unsupported language setting; using automatic language");
        }
        c.lanAccessEnabled = j.optBoolean("lanAccessEnabled", base.lanAccessEnabled);
        c.autoBrightnessEnabled = j.optBoolean("autoBrightnessEnabled", base.autoBrightnessEnabled);
        String mode = j.optString("interpolationMode", base.interpolationMode);
        c.interpolationMode = "linear".equals(mode) ? "linear" : "step";
        c.hysteresisLux = clampDouble(j.optDouble("hysteresisLux", base.hysteresisLux), 0.0, 50.0);
        c.smoothingSeconds = clampInt(j.optInt("smoothingSeconds", base.smoothingSeconds), 2, 60);
        c.rampStepSeconds = clampInt(j.optInt("rampStepSeconds", base.rampStepSeconds), 0, 20);
        c.reflectionMaxLux = clampDouble(j.optDouble("reflectionMaxLux", base.reflectionMaxLux), 0.0, 100.0);

        JSONArray arr = j.optJSONArray("checkpoints");
        if (arr != null && arr.length() > 0) {
            List<Checkpoint> parsed = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                double lx = item.optDouble("lux", -1);
                int lv = item.optInt("level", -1);
                boolean man = item.optBoolean("manual", false);
                if (lx >= 0 && lv >= 1 && lv <= 10) {
                    parsed.add(new Checkpoint(lx, lv, man));
                }
            }
            if (!parsed.isEmpty()) {
                Collections.sort(parsed, Comparator.comparingDouble(a -> a.lux));
                c.checkpoints = parsed;
            } else {
                c.checkpoints = base.checkpoints;
            }
        } else {
            c.checkpoints = base.checkpoints;
        }

        c.psProfileEnabled = j.optBoolean("psProfileEnabled", base.psProfileEnabled);
        String sf = j.optString("psSourceFilter", base.psSourceFilter);
        c.psSourceFilter = "hdmi2_only".equals(sf) ? "hdmi2_only" : "any_hdmi";
        c.psBrightnessOffset = clampInt(j.optInt("psBrightnessOffset", base.psBrightnessOffset), -5, 5);
        c.psPicturePreset = j.optString("psPicturePreset", base.psPicturePreset);
        c.psLowLatencyMode = clampInt(j.optInt("psLowLatencyMode", base.psLowLatencyMode), -1, 2);
        return c;
    }

    public static JSONObject toJson(Config c) {
        JSONObject j = new JSONObject();
        try {
            j.put("language", c.language);
            j.put("lanAccessEnabled", c.lanAccessEnabled);
            j.put("autoBrightnessEnabled", c.autoBrightnessEnabled);
            j.put("interpolationMode", c.interpolationMode);
            j.put("hysteresisLux", c.hysteresisLux);
            j.put("smoothingSeconds", c.smoothingSeconds);
            j.put("rampStepSeconds", c.rampStepSeconds);
            j.put("reflectionMaxLux", c.reflectionMaxLux);
            JSONArray arr = new JSONArray();
            for (Checkpoint cp : c.checkpoints) {
                JSONObject o = new JSONObject();
                o.put("lux", cp.lux);
                o.put("level", cp.level);
                o.put("manual", cp.manual);
                arr.put(o);
            }
            j.put("checkpoints", arr);
            j.put("psProfileEnabled", c.psProfileEnabled);
            j.put("psSourceFilter", c.psSourceFilter);
            j.put("psBrightnessOffset", c.psBrightnessOffset);
            j.put("psPicturePreset", c.psPicturePreset);
            j.put("psLowLatencyMode", c.psLowLatencyMode);
        } catch (Throwable ignored) {}
        return j;
    }

    public synchronized RollbackState loadRollback() {
        RollbackState r = new RollbackState();
        r.active = prefs.getBoolean("rb_active", false);
        r.gtvSdrPictureMode = prefs.getInt("rb_sdr_pm", 9);
        r.gtvHdrPictureMode = prefs.getInt("rb_hdr_pm", 19);
        r.gtvLowLatency = prefs.getInt("rb_low_latency", 0);
        r.gtvManualBrightness = prefs.getInt("rb_manual_brt", 5);
        return r;
    }

    public synchronized void saveRollback(RollbackState r) {
        prefs.edit()
                .putBoolean("rb_active", r.active)
                .putInt("rb_sdr_pm", r.gtvSdrPictureMode)
                .putInt("rb_hdr_pm", r.gtvHdrPictureMode)
                .putInt("rb_low_latency", r.gtvLowLatency)
                .putInt("rb_manual_brt", r.gtvManualBrightness)
                .apply();
    }

    public synchronized KeystoneSnapshot loadKeystoneSnapshot() {
        KeystoneSnapshot ks = new KeystoneSnapshot();
        ks.trapezoid = decodeIntCsv(prefs.getString("ks_trap", null), 8);
        ks.zoomMove = decodeIntCsv(prefs.getString("ks_zoom", null), 6);
        ks.ultraActive = prefs.getBoolean("ks_ultra_active", false);
        return ks;
    }

    public synchronized void saveKeystoneSnapshot(KeystoneSnapshot ks) {
        prefs.edit()
                .putString("ks_trap", encodeIntCsv(ks.trapezoid))
                .putString("ks_zoom", encodeIntCsv(ks.zoomMove))
                .putBoolean("ks_ultra_active", ks.ultraActive)
                .apply();
    }

    private static String encodeIntCsv(int[] arr) {
        if (arr == null || arr.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(arr[i]);
        }
        return sb.toString();
    }

    private static int[] decodeIntCsv(String raw, int minLen) {
        if (raw == null || raw.isEmpty()) return null;
        String[] parts = raw.split(",");
        if (parts.length < minLen) return null;
        int[] out = new int[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                out[i] = Integer.parseInt(parts[i].trim());
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clampDouble(double v, double min, double max) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return min;
        return Math.max(min, Math.min(max, Math.round(v * 100.0) / 100.0));
    }
}
