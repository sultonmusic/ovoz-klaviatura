package uz.sulton.ovoz;

import android.content.Context;
import android.content.res.Configuration;

/** Keyboard colours, light or dark following the phone. */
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
        if (dark) {
            bg = 0xFF1B1C1F;
            key = 0xFF3A3B3F;
            keyPressed = 0xFF54565B;
            special = 0xFF2A2B2F;
            specialPressed = 0xFF44464B;
            shadow = 0xFF0E0F11;
            text = 0xFFEDEEF0;
            hint = 0xFF9DA1A8;
            accent = 0xFF8AB4F8;
            accentPressed = 0xFFA9C8FA;
            onAccent = 0xFF0B1A33;
            divider = 0xFF34363A;
            bubble = 0xFF4A4C51;
            red = 0xFFF28B82;
        } else {
            bg = 0xFFE8EAED;
            key = 0xFFFFFFFF;
            keyPressed = 0xFFD7DADF;
            special = 0xFFC9CDD3;
            specialPressed = 0xFFB3B8BF;
            shadow = 0xFFB7BBC1;
            text = 0xFF1F2023;
            hint = 0xFF6B6F76;
            accent = 0xFF1A73E8;
            accentPressed = 0xFF1559B5;
            onAccent = 0xFFFFFFFF;
            divider = 0xFFCDD0D5;
            bubble = 0xFFFFFFFF;
            red = 0xFFD93025;
        }
    }

    static Theme of(Context c) {
        int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return new Theme(night == Configuration.UI_MODE_NIGHT_YES);
    }
}
