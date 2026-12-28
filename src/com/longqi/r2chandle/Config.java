package com.longqi.r2chandle;

public final class Config {
    private Config() {}
    public static final String PREFIX = "r2chandle_";
    public static String key(String name) { return PREFIX + name; }
    public static final int DEF_MASTER = 1;
    public static final int DEF_HANDLE_BOTTOM_DP = 24; // stock 6, lift clear of fingerprint
    public static final int DEF_GESTURE_HEIGHT_DP = 20; // stock 32, duller but reachable
    public static final int DEF_WIDTH_PERCENT = 65; // stock 100, shorter handle
    public static final int DEF_FP_HOME_ONLY = 1; // fingerprint tap=HOME, swipe/hold off
    public static final int DEF_NO_TASKBAR = 1; // swipe-up never unstashes taskbar
}
