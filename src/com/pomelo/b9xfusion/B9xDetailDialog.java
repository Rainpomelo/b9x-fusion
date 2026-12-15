package com.pomelo.b9xfusion;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 1:1 HyperOS 4 in-window frosted-glass popup overlay for Flydigi B9X inside CirculateWorldActivity,
 * matching native REDMI Buds 8 Pro glass material (MaterialUtils + BlurUtils),
 * background view-tree fade (t.h()/t.m()), and Folme spring curves.
 */
public final class B9xDetailDialog {

    private static final String TAG = "B9xFusion";
    private static final String FLYDIGI_PKG = "com.fdg.flashplay.farsee";
    private static final String FALLBACK_COOLER_PKG = "com.magcooler.binghuan.x";
    private static final int COLOR_BLUE = 0xFF2074FF;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static FrameLayout activeOverlay;
    private static Holder activeHolder;
    private static boolean isDismissing = false;
    private static Runnable pendingRemoveRunnable;

    private B9xDetailDialog() {
    }

    private static final class Holder {
        Context context;
        ClassLoader hostCl;
        B9xBleController ble;
        boolean preview;
        ViewGroup hostRoot;
        FrameLayout overlay;
        View card;
        final List<View> materialViews = new ArrayList<>();

        TextView subtitleView;
        View heroGlowView;
        ImageView heroImageView;
        View toggleBadgeView;
        ImageView toggleBadgeIcon;
        TextView toggleTitleView;
        TextView toggleHintView;
        View sliderCardView;
        TextView sliderValueView;
        CapsuleSlider sliderView;
        View smartSubWrap;
        SegmentedPill smartSubPill;
        SegmentedPill modePill;
        SegmentedPill ledPill;
        boolean draggingSlider;
        long sliderLockUntilMs;
        int manualColdCache = 155;
        B9xState previewState;
    }

    public static boolean isShowing() {
        return activeOverlay != null && activeOverlay.isAttachedToWindow();
    }

    public static void show(final Context context, final B9xBleController ble) {
        if (context == null || ble == null) {
            return;
        }
        showInternal(context, ble, false);
    }

    public static void showPreview(final Context context) {
        if (context == null) {
            return;
        }
        showInternal(context, null, true);
    }

    private static B9xState createInitialPreviewState() {
        B9xState s = new B9xState();
        s.connState = B9xState.ConnState.CONNECTED;
        s.hasTelemetry = true;
        s.coldTempC = 8.5f;
        s.hotTempC = 36;
        s.runMode = B9xState.RUN_MODE_SMART;
        s.coldLevel = 155;
        s.coldRunLevel = 155;
        s.windLevel = 4500;
        s.rpm = 4500;
        s.targetTemp = 6;
        s.ledEnabled = true;
        s.ledMode = B9xState.LED_MODE_FLOW;
        return s;
    }

    private static void showInternal(final Context context, final B9xBleController ble, final boolean preview) {
        Activity activity = context instanceof Activity ? (Activity) context : null;
        if (activity == null) {
            return;
        }
        ViewGroup root = activity.findViewById(android.R.id.content);
        if (root == null) {
            return;
        }

        // Clean up any previous overlay immediately before mounting a fresh one
        dismissImmediate();

        final ClassLoader hostCl = preview ? null : MilinkDeviceHook.getHostClassLoader();

        final Holder h = new Holder();
        h.context = context;
        h.hostCl = hostCl;
        h.ble = ble;
        h.preview = preview;
        h.hostRoot = root;
        if (preview) {
            h.previewState = createInitialPreviewState();
        }

        // Transparent in-window backdrop; native CirculateWorldActivity uses t.h() to fade out cards
        // while keeping blurred wallpaper cleanly visible behind our panel.
        FrameLayout overlay = new FrameLayout(context);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setBackgroundColor(preview ? 0x66000000 : Color.TRANSPARENT);
        overlay.setClickable(true);
        overlay.setFocusableInTouchMode(true);
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissAnimated();
            }
        });
        h.overlay = overlay;

        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        boolean isLandscape = dm.widthPixels > dm.heightPixels;
        int cardWidth = isLandscape
                ? Math.min(B9xArtwork.dp(context, 420), Math.round(dm.widthPixels * 0.56f))
                : Math.min(B9xArtwork.dp(context, 360), Math.round(dm.widthPixels * 0.89f));
        int maxCardHeight = isLandscape
                ? Math.max(B9xArtwork.dp(context, 240), dm.heightPixels - B9xArtwork.dp(context, 28))
                : Math.max(B9xArtwork.dp(context, 300), dm.heightPixels - B9xArtwork.dp(context, 72));

        final MaxHeightFrameLayout cardShell = new MaxHeightFrameLayout(context, maxCardHeight);
        cardShell.setClickable(true);
        h.card = cardShell;

        final LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        int padH = B9xArtwork.dp(context, isLandscape ? 20 : 22);
        int padTop = B9xArtwork.dp(context, isLandscape ? 16 : 22);
        int padBot = B9xArtwork.dp(context, isLandscape ? 16 : 20);
        card.setPadding(padH, padTop, padH, padBot);
        card.setClickable(true);

        // 1. Header block
        TextView titleTv = new TextView(context);
        titleTv.setText("Flydigi B9X");
        titleTv.setTextColor(0xF5FFFFFF);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(titleTv);

        TextView subTv = new TextView(context);
        subTv.setTextColor(0xB8FFFFFF);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        subTv.setPadding(0, B9xArtwork.dp(context, 4), 0, 0);
        card.addView(subTv);
        h.subtitleView = subTv;

        // 2. Hero cooler graphic with radial ice glow
        FrameLayout heroFrame = new FrameLayout(context);
        int heroDp = isLandscape ? 100 : 148;
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                B9xArtwork.dp(context, heroDp), B9xArtwork.dp(context, heroDp));
        heroLp.gravity = Gravity.CENTER_HORIZONTAL;
        heroLp.topMargin = B9xArtwork.dp(context, isLandscape ? 4 : 12);
        heroLp.bottomMargin = B9xArtwork.dp(context, isLandscape ? 8 : 14);
        heroFrame.setLayoutParams(heroLp);

        View glowView = new View(context);
        glowView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        heroFrame.addView(glowView);
        h.heroGlowView = glowView;

        ImageView heroIv = new ImageView(context);
        int heroPad = B9xArtwork.dp(context, 10);
        heroIv.setPadding(heroPad, heroPad, heroPad, heroPad);
        heroIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        heroIv.setImageBitmap(B9xArtwork.getHeroBitmap(context));
        heroIv.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        heroFrame.addView(heroIv);
        h.heroImageView = heroIv;
        card.addView(heroFrame);

        // 3. Quick Cooling Toggle Pill (matching "响铃查找")
        LinearLayout toggleCard = createSubCard(h, 62, 20f);
        toggleCard.setOrientation(LinearLayout.HORIZONTAL);
        toggleCard.setGravity(Gravity.CENTER_VERTICAL);
        int tp = B9xArtwork.dp(context, 16);
        toggleCard.setPadding(tp, 0, tp, 0);

        FrameLayout badgeWrap = new FrameLayout(context);
        int badgeSize = B9xArtwork.dp(context, 36);
        badgeWrap.setLayoutParams(new LinearLayout.LayoutParams(badgeSize, badgeSize));
        ImageView badgeIv = new ImageView(context);
        int iconPad = B9xArtwork.dp(context, 7);
        badgeIv.setPadding(iconPad, iconPad, iconPad, iconPad);
        badgeIv.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        badgeWrap.addView(badgeIv);
        h.toggleBadgeView = badgeWrap;
        h.toggleBadgeIcon = badgeIv;
        toggleCard.addView(badgeWrap);

        TextView toggleTitle = new TextView(context);
        toggleTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        toggleTitle.setTextColor(0xF5FFFFFF);
        LinearLayout.LayoutParams ttLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        ttLp.leftMargin = B9xArtwork.dp(context, 14);
        toggleTitle.setLayoutParams(ttLp);
        toggleCard.addView(toggleTitle);
        h.toggleTitleView = toggleTitle;

        TextView toggleHint = new TextView(context);
        toggleHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        toggleHint.setTextColor(0x99FFFFFF);
        toggleCard.addView(toggleHint);
        h.toggleHintView = toggleHint;

        toggleCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (preview) {
                    boolean nextOn = !h.previewState.isCoolingOn();
                    h.previewState.coldRunLevel = nextOn ? Math.max(92, h.previewState.coldLevel) : 0;
                    h.previewState.rpm = nextOn ? 4500 : 0;
                    h.previewState.coldTempC = nextOn ? 8.5f : 26.2f;
                    bind(context, h, h.previewState);
                } else {
                    ble.toggleCooling(context);
                }
            }
        });
        card.addView(toggleCard);

        // 4. Run Mode Segmented Pill (matching "噪声控制")
        card.addView(createSectionLabel(context, "散热模式"));
        SegmentedPill modePill = new SegmentedPill(
                context, hostCl, h.materialViews,
                new String[]{"智能变频", "固定功率", "超频模式"},
                null,
                new int[]{B9xArtwork.GLYPH_SMART, B9xArtwork.GLYPH_MANUAL, B9xArtwork.GLYPH_TURBO},
                new SegmentedPill.OnSelectListener() {
                    @Override
                    public void onSelected(int index) {
                        if (preview) {
                            if (index == 0) {
                                h.previewState.freezeMode = false;
                                h.previewState.runMode = B9xState.RUN_MODE_SMART;
                                if (h.previewState.smartPreset == B9xState.SMART_PRESET_EXTREME) {
                                    h.previewState.coldLevel = 175;
                                    h.previewState.rpm = 5500;
                                    h.previewState.targetTemp = 0;
                                } else {
                                    h.previewState.coldLevel = 145;
                                    h.previewState.rpm = 4000;
                                    h.previewState.targetTemp = 6;
                                }
                            } else if (index == 1) {
                                h.previewState.freezeMode = false;
                                h.previewState.runMode = B9xState.RUN_MODE_MANUAL;
                                h.previewState.coldLevel = h.manualColdCache;
                                h.previewState.rpm = 4500;
                            } else {
                                h.previewState.freezeMode = true;
                                h.previewState.runMode = B9xState.RUN_MODE_OVERCLOCK;
                                h.previewState.coldLevel = B9xProtocol.COLD_MAX;
                                h.previewState.rpm = 5700;
                            }
                            bind(context, h, h.previewState);
                            return;
                        }
                        if (!ensureOnlineForAction(context, ble)) {
                            return;
                        }
                        if (index == 0) {
                            ble.setModeSmart();
                        } else if (index == 1) {
                            ble.setModeManualRemembered();
                        } else {
                            ble.setModeOverclock();
                        }
                    }
                });
        card.addView(modePill);
        h.modePill = modePill;

        // 5a. Smart Sub-Mode Segmented Pill (only shown in 智能变频 mode)
        LinearLayout smartSubWrap = new LinearLayout(context);
        smartSubWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sswLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sswLp.topMargin = B9xArtwork.dp(context, 10);
        smartSubWrap.setLayoutParams(sswLp);

        SegmentedPill smartSubPill = new SegmentedPill(
                context, hostCl, h.materialViews,
                new String[]{"静音", "极寒"},
                new String[]{"噪音控制优先", "散热效果优先"},
                new int[]{B9xArtwork.GLYPH_SMART, B9xArtwork.GLYPH_SNOWFLAKE},
                new SegmentedPill.OnSelectListener() {
                    @Override
                    public void onSelected(int index) {
                        int preset = (index == 1)
                                ? B9xState.SMART_PRESET_EXTREME
                                : B9xState.SMART_PRESET_QUIET;
                        if (preview) {
                            h.previewState.freezeMode = false;
                            h.previewState.runMode = B9xState.RUN_MODE_SMART;
                            h.previewState.smartPreset = preset;
                            if (preset == B9xState.SMART_PRESET_EXTREME) {
                                h.previewState.coldLevel = 175;
                                h.previewState.rpm = 5500;
                                h.previewState.targetTemp = 0;
                            } else {
                                h.previewState.coldLevel = 145;
                                h.previewState.rpm = 4000;
                                h.previewState.targetTemp = 6;
                            }
                            bind(context, h, h.previewState);
                            return;
                        }
                        if (!ensureOnlineForAction(context, ble)) {
                            return;
                        }
                        ble.setModeSmart(preset);
                    }
                });
        smartSubWrap.addView(smartSubPill);
        card.addView(smartSubWrap);
        h.smartSubWrap = smartSubWrap;
        h.smartSubPill = smartSubPill;

        // 5b. Cooling Power Slider Card (only shown in 固定功率 mode)
        LinearLayout sliderCard = createSubCard(h, ViewGroup.LayoutParams.WRAP_CONTENT, 20f);
        h.sliderCardView = sliderCard;
        sliderCard.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams scLp = (LinearLayout.LayoutParams) sliderCard.getLayoutParams();
        scLp.topMargin = B9xArtwork.dp(context, 10);
        sliderCard.setLayoutParams(scLp);
        int spH = B9xArtwork.dp(context, 16);
        int spV = B9xArtwork.dp(context, 14);
        sliderCard.setPadding(spH, spV, spH, spV);

        LinearLayout sliderHeader = new LinearLayout(context);
        sliderHeader.setOrientation(LinearLayout.HORIZONTAL);
        sliderHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView sliderLabel = new TextView(context);
        sliderLabel.setText("制冷功率");
        sliderLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sliderLabel.setTextColor(0xE0FFFFFF);
        sliderLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        sliderHeader.addView(sliderLabel);

        TextView sliderVal = new TextView(context);
        sliderVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sliderVal.setTextColor(0x99FFFFFF);
        sliderHeader.addView(sliderVal);
        h.sliderValueView = sliderVal;
        sliderCard.addView(sliderHeader);

        final CapsuleSlider slider = new CapsuleSlider(context, hostCl, h.materialViews);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, B9xArtwork.dp(context, 34));
        slLp.topMargin = B9xArtwork.dp(context, 12);
        slider.setLayoutParams(slLp);
        slider.setListener(new CapsuleSlider.OnChangeListener() {
            @Override
            public void onRejectedTouch() {
                if (!preview && ble != null) {
                    Toast.makeText(context, "未连接散热器，正在尝试重连...", Toast.LENGTH_SHORT).show();
                    ble.ensureConnected(context);
                }
            }

            @Override
            public void onDragStart() {
                h.draggingSlider = true;
                h.sliderLockUntilMs = SystemClock.uptimeMillis() + 1800L;
            }

            @Override
            public void onProgressChanged(int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                int level = B9xState.percentToColdLevel(progress);
                h.sliderValueView.setText(progress + "% · " + level + "档");
                h.sliderLockUntilMs = SystemClock.uptimeMillis() + 1800L;
                if (preview) {
                    h.manualColdCache = level;
                    h.previewState.coldLevel = level;
                }
            }

            @Override
            public void onDragEnd(int progress) {
                h.draggingSlider = false;
                h.sliderLockUntilMs = SystemClock.uptimeMillis() + 1800L;
                int level = B9xState.percentToColdLevel(progress);
                h.sliderValueView.setText(progress + "% · " + level + "档");
                if (preview) {
                    h.manualColdCache = level;
                    h.previewState.freezeMode = false;
                    h.previewState.runMode = B9xState.RUN_MODE_MANUAL;
                    h.previewState.coldLevel = level;
                    h.previewState.coldRunLevel = level;
                    bind(context, h, h.previewState);
                    return;
                }
                ble.setModeManual(level);
            }
        });
        sliderCard.addView(slider);
        h.sliderView = slider;
        card.addView(sliderCard);

        // 6. RGB Lighting Segmented Pill (matching "空间音频")
        card.addView(createSectionLabel(context, "RGB 灯效"));
        SegmentedPill ledPill = new SegmentedPill(
                context, hostCl, h.materialViews,
                new String[]{"流光", "常亮", "关闭"},
                null,
                new int[]{B9xArtwork.GLYPH_LED_FLOW, B9xArtwork.GLYPH_LED_SOLID, B9xArtwork.GLYPH_LED_OFF},
                new SegmentedPill.OnSelectListener() {
                    @Override
                    public void onSelected(int index) {
                        if (preview) {
                            if (index == 0) {
                                h.previewState.ledEnabled = true;
                                h.previewState.ledMode = B9xState.LED_MODE_FLOW;
                            } else if (index == 1) {
                                h.previewState.ledEnabled = true;
                                h.previewState.ledMode = B9xState.LED_MODE_ALWAYS_ON;
                            } else {
                                h.previewState.ledEnabled = false;
                            }
                            bind(context, h, h.previewState);
                            return;
                        }
                        if (!ensureOnlineForAction(context, ble)) {
                            return;
                        }
                        if (index == 0) {
                            ble.setLedFlow();
                        } else if (index == 1) {
                            ble.setLedAlwaysOn();
                        } else {
                            ble.setLedOff();
                        }
                    }
                });
        card.addView(ledPill);
        h.ledPill = ledPill;

        // 7. Bottom "更多设置" pill button (matching "更多设置")
        TextView moreBtn = new TextView(context);
        moreBtn.setText("更多设置");
        moreBtn.setTextColor(0xF5FFFFFF);
        moreBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        moreBtn.setGravity(Gravity.CENTER);
        moreBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, B9xArtwork.dp(context, 50));
        mbLp.topMargin = B9xArtwork.dp(context, 16);
        moreBtn.setLayoutParams(mbLp);
        applyPanelMaterial(hostCl, context, moreBtn, 1, 25f, 0x2EFFFFFF, h.materialViews);
        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!preview && ble != null) {
                    ble.disconnectImmediately();
                }
                dismissImmediate();
                launchFlydigiApp(context);
            }
        });
        card.addView(moreBtn);

        // Apply HyperOS 4 refractive glass + outline clipping onto main card shell
        applyMainCardMaterial(hostCl, context, cardShell, 34f, h.materialViews);

        ScrollView scrollView = new ScrollView(context);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scrollView.setFillViewport(false);
        scrollView.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        cardShell.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        overlay.addView(cardShell, cardLp);

        activeOverlay = overlay;
        activeHolder = h;
        isDismissing = false;

        root.addView(overlay);
        overlay.requestFocus();

        if (!preview && ble != null) {
            ble.setDialogVisible(true, context);
            bind(context, h, ble.getStateSnapshot());
            // Fade out CirculateWorldActivity background cards & title bar (exact native behavior)
            invokeViewTreeFade(true);
        } else {
            bind(context, h, h.previewState);
        }

        // Play native Folme spring entrance (scale 0.8 -> 1.0, alpha 0 -> 1, ease (-2, 0.8, 0.35))
        playShowAnimation(hostCl, cardShell);
    }

    public static void updateIfShowing(Context context, B9xState state) {
        if (isShowing() && activeHolder != null && context != null) {
            bind(context, activeHolder, state);
        }
    }

    public static void dismissAnimated() {
        if (activeOverlay == null || isDismissing) {
            return;
        }
        isDismissing = true;
        final Holder h = activeHolder;
        if (h == null) {
            dismissImmediate();
            return;
        }

        if (!h.preview) {
            // Native BasePopupFragment calls t.m() which waits 200ms then springs cards & title bar back in
            invokeViewTreeFade(false);
        }

        playHideAnimation(h.hostCl, h.card);

        if (pendingRemoveRunnable != null) {
            MAIN.removeCallbacks(pendingRemoveRunnable);
        }
        pendingRemoveRunnable = new Runnable() {
            @Override
            public void run() {
                finishDetach(h);
            }
        };
        MAIN.postDelayed(pendingRemoveRunnable, 220L);
    }

    public static void dismissImmediate() {
        if (pendingRemoveRunnable != null) {
            MAIN.removeCallbacks(pendingRemoveRunnable);
            pendingRemoveRunnable = null;
        }
        Holder h = activeHolder;
        if (h != null) {
            if (!h.preview && !isDismissing) {
                invokeViewTreeFade(false);
            }
            finishDetach(h);
        } else if (activeOverlay != null) {
            ViewGroup parent = (ViewGroup) activeOverlay.getParent();
            if (parent != null) {
                parent.removeView(activeOverlay);
            }
            activeOverlay = null;
        }
        isDismissing = false;
    }

    private static void finishDetach(Holder h) {
        pendingRemoveRunnable = null;
        if (h.hostCl != null) {
            for (View v : h.materialViews) {
                clearMaterial(h.hostCl, v);
            }
        }
        h.materialViews.clear();
        try {
            if (h.overlay != null && h.overlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) h.overlay.getParent()).removeView(h.overlay);
            }
        } catch (Throwable ignored) {
        }
        if (activeHolder == h) {
            activeHolder = null;
            activeOverlay = null;
        }
        isDismissing = false;
        if (!h.preview && h.ble != null) {
            h.ble.setDialogVisible(false, h.context);
        }
    }

    // ---- Native CirculateWorld helpers (MaterialUtils, BlurUtils, ViewTreeFade, Folme) ----

    private static volatile Class<?> cachedViewTreeClass;
    private static volatile Method cachedViewTreeHide;
    private static volatile Method cachedViewTreeShow;
    private static volatile Class<?> cachedBlurUtilsClass;
    private static volatile Method cachedBlurRadiusMethod;
    private static volatile Class<?> cachedMatUtilsClass;
    private static volatile Method cachedMatApplyPanelMethod;
    private static volatile Method cachedMatClearMethod;
    private static volatile List<Method> cachedMatBoolViewMethods;

    private static final Comparator<Method> METHOD_NAME_CMP = new Comparator<Method>() {
        @Override
        public int compare(Method a, Method b) {
            return a.getName().compareTo(b.getName());
        }
    };

    private static void invokeViewTreeFade(boolean hide) {
        Object tObj = MilinkDeviceHook.getViewTreeRoot();
        if (tObj == null) {
            return;
        }
        try {
            Class<?> cls = tObj.getClass();
            if (cachedViewTreeClass != cls) {
                List<Method> voidMethods = new ArrayList<>();
                for (Method m : cls.getDeclaredMethods()) {
                    if (Modifier.isPublic(m.getModifiers())
                            && !Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == void.class
                            && m.getParameterCount() == 0) {
                        voidMethods.add(m);
                    }
                }
                voidMethods.sort(METHOD_NAME_CMP);
                cachedViewTreeHide = voidMethods.size() >= 1 ? voidMethods.get(0) : null;
                cachedViewTreeShow = voidMethods.size() >= 2 ? voidMethods.get(1) : null;
                cachedViewTreeClass = cls;
            }
            Method target = hide ? cachedViewTreeHide : cachedViewTreeShow;
            if (target != null) {
                target.invoke(tObj);
            }
        } catch (Throwable tr) {
            Log.w(TAG, "viewTreeFade(" + hide + ") failed: " + tr.getMessage());
        }
    }

    private static Class<?> ensureMaterialUtils(ClassLoader hostCl) throws ClassNotFoundException {
        Class<?> matUtils = Class.forName("com.milink.util.MaterialUtils", false, hostCl);
        if (cachedMatUtilsClass != matUtils) {
            List<Method> viewIntMethods = new ArrayList<>();
            List<Method> viewVoidMethods = new ArrayList<>();
            List<Method> boolViewMethods = new ArrayList<>();
            for (Method m : matUtils.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?>[] pt = m.getParameterTypes();
                if (m.getReturnType() == void.class && pt.length == 2 && pt[0] == View.class && pt[1] == int.class
                        && Modifier.isPublic(m.getModifiers())) {
                    viewIntMethods.add(m);
                } else if (m.getReturnType() == void.class && pt.length == 1 && pt[0] == View.class
                        && Modifier.isPublic(m.getModifiers())) {
                    viewVoidMethods.add(m);
                } else if (m.getReturnType() == boolean.class && pt.length == 1 && pt[0] == View.class) {
                    m.setAccessible(true);
                    boolViewMethods.add(m);
                }
            }
            viewIntMethods.sort(METHOD_NAME_CMP);
            viewVoidMethods.sort(METHOD_NAME_CMP);
            Method panelMethod = viewIntMethods.size() >= 2 ? viewIntMethods.get(1) : null;
            Method clearMethod = null;
            if (panelMethod != null) {
                String pName = panelMethod.getName();
                for (Method m : viewVoidMethods) {
                    if (m.getName().compareTo(pName) > 0) {
                        clearMethod = m;
                        break;
                    }
                }
            }
            cachedMatApplyPanelMethod = panelMethod;
            cachedMatClearMethod = clearMethod;
            cachedMatBoolViewMethods = boolViewMethods;
            cachedMatUtilsClass = matUtils;
        }
        return matUtils;
    }

    private static boolean isMaterialSupported(ClassLoader hostCl, View view) {
        if (hostCl == null || view == null) {
            return false;
        }
        try {
            ensureMaterialUtils(hostCl);
            List<Method> checks = cachedMatBoolViewMethods;
            if (checks == null) {
                return false;
            }
            for (Method m : checks) {
                if (!Modifier.isPublic(m.getModifiers())) {
                    continue;
                }
                try {
                    if (Boolean.TRUE.equals(m.invoke(null, view))) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void setRoundOutline(View view, final float radiusPx) {
        view.setClipToOutline(true);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx);
            }
        });
    }

    private static void applyMainCardMaterial(ClassLoader hostCl, Context ctx, View card,
                                              float cornerDp, List<View> tracked) {
        float radiusPx = B9xArtwork.dp(ctx, cornerDp);
        setRoundOutline(card, radiusPx);

        // Fallback translucent glass base
        GradientDrawable fallback = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB0323943, 0xAE20262E});
        fallback.setCornerRadius(radiusPx);
        fallback.setStroke(Math.max(1, B9xArtwork.dp(ctx, 0.8f)), 0x38FFFFFF);
        card.setBackground(fallback);

        if (hostCl == null) {
            return;
        }
        try {
            Class<?> blurUtils = Class.forName("com.miui.circulate.world.utils.BlurUtils", false, hostCl);
            if (cachedBlurUtilsClass != blurUtils) {
                Method resolved = null;
                for (Method m : blurUtils.getDeclaredMethods()) {
                    if (Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == void.class
                            && Arrays.equals(m.getParameterTypes(), new Class<?>[]{Context.class, View.class, float.class})) {
                        resolved = m;
                        break;
                    }
                }
                cachedBlurRadiusMethod = resolved;
                cachedBlurUtilsClass = blurUtils;
            }
            if (cachedBlurRadiusMethod != null) {
                cachedBlurRadiusMethod.invoke(null, ctx, card, 110.0f);
            }
        } catch (Throwable tr) {
            Log.w(TAG, "BlurUtils blur skipped: " + tr.getMessage());
        }
        try {
            if (isMaterialSupported(hostCl, card) && cachedMatApplyPanelMethod != null) {
                cachedMatApplyPanelMethod.invoke(null, card, 0);
                tracked.add(card);
            }
        } catch (Throwable tr) {
            Log.w(TAG, "MaterialUtils panel(0) skipped: " + tr.getMessage());
        }
    }

    private static void applyPanelMaterial(ClassLoader hostCl, Context ctx, View view, int panelType,
                                           float cornerDp, int fallbackColor, List<View> tracked) {
        float radiusPx = B9xArtwork.dp(ctx, cornerDp);
        setRoundOutline(view, radiusPx);

        GradientDrawable fallback = new GradientDrawable();
        fallback.setColor(fallbackColor);
        fallback.setCornerRadius(radiusPx);
        view.setBackground(fallback);

        if (hostCl == null) {
            return;
        }
        try {
            if (!isMaterialSupported(hostCl, view) || cachedMatApplyPanelMethod == null) {
                return;
            }
            cachedMatApplyPanelMethod.invoke(null, view, panelType);
            if (!tracked.contains(view)) {
                tracked.add(view);
            }
            // Preserves exact pill radii (25dp/31dp/17dp) if host material sets a default 20dp corner
            Drawable bg = view.getBackground();
            if (bg instanceof GradientDrawable) {
                ((GradientDrawable) bg).setCornerRadius(radiusPx);
            }
        } catch (Throwable tr) {
            Log.w(TAG, "MaterialUtils panel(" + panelType + ") failed: " + tr.getMessage());
        }
    }

    private static int getMaterialStyle(ClassLoader hostCl, Context ctx) {
        if (ctx == null) {
            return -1;
        }
        try {
            return Settings.Secure.getInt(ctx.getContentResolver(), "material_style", -1);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void clearMaterial(ClassLoader hostCl, View view) {
        if (hostCl == null || view == null) {
            return;
        }
        try {
            ensureMaterialUtils(hostCl);
            if (cachedMatClearMethod != null) {
                cachedMatClearMethod.invoke(null, view);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void playShowAnimation(ClassLoader hostCl, View card) {
        card.setAlpha(0.0f);
        card.setScaleX(0.8f);
        card.setScaleY(0.8f);
        if (hostCl != null && runFolmeFromTo(hostCl, card, 0.0f, 0.8f, 1.0f, 1.0f, 0.8f, 0.35f)) {
            return;
        }
        card.animate()
                .alpha(1.0f)
                .scaleX(1.0f)
                .scaleY(1.0f)
                .setDuration(260L)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    private static void playHideAnimation(ClassLoader hostCl, View card) {
        if (card == null) {
            return;
        }
        if (hostCl != null && runFolmeTo(hostCl, card, 0.0f, 0.8f, 0.95f, 0.15f)) {
            return;
        }
        card.animate()
                .alpha(0.0f)
                .scaleX(0.8f)
                .scaleY(0.8f)
                .setDuration(190L)
                .setInterpolator(new DecelerateInterpolator(1.2f))
                .start();
    }

    private static boolean runFolmeFromTo(ClassLoader hostCl, View target,
                                          float fromAlpha, float fromScale,
                                          float toAlpha, float toScale,
                                          float damping, float response) {
        try {
            Class<?> folmeCls = Class.forName("miuix.animation.Folme", false, hostCl);
            Class<?> animStateCls = Class.forName("miuix.animation.controller.AnimState", false, hostCl);
            Class<?> animCfgCls = Class.forName("miuix.animation.base.AnimConfig", false, hostCl);

            Object from = animStateCls.getConstructor().newInstance();
            Method addStrFloat = animStateCls.getMethod("add", String.class, float.class);
            addStrFloat.invoke(from, "alpha", fromAlpha);
            addStrFloat.invoke(from, "scaleX", fromScale);
            addStrFloat.invoke(from, "scaleY", fromScale);

            Object to = animStateCls.getConstructor().newInstance();
            addStrFloat.invoke(to, "alpha", toAlpha);
            addStrFloat.invoke(to, "scaleX", toScale);
            addStrFloat.invoke(to, "scaleY", toScale);

            Object cfg = animCfgCls.getConstructor().newInstance();
            animCfgCls.getMethod("setEase", int.class, float[].class)
                    .invoke(cfg, -2, new float[]{damping, response});

            Object cfgArr = Array.newInstance(animCfgCls, 1);
            Array.set(cfgArr, 0, cfg);

            Object folme = folmeCls.getMethod("use", View.class).invoke(null, target);
            folme.getClass().getMethod("fromTo", Object.class, Object.class, cfgArr.getClass())
                    .invoke(folme, from, to, cfgArr);
            return true;
        } catch (Throwable tr) {
            Log.w(TAG, "Folme show fallback: " + tr.getMessage());
            return false;
        }
    }

    private static boolean runFolmeTo(ClassLoader hostCl, View target,
                                      float toAlpha, float toScale,
                                      float damping, float response) {
        try {
            Class<?> folmeCls = Class.forName("miuix.animation.Folme", false, hostCl);
            Class<?> animStateCls = Class.forName("miuix.animation.controller.AnimState", false, hostCl);
            Class<?> animCfgCls = Class.forName("miuix.animation.base.AnimConfig", false, hostCl);

            Object to = animStateCls.getConstructor().newInstance();
            Method addStrFloat = animStateCls.getMethod("add", String.class, float.class);
            addStrFloat.invoke(to, "alpha", toAlpha);
            addStrFloat.invoke(to, "scaleX", toScale);
            addStrFloat.invoke(to, "scaleY", toScale);

            Object cfg = animCfgCls.getConstructor().newInstance();
            animCfgCls.getMethod("setEase", int.class, float[].class)
                    .invoke(cfg, -2, new float[]{damping, response});

            Object cfgArr = Array.newInstance(animCfgCls, 1);
            Array.set(cfgArr, 0, cfg);

            Object folme = folmeCls.getMethod("use", View.class).invoke(null, target);
            folme.getClass().getMethod("to", Object.class, cfgArr.getClass())
                    .invoke(folme, to, cfgArr);
            return true;
        } catch (Throwable tr) {
            Log.w(TAG, "Folme hide fallback: " + tr.getMessage());
            return false;
        }
    }

    // ---- Binding & Actions ----

    private static void bind(Context ctx, Holder h, B9xState s) {
        if (s == null) {
            return;
        }
        if (s.isConnected() && s.hasTelemetry) {
            h.subtitleView.setText(String.format(java.util.Locale.US,
                    "❄ %.1f°C   ·   %d RPM   ·   %s",
                    s.coldTempC, s.rpm, s.runModeLabel()));
        } else if (s.isConnected()) {
            h.subtitleView.setText("已连接 · 正在同步温度与转速...");
        } else if (s.isConnectingOrScanning()) {
            h.subtitleView.setText("正在连接飞智 B9X...");
        } else {
            h.subtitleView.setText("未连接 · 点击开启开关自动连接");
        }

        boolean coolingOn = s.isCoolingOn();
        h.heroGlowView.setBackground(B9xArtwork.createHeroGlowDrawable(coolingOn));
        h.heroImageView.setAlpha(s.isConnected() ? (coolingOn ? 1.0f : 0.72f) : 0.52f);

        h.toggleBadgeView.setBackground(B9xArtwork.createCardToggleBackground(coolingOn));
        h.toggleBadgeIcon.setImageDrawable(B9xArtwork.createGlyphDrawable(
                coolingOn ? B9xArtwork.GLYPH_SNOWFLAKE : B9xArtwork.GLYPH_POWER, 0xFFFFFFFF));

        if (!s.isConnected()) {
            h.toggleTitleView.setText(s.isConnectingOrScanning() ? "正在连接 B9X..." : "连接散热器");
            h.toggleHintView.setText("BLE 直连");
        } else if (coolingOn) {
            h.toggleTitleView.setText("制冷已开启");
            h.toggleHintView.setText(s.hotTempC != 0 ? ("热端 " + s.hotTempC + "°C") : "运行中");
        } else {
            h.toggleTitleView.setText("开启制冷");
            h.toggleHintView.setText("待机中");
        }

        boolean showSmartSub = s.isConnected() && s.isSmartMode();
        h.smartSubWrap.setVisibility(showSmartSub ? View.VISIBLE : View.GONE);
        h.smartSubPill.setSelectedIndex(showSmartSub
                ? (s.smartPreset == B9xState.SMART_PRESET_EXTREME ? 1 : 0)
                : -1);

        boolean showSlider = s.isConnected() && s.isManualMode();
        h.sliderCardView.setVisibility(showSlider ? View.VISIBLE : View.GONE);
        h.sliderView.setInteractive(h.preview || showSlider);
        if (showSlider && !h.draggingSlider && SystemClock.uptimeMillis() >= h.sliderLockUntilMs) {
            int pct = s.coldPercent();
            h.sliderView.setProgress(pct);
            h.sliderValueView.setText(pct + "% · " + s.coldLevel + "档");
        }

        int modeIdx = -1;
        if (s.isConnected()) {
            if (s.freezeMode || s.runMode == B9xState.RUN_MODE_OVERCLOCK) {
                modeIdx = 2;
            } else if (s.isManualMode()) {
                modeIdx = 1;
            } else {
                modeIdx = 0;
            }
        }
        h.modePill.setSelectedIndex(modeIdx);

        int ledIdx = -1;
        if (s.isConnected()) {
            if (!s.ledEnabled) {
                ledIdx = 2;
            } else if (s.ledMode == B9xState.LED_MODE_ALWAYS_ON) {
                ledIdx = 1;
            } else {
                ledIdx = 0;
            }
        }
        h.ledPill.setSelectedIndex(ledIdx);
    }

    private static boolean ensureOnlineForAction(Context ctx, B9xBleController ble) {
        if (!ble.getStateSnapshot().isConnected()) {
            ble.ensureConnected(ctx);
            Toast.makeText(ctx, "正在连接 Flydigi B9X...", Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    public static void launchFlydigiApp(Context context) {
        try {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(FLYDIGI_PKG);
            if (launch == null) {
                launch = context.getPackageManager().getLaunchIntentForPackage(FALLBACK_COOLER_PKG);
            }
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(launch);
            } else {
                Toast.makeText(context, "未安装飞智游戏厅", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(context, "无法打开飞智游戏厅", Toast.LENGTH_SHORT).show();
        }
    }

    private static LinearLayout createSubCard(Holder h, int heightDp, float radiusDp) {
        LinearLayout ll = new LinearLayout(h.context);
        int hPx = heightDp > 0 ? B9xArtwork.dp(h.context, heightDp) : heightDp;
        ll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hPx));
        applyPanelMaterial(h.hostCl, h.context, ll, 2, radiusDp, 0x4615191F, h.materialViews);
        return ll;
    }

    private static TextView createSectionLabel(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(0x99FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = B9xArtwork.dp(ctx, 13);
        lp.bottomMargin = B9xArtwork.dp(ctx, 7);
        lp.leftMargin = B9xArtwork.dp(ctx, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    /**
     * FrameLayout container that caps vertical height while wrapping content inside the glass shell.
     */
    private static final class MaxHeightFrameLayout extends FrameLayout {

        private final int maxHeightPx;

        MaxHeightFrameLayout(Context context, int maxHeightPx) {
            super(context);
            this.maxHeightPx = maxHeightPx;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int hMode = MeasureSpec.getMode(heightMeasureSpec);
            int hSize = MeasureSpec.getSize(heightMeasureSpec);
            if (hMode == MeasureSpec.UNSPECIFIED) {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST);
            } else if (hSize > maxHeightPx) {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, hMode);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    /**
     * HyperOS capsule volume-style horizontal slider with native SLIDER_BG track material and embedded fan icon.
     */
    private static final class CapsuleSlider extends View {

        interface OnChangeListener {
            void onRejectedTouch();

            void onDragStart();

            void onProgressChanged(int progress, boolean fromUser);

            void onDragEnd(int progress);
        }

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private final RectF rect = new RectF();
        private final Drawable fanIcon;
        private int progress = 80;
        private boolean interactive = true;
        private OnChangeListener listener;

        CapsuleSlider(Context context, ClassLoader hostCl, List<View> tracked) {
            super(context);
            applyPanelMaterial(hostCl, context, this, 4, 17f, 0x30FFFFFF, tracked);
            fillPaint.setColor(0xF5FFFFFF);
            fanIcon = B9xArtwork.createGlyphDrawable(B9xArtwork.GLYPH_FAN, 0xFF22262C);
        }

        void setListener(OnChangeListener l) {
            this.listener = l;
        }

        void setInteractive(boolean enabled) {
            if (this.interactive != enabled) {
                this.interactive = enabled;
                setAlpha(enabled ? 1.0f : 0.65f);
            }
        }

        void setProgress(int pct) {
            int clamped = Math.max(0, Math.min(100, pct));
            if (clamped != this.progress) {
                this.progress = clamped;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float radius = h * 0.5f;
            rect.set(0f, 0f, w, h);

            clipPath.reset();
            clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clipPath);

            float minFill = h * 1.05f;
            float fillW = Math.max(minFill, w * (progress / 100.0f));
            canvas.drawRect(0f, 0f, fillW, h, fillPaint);

            int iconSize = Math.round(h * 0.56f);
            int left = Math.round(h * 0.30f);
            int top = (h - iconSize) / 2;
            fanIcon.setBounds(left, top, left + iconSize, top + iconSize);
            fanIcon.draw(canvas);

            canvas.restore();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (!interactive) {
                if (action == MotionEvent.ACTION_DOWN && listener != null) {
                    listener.onRejectedTouch();
                }
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
                if (listener != null) {
                    listener.onDragStart();
                }
                updateFromTouch(event.getX());
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                updateFromTouch(event.getX());
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                getParent().requestDisallowInterceptTouchEvent(false);
                updateFromTouch(event.getX());
                if (listener != null) {
                    listener.onDragEnd(progress);
                }
                return true;
            }
            return super.onTouchEvent(event);
        }

        private void updateFromTouch(float x) {
            int w = Math.max(1, getWidth());
            int pct = Math.max(0, Math.min(100, Math.round((x / w) * 100.0f)));
            if (pct != progress) {
                progress = pct;
                invalidate();
                if (listener != null) {
                    listener.onProgressChanged(progress, true);
                }
            }
        }
    }

    /**
     * 3-way HyperOS frosted segmented pill matching "噪声控制" and "空间音频".
     */
    private static final class SegmentedPill extends LinearLayout {

        interface OnSelectListener {
            void onSelected(int index);
        }

        private final ClassLoader hostCl;
        private final List<View> tracked;
        private final int[] glyphs;
        private final ImageView[] icons;
        private final TextView[] labels;
        private final TextView[] subtitleViews;
        private final LinearLayout[] tabs;
        private final boolean[] lastActive;
        private boolean stateInitialized = false;
        private final int cornerPx;
        private int selectedIndex = -1;

        SegmentedPill(Context ctx, ClassLoader hostCl, List<View> tracked,
                      String[] titles, String[] subtitles, int[] glyphIds,
                      final OnSelectListener listener) {
            super(ctx);
            this.hostCl = hostCl;
            this.tracked = tracked;
            this.glyphs = glyphIds;
            int n = titles.length;
            boolean hasSub = (subtitles != null);
            this.icons = new ImageView[n];
            this.labels = new TextView[n];
            this.subtitleViews = new TextView[n];
            this.tabs = new LinearLayout[n];
            this.lastActive = new boolean[n];
            this.cornerPx = B9xArtwork.dp(ctx, 27);

            setOrientation(HORIZONTAL);
            setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, B9xArtwork.dp(ctx, hasSub ? 64 : 62)));
            int pad = B9xArtwork.dp(ctx, 4);
            setPadding(pad, pad, pad, pad);

            applyPanelMaterial(hostCl, ctx, this, 2, 31f, 0x4615191F, tracked);

            for (int i = 0; i < n; i++) {
                final int idx = i;
                LinearLayout tab = new LinearLayout(ctx);
                tab.setOrientation(VERTICAL);
                tab.setGravity(Gravity.CENTER);
                tab.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
                setRoundOutline(tab, cornerPx);

                ImageView iv = new ImageView(ctx);
                TextView tv = new TextView(ctx);
                tv.setText(titles[i]);
                tv.setGravity(Gravity.CENTER);

                if (hasSub) {
                    LinearLayout topRow = new LinearLayout(ctx);
                    topRow.setOrientation(HORIZONTAL);
                    topRow.setGravity(Gravity.CENTER);
                    int iconPx = B9xArtwork.dp(ctx, 16);
                    iv.setLayoutParams(new LinearLayout.LayoutParams(iconPx, iconPx));
                    topRow.addView(iv);

                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                    LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    tvLp.leftMargin = B9xArtwork.dp(ctx, 5);
                    tv.setLayoutParams(tvLp);
                    topRow.addView(tv);
                    tab.addView(topRow);

                    TextView subTv = new TextView(ctx);
                    subTv.setText(subtitles[i] != null ? subtitles[i] : "");
                    subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    subTv.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    subLp.topMargin = B9xArtwork.dp(ctx, 2);
                    subTv.setLayoutParams(subLp);
                    tab.addView(subTv);
                    subtitleViews[i] = subTv;
                } else {
                    int iconPx = B9xArtwork.dp(ctx, 21);
                    iv.setLayoutParams(new LinearLayout.LayoutParams(iconPx, iconPx));
                    tab.addView(iv);

                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    tvLp.topMargin = B9xArtwork.dp(ctx, 3);
                    tv.setLayoutParams(tvLp);
                    tab.addView(tv);
                }

                tab.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (listener != null) {
                            listener.onSelected(idx);
                        }
                    }
                });

                icons[i] = iv;
                labels[i] = tv;
                tabs[i] = tab;
                addView(tab);
            }
            applyState();
        }

        void setSelectedIndex(int idx) {
            if (this.selectedIndex != idx) {
                this.selectedIndex = idx;
                applyState();
            }
        }

        private void applyState() {
            int materialStyle = getMaterialStyle(hostCl, getContext());
            for (int i = 0; i < tabs.length; i++) {
                boolean active = (i == selectedIndex);
                if (stateInitialized && lastActive[i] == active) {
                    continue;
                }
                LinearLayout tab = tabs[i];
                if (active) {
                    GradientDrawable selBg = new GradientDrawable();
                    selBg.setColor(0xE8ECEFF4);
                    selBg.setCornerRadius(cornerPx);
                    tab.setBackground(selBg);
                    // In Bionics mode (1), w.a(v, 3) blanks background alpha; only invoke ITEM_SELECTED on classic (!= 1)
                    if (hostCl != null && materialStyle != 1) {
                        applyPanelMaterial(hostCl, getContext(), tab, 3, 27f, 0xE8ECEFF4, tracked);
                    }
                } else {
                    if (stateInitialized && lastActive[i]) {
                        clearMaterial(hostCl, tab);
                    }
                    tab.setBackgroundColor(Color.TRANSPARENT);
                }
                int iconColor = active ? COLOR_BLUE : 0xEBFFFFFF;
                int textColor = active ? COLOR_BLUE : 0xB8FFFFFF;
                icons[i].setImageDrawable(B9xArtwork.createGlyphDrawable(glyphs[i], iconColor));
                labels[i].setTextColor(textColor);
                labels[i].setTypeface(active
                        ? Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        : Typeface.DEFAULT);
                if (subtitleViews[i] != null) {
                    subtitleViews[i].setTextColor(active ? 0xCC2074FF : 0x80FFFFFF);
                }
                lastActive[i] = active;
            }
            stateInitialized = true;
        }
    }
}
