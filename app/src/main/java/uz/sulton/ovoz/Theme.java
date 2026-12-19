package uz.sulton.ovoz;

import android.content.Context;
import android.content.res.Configuration;

/** Keyboard colours: black (default), white, or follow the phone's dark mode ("auto"). */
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
    /** Plain toolbar icons and the round "close" button. */
    final int icon;
    final int closeBg;

    private Theme(boolean dark) {
        this.dark = dark;
        if (dark) {
            // Black keyboard with white text; dark keys like Gboard's.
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
            icon = 0xFFC4C7CC;
            closeBg = 0xFF0D4A7A;
        } else {
            // White keyboard on a light grey base.
            bg = 0xFFE9ECF1;
            key = 0xFFFFFFFF;
            keyPressed = 0xFFD5D9E0;
            special = 0xFFD3D7DE;
            specialPressed = 0xFFBCC1CB;
            shadow = 0xFFB9BEC8;
            text = 0xFF1B1B1F;
            hint = 0xFF5F6368;
            accent = 0xFFA8C7FA;
            accentPressed = 0xFF8FB6F6;
            onAccent = 0xFF062E6F;
            divider = 0xFFCDD1D8;
            bubble = 0xFFFFFFFF;
            red = 0xFFD93025;
            icon = 0xFF5F6368;
            closeBg = 0xFFC2DBFF;
        }
    }

    static Theme of(Context c) {
        String m = c.getSharedPreferences(KeyboardService.PREFS, Context.MODE_PRIVATE).getString("theme", "dark");
        boolean dark;
        if ("light".equals(m)) {
            dark = false;
        } else if ("auto".equals(m)) {
            dark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
        } else {
            dark = true;
        }
        return new Theme(dark);
    }
}
