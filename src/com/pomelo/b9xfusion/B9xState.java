package com.pomelo.b9xfusion;

import android.content.Intent;

/**
 * Snapshot state container for Flydigi B9X cooler.
 */
public final class B9xState {

    public enum ConnState {
        DISCONNECTED,
        SCANNING,
        CONNECTING,
        CONNECTED
    }

    public static final int RUN_MODE_SMART = 0;
    public static final int RUN_MODE_MANUAL = 1;
    public static final int RUN_MODE_OVERCLOCK = 2;
    public static final int RUN_MODE_EXP_SMART = 3;
    public static final int RUN_MODE_CUSTOM = 4;

    public static final int LED_MODE_FLOW = 3;
    public static final int LED_MODE_BREATH = 5;
    public static final int LED_MODE_GRADIENT = 6;
    public static final int LED_MODE_ALWAYS_ON = 11;

    public static final int SMART_PRESET_QUIET = 0;
    public static final int SMART_PRESET_EXTREME = 1;

    public static final int COLD_MIN = 60;
    public static final int COLD_MAX = 175;

    public ConnState connState = ConnState.DISCONNECTED;
    public String deviceName = "Flydigi B9X";
    public String macAddress = "";
    public boolean hasTelemetry = false;

    public float coldTempC = 0.0f;
    public int hotTempC = 0;
    public int runMode = RUN_MODE_SMART;
    public int smartPreset = SMART_PRESET_QUIET;
    public boolean freezeMode = false;
    public int overclockLevel = 0;
    public int coldLevel = 145;
    public int coldRunLevel = 0;
    public int windLevel = 4000;
    public int windRunLevel = 0;
    public int rpm = 0;
    public int targetTemp = 6;

    public boolean ledEnabled = true;
    public int ledMode = LED_MODE_FLOW;
    public int protectionFlags = 0;
    public long lastUpdateMs = 0L;

    public B9xState copy() {
        B9xState s = new B9xState();
        s.connState = this.connState;
        s.deviceName = this.deviceName;
        s.macAddress = this.macAddress;
        s.hasTelemetry = this.hasTelemetry;
        s.coldTempC = this.coldTempC;
        s.hotTempC = this.hotTempC;
        s.runMode = this.runMode;
        s.smartPreset = this.smartPreset;
        s.freezeMode = this.freezeMode;
        s.overclockLevel = this.overclockLevel;
        s.coldLevel = this.coldLevel;
        s.coldRunLevel = this.coldRunLevel;
        s.windLevel = this.windLevel;
        s.windRunLevel = this.windRunLevel;
        s.rpm = this.rpm;
        s.targetTemp = this.targetTemp;
        s.ledEnabled = this.ledEnabled;
        s.ledMode = this.ledMode;
        s.protectionFlags = this.protectionFlags;
        s.lastUpdateMs = this.lastUpdateMs;
        return s;
    }

    public void writeToIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        intent.putExtra("connState", connState != null ? connState.ordinal() : 0);
        intent.putExtra("deviceName", deviceName != null ? deviceName : "Flydigi B9X");
        intent.putExtra("macAddress", macAddress != null ? macAddress : "");
        intent.putExtra("hasTelemetry", hasTelemetry);
        intent.putExtra("coldTempC", coldTempC);
        intent.putExtra("hotTempC", hotTempC);
        intent.putExtra("runMode", runMode);
        intent.putExtra("smartPreset", smartPreset);
        intent.putExtra("freezeMode", freezeMode);
        intent.putExtra("overclockLevel", overclockLevel);
        intent.putExtra("coldLevel", coldLevel);
        intent.putExtra("coldRunLevel", coldRunLevel);
        intent.putExtra("windLevel", windLevel);
        intent.putExtra("windRunLevel", windRunLevel);
        intent.putExtra("rpm", rpm);
        intent.putExtra("targetTemp", targetTemp);
        intent.putExtra("ledEnabled", ledEnabled);
        intent.putExtra("ledMode", ledMode);
        intent.putExtra("protectionFlags", protectionFlags);
        intent.putExtra("lastUpdateMs", lastUpdateMs);
    }

    public static void readFromIntent(Intent intent, B9xState out) {
        if (intent == null || out == null) {
            return;
        }
        int ord = intent.getIntExtra("connState", 0);
        ConnState[] vals = ConnState.values();
        if (ord < 0 || ord >= vals.length) {
            ord = 0;
        }
        out.connState = vals[ord];
        String name = intent.getStringExtra("deviceName");
        if (name != null && !name.isEmpty()) {
            out.deviceName = name;
        }
        String mac = intent.getStringExtra("macAddress");
        out.macAddress = mac != null ? mac : "";
        out.hasTelemetry = intent.getBooleanExtra("hasTelemetry", false);
        out.coldTempC = intent.getFloatExtra("coldTempC", 0.0f);
        out.hotTempC = intent.getIntExtra("hotTempC", 0);
        out.runMode = intent.getIntExtra("runMode", RUN_MODE_SMART);
        out.smartPreset = intent.getIntExtra("smartPreset", SMART_PRESET_QUIET);
        out.freezeMode = intent.getBooleanExtra("freezeMode", false);
        out.overclockLevel = intent.getIntExtra("overclockLevel", 0);
        out.coldLevel = intent.getIntExtra("coldLevel", 145);
        out.coldRunLevel = intent.getIntExtra("coldRunLevel", 0);
        out.windLevel = intent.getIntExtra("windLevel", 4000);
        out.windRunLevel = intent.getIntExtra("windRunLevel", 0);
        out.rpm = intent.getIntExtra("rpm", 0);
        out.targetTemp = intent.getIntExtra("targetTemp", 6);
        out.ledEnabled = intent.getBooleanExtra("ledEnabled", true);
        out.ledMode = intent.getIntExtra("ledMode", LED_MODE_FLOW);
        out.protectionFlags = intent.getIntExtra("protectionFlags", 0);
        out.lastUpdateMs = intent.getLongExtra("lastUpdateMs", 0L);
    }

    public boolean isConnected() {
        return connState == ConnState.CONNECTED;
    }

    public boolean isConnectingOrScanning() {
        return connState == ConnState.SCANNING || connState == ConnState.CONNECTING;
    }

    public boolean isCoolingOn() {
        return connState == ConnState.CONNECTED && hasTelemetry && (coldRunLevel > 0 || rpm > 0);
    }

    public boolean isSmartMode() {
        return !freezeMode && (runMode == RUN_MODE_SMART || runMode == RUN_MODE_EXP_SMART);
    }

    public boolean isManualMode() {
        return !freezeMode && (runMode == RUN_MODE_MANUAL || runMode == RUN_MODE_CUSTOM);
    }

    public String runModeLabel() {
        if (freezeMode) {
            return "超频模式";
        }
        switch (runMode) {
            case RUN_MODE_SMART:
                return smartPreset == SMART_PRESET_EXTREME ? "智能·极寒" : "智能·静音";
            case RUN_MODE_MANUAL:
                return "固定功率";
            case RUN_MODE_OVERCLOCK:
                return "超频模式";
            case RUN_MODE_EXP_SMART:
                return "实验变频";
            case RUN_MODE_CUSTOM:
                return "自定义";
            default:
                return "未知模式";
        }
    }

    public int coldPercent() {
        int clamped = Math.max(COLD_MIN, Math.min(COLD_MAX, coldLevel));
        return Math.round(((clamped - COLD_MIN) * 100.0f) / (COLD_MAX - COLD_MIN));
    }

    public static int percentToColdLevel(int pct) {
        int clampedPct = Math.max(0, Math.min(100, pct));
        return COLD_MIN + Math.round((clampedPct * (COLD_MAX - COLD_MIN)) / 100.0f);
    }
}
