package com.jmgo.n3control;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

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

        public Checkpoint(double lux, int level) {
            this.lux = Math.max(0.0, Math.round(lux * 10.0) / 10.0);
            this.level = Math.max(1, Math.min(10, level));
        }
    }

    public static final class Config {
        public boolean autoBrightnessEnabled = true;
        public String interpolationMode = "step"; // "step" or "linear"
        public double hysteresisLux = 1.0;
        public int smoothingSeconds = 10;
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

    private final SharedPreferences prefs;

    public ConfigStore(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static List<Checkpoint> defaultCheckpoints() {
        List<Checkpoint> list = new ArrayList<>();
        list.add(new Checkpoint(0.0, 2));
        list.add(new Checkpoint(2.0, 4));
        list.add(new Checkpoint(5.0, 5));
        list.add(new Checkpoint(15.0, 7));
        list.add(new Checkpoint(40.0, 9));
        list.add(new Checkpoint(80.0, 10));
        return list;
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
        saveConfig(updated);
        return updated;
    }

    public synchronized void saveConfig(Config c) {
        try {
            prefs.edit().putString("config_json", toJson(c).toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static Config parseConfigJson(JSONObject j, Config base) {
        Config c = new Config();
        c.autoBrightnessEnabled = j.optBoolean("autoBrightnessEnabled", base.autoBrightnessEnabled);
        String mode = j.optString("interpolationMode", base.interpolationMode);
        c.interpolationMode = "linear".equals(mode) ? "linear" : "step";
        c.hysteresisLux = clampDouble(j.optDouble("hysteresisLux", base.hysteresisLux), 0.0, 50.0);
        c.smoothingSeconds = clampInt(j.optInt("smoothingSeconds", base.smoothingSeconds), 2, 60);
        c.reflectionMaxLux = clampDouble(j.optDouble("reflectionMaxLux", base.reflectionMaxLux), 0.0, 100.0);

        JSONArray arr = j.optJSONArray("checkpoints");
        if (arr != null && arr.length() > 0) {
            List<Checkpoint> parsed = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                double lx = item.optDouble("lux", -1);
                int lv = item.optInt("level", -1);
                if (lx >= 0 && lv >= 1 && lv <= 10) {
                    parsed.add(new Checkpoint(lx, lv));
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
            j.put("autoBrightnessEnabled", c.autoBrightnessEnabled);
            j.put("interpolationMode", c.interpolationMode);
            j.put("hysteresisLux", c.hysteresisLux);
            j.put("smoothingSeconds", c.smoothingSeconds);
            j.put("reflectionMaxLux", c.reflectionMaxLux);
            JSONArray arr = new JSONArray();
            for (Checkpoint cp : c.checkpoints) {
                JSONObject o = new JSONObject();
                o.put("lux", cp.lux);
                o.put("level", cp.level);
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

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clampDouble(double v, double min, double max) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return min;
        return Math.max(min, Math.min(max, Math.round(v * 100.0) / 100.0));
    }
}
