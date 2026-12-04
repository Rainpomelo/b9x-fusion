package com.pomelo.b9xfusion;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * On-demand BLE GATT controller for Flydigi B9X inside com.milink.service.
 */
public final class B9xBleController {

    public interface Listener {
        void onStateChanged(B9xState state);
    }

    private static final String TAG = "B9xFusion";
    private static final String PREFS_NAME = "b9x_fusion_prefs";
    private static final String KEY_LAST_MAC = "last_b9x_mac";
    private static final String KEY_LAST_NAME = "last_b9x_name";
    private static final String KEY_LAST_MANUAL_COLD = "last_manual_cold";
    private static final String KEY_LAST_SMART_PRESET = "last_smart_preset";
    private static final String KEY_OVERCLOCK_MEMORY = "overclock_memory_enabled";

    private static final long SCAN_TIMEOUT_MS = 4000L;
    private static final long CONNECT_TIMEOUT_MS = 6000L;
    private static final long POLL_INTERVAL_MS = 1500L;
    private static final long WRITE_SPACING_MS = 45L;
    private static final long COMMAND_LOCK_MS = 1600L;
    private static final long CLIENT_HEARTBEAT_MS = 20000L;
    private static final long DAEMON_WAKE_MS = 700L;
    private static final long DAEMON_FALLBACK_MS = 2200L;
    private static final int DEFAULT_MANUAL_COLD = 155;

    private static volatile B9xBleController instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private final ArrayDeque<byte[]> writeQueue = new ArrayDeque<>();
    private final B9xState state = new B9xState();

    private WeakReference<Context> appContextRef;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeChar;
    private BluetoothGattCharacteristic notifyChar;
    private BluetoothLeScanner activeScanner;
    private ScanCallback activeScanCallback;

    private boolean isWriting = false;
    private boolean uiVisible = false;
    private boolean dialogVisible = false;
    private volatile long modeLockUntilMs = 0L;
    private volatile long ledLockUntilMs = 0L;
    private volatile long coolingLockUntilMs = 0L;
    private boolean overclockReassertedThisSession = false;
    private volatile boolean remoteClientMode = false;
    private volatile boolean clientReceiverRegistered = false;
    private volatile boolean daemonConfirmed = false;
    private boolean wakeServiceAttempted = false;

    private final Runnable scanTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            stopScan();
            if (state.connState == B9xState.ConnState.SCANNING) {
                state.connState = B9xState.ConnState.DISCONNECTED;
                notifyListeners();
            }
        }
    };

    private final Runnable connectTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (state.connState == B9xState.ConnState.CONNECTING) {
                Log.w(TAG, "GATT connect timed out after " + CONNECT_TIMEOUT_MS + "ms");
                disconnectInternal(true);
            }
        }
    };

    private final Runnable rebootRetryRunnable = new Runnable() {
        @Override
        public void run() {
            Context ctx = getAppContext();
            if (ctx != null && (uiVisible || dialogVisible) && state.connState == B9xState.ConnState.DISCONNECTED) {
                ensureConnected(ctx);
            }
        }
    };

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (state.isConnected() && writeChar != null && (uiVisible || dialogVisible)) {
                enqueueWrite(B9xProtocol.requestState());
                mainHandler.postDelayed(this, POLL_INTERVAL_MS);
            }
        }
    };

    private final Runnable commandRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (state.isConnected() && writeChar != null) {
                enqueueWrite(B9xProtocol.requestState());
            }
        }
    };

    private final Runnable overclockReassertRunnable = new Runnable() {
        @Override
        public void run() {
            if (state.isConnected() && !state.freezeMode && state.isCoolingOn()
                    && getSavedOverclockMemory(getAppContext())) {
                setModeOverclock();
            }
        }
    };

    private final Runnable clientHeartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            Context ctx = getAppContext();
            if (remoteClientMode && ctx != null && (uiVisible || dialogVisible)) {
                sendIpcCmd(ctx, "ui_heartbeat", null, null);
                mainHandler.postDelayed(this, CLIENT_HEARTBEAT_MS);
            }
        }
    };

    private final Runnable daemonWakeRunnable = new Runnable() {
        @Override
        public void run() {
            Context ctx = getAppContext();
            if (!remoteClientMode || daemonConfirmed || ctx == null) {
                return;
            }
            if (!wakeServiceAttempted) {
                wakeServiceAttempted = true;
                try {
                    Intent svc = new Intent();
                    svc.setComponent(new ComponentName(
                            B9xDaemonHost.MILINK_PKG, B9xDaemonHost.SUBSYSTEM_SERVICE_CLS));
                    ctx.startService(svc);
                } catch (Throwable t) {
                    Log.w(TAG, "Wake SubSystemService failed: " + t.getMessage());
                }
            }
            if (uiVisible) {
                sendIpcCmd(ctx, "ui_visible", null, null);
            } else if (dialogVisible) {
                sendIpcCmd(ctx, "dialog_visible", Boolean.TRUE, null);
            } else {
                sendIpcCmd(ctx, "ping", null, null);
            }
        }
    };

    private final Runnable daemonFallbackRunnable = new Runnable() {
        @Override
        public void run() {
            if (!remoteClientMode || daemonConfirmed) {
                return;
            }
            Log.w(TAG, "DaemonHost in :subSystemHealth did not respond within "
                    + DAEMON_FALLBACK_MS + "ms; falling back to local BLE in :ui");
            mainHandler.removeCallbacks(clientHeartbeatRunnable);
            remoteClientMode = false;
            Context ctx = getAppContext();
            if (ctx != null && (uiVisible || dialogVisible)) {
                ensureConnected(ctx);
                if (state.isConnected()) {
                    startPolling();
                }
            }
        }
    };

    private final Runnable writePumpFallbackRunnable = new Runnable() {
        @Override
        public void run() {
            isWriting = false;
            pumpWriteQueue();
        }
    };

    private B9xBleController() {
    }

    public static B9xBleController get() {
        if (instance == null) {
            synchronized (B9xBleController.class) {
                if (instance == null) {
                    instance = new B9xBleController();
                }
            }
        }
        return instance;
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public B9xState getStateSnapshot() {
        return state.copy();
    }

    private Context getAppContext() {
        return appContextRef != null ? appContextRef.get() : null;
    }

    private void rememberContext(Context context) {
        if (context != null) {
            Context app = context.getApplicationContext();
            appContextRef = new WeakReference<>(app != null ? app : context);
        }
    }

    public void enableRemoteClientMode() {
        remoteClientMode = true;
    }

    private void ensureClientReceiver(Context context) {
        if (clientReceiverRegistered || context == null) {
            return;
        }
        synchronized (this) {
            if (clientReceiverRegistered) {
                return;
            }
            Context app = context.getApplicationContext();
            Context target = app != null ? app : context;
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, final Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    final String action = intent.getAction();
                    if (!B9xDaemonHost.ACTION_IPC_STATE.equals(action)
                            && !B9xDaemonHost.ACTION_IPC_DAEMON_READY.equals(action)) {
                        return;
                    }
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!remoteClientMode && gatt != null) {
                                return;
                            }
                            daemonConfirmed = true;
                            mainHandler.removeCallbacks(daemonWakeRunnable);
                            mainHandler.removeCallbacks(daemonFallbackRunnable);
                            B9xState.readFromIntent(intent, state);
                            notifyListeners();
                            if (B9xDaemonHost.ACTION_IPC_DAEMON_READY.equals(action)) {
                                Context cur = getAppContext();
                                if (cur != null) {
                                    if (uiVisible) {
                                        sendIpcCmd(cur, "ui_visible", null, null);
                                    }
                                    if (dialogVisible) {
                                        sendIpcCmd(cur, "dialog_visible", Boolean.TRUE, null);
                                    }
                                }
                            }
                        }
                    });
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(B9xDaemonHost.ACTION_IPC_STATE);
            filter.addAction(B9xDaemonHost.ACTION_IPC_DAEMON_READY);
            if (Build.VERSION.SDK_INT >= 33) {
                target.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                target.registerReceiver(receiver, filter);
            }
            clientReceiverRegistered = true;
        }
    }

    private void sendIpcCmd(Context context, String cmd, Boolean bVal, Integer iVal) {
        Context target = context != null ? context : getAppContext();
        if (target == null || cmd == null) {
            return;
        }
        try {
            Context app = target.getApplicationContext();
            Context sender = app != null ? app : target;
            Intent intent = new Intent(B9xDaemonHost.ACTION_IPC_CMD);
            intent.setPackage(B9xDaemonHost.MILINK_PKG);
            intent.putExtra(B9xDaemonHost.EXTRA_CMD, cmd);
            if (bVal != null) {
                intent.putExtra(B9xDaemonHost.EXTRA_BOOL, bVal.booleanValue());
            }
            if (iVal != null) {
                intent.putExtra(B9xDaemonHost.EXTRA_INT, iVal.intValue());
            }
            sender.sendBroadcast(intent);
        } catch (Throwable t) {
            Log.w(TAG, "sendIpcCmd(" + cmd + ") failed: " + t.getMessage());
        }
    }

    private void scheduleClientTimers() {
        mainHandler.removeCallbacks(clientHeartbeatRunnable);
        mainHandler.postDelayed(clientHeartbeatRunnable, CLIENT_HEARTBEAT_MS);
        if (!daemonConfirmed) {
            mainHandler.removeCallbacks(daemonWakeRunnable);
            mainHandler.postDelayed(daemonWakeRunnable, DAEMON_WAKE_MS);
            mainHandler.removeCallbacks(daemonFallbackRunnable);
            mainHandler.postDelayed(daemonFallbackRunnable, DAEMON_FALLBACK_MS);
        }
    }

    public void onUiVisible(Context context) {
        rememberContext(context);
        uiVisible = true;
        if (remoteClientMode) {
            ensureClientReceiver(context);
            sendIpcCmd(context, "ui_visible", null, null);
            scheduleClientTimers();
            return;
        }
        ensureConnected(context);
        if (state.isConnected()) {
            startPolling();
        }
    }

    public void onUiHidden() {
        uiVisible = false;
        if (remoteClientMode) {
            if (!dialogVisible) {
                mainHandler.removeCallbacks(clientHeartbeatRunnable);
                mainHandler.removeCallbacks(daemonWakeRunnable);
                mainHandler.removeCallbacks(daemonFallbackRunnable);
                sendIpcCmd(getAppContext(), "ui_hidden", null, null);
            }
            return;
        }
        if (!dialogVisible) {
            onBackgrounded();
        }
    }

    public void setDialogVisible(boolean visible, Context context) {
        rememberContext(context);
        dialogVisible = visible;
        if (remoteClientMode) {
            ensureClientReceiver(context);
            sendIpcCmd(context, "dialog_visible", Boolean.valueOf(visible), null);
            if (visible) {
                scheduleClientTimers();
            } else if (!uiVisible) {
                mainHandler.removeCallbacks(clientHeartbeatRunnable);
                mainHandler.removeCallbacks(daemonWakeRunnable);
                mainHandler.removeCallbacks(daemonFallbackRunnable);
            }
            return;
        }
        if (visible) {
            ensureConnected(context);
            if (state.isConnected()) {
                startPolling();
            }
        } else if (!uiVisible) {
            onBackgrounded();
        }
    }

    private void onBackgrounded() {
        mainHandler.removeCallbacks(rebootRetryRunnable);
        stopScan();
        stopPolling();
        if (state.connState == B9xState.ConnState.SCANNING
                || state.connState == B9xState.ConnState.CONNECTING) {
            disconnectInternal(true);
        }
    }

    public void disconnectImmediately() {
        uiVisible = false;
        dialogVisible = false;
        if (remoteClientMode) {
            mainHandler.removeCallbacks(clientHeartbeatRunnable);
            mainHandler.removeCallbacks(daemonWakeRunnable);
            mainHandler.removeCallbacks(daemonFallbackRunnable);
            sendIpcCmd(getAppContext(), "disconnect_immediately", null, null);
            return;
        }
        mainHandler.removeCallbacks(rebootRetryRunnable);
        disconnectInternal(true);
    }

    public void ensureConnected(Context context) {
        rememberContext(context);
        if (context == null) {
            return;
        }
        if (remoteClientMode) {
            ensureClientReceiver(context);
            sendIpcCmd(context, "ensure_connected", null, null);
            if (!daemonConfirmed) {
                mainHandler.removeCallbacks(daemonWakeRunnable);
                mainHandler.postDelayed(daemonWakeRunnable, DAEMON_WAKE_MS);
            }
            return;
        }
        mainHandler.removeCallbacks(rebootRetryRunnable);

        if (state.connState == B9xState.ConnState.CONNECTED) {
            if (writeChar != null) {
                enqueueWrite(B9xProtocol.requestState());
            }
            return;
        }
        if (state.connState == B9xState.ConnState.CONNECTING || state.connState == B9xState.ConnState.SCANNING) {
            return;
        }

        BluetoothManager bm = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm == null) {
            return;
        }
        BluetoothAdapter adapter = bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            state.connState = B9xState.ConnState.DISCONNECTED;
            state.hasTelemetry = false;
            notifyListeners();
            return;
        }

        try {
            // Check already GATT-connected devices
            List<BluetoothDevice> connected = bm.getConnectedDevices(BluetoothProfile.GATT);
            if (connected != null) {
                for (BluetoothDevice dev : connected) {
                    if (isB9xDevice(dev, null, getSavedMac(context))) {
                        connectDevice(context, dev);
                        return;
                    }
                }
            }

            // Use bounded 4s balanced scan instead of low-latency continuous scan
            BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner != null) {
                startScan(context, scanner);
            } else {
                state.connState = B9xState.ConnState.DISCONNECTED;
                notifyListeners();
            }
        } catch (SecurityException se) {
            Log.w(TAG, "BLE permission denied: " + se.getMessage());
            state.connState = B9xState.ConnState.DISCONNECTED;
            notifyListeners();
        } catch (Throwable t) {
            Log.e(TAG, "ensureConnected failed", t);
            state.connState = B9xState.ConnState.DISCONNECTED;
            notifyListeners();
        }
    }

    private void startScan(final Context context, BluetoothLeScanner scanner) {
        stopScan();
        activeScanner = scanner;
        state.connState = B9xState.ConnState.SCANNING;
        notifyListeners();

        final String savedMac = getSavedMac(context);
        activeScanCallback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                if (result == null || result.getDevice() == null) {
                    return;
                }
                final BluetoothDevice device = result.getDevice();
                final ScanRecord record = result.getScanRecord();
                if (isB9xDevice(device, record, savedMac)) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (state.connState == B9xState.ConnState.SCANNING) {
                                stopScan();
                                connectDevice(context, device);
                            }
                        }
                    });
                }
            }

            @Override
            public void onScanFailed(int errorCode) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        stopScan();
                        if (state.connState == B9xState.ConnState.SCANNING) {
                            state.connState = B9xState.ConnState.DISCONNECTED;
                            notifyListeners();
                        }
                    }
                });
            }
        };

        try {
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                    .build();
            scanner.startScan(null, settings, activeScanCallback);
            mainHandler.removeCallbacks(scanTimeoutRunnable);
            mainHandler.postDelayed(scanTimeoutRunnable, SCAN_TIMEOUT_MS);
        } catch (SecurityException | IllegalStateException e) {
            Log.w(TAG, "startScan failed: " + e.getMessage());
            activeScanCallback = null;
            state.connState = B9xState.ConnState.DISCONNECTED;
            notifyListeners();
        }
    }

    private void stopScan() {
        mainHandler.removeCallbacks(scanTimeoutRunnable);
        if (activeScanner != null && activeScanCallback != null) {
            try {
                activeScanner.stopScan(activeScanCallback);
            } catch (Throwable ignored) {
            }
        }
        activeScanCallback = null;
        activeScanner = null;
    }

    private boolean isB9xDevice(BluetoothDevice device, ScanRecord record, String savedMac) {
        if (device == null) {
            return false;
        }
        String addr = device.getAddress();
        if (addr != null && !savedMac.isEmpty() && savedMac.equalsIgnoreCase(addr)) {
            return true;
        }
        String name = null;
        try {
            name = device.getName();
        } catch (SecurityException ignored) {
        }
        if ((name == null || name.isEmpty()) && record != null) {
            name = record.getDeviceName();
        }
        if (name != null) {
            String upper = name.toUpperCase(Locale.US);
            if (upper.contains("B9X") || (upper.contains("FLYDIGI") && upper.contains("B9"))) {
                return true;
            }
        }
        if (record != null) {
            List<ParcelUuid> uuids = record.getServiceUuids();
            if (uuids != null) {
                for (ParcelUuid pu : uuids) {
                    if (B9xProtocol.SERVICE_UUID.equals(pu.getUuid())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void connectDevice(Context context, BluetoothDevice device) {
        closeGattOnly();
        state.connState = B9xState.ConnState.CONNECTING;
        try {
            String n = device.getName();
            if (n != null && !n.trim().isEmpty()) {
                state.deviceName = n.trim();
            }
        } catch (SecurityException ignored) {
        }
        if (device.getAddress() != null) {
            state.macAddress = device.getAddress();
        }
        notifyListeners();

        mainHandler.removeCallbacks(connectTimeoutRunnable);
        mainHandler.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS);

        try {
            gatt = device.connectGatt(context.getApplicationContext(), false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) {
                mainHandler.removeCallbacks(connectTimeoutRunnable);
                state.connState = B9xState.ConnState.DISCONNECTED;
                notifyListeners();
            }
        } catch (SecurityException e) {
            Log.w(TAG, "connectGatt failed: " + e.getMessage());
            mainHandler.removeCallbacks(connectTimeoutRunnable);
            state.connState = B9xState.ConnState.DISCONNECTED;
            notifyListeners();
        }
    }

    private void closeGattOnly() {
        mainHandler.removeCallbacks(connectTimeoutRunnable);
        mainHandler.removeCallbacks(overclockReassertRunnable);
        overclockReassertedThisSession = false;
        stopPolling();
        mainHandler.removeCallbacks(commandRefreshRunnable);
        mainHandler.removeCallbacks(writePumpFallbackRunnable);
        writeQueue.clear();
        isWriting = false;
        writeChar = null;
        notifyChar = null;
        if (gatt != null) {
            try {
                gatt.disconnect();
            } catch (Throwable ignored) {
            }
            try {
                gatt.close();
            } catch (Throwable ignored) {
            }
            gatt = null;
        }
    }

    private void disconnectInternal(boolean clearTelemetry) {
        stopScan();
        closeGattOnly();
        state.connState = B9xState.ConnState.DISCONNECTED;
        if (clearTelemetry) {
            state.hasTelemetry = false;
        }
        notifyListeners();
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(final BluetoothGatt g, final int status, final int newState) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (g != gatt) {
                        return;
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        try {
                            BluetoothDevice dev = g.getDevice();
                            if (dev != null && dev.getAddress() != null) {
                                saveDevice(getAppContext(), dev.getAddress(), state.deviceName);
                            }
                            g.discoverServices();
                        } catch (SecurityException e) {
                            disconnectInternal(true);
                        }
                        return;
                    }
                    if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                        boolean wasConnected = state.isConnected();
                        boolean unexpected = (status != BluetoothGatt.GATT_SUCCESS);
                        disconnectInternal(true);
                        if (wasConnected && unexpected && (uiVisible || dialogVisible)) {
                            mainHandler.removeCallbacks(rebootRetryRunnable);
                            mainHandler.postDelayed(rebootRetryRunnable, 1800L);
                        }
                    }
                }
            });
        }

        @Override
        public void onServicesDiscovered(final BluetoothGatt g, final int status) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (g != gatt || status != BluetoothGatt.GATT_SUCCESS) {
                        disconnectInternal(true);
                        return;
                    }
                    BluetoothGattService svc = g.getService(B9xProtocol.SERVICE_UUID);
                    if (svc == null) {
                        Log.w(TAG, "FFE0 service not found on device");
                        disconnectInternal(true);
                        return;
                    }
                    writeChar = svc.getCharacteristic(B9xProtocol.WRITE_CHAR_UUID);
                    notifyChar = svc.getCharacteristic(B9xProtocol.NOTIFY_CHAR_UUID);
                    if (writeChar == null || notifyChar == null) {
                        Log.w(TAG, "FFE1/FFE4 characteristics missing");
                        disconnectInternal(true);
                        return;
                    }
                    try {
                        g.setCharacteristicNotification(notifyChar, true);
                        BluetoothGattDescriptor cccd = notifyChar.getDescriptor(B9xProtocol.CCCD_UUID);
                        if (cccd != null) {
                            if (Build.VERSION.SDK_INT >= 33) {
                                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                            } else {
                                cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                                g.writeDescriptor(cccd);
                            }
                        } else {
                            onReadyAfterCccd();
                        }
                        mainHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (g == gatt && state.connState == B9xState.ConnState.CONNECTING) {
                                    onReadyAfterCccd();
                                }
                            }
                        }, 300L);
                    } catch (SecurityException e) {
                        disconnectInternal(true);
                    }
                }
            });
        }

        @Override
        public void onDescriptorWrite(final BluetoothGatt g, BluetoothGattDescriptor descriptor, final int status) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (g == gatt && state.connState != B9xState.ConnState.CONNECTED) {
                        onReadyAfterCccd();
                    }
                }
            });
        }

        @Override
        public void onCharacteristicWrite(final BluetoothGatt g, BluetoothGattCharacteristic characteristic, int status) {
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (g == gatt) {
                        mainHandler.removeCallbacks(writePumpFallbackRunnable);
                        isWriting = false;
                        pumpWriteQueue();
                    }
                }
            }, WRITE_SPACING_MS);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic, final byte[] value) {
            handleNotification(g, value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
            byte[] val = characteristic != null ? characteristic.getValue() : null;
            handleNotification(g, val);
        }
    };

    private void handleNotification(final BluetoothGatt g, final byte[] value) {
        if (value == null || value.length == 0) {
            return;
        }
        final byte[] copy = value.clone();
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (g != gatt) {
                    return;
                }
                long now = android.os.SystemClock.uptimeMillis();
                boolean prevFreezeMode = state.freezeMode;
                int prevRunMode = state.runMode;
                int prevSmartPreset = state.smartPreset;
                int prevColdLevel = state.coldLevel;
                int prevWindLevel = state.windLevel;
                int prevTargetTemp = state.targetTemp;
                boolean prevLedEnabled = state.ledEnabled;
                int prevLedMode = state.ledMode;
                int prevColdRunLevel = state.coldRunLevel;
                int prevRpm = state.rpm;
                boolean prevCoolingOn = state.isCoolingOn();

                if (B9xProtocol.parseNotification(copy, state)) {
                    if (now < modeLockUntilMs) {
                        boolean wasSmart = !prevFreezeMode && (prevRunMode == B9xState.RUN_MODE_SMART
                                || prevRunMode == B9xState.RUN_MODE_EXP_SMART);
                        boolean wasManual = !prevFreezeMode && (prevRunMode == B9xState.RUN_MODE_MANUAL
                                || prevRunMode == B9xState.RUN_MODE_CUSTOM);
                        boolean modeConfirmed = state.freezeMode == prevFreezeMode
                                && state.runMode == prevRunMode
                                && (!wasSmart || state.smartPreset == prevSmartPreset)
                                && (!wasManual || Math.abs(state.coldLevel - prevColdLevel) <= 2);
                        if (modeConfirmed) {
                            modeLockUntilMs = 0L;
                        } else {
                            state.freezeMode = prevFreezeMode;
                            state.runMode = prevRunMode;
                            state.smartPreset = prevSmartPreset;
                            state.coldLevel = prevColdLevel;
                            state.windLevel = prevWindLevel;
                            state.targetTemp = prevTargetTemp;
                        }
                    }
                    if (now < ledLockUntilMs) {
                        boolean ledConfirmed = (state.ledEnabled == prevLedEnabled)
                                && (!prevLedEnabled || state.ledMode == prevLedMode);
                        if (ledConfirmed) {
                            ledLockUntilMs = 0L;
                        } else {
                            state.ledEnabled = prevLedEnabled;
                            state.ledMode = prevLedMode;
                        }
                    }
                    if (now < coolingLockUntilMs) {
                        if (state.isCoolingOn() == prevCoolingOn) {
                            coolingLockUntilMs = 0L;
                        } else {
                            state.coldRunLevel = prevColdRunLevel;
                            state.rpm = prevRpm;
                        }
                    }
                    if (state.hasTelemetry && !overclockReassertedThisSession) {
                        overclockReassertedThisSession = true;
                        if (now >= modeLockUntilMs && !state.freezeMode && state.isCoolingOn()
                                && getSavedOverclockMemory(getAppContext())) {
                            mainHandler.removeCallbacks(overclockReassertRunnable);
                            mainHandler.postDelayed(overclockReassertRunnable, 250L);
                        }
                    }
                    notifyListeners();
                }
            }
        });
    }

    private void onReadyAfterCccd() {
        mainHandler.removeCallbacks(connectTimeoutRunnable);
        overclockReassertedThisSession = false;
        if (gatt == null || writeChar == null) {
            return;
        }
        state.connState = B9xState.ConnState.CONNECTED;
        notifyListeners();
        enqueueWrite(B9xProtocol.requestState());
        startPolling();
    }

    private void startPolling() {
        mainHandler.removeCallbacks(pollRunnable);
        if (state.isConnected() && (uiVisible || dialogVisible)) {
            mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS);
        }
    }

    private void deferPolling() {
        mainHandler.removeCallbacks(pollRunnable);
        if (state.isConnected() && (uiVisible || dialogVisible)) {
            mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS);
        }
    }

    private void stopPolling() {
        mainHandler.removeCallbacks(pollRunnable);
    }

    private void enqueueWrite(byte[] payload) {
        if (payload == null || gatt == null || writeChar == null) {
            return;
        }
        writeQueue.addLast(payload);
        pumpWriteQueue();
    }

    private void pumpWriteQueue() {
        if (isWriting || gatt == null || writeChar == null) {
            return;
        }
        byte[] next = writeQueue.pollFirst();
        if (next == null) {
            return;
        }
        isWriting = true;
        int props = writeChar.getProperties();
        int writeType = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        try {
            boolean dispatched;
            if (Build.VERSION.SDK_INT >= 33) {
                int rc = gatt.writeCharacteristic(writeChar, next, writeType);
                dispatched = (rc == 0);
            } else {
                writeChar.setWriteType(writeType);
                writeChar.setValue(next);
                dispatched = gatt.writeCharacteristic(writeChar);
            }
            if (!dispatched) {
                isWriting = false;
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        pumpWriteQueue();
                    }
                }, WRITE_SPACING_MS);
            } else {
                mainHandler.removeCallbacks(writePumpFallbackRunnable);
                mainHandler.postDelayed(writePumpFallbackRunnable, 250L);
            }
        } catch (SecurityException e) {
            isWriting = false;
            disconnectInternal(true);
        }
    }

    private void notifyListeners() {
        B9xState snapshot = state.copy();
        for (Listener listener : listeners) {
            try {
                listener.onStateChanged(snapshot);
            } catch (Throwable t) {
                Log.e(TAG, "Listener error", t);
            }
        }
    }

    private void sendCommandAndRefresh(byte[]... cmds) {
        deferPolling();
        mainHandler.removeCallbacks(commandRefreshRunnable);
        for (byte[] c : cmds) {
            enqueueWrite(c);
        }
        mainHandler.postDelayed(commandRefreshRunnable, 400L);
    }

    // ---- Public B9X controls ----

    public void toggleCooling(Context context) {
        if (remoteClientMode) {
            rememberContext(context);
            ensureClientReceiver(context);
            sendIpcCmd(context, "toggle_cooling", null, null);
            return;
        }
        if (!state.isConnected()) {
            ensureConnected(context);
            return;
        }
        setCooling(!state.isCoolingOn());
    }

    public void setCooling(boolean enabled) {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_cooling", Boolean.valueOf(enabled), null);
            return;
        }
        if (!state.isConnected()) {
            ensureConnected(getAppContext());
            return;
        }
        coolingLockUntilMs = android.os.SystemClock.uptimeMillis() + COMMAND_LOCK_MS;
        if (enabled) {
            sendCommandAndRefresh(
                    B9xProtocol.setColdEnabled(true),
                    B9xProtocol.setWindEnabled(true)
            );
            state.coldRunLevel = Math.max(1, state.coldLevel);
            if (state.rpm == 0) {
                state.rpm = state.windLevel;
            }
        } else {
            saveOverclockMemory(getAppContext(), false);
            sendCommandAndRefresh(
                    B9xProtocol.setColdEnabled(false),
                    B9xProtocol.setWindEnabled(false)
            );
            state.coldRunLevel = 0;
            state.rpm = 0;
        }
        notifyListeners();
    }

    public void setModeSmart() {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_mode_smart", null, -1);
            return;
        }
        setModeSmart(getSavedSmartPreset(getAppContext()));
    }

    public void setModeSmart(int smartPreset) {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_mode_smart", null, smartPreset);
            return;
        }
        if (!state.isConnected()) {
            return;
        }
        int preset = (smartPreset == B9xState.SMART_PRESET_EXTREME)
                ? B9xState.SMART_PRESET_EXTREME
                : B9xState.SMART_PRESET_QUIET;
        saveSmartPreset(getAppContext(), preset);
        saveOverclockMemory(getAppContext(), false);
        modeLockUntilMs = android.os.SystemClock.uptimeMillis() + COMMAND_LOCK_MS;
        boolean wasFreeze = state.freezeMode;
        state.freezeMode = false;
        state.runMode = B9xState.RUN_MODE_SMART;
        state.smartPreset = preset;
        if (preset == B9xState.SMART_PRESET_EXTREME) {
            state.coldLevel = 175;
            state.windLevel = 5500;
            state.targetTemp = 0;
        } else {
            state.coldLevel = 145;
            state.windLevel = 4000;
            state.targetTemp = 6;
        }
        notifyListeners();
        byte[] frame = B9xProtocol.setRunModeSmart(preset);
        if (wasFreeze) {
            sendCommandAndRefresh(B9xProtocol.setFreezeMode(false), frame);
        } else {
            sendCommandAndRefresh(frame);
        }
    }

    public void setModeManualRemembered() {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_mode_manual", null, -1);
            return;
        }
        setModeManual(getSavedManualCold(getAppContext()));
    }

    public void setModeManual(int coldLevel) {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_mode_manual", null, coldLevel);
            return;
        }
        if (!state.isConnected()) {
            return;
        }
        int clamped = B9xProtocol.clamp(coldLevel, B9xProtocol.COLD_MIN, B9xProtocol.COLD_MAX);
        saveManualCold(getAppContext(), clamped);
        saveOverclockMemory(getAppContext(), false);
        modeLockUntilMs = android.os.SystemClock.uptimeMillis() + COMMAND_LOCK_MS;
        boolean wasFreeze = state.freezeMode;
        state.freezeMode = false;
        state.runMode = B9xState.RUN_MODE_MANUAL;
        state.coldLevel = clamped;
        notifyListeners();
        if (wasFreeze) {
            sendCommandAndRefresh(B9xProtocol.setFreezeMode(false), B9xProtocol.setRunModeManual(clamped));
        } else {
            sendCommandAndRefresh(B9xProtocol.setRunModeManual(clamped));
        }
    }

    public void setModeOverclock() {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_mode_overclock", null, null);
            return;
        }
        if (!state.isConnected()) {
            return;
        }
        saveOverclockMemory(getAppContext(), true);
        modeLockUntilMs = android.os.SystemClock.uptimeMillis() + COMMAND_LOCK_MS;
        state.freezeMode = true;
        state.coldLevel = B9xProtocol.COLD_MAX;
        notifyListeners();
        sendCommandAndRefresh(B9xProtocol.setFreezeMode(true));
    }

    public void setLedFlow() {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_led_flow", null, null);
            return;
        }
        if (!state.isConnected()) {
            return;
        }
        ledLockUntilMs = android.os.SystemClock.uptimeMillis() + COMMAND_LOCK_MS;
        state.ledEnabled = true;
        state.ledMode = B9xState.LED_MODE_FLOW;
        notifyListeners();
        deferPolling();
        mainHandler.removeCallbacks(commandRefreshRunnable);
        enqueueWrite(B9xProtocol.setLightEnabled(true));
        for (byte[] f : B9xProtocol.setLedModeFrames(B9xState.LED_MODE_FLOW)) {
            enqueueWrite(f);
        }
        mainHandler.postDelayed(commandRefreshRunnable, 400L);
    }

    public void setLedAlwaysOn() {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_led_always_on", null, null);
            return;
        }
        if (!state.isConnected()) {
            return;
        }
        ledLockUntilMs = android.os.SystemClock.uptimeMillis() + COMMAND_LOCK_MS;
        state.ledEnabled = true;
        state.ledMode = B9xState.LED_MODE_ALWAYS_ON;
        notifyListeners();
        deferPolling();
        mainHandler.removeCallbacks(commandRefreshRunnable);
        enqueueWrite(B9xProtocol.setLightEnabled(true));
        for (byte[] f : B9xProtocol.setLedModeFrames(B9xState.LED_MODE_ALWAYS_ON)) {
            enqueueWrite(f);
        }
        mainHandler.postDelayed(commandRefreshRunnable, 400L);
    }

    public void setLedOff() {
        if (remoteClientMode) {
            sendIpcCmd(getAppContext(), "set_led_off", null, null);
            return;
        }
        if (!state.isConnected()) {
            return;
        }
        ledLockUntilMs = android.os.SystemClock.uptimeMillis() + COMMAND_LOCK_MS;
        state.ledEnabled = false;
        notifyListeners();
        sendCommandAndRefresh(B9xProtocol.setLightEnabled(false));
    }

    public int getSavedManualCold() {
        return getSavedManualCold(getAppContext());
    }

    public int getSavedSmartPreset() {
        return getSavedSmartPreset(getAppContext());
    }

    private int getSavedManualCold(Context context) {
        if (context == null) {
            return DEFAULT_MANUAL_COLD;
        }
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return B9xProtocol.clamp(sp.getInt(KEY_LAST_MANUAL_COLD, DEFAULT_MANUAL_COLD),
                    B9xProtocol.COLD_MIN, B9xProtocol.COLD_MAX);
        } catch (Throwable ignored) {
            return DEFAULT_MANUAL_COLD;
        }
    }

    private void saveManualCold(Context context, int coldLevel) {
        if (context == null) {
            return;
        }
        try {
            int clamped = B9xProtocol.clamp(coldLevel, B9xProtocol.COLD_MIN, B9xProtocol.COLD_MAX);
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putInt(KEY_LAST_MANUAL_COLD, clamped).apply();
        } catch (Throwable ignored) {
        }
    }

    private int getSavedSmartPreset(Context context) {
        if (context == null) {
            return B9xState.SMART_PRESET_QUIET;
        }
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int p = sp.getInt(KEY_LAST_SMART_PRESET, B9xState.SMART_PRESET_QUIET);
            return (p == B9xState.SMART_PRESET_EXTREME)
                    ? B9xState.SMART_PRESET_EXTREME
                    : B9xState.SMART_PRESET_QUIET;
        } catch (Throwable ignored) {
            return B9xState.SMART_PRESET_QUIET;
        }
    }

    private void saveSmartPreset(Context context, int preset) {
        if (context == null) {
            return;
        }
        try {
            int normalized = (preset == B9xState.SMART_PRESET_EXTREME)
                    ? B9xState.SMART_PRESET_EXTREME
                    : B9xState.SMART_PRESET_QUIET;
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putInt(KEY_LAST_SMART_PRESET, normalized).apply();
        } catch (Throwable ignored) {
        }
    }

    private boolean getSavedOverclockMemory(Context context) {
        if (context == null) {
            return false;
        }
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return sp.getBoolean(KEY_OVERCLOCK_MEMORY, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void saveOverclockMemory(Context context, boolean enabled) {
        if (context == null) {
            return;
        }
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putBoolean(KEY_OVERCLOCK_MEMORY, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    private String getSavedMac(Context context) {
        if (context == null) {
            return "";
        }
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return sp.getString(KEY_LAST_MAC, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void saveDevice(Context context, String mac, String name) {
        if (context == null || mac == null || mac.isEmpty()) {
            return;
        }
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit()
                    .putString(KEY_LAST_MAC, mac)
                    .putString(KEY_LAST_NAME, name != null ? name : "Flydigi B9X")
                    .apply();
        } catch (Throwable ignored) {
        }
    }
}
