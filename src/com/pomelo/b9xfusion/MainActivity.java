package com.pomelo.b9xfusion;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Minimal HyperOS-styled status & instructions screen when opened from Launcher / LSPosed Manager.
 */
public final class MainActivity extends Activity {

    public static boolean isModuleActive() {
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0E1218);
        int pad = B9xArtwork.dp(this, 24);
        root.setPadding(pad, B9xArtwork.dp(this, 56), pad, pad);

        LinearLayout headerCard = new LinearLayout(this);
        headerCard.setOrientation(LinearLayout.VERTICAL);
        headerCard.setGravity(Gravity.CENTER_HORIZONTAL);
        int hp = B9xArtwork.dp(this, 24);
        headerCard.setPadding(hp, hp, hp, hp);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF19202B);
        cardBg.setCornerRadius(B9xArtwork.dp(this, 28));
        cardBg.setStroke(Math.max(1, B9xArtwork.dp(this, 0.8f)), 0x26FFFFFF);
        headerCard.setBackground(cardBg);

        ImageView hero = new ImageView(this);
        int heroPx = B9xArtwork.dp(this, 120);
        hero.setLayoutParams(new LinearLayout.LayoutParams(heroPx, heroPx));
        hero.setScaleType(ImageView.ScaleType.FIT_CENTER);
        hero.setImageBitmap(B9xArtwork.getHeroBitmap(this));
        headerCard.addView(hero);

        TextView title = new TextView(this);
        title.setText("Flydigi B9X · 融合设备中心");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = B9xArtwork.dp(this, 14);
        title.setLayoutParams(tLp);
        headerCard.addView(title);

        boolean active = isModuleActive();
        TextView badge = new TextView(this);
        badge.setText(active ? "LSPosed 模块已激活" : "请在 LSPosed 中启用并勾选 互联互通服务");
        badge.setTextColor(active ? 0xFF60D394 : 0xFFFFB74D);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        badge.setPadding(B9xArtwork.dp(this, 14), B9xArtwork.dp(this, 6),
                B9xArtwork.dp(this, 14), B9xArtwork.dp(this, 6));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = B9xArtwork.dp(this, 10);
        badge.setLayoutParams(bLp);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(active ? 0x2260D394 : 0x22FFB74D);
        badgeBg.setCornerRadius(B9xArtwork.dp(this, 14));
        badge.setBackground(badgeBg);
        headerCard.addView(badge);
        root.addView(headerCard);

        TextView guide = new TextView(this);
        guide.setText(
                "接入方式：\n"
                + "1. 在 LSPosed 管理器启用本模块，作用域仅勾选 com.milink.service（不要勾选系统界面）\n"
                + "2. 强行停止一次 com.milink.service 后打开控制中心 → 融合设备中心\n"
                + "3. 散热器卡片将显示在「附近与个人设备」，点击右上角按钮可快捷开关制冷，点击卡片打开拟态毛玻璃详情面板\n"
                + "4. 长按卡片或点击面板底部「更多设置」会自动断开直连并打开飞智官方 App");
        guide.setTextColor(0xCCFFFFFF);
        guide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        guide.setLineSpacing(B9xArtwork.dp(this, 5), 1.0f);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gLp.topMargin = B9xArtwork.dp(this, 20);
        guide.setLayoutParams(gLp);
        root.addView(guide);

        TextView previewBtn = new TextView(this);
        previewBtn.setText("预览弹窗样式");
        previewBtn.setTextColor(Color.WHITE);
        previewBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        previewBtn.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, B9xArtwork.dp(this, 48));
        pLp.topMargin = B9xArtwork.dp(this, 24);
        previewBtn.setLayoutParams(pLp);
        GradientDrawable pBg = new GradientDrawable();
        pBg.setColor(0xFF2074FF);
        pBg.setCornerRadius(B9xArtwork.dp(this, 24));
        previewBtn.setBackground(pBg);
        previewBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                B9xDetailDialog.showPreview(MainActivity.this);
            }
        });
        root.addView(previewBtn);

        TextView openMilinkBtn = new TextView(this);
        openMilinkBtn.setText("打开融合设备中心");
        openMilinkBtn.setTextColor(0xE6FFFFFF);
        openMilinkBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        openMilinkBtn.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, B9xArtwork.dp(this, 48));
        mLp.topMargin = B9xArtwork.dp(this, 12);
        openMilinkBtn.setLayoutParams(mLp);
        GradientDrawable mBg = new GradientDrawable();
        mBg.setColor(0xFF232B38);
        mBg.setCornerRadius(B9xArtwork.dp(this, 24));
        openMilinkBtn.setBackground(mBg);
        openMilinkBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent i = new Intent();
                    i.setClassName("com.milink.service", "com.miui.circulate.world.CirculateWorldActivity");
                    startActivity(i);
                } catch (Throwable ignored) {
                }
            }
        });
        root.addView(openMilinkBtn);

        setContentView(root);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (B9xDetailDialog.isShowing()
                && event != null
                && event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                B9xDetailDialog.dismissAnimated();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}
