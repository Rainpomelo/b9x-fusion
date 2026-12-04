package com.pomelo.b9xfusion;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed module entry point. Strictly scoped to com.milink.service:ui and self-check in MainActivity.
 */
public final class B9xFusionHook implements IXposedHookZygoteInit, IXposedHookLoadPackage {

    private static final String SELF_PKG = "com.pomelo.b9xfusion";
    private static final String MILINK_PKG = "com.milink.service";

    @Override
    public void initZygote(StartupParam startupParam) {
        if (startupParam != null) {
            B9xArtwork.setModulePath(startupParam.modulePath);
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        if (SELF_PKG.equals(lpparam.packageName)) {
            hookSelfActive(lpparam.classLoader);
            return;
        }
        if (MILINK_PKG.equals(lpparam.packageName)) {
            if (lpparam.processName != null && lpparam.processName.endsWith(":subSystemHealth")) {
                try {
                    XposedBridge.log("[B9xFusion] Hooking daemon process: " + lpparam.processName);
                    B9xDaemonHost.install(lpparam.classLoader);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            } else if (lpparam.processName == null || lpparam.processName.endsWith(":ui")) {
                try {
                    XposedBridge.log("[B9xFusion] Hooking UI process: " + lpparam.processName);
                    B9xBleController.get().enableRemoteClientMode();
                    MilinkDeviceHook.install(lpparam.classLoader);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        }
    }

    private void hookSelfActive(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    SELF_PKG + ".MainActivity", cl, "isModuleActive", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.TRUE);
                        }
                    });
        } catch (Throwable ignored) {
        }
    }
}
