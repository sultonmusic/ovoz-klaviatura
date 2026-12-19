package uz.sulton.ovoz;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** One key: rounded face with a soft bottom edge, a centred label and an optional corner hint. */
final class KeyView extends View {

    enum Style { LETTER, SPECIAL, ACCENT }

    private final Theme t;
    private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float density;

    final String id;      // what the key is ("a", "⌫", "space" …)
    private String text;  // what it shows
    private String hint;
    private Style style;
    private boolean active;
    private boolean pill;

    KeyView(Context c, Theme t, String id, String text, String hint, Style style, float textSp) {
        super(c);
        this.t = t;
        this.id = id;
        this.text = text;
        this.hint = hint;
        this.style = style;
        density = c.getResources().getDisplayMetrics().density;
        float sp = c.getResources().getDisplayMetrics().scaledDensity;
        label.setTextAlign(Paint.Align.CENTER);
        label.setTextSize(textSp * sp);
        small.setTextAlign(Paint.Align.RIGHT);
        small.setTextSize(10 * sp);
        small.setColor(t.hint);
        setClickable(true);
    }

    void setText(String s) {
        if (!s.equals(text)) {
            text = s;
            invalidate();
        }
    }

    String text() {
        return text;
    }

    void setHint(String h) {
        hint = h;
        invalidate();
    }

    /** Lit up (shift on, caps lock …). */
    void setActive(boolean a) {
        if (a != active) {
            active = a;
            invalidate();
        }
    }

    void setStyle(Style s) {
        style = s;
        invalidate();
    }

    /** Fully rounded ends (Gboard's ?123 and enter). */
    void setPill(boolean p) {
        pill = p;
        invalidate();
    }

    void setBold(boolean b) {
        label.setTypeface(b ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        invalidate();
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float inX = 2.5f * density;
        float inY = 4f * density;
        float rad = 7f * density;
        float edge = 1.2f * density;
        r.set(inX, inY, getWidth() - inX, getHeight() - inY);
        if (pill) {
            rad = r.height() / 2f;
        }

        int col;
        int fg;
        boolean p = isPressed();
        switch (style) {
            case ACCENT:
                col = p ? t.accentPressed : t.accent;
                fg = t.onAccent;
                break;
            case SPECIAL:
                col = active ? t.accent : (p ? t.specialPressed : t.special);
                fg = active ? t.onAccent : t.text;
                break;
            default:
                col = p ? t.keyPressed : t.key;
                fg = t.text;
                break;
        }
        face.setColor(t.shadow);
        r.offset(0, edge);
        c.drawRoundRect(r, rad, rad, face);
        r.offset(0, -edge);
        face.setColor(col);
        c.drawRoundRect(r, rad, rad, face);

        label.setColor(fg);
        if (text.startsWith("@")) { // an icon, not text
            Icons.draw(c, text.substring(1), r.centerX(), r.centerY(), Math.min(r.height() * 0.46f, 26 * density), fg);
            if (hint != null && !hint.isEmpty()) {
                c.drawText(hint, r.right - 4 * density, r.top + 12 * density, small);
            }
            return;
        }
        Paint.FontMetrics fm = label.getFontMetrics();
        float y = r.centerY() - (fm.ascent + fm.descent) / 2f;
        String s = text;
        float max = r.width() - 4 * density;
        if (label.measureText(s) > max && !s.isEmpty()) { // a wide letter at the big size shrinks to fit its key
            float old = label.getTextSize();
            label.setTextSize(old * max / label.measureText(s));
            fm = label.getFontMetrics();
            y = r.centerY() - (fm.ascent + fm.descent) / 2f;
            c.drawText(s, r.centerX(), y, label);
            label.setTextSize(old);
        } else {
            c.drawText(s, r.centerX(), y, label);
        }
        if (hint != null && !hint.isEmpty()) {
            c.drawText(hint, r.right - 4 * density, r.top + 12 * density, small);
        }
    }
}
