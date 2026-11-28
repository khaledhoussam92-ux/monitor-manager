package com.systemmonitor.root;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.View;

import java.util.Locale;

/** Theme, custom views (Chart/Bar/StackBar/NavIcon) and formatters. */
final class Ui {
    static final Locale US = Locale.US;

    private Ui() {
    }

    static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    static Drawable pressable(int normal, int pressed, float radiusPx) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, round(pressed, radiusPx));
        s.addState(new int[]{}, round(normal, radiusPx));
        return s;
    }

    static boolean isNight(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static final class Theme {
        final int accent, accentSoft, bg, card, cardPressed, chip, chipOn, danger, ok, rail,
                text, text2, track, warn, cCpu, cMem, cDisk, cNet, cGpu, cBatt;

        Theme(Context c) {
            if (isNight(c)) {
                bg = -15592424;
                card = -14934234;
                cardPressed = -14276045;
                text = -855051;
                text2 = -6643541;
                accent = -10777345;
                accentSoft = 861637887;
                track = -13947080;
                danger = -38037;
                warn = -18325;
                ok = -8400472;
                chip = -14276045;
                chipOn = -12950570;
                cCpu = -11746561;
                cMem = -5011201;
                cDisk = -8400472;
                cNet = -749647;
                cGpu = -18325;
                cBatt = -15511658;
                rail = -15197407;
            } else {
                bg = -855049;
                card = -1;
                cardPressed = -1446669;
                text = -15460577;
                text2 = -9735552;
                accent = -12950570;
                accentSoft = 574251990;
                track = -1841426;
                danger = -2734779;
                warn = -2520533;
                ok = -13722005;
                chip = -1446669;
                chipOn = -12950570;
                cCpu = -15630917;
                cMem = -7651367;
                cDisk = -13722005;
                cNet = -4056997;
                cGpu = -3705088;
                cBatt = -15921944;
                rail = -1446670;
            }
        }
    }

    static final class Bar extends View {
        private float frac;
        private final Paint pFill = new Paint(1);
        private final Paint pTrack = new Paint(1);
        private final RectF r = new RectF();

        Bar(Context c, int trackColor, int fillColor) {
            super(c);
            pTrack.setColor(trackColor);
            pFill.setColor(fillColor);
        }

        void set(float f, int color) {
            frac = Math.max(0.0f, Math.min(1.0f, f));
            pFill.setColor(color);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight();
            float w = getWidth();
            float rad = h / 2.0f;
            r.set(0, 0, w, h);
            canvas.drawRoundRect(r, rad, rad, pTrack);
            if (frac > 0) {
                r.set(0, 0, Math.max(h, w * frac), h);
                canvas.drawRoundRect(r, rad, rad, pFill);
            }
        }
    }

    static final class Chart extends View {
        static final int N = 60;
        private final float[] a = new float[N];
        private final float[] b = new float[N];
        private int count;
        private boolean hasB;
        private float fixedMax = 100.0f;
        private float autoFloor = 1.0f;
        private final boolean grid;
        private final Paint pLine = new Paint(1);
        private final Paint pFill = new Paint(1);
        private final Paint pLine2 = new Paint(1);
        private final Paint pBorder = new Paint(1);
        private final Paint pGrid = new Paint();
        private final Path path = new Path();
        private final Path fillPath = new Path();

        Chart(Context c, int color, boolean grid) {
            super(c);
            this.grid = grid;
            pLine.setStyle(Paint.Style.STROKE);
            pLine.setStrokeWidth(dp(c, grid ? 1.5f : 1.2f));
            pLine.setStrokeJoin(Paint.Join.ROUND);
            pFill.setStyle(Paint.Style.FILL);
            pLine2.setStyle(Paint.Style.STROKE);
            pLine2.setStrokeWidth(dp(c, 1.2f));
            pLine2.setPathEffect(new DashPathEffect(new float[]{dp(c, 4.0f), dp(c, 3.0f)}, 0));
            pBorder.setStyle(Paint.Style.STROKE);
            pBorder.setStrokeWidth(dp(c, 1.0f));
            pGrid.setStrokeWidth(1.0f);
            setColor(color);
        }

        void setColor(int color) {
            pLine.setColor(color);
            pLine2.setColor(color);
            int rgb = color & 0xFFFFFF;
            pFill.setColor(0x55000000 | rgb);
            pBorder.setColor(0xAA000000 | rgb);
            pGrid.setColor(0x22000000 | rgb);
            invalidate();
        }

        void setFixedMax(float max) {
            fixedMax = max;
        }

        void setAuto(float floor) {
            fixedMax = 0.0f;
            autoFloor = floor;
        }

        void push(float v) {
            push(v, Float.NaN);
        }

        void push(float v, float v2) {
            if (!Float.isNaN(v2)) {
                hasB = true;
            }
            if (count < N) {
                a[count] = v;
                b[count] = Float.isNaN(v2) ? 0.0f : v2;
                count++;
            } else {
                System.arraycopy(a, 1, a, 0, N - 1);
                System.arraycopy(b, 1, b, 0, N - 1);
                a[N - 1] = v;
                b[N - 1] = Float.isNaN(v2) ? 0.0f : v2;
            }
            invalidate();
        }

        float max() {
            if (fixedMax > 0) {
                return fixedMax;
            }
            float m = autoFloor;
            for (int i = 0; i < count; i++) {
                m = Math.max(m, Math.max(a[i], b[i]));
            }
            return m * 1.15f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float d = dp(getContext(), 1.0f);
            if (grid) {
                for (int i = 1; i < 10; i++) {
                    float y = (i * h) / 10.0f;
                    canvas.drawLine(d, y, w - d, y, pGrid);
                }
                for (int i = 1; i < 20; i++) {
                    float x = (i * w) / 20.0f;
                    canvas.drawLine(x, d, x, h - d, pGrid);
                }
            }
            if (count >= 2) {
                float max = max();
                float pad = d * 2.0f;
                float step = (w - pad) / (N - 1.0f);
                float right = w - d;
                float startX = right - (count - 1) * step;
                path.reset();
                fillPath.reset();
                for (int i = 0; i < count; i++) {
                    float x = startX + i * step;
                    float y = d + (h - pad) * (1.0f - clamp01(a[i] / max));
                    if (i == 0) {
                        path.moveTo(x, y);
                        fillPath.moveTo(x, h - d);
                        fillPath.lineTo(x, y);
                    } else {
                        path.lineTo(x, y);
                        fillPath.lineTo(x, y);
                    }
                }
                fillPath.lineTo(right, h - d);
                fillPath.close();
                canvas.drawPath(fillPath, pFill);
                canvas.drawPath(path, pLine);
                if (hasB) {
                    path.reset();
                    for (int i = 0; i < count; i++) {
                        float x = startX + i * step;
                        float y = d + (h - pad) * (1.0f - clamp01(b[i] / max));
                        if (i == 0) {
                            path.moveTo(x, y);
                        } else {
                            path.lineTo(x, y);
                        }
                    }
                    canvas.drawPath(path, pLine2);
                }
            }
            float half = d / 2.0f;
            canvas.drawRect(half, half, w - half, h - half, pBorder);
        }

        private static float clamp01(float v) {
            return Math.max(0.0f, Math.min(1.0f, v));
        }
    }

    static final class NavIcon extends View {
        static final int PROCESSES = 0;
        static final int PERFORMANCE = 1;
        static final int SETTINGS = 2;
        static final int MENU = 3;
        static final int SETUP = 4;
        private final int kind;
        private final Paint p = new Paint(1);
        private final Path path = new Path();

        NavIcon(Context c, int kind) {
            super(c);
            this.kind = kind;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(c, 1.6f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void setColor(int color) {
            p.setColor(color);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float s = Math.min(w, h);
            float x = (w - s) / 2.0f;
            float y = (h - s) / 2.0f;
            switch (kind) {
                case PROCESSES:
                    for (int i = 0; i < 3; i++) {
                        float cy = y + (0.25f + i * 0.25f) * s;
                        float hh = 0.06f * s;
                        canvas.drawRect(x + 0.14f * s, cy - hh, x + 0.26f * s, cy + hh, p);
                        canvas.drawLine(x + 0.38f * s, cy, x + 0.86f * s, cy, p);
                    }
                    break;
                case PERFORMANCE: {
                    float r = 0.08f * s;
                    canvas.drawRoundRect(new RectF(x + 0.12f * s, y + 0.14f * s, x + 0.88f * s, y + 0.86f * s), r, r, p);
                    path.reset();
                    float base = y + 0.62f * s;
                    path.moveTo(x + 0.22f * s, base);
                    path.lineTo(x + 0.38f * s, base);
                    path.lineTo(x + 0.47f * s, y + 0.34f * s);
                    path.lineTo(x + 0.58f * s, y + 0.72f * s);
                    float mid = y + 0.5f * s;
                    path.lineTo(x + 0.66f * s, mid);
                    path.lineTo(x + 0.78f * s, mid);
                    canvas.drawPath(path, p);
                    break;
                }
                case MENU:
                    for (int i = 0; i < 3; i++) {
                        float cy = y + (0.3f + i * 0.2f) * s;
                        canvas.drawLine(x + 0.18f * s, cy, x + 0.82f * s, cy, p);
                    }
                    break;
                case SETUP: {
                    float r = 0.08f * s;
                    canvas.drawRoundRect(new RectF(x + 0.16f * s, y + 0.12f * s, x + 0.84f * s, y + 0.88f * s), r, r, p);
                    path.reset();
                    path.moveTo(x + 0.32f * s, y + 0.5f * s);
                    path.lineTo(x + 0.45f * s, y + 0.63f * s);
                    path.lineTo(x + 0.68f * s, y + 0.37f * s);
                    canvas.drawPath(path, p);
                    break;
                }
                default: { // SETTINGS gear
                    float cx = x + s / 2.0f;
                    float cy = y + s / 2.0f;
                    canvas.drawCircle(cx, cy, 0.13f * s, p);
                    canvas.drawCircle(cx, cy, 0.28f * s, p);
                    for (int i = 0; i < 8; i++) {
                        double ang = i * (Math.PI / 4.0);
                        float cos = (float) Math.cos(ang) * s;
                        float sin = (float) Math.sin(ang) * s;
                        canvas.drawLine(cx + cos * 0.28f, cy + sin * 0.28f, cx + cos * 0.38f, cy + sin * 0.38f, p);
                    }
                    break;
                }
            }
        }
    }

    static final class StackBar extends View {
        private float[] parts = new float[0];
        private int[] colors = new int[0];
        private final Paint pp = new Paint(1);
        private final RectF r = new RectF();
        private final Path clip = new Path();
        private final int track;

        StackBar(Context c, int trackColor) {
            super(c);
            this.track = trackColor;
        }

        void set(float[] parts, int[] colors) {
            this.parts = parts;
            this.colors = colors;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float rad = dp(getContext(), 4.0f);
            clip.reset();
            clip.addRoundRect(new RectF(0, 0, w, h), rad, rad, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            pp.setColor(track);
            canvas.drawRect(0, 0, w, h, pp);
            float x = 0;
            for (int i = 0; i < parts.length; i++) {
                float segW = Math.max(0.0f, parts[i]) * w;
                pp.setColor(colors[i]);
                r.set(x, 0, Math.min(w, x + segW), h);
                canvas.drawRect(r, pp);
                x += segW;
            }
            canvas.restore();
        }
    }

    // ---------------- formatters ----------------

    static String ghz(long khz) {
        return khz <= 0 ? "–" : String.format(US, "%.2f GHz", khz / 1000000.0d);
    }

    static String uptime(long ms) {
        long s = ms / 1000;
        return String.format(US, "%d:%02d:%02d:%02d", s / 86400, (s / 3600) % 24, (s / 60) % 60, s % 60);
    }

    static String bytes(long b) {
        if (b < 0) {
            return "–";
        }
        if (b < 102400) {
            return "";
        }
        if (b < 1048576) {
            return String.format(US, "%.0f KB", b / 1024.0d);
        }
        if (b < 1048576000L) {
            return String.format(US, "%.0f MB", b / 1048576.0d);
        }
        return String.format(US, "%.2f GB", b / 1073741824.0d);
    }

    static String bytesFull(long b) {
        if (b < 0) {
            return "–";
        }
        if (b < 1024) {
            return b + " B";
        }
        if (b < 1048576) {
            return String.format(US, "%.1f KB", b / 1024.0d);
        }
        if (b < 1048576000L) {
            return String.format(US, "%.1f MB", b / 1048576.0d);
        }
        return String.format(US, "%.2f GB", b / 1073741824.0d);
    }

    static String rateFull(float bps) {
        if (bps < 0) {
            return "–";
        }
        if (bps < 1024.0f) {
            return String.format(US, "%.0f B/s", bps);
        }
        if (bps < 1048576.0f) {
            return String.format(US, "%.1f KB/s", bps / 1024.0f);
        }
        return String.format(US, "%.2f MB/s", bps / 1048576.0f);
    }

    static String mem(long kb) {
        if (kb < 0) {
            return "–";
        }
        if (kb < 1024) {
            return kb + " KB";
        }
        double mb = kb / 1024.0d;
        if (mb < 1000.0d) {
            return String.format(US, "%.0f MB", mb);
        }
        return String.format(US, "%.2f GB", mb / 1024.0d);
    }

    static String gb(long kb) {
        return String.format(US, "%.1f GB", kb / 1048576.0d);
    }

    static String temp(float c) {
        return c < 0 ? "" : "  ·  " + degC(c);
    }

    static String degC(float c) {
        return String.format(US, "%.0f °C", c);
    }

    static String pct(float v) {
        if (v < 0.05f) {
            return "0%";
        }
        if (v < 10.0f) {
            return String.format(US, "%.1f%%", v);
        }
        return String.format(US, "%.0f%%", v);
    }
}
