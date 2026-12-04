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
import java.util.List;
import java.util.Locale;

/**
 * Hooks com.milink.service:ui (融合设备中心) to surface Flydigi B9X as a native nearby device card
 * alongside REDMI Buds 8 Pro, with live temperature/cooling status, quick toggle,
 * and native view-tree/Folme/MaterialUtils integration.
 */
public final class MilinkDeviceHook {

    private static final String TARGET_PKG = "com.milink.service";
    private static final int TAG_IS_B9X = 0x7B900001;
    private static final int TAG_ORIG_BG = 0x7B900002;
    private static final int TAG_IDS_CACHE = 0x7B900003;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile ClassLoader hostClassLoader;
    private static volatile WeakReference<Object> activeAdapterRef;
    private static volatile WeakReference<Object> activeRootLayoutRef;
    private static volatile WeakReference<Activity> activeActivityRef;
    private static volatile boolean listenerRegistered = false;
    private static volatile boolean loggedFirstBind = false;
    private static volatile boolean b9xCardShown = false;

    private MilinkDeviceHook() {
    }

    public static ClassLoader getHostClassLoader() {
        return hostClassLoader;
    }

    public static Object getViewTreeRoot() {
        Object rl = activeRootLayoutRef != null ? activeRootLayoutRef.get() : null;
        if (rl == null) {
            return null;
        }
        try {
            return XposedHelpers.getObjectField(rl, "C");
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
        hookNearbyAdapter(cl);
        hookRootLayoutHeaders(cl);
        hookCirculateActivity(cl);
        XposedBridge.log("[B9xFusion] Hooks installed in com.milink.service");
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

    private static void refreshNearbySectionStructure() {
        Object adapter = activeAdapterRef != null ? activeAdapterRef.get() : null;
        Object rootLayout = activeRootLayoutRef != null ? activeRootLayoutRef.get() : null;
        if (rootLayout != null) {
            try {
                Object delegateAdapter = XposedHelpers.getObjectField(rootLayout, "L");
                if (delegateAdapter != null) {
                    XposedHelpers.callMethod(delegateAdapter, "A");
                    try {
                        if (adapter != null) {
                            XposedHelpers.callMethod(adapter, "notifyDataSetChanged");
                        }
                        XposedHelpers.callMethod(rootLayout, "S2", true);
                    } finally {
                        XposedHelpers.callMethod(delegateAdapter, "C");
                    }
                    try {
                        XposedHelpers.callMethod(rootLayout, "T2");
                        XposedHelpers.callMethod(rootLayout, "z1");
                    } catch (Throwable ignored) {
                    }
                    return;
                }
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }
        if (adapter != null) {
            try {
                XposedHelpers.callMethod(adapter, "notifyDataSetChanged");
            } catch (Throwable ignored) {
            }
        }
        if (rootLayout != null) {
            try {
                XposedHelpers.callMethod(rootLayout, "S2", false);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void refreshB9xCardItem() {
        final Object adapter = activeAdapterRef != null ? activeAdapterRef.get() : null;
        if (adapter == null || !b9xCardShown) {
            return;
        }
        try {
            List<?> list = (List<?>) XposedHelpers.getObjectField(adapter, "I");
            int realSize = list == null ? 0 : list.size();
            XposedHelpers.callMethod(adapter, "notifyItemChanged", realSize);
        } catch (Throwable ignored) {
        }
    }

    private static void hookNearbyAdapter(ClassLoader cl) {
        Class<?> adapterClass = XposedHelpers.findClassIfExists(
                "com.miui.circulate.world.view.ball.a0", cl);
        if (adapterClass == null) {
            XposedBridge.log("[B9xFusion] Nearby adapter class a0 not found");
            return;
        }

        XposedBridge.hookAllConstructors(adapterClass, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                activeAdapterRef = new WeakReference<>(param.thisObject);
            }
        });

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

        // Hook all 2-arg and 3-arg onBindViewHolder methods cleanly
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
                List<?> list = (List<?>) XposedHelpers.getObjectField(param.thisObject, "I");
                int realSize = list == null ? 0 : list.size();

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
    }

    private static void hookRootLayoutHeaders(ClassLoader cl) {
        Class<?> rootLayoutClass = XposedHelpers.findClassIfExists(
                "com.miui.circulate.world.view.ball.RootLayout", cl);
        if (rootLayoutClass == null) {
            XposedBridge.log("[B9xFusion] RootLayout class not found");
            return;
        }

        XposedBridge.hookAllConstructors(rootLayoutClass, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                activeRootLayoutRef = new WeakReference<>(param.thisObject);
            }
        });

        XposedBridge.hookAllMethods(rootLayoutClass, "onAttachedToWindow", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                activeRootLayoutRef = new WeakReference<>(param.thisObject);
            }
        });

        XposedHelpers.findAndHookMethod(rootLayoutClass, "S2", boolean.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                activeRootLayoutRef = new WeakReference<>(param.thisObject);
                if (!b9xCardShown) {
                    return;
                }
                try {
                    boolean silent = (Boolean) param.args[0];
                    List<?> pins = null;
                    try {
                        pins = (List<?>) XposedHelpers.getObjectField(param.thisObject, "x0");
                    } catch (Throwable ignored) {
                    }
                    Object nearbyHeader = XposedHelpers.getObjectField(param.thisObject, "P");
                    Object mijiaMgr = XposedHelpers.getObjectField(param.thisObject, "Q");

                    boolean hasPins = pins != null && !pins.isEmpty();
                    boolean isMijiaActive = mijiaMgr != null && Boolean.TRUE.equals(XposedHelpers.callMethod(mijiaMgr, "X"));
                    int activeSections = (hasPins ? 1 : 0) + 1 + (isMijiaActive ? 1 : 0);
                    boolean multipleSections = activeSections >= 2;

                    if (nearbyHeader != null) {
                        XposedHelpers.callMethod(nearbyHeader, silent ? "T" : "S", multipleSections);
                    }
                    if (mijiaMgr != null) {
                        XposedHelpers.callMethod(mijiaMgr, "p0", true, silent);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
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

        XposedHelpers.findAndHookMethod(actClass, "dispatchKeyEvent", KeyEvent.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!B9xDetailDialog.isShowing()) {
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
        });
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
