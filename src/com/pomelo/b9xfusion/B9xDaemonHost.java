package com.pomelo.b9xfusion;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hosts the B9X BLE GATT controller inside com.milink.service:subSystemHealth,
 * bridging control commands and state snapshots with com.milink.service:ui over same-UID IPC.
 */
public final class B9xDaemonHost {

    private static final String TAG = "B9xFusion";

    public static final String MILINK_PKG = "com.milink.service";
    public static final String SUBSYSTEM_SERVICE_CLS = "com.mi.health.subsystem.service.SubSystemService";
    public static final String ACTION_IPC_CMD = "com.pomelo.b9xfusion.IPC_CMD";
    public static final String ACTION_IPC_STATE = "com.pomelo.b9xfusion.IPC_STATE";
    public static final String ACTION_IPC_DAEMON_READY = "com.pomelo.b9xfusion.IPC_DAEMON_READY";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_BOOL = "b";
    public static final String EXTRA_INT = "i";

    private static final long UI_LEASE_TIMEOUT_MS = 35000L;

    private static final AtomicBoolean initialized = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Context appCtx;

    private static final Runnable uiLeaseTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (appCtx == null) {
                return;
            }
            B9xBleController ble = B9xBleController.get();
            ble.setDialogVisible(false, appCtx);
            ble.onUiHidden();
        }
    };

    private B9xDaemonHost() {
    }

    public static void install(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Context) {
                        init((Context) param.thisObject);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("[B9xFusion] DaemonHost Application.onCreate hook failed: " + t.getMessage());
        }

        if (cl != null) {
            Class<?> svcCls = XposedHelpers.findClassIfExists(SUBSYSTEM_SERVICE_CLS, cl);
            if (svcCls != null) {
                try {
                    XposedBridge.hookAllMethods(svcCls, "onCreate", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                init((Context) param.thisObject);
                            }
                        }
                    });
                } catch (Throwable t) {
                    XposedBridge.log("[B9xFusion] DaemonHost SubSystemService.onCreate hook failed: " + t.getMessage());
                }
            }
        }
    }

    private static void init(Context ctx) {
        if (ctx == null || !initialized.compareAndSet(false, true)) {
            return;
        }
        Context app = ctx.getApplicationContext();
        appCtx = app != null ? app : ctx;

        final B9xBleController ble = B9xBleController.get();
        ble.addListener(new B9xBleController.Listener() {
            @Override
            public void onStateChanged(B9xState state) {
                broadcastState(ACTION_IPC_STATE, state);
            }
        });

        BroadcastReceiver cmdReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, final Intent intent) {
                if (intent == null || !ACTION_IPC_CMD.equals(intent.getAction())) {
                    return;
                }
                final String cmd = intent.getStringExtra(EXTRA_CMD);
                if (cmd == null || cmd.isEmpty()) {
                    return;
                }
                final boolean bVal = intent.getBooleanExtra(EXTRA_BOOL, false);
                final int iVal = intent.getIntExtra(EXTRA_INT, -1);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        handleCommand(ble, cmd, bVal, iVal);
                    }
                });
            }
        };

        IntentFilter filter = new IntentFilter(ACTION_IPC_CMD);
        if (Build.VERSION.SDK_INT >= 33) {
            appCtx.registerReceiver(cmdReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            appCtx.registerReceiver(cmdReceiver, filter);
        }

        broadcastState(ACTION_IPC_DAEMON_READY, ble.getStateSnapshot());
        Log.i(TAG, "[B9xFusion] DaemonHost initialized in :subSystemHealth");
        XposedBridge.log("[B9xFusion] DaemonHost initialized in :subSystemHealth");
    }

    private static void refreshUiLease() {
        MAIN.removeCallbacks(uiLeaseTimeoutRunnable);
        MAIN.postDelayed(uiLeaseTimeoutRunnable, UI_LEASE_TIMEOUT_MS);
    }

    private static void cancelUiLease() {
        MAIN.removeCallbacks(uiLeaseTimeoutRunnable);
    }

    private static void broadcastState(String action, B9xState state) {
        if (appCtx == null || state == null) {
            return;
        }
        try {
            Intent out = new Intent(action);
            out.setPackage(MILINK_PKG);
            state.writeToIntent(out);
            appCtx.sendBroadcast(out);
        } catch (Throwable t) {
            Log.w(TAG, "DaemonHost broadcast failed: " + t.getMessage());
        }
    }

    private static void handleCommand(B9xBleController ble, String cmd, boolean bVal, int iVal) {
        if (appCtx == null) {
            return;
        }
        switch (cmd) {
            case "ping":
                broadcastState(ACTION_IPC_STATE, ble.getStateSnapshot());
                break;
            case "ui_visible":
                refreshUiLease();
                ble.onUiVisible(appCtx);
                broadcastState(ACTION_IPC_STATE, ble.getStateSnapshot());
                break;
            case "ui_heartbeat":
                refreshUiLease();
                break;
            case "ui_hidden":
                cancelUiLease();
                ble.onUiHidden();
                break;
            case "dialog_visible":
                if (bVal) {
                    refreshUiLease();
                }
                ble.setDialogVisible(bVal, appCtx);
                if (bVal) {
                    broadcastState(ACTION_IPC_STATE, ble.getStateSnapshot());
                }
                break;
            case "ensure_connected":
                ble.ensureConnected(appCtx);
                break;
            case "disconnect_immediately":
                cancelUiLease();
                ble.disconnectImmediately();
                break;
            case "toggle_cooling":
                ble.toggleCooling(appCtx);
                break;
            case "set_cooling":
                ble.setCooling(bVal);
                break;
            case "set_mode_smart":
                if (iVal < 0) {
                    ble.setModeSmart();
                } else {
                    ble.setModeSmart(iVal);
                }
                break;
            case "set_mode_manual":
                if (iVal < 0) {
                    ble.setModeManualRemembered();
                } else {
                    ble.setModeManual(iVal);
                }
                break;
            case "set_mode_overclock":
                ble.setModeOverclock();
                break;
            case "set_led_flow":
                ble.setLedFlow();
                break;
            case "set_led_always_on":
                ble.setLedAlwaysOn();
                break;
            case "set_led_off":
                ble.setLedOff();
                break;
            default:
                break;
        }
    }
}
