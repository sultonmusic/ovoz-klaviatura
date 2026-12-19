package uz.sulton.ovoz;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Clean outline icons (24x24 grid, round line ends), drawn in code so they look the same on every phone. */
final class Icons {
    private Icons() {
    }

    /** A drawable that shows the icon in one colour, centred in whatever box it is given. */
    static Drawable drawable(String name, int color) {
        return new IconDrawable(name, color);
    }

    private static final class IconDrawable extends Drawable {
        private final String name;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconDrawable(String name, int color) {
            this.name = name;
            p.setColor(color);
        }

        @Override
        public void draw(Canvas c) {
            float s = Math.min(getBounds().width(), getBounds().height());
            Icons.draw(c, name, getBounds().exactCenterX(), getBounds().exactCenterY(), s, p.getColor());
        }

        @Override
        public void setAlpha(int a) {
            p.setAlpha(a);
        }

        @Override
        public void setColorFilter(ColorFilter f) {
            p.setColorFilter(f);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Draws icon {@code name} (a name without the leading "@") centred at cx, cy, {@code size} px wide. */
    static void draw(Canvas c, String name, float cx, float cy, float size, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        float u = size / 24f;
        p.setStrokeWidth(1.9f * u);
        c.save();
        c.translate(cx - size / 2f, cy - size / 2f);
        c.scale(u, u);
        p.setStrokeWidth(1.9f);
        shape(c, name, p);
        c.restore();
    }

    private static void line(Canvas c, Paint p, float... v) {
        for (int i = 0; i + 3 < v.length; i += 2) {
            c.drawLine(v[i], v[i + 1], v[i + 2], v[i + 3], p);
        }
    }

    private static void rr(Canvas c, Paint p, float l, float t, float r, float b, float rad) {
        c.drawRoundRect(new RectF(l, t, r, b), rad, rad, p);
    }

    private static void dot(Canvas c, Paint p, float x, float y, float r) {
        Paint.Style old = p.getStyle();
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(x, y, r, p);
        p.setStyle(old);
    }

    private static void shape(Canvas c, String name, Paint p) {
        switch (name) {
            case "mic":
                rr(c, p, 9, 3, 15, 13, 3);
                c.drawArc(new RectF(5, 4, 19, 18), 0, 180, false, p);
                line(c, p, 12, 18, 12, 21, 9, 21, 15, 21);
                break;
            case "globe":
                c.drawCircle(12, 12, 9, p);
                c.drawOval(new RectF(8, 3, 16, 21), p);
                line(c, p, 3, 12, 21, 12);
                break;
            case "search":
                c.drawCircle(10.5f, 10.5f, 6, p);
                line(c, p, 15, 15, 20, 20);
                break;
            case "grid":
                rr(c, p, 4, 4, 10.5f, 10.5f, 1.8f);
                rr(c, p, 13.5f, 4, 20, 10.5f, 1.8f);
                rr(c, p, 4, 13.5f, 10.5f, 20, 1.8f);
                rr(c, p, 13.5f, 13.5f, 20, 20, 1.8f);
                break;
            case "swap":
                line(c, p, 4, 9, 19, 9, 15, 5, 19, 9, 15, 13, 20, 15, 5, 15, 9, 11, 5, 15, 9, 19);
                break;
            case "theme": {
                c.drawCircle(12, 12, 9, p);
                Paint.Style old = p.getStyle();
                p.setStyle(Paint.Style.FILL);
                c.drawArc(new RectF(3, 3, 21, 21), 90, 180, true, p);
                p.setStyle(old);
                break;
            }
            case "size":
                line(c, p, 3, 19, 8.5f, 5, 8.5f, 5, 14, 19, 5.5f, 14, 11.5f, 14, 15.5f, 19, 18.5f, 11.5f, 18.5f, 11.5f, 21.5f, 19);
                break;
            case "height":
                line(c, p, 12, 4, 12, 20, 8, 8, 12, 4, 12, 4, 16, 8, 8, 16, 12, 20, 12, 20, 16, 16);
                break;
            case "phone":
                rr(c, p, 7, 3, 17, 21, 2.5f);
                line(c, p, 10.5f, 18, 13.5f, 18, 3.5f, 9, 3.5f, 15, 20.5f, 9, 20.5f, 15);
                break;
            case "reset":
                c.drawArc(new RectF(5, 5, 19, 19), 50, 280, false, p);
                line(c, p, 17, 2.5f, 17, 6.5f, 17, 6.5f, 13, 6.5f);
                break;
            case "back":
                line(c, p, 19, 12, 5, 12, 11, 6, 5, 12, 5, 12, 11, 18);
                break;
            case "chevron":
                line(c, p, 9, 6, 15, 12, 15, 12, 9, 18);
                break;
            case "close":
                line(c, p, 6, 6, 18, 18, 18, 6, 6, 18);
                break;
            case "keyboard":
                rr(c, p, 3, 6, 21, 18, 2.5f);
                line(c, p, 7, 10, 7.1f, 10, 11, 10, 11.1f, 10, 15, 10, 15.1f, 10, 8, 14.5f, 16, 14.5f);
                break;
            case "enter":
                line(c, p, 19, 6, 19, 13, 19, 13, 6, 13, 6, 13, 10, 9, 6, 13, 10, 17);
                break;
            case "send":
                line(c, p, 4, 11, 20, 4, 20, 4, 13, 20, 13, 20, 11, 13, 11, 13, 4, 11, 20, 4, 11, 13);
                break;
            case "go":
                line(c, p, 5, 12, 19, 12, 13, 6, 19, 12, 13, 18, 19, 12);
                break;
            case "next":
                line(c, p, 5, 12, 17, 12, 11, 6, 17, 12, 11, 18, 17, 12, 20, 6, 20, 18);
                break;
            case "done":
                line(c, p, 5, 12.5f, 10, 17.5f, 10, 17.5f, 19, 7);
                break;
            case "clip":
                rr(c, p, 6, 5, 18, 20, 2);
                rr(c, p, 9, 3, 15, 7, 1.5f);
                line(c, p, 9, 12, 15, 12, 9, 16, 15, 16);
                break;
            case "image":
                rr(c, p, 3, 5, 21, 19, 2.5f);
                c.drawCircle(8.5f, 10, 1.6f, p);
                line(c, p, 3, 17, 9, 12, 9, 12, 13, 16, 13, 16, 16, 13, 16, 13, 21, 17);
                break;
            case "smile":
                c.drawCircle(12, 12, 9, p);
                dot(c, p, 9, 10, 1.1f);
                dot(c, p, 15, 10, 1.1f);
                c.drawArc(new RectF(7.5f, 8.5f, 16.5f, 17), 20, 140, false, p);
                break;
            case "translate":
                rr(c, p, 3, 4, 21, 16, 2.5f);
                line(c, p, 8, 16, 8, 20, 8, 20, 12, 16, 7, 9, 17, 9, 7, 12, 14, 12);
                break;
            case "star": {
                Path s = new Path();
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + i * Math.PI / 5;
                    float r = i % 2 == 0 ? 9f : 3.9f;
                    float x = 12 + (float) Math.cos(a) * r;
                    float y = 12.5f + (float) Math.sin(a) * r;
                    if (i == 0) {
                        s.moveTo(x, y);
                    } else {
                        s.lineTo(x, y);
                    }
                }
                s.close();
                c.drawPath(s, p);
                break;
            }
            case "save":
                rr(c, p, 4, 4, 20, 20, 2.5f);
                rr(c, p, 8, 4, 16, 9, 1);
                rr(c, p, 8, 13, 16, 20, 1);
                break;
            case "settings":
                // three sliders: line broken around a ring-shaped knob
                line(c, p, 4, 7, 12.4f, 7);
                line(c, p, 17.6f, 7, 20, 7);
                line(c, p, 4, 12, 6.4f, 12);
                line(c, p, 11.6f, 12, 20, 12);
                line(c, p, 4, 17, 11.4f, 17);
                line(c, p, 16.6f, 17, 20, 17);
                c.drawCircle(15, 7, 2.6f, p);
                c.drawCircle(9, 12, 2.6f, p);
                c.drawCircle(14, 17, 2.6f, p);
                break;
            default:
                c.drawCircle(12, 12, 3, p);
        }
    }
}
