package com.pomelo.b9xfusion;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Loads B9X studio render from module APK and renders crisp high-DPI HyperOS vector glyphs.
 */
public final class B9xArtwork {

    public static final int GLYPH_SNOWFLAKE = 1;
    public static final int GLYPH_POWER = 2;
    public static final int GLYPH_FAN = 3;
    public static final int GLYPH_SMART = 4;
    public static final int GLYPH_MANUAL = 5;
    public static final int GLYPH_TURBO = 6;
    public static final int GLYPH_LED_FLOW = 7;
    public static final int GLYPH_LED_SOLID = 8;
    public static final int GLYPH_LED_OFF = 9;

    private static volatile String modulePath;
    private static volatile Bitmap cachedHeroBitmap;

    private B9xArtwork() {
    }

    public static void setModulePath(String path) {
        if (path != null && !path.isEmpty()) {
            modulePath = path;
        }
    }

    public static int dp(Context ctx, float dp) {
        float density = ctx.getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    public static Bitmap getHeroBitmap(Context context) {
        if (cachedHeroBitmap != null && !cachedHeroBitmap.isRecycled()) {
            return cachedHeroBitmap;
        }
        synchronized (B9xArtwork.class) {
            if (cachedHeroBitmap != null && !cachedHeroBitmap.isRecycled()) {
                return cachedHeroBitmap;
            }
            String apkPath = resolveApkPath(context);
            if (apkPath != null) {
                try (ZipFile zip = new ZipFile(apkPath)) {
                    ZipEntry entry = zip.getEntry("assets/b9x_hero.png");
                    if (entry != null) {
                        try (InputStream is = zip.getInputStream(entry)) {
                            Bitmap decoded = BitmapFactory.decodeStream(is);
                            if (decoded != null) {
                                cachedHeroBitmap = cropTransparentBounds(decoded);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (cachedHeroBitmap == null) {
                cachedHeroBitmap = createFallbackCoolerBitmap(256);
            }
            return cachedHeroBitmap;
        }
    }

    public static Drawable getCardIconDrawable(Context context) {
        return new BitmapDrawable(context.getResources(), getHeroBitmap(context));
    }

    private static String resolveApkPath(Context context) {
        if (modulePath != null && !modulePath.isEmpty()) {
            return modulePath;
        }
        if (context == null) {
            return null;
        }
        try {
            ApplicationInfo ai = context.getPackageManager().getApplicationInfo("com.pomelo.b9xfusion", 0);
            if (ai != null && ai.sourceDir != null) {
                modulePath = ai.sourceDir;
                return modulePath;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Bitmap cropTransparentBounds(Bitmap src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] pixels = new int[w * h];
        src.getPixels(pixels, 0, w, 0, 0, w, h);

        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int alpha = (pixels[row + x] >>> 24) & 0xFF;
                if (alpha > 12) {
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX <= minX || maxY <= minY) {
            return src;
        }
        int pad = Math.max(4, Math.round(Math.max(maxX - minX, maxY - minY) * 0.04f));
        minX = Math.max(0, minX - pad);
        minY = Math.max(0, minY - pad);
        maxX = Math.min(w - 1, maxX + pad);
        maxY = Math.min(h - 1, maxY + pad);
        Bitmap cropped = Bitmap.createBitmap(src, minX, minY, maxX - minX + 1, maxY - minY + 1);
        if (cropped != src) {
            src.recycle();
        }
        return cropped;
    }

    private static Bitmap createFallbackCoolerBitmap(int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float cx = size * 0.5f;
        float cy = size * 0.5f;
        float r = size * 0.44f;

        p.setShader(new RadialGradient(cx, cy, r,
                new int[]{0xFF3A4556, 0xFF1E242E},
                new float[]{0.35f, 1.0f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, p);
        p.setShader(null);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(size * 0.03f);
        p.setColor(0xFF8AA8D6);
        c.drawCircle(cx, cy, r * 0.78f, p);

        drawSnowflake(c, cx, cy, r * 0.48f, 0xFF6BC5FF, size * 0.035f);
        return bmp;
    }

    public static Drawable createHeroGlowDrawable(boolean active) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                if (!active) {
                    return;
                }
                int w = getBounds().width();
                int h = getBounds().height();
                if (w <= 0 || h <= 0) {
                    return;
                }
                float cx = getBounds().exactCenterX();
                float cy = getBounds().exactCenterY();
                float radius = Math.min(w, h) * 0.5f;
                paint.setShader(new RadialGradient(cx, cy, radius,
                        new int[]{0x4D2486FF, 0x2238BDF8, 0x00000000},
                        new float[]{0.2f, 0.65f, 1.0f}, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, radius, paint);
            }

            @Override
            public void setAlpha(int alpha) {
                paint.setAlpha(alpha);
            }

            @Override
            public void setColorFilter(ColorFilter colorFilter) {
                paint.setColorFilter(colorFilter);
            }

            @Override
            @SuppressWarnings("deprecation")
            public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    public static Drawable createCardToggleBackground(boolean active) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                float cx = getBounds().exactCenterX();
                float cy = getBounds().exactCenterY();
                float r = Math.min(getBounds().width(), getBounds().height()) * 0.5f;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(active ? 0xFF2074FF : 0x30FFFFFF);
                canvas.drawCircle(cx, cy, r, paint);
            }

            @Override
            public void setAlpha(int alpha) {
                paint.setAlpha(alpha);
            }

            @Override
            public void setColorFilter(ColorFilter colorFilter) {
                paint.setColorFilter(colorFilter);
            }

            @Override
            @SuppressWarnings("deprecation")
            public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    public static Drawable createGlyphDrawable(final int glyphType, final int color) {
        return new Drawable() {
            @Override
            public void draw(Canvas canvas) {
                int w = getBounds().width();
                int h = getBounds().height();
                if (w <= 0 || h <= 0) {
                    return;
                }
                float cx = getBounds().exactCenterX();
                float cy = getBounds().exactCenterY();
                float s = Math.min(w, h);
                float r = s * 0.36f;
                float stroke = Math.max(2.2f, s * 0.085f);

                switch (glyphType) {
                    case GLYPH_SNOWFLAKE:
                        drawSnowflake(canvas, cx, cy, r, color, stroke);
                        break;
                    case GLYPH_POWER:
                        drawPower(canvas, cx, cy, r, color, stroke);
                        break;
                    case GLYPH_FAN:
                        drawFan(canvas, cx, cy, r, color);
                        break;
                    case GLYPH_SMART:
                        drawSmartAuto(canvas, cx, cy, r, color, stroke);
                        break;
                    case GLYPH_MANUAL:
                        drawManualSliders(canvas, cx, cy, r, color, stroke);
                        break;
                    case GLYPH_TURBO:
                        drawTurboBolt(canvas, cx, cy, r, color, stroke);
                        break;
                    case GLYPH_LED_FLOW:
                        drawLedFlow(canvas, cx, cy, r, color, stroke);
                        break;
                    case GLYPH_LED_SOLID:
                        drawLedSolid(canvas, cx, cy, r, color, stroke);
                        break;
                    case GLYPH_LED_OFF:
                        drawLedOff(canvas, cx, cy, r, color, stroke);
                        break;
                }
            }

            @Override
            public void setAlpha(int alpha) {
            }

            @Override
            public void setColorFilter(ColorFilter colorFilter) {
            }

            @Override
            @SuppressWarnings("deprecation")
            public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    private static void drawSnowflake(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(stroke);

        for (int i = 0; i < 6; i++) {
            double ang = Math.toRadians(i * 60.0 - 90.0);
            float cos = (float) Math.cos(ang);
            float sin = (float) Math.sin(ang);
            c.drawLine(cx, cy, cx + r * cos, cy + r * sin, p);

            // Small V barbs
            float bx = cx + r * 0.62f * cos;
            float by = cy + r * 0.62f * sin;
            float barbLen = r * 0.28f;
            double leftAng = ang + Math.toRadians(50);
            double rightAng = ang - Math.toRadians(50);
            c.drawLine(bx, by, bx + barbLen * (float) Math.cos(leftAng), by + barbLen * (float) Math.sin(leftAng), p);
            c.drawLine(bx, by, bx + barbLen * (float) Math.cos(rightAng), by + barbLen * (float) Math.sin(rightAng), p);
        }
    }

    private static void drawPower(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(stroke);

        RectF oval = new RectF(cx - r * 0.85f, cy - r * 0.85f, cx + r * 0.85f, cy + r * 0.85f);
        c.drawArc(oval, -52f, 284f, false, p);
        c.drawLine(cx, cy - r * 1.0f, cx, cy - r * 0.12f, p);
    }

    private static void drawFan(Canvas c, float cx, float cy, float r, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);

        for (int i = 0; i < 3; i++) {
            c.save();
            c.rotate(i * 120f, cx, cy);
            RectF blade = new RectF(cx - r * 0.28f, cy - r * 0.98f, cx + r * 0.34f, cy - r * 0.14f);
            c.drawOval(blade, p);
            c.restore();
        }
        p.setColor(Color.WHITE);
        c.drawCircle(cx, cy, r * 0.22f, p);
        p.setColor(color);
        c.drawCircle(cx, cy, r * 0.11f, p);
    }

    private static void drawSmartAuto(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(stroke);

        RectF oval = new RectF(cx - r * 0.85f, cy - r * 0.85f, cx + r * 0.85f, cy + r * 0.85f);
        c.drawArc(oval, -150f, 130f, false, p);
        c.drawArc(oval, 30f, 130f, false, p);

        // Center spark
        p.setStyle(Paint.Style.FILL);
        Path star = new Path();
        float sr = r * 0.45f;
        float ir = r * 0.16f;
        star.moveTo(cx, cy - sr);
        star.lineTo(cx + ir, cy - ir);
        star.lineTo(cx + sr, cy);
        star.lineTo(cx + ir, cy + ir);
        star.lineTo(cx, cy + sr);
        star.lineTo(cx - ir, cy + ir);
        star.lineTo(cx - sr, cy);
        star.lineTo(cx - ir, cy - ir);
        star.close();
        c.drawPath(star, p);
    }

    private static void drawManualSliders(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(stroke * 0.9f);

        float[] ys = {cy - r * 0.55f, cy, cy + r * 0.55f};
        float[] knobXs = {cx + r * 0.25f, cx - r * 0.30f, cx + r * 0.10f};
        for (int i = 0; i < 3; i++) {
            c.drawLine(cx - r * 0.85f, ys[i], cx + r * 0.85f, ys[i], p);
        }
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 3; i++) {
            c.drawCircle(knobXs[i], ys[i], stroke * 1.15f, p);
        }
    }

    private static void drawTurboBolt(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(stroke);

        c.drawCircle(cx, cy, r * 0.92f, p);

        p.setStyle(Paint.Style.FILL);
        Path bolt = new Path();
        bolt.moveTo(cx + r * 0.12f, cy - r * 0.60f);
        bolt.lineTo(cx - r * 0.34f, cy + r * 0.06f);
        bolt.lineTo(cx + r * 0.02f, cy + r * 0.06f);
        bolt.lineTo(cx - r * 0.12f, cy + r * 0.60f);
        bolt.lineTo(cx + r * 0.36f, cy - r * 0.06f);
        bolt.lineTo(cx - r * 0.01f, cy - r * 0.06f);
        bolt.close();
        c.drawPath(bolt, p);
    }

    private static void drawLedFlow(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(stroke * 1.15f);
        if (color == 0xFF2074FF) {
            p.setShader(new LinearGradient(cx - r, cy, cx + r, cy,
                    new int[]{0xFF00D4FF, 0xFF2074FF, 0xFFA855F7},
                    null, Shader.TileMode.CLAMP));
        } else {
            p.setColor(color);
        }
        RectF oval = new RectF(cx - r * 0.85f, cy - r * 0.85f, cx + r * 0.85f, cy + r * 0.85f);
        c.drawArc(oval, -20f, 300f, false, p);

        p.setShader(null);
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy, r * 0.25f, p);
    }

    private static void drawLedSolid(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy, r * 0.40f, p);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(stroke * 0.9f);
        for (int i = 0; i < 8; i++) {
            double a = Math.toRadians(i * 45.0);
            float cos = (float) Math.cos(a);
            float sin = (float) Math.sin(a);
            c.drawLine(cx + r * 0.62f * cos, cy + r * 0.62f * sin,
                    cx + r * 0.94f * cos, cy + r * 0.94f * sin, p);
        }
    }

    private static void drawLedOff(Canvas c, float cx, float cy, float r, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(stroke);

        c.drawCircle(cx, cy, r * 0.65f, p);
        c.drawLine(cx - r * 0.80f, cy + r * 0.80f, cx + r * 0.80f, cy - r * 0.80f, p);
    }
}
