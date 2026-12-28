package com.longqi.r2chandle;

/** Shared config keys. Values live in Settings.Global so system_server can read them live. */
public final class LedConfig {
    private LedConfig() {}

    public static final String PREFIX = "r2cled_";

    // Light types (HwLightType)
    public static final int TYPE_BATTERY = 3;
    public static final int TYPE_NOTIFICATIONS = 4;
    public static final int TYPE_ATTENTION = 5;

    // Flash modes (LightsManager)
    public static final int FLASH_NONE = 0;
    public static final int FLASH_TIMED = 1;
    public static final int FLASH_HARDWARE = 2;

    // User mode choices
    public static final int MODE_ORIGINAL = 0;
    public static final int MODE_SOLID = 1;
    public static final int MODE_BLINK = 2;
    public static final int MODE_BREATHE = 3;

    public static String key(String name) { return PREFIX + name; }

    // Defaults
    public static final int DEF_MASTER = 1;

    public static final int DEF_NOTIF_ON = 1;
    public static final int DEF_NOTIF_COLOR = 0xFF00E5FF; // cyan
    public static final int DEF_NOTIF_MODE = MODE_BREATHE;
    public static final int DEF_NOTIF_ON_MS = 1000;
    public static final int DEF_NOTIF_OFF_MS = 1000;
    public static final int DEF_NOTIF_BRIGHT = 100;

    public static final int DEF_BATT_ON = 1;
    public static final int DEF_BATT_CHARGING = 0xFFFFFF00; // stock yellow
    public static final int DEF_BATT_FULL = 0xFF00FF00;     // stock green
    public static final int DEF_BATT_LOW = 0xFFFF0000;      // stock red
    public static final int DEF_BATT_MODE = MODE_SOLID;
    public static final int DEF_BATT_ON_MS = 1000;
    public static final int DEF_BATT_OFF_MS = 1000;
    public static final int DEF_BATT_BRIGHT = 100;
    public static final int DEF_BATT_LOW_PCT = 15;

    public static final int DEF_ATT_FOLLOW = 1;
    public static final int DEF_ATT_ON = 1;
    public static final int DEF_ATT_COLOR = 0xFFFF4081; // pink
    public static final int DEF_ATT_MODE = MODE_BLINK;
    public static final int DEF_ATT_ON_MS = 300;
    public static final int DEF_ATT_OFF_MS = 700;
    public static final int DEF_ATT_BRIGHT = 100;
}
