package com.longqi.r2chandle;

import android.app.Notification;
import android.app.NotificationChannel;
import android.content.ContentResolver;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Hooks LightsService$LightImpl.setLightLocked(color, mode, onMS, offMS, brightnessMode)
 * in system_server and rewrites battery / notification / attention light requests
 * according to Settings.Global config written by the settings UI.
 * Verified on Sharp 803SH (R2C), MikuUI Android 17:
 *   /sys/class/leds/{red,green,blue} brightness 0-255 + breath node,
 *   dumpsys lights: id=3 battery, id=4 notifications, id=5 attention.
 */
public class LedHook {
    private final XposedInterface xposed;
    public LedHook(XposedInterface xposed) { this.xposed = xposed; }
    private static final String TAG = "R2CLed";

    private volatile Context systemContext;
    private final Map<Object, Integer> typeCache =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Integer, Object> lightsByType =
            Collections.synchronizedMap(new java.util.HashMap<>());
    private volatile Method setLightLockedMethod;
    private volatile boolean notifDriving;
    private volatile String lastNotifKey;
    private volatile boolean pollerStarted;
    private volatile Object nmsInstance;
    private volatile String lastConfigSig;

    public void install(ClassLoader cl) {
        try {
            Class<?> lightImpl = Class.forName(
                    "com.android.server.lights.LightsService$LightImpl", false, cl);
            Method m = lightImpl.getDeclaredMethod("setLightLocked",
                    int.class, int.class, int.class, int.class, int.class);
            setLightLockedMethod = m;
            for (java.lang.reflect.Constructor<?> ctor : lightImpl.getDeclaredConstructors()) {
                xposed.hook(ctor).intercept(chain -> {
                    Object r = chain.proceed();
                    captureLight(chain.getThisObject());
                    return r;
                });
            }
            xposed.hook(m).intercept(chain -> {
                Rewrite rw = null;
                try {
                    rw = rewrite(chain.getThisObject(), chain.getArgs());
                } catch (Throwable t) {
                    Log.w(TAG, "rewrite failed, passing through", t);
                }
                if (rw != null && rw.suppress) {
                    // Do not call HAL at all: even a color=0 battery call
                    // clears the breath nodes on the shared physical LED.
                    return null;
                }
                Object result = (rw != null) ? chain.proceed(rw.args) : chain.proceed();
                if (rw != null && !rw.skipBreath) applyBreathDelayed(rw);
                return result;
            });
            xposed.log(Log.INFO, TAG, "hooked LightImpl.setLightLocked");
            Log.i(TAG, "hooked LightImpl.setLightLocked");
            startPoller();
            hookNotificationManager(cl);
        } catch (Throwable t) {
            xposed.log(Log.ERROR, TAG, "hook failed: " + t);
            Log.e(TAG, "hook failed", t);
        }
    }

    private static final class Rewrite {
        Object[] args;
        boolean breathe;
        boolean skipBreath;
        boolean suppress;
        int color;
    }

    /** Returns rewrite, or null to pass through unchanged. */
    private Rewrite rewrite(Object light, List<Object> args) {
        int color = (Integer) args.get(0);
        int mode = (Integer) args.get(1);
        int onMs = (Integer) args.get(2);
        int offMs = (Integer) args.get(3);
        int brightnessMode = (Integer) args.get(4);

        if (color == 0) return null; // turn off: never resurrect

        int type = lightType(light);
        captureLight(light);
        if (type != LedConfig.TYPE_BATTERY
                && type != LedConfig.TYPE_NOTIFICATIONS
                && type != LedConfig.TYPE_ATTENTION) {
            return null; // backlight etc: untouched
        }

        ContentResolver cr = resolver();
        if (cr == null) return null;
        if (getInt(cr, "master", LedConfig.DEF_MASTER) == 0) {
            return offRewrite(brightnessMode);
        }

        String section;
        int defOn, defColor, defMode, defOnMs, defOffMs, defBright;
        if (type == LedConfig.TYPE_BATTERY) {
            section = "batt";
            defOn = LedConfig.DEF_BATT_ON;
            defColor = batteryColor(cr);
            defMode = LedConfig.DEF_BATT_MODE;
            defOnMs = LedConfig.DEF_BATT_ON_MS;
            defOffMs = LedConfig.DEF_BATT_OFF_MS;
            defBright = LedConfig.DEF_BATT_BRIGHT;
        } else if (type == LedConfig.TYPE_ATTENTION
                && getInt(cr, "att_follow", LedConfig.DEF_ATT_FOLLOW) == 0) {
            section = "att";
            defOn = LedConfig.DEF_ATT_ON;
            defColor = LedConfig.DEF_ATT_COLOR;
            defMode = LedConfig.DEF_ATT_MODE;
            defOnMs = LedConfig.DEF_ATT_ON_MS;
            defOffMs = LedConfig.DEF_ATT_OFF_MS;
            defBright = LedConfig.DEF_ATT_BRIGHT;
        } else {
            section = "notif";
            defOn = LedConfig.DEF_NOTIF_ON;
            defColor = LedConfig.DEF_NOTIF_COLOR;
            defMode = LedConfig.DEF_NOTIF_MODE;
            defOnMs = LedConfig.DEF_NOTIF_ON_MS;
            defOffMs = LedConfig.DEF_NOTIF_OFF_MS;
            defBright = LedConfig.DEF_NOTIF_BRIGHT;
        }

        if (getInt(cr, section + "_on", defOn) == 0) {
            return offRewrite(brightnessMode);
        }

        if (type == LedConfig.TYPE_BATTERY && notifDriving) {
            // Notification light has priority while screen is off; keep the
            // physical LED on the notification color/breath.
            Rewrite rw = new Rewrite();
            rw.args = new Object[]{0, LedConfig.FLASH_NONE, 0, 0, brightnessMode};
            rw.breathe = false;
            rw.color = 0;
            rw.skipBreath = true;
            rw.suppress = true;
            return rw;
        }

        int newColor;
        if (type == LedConfig.TYPE_BATTERY) {
            newColor = defColor; // already chosen by charge state, keys read inside
        } else {
            newColor = getInt(cr, section + "_color", defColor);
        }
        int bright = clamp(getInt(cr, section + "_bright", defBright), 1, 100);
        newColor = scaleColor(newColor, bright);

        int userMode = getInt(cr, section + "_mode", defMode);
        int newMode = mode, newOn = onMs, newOff = offMs;
        switch (userMode) {
            case LedConfig.MODE_SOLID:
                newMode = LedConfig.FLASH_NONE; newOn = 0; newOff = 0;
                break;
            case LedConfig.MODE_BLINK:
                newMode = LedConfig.FLASH_TIMED;
                newOn = clamp(getInt(cr, section + "_on_ms", defOnMs), 50, 10000);
                newOff = clamp(getInt(cr, section + "_off_ms", defOffMs), 50, 10000);
                break;
            case LedConfig.MODE_BREATHE:
                // HAL ignores FLASH_HARDWARE on this device (verified: solid, breath=0),
                // so set solid color and drive the breath sysfs nodes ourselves.
                newMode = LedConfig.FLASH_NONE; newOn = 0; newOff = 0;
                break;
            default: // original timing
                break;
        }

        Log.i(TAG, "type=" + type + " color " + hex(color) + "->" + hex(newColor)
                + " mode " + mode + "->" + newMode + " on=" + newOn + " off=" + newOff
                + " userMode=" + userMode);
        Rewrite rw = new Rewrite();
        rw.args = new Object[]{newColor, newMode, newOn, newOff, brightnessMode};
        rw.breathe = (userMode == LedConfig.MODE_BREATHE);
        rw.color = newColor;
        return rw;
    }

    private void applyBreathDelayed(Rewrite rw) {
        // HAL writes sysfs asynchronously; write breath after it settles.
        new Handler(android.os.Looper.getMainLooper()).postDelayed(
                () -> applyBreath(rw), 400);
    }

    /** Drive /sys/class/leds/{red,green,blue}/breath for the lit channels. */
    private void applyBreath(Rewrite rw) {
        String[] names = {"red", "green", "blue"};
        int[] vals = {(rw.color >> 16) & 0xFF, (rw.color >> 8) & 0xFF, rw.color & 0xFF};
        for (int i = 0; i < 3; i++) {
            String v = (rw.breathe && vals[i] > 0) ? "1" : "0";
            try (java.io.FileWriter fw = new java.io.FileWriter(
                    "/sys/class/leds/" + names[i] + "/breath")) {
                fw.write(v);
            } catch (Throwable t) {
                Log.w(TAG, "breath write " + names[i] + "=" + v + " failed", t);
            }
        }
        Log.i(TAG, "breath applied=" + rw.breathe + " color=" + hex(rw.color));
    }

    private void hookNotificationManager(ClassLoader cl) {
        try {
            Class<?> nms = Class.forName(
                    "com.android.server.notification.NotificationManagerService", false, cl);
            for (java.lang.reflect.Constructor<?> ctor : nms.getDeclaredConstructors()) {
                xposed.hook(ctor).intercept(chain -> {
                    Object r = chain.proceed();
                    nmsInstance = chain.getThisObject();
                    return r;
                });
            }
            for (Method mm : nms.getDeclaredMethods()) {
                if (mm.getName().equals("enqueueNotificationInternal")) {
                    xposed.hook(mm).intercept(chain -> {
                        nmsInstance = chain.getThisObject();
                        return chain.proceed();
                    });
                }
            }
            Log.i(TAG, "hooked NotificationManagerService capture");
        } catch (Throwable t) {
            Log.w(TAG, "hook NMS failed", t);
        }
    }

    /** Switch off means light off (not stock behaviour). */
    private Rewrite offRewrite(int brightnessMode) {
        Rewrite rw = new Rewrite();
        rw.args = new Object[]{0, LedConfig.FLASH_NONE, 0, 0, brightnessMode};
        rw.breathe = false;
        rw.color = 0;
        return rw;
    }

    private void captureLight(Object light) {
        if (light == null) return;
        int type = lightType(light);
        if (type >= 0 && !lightsByType.containsKey(type)) {
            lightsByType.put(type, light);
            Log.i(TAG, "captured light type=" + type);
        }
    }

    /**
     * This ROM never drives the notification LED itself (verified: notification
     * posted while screen off, id=4 stays 0). So poll active notifications while
     * the screen is off and drive the notification light ourselves; the call
     * goes through our own hook, which applies the user's config.
     */
    private void startPoller() {
        if (pollerStarted) return;
        pollerStarted = true;
        HandlerThread ht = new HandlerThread("R2CLedPoll");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        h.postDelayed(new Runnable() {
            @Override public void run() {
                try { pollOnce(); } catch (Throwable t) {
                    Log.w(TAG, "poll failed", t);
                }
                h.postDelayed(this, 3000);
            }
        }, 5000);
        Log.i(TAG, "notification poller started");
    }

    private void pollOnce() throws Exception {
        Context ctx = systemContext;
        if (ctx == null) { resolver(); ctx = systemContext; }
        if (ctx == null) return;
        ContentResolver cr = ctx.getContentResolver();
        boolean enabled = getInt(cr, "master", LedConfig.DEF_MASTER) != 0
                && getInt(cr, "notif_on", LedConfig.DEF_NOTIF_ON) != 0;
        PowerManager pm = ctx.getSystemService(PowerManager.class);
        boolean screenOn = pm == null || pm.isInteractive();

        String sig = configSignature(cr);
        boolean configChanged = !sig.equals(lastConfigSig);
        if (configChanged) {
            boolean first = lastConfigSig == null;
            lastConfigSig = sig;
            if (!first) {
                Log.i(TAG, "config changed, reasserting lights");
                if (notifDriving) {
                    lastNotifKey = null; // force re-drive below
                } else {
                    callLight(LedConfig.TYPE_BATTERY, 0xFFFFFF00, LedConfig.FLASH_NONE, 0, 0);
                }
            }
        }
        String key = (enabled && !screenOn) ? qualifyingNotificationKey() : null;
        if (key != null) {
            if (!key.equals(lastNotifKey)) {
                lastNotifKey = key;
                notifDriving = true;
                Log.i(TAG, "driving notification light for " + key);
                callLight(LedConfig.TYPE_NOTIFICATIONS, 0xFFFFFFFF,
                        LedConfig.FLASH_TIMED, 500, 2000);
            }
        } else if (notifDriving) {
            notifDriving = false;
            lastNotifKey = null;
            Log.i(TAG, "notification light off (screenOn=" + screenOn + ")");
            callLight(LedConfig.TYPE_NOTIFICATIONS, 0, LedConfig.FLASH_NONE, 0, 0);
            // Re-assert battery light so charging color comes back at once.
            String status = readSysfs("/sys/class/power_supply/battery/status");
            if ("Charging".equals(status) || "Full".equals(status)) {
                callLight(LedConfig.TYPE_BATTERY, 0xFFFFFF00, LedConfig.FLASH_NONE, 0, 0);
            }
        }
    }

    private String configSignature(ContentResolver cr) {
        String[] keys = {"master",
                "notif_on", "notif_color", "notif_mode", "notif_on_ms", "notif_off_ms", "notif_bright",
                "batt_on", "batt_charging_color", "batt_full_color", "batt_low_color",
                "batt_low_pct", "batt_mode", "batt_on_ms", "batt_off_ms", "batt_bright",
                "att_follow", "att_on", "att_color", "att_mode", "att_on_ms", "att_off_ms", "att_bright"};
        StringBuilder sb = new StringBuilder();
        for (String k : keys) sb.append(getInt(cr, k, Integer.MIN_VALUE)).append(',');
        return sb.toString();
    }

    private void callLight(int type, int color, int mode, int onMs, int offMs) {
        Object light = lightsByType.get(type);
        Method m = setLightLockedMethod;
        if (light == null || m == null) {
            Log.w(TAG, "callLight type=" + type + " not captured yet");
            return;
        }
        try {
            m.setAccessible(true);
            synchronized (light) {
                m.invoke(light, color, mode, onMs, offMs, 0);
            }
        } catch (Throwable t) {
            Log.w(TAG, "callLight type=" + type + " failed", t);
        }
    }

    /** Key of first qualifying notification, or null. */
    private String qualifyingNotificationKey() throws Exception {
        String fromNms = qualifyingFromNmsList();
        if (fromNms != null) return fromNms;
        if (nmsInstance != null) return null; // list readable, nothing qualifies
        // Fallback: public NotificationManager API from system context.
        try {
            Context ctx = systemContext;
            if (ctx != null) {
                android.app.NotificationManager nm =
                        ctx.getSystemService(android.app.NotificationManager.class);
                if (nm != null) {
                    StatusBarNotification[] arr = nm.getActiveNotifications();
                    if (arr != null) {
                        String k = pickQualifying(java.util.Arrays.asList(arr), null);
                        if (k != null) return k;
                        // fall through to binder path for channel checks
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "nm getActiveNotifications failed", t);
        }
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) sm.getMethod("getService", String.class)
                .invoke(null, "notification");
        if (binder == null) { Log.w(TAG, "notification binder null"); return null; }
        Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
        Object inm = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        Method getActive = null;
        for (Method mm : inm.getClass().getMethods()) {
            if (mm.getName().equals("getActiveNotifications")
                    && mm.getParameterCount() == 2) { getActive = mm; break; }
        }
        if (getActive == null) { Log.w(TAG, "getActiveNotifications method not found on "
                + inm.getClass().getName()); return null; }
        Object result = getActive.invoke(inm, "android", 0);
        java.util.List<?> list;
        if (result instanceof StatusBarNotification[]) {
            list = java.util.Arrays.asList((StatusBarNotification[]) result);
        } else if (result != null) {
            // Newer Android returns ParceledListSlice<StatusBarNotification>.
            Object l = result.getClass().getMethod("getList").invoke(result);
            if (!(l instanceof java.util.List)) return null;
            list = (java.util.List<?>) l;
        } else {
            return null;
        }
        for (Object item : list) {
            if (!(item instanceof StatusBarNotification)) continue;
            StatusBarNotification sbn = (StatusBarNotification) item;
            if (sbn == null || !sbn.isClearable()) continue;
            Notification n = sbn.getNotification();
            if (n == null) continue;
            if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) continue;
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            boolean lights = (n.flags & Notification.FLAG_SHOW_LIGHTS) != 0;
            int importance = NotificationManagerImportanceDefault();
            try {
                Method getChannel = null;
                for (Method mm : inm.getClass().getMethods()) {
                    if (mm.getName().equals("getNotificationChannel")
                            && mm.getParameterCount() == 5) { getChannel = mm; break; }
                }
                if (getChannel != null && n.getChannelId() != null) {
                    Object ch = getChannel.invoke(inm, sbn.getPackageName(), sbn.getUid(),
                            n.getChannelId(), sbn.getUserId(), false);
                    if (ch instanceof NotificationChannel) {
                        NotificationChannel channel = (NotificationChannel) ch;
                        lights = lights || channel.shouldShowLights();
                        importance = channel.getImportance();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "channel lookup failed", t);
            }
            if (!lights || importance < 3) continue;
            return sbn.getPackageName() + "/" + sbn.getId() + "@" + sbn.getPostTime();
        }
        return null;
    }

    private static int NotificationManagerImportanceDefault() { return 3; }

    /** Read NMS internal notification list (all apps, with channels). */
    private String qualifyingFromNmsList() {
        Object nms = nmsInstance;
        if (nms == null) return null;
        try {
            Object listObj = null;
            for (String fieldName : new String[]{
                    "mNotificationList", "mEnqueuedNotifications"}) {
                try {
                    Field f = nms.getClass().getDeclaredField(fieldName);
                    f.setAccessible(true);
                    listObj = f.get(nms);
                    if (listObj != null) break;
                } catch (NoSuchFieldException ignored) {}
            }
            if (!(listObj instanceof java.util.List)) {
                Log.w(TAG, "NMS list not found: " + listObj);
                return null;
            }
            for (Object record : (java.util.List<?>) listObj) {
                if (record == null) continue;
                StatusBarNotification sbn = null;
                NotificationChannel channel = null;
                try {
                    Object v = record.getClass().getMethod("getSbn").invoke(record);
                    if (v instanceof StatusBarNotification) sbn = (StatusBarNotification) v;
                } catch (Throwable ignored) {}
                try {
                    Object v = record.getClass().getMethod("getChannel").invoke(record);
                    if (v instanceof NotificationChannel) channel = (NotificationChannel) v;
                } catch (Throwable ignored) {}
                if (sbn == null || !sbn.isClearable()) continue;
                Notification n = sbn.getNotification();
                if (n == null) continue;
                if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) continue;
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                boolean lights = (n.flags & Notification.FLAG_SHOW_LIGHTS) != 0;
                int importance = 3;
                if (channel != null) {
                    lights = lights || channel.shouldShowLights();
                    importance = channel.getImportance();
                }
                if (!lights || importance < 3) continue;
                return sbn.getPackageName() + "/" + sbn.getId() + "@" + sbn.getPostTime();
            }
        } catch (Throwable t) {
            Log.w(TAG, "qualifyingFromNmsList failed", t);
        }
        return null;
    }

    private String pickQualifying(java.util.List<?> list, Object inm) {
        for (Object item : list) {
            if (!(item instanceof StatusBarNotification)) continue;
            StatusBarNotification sbn = (StatusBarNotification) item;
            if (!sbn.isClearable()) continue;
            Notification n = sbn.getNotification();
            if (n == null) continue;
            if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) continue;
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            boolean lights = (n.flags & Notification.FLAG_SHOW_LIGHTS) != 0;
            if (!lights) continue;
            return sbn.getPackageName() + "/" + sbn.getId() + "@" + sbn.getPostTime();
        }
        return null;
    }

    private int batteryColor(ContentResolver cr) {
        String status = readSysfs("/sys/class/power_supply/battery/status");
        int capacity = parseInt(readSysfs("/sys/class/power_supply/battery/capacity"), -1);
        int lowPct = clamp(getInt(cr, "batt_low_pct", LedConfig.DEF_BATT_LOW_PCT), 1, 99);
        if ("Full".equals(status) || capacity >= 100) {
            return getInt(cr, "batt_full_color", LedConfig.DEF_BATT_FULL);
        }
        if (capacity >= 0 && capacity <= lowPct && !"Charging".equals(status)) {
            return getInt(cr, "batt_low_color", LedConfig.DEF_BATT_LOW);
        }
        return getInt(cr, "batt_charging_color", LedConfig.DEF_BATT_CHARGING);
    }

    private int lightType(Object light) {
        Integer cached = typeCache.get(light);
        if (cached != null) return cached;
        int type = -1;
        try {
            Field f = light.getClass().getDeclaredField("mHwLight");
            f.setAccessible(true);
            Object hw = f.get(light);
            if (hw != null) {
                type = readIntField(hw, "type");
                if (type < 0) type = readIntField(hw, "id");
            }
        } catch (Throwable t) {
            Log.w(TAG, "lightType failed", t);
        }
        typeCache.put(light, type);
        Log.i(TAG, "light " + light + " type=" + type);
        return type;
    }

    private static int readIntField(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(o);
        } catch (Throwable t) {
            return -1;
        }
    }

    private ContentResolver resolver() {
        Context ctx = systemContext;
        if (ctx == null) {
            try {
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object thread = at.getMethod("currentActivityThread").invoke(null);
                if (thread != null) {
                    ctx = (Context) at.getMethod("getSystemContext").invoke(thread);
                    systemContext = ctx;
                }
            } catch (Throwable t) {
                Log.w(TAG, "getSystemContext failed", t);
            }
        }
        return ctx != null ? ctx.getContentResolver() : null;
    }

    private static int getInt(ContentResolver cr, String name, int def) {
        try {
            return Settings.Global.getInt(cr, LedConfig.key(name), def);
        } catch (Throwable t) {
            return def;
        }
    }

    private static int scaleColor(int argb, int percent) {
        int a = (argb >>> 24) & 0xFF;
        int r = ((argb >> 16) & 0xFF) * percent / 100;
        int g = ((argb >> 8) & 0xFF) * percent / 100;
        int b = (argb & 0xFF) * percent / 100;
        if (a == 0) a = 0xFF;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static String readSysfs(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String s = br.readLine();
            return s != null ? s.trim() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static String hex(int c) {
        return String.format("#%08X", c);
    }
}
