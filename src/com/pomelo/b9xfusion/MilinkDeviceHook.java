package com.pomelo.b9xfusion;

import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hooks com.milink.service:ui (融合设备中心) using structural runtime discovery
 * so obfuscated symbol renames across HyperOS / Milink updates do not break B9X integration.
 */
public final class MilinkDeviceHook {

    private static final String TARGET_PKG = "com.milink.service";
    private static final String ROOT_LAYOUT_CLS = "com.miui.circulate.world.view.ball.RootLayout";
    private static final String DELEGATE_ADAPTER_CLS = "com.milink.cardframelibrary.adapters.DelegateAdapter";
    private static final String ADAPTERS_PKG_PREFIX = "com.milink.cardframelibrary.adapters.";
    private static final String DEVICELIST_PKG_PREFIX = "com.miui.circulate.world.ui.devicelist.";
    private static final String FROZEN_LAYOUT_CLS = "com.miui.circulate.world.view.FrozenLayout";
    private static final String NOT_FIND_CARD_CLS = "com.miui.circulate.world.ui.help.NotFindCard";
    private static final String MIJIA_PKG_PREFIX = "com.xiaomi.smarthome.";

    private static final int TAG_IS_B9X = 0x7B900001;
    private static final int TAG_ORIG_BG = 0x7B900002;
    private static final int TAG_IDS_CACHE = 0x7B900003;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object HOOK_LOCK = new Object();

    private static volatile ClassLoader hostClassLoader;
    private static volatile WeakReference<Object> activeAdapterRef;
    private static volatile WeakReference<Object> activeDelegateAdapterRef;
    private static volatile WeakReference<Object> activePinAdapterRef;
    private static volatile WeakReference<Object> activeNearbyHeaderRef;
    private static volatile WeakReference<Object> activeMijiaSpacerRef;
    private static volatile WeakReference<Object> activeMijiaHeaderRef;
    private static volatile WeakReference<Object> activeRootLayoutRef;
    private static volatile WeakReference<Activity> activeActivityRef;

    private static volatile Field rootDelegateField;
    private static volatile Field rootViewTreeField;
    private static volatile Field rootNotFindCardField;
    private static volatile Field delegateListField;
    private static volatile Field delegateCountMapField;
    private static volatile Field nearbyListField;
    private static volatile Field wrapperVisibleField;

    private static volatile Class<?> hookedNearbyAdapterClass;
    private static volatile Class<?> hookedWrapperClass;

    private static volatile boolean listenerRegistered = false;
    private static volatile boolean loggedFirstBind = false;
    private static volatile boolean b9xCardShown = false;

    private MilinkDeviceHook() {
    }

    public static ClassLoader getHostClassLoader() {
        return hostClassLoader;
    }

    public static Object getViewTreeRoot() {
        Object rl = getRef(activeRootLayoutRef);
        Field f = rootViewTreeField;
        if (rl == null || f == null) {
            return null;
        }
        try {
            return f.get(rl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class CardViewIds {
        final int title;
        final int subTitle;
        final int ivSubTitle;
        final int ivItem;
        final int hostIconContainer;
        final int ivHostDevice;
        final int ivHostDeviceProgress;
        final int headsetStatusInclude;

        CardViewIds(Resources res) {
            this.title = res.getIdentifier("title", "id", TARGET_PKG);
            this.subTitle = res.getIdentifier("subTitle", "id", TARGET_PKG);
            this.ivSubTitle = res.getIdentifier("ivSubTitle", "id", TARGET_PKG);
            this.ivItem = res.getIdentifier("ivItem", "id", TARGET_PKG);
            this.hostIconContainer = res.getIdentifier("hostIconContainer", "id", TARGET_PKG);
            this.ivHostDevice = res.getIdentifier("ivHostDevice", "id", TARGET_PKG);
            this.ivHostDeviceProgress = res.getIdentifier("ivHostDeviceProgress", "id", TARGET_PKG);
            this.headsetStatusInclude = res.getIdentifier("headsetStatusInclude", "id", TARGET_PKG);
        }
    }

    public static void install(ClassLoader cl) {
        hostClassLoader = cl;
        ensureStateListener();
        try {
            hookRootLayout(cl);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        try {
            hookCirculateActivity(cl);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        XposedBridge.log("[B9xFusion] Hooks installed in com.milink.service");
    }

    private static Object getRef(WeakReference<Object> ref) {
        return ref != null ? ref.get() : null;
    }

    private static void ensureStateListener() {
        if (listenerRegistered) {
            return;
        }
        listenerRegistered = true;
        B9xBleController.get().addListener(new B9xBleController.Listener() {
            @Override
            public void onStateChanged(final B9xState state) {
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        Activity act = activeActivityRef != null ? activeActivityRef.get() : null;
                        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                            B9xDetailDialog.updateIfShowing(act, state);
                        }
                        boolean shouldShow = state != null && state.isConnected();
                        if (shouldShow != b9xCardShown) {
                            b9xCardShown = shouldShow;
                            refreshNearbySectionStructure();
                        } else if (b9xCardShown) {
                            refreshB9xCardItem();
                        }
                    }
                });
            }
        });
    }

    private static void hookRootLayout(ClassLoader cl) {
        Class<?> rootLayoutClass = XposedHelpers.findClassIfExists(ROOT_LAYOUT_CLS, cl);
        if (rootLayoutClass == null) {
            XposedBridge.log("[B9xFusion] RootLayout class not found");
            return;
        }
        resolveRootLayoutFields(rootLayoutClass);

        XposedBridge.hookAllConstructors(rootLayoutClass, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                onRootLayoutReady(param.thisObject);
            }
        });

        XposedBridge.hookAllMethods(rootLayoutClass, "onAttachedToWindow", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                onRootLayoutReady(param.thisObject);
            }
        });
    }

    private static void resolveRootLayoutFields(Class<?> rootLayoutClass) {
        for (Field f : rootLayoutClass.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Class<?> type = f.getType();
            String typeName = type.getName();
            if (DELEGATE_ADAPTER_CLS.equals(typeName) && rootDelegateField == null) {
                f.setAccessible(true);
                rootDelegateField = f;
            } else if (NOT_FIND_CARD_CLS.equals(typeName) && rootNotFindCardField == null) {
                f.setAccessible(true);
                rootNotFindCardField = f;
            } else if (typeName.startsWith(DEVICELIST_PKG_PREFIX) && rootViewTreeField == null) {
                if (hasFieldOfType(type, FROZEN_LAYOUT_CLS)) {
                    f.setAccessible(true);
                    rootViewTreeField = f;
                }
            }
        }
        if (rootDelegateField == null) {
            XposedBridge.log("[B9xFusion] Failed to resolve DelegateAdapter field on RootLayout");
        }
    }

    private static boolean hasFieldOfType(Class<?> cls, String targetTypeName) {
        for (Field f : cls.getDeclaredFields()) {
            if (targetTypeName.equals(f.getType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static void onRootLayoutReady(Object rootLayout) {
        if (rootLayout == null) {
            return;
        }
        activeRootLayoutRef = new WeakReference<>(rootLayout);
        Field delField = rootDelegateField;
        if (delField == null) {
            return;
        }
        Object delegateAdapter;
        try {
            delegateAdapter = delField.get(rootLayout);
        } catch (Throwable t) {
            XposedBridge.log(t);
            return;
        }
        if (delegateAdapter == null) {
            return;
        }
        activeDelegateAdapterRef = new WeakReference<>(delegateAdapter);

        if (delegateListField == null) {
            delegateListField = findSingleFieldAssignableTo(delegateAdapter.getClass(), List.class);
        }
        if (delegateListField == null) {
            XposedBridge.log("[B9xFusion] Failed to resolve sub-adapter list on DelegateAdapter");
            return;
        }

        List<?> subAdapters;
        try {
            Object raw = delegateListField.get(delegateAdapter);
            if (!(raw instanceof List)) {
                return;
            }
            subAdapters = (List<?>) raw;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return;
        }

        List<Integer> wrapperIndices = new ArrayList<>();
        for (int i = 0; i < subAdapters.size(); i++) {
            Object sub = subAdapters.get(i);
            if (isVisibleWrapper(sub)) {
                wrapperIndices.add(i);
            }
        }

        Object pinAdapter = null;
        Object nearbyHeader = null;
        Object nearbyAdapter = null;
        Object mijiaSpacer = null;
        Object mijiaHeader = null;

        if (wrapperIndices.size() >= 1) {
            int pIdx = wrapperIndices.get(0) + 1;
            if (pIdx < subAdapters.size()) {
                pinAdapter = subAdapters.get(pIdx);
            }
        }
        if (wrapperIndices.size() >= 2) {
            int hIdx = wrapperIndices.get(1);
            nearbyHeader = subAdapters.get(hIdx);
            if (hIdx + 1 < subAdapters.size()) {
                nearbyAdapter = subAdapters.get(hIdx + 1);
            }
        }
        if (wrapperIndices.size() >= 3) {
            mijiaSpacer = subAdapters.get(wrapperIndices.get(2));
        }
        if (wrapperIndices.size() >= 4) {
            mijiaHeader = subAdapters.get(wrapperIndices.get(3));
        }

        if (pinAdapter != null) {
            activePinAdapterRef = new WeakReference<>(pinAdapter);
        }
        if (nearbyHeader != null) {
            activeNearbyHeaderRef = new WeakReference<>(nearbyHeader);
        }
        if (nearbyAdapter != null) {
            activeAdapterRef = new WeakReference<>(nearbyAdapter);
        }
        if (mijiaSpacer != null) {
            activeMijiaSpacerRef = new WeakReference<>(mijiaSpacer);
        }
        if (mijiaHeader != null) {
            activeMijiaHeaderRef = new WeakReference<>(mijiaHeader);
        }

        if (delegateCountMapField == null) {
            Object probeKey = nearbyAdapter != null ? nearbyAdapter : nearbyHeader;
            if (probeKey != null) {
                delegateCountMapField = findCountMapField(delegateAdapter, probeKey);
            }
        }

        synchronized (HOOK_LOCK) {
            if (nearbyAdapter != null && hookedNearbyAdapterClass != nearbyAdapter.getClass()) {
                hookedNearbyAdapterClass = nearbyAdapter.getClass();
                installNearbyAdapterHooks(nearbyAdapter.getClass());
            }
            if (nearbyHeader != null && hookedWrapperClass != nearbyHeader.getClass()) {
                hookedWrapperClass = nearbyHeader.getClass();
                installVisibleWrapperHooks(nearbyHeader.getClass());
            }
        }
    }

    private static boolean isVisibleWrapper(Object sub) {
        if (sub == null) {
            return false;
        }
        Class<?> cls = sub.getClass();
        if (!cls.getName().startsWith(ADAPTERS_PKG_PREFIX)) {
            return false;
        }
        boolean hasBoolField = false;
        boolean hasDelegateField = false;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (f.getType() == boolean.class) {
                hasBoolField = true;
            } else if (f.getType().getName().startsWith(ADAPTERS_PKG_PREFIX)) {
                hasDelegateField = true;
            }
        }
        if (!hasBoolField || !hasDelegateField) {
            return false;
        }
        for (Method m : cls.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())
                    && m.getReturnType() == void.class
                    && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == boolean.class) {
                return true;
            }
        }
        return false;
    }

    private static Field findSingleFieldAssignableTo(Class<?> cls, Class<?> target) {
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && target.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static Field findCountMapField(Object delegateAdapter, Object probeKey) {
        for (Field f : delegateAdapter.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || !Map.class.isAssignableFrom(f.getType())) {
                continue;
            }
            f.setAccessible(true);
            try {
                Object val = f.get(delegateAdapter);
                if (val instanceof Map && ((Map<?, ?>) val).containsKey(probeKey)) {
                    return f;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void installNearbyAdapterHooks(Class<?> adapterClass) {
        if (nearbyListField == null) {
            nearbyListField = findSingleFieldAssignableTo(adapterClass, List.class);
        }
        if (nearbyListField == null) {
            XposedBridge.log("[B9xFusion] Failed to resolve List field on " + adapterClass.getName());
            return;
        }

        XposedHelpers.findAndHookMethod(adapterClass, "getItemCount", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!b9xCardShown) {
                    return;
                }
                Object res = param.getResult();
                if (res instanceof Integer) {
                    param.setResult(((Integer) res) + 1);
                }
            }
        });

        XposedBridge.hookAllMethods(adapterClass, "onBindViewHolder", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length < 2 || !(param.args[1] instanceof Integer)) {
                    return;
                }
                if (param.args.length == 3 && (param.args[2] instanceof List) && ((List<?>) param.args[2]).isEmpty()) {
                    return; // Let super.onBindViewHolder(holder, pos, emptyPayloads) delegate cleanly
                }
                activeAdapterRef = new WeakReference<>(param.thisObject);
                int pos = (Integer) param.args[1];
                int realSize = getRealNearbyCount(param.thisObject);
                if (realSize < 0) {
                    return;
                }

                Object holder = param.args[0];
                View itemView = (View) XposedHelpers.getObjectField(holder, "itemView");
                if (itemView == null) {
                    return;
                }

                if (b9xCardShown && pos == realSize) {
                    if (!loggedFirstBind) {
                        loggedFirstBind = true;
                        XposedBridge.log("[B9xFusion] First bind B9X card at pos=" + pos);
                    }
                    bindB9xCard(itemView);
                    param.setResult(null);
                } else {
                    restoreIfWasB9xCard(itemView);
                }
            }
        });

        XposedBridge.log("[B9xFusion] Dynamic nearbyAdapter hooked: " + adapterClass.getName()
                + " listField=" + nearbyListField.getName());
    }

    private static void installVisibleWrapperHooks(Class<?> wrapperClass) {
        if (wrapperVisibleField == null) {
            for (Field f : wrapperClass.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                    f.setAccessible(true);
                    wrapperVisibleField = f;
                    break;
                }
            }
        }
        int hookedCount = 0;
        for (Method m : wrapperClass.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    || m.getReturnType() != void.class
                    || m.getParameterCount() != 1
                    || m.getParameterTypes()[0] != boolean.class) {
                continue;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!b9xCardShown || param.args == null || param.args.length < 1) {
                        return;
                    }
                    Object self = param.thisObject;
                    if (self == getRef(activeNearbyHeaderRef)) {
                        boolean hasPins = getAdapterCount(getRef(activePinAdapterRef)) > 0;
                        boolean isMijia = hasMijiaContent(getRef(activeDelegateAdapterRef));
                        int activeSections = (hasPins ? 1 : 0) + 1 + (isMijia ? 1 : 0);
                        param.args[0] = activeSections >= 2;
                    } else if (self == getRef(activeMijiaSpacerRef)) {
                        param.args[0] = Boolean.TRUE;
                    } else if (self == getRef(activeMijiaHeaderRef)) {
                        if (hasMijiaContent(getRef(activeDelegateAdapterRef))) {
                            param.args[0] = Boolean.TRUE;
                        }
                    }
                }
            });
            hookedCount++;
        }
        XposedBridge.log("[B9xFusion] Dynamic VisibleWrapper hooked: " + wrapperClass.getName()
                + " boolField=" + (wrapperVisibleField != null ? wrapperVisibleField.getName() : "none")
                + " methods=" + hookedCount);
    }

    private static int getRealNearbyCount(Object nearbyAdapter) {
        Field listField = nearbyListField;
        if (nearbyAdapter == null || listField == null) {
            return -1;
        }
        try {
            Object raw = listField.get(nearbyAdapter);
            return raw instanceof List ? ((List<?>) raw).size() : 0;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static int getAdapterCount(Object adapter) {
        if (adapter == null) {
            return 0;
        }
        try {
            Object res = XposedHelpers.callMethod(adapter, "getItemCount");
            return res instanceof Integer ? (Integer) res : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean hasMijiaContent(Object delegateAdapter) {
        Field listField = delegateListField;
        if (delegateAdapter == null || listField == null) {
            return false;
        }
        try {
            Object raw = listField.get(delegateAdapter);
            if (!(raw instanceof List)) {
                return false;
            }
            for (Object sub : (List<?>) raw) {
                if (sub != null && sub.getClass().getName().startsWith(MIJIA_PKG_PREFIX)) {
                    if (getAdapterCount(sub) > 0) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void setWrapperVisible(Object wrapper, boolean visible) {
        Field f = wrapperVisibleField;
        if (wrapper == null || f == null) {
            return;
        }
        try {
            f.setBoolean(wrapper, visible);
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static void refreshNearbySectionStructure() {
        Object delegateAdapter = getRef(activeDelegateAdapterRef);
        Object nearbyAdapter = getRef(activeAdapterRef);
        Object nearbyHeader = getRef(activeNearbyHeaderRef);
        Object mijiaSpacer = getRef(activeMijiaSpacerRef);
        Object mijiaHeader = getRef(activeMijiaHeaderRef);
        Object pinAdapter = getRef(activePinAdapterRef);
        Object rootLayout = getRef(activeRootLayoutRef);

        boolean hasPins = getAdapterCount(pinAdapter) > 0;
        int realNearby = getRealNearbyCount(nearbyAdapter);
        boolean hasNearby = (realNearby > 0) || b9xCardShown;
        boolean isMijia = hasMijiaContent(delegateAdapter);
        int activeSections = (hasPins ? 1 : 0) + (hasNearby ? 1 : 0) + (isMijia ? 1 : 0);
        boolean multipleSections = activeSections >= 2;

        setWrapperVisible(nearbyHeader, hasNearby && multipleSections);
        setWrapperVisible(mijiaSpacer, hasPins || hasNearby);
        if (mijiaHeader != null && isMijia) {
            setWrapperVisible(mijiaHeader, multipleSections);
        }

        if (delegateAdapter != null) {
            try {
                if (delegateListField != null && delegateCountMapField != null) {
                    Object rawList = delegateListField.get(delegateAdapter);
                    Object rawMap = delegateCountMapField.get(delegateAdapter);
                    if (rawList instanceof List && rawMap instanceof Map) {
                        Map<Object, Integer> countMap = (Map<Object, Integer>) rawMap;
                        for (Object sub : (List<?>) rawList) {
                            if (sub != null) {
                                countMap.put(sub, getAdapterCount(sub));
                            }
                        }
                    }
                }
                XposedHelpers.callMethod(delegateAdapter, "notifyDataSetChanged");
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        } else if (nearbyAdapter != null) {
            try {
                XposedHelpers.callMethod(nearbyAdapter, "notifyDataSetChanged");
            } catch (Throwable ignored) {
            }
        }

        if (b9xCardShown && rootLayout != null && rootNotFindCardField != null) {
            try {
                Object notFind = rootNotFindCardField.get(rootLayout);
                if (notFind instanceof View && ((View) notFind).getVisibility() == View.VISIBLE) {
                    ((View) notFind).setVisibility(View.GONE);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void refreshB9xCardItem() {
        final Object adapter = getRef(activeAdapterRef);
        if (adapter == null || !b9xCardShown) {
            return;
        }
        try {
            int realSize = getRealNearbyCount(adapter);
            if (realSize >= 0) {
                XposedHelpers.callMethod(adapter, "notifyItemChanged", realSize);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hookCirculateActivity(ClassLoader cl) {
        Class<?> actClass = XposedHelpers.findClassIfExists(
                "com.miui.circulate.world.CirculateWorldActivity", cl);
        if (actClass == null) {
            XposedBridge.log("[B9xFusion] CirculateWorldActivity not found");
            return;
        }

        XposedBridge.hookAllMethods(actClass, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof Activity) {
                    Activity act = (Activity) param.thisObject;
                    activeActivityRef = new WeakReference<>(act);
                    B9xBleController ble = B9xBleController.get();
                    boolean shouldShow = ble.getStateSnapshot().isConnected();
                    if (shouldShow != b9xCardShown) {
                        b9xCardShown = shouldShow;
                        refreshNearbySectionStructure();
                    }
                    ble.onUiVisible(act);
                }
            }
        });

        XposedBridge.hookAllMethods(actClass, "onPause", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                B9xBleController.get().onUiHidden();
            }
        });

        XposedBridge.hookAllMethods(actClass, "onDestroy", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                B9xDetailDialog.dismissImmediate();
                B9xBleController.get().onUiHidden();
            }
        });

        hookHierarchyMethod(actClass, "dispatchKeyEvent", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!actClass.isInstance(param.thisObject) || !B9xDetailDialog.isShowing()) {
                    return;
                }
                KeyEvent event = (KeyEvent) param.args[0];
                if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        B9xDetailDialog.dismissAnimated();
                    }
                    param.setResult(Boolean.TRUE);
                }
            }
        }, KeyEvent.class);
    }

    private static void hookHierarchyMethod(Class<?> startClass, String name, XC_MethodHook hook, Class<?>... params) {
        Class<?> c = startClass;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                XposedBridge.hookMethod(m, hook);
                return;
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        XposedBridge.log("[B9xFusion] Method not found in hierarchy: " + startClass.getName() + "#" + name);
    }

    private static CardViewIds getCardViewIds(View itemView) {
        Object cached = itemView.getTag(TAG_IDS_CACHE);
        if (cached instanceof CardViewIds) {
            return (CardViewIds) cached;
        }
        CardViewIds ids = new CardViewIds(itemView.getResources());
        itemView.setTag(TAG_IDS_CACHE, ids);
        return ids;
    }

    private static void bindB9xCard(final View itemView) {
        final Context ctx = itemView.getContext();
        final B9xBleController ble = B9xBleController.get();
        final B9xState state = ble.getStateSnapshot();
        CardViewIds ids = getCardViewIds(itemView);

        itemView.animate().cancel();
        itemView.setAlpha(1.0f);
        itemView.setScaleX(1.0f);
        itemView.setScaleY(1.0f);
        itemView.setTranslationX(0.0f);
        itemView.setTranslationY(0.0f);
        itemView.setTag("nearby_flydigi_b9x");
        itemView.setTag(TAG_IS_B9X, Boolean.TRUE);

        if (ids.headsetStatusInclude != 0) {
            View headsetInclude = itemView.findViewById(ids.headsetStatusInclude);
            if (headsetInclude != null) {
                headsetInclude.setVisibility(View.GONE);
            }
        }

        if (ids.ivItem != 0) {
            ImageView ivItem = itemView.findViewById(ids.ivItem);
            if (ivItem != null) {
                ivItem.clearColorFilter();
                ivItem.setScaleType(ImageView.ScaleType.FIT_CENTER);
                ivItem.setImageDrawable(B9xArtwork.getCardIconDrawable(ctx));
            }
        }

        if (ids.title != 0) {
            TextView tvTitle = itemView.findViewById(ids.title);
            if (tvTitle != null) {
                setMilinkTextSize(tvTitle, 14.0f);
                tvTitle.setLayoutDirection(TextUtils.getLayoutDirectionFromLocale(Locale.getDefault()));
                tvTitle.setText("Flydigi B9X");
            }
        }

        ImageView ivSub = ids.ivSubTitle != 0 ? (ImageView) itemView.findViewById(ids.ivSubTitle) : null;
        TextView tvSub = ids.subTitle != 0 ? (TextView) itemView.findViewById(ids.subTitle) : null;
        if (ivSub != null) {
            ivSub.setVisibility(View.VISIBLE);
            int subIconColor = state.isCoolingOn() ? 0xFF66C2FF : 0xB3FFFFFF;
            ivSub.clearColorFilter();
            ivSub.setImageDrawable(B9xArtwork.createGlyphDrawable(B9xArtwork.GLYPH_SNOWFLAKE, subIconColor));
        }
        if (tvSub != null) {
            setMilinkTextSize(tvSub, 11.0f);
            tvSub.setVisibility(View.VISIBLE);
            if (state.isConnected() && state.hasTelemetry) {
                String modeOrStandby = state.isCoolingOn() ? state.runModeLabel() : "待机";
                tvSub.setText(String.format(Locale.US, "%.1f°C · %s", state.coldTempC, modeOrStandby));
            } else if (state.isConnected()) {
                tvSub.setText("已连接");
            } else if (state.isConnectingOrScanning()) {
                tvSub.setText("正在连接...");
            } else {
                tvSub.setText("点击连接");
            }
        }

        View toggleContainer = ids.hostIconContainer != 0 ? itemView.findViewById(ids.hostIconContainer) : null;
        ImageView ivToggle = ids.ivHostDevice != 0 ? (ImageView) itemView.findViewById(ids.ivHostDevice) : null;
        View progress = ids.ivHostDeviceProgress != 0 ? itemView.findViewById(ids.ivHostDeviceProgress) : null;

        if (toggleContainer != null) {
            if (toggleContainer.getTag(TAG_ORIG_BG) == null) {
                toggleContainer.setTag(TAG_ORIG_BG, toggleContainer.getBackground());
            }
            boolean coolingOn = state.isCoolingOn();
            toggleContainer.setVisibility(View.VISIBLE);
            toggleContainer.setBackground(B9xArtwork.createCardToggleBackground(coolingOn));

            if (state.isConnectingOrScanning()) {
                if (ivToggle != null) {
                    ivToggle.setVisibility(View.GONE);
                }
                if (progress != null) {
                    progress.setVisibility(View.VISIBLE);
                }
            } else {
                if (progress != null) {
                    progress.setVisibility(View.GONE);
                }
                if (ivToggle != null) {
                    ivToggle.setVisibility(View.VISIBLE);
                    ivToggle.clearColorFilter();
                    int pad = B9xArtwork.dp(ctx, 13);
                    ivToggle.setPadding(pad, pad, pad, pad);
                    ivToggle.setImageDrawable(B9xArtwork.createGlyphDrawable(
                            coolingOn ? B9xArtwork.GLYPH_SNOWFLAKE : B9xArtwork.GLYPH_POWER,
                            Color.WHITE));
                }
            }

            toggleContainer.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ble.toggleCooling(ctx);
                }
            });
        }

        itemView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Context dialogCtx = activeActivityRef != null && activeActivityRef.get() != null
                        ? activeActivityRef.get() : ctx;
                B9xDetailDialog.show(dialogCtx, ble);
            }
        });

        itemView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                ble.disconnectImmediately();
                B9xDetailDialog.launchFlydigiApp(ctx);
                return true;
            }
        });
    }

    private static void restoreIfWasB9xCard(View itemView) {
        if (!Boolean.TRUE.equals(itemView.getTag(TAG_IS_B9X))) {
            return;
        }
        itemView.setTag(TAG_IS_B9X, Boolean.FALSE);
        CardViewIds ids = getCardViewIds(itemView);
        if (ids.hostIconContainer != 0) {
            View toggleContainer = itemView.findViewById(ids.hostIconContainer);
            if (toggleContainer != null) {
                Object origBg = toggleContainer.getTag(TAG_ORIG_BG);
                if (origBg instanceof Drawable) {
                    toggleContainer.setBackground((Drawable) origBg);
                }
                toggleContainer.setOnClickListener(null);
            }
        }
        if (ids.ivHostDevice != 0) {
            ImageView ivToggle = itemView.findViewById(ids.ivHostDevice);
            if (ivToggle != null) {
                ivToggle.setPadding(0, 0, 0, 0);
                ivToggle.setImageDrawable(null);
            }
        }
        if (ids.ivSubTitle != 0) {
            ImageView ivSub = itemView.findViewById(ids.ivSubTitle);
            if (ivSub != null) {
                ivSub.setImageDrawable(null);
            }
        }
    }

    private static void setMilinkTextSize(TextView tv, float sp) {
        DisplayMetrics dm = tv.getResources().getDisplayMetrics();
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                Math.min(dm.scaledDensity * sp, sp * dm.density * 1.45f));
    }
}
