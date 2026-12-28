package com.longqi.r2chandle;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * Lifts the gesture handle (小白条) clear of the R2C front fingerprint bump
 * and shrinks the bottom gesture zone so swipe-home is less trigger-happy.
 * Verified stock values on Sharp 803SH, MikuUI Android 17, density 480:
 *   com.android.systemui:dimen/navigation_handle_bottom = 6dp
 *   android:dimen/navigation_bar_gesture_height = 32dp
 *   android:dimen/navigation_bar_frame_height = 48dp (room to lift to ~36dp)
 * Hooks Resources dimension reads in SystemUI (handle + edge gesture) and
 * system_server (gesture inset policy), rewriting only those two ids.
 * Config lives in Settings.Global, written by the settings UI.
 */
public class MainHook extends XposedModule {
    private static final String TAG = "R2CHandle";

    private volatile boolean installed;
    private volatile int handleBottomId = -1;
    private volatile int gestureHeightId = -1;
    private volatile boolean idsAttempted;
    private volatile long lastConfigRead;
    private volatile int cfgMaster = Config.DEF_MASTER;
    private volatile int cfgHandleDp = Config.DEF_HANDLE_BOTTOM_DP;
    private volatile int cfgGestureDp = Config.DEF_GESTURE_HEIGHT_DP;
    private volatile int cfgWidthPercent = Config.DEF_WIDTH_PERCENT;
    private volatile int cfgFpHomeOnly = Config.DEF_FP_HOME_ONLY;
    private volatile int cfgNoTaskbar = Config.DEF_NO_TASKBAR;
    private volatile boolean fpHookInstalled;
    private volatile boolean loggedApply;
    // Live-apply: last controller-set base values per handle view, so a
    // Settings.Global change (slider in the module UI) can re-apply the
    // offset/scale immediately without restarting Launcher3.
    private final java.util.Map<Object, float[]> handleBases =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private volatile boolean observerRegistered;
    private volatile Object edgeHandlerRef;
    private volatile Object navHandleRef;
    private volatile boolean sysUiObserverRegistered;

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if ("com.android.systemui".equals(param.getPackageName())) {
            install("systemui");
            installSystemUiHooks(param.getDefaultClassLoader());
        } else if ("com.android.launcher3".equals(param.getPackageName())) {
            install("launcher3");
            installLauncherHooks(param.getDefaultClassLoader());
        }
    }

    /**
     * Direct hooks, verified class/field names in MikuSystemUI.apk on device:
     * navigationbar.gestural.NavigationHandle fields mBottom/mRadius,
     * navigationbar.gestural.EdgeBackGestureHandler field mBottomGestureHeight.
     * Resources dimension reads alone did not move the handle on this ROM
     * (v1.0 reboot test: handle pixel rows unchanged), so set fields directly.
     */
    private void installSystemUiHooks(ClassLoader cl) {
        try {
            Class<?> handle = Class.forName(
                    "com.android.systemui.navigationbar.gestural.NavigationHandle", false, cl);
            for (java.lang.reflect.Constructor<?> ctor : handle.getDeclaredConstructors()) {
                hook(ctor).intercept(chain -> {
                    Object r = chain.proceed();
                    navHandleRef = chain.getThisObject();
                    applyHandle(chain.getThisObject());
                    try {
                        Object ctx = chain.getThisObject().getClass()
                                .getMethod("getContext").invoke(chain.getThisObject());
                        if (ctx instanceof Context) registerSysUiObserver((Context) ctx);
                    } catch (Throwable ignored) {}
                    return r;
                });
            }
            try {
                Method onDraw = handle.getDeclaredMethod("onDraw", android.graphics.Canvas.class);
                hook(onDraw).intercept(chain -> {
                    applyHandle(chain.getThisObject());
                    return chain.proceed();
                });
            } catch (NoSuchMethodException e) {
                Log.w(TAG, "NavigationHandle.onDraw not declared, ctor hook only");
            }
            Log.i(TAG, "hooked NavigationHandle");
        } catch (Throwable t) {
            Log.e(TAG, "hook NavigationHandle failed", t);
        }
        try {
            Class<?> edge = Class.forName(
                    "com.android.systemui.navigationbar.gestural.EdgeBackGestureHandler", false, cl);
            for (java.lang.reflect.Constructor<?> ctor : edge.getDeclaredConstructors()) {
                hook(ctor).intercept(chain -> {
                    Object r = chain.proceed();
                    edgeHandlerRef = chain.getThisObject();
                    applyGesture(chain.getThisObject());
                    return r;
                });
            }
            for (Method m : edge.getDeclaredMethods()) {
                if (m.getName().equals("updateCurrentUserResources")
                        && m.getParameterCount() == 0) {
                    hook(m).intercept(chain -> {
                        Object r = chain.proceed();
                        applyGesture(chain.getThisObject());
                        return r;
                    });
                }
            }
            Log.i(TAG, "hooked EdgeBackGestureHandler");
        } catch (Throwable t) {
            Log.e(TAG, "hook EdgeBackGestureHandler failed", t);
        }
    }

    /**
     * On this ROM the visible handle is drawn by Launcher3 Taskbar
     * (window "Taskbar", owner com.android.launcher3), not SystemUI:
     * v1.1 SystemUI NavigationHandle hook never fired and handle pixel
     * rows stayed 2226-2237 after reboot + SystemUI restart.
     * Class verified in MikuHome.apk: taskbar.StashedHandleView.
     * Translate its canvas up by (configured - stock 6dp).
     */
    private void installLauncherHooks(ClassLoader cl) {
        try {
            Class<?> handle = Class.forName(
                    "com.android.launcher3.taskbar.StashedHandleView", false, cl);
            // Handle is a background-drawable view positioned by translationY
            // from its controller; canvas translate in onDraw (v1.2) did not
            // move it. Offset every setTranslationY on this class instead.
            Method setTy = android.view.View.class.getMethod("setTranslationY", float.class);
            hook(setTy).intercept(chain -> {
                Object view = chain.getThisObject();
                if (!handle.isInstance(view)) return chain.proceed();
                basesFor(view)[0] = (Float) chain.getArgs().get(0);
                refreshConfig();
                if (cfgMaster == 0) return chain.proceed();
                float density = Resources.getSystem().getDisplayMetrics().density;
                float liftPx = Math.max(0, clamp(cfgHandleDp, 0, 40) - 6) * density;
                float base = (Float) chain.getArgs().get(0);
                basesFor(view)[0] = base;
                Object r = chain.proceed(new Object[]{base - liftPx});
                if (!loggedApply) {
                    loggedApply = true;
                    log(Log.INFO, TAG, "StashedHandleView translationY " + base
                            + " -> " + (base - liftPx) + " (handleBottom=" + cfgHandleDp + "dp)");
                }
                return r;
            });
            Method setSx = android.view.View.class.getMethod("setScaleX", float.class);
            hook(setSx).intercept(chain -> {
                Object view = chain.getThisObject();
                if (!handle.isInstance(view)) return chain.proceed();
                basesFor(view)[1] = (Float) chain.getArgs().get(0);
                refreshConfig();
                if (cfgMaster == 0) return chain.proceed();
                float base = (Float) chain.getArgs().get(0);
                float factor = clamp(cfgWidthPercent, 30, 100) / 100f;
                return chain.proceed(new Object[]{base * factor});
            });
            for (java.lang.reflect.Constructor<?> ctor : handle.getDeclaredConstructors()) {
                hook(ctor).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        android.view.View v = (android.view.View) chain.getThisObject();
                        basesFor(v);
                        registerObserver(v.getContext());
                        // Goes through the hooks above: 0 -> -lift, scale -> width%.
                        v.setTranslationY(0f);
                        v.setScaleX(1f);
                    } catch (Throwable ignored) {}
                    return r;
                });
            }
            log(Log.INFO, TAG, "hooked StashedHandleView translationY+scaleX");
            installNoTaskbarHook(cl);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook StashedHandleView failed: " + t);
            Log.e(TAG, "hook StashedHandleView failed", t);
        }
    }

    /**
     * Transient taskbar pops up on swipe-up in apps. Force every stash
     * animation to the stashed state so only the handle shows, never the
     * taskbar pill. Verified signatures in MikuHome.apk classes2.dex:
     * createAnimToIsStashed(ZJIZLjava/lang/String;)V and
     * createAnimToIsStashed(AnimatorSet;ZJFI)V /
     * createAnimToIsStashedPinnedTaskbar(AnimatorSet;ZJ)V.
     */
    private void installNoTaskbarHook(ClassLoader cl) {
        try {
            Class<?> stash = Class.forName(
                    "com.android.launcher3.taskbar.TaskbarStashController", false, cl);
            for (Method m : stash.getDeclaredMethods()) {
                String n = m.getName();
                if (!n.equals("createAnimToIsStashed")
                        && !n.equals("createAnimToIsStashedPinnedTaskbar")) continue;
                Class<?>[] pt = m.getParameterTypes();
                int boolIdx = -1;
                for (int i = 0; i < pt.length; i++) {
                    if (pt[i] == boolean.class) { boolIdx = i; break; }
                }
                if (boolIdx < 0) continue;
                final int idx = boolIdx;
                hook(m).intercept(chain -> {
                    refreshConfig();
                    if (cfgMaster == 0 || cfgNoTaskbar == 0) return chain.proceed();
                    Object[] args = chain.getArgs().toArray();
                    args[idx] = true; // always stashed
                    return chain.proceed(args);
                });
            }
            log(Log.INFO, TAG, "hooked TaskbarStashController (no taskbar popup)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "installNoTaskbarHook failed: " + t);
        }
    }

    private float[] basesFor(Object view) {
        synchronized (handleBases) {
            float[] b = handleBases.get(view);
            if (b == null) {
                b = new float[]{0f, 1f};
                handleBases.put(view, b);
            }
            return b;
        }
    }

    private void registerObserver(Context ctx) {
        if (observerRegistered || ctx == null) return;
        observerRegistered = true;
        try {
            android.os.Handler handler =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            android.database.ContentObserver observer =
                    new android.database.ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            lastConfigRead = 0;
                            refreshConfig();
                            handler.post(() -> {
                                java.util.List<java.util.Map.Entry<Object, float[]>> copy;
                                synchronized (handleBases) {
                                    copy = new java.util.ArrayList<>(handleBases.entrySet());
                                }
                                for (java.util.Map.Entry<Object, float[]> e : copy) {
                                    try {
                                        android.view.View v = (android.view.View) e.getKey();
                                        v.setTranslationY(e.getValue()[0]);
                                        v.setScaleX(e.getValue()[1]);
                                    } catch (Throwable ignored) {}
                                }
                                log(Log.INFO, TAG, "live-applied handleBottom=" + cfgHandleDp
                                        + "dp width=" + cfgWidthPercent + "% master=" + cfgMaster);
                            });
                        }
                    };
            ContentResolver cr = ctx.getContentResolver();
            for (String name : new String[]{"master", "handle_bottom_dp",
                    "gesture_height_dp", "width_percent", "fp_home_only", "no_taskbar"}) {
                cr.registerContentObserver(
                        Settings.Global.getUriFor(Config.key(name)), false, observer);
            }
            log(Log.INFO, TAG, "registered live-apply observer");
        } catch (Throwable t) {
            observerRegistered = false;
            log(Log.ERROR, TAG, "registerObserver failed: " + t);
        }
    }

    private void registerSysUiObserver(Context ctx) {
        if (sysUiObserverRegistered || ctx == null) return;
        sysUiObserverRegistered = true;
        try {
            android.os.Handler handler =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            android.database.ContentObserver observer =
                    new android.database.ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            lastConfigRead = 0;
                            refreshConfig();
                            handler.post(() -> {
                                if (edgeHandlerRef != null) applyGesture(edgeHandlerRef);
                                if (navHandleRef != null) applyHandle(navHandleRef);
                                log(Log.INFO, TAG, "live-applied gestureHeight="
                                        + cfgGestureDp + "dp master=" + cfgMaster);
                            });
                        }
                    };
            ContentResolver cr = ctx.getContentResolver();
            for (String name : new String[]{"master", "handle_bottom_dp",
                    "gesture_height_dp", "width_percent", "fp_home_only", "no_taskbar"}) {
                cr.registerContentObserver(
                        Settings.Global.getUriFor(Config.key(name)), false, observer);
            }
            log(Log.INFO, TAG, "registered systemui live-apply observer");
        } catch (Throwable t) {
            sysUiObserverRegistered = false;
            log(Log.ERROR, TAG, "registerSysUiObserver failed: " + t);
        }
    }

    private void applyHandle(Object view) {
        try {
            refreshConfig();
            if (cfgMaster == 0) return;
            float density = Resources.getSystem().getDisplayMetrics().density;
            try {
                Method getCtx = view.getClass().getMethod("getContext");
                Object ctx = getCtx.invoke(view);
                if (ctx instanceof Context) {
                    density = ((Context) ctx).getResources().getDisplayMetrics().density;
                }
            } catch (Throwable ignored) {}
            int px = Math.round(clamp(cfgHandleDp, 0, 40) * density);
            java.lang.reflect.Field f = findField(view.getClass(), "mBottom");
            if (f != null) {
                f.setAccessible(true);
                int old = f.getInt(view);
                if (old != px) {
                    f.setInt(view, px);
                    Log.i(TAG, "NavigationHandle mBottom " + old + "px -> " + px + "px");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyHandle failed", t);
        }
    }

    private void applyGesture(Object handler) {
        try {
            refreshConfig();
            if (cfgMaster == 0) return;
            float density = Resources.getSystem().getDisplayMetrics().density;
            float px = clamp(cfgGestureDp, 4, 48) * density;
            java.lang.reflect.Field f = findField(handler.getClass(), "mBottomGestureHeight");
            if (f != null) {
                f.setAccessible(true);
                float old = f.getFloat(handler);
                if (Math.abs(old - px) > 0.5f) {
                    f.setFloat(handler, px);
                    Log.i(TAG, "EdgeBack mBottomGestureHeight " + old + "px -> " + px + "px");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "applyGesture failed", t);
        }
    }

    private static java.lang.reflect.Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        install("system_server");
        installFingerprintHook(param.getClassLoader());
        new LedHook(this).install(param.getClassLoader());
    }

    /**
     * Front fingerprint (FPC1291, device uinput-fpc) gestures are mapped by
     * vendor keylayout: tap(304)=BACK, hold(305)=HOME, swipe(105/106)=
     * APP_SWITCH, and com.sharp.aquosparts.HomeGestureKeyHandler (loaded in
     * system_server as a DeviceKeyHandler) only adds vibration.
     * Rewrite here instead: tap -> HOME, swipe/hold -> consumed (null),
     * wakeup (309/143) passes through untouched.
     */
    private void installFingerprintHook(ClassLoader cl) {
        // Hook both layers: InputManagerService callback and
        // PhoneWindowManager policy. v2.0 PWM-only hook installed (log
        // verified) but tap still acted as BACK on device, so add the IMS
        // layer and log every fingerprint-scancode event for diagnosis.
        hookKeyIntercept(cl, "com.android.server.input.InputManagerService");
        hookKeyIntercept(cl, "com.android.server.policy.PhoneWindowManager");
    }

    private void hookKeyIntercept(ClassLoader cl, String className) {
        try {
            Class<?> cls = Class.forName(className, false, cl);
            Method m = cls.getDeclaredMethod("interceptKeyBeforeQueueing",
                    android.view.KeyEvent.class, int.class);
            hook(m).intercept(chain -> {
                android.view.KeyEvent event =
                        (android.view.KeyEvent) chain.getArgs().get(0);
                int scan = event.getScanCode();
                if (scan != 105 && scan != 106 && scan != 304 && scan != 305) {
                    return chain.proceed();
                }
                android.view.InputDevice dev = event.getDevice();
                String name = dev != null ? dev.getName() : null;
                log(Log.INFO, TAG, "fp-key in " + className + " scan=" + scan
                        + " keyCode=" + event.getKeyCode()
                        + " action=" + event.getAction()
                        + " device=" + name + " deviceId=" + event.getDeviceId());
                if (name != null && !"uinput-fpc".equals(name)
                        && !"fpc1020_wake".equals(name)) {
                    return chain.proceed();
                }
                refreshConfig();
                if (cfgMaster == 0 || cfgFpHomeOnly == 0) return chain.proceed();
                if (scan == 304) {
                    // Real taps arrive as down+up within ~1ms and the
                    // rewritten HOME event did not launch home on device
                    // (verified in log: keyCode 4->3 yet acted as BACK).
                    // Launch home explicitly on down, drop the event.
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                            && className.contains("InputManagerService")) {
                        launchHome();
                    }
                    return 0;
                }
                return 0; // swipe / hold: drop, do nothing
            });
            fpHookInstalled = true;
            log(Log.INFO, TAG, "hooked " + className + " fingerprint tap=HOME only");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookKeyIntercept " + className + " failed: " + t);
        }
    }

    private void launchHome() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            Context ctx = (Context) at.getMethod("getSystemContext").invoke(thread);
            android.content.Intent intent = new android.content.Intent(
                    android.content.Intent.ACTION_MAIN);
            intent.addCategory(android.content.Intent.CATEGORY_HOME);
            intent.setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            log(Log.INFO, TAG, "fp tap -> launched HOME intent");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "launchHome failed: " + t);
        }
    }

    private synchronized void hookFpHandler(Class<?> handler) {
        if (fpHookInstalled) return;
        try {
            Method m = handler.getDeclaredMethod("handleKeyEvent",
                    android.view.KeyEvent.class);
            hook(m).intercept(chain -> {
                android.view.KeyEvent event =
                        (android.view.KeyEvent) chain.getArgs().get(0);
                refreshConfig();
                if (cfgMaster == 0 || cfgFpHomeOnly == 0) return chain.proceed();
                int scan = event.getScanCode();
                if (scan == 105 || scan == 106 || scan == 305) {
                    return null; // swipe / hold: consumed, do nothing
                }
                if (scan == 304) {
                    // tap -> HOME (original handler still runs for vibration
                    // via proceed on a HOME-coded copy is unnecessary; just
                    // return the rewritten event)
                    chain.proceed();
                    return new android.view.KeyEvent(event.getDownTime(),
                            event.getEventTime(), event.getAction(),
                            android.view.KeyEvent.KEYCODE_HOME,
                            event.getRepeatCount(), event.getMetaState(),
                            event.getDeviceId(), scan, event.getFlags(),
                            event.getSource());
                }
                return chain.proceed();
            });
            fpHookInstalled = true;
            log(Log.INFO, TAG, "hooked HomeGestureKeyHandler (tap=HOME only)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookFpHandler failed: " + t);
        }
    }

    private synchronized void install(String where) {
        if (installed) return;
        installed = true;
        try {
            Method pxSize = Resources.class.getMethod("getDimensionPixelSize", int.class);
            Method pxOffset = Resources.class.getMethod("getDimensionPixelOffset", int.class);
            Method dim = Resources.class.getMethod("getDimension", int.class);
            hook(pxSize).intercept(chain -> {
                Float dp = rewriteDp(chain.getThisObject(), (Integer) chain.getArgs().get(0));
                if (dp == null) return chain.proceed();
                Resources res = (Resources) chain.getThisObject();
                return Math.round(dp * res.getDisplayMetrics().density);
            });
            hook(pxOffset).intercept(chain -> {
                Float dp = rewriteDp(chain.getThisObject(), (Integer) chain.getArgs().get(0));
                if (dp == null) return chain.proceed();
                Resources res = (Resources) chain.getThisObject();
                return (int) (dp * res.getDisplayMetrics().density);
            });
            hook(dim).intercept(chain -> {
                Float dp = rewriteDp(chain.getThisObject(), (Integer) chain.getArgs().get(0));
                if (dp == null) return chain.proceed();
                Resources res = (Resources) chain.getThisObject();
                return dp * res.getDisplayMetrics().density;
            });
            log(Log.INFO, TAG, "hooked Resources dimensions in " + where);
            Log.i(TAG, "hooked Resources dimensions in " + where);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook failed in " + where + ": " + t);
            Log.e(TAG, "hook failed in " + where, t);
        }
    }

    /** Returns replacement dp for the two target ids, or null to pass through. */
    private Float rewriteDp(Object thisObject, int id) {
        try {
            if (!idsAttempted) { idsAttempted = true; resolveIds((Resources) thisObject); }
            boolean isHandle = id != 0 && id == handleBottomId;
            boolean isGesture = id != 0 && id == gestureHeightId;
            if (!isHandle && !isGesture) return null;
            refreshConfig();
            if (cfgMaster == 0) return null;
            float dp = isHandle ? clamp(cfgHandleDp, 0, 40) : clamp(cfgGestureDp, 4, 48);
            if (!loggedApply) {
                loggedApply = true;
                Log.i(TAG, "applying handleBottom=" + cfgHandleDp + "dp gestureHeight="
                        + cfgGestureDp + "dp (ids handle=" + handleBottomId
                        + " gesture=" + gestureHeightId + ")");
            }
            return dp;
        } catch (Throwable t) {
            return null;
        }
    }

    private void resolveIds(Resources res) {
        if (gestureHeightId < 0) {
            int id = res.getIdentifier("navigation_bar_gesture_height", "dimen", "android");
            if (id != 0) gestureHeightId = id;
        }
        if (handleBottomId < 0) {
            int id = res.getIdentifier("navigation_handle_bottom", "dimen",
                    "com.android.systemui");
            if (id != 0) handleBottomId = id;
        }
    }

    private void refreshConfig() {
        long now = System.currentTimeMillis();
        if (now - lastConfigRead < 2000) return;
        lastConfigRead = now;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            Context ctx = null;
            if (app instanceof Context) {
                ctx = (Context) app;
            } else {
                Object thread = at.getMethod("currentActivityThread").invoke(null);
                if (thread != null) {
                    ctx = (Context) at.getMethod("getSystemContext").invoke(thread);
                }
            }
            if (ctx == null) return;
            ContentResolver cr = ctx.getContentResolver();
            cfgMaster = Settings.Global.getInt(cr, Config.key("master"), Config.DEF_MASTER);
            cfgHandleDp = Settings.Global.getInt(cr, Config.key("handle_bottom_dp"),
                    Config.DEF_HANDLE_BOTTOM_DP);
            cfgGestureDp = Settings.Global.getInt(cr, Config.key("gesture_height_dp"),
                    Config.DEF_GESTURE_HEIGHT_DP);
            cfgWidthPercent = Settings.Global.getInt(cr, Config.key("width_percent"),
                    Config.DEF_WIDTH_PERCENT);
            cfgFpHomeOnly = Settings.Global.getInt(cr, Config.key("fp_home_only"),
                    Config.DEF_FP_HOME_ONLY);
            cfgNoTaskbar = Settings.Global.getInt(cr, Config.key("no_taskbar"),
                    Config.DEF_NO_TASKBAR);
        } catch (Throwable ignored) {
            // keep defaults / last known
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
