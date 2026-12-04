package com.pomelo.b9xfusion;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Flydigi B9X BLE GATT UUIDs, packet parser, and command encoder.
 */
public final class B9xProtocol {

    public static final UUID SERVICE_UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    public static final UUID WRITE_CHAR_UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    public static final UUID NOTIFY_CHAR_UUID = UUID.fromString("0000ffe4-0000-1000-8000-00805f9b34fb");
    public static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static final int COLD_MIN = B9xState.COLD_MIN;
    public static final int COLD_MAX = B9xState.COLD_MAX;

    private B9xProtocol() {
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static byte[] requestState() {
        return new byte[]{19};
    }

    public static byte[] setColdEnabled(boolean enabled) {
        return new byte[]{38, (byte) (enabled ? 0 : 1)};
    }

    public static byte[] setWindEnabled(boolean enabled) {
        return new byte[]{37, (byte) (enabled ? 0 : 1)};
    }

    public static byte[] setFreezeMode(boolean enabled) {
        return new byte[]{38, (byte) (enabled ? 1 : 0), 0, 0};
    }

    public static byte[] setRunModeSmart(int smartPreset) {
        if (smartPreset == B9xState.SMART_PRESET_EXTREME) {
            // Exact B9X smart preset (极寒 / 散热效果优先): mode=0, cold=175, wind=5500, targetTemp=0
            return new byte[]{32, 0, (byte) 175, 55, 0, 0, (byte) 175, 55, 0};
        }
        // Exact B9X smart preset (静音 / 噪音控制优先): mode=0, cold=145, wind=4000, targetTemp=6
        return new byte[]{32, 0, (byte) 145, 40, 0, 6, (byte) 145, 40, 0};
    }

    public static byte[] setRunModeManual(int coldLevel) {
        // Exact B9X SetRunModeConfig manual frame: validModeFrame allows mode 0/1/4, cold/wind in primary & mirror slots
        int cold = clamp(coldLevel, COLD_MIN, COLD_MAX);
        int wind = 4000 + Math.round(((cold - COLD_MIN) * 500.0f) / (COLD_MAX - COLD_MIN));
        return new byte[]{
                32,
                1,
                (byte) cold,
                (byte) (wind / 100),
                (byte) (wind % 100),
                6,
                (byte) cold,
                (byte) (wind / 100),
                0
        };
    }

    public static byte[] setLightEnabled(boolean on) {
        return new byte[]{16, on ? (byte) 0xFF : (byte) 0};
    }

    public static List<byte[]> setLedModeFrames(int modeId) {
        int[] colors;
        int speed;
        if (modeId == B9xState.LED_MODE_FLOW) {
            colors = new int[]{0x00D4FF, 0x3A7BFF, 0xA855F7};
            speed = 30;
        } else if (modeId == B9xState.LED_MODE_BREATH) {
            colors = new int[]{0x00C8FF};
            speed = 5;
        } else {
            colors = new int[]{0x00B4FF};
            speed = 30;
        }

        byte[] frame0 = new byte[20];
        frame0[0] = 80;
        frame0[1] = (byte) (modeId & 0xFF);
        frame0[2] = (byte) (speed & 0xFF);
        frame0[3] = (byte) colors.length;
        frame0[4] = 1;
        for (int i = 0; i < colors.length && i < 4; i++) {
            int rgb = colors[i];
            int base = i * 3;
            frame0[base + 5] = (byte) ((rgb >>> 16) & 0xFF);
            frame0[base + 6] = (byte) ((rgb >>> 8) & 0xFF);
            frame0[base + 7] = (byte) (rgb & 0xFF);
        }
        frame0[17] = 100;
        frame0[18] = 0;
        frame0[19] = checksum8(frame0, 19);

        List<byte[]> frames = new ArrayList<>(2);
        frames.add(frame0);
        frames.add(new byte[]{81, (byte) (modeId & 0xFF)});
        return frames;
    }

    private static byte checksum8(byte[] packet, int endExclusive) {
        int sum = 0;
        int limit = Math.min(endExclusive, packet.length);
        for (int i = 0; i < limit; i++) {
            sum = (sum + (packet[i] & 0xFF)) & 0xFF;
        }
        return (byte) sum;
    }

    public static boolean parseNotification(byte[] packet, B9xState state) {
        if (packet == null || packet.length == 0) {
            return false;
        }
        int cmd = packet[0] & 0xFF;
        if (cmd == 19 && packet.length >= 20) {
            int modeByte = packet[2] & 0xFF;
            state.runMode = modeByte >>> 4;
            state.overclockLevel = modeByte & 0x0F;
            state.coldLevel = packet[3] & 0xFF;
            state.windLevel = (packet[4] & 0xFF) * 100 + (packet[5] & 0xFF);
            state.targetTemp = packet[6] & 0xFF;
            if (state.runMode == B9xState.RUN_MODE_SMART || state.runMode == B9xState.RUN_MODE_EXP_SMART) {
                state.smartPreset = (state.targetTemp <= 2 || state.coldLevel >= 165 || state.windLevel >= 5000)
                        ? B9xState.SMART_PRESET_EXTREME
                        : B9xState.SMART_PRESET_QUIET;
            }

            int intPart = packet[7];
            float frac = (packet[8] & 0xFF) / 100.0f;
            state.coldTempC = (intPart < 0) ? (intPart - frac) : (intPart + frac);

            state.hotTempC = packet[9];
            state.coldRunLevel = packet[10] & 0xFF;
            state.windRunLevel = packet[11] & 0xFF;
            state.rpm = (packet[12] & 0xFF) * 100 + (packet[13] & 0xFF);

            state.ledEnabled = (packet[14] & 0xFF) == 255;
            state.ledMode = packet[15] & 0xFF;
            int flags = packet[17] & 0xFF;
            state.protectionFlags = flags;
            state.freezeMode = (flags & 0x80) != 0;
            state.hasTelemetry = true;
            state.lastUpdateMs = System.currentTimeMillis();
            return true;
        } else if (cmd == 81 && packet.length >= 2) {
            state.ledMode = packet[1] & 0xFF;
            state.lastUpdateMs = System.currentTimeMillis();
            return true;
        }
        return false;
    }
}
