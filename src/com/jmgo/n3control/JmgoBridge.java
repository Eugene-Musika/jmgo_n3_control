package com.jmgo.n3control;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.Locale;

/**
 * Hardware and middleware bridge for JMGO N3 4K (K970AN / lonavla):
 * - Ambient Light Sensor GLS6152C via Binder "autobrightness.server" (code 3 -> float lux)
 * - Laser Brightness (1..10) via Binder "jmgomiddle-01" -> DLP manager (0x200)
 * - Picture Mode & Low Latency via Settings.Global + "jmgomiddle-01" -> TV Setting Service
 * - Active input source detection (Google TV vs PlayStation HDMI) via UsageStats + TV services
 */
public final class JmgoBridge {
    private static final String ALS_SVC = "autobrightness.server";
    private static final String ALS_DESC = "com.jmgo.autobrightnessaidl.IAutoBrightnessInterface";
    private static final int ALS_GET_LUX = 3;

    private static final String SYS_SVC = "jmgomiddle-01";
    private static final String SYS_DESC = "com.jmgo.middleware.service.IJmGOSystemService";
    private static final int SYS_GET_TV_SETTING = 1;
    private static final int SYS_GET_TV_INPUT_SRC = 3;
    private static final int SYS_GET_DLP = 5;

    private static final String DLP_DESC = "com.jmgo.middleware.dlp.IJmGODlpManagerService";
    private static final int DLP_SET = 1;
    private static final int DLP_GET = 2;
    private static final int DLP_SET_ARRAY = 5;
    private static final int DLP_GET_ARRAY = 6;
    public static final int IDX_BRIGHTNESS_MODE = 0x64;
    public static final int IDX_BRIGHTNESS_RGB = 0x6d;
    public static final int IDX_TRAPEZOID_COORD = 0xa8;
    public static final int IDX_ZOOM_AND_MOVE = 0xf9;
    public static final int IDX_BRIGHTNESS = 0x200;

    private static final String TV_SET_DESC = "com.jmgo.middleware.tv.IJmGOTvSettingService";
    private static final int TV_SET_TX_SET = 1;
    private static final int TV_SET_TX_GET = 2;
    public static final int TV_FUNC_SET_PICTURE_MODE = 0x0e;
    public static final int TV_FUNC_SET_GAME_MODE = 0x27;
    public static final int TV_FUNC_GET_INPUT_SOURCE = 0x3ea;
    public static final int TV_FUNC_GET_PICTURE_MODE = 0x3f6;
    public static final int TV_FUNC_GET_GAME_MODE = 0x40f;

    private static final String TV_SRC_DESC = "com.jmgo.middleware.tv.IJmGOTvInputSrcService";
    private static final int TV_SRC_TX_GET_IPTS_RSLT = 1;

    private static final String[] AUTO_BACKLIGHT_KEYS = {
            "key_picture_mode_energy_saving_auto_backlight",
            "key_picture_mode_game_auto_backlight",
            "key_picture_mode_movie_auto_backlight",
            "key_picture_mode_others_auto_backlight",
            "key_picture_mode_sport_auto_backlight",
            "key_picture_mode_standard_auto_backlight",
            "key_picture_mode_user_auto_backlight",
            "key_picture_mode_vivid_auto_backlight"
    };

    // Normalized lumen output fractions for levels 1..10 from configs-K970AN-hw-16.xml
    private static final double[] LUMEN_CURVE = {
            0.307, 0.387, 0.461, 0.532, 0.620, 0.687, 0.770, 0.841, 0.920, 1.000
    };

    private volatile IBinder sysBinder;
    private volatile IBinder alsBinder;
    private IBinder dlpBinder;
    private IBinder tvSetBinder;
    private IBinder tvSrcBinder;
    private long lastBindAttemptMs = 0L;

    private long lastUsageQueryMs = 0;
    private String lastForegroundPkg = "";

    private final ServiceConnection sysConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            synchronized (JmgoBridge.this) {
                sysBinder = service;
                dlpBinder = null;
                tvSetBinder = null;
                tvSrcBinder = null;
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (JmgoBridge.this) {
                sysBinder = null;
                dlpBinder = null;
                tvSetBinder = null;
                tvSrcBinder = null;
            }
        }
    };

    private final ServiceConnection alsConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            synchronized (JmgoBridge.this) {
                alsBinder = service;
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (JmgoBridge.this) {
                alsBinder = null;
            }
        }
    };

    public synchronized void ensureBound(Context ctx) {
        Context app = ctx.getApplicationContext();
        boolean needSys = (sysBinder == null || !sysBinder.isBinderAlive());
        boolean needAls = (alsBinder == null || !alsBinder.isBinderAlive());
        if (!needSys && !needAls) return;

        long now = SystemClock.elapsedRealtime();
        if (now - lastBindAttemptMs < 2500L) return;
        lastBindAttemptMs = now;

        if (needSys) {
            try {
                Intent iSys = new Intent("action.jmgo.middleware.service");
                iSys.setClassName("com.jmgo.hippo", "com.jmgo.middleware.service.LocalService");
                app.bindService(iSys, sysConn, Context.BIND_AUTO_CREATE);
            } catch (Throwable ignored) {}
        }
        if (needAls) {
            try {
                Intent iAls = new Intent("com.jmgo.autobrightness.core.service");
                iAls.setClassName("com.jmgo.autobrightness", "com.jmgo.autobrightness.core.AutoBrightnessService");
                app.bindService(iAls, alsConn, Context.BIND_AUTO_CREATE);
            } catch (Throwable ignored) {}
        }
    }

    private IBinder subService(int txCode) {
        IBinder sys = this.sysBinder;
        if (sys == null || !sys.isBinderAlive()) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SYS_DESC);
            sys.transact(txCode, data, reply, 0);
            reply.readException();
            return reply.readStrongBinder();
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private synchronized IBinder als() {
        if (alsBinder != null && alsBinder.isBinderAlive()) return alsBinder;
        return null;
    }

    private synchronized IBinder dlp() {
        if (dlpBinder != null && dlpBinder.isBinderAlive()) return dlpBinder;
        dlpBinder = subService(SYS_GET_DLP);
        return dlpBinder;
    }

    private synchronized IBinder tvSet() {
        if (tvSetBinder != null && tvSetBinder.isBinderAlive()) return tvSetBinder;
        tvSetBinder = subService(SYS_GET_TV_SETTING);
        return tvSetBinder;
    }

    private synchronized IBinder tvSrc() {
        if (tvSrcBinder != null && tvSrcBinder.isBinderAlive()) return tvSrcBinder;
        tvSrcBinder = subService(SYS_GET_TV_INPUT_SRC);
        return tvSrcBinder;
    }

    public static String getProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String val = (String) sp.getMethod("get", String.class).invoke(null, key);
            return val == null ? "" : val.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    public boolean isProjectorAsleep(Context ctx) {
        if ("1".equals(getProp("sys.jmgo.sleep"))) return true;
        String ps = getProp("jmgo.system.power.state");
        if (!ps.isEmpty() && !"0".equals(ps)) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && !pm.isInteractive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Reads calibrated ambient illuminance in lux from GLS6152C via autobrightness.server. */
    public Float readAmbientLux() {
        IBinder b = als();
        if (b == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(ALS_DESC);
            b.transact(ALS_GET_LUX, data, reply, 0);
            reply.readException();
            float lux = reply.readFloat();
            if (Float.isNaN(lux) || lux < -1.0f) return null;
            return Math.max(0.0f, Math.round(lux * 100f) / 100f);
        } catch (Throwable t) {
            synchronized (this) { alsBinder = null; }
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** Estimates screen self-reflection lux at given brightness level 1..10. */
    public static double estimateReflectedLux(int level, double reflectionMaxLux) {
        if (reflectionMaxLux <= 0) return 0.0;
        int idx = Math.max(1, Math.min(10, level)) - 1;
        return Math.max(0.0, reflectionMaxLux * LUMEN_CURVE[idx]);
    }

    public Integer dlpGetInt(int idx) {
        IBinder b = dlp();
        if (b == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DLP_DESC);
            data.writeInt(idx);
            b.transact(DLP_GET, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (Throwable t) {
            synchronized (this) { dlpBinder = null; }
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public boolean dlpSetInt(int idx, int value) {
        IBinder b = dlp();
        if (b == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DLP_DESC);
            data.writeInt(idx);
            data.writeInt(value);
            b.transact(DLP_SET, data, reply, 0);
            reply.readException();
            reply.readInt();
            return true;
        } catch (Throwable t) {
            synchronized (this) { dlpBinder = null; }
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static int levelToPct(int level) {
        int clamped = Math.max(1, Math.min(10, level));
        return Math.round((clamped - 1) * 100f / 9f);
    }

    public static int pctToLevel(int pct) {
        return Math.max(1, Math.min(10, Math.round(pct * 9f / 100f) + 1));
    }

    public Integer getBrightnessLevel() {
        Integer pct = dlpGetInt(IDX_BRIGHTNESS);
        if (pct == null || pct < 0) return null;
        return pctToLevel(pct);
    }

    public boolean setBrightnessLevel(int level) {
        int clamped = Math.max(1, Math.min(10, level));
        return dlpSetInt(IDX_BRIGHTNESS, levelToPct(clamped));
    }

    public Integer getBrightnessMode() {
        return dlpGetInt(IDX_BRIGHTNESS_MODE);
    }

    public int[] dlpGetArray(int idx) {
        IBinder b = dlp();
        if (b == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DLP_DESC);
            data.writeInt(idx);
            b.transact(DLP_GET_ARRAY, data, reply, 0);
            reply.readException();
            return reply.createIntArray();
        } catch (Throwable t) {
            synchronized (this) { dlpBinder = null; }
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public boolean dlpSetArray(int idx, int[] values) {
        if (values == null || values.length == 0) return false;
        IBinder b = dlp();
        if (b == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DLP_DESC);
            data.writeInt(idx);
            data.writeIntArray(values);
            b.transact(DLP_SET_ARRAY, data, reply, 0);
            reply.readException();
            return reply.readInt() >= 0;
        } catch (Throwable t) {
            synchronized (this) { dlpBinder = null; }
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public int[] getTrapezoidCorrection() {
        int[] a = dlpGetArray(IDX_TRAPEZOID_COORD);
        return (a != null && a.length >= 8 && a[2] > 0 && a[5] > 0) ? a : null;
    }

    public boolean setTrapezoidCorrection(int[] coords) {
        if (coords == null || coords.length < 8) return false;
        return dlpSetArray(IDX_TRAPEZOID_COORD, coords);
    }

    public int[] getZoomAndMove() {
        int[] a = dlpGetArray(IDX_ZOOM_AND_MOVE);
        return (a != null && a.length >= 6 && a[0] > 0) ? a : null;
    }

    public boolean setZoomAndMove(int[] zoom) {
        if (zoom == null || zoom.length < 6) return false;
        return dlpSetArray(IDX_ZOOM_AND_MOVE, zoom);
    }

    public static boolean isFlatTrapezoid(int[] c) {
        if (c == null || c.length < 8) return true;
        return c[0] == 0 && c[1] == 0 && c[3] == 0 && c[4] == 0
                && c[2] > 0 && c[5] > 0 && c[2] == c[6] && c[5] == c[7];
    }

    public static boolean isDefaultZoom(int[] z) {
        if (z == null || z.length < 6) return true;
        return z[0] == 100 && z[1] == 0 && z[2] == 0 && z[4] == 0 && z[5] == 0;
    }

    public String readLaserRgbSysfs() {
        int[] rgb = dlpGetArray(IDX_BRIGHTNESS_RGB);
        if (rgb != null && rgb.length >= 3) {
            return "R" + rgb[0] + " G" + rgb[1] + " B" + rgb[2];
        }
        return "";
    }

    public Integer tvSettingGet(int funcId, int def) {
        IBinder b = tvSet();
        if (b == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(TV_SET_DESC);
            data.writeInt(funcId);
            data.writeInt(def);
            b.transact(TV_SET_TX_GET, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (Throwable t) {
            synchronized (this) { tvSetBinder = null; }
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public boolean tvSettingSet(int funcId, int arg0, int arg1) {
        IBinder b = tvSet();
        if (b == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(TV_SET_DESC);
            data.writeInt(funcId);
            data.writeInt(arg0);
            data.writeInt(arg1);
            b.transact(TV_SET_TX_SET, data, reply, 0);
            reply.readException();
            return reply.readInt() != 0;
        } catch (Throwable t) {
            synchronized (this) { tvSetBinder = null; }
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public String getHdmiSignalInfo() {
        IBinder b = tvSrc();
        if (b == null) return "";
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(TV_SRC_DESC);
            b.transact(TV_SRC_TX_GET_IPTS_RSLT, data, reply, 0);
            reply.readException();
            String s = reply.readString();
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            synchronized (this) { tvSrcBinder = null; }
            return "";
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public int getPictureMode(Context ctx) {
        try {
            int val = Settings.Global.getInt(ctx.getContentResolver(), "picture_mode", -1);
            if (val >= 0) return val;
        } catch (Throwable ignored) {}
        Integer v = tvSettingGet(TV_FUNC_GET_PICTURE_MODE, -1);
        return v == null ? -1 : v;
    }

    public boolean setPictureMode(Context ctx, int mode) {
        if (mode < 0) return false;
        boolean okGlobal = false;
        try {
            okGlobal = Settings.Global.putInt(ctx.getContentResolver(), "picture_mode", mode);
        } catch (Throwable ignored) {}
        boolean okSvc = tvSettingSet(TV_FUNC_SET_PICTURE_MODE, mode, 1);
        return okGlobal || okSvc;
    }

    public int getLowLatencyMode() {
        Integer v = tvSettingGet(TV_FUNC_GET_GAME_MODE, -1);
        return (v != null && v >= 0) ? v : 0;
    }

    public boolean setLowLatencyMode(int level) {
        if (level < 0) return false;
        return tvSettingSet(TV_FUNC_SET_GAME_MODE, level, 0);
    }

    public void ensureStockAutoBrightnessOff(Context ctx) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            for (String key : AUTO_BACKLIGHT_KEYS) {
                if (Settings.Global.getInt(cr, key, 0) != 0) {
                    Settings.Global.putInt(cr, key, 0);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static boolean hasWriteSecureSettings(Context ctx) {
        try {
            return ctx.checkCallingOrSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasUsageStatsPermission(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isTransientOverlayComponent(String pkg, String cls) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.equals("com.jmgo.n3control") && cls != null) {
            if (cls.endsWith("QuickPanelActivity") || cls.endsWith("CalibrationActivity")) {
                return true;
            }
        }
        return pkg.equals("com.android.systemui")
                || pkg.equals("com.android.tv.settings")
                || pkg.equals("com.jmgo.android.tv.globalkeyoverlay")
                || pkg.equals("com.jmgo.hippo")
                || pkg.equals("com.jmgo.jmgotemp")
                || pkg.equals("com.google.android.apps.tv.dreamx")
                || pkg.equals("com.android.dreams.basic")
                || pkg.startsWith("com.google.android.inputmethod")
                || pkg.startsWith("com.android.permissioncontroller")
                || pkg.startsWith("com.google.android.permissioncontroller")
                || pkg.startsWith("dev.vodik7.tvquickactions");
    }

    public static boolean isHdmiPlayerPackage(String pkg) {
        if (pkg == null) return false;
        return pkg.equals("com.google.android.tv.inputplayer")
                || pkg.equals("com.jmgo.tv")
                || pkg.equals("com.mediatek.wwtv.tvcenter")
                || pkg.startsWith("com.mediatek.tvinput");
    }

    /** Updates and returns the current non-overlay foreground package name. */
    public synchronized String pollForegroundPackage(Context ctx) {
        try {
            if (!hasUsageStatsPermission(ctx)) return lastForegroundPkg;
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return lastForegroundPkg;
            long now = System.currentTimeMillis();
            long start = (lastUsageQueryMs == 0 || lastForegroundPkg.isEmpty())
                    ? (now - 86_400_000L)
                    : Math.max(0, lastUsageQueryMs - 1500L);
            UsageEvents events = usm.queryEvents(start, now);
            if (events != null) {
                UsageEvents.Event ev = new UsageEvents.Event();
                while (events.hasNextEvent()) {
                    events.getNextEvent(ev);
                    if (ev.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                        String pkg = ev.getPackageName();
                        String cls = ev.getClassName();
                        if (!isTransientOverlayComponent(pkg, cls)) {
                            lastForegroundPkg = pkg;
                        }
                    }
                }
            }
            lastUsageQueryMs = now;
        } catch (Throwable ignored) {}
        return lastForegroundPkg;
    }

    /**
     * Determines whether an HDMI source (PlayStation) is actively displayed.
     * Combines UsageStats foreground tracking with JMGO TV input source state.
     */
    public boolean isHdmiActive(Context ctx, String sourceFilter) {
        Integer tvSrc = tvSettingGet(TV_FUNC_GET_INPUT_SOURCE, 0);
        String fg = pollForegroundPackage(ctx);

        boolean fgIsHdmi = isHdmiPlayerPackage(fg);
        boolean tvSrcIsHdmi = tvSrc != null && (tvSrc == 1 || tvSrc == 4);

        if ("hdmi2_only".equals(sourceFilter) && tvSrc != null && tvSrc == 1) {
            return false;
        }
        if (hasUsageStatsPermission(ctx) && !fg.isEmpty()) {
            return fgIsHdmi;
        }
        return tvSrcIsHdmi;
    }

    static String pictureModeKey(int mode) {
        switch (mode) {
            case 10:
            case 20: return "game";
            case 4:
            case 23: return "outdoor";
            default: return modeIdToPreset(mode);
        }
    }

    public static boolean isHdrPictureMode(int mode) {
        return mode >= 16 && mode <= 23;
    }

    public static final String[] PICTURE_PRESETS = {
            "dynamic", "vivid", "standard", "movie", "soft", "office"
    };

    /** Maps preset slug ("dynamic", "vivid", "movie", "standard", "soft", "office") to SDR/HDR10 ID. */
    public static int presetToModeId(String preset, boolean hdr) {
        if (preset == null) return -1;
        switch (preset.toLowerCase(Locale.ROOT)) {
            case "dynamic": return hdr ? 22 : 0;
            case "vivid":   return hdr ? 16 : 3;
            case "standard":return hdr ? 17 : 7;
            case "soft":    return hdr ? 18 : 11;
            case "movie":   return hdr ? 19 : 9;
            case "office":  return hdr ? 21 : 2;
            default:        return -1;
        }
    }

    /** Maps SDR/HDR10 picture mode ID back to preset slug, or "" for non-preset IDs. */
    public static String modeIdToPreset(int mode) {
        switch (mode) {
            case 0:
            case 22: return "dynamic";
            case 3:
            case 16: return "vivid";
            case 7:
            case 17: return "standard";
            case 11:
            case 18: return "soft";
            case 9:
            case 19: return "movie";
            case 2:
            case 21: return "office";
            default: return "";
        }
    }

    public static String getLocalIpAddress(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null && wi.getIpAddress() != 0) {
                    int ip = wi.getIpAddress();
                    return String.format(Locale.ROOT, "%d.%d.%d.%d",
                            (ip & 0xff), (ip >> 8 & 0xff), (ip >> 16 & 0xff), (ip >> 24 & 0xff));
                }
            }
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "127.0.0.1";
    }
}
