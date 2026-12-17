package uz.sulton.ovoz;

import android.content.Context;

/** Keyboard colours: black background, white text. */
final class Theme {
    final boolean dark;
    final int bg;
    final int key;
    final int keyPressed;
    final int special;
    final int specialPressed;
    final int shadow;
    final int text;
    final int hint;
    final int accent;
    final int accentPressed;
    final int onAccent;
    final int divider;
    final int bubble;
    final int red;

    private Theme(boolean dark) {
        this.dark = dark;
        // Black keyboard with white text, as asked; dark keys like Gboard's.
        bg = 0xFF000000;
        key = 0xFF333438;
        keyPressed = 0xFF55575C;
        special = 0xFF4A4B50;
        specialPressed = 0xFF66686E;
        shadow = 0xFF000000;
        text = 0xFFFFFFFF;
        hint = 0xFFA8ABB2;
        accent = 0xFFA8C7FA;
        accentPressed = 0xFFC7DBFB;
        onAccent = 0xFF062E6F;
        divider = 0xFF2F3034;
        bubble = 0xFF4A4B50;
        red = 0xFFF28B82;
    }

    static Theme of(Context c) {
        return new Theme(true);
    }
}
